package com.familyhome.security;

import org.springframework.beans.factory.annotation.Autowired;
import jakarta.annotation.PostConstruct;
import com.familyhome.api.user.feign.UserFeignClient;
import com.familyhome.security.config.ServiceClients;
import feign.FeignException;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
@Import({ApiErrors.class, ServiceClients.class})
public class ServiceSecurity implements WebMvcConfigurer {
    @Value("${family.auth.jwt-secret:}") private String secret;
    /** 服务间共享令牌；未配置时 /internal/** 一律拒绝（fail-closed）。 */
    @Value("${family.internal.token:}") private String internalToken;
    @Autowired private org.springframework.core.env.Environment environment;
    @Autowired private ObjectProvider<UserFeignClient> client;
    @Autowired private ObjectProvider<IdentityVerifier> verifier;
    private byte[] key;
    private IdentityVerifier localVerifier;

    /**
     * 会话校验结果的本地缓存。成功与 401 缓存 30s，503 不缓存（避免用户服务抖动被放大）。
     * key 是 token 的 SHA-256 前 16 字节，绝不把明文 token 放进 Map 或日志。
     */
    private long sessionCacheTtlMs = 30_000L; // 默认 30s；测试可注入缩短
    /**
     * 会话缓存上界：超过即先清过期项，仍然超限则整体清空。
     * 否则每个历史 token 都会永久驻留（登出后不再请求就不会命中清理分支），长跑必然 OOM。
     */
    private static final int SESSION_CACHE_MAX = 20_000;
    private final Map<String, SessionCheck> sessionCache = new ConcurrentHashMap<>();
    private record SessionCheck(boolean valid, long expireAt) {}

    /** 写入缓存并做容量保护，避免无界增长。 */
    private void cacheSession(String cacheKey, boolean valid, long expireAt) {
        if (sessionCache.size() >= SESSION_CACHE_MAX) {
            long now = System.currentTimeMillis();
            sessionCache.entrySet().removeIf(e -> e.getValue().expireAt() <= now);
            if (sessionCache.size() >= SESSION_CACHE_MAX) sessionCache.clear();
        }
        sessionCache.put(cacheKey, new SessionCheck(valid, expireAt));
    }

    /** application-local.yml 里写死的开发默认密钥；非 local/dev profile 下命中即拒绝启动，防止弱密钥误上线。 */
    static final Set<String> KNOWN_DEFAULT_SECRETS =
            Set.of("local-development-secret-32-characters-min");

    @PostConstruct
    void initialize() {
        if (secret == null || secret.isBlank())
            throw new IllegalStateException(
                    "family.auth.jwt-secret 为空：请设置环境变量 FAMILY_JWT_SECRET（≥32 字节，prod 必填）");
        Set<String> profiles = environment == null
                ? Set.of()
                : Set.of(environment.getActiveProfiles());
        if (KNOWN_DEFAULT_SECRETS.contains(secret)
                && profiles.stream().noneMatch(p -> p.equals("local") || p.equals("dev")))
            throw new IllegalStateException(
                    "检测到开发默认 JWT 密钥用于非 local/dev 环境：请配置独立的 FAMILY_JWT_SECRET");
        key = secret.getBytes(StandardCharsets.UTF_8);
        if (key.length < 32)
            throw new IllegalStateException("FAMILY_JWT_SECRET 需要至少 32 字节，当前 " + key.length + " 字节");
        localVerifier = verifier.getIfAvailable();
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry
                .addInterceptor(
                        new HandlerInterceptor() {
                            @Override
                            public boolean preHandle(
                                    HttpServletRequest request, HttpServletResponse response, Object handler) {
                                String path = request.getRequestURI();
                                // 服务间内部入口：用共享令牌，不走用户 JWT，也不做 archive client 限制。
                                if (path.startsWith("/internal/")) {
                                    if (internalToken == null || internalToken.isBlank())
                                        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "服务间令牌未配置");
                                    String supplied = request.getHeader("X-Internal-Token");
                                    if (supplied == null
                                            || !MessageDigest.isEqual(
                                                    supplied.getBytes(StandardCharsets.UTF_8),
                                                    internalToken.getBytes(StandardCharsets.UTF_8)))
                                        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "服务间令牌无效");
                                    return true;
                                }
                                // 登录、开放注册、找回密码确认是匿名入口；安全边界分别由邀请码 / 一次性重置码保证。
                                if ("POST".equals(request.getMethod())
                                        && Set.of(
                                                        "/api/auth/login",
                                                        "/api/auth/password-login",
                                                        "/api/auth/register",
                                                        "/api/auth/password-reset-confirm")
                                                .contains(path)) return true;
                                String bearer = request.getHeader("Authorization");
                                SessionPrincipal principal;
                                try {
                                    if (bearer == null || !bearer.startsWith("Bearer "))
                                        throw new IllegalArgumentException("缺少或无效的 Authorization header");
                                    Claims claims =
                                            Jwts.parser()
                                                    .verifyWith(Keys.hmacShaKeyFor(key))
                                                    .requireIssuer("family-home")
                                                    .build()
                                                    .parseSignedClaims(bearer.substring(7))
                                                    .getPayload();
                                    if (claims.getExpiration() == null || claims.getId() == null)
                                        throw new IllegalArgumentException("JWT 缺少必需字段");
                                    principal =
                                            new SessionPrincipal(
                                                    Long.parseLong(claims.getSubject()),
                                                    ((Number) claims.get("householdId")).longValue(),
                                                    claims.get("role", String.class),
                                                    claims.getId(),
                                                    claims.get("client", String.class));
                                    if (principal.userId() < 1
                                            || principal.householdId() < 1
                                            || !Set.of("ADMIN", "MEMBER").contains(principal.role())
                                            || !Set.of("admin", "family", "archive").contains(principal.client()))
                                        throw new IllegalArgumentException("JWT 包含无效的 principal 数据");
                                } catch (RuntimeException ex) {
                                    throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "登录已失效，请重新登录");
                                }
                                if (localVerifier != null) localVerifier.verify(principal);
                                else verifyRemoteSession(bearer);

                                if ("archive".equals(principal.client())
                                        && !path.startsWith("/api/auth/")
                                        && !("GET".equals(request.getMethod())
                                                && (path.startsWith("/api/archives")
                                                        || path.startsWith("/api/files")
                                                        || path.startsWith("/api/notices")
                                                        || path.equals("/api/users/me")))) {
                                    throw new ResponseStatusException(HttpStatus.FORBIDDEN, "档案端仅提供档案、文件和公告查询");
                                }
                                request.setAttribute(SessionPrincipal.class.getName(), principal);
                                return true;
                            }
                        })
                .addPathPatterns("/api/**", "/internal/**");
    }

    /** 远程会话校验：命中本地缓存直接放行；成功/401 缓存 30s，503 不缓存。 */
    private void verifyRemoteSession(String bearer) {
        String cacheKey = tokenKey(bearer);
        long now = System.currentTimeMillis();
        SessionCheck hit = sessionCache.get(cacheKey);
        if (hit != null && hit.expireAt() > now) {
            if (hit.valid()) return;
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "登录已失效，请重新登录");
        }
        if (hit != null) sessionCache.remove(cacheKey); // 过期项清理

        boolean valid;
        try {
            valid = client.getObject().session(bearer).code() == 0;
        } catch (FeignException ex) {
            if (ex.status() == 401 || ex.status() == 403) {
                cacheSession(cacheKey, false, now + sessionCacheTtlMs);
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "登录已失效，请重新登录");
            }
            sessionCache.remove(cacheKey); // 503 不缓存
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "身份服务验证失败");
        } catch (RuntimeException ex) {
            sessionCache.remove(cacheKey); // 503 不缓存
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "身份服务暂时不可用");
        }
        if (!valid) {
            cacheSession(cacheKey, false, now + sessionCacheTtlMs);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "登录已失效，请重新登录");
        }
        cacheSession(cacheKey, true, now + sessionCacheTtlMs);
    }

    /** 主动清理本地会话缓存（供运维/测试用；本轮不接消息事件）。 */
    public void invalidateSession(String bearer) {
        if (bearer != null) sessionCache.remove(tokenKey(bearer));
    }

    /** token -> SHA-256 前 16 字节的十六进制串，避免明文 token 进入 Map/日志。 */
    private static String tokenKey(String bearer) {
        final byte[] digest;
        try {
            digest = MessageDigest.getInstance("SHA-256").digest(bearer.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e); // JVM 必备算法，理论不可达
        }
        StringBuilder sb = new StringBuilder(32);
        for (int i = 0; i < 16; i++) {
            sb.append(Character.forDigit((digest[i] >> 4) & 0xF, 16));
            sb.append(Character.forDigit(digest[i] & 0xF, 16));
        }
        return sb.toString();
    }
}
