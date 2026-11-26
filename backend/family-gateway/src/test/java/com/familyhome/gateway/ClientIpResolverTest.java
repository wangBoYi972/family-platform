package com.familyhome.gateway;

import static org.assertj.core.api.Assertions.*;

import com.familyhome.gateway.ratelimit.ClientIpResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 可信 IP 判定：白名单为空一律忽略代理头；命中白名单才采信 XFF 的可信跳。 */
class ClientIpResolverTest {

    @Test
    @DisplayName("白名单为空：忽略 XFF/X-Real-IP，用 remoteAddress")
    void noTrustedProxy() {
        var resolver = new ClientIpResolver("");
        assertThat(resolver.resolve("10.0.0.5", "1.2.3.4", "5.6.7.8")).isEqualTo("10.0.0.5");
        assertThat(resolver.resolve(null, "1.2.3.4", null)).isEqualTo("unknown");
    }

    @Test
    @DisplayName("remoteAddress 命中白名单：采信 XFF 最右侧非可信跳")
    void trustedProxyHonorsXff() {
        var resolver = new ClientIpResolver("10.0.0.5");
        assertThat(resolver.resolve("10.0.0.5", "1.2.3.4, 10.0.0.5", null)).isEqualTo("1.2.3.4");
        // 全是代理时退回 remoteAddress
        assertThat(resolver.resolve("10.0.0.5", "10.0.0.5", null)).isEqualTo("10.0.0.5");
    }

    @Test
    @DisplayName("CIDR 白名单 + 未命中 remoteAddress 时忽略伪造头")
    void cidrWhitelist() {
        var resolver = new ClientIpResolver("10.0.0.0/8");
        assertThat(resolver.resolve("10.1.2.3", "8.8.8.8", null)).isEqualTo("8.8.8.8");
        assertThat(resolver.resolve("192.168.1.9", "8.8.8.8", null)).isEqualTo("192.168.1.9");
    }
}
