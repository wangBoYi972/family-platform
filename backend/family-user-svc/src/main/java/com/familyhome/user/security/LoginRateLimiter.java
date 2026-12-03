package com.familyhome.user.security;

import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * 跨实例登录/注册尝试限流。
 *
 * <p>基于 Redis 原子递增实现固定窗口计数，多实例部署下共享同一计数，避免单机 HashMap
 * 被攻击者轮询不同节点绕过。Redis 不可用时降级放行，不阻断正常登录。
 */
@Component
public class LoginRateLimiter {
    private static final Duration WINDOW = Duration.ofMinutes(10);

    @Autowired(required = false)
    private StringRedisTemplate redis;

    /**
     * 按手机号限流：窗口内超过 maxAttempts 次则抛 429。
     *
     * @param namespace 限流键命名空间，区分登录/注册
     * @param phone      手机号
     * @param maxAttempts 窗口内最大尝试次数
     */
    /** 固定窗口计数 + TTL 设置必须是原子的：INCR 与 EXPIRE 分开执行时，
     * 两次调用之间实例崩溃会留下无 TTL 的计数键，用户被永久锁死。改用 Lua 保证原子性。 */
    private static final String INCR_WITH_TTL =
            "local c = redis.call('INCR', KEYS[1]) "
                    + "if c == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end "
                    + "return c";

    public void checkAndIncrement(String namespace, String phone, int maxAttempts) {
        if (redis == null) {
            // Redis 不可用时：根据环境变量决定是否继续放行或拒绝
            boolean failopen = Boolean.parseBoolean(System.getenv("FAMILY_LOGIN_RATE_LIMIT_FAILOPEN"));
            if (!failopen) {
                throw new ResponseStatusException(
                        HttpStatus.SERVICE_UNAVAILABLE, "登录服务暂时不可用，请稍后再试");
            }
            return; // 放行请求
        }

        String key = "family:loginlimit:" + namespace + ":" + phone;
        Long count;
        try {
            count = redis.execute(
                    new org.springframework.data.redis.core.script.DefaultRedisScript<>(INCR_WITH_TTL, Long.class),
                    List.of(key),
                    String.valueOf(WINDOW.toMillis()));
        } catch (org.springframework.data.redis.RedisSystemException
                | org.springframework.dao.DataAccessResourceFailureException ex) {
            // 脚本执行层故障按 Redis 不可用处理，走上方的降级语义
            boolean failopen = Boolean.parseBoolean(System.getenv("FAMILY_LOGIN_RATE_LIMIT_FAILOPEN"));
            if (!failopen) {
                throw new ResponseStatusException(
                        HttpStatus.SERVICE_UNAVAILABLE, "登录服务暂时不可用，请稍后再试");
            }
            return;
        }
        if (count == null) return;
        if (count > maxAttempts) {
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS, "尝试次数过多，请十分钟后再试");
        }
    }
}
