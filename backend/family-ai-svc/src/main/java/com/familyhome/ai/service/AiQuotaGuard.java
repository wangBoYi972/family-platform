package com.familyhome.ai.service;

import com.familyhome.ai.config.AiProperties;
import com.familyhome.ai.metrics.AiMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * AI 用户级配额守卫（内存态）。
 *
 * <p>裁决要点：本轮不引入 Redis。多副本下每副本各持一份计数，配额是「软预算」而非强一致账本；
 * 跨副本共享留待后续迭代。并发占位用计数 + 65s 租约：请求崩溃时没有显式 release，
 * 下次 acquire 发现租约过期会重置计数，不会把用户永久锁死。
 *
 * <p>占位必须由 {@code AiController} 在取 SSE writer 之前调用——那时抛 429 还能写出 JSON 错误体；
 * 一旦流开始，全局异常处理器就写不出响应了。
 */
@Component
public class AiQuotaGuard {

    private static final Logger log = LoggerFactory.getLogger(AiQuotaGuard.class);

    /** 租约略长于总预算 60s，留 5s 给 SSE 收尾；超时后视为已释放。 */
    static final long LEASE_TTL_NANOS = TimeUnit.SECONDS.toNanos(65);

    private final AiProperties properties;
    private final AiMetrics metrics;

    private final ConcurrentHashMap<Long, AtomicInteger> active = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Long> lastAcquire = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, DayUsage> daily = new ConcurrentHashMap<>();

    public AiQuotaGuard(AiProperties properties) {
        this(properties, null);
    }

    @Autowired
    public AiQuotaGuard(AiProperties properties, AiMetrics metrics) {
        this.properties = properties;
        this.metrics = metrics;
    }

    /** 抢占并发槽位并做日配额预检；成功返回，失败抛 429。 */
    public void acquire(Long userId) {
        if (userId == null) return;   // 未登录由鉴权层挡在前面，这里不重复定义行为
        long now = System.nanoTime();

        AtomicInteger count = active.computeIfAbsent(userId, key -> new AtomicInteger());
        Long previous = lastAcquire.get(userId);
        if (previous != null && now - previous > LEASE_TTL_NANOS && count.get() > 0) {
            // 上次请求异常退出，没走到 release：重置僵尸占位
            log.warn("AI 并发租约超时，自动释放 userId={}", userId);
            count.set(0);
        }
        if (count.get() >= properties.maxConcurrentPerUser()) {
            reject("concurrency", "正在回答上一个问题，请稍后再试");
        }
        count.incrementAndGet();
        lastAcquire.put(userId, now);

        String today = LocalDate.now().toString();
        evictStaleDays(today);
        DayUsage usage = daily.computeIfAbsent(userId, key -> new DayUsage(today));
        if (!today.equals(usage.date)) {
            usage = new DayUsage(today);
            daily.put(userId, usage);
        }
        if (usage.tokens.get() >= properties.dailyTokenBudget()) {
            count.decrementAndGet();
            reject("daily", "今日 AI 提问额度已用完，明天再来");
        }
    }

    /** 显式释放并发槽位；放在 finally 里，异常路径也不会占着不放。 */
    public void release(Long userId) {
        if (userId == null) return;
        AtomicInteger count = active.get(userId);
        if (count == null) return;
        if (count.decrementAndGet() <= 0) {
            active.remove(userId, count);
            lastAcquire.remove(userId);
        }
    }

    /** 从模型响应的 usage 字段记账；没有 usage 时调用方按字符估算后传入。 */
    public void recordUsage(Long userId, long tokens) {
        if (userId == null || tokens <= 0) return;
        String today = LocalDate.now().toString();
        DayUsage usage = daily.computeIfAbsent(userId, key -> new DayUsage(today));
        if (!today.equals(usage.date)) {
            usage = new DayUsage(today);
            daily.put(userId, usage);
        }
        usage.tokens.addAndGet(tokens);
        if (metrics != null) metrics.recordTokens(tokens, 0, "chat");
    }

    /** 测试用：当前占用数。 */
    int activeCount(Long userId) {
        AtomicInteger count = active.get(userId);
        return count == null ? 0 : count.get();
    }

    /** 测试用：当日已记账 token。 */
    long usedToday(Long userId) {
        DayUsage usage = daily.get(userId);
        return usage == null ? 0 : usage.tokens.get();
    }

    private void evictStaleDays(String today) {
        daily.entrySet().removeIf(entry -> !today.equals(entry.getValue().date));
    }

    private void reject(String reason, String message) {
        if (metrics != null) metrics.recordQuotaReject(reason);
        throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, message);
    }

    private static final class DayUsage {
        private final String date;
        private final AtomicLong tokens = new AtomicLong();

        private DayUsage(String date) {
            this.date = date;
        }
    }
}
