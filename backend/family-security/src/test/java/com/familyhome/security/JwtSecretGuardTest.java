package com.familyhome.security;

import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

/** 启动守卫：jwt-secret 为空或不足 32 字节必须 fail-fast，避免弱密钥/空密钥静默上线。 */
class JwtSecretGuardTest {

    private static void initializeWith(String secret) {
        ServiceSecurity security = new ServiceSecurity();
        ReflectionTestUtils.setField(security, "secret", secret);
        ObjectProvider<IdentityVerifier> verifier =
                org.mockito.Mockito.mock(ObjectProvider.class);
        org.mockito.Mockito.when(verifier.getIfAvailable()).thenReturn(null);
        ReflectionTestUtils.setField(security, "verifier", verifier);
        ReflectionTestUtils.invokeMethod(security, "initialize");
    }

    @Test
    @DisplayName("jwt-secret 为空：启动失败并点名 FAMILY_JWT_SECRET")
    void blankSecretFailsFast() {
        assertThatThrownBy(() -> initializeWith(""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("FAMILY_JWT_SECRET");
        assertThatThrownBy(() -> initializeWith(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("jwt-secret 为空");
    }

    @Test
    @DisplayName("jwt-secret 不足 32 字节：启动失败并报告实际长度")
    void shortSecretFailsFast() {
        assertThatThrownBy(() -> initializeWith("short-secret"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("至少 32 字节")
                .hasMessageContaining("12"); // "short-secret".getBytes().length
    }

    @Test
    @DisplayName("jwt-secret ≥32 字节：初始化通过，建造出签名 key")
    void validSecretPasses() {
        String secret = "test-jwt-secret-with-at-least-32-bytes-ok";
        assertThatCode(() -> initializeWith(secret)).doesNotThrowAnyException();
    }
}
