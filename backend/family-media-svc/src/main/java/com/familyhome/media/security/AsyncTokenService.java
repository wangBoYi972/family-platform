package com.familyhome.media.security;

import com.familyhome.security.SessionPrincipal;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 为异步任务签发「受限JWT」。
 *
 * <p>背景：录音转写/纪要在 afterCommit 的异步线程里执行，可能排队几十分钟。
 * 若直接透传用户提交时的 bearer（默认 60 分钟有效），排队后必然 401，
 * 用户侧表现为「反复重试都失败」。
 *
 * <p>解决：用与 user-svc 相同的 JWT 密钥签发一枚短期服务内令牌：
 * - subject / householdId / role 全部来自提交时的 SessionPrincipal，权限不提升（普通成员仍是普通成员）；
 * - client 标为 recording-async，仅用于审计识别，不参与任何权限判断；
 * - jti 带 recordingId 前缀，便于从日志追溯到具体录音；
 * - 有效期 24 小时，覆盖极端排队时长，且只在服务端内存里传递，绝不返回给前端或写入日志。
 *
 * <p>安全边界：调用方必须先完成「参与者校验」（submit/retry 已做），
 * 本服务只负责生成令牌，不做任何授权判定。
 */
@Service
public class AsyncTokenService {

    @Value("${family.auth.jwt-secret:}")
    private String jwtSecret;

    /** 异步转写令牌有效期：24 小时，足以覆盖排队 + 多段转写。 */
    private static final int ASSET_TTL_HOURS = 24;

    public String forRecordingTask(SessionPrincipal principal, String recordingId) {
        if (jwtSecret == null || jwtSecret.isBlank())
            throw new IllegalStateException("family.auth.jwt-secret 未配置，无法签发异步任务令牌");
        var key = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));
        Instant now = Instant.now();
        return Jwts.builder()
                .issuer("family-home")
                .subject(Long.toString(principal.userId()))
                .id("recording-async:" + recordingId)
                .claim("householdId", principal.householdId())
                .claim("role", principal.role())
                .claim("client", "recording-async")
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(ASSET_TTL_HOURS, ChronoUnit.HOURS)))
                .signWith(key, Jwts.SIG.HS256)
                .compact();
    }
}
