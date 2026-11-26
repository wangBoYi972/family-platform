package com.familyhome.security;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.familyhome.api.user.feign.UserFeignClient;
import com.familyhome.common.api.ApiResponse;
import feign.FeignException;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

/** 会话校验本地缓存：成功/401 缓存 30s，503 不缓存，invalidate 立即重校。 */
class SessionCacheTest {
    private static final String SECRET = "session-cache-test-secret-at-least-32-bytes";
    private static final String BEARER = "Bearer test-token-abc";

    private UserFeignClient client;
    private ServiceSecurity security;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        client = mock(UserFeignClient.class);
        ObjectProvider<UserFeignClient> clientProvider = mock(ObjectProvider.class);
        when(clientProvider.getObject()).thenReturn(client);
        ObjectProvider<IdentityVerifier> verifierProvider = mock(ObjectProvider.class);
        when(verifierProvider.getIfAvailable()).thenReturn(null);

        security = new ServiceSecurity();
        ReflectionTestUtils.setField(security, "secret", SECRET);
        ReflectionTestUtils.setField(security, "client", clientProvider);
        ReflectionTestUtils.setField(security, "verifier", verifierProvider);
        ReflectionTestUtils.invokeMethod(security, "initialize");
    }

    private void verifySession(String bearer) {
        ReflectionTestUtils.invokeMethod(security, "verifyRemoteSession", bearer);
    }

    @Test
    @DisplayName("同一 token 两次请求：session() 只调 1 次，且 key 不含明文 token")
    void successCached() {
        when(client.session(anyString())).thenReturn(ApiResponse.success(null));
        verifySession(BEARER);
        verifySession(BEARER);
        verify(client, times(1)).session(anyString());

        Map<String, ?> cache = (Map<String, ?>) ReflectionTestUtils.getField(security, "sessionCache");
        assertThat(cache).hasSize(1);
        assertThat(cache.keySet().iterator().next()).doesNotContain("test-token");
        assertThat(cache.keySet().iterator().next()).hasSize(32); // SHA-256 前 16 字节 hex
    }

    @Test
    @DisplayName("TTL 过期后重新校验")
    void expiredReverifies() throws Exception {
        when(client.session(anyString())).thenReturn(ApiResponse.success(null));
        // 缩短 TTL 到 50ms，等待过期后再次校验
        ReflectionTestUtils.setField(security, "sessionCacheTtlMs", 50L);
        verifySession(BEARER);
        Thread.sleep(80);
        verifySession(BEARER);
        verify(client, times(2)).session(anyString());
    }

    @Test
    @DisplayName("401 缓存（不再调 Feign）；503 不缓存（下次仍调）")
    void failureCachingPolicy() {
        // 业务码非 0 → 视为 401
        when(client.session(anyString())).thenReturn(ApiResponse.failure(401, "invalid"));
        assertThatThrownBy(() -> verifySession(BEARER))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("401");
        assertThatThrownBy(() -> verifySession(BEARER)).isInstanceOf(ResponseStatusException.class);
        verify(client, times(1)).session(anyString());

        // 换一个 token 模拟 503：FeignException 5xx
        String bearer2 = "Bearer another-token";
        reset(client);
        FeignException unavailable = mock(FeignException.class);
        when(unavailable.status()).thenReturn(503);
        when(client.session(anyString())).thenThrow(unavailable);
        assertThatThrownBy(() -> verifySession(bearer2))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("503");
        verify(client, times(1)).session(anyString());
    }

    @Test
    @DisplayName("invalidateSession 后立即重新校验")
    void invalidateForcesReverify() {
        when(client.session(anyString())).thenReturn(ApiResponse.success(null));
        verifySession(BEARER);
        security.invalidateSession(BEARER);
        verifySession(BEARER);
        verify(client, times(2)).session(anyString());
    }
}
