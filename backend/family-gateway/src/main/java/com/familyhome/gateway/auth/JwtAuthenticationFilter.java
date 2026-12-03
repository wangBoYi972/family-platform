package com.familyhome.gateway.auth;

import org.springframework.beans.factory.annotation.Autowired;
import io.jsonwebtoken.*;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import javax.crypto.SecretKey;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@Component
public class JwtAuthenticationFilter implements GlobalFilter, Ordered {
    @Autowired
    private GatewayAuthProperties properties;

    @Autowired
    private org.springframework.core.env.Environment environment;

    private SecretKey cachedKey;

    /** application-local.yml 里的开发默认密钥；非 local/dev 环境命中即拒绝启动。 */
    static final java.util.Set<String> KNOWN_DEFAULT_SECRETS =
            java.util.Set.of("local-development-secret-32-characters-min");

    /** 启动期校验密钥，避免 <32 字节在运行期被 catch 成 401 掩盖配置问题。 */
    @jakarta.annotation.PostConstruct
    void validateKey() {
        String secret = properties.getJwtSecret();
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32)
            throw new IllegalStateException(
                    "family.auth.jwt-secret 未配置或不足 32 字节（gateway），请设置 FAMILY_JWT_SECRET");
        java.util.Set<String> profiles = environment == null
                ? java.util.Set.of()
                : java.util.Set.of(environment.getActiveProfiles());
        if (KNOWN_DEFAULT_SECRETS.contains(secret)
                && profiles.stream().noneMatch(p -> p.equals("local") || p.equals("dev")))
            throw new IllegalStateException(
                    "检测到开发默认 JWT 密钥用于非 local/dev 环境：请配置独立的 FAMILY_JWT_SECRET（gateway）");
        cachedKey = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    public Mono<Void> filter(
            ServerWebExchange exchange,
            org.springframework.cloud.gateway.filter.GatewayFilterChain chain) {
        String path = exchange.getRequest().getURI().getPath();
        // WebSocket 握手无法携带 Authorization 头，改用一次性 ticket 鉴权，由媒体/IM 服务校验。
        if (path.startsWith("/ws/")) return chain.filter(exchange);
        if ((exchange.getRequest().getMethod() == HttpMethod.POST
                        && (path.equals("/api/auth/login")
                                || path.equals("/api/auth/password-login")
                                || path.equals("/api/auth/register")
                                || path.equals("/api/auth/password-reset-confirm")))
                || path.equals("/actuator/health")) return chain.filter(exchange);
        String auth = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (auth == null || !auth.startsWith("Bearer ")) return unauthorized(exchange);
        try {
            Jwts.parser()
                    .verifyWith(signingKey())
                    .requireIssuer("family-home")
                    .build()
                    .parseSignedClaims(auth.substring(7));
            return chain.filter(exchange);
        } catch (JwtException | IllegalArgumentException ex) {
            return unauthorized(exchange);
        }
    }

    private SecretKey signingKey() {
        return cachedKey;
    }

    private Mono<Void> unauthorized(ServerWebExchange e) {
        e.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
        return e.getResponse().setComplete();
    }

    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }
}
