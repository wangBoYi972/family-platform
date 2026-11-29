package com.familyhome.iot.service.impl;

import com.familyhome.iot.service.IotWebSocketService;
import com.familyhome.iot.service.IotDeviceService;
import com.familyhome.iot.service.IotHubService;
import com.familyhome.iot.util.HubUrlValidator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * WebSocket 连接服务实现
 *
 * 维持到 Home Assistant 的 WebSocket 连接，接收 state_changed 事件
 */
@Slf4j
@Service
public class IotWebSocketServiceImpl implements IotWebSocketService {

  private final Map<Long, WebSocket> wsConnections = new ConcurrentHashMap<>();
  private final HttpClient httpClient;

  @Autowired
  private IotHubService hubService;

  @Autowired
  private IotDeviceService deviceService;

  @Autowired
  private com.familyhome.iot.config.IotConfig iotConfig;

  @Autowired
  private com.familyhome.iot.util.HubUrlValidator hubUrlValidator;

  public IotWebSocketServiceImpl() {
    this.httpClient = HttpClient.newHttpClient();
  }

  @Override
  public void connect(Long householdId) throws Exception {
    // 检查是否已有可用连接：失效连接要清掉，否则永远不会重连
    WebSocket existing = wsConnections.get(householdId);
    if (existing != null) {
      if (!existing.isInputClosed()) {
        log.debug("家庭 {} 已连接", householdId);
        return;
      }
      wsConnections.remove(householdId);
      log.info("家庭 {} 的中枢 WebSocket 连接已失效，准备重连", householdId);
    }

    var hub = hubService.getHubInternal(householdId);
    if (hub == null) {
      throw new RuntimeException("中枢未配置");
    }

    String wsUrl = hub.getBaseUrl()
        .replaceAll("^https?://", "")  // 移除协议头
        .replaceAll("/$", "");         // 移除尾部斜杠

    // 与 HTTP 侧共用同一套地址校验：私网放行 + 远程白名单精确匹配，
    // 否则通过 /hub/test 校验的远程中枢（如 Tailscale / HA Cloud）实时链路永远建不起来。
    if (!hubUrlValidator.isAllowed(hub.getBaseUrl())) {
      throw new IllegalArgumentException("WebSocket 地址不安全");
    }

    // 保留原协议语义：https 中枢必须走 wss，避免把令牌明文发送
    boolean secure = hub.getBaseUrl().toLowerCase().startsWith("https://");
    String fullWsUrl = (secure ? "wss://" : "ws://") + wsUrl + "/api/websocket";

    log.info("正在连接家庭 {} 的中枢 WebSocket: {}", householdId, fullWsUrl);

    // 连接关闭/出错时从注册表移除，使下次 connect() 能重连
    Runnable onClosed = () -> {
      wsConnections.remove(householdId);
      deviceService.markHubOffline(householdId);
    };
    WebSocket.Listener listener = new IotWebSocketListener(householdId, hub.getAccessToken(), deviceService, onClosed);

    CompletableFuture<WebSocket> cf = httpClient.newWebSocketBuilder()
        .buildAsync(URI.create(fullWsUrl), listener);

    try {
      // 用配置的连接超时，避免中枢不可达时无限期挂起启动线程
      int timeout = Math.max(1, iotConfig.getWsTimeout());
      WebSocket ws;
      try {
        ws = cf.get(timeout, TimeUnit.SECONDS);
      } catch (TimeoutException te) {
        cf.cancel(true);
        throw new IllegalStateException("连接中枢 WebSocket 超时（" + timeout + "s）", te);
      }
      wsConnections.put(householdId, ws);
      log.info("家庭 {} 的中枢 WebSocket 已连接", householdId);
    } catch (Exception e) {
      log.error("WebSocket 连接失败: householdId={}", householdId, e);
      throw e;
    }
  }

  @Override
  public void disconnect(Long householdId) {
    WebSocket ws = wsConnections.get(householdId);
    if (ws != null) {
      ws.sendClose(WebSocket.NORMAL_CLOSURE, "close");
      wsConnections.remove(householdId);
      log.info("家庭 {} 的 WebSocket 已断开", householdId);

      // 标记中枢离线
      deviceService.markHubOffline(householdId);
    }
  }

  @Override
  public boolean isConnected(Long householdId) {
    return wsConnections.containsKey(householdId);
  }
}

/**
 * WebSocket 事件监听器
 */
@Slf4j
class IotWebSocketListener implements WebSocket.Listener {

  private final Long householdId;
  private final String accessToken;
  private final IotDeviceService deviceService;
  private final ObjectMapper objectMapper;
  private final Runnable onClosed;

  public IotWebSocketListener(Long householdId, String accessToken, IotDeviceService deviceService,
                              Runnable onClosed) {
    this.householdId = householdId;
    this.accessToken = accessToken;
    this.deviceService = deviceService;
    this.objectMapper = new ObjectMapper();
    this.onClosed = onClosed;
  }

  @Override
  public void onOpen(WebSocket webSocket) {
    log.info("WebSocket 连接已打开：家庭 {}", householdId);
    // 发送认证信息
    try {
      String auth = objectMapper.writeValueAsString(
          Map.of("type", "auth", "access_token", accessToken)
      );
      webSocket.sendText(auth, true);
    } catch (Exception e) {
      log.error("发送认证信息失败", e);
      webSocket.abort();
    }
  }

  @Override
  public CompletableFuture<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
    try {
      JsonNode msg = objectMapper.readTree(data.toString());
      String type = msg.path("type").asText();

      if ("auth_ok".equals(type)) {
        log.info("WebSocket 认证成功：家庭 {}", householdId);
        // 订阅事件
        String subscribe = objectMapper.writeValueAsString(
            Map.of("id", 1, "type", "subscribe_events", "event_type", "state_changed")
        );
        webSocket.sendText(subscribe, true);
      } else if ("event".equals(type)) {
        // 处理状态变化事件
        processStateChange(msg);
      }
    } catch (Exception e) {
      log.error("处理 WebSocket 消息失败", e);
    }
    return CompletableFuture.completedFuture(null);
  }

  @Override
  public CompletableFuture<?> onBinary(WebSocket webSocket, java.nio.ByteBuffer data, boolean last) {
    return CompletableFuture.completedFuture(null);
  }

  @Override
  public CompletableFuture<?> onClose(WebSocket webSocket, int statusCode, String reason) {
    log.warn("WebSocket 已关闭：家庭 {}，原因: {}", householdId, reason);
    if (onClosed != null) onClosed.run();
    return CompletableFuture.completedFuture(null);
  }

  @Override
  public void onError(WebSocket webSocket, Throwable error) {
    log.error("WebSocket 错误：家庭 {}", householdId, error);
    if (onClosed != null) onClosed.run();
  }

  private void processStateChange(JsonNode msg) {
    try {
      var data = msg.path("data").path("new_state");
      if (!data.isMissingNode()) {
        String entityId = data.path("entity_id").asText();
        String state = data.path("state").asText();
        var attributes = objectMapper.convertValue(
            data.path("attributes"),
            new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {}
        );

        deviceService.updateDeviceState(householdId, entityId, state, attributes);

        log.debug("设备状态已更新：{} -> {}", entityId, state);
      }
    } catch (Exception e) {
      log.error("处理状态变化失败", e);
    }
  }
}
