package com.familyhome.media.service;

import com.familyhome.media.config.LiveKitProperties;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.SecretKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 服务端主动删除 LiveKit 房间（通话结束时释放 SFU 资源）。
 *
 * <p>放服务端而非客户端：多客户端各自删房会竞态（重复删、已结束房间 404），
 * 且客户端 JoinToken 里 roomCreate 省略即 false，本就无权删房。
 *
 * <p>删房是"锦上添花"：失败只记 WARN，绝不把挂断 API 打成 500；
 * 房间空置超时本身也是 LiveKit 的兜底。
 */
@Service
public class LiveKitRoomAdmin {
    private static final Logger log = LoggerFactory.getLogger(LiveKitRoomAdmin.class);
    private static final long CLOCK_SKEW_MS = 60_000L;

    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    @Autowired private LiveKitProperties properties;

    /** 删除某通通话对应的房间；仅在 enabled && configured() 时真正发起请求。 */
    public void deleteRoom(String callId) {
        if (!properties.isEnabled() || !properties.configured()) return;
        String room = properties.roomName(callId);
        String token = roomAdminToken();
        String body;
        try {
            body = new com.fasterxml.jackson.databind.ObjectMapper()
                    .writeValueAsString(Map.of("room", room));
        } catch (Exception e) {
            log.warn("删除 LiveKit 房间序列化失败 room={}", room, e);
            return;
        }
        HttpRequest request =
                HttpRequest.newBuilder(
                                URI.create(properties.getInternalUrl().replaceAll("/$", "")
                                        + "/twirp/livekit.RoomService/DeleteRoom"))
                        .timeout(Duration.ofSeconds(2))
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build();
        try {
            HttpResponse<String> response =
                    http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            // 重复删：房间已不存在（404）视为幂等成功
            if (status >= 200 && status < 300 || status == 404) {
                log.info("删除 LiveKit 房间完成 room={} status={}", room, status);
            } else {
                log.warn("删除 LiveKit 房间失败 room={} status={}", room, status);
            }
        } catch (Exception e) {
            log.warn("删除 LiveKit 房间请求失败 room={}", room, e);
        }
    }

    /** 签 roomAdmin:true 的 VideoGrant（沿用 LiveKitTokenService 的 HS256 写法）。 */
    private String roomAdminToken() {
        SecretKey key = Keys.hmacShaKeyFor(properties.getApiSecret().getBytes(StandardCharsets.UTF_8));
        long now = System.currentTimeMillis();
        Map<String, Object> video = new LinkedHashMap<>();
        video.put("roomAdmin", true);
        return Jwts.builder()
                .issuer(properties.getApiKey())
                .claim("video", video)
                .issuedAt(new Date(now))
                .notBefore(new Date(now - CLOCK_SKEW_MS))
                .expiration(new Date(now + 60_000L))
                .signWith(key, Jwts.SIG.HS256)
                .compact();
    }
}
