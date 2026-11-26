package com.familyhome.gateway;

import static org.assertj.core.api.Assertions.*;

import com.familyhome.gateway.auth.GatewayAuthProperties;
import com.familyhome.gateway.auth.JwtAuthenticationFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 网关 JWT 守卫：短密钥启动失败；32+ 字节正常并缓存 key。 */
class JwtAuthGuardTest {

    private static void validateWith(String secret) {
        var props = new GatewayAuthProperties();
        props.setJwtSecret(secret);
        var filter = new JwtAuthenticationFilter();
        ReflectionTestUtils.setField(filter, "properties", props);
        ReflectionTestUtils.invokeMethod(filter, "validateKey");
    }

    @Test
    @DisplayName("短密钥/空密钥：启动失败")
    void shortSecretFailsFast() {
        assertThatThrownBy(() -> validateWith("short"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32 字节");
        assertThatThrownBy(() -> validateWith(null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("32+ 字节：启动通过且 SecretKey 已缓存")
    void validSecretPasses() {
        var props = new GatewayAuthProperties();
        props.setJwtSecret("gateway-test-secret-at-least-32-bytes-ok");
        var filter = new JwtAuthenticationFilter();
        ReflectionTestUtils.setField(filter, "properties", props);
        ReflectionTestUtils.invokeMethod(filter, "validateKey");
        assertThat(ReflectionTestUtils.getField(filter, "cachedKey")).isNotNull();
    }
}
