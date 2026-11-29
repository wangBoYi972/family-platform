package com.familyhome.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.familyhome.media.security.AsyncTokenService;
import com.familyhome.security.SessionPrincipal;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 录音异步令牌：权限不提升、24h 有效、密钥缺失时 fail-closed。 */
class AsyncTokenServiceTest {

    private static final String SECRET = "async-token-test-secret-at-least-32-bytes";

    private AsyncTokenService service(String secret) {
        AsyncTokenService svc = new AsyncTokenService();
        ReflectionTestUtils.setField(svc, "jwtSecret", secret);
        return svc;
    }

    @Test
    @DisplayName("异步令牌保留用户身份与家庭，权限不提升，有效期覆盖长录音排队")
    void keepsIdentityAndExtendsTtl() {
        SessionPrincipal member = new SessionPrincipal(11, 101, "MEMBER", "sess-1", "family");
        String token = service(SECRET).forRecordingTask(member, "rec-1");

        var claims = Jwts.parser()
                .verifyWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)))
                .requireIssuer("family-home")
                .build().parseSignedClaims(token).getPayload();

        assertThat(claims.getSubject()).isEqualTo("11");
        assertThat(claims.get("householdId", Long.class)).isEqualTo(101L);
        assertThat(claims.get("role", String.class)).isEqualTo("MEMBER");
        assertThat(claims.get("client", String.class)).isEqualTo("recording-async");
        assertThat(claims.getId()).isEqualTo("recording-async:rec-1");
        long ttlSeconds = claims.getExpiration().toInstant().getEpochSecond() - Instant.now().getEpochSecond();
        assertThat(ttlSeconds).isGreaterThan(23 * 3600);
    }

    @Test
    @DisplayName("密钥缺失时直接失败，避免签发无法被下游校验的令牌")
    void failsClosedWithoutSecret() {
        assertThatThrownBy(() -> service("").forRecordingTask(
                new SessionPrincipal(1, 1, "MEMBER", "s", "family"), "r"))
                .isInstanceOf(IllegalStateException.class);
    }
}
