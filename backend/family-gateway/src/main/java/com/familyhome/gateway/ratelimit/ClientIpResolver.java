package com.familyhome.gateway.ratelimit;

import java.net.InetAddress;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 限流用的客户端 IP 判定（纯逻辑，便于单测）。
 *
 * <p>只有直连地址（remoteAddress）命中可信代理白名单时，才采信 X-Forwarded-For / X-Real-IP；
 * 否则一律忽略这些客户端可控的头，避免伪造 IP 绕过限流。白名单为空 = 完全不采信代理头。
 */
@Component
public class ClientIpResolver {
    /** 支持精确 IP 与 CIDR；为空条目忽略。 */
    private final List<String> trustedProxies;

    public ClientIpResolver(
            @org.springframework.beans.factory.annotation.Value("${family.gateway.trusted-proxies:}")
                    String trustedProxies) {
        this.trustedProxies = trustedProxies == null ? List.of()
                : java.util.Arrays.stream(trustedProxies.split(","))
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .toList();
    }

    /**
     * @param remoteAddress 直连对端 IP（socket 层，不可伪造）
     * @param forwardedFor  X-Forwarded-For 头（可含多跳）
     * @param realIp        X-Real-IP 头
     * @return 用于限流的键
     */
    public String resolve(String remoteAddress, String forwardedFor, String realIp) {
        String remote = remoteAddress == null ? "unknown" : remoteAddress;
        if (!isTrusted(remote)) return remote;

        // 可信代理才采信其追加的 XFF：取最右侧未被信任的边缘地址。
        if (forwardedFor != null && !forwardedFor.isBlank()) {
            var parts = forwardedFor.split(",");
            for (int i = parts.length - 1; i >= 0; i--) {
                String candidate = parts[i].trim();
                if (!candidate.isEmpty() && !isTrusted(candidate)) return candidate;
            }
        }
        if (realIp != null && !realIp.isBlank() && !isTrusted(realIp.trim())) return realIp.trim();
        return remote;
    }

    private boolean isTrusted(String ip) {
        if (ip == null || ip.isBlank()) return false;
        for (String rule : trustedProxies) {
            if (rule.equals(ip)) return true;
            if (rule.contains("/") && inCidr(ip, rule)) return true;
        }
        return false;
    }

    private static boolean inCidr(String ip, String cidr) {
        try {
            String[] parts = cidr.split("/");
            int prefix = Integer.parseInt(parts[1]);
            byte[] addr = InetAddress.getByName(ip).getAddress();
            byte[] network = InetAddress.getByName(parts[0]).getAddress();
            if (addr.length != network.length) return false;
            int fullBytes = prefix / 8;
            int bits = prefix % 8;
            for (int i = 0; i < fullBytes; i++) if (addr[i] != network[i]) return false;
            if (bits == 0) return true;
            int mask = 0xFF << (8 - bits);
            return (addr[fullBytes] & mask) == (network[fullBytes] & mask);
        } catch (Exception e) {
            return false;
        }
    }
}
