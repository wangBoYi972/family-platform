package com.familyhome.ai;

import com.familyhome.ai.client.ArchiveServiceClient;
import com.familyhome.ai.client.ContentServiceClient;
import com.familyhome.ai.client.FileServiceClient;
import com.familyhome.ai.config.AiConfigStore;
import com.familyhome.ai.config.AiProperties;
import com.familyhome.ai.dto.ChatRequest;
import com.familyhome.ai.service.AiService;
import com.familyhome.ai.service.ModelSelector;
import com.familyhome.ai.tool.ToolRegistry;
import com.familyhome.ai.tool.result.ToolResult;
import com.familyhome.ai.tool.impl.ListCalendarTool;
import com.familyhome.ai.tool.impl.ListTasksTool;
import com.familyhome.ai.tool.impl.SearchFamilyDataTool;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AiService 测试：不依赖真实模型 key，用本地 HttpServer 返回 SSE，验证流式解析与工具循环。
 */
@DisplayName("AiService")
class AiServiceTest {

    private final ObjectMapper json = new ObjectMapper();
    private HttpServer fake;
    private ExecutorService fakeExecutor;

    @BeforeEach
    void startFake() throws Exception {
        fake = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        // 慢首字节用例里第一个 handler 会 sleep；单线程默认 executor 会把后续候选请求
        // 一起堵住，导致「换模型」根本没机会发生。
        fakeExecutor = Executors.newFixedThreadPool(4);
        fake.setExecutor(fakeExecutor);
        fake.start();
    }

    @AfterEach
    void stopFake() {
        if (fake != null) fake.stop(0);
        if (fakeExecutor != null) fakeExecutor.shutdownNow();
    }

    @Test
    @DisplayName("流式输出普通回答，末尾发 done 事件")
    void streamsAnswerThenDone() {
        fake.createContext("/chat/completions", ex -> respond(ex, sse(
                delta("今天"),
                delta("天气"),
                delta("不错"),
                "[DONE]"
        )));
        List<String> events = run(service(3), "天气");
        assertThat(events).containsExactly(
                "{\"type\":\"delta\",\"text\":\"今天\"}",
                "{\"type\":\"delta\",\"text\":\"天气\"}",
                "{\"type\":\"delta\",\"text\":\"不错\"}",
                "{\"type\":\"done\"}"
        );
    }

    @Test
    @DisplayName("模型返回 tool_calls 时推送 tool 事件，附工具名")
    void emitsToolEventWhenToolCallReceived() {
        List<String> requests = new CopyOnWriteArrayList<>();
        fake.createContext("/chat/completions", ex -> {
            requests.add(readBody(ex));
            respond(ex, requests.size() == 1
                    ? toolCallStream()
                    : sse(delta("任务已清空"), "[DONE]"));
        });
        List<String> events = run(service(3), "有什么任务?");
        assertThat(events).contains("{\"type\":\"tool\",\"name\":\"list_tasks\"}");
    }

    @Test
    @DisplayName("工具轮数达上限后，不带 tools 发最后一轮")
    void stopsToolCallsAfterMaxRounds() {
        AtomicInteger round = new AtomicInteger(0);
        fake.createContext("/chat/completions", ex -> {
            int r = round.incrementAndGet();
            respond(ex, r <= 2
                    ? toolCallStream()
                    : sse(delta("我试过了"), "[DONE]"));
        });
        List<String> events = run(service(2), "查一下");
        long toolEvents = events.stream().filter(e -> e.contains("\"type\":\"tool\"")).count();
        assertThat(toolEvents).isEqualTo(2);
    }

    @Test
    @DisplayName("配置未启用时抛 503")
    void throws503WhenDisabled() {
        AiProperties properties = props(false, null, null, null, null, 3, false);
        AiService service = new AiService(properties, new AiConfigStore(json, properties),
                mockRegistry(), new ModelSelector(properties));
        assertThatThrownBy(() -> run(service, "测试"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("503");
    }

    @Test
    @DisplayName("模型返回非流式 tool_calls 也能解析")
    void parsesNonStreamingToolCalls() {
        fake.createContext("/chat/completions", ex -> respond(ex,
                "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"tool_calls\":[{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"list_calendar\",\"arguments\":\"{}\"}}]}}]}"
        ));
        List<String> events = run(service(3), "有什么安排");
        assertThat(events).contains("{\"type\":\"tool\",\"name\":\"list_calendar\"}");
    }

    @Test
    @DisplayName("对话历史超长时只保留最近 20 条，再加一条系统提示")
    void truncatesHistoryToLimit() {
        List<String> bodies = new CopyOnWriteArrayList<>();
        fake.createContext("/chat/completions", ex -> {
            bodies.add(readBody(ex));
            respond(ex, sse(delta("好"), "[DONE]"));
        });
        AiService service = service(3);
        List<ChatRequest.Message> history = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            history.add(new ChatRequest.Message("user", "消息" + i));
        }
        service.chat(history, "Bearer test", e -> {});
        JsonNode body = json(bodies.get(0));
        int sent = body.path("messages").size();
        assertThat(sent).isEqualTo(21); // system + 最近 20 条
    }

    @Test
    @DisplayName("首选模型 403 access_denied 时自动降级到候选模型")
    void fallsBackWhenPreferredModelDenied() {
        List<String> asked = new CopyOnWriteArrayList<>();
        fake.createContext("/chat/completions", ex -> {
            String model = json(readBody(ex)).path("model").asText("");
            asked.add(model);
            if ("qwen-plus".equals(model)) fail(ex, 403, "access_denied");
            else respond(ex, sse(delta("备用回答"), "[DONE]"));
        });

        List<String> events = new ArrayList<>();
        noToolsService("qwen-plus", "qwen-flash")
                .chat(List.of(new ChatRequest.Message("user", "hi")), "Bearer user-token", events::add);

        assertThat(asked).containsExactly("qwen-plus", "qwen-flash");
        assertThat(events).contains("{\"type\":\"delta\",\"text\":\"备用回答\"}", "{\"type\":\"done\"}");
    }

    @Test
    @DisplayName("401 说明 key 本身无效，不逐个候选重试，也不误导成「模型不可用」")
    void doesNotFallBackOnInvalidKey() {
        AtomicInteger calls = new AtomicInteger();
        fake.createContext("/chat/completions", ex -> {
            calls.incrementAndGet();
            fail(ex, 401, "invalid_api_key");
        });

        List<String> events = new ArrayList<>();
        noToolsService("qwen-plus", "qwen-flash")
                .chat(List.of(new ChatRequest.Message("user", "hi")), "Bearer user-token", events::add);

        assertThat(calls.get()).isEqualTo(1);
        assertThat(events).anyMatch(e -> e.contains("密钥无效"));
    }

    @Test
    @DisplayName("首 token 超预算时判该候选不可用并换模型")
    void fallsBackWhenFirstTokenTooLate() {
        AtomicInteger calls = new AtomicInteger();
        fake.createContext("/chat/completions", ex -> {
            int call = calls.incrementAndGet();
            // 响应头立即返回，把延迟放在首个 body chunk 上——这样 send() 不会被
            // header 超时干扰，测的是看门狗真正负责的「首 token 静默」场景。
            ex.sendResponseHeaders(200, 0);
            try (OutputStream os = ex.getResponseBody()) {
                if (call == 1) {
                    try {
                        Thread.sleep(600);   // 远超 100ms 首 token 预算
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                os.write(("data: " + delta("备用回答") + "\n\n").getBytes(StandardCharsets.UTF_8));
                os.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
                os.flush();
            } catch (IOException ignored) {
                // 客户端按时掐断是预期行为
            }
        });

        List<String> events = new ArrayList<>();
        serviceOf(budgetProps(100L, 30_000L, 3, "qwen-flash"))
                .chat(List.of(new ChatRequest.Message("user", "hi")), "Bearer t", events::add);

        assertThat(calls.get()).isEqualTo(2);
        assertThat(events).contains("{\"type\":\"delta\",\"text\":\"备用回答\"}", "{\"type\":\"done\"}");
    }

    @Test
    @DisplayName("模型持续输出不结束时仍在总预算内收尾，不会挂死")
    void stopsAtTotalBudget() {
        fake.createContext("/chat/completions", ex -> {
            // chunked 响应：保持流打开，看门狗到点关闭客户端连接应让 readLine 醒来
            ex.sendResponseHeaders(200, 0);
            try (OutputStream os = ex.getResponseBody()) {
                for (int i = 0; i < 60; i++) {
                    os.write(("data: " + delta("啊") + "\n\n").getBytes(StandardCharsets.UTF_8));
                    os.flush();
                    Thread.sleep(50);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException ignored) {
                // 客户端按时掐断连接是预期行为
            }
        });

        List<String> events = new ArrayList<>();
        long start = System.currentTimeMillis();
        serviceOf(budgetProps(100L, 400L, 3, ""))
                .chat(List.of(new ChatRequest.Message("user", "hi")), "Bearer t", events::add);
        long elapsed = System.currentTimeMillis() - start;

        assertThat(elapsed).isLessThan(3_000L);
        assertThat(events).contains("{\"type\":\"done\"}");
    }

    @Test
    @DisplayName("同一模型连续失败达阈值后熔断，后续请求不再发给它")
    void circuitBreakerSkipsModelAfterThreshold() {
        AtomicInteger preferredCalls = new AtomicInteger();
        fake.createContext("/chat/completions", ex -> {
            String model = json(readBody(ex)).path("model").asText("");
            if ("qwen-plus".equals(model)) preferredCalls.incrementAndGet();
            fail(ex, 500, "server_error");
        });
        AiService service = serviceOf(budgetProps(10_000L, 60_000L, 3, "qwen-flash"));

        for (int i = 0; i < 3; i++) run(service, "hi");
        int before = preferredCalls.get();
        run(service, "hi");

        assertThat(before).isEqualTo(3);
        assertThat(preferredCalls.get()).isEqualTo(before);
    }

    @Test
    @DisplayName("工具参数白名单：非法 status 直接失败，绝不调用下游")
    void rejectsInvalidToolArgumentBeforeDownstreamCall() {
        ContentServiceClient client = mock(ContentServiceClient.class);
        ToolRegistry registry = new ToolRegistry(List.of(new ListTasksTool(client, json)));
        registry.init();   // 手工 new 不走 @PostConstruct，需显式注册

        ToolResult result = registry.execute("list_tasks", "{\"status\":\"INVALID\"}", "Bearer t");

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("status 非法");
        verifyNoInteractions(client);
    }

    // ---- 脚手架 ----

    private AiService service(int maxToolRounds) {
        AiProperties properties = properties(true, "test-key", maxToolRounds);
        return new AiService(properties, new AiConfigStore(json, properties), mockRegistry(),
                new ModelSelector(properties));
    }

    /** 指定首选与降级候选，用于验证换模型的行为。 */
    private AiService noToolsService(String model, String fallbacks) {
        String baseUrl = "http://127.0.0.1:" + fake.getAddress().getPort();
        AiProperties properties = props(true, "test-key", baseUrl, model, fallbacks, 3, false);
        return new AiService(properties, new AiConfigStore(json, properties), mockRegistry(),
                new ModelSelector(properties));
    }

    private ToolRegistry mockRegistry() {
        ContentServiceClient contentClient = mock(ContentServiceClient.class);
        when(contentClient.listTasks(anyString(), anyString(), anyInt(), anyInt()))
                .thenReturn("{\"items\":[]}");
        when(contentClient.listCalendar(anyString(), anyInt(), anyInt()))
                .thenReturn("{\"items\":[]}");
        when(contentClient.searchDynamics(anyString(), anyString(), anyInt(), anyInt()))
                .thenReturn("{\"items\":[]}");
        when(contentClient.searchAlbums(anyString(), anyString(), anyInt(), anyInt()))
                .thenReturn("{\"items\":[]}");
        when(contentClient.searchNotices(anyString(), anyString(), anyInt(), anyInt()))
                .thenReturn("{\"items\":[]}");

        ArchiveServiceClient archiveClient = mock(ArchiveServiceClient.class);
        when(archiveClient.searchArchives(anyString(), anyString(), anyInt(), anyInt()))
                .thenReturn("{\"items\":[]}");

        FileServiceClient fileClient = mock(FileServiceClient.class);
        when(fileClient.searchFiles(anyString(), anyString(), anyInt(), anyInt()))
                .thenReturn("{\"items\":[]}");

        return new ToolRegistry(List.of(
                new ListTasksTool(contentClient, json),
                new ListCalendarTool(contentClient),
                new SearchFamilyDataTool(contentClient, archiveClient, fileClient, json)
        ));
    }

    private AiProperties properties(boolean enabled, String apiKey, int maxToolRounds) {
        String baseUrl = "http://127.0.0.1:" + fake.getAddress().getPort();
        return props(enabled, apiKey, baseUrl, "qwen-plus", null, maxToolRounds, false);
    }

    /** 统一构造 AiProperties；加固字段取缺省，方便各用例只关心自己要验证的维度。 */
    private AiProperties props(boolean enabled, String apiKey, String baseUrl, String model, String models,
                               int rounds, boolean adminWriteEnabled) {
        return new AiProperties(enabled, apiKey, baseUrl, model, models, rounds, "qwen3-asr-flash",
                null, null, null, null, tempConfig(),
                10_000L, 60_000L, 20_000L, 60_000L, 60_000L, 100_000L, 1, 3, 300, adminWriteEnabled);
    }

    /** 缩短预算以便单测快速覆盖超时与熔断，不影响生产缺省值。 */
    private AiProperties budgetProps(long firstTokenMs, long totalMs, int failureThreshold, String fallbacks) {
        String baseUrl = "http://127.0.0.1:" + fake.getAddress().getPort();
        return new AiProperties(true, "test-key", baseUrl, "qwen-plus", fallbacks, 3, "qwen3-asr-flash",
                null, null, null, null, tempConfig(),
                firstTokenMs, totalMs, 20_000L, 60_000L, 60_000L, 100_000L,
                1, failureThreshold, 300, false);
    }

    private AiService serviceOf(AiProperties properties) {
        return new AiService(properties, new AiConfigStore(json, properties), mockRegistry(),
                new ModelSelector(properties));
    }

    private String tempConfig() {
        try {
            Path config = Files.createTempFile("ai-test-settings", ".json");
            Files.deleteIfExists(config);
            return config.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private List<String> run(AiService service, String... userTexts) {
        List<ChatRequest.Message> history = new ArrayList<>();
        for (String text : userTexts) history.add(new ChatRequest.Message("user", text));
        List<String> events = new ArrayList<>();
        service.chat(history, "Bearer user-token", events::add);
        return events;
    }

    private JsonNode json(String text) {
        try {
            return json.readTree(text);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sse(String... payloads) {
        StringBuilder text = new StringBuilder();
        for (String payload : payloads) text.append("data: ").append(payload).append("\n\n");
        return text.toString();
    }

    private static String delta(String text) {
        return "{\"choices\":[{\"delta\":{\"content\":\"" + text + "\"}}]}";
    }

    private static String toolCallStream() {
        return sse(
                "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"type\":\"function\","
                        + "\"function\":{\"name\":\"list_tasks\",\"arguments\":\"\"}}]}}]}",
                "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"{\\\"stat\"}}]}}]}",
                "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"us\\\":\\\"TODO\\\"}\"}}]}}]}",
                "{\"choices\":[{\"finish_reason\":\"tool_calls\"}]}",
                "[DONE]"
        );
    }

    private static void respond(HttpExchange ex, String body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "text/event-stream");
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(200, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private static String readBody(HttpExchange ex) throws IOException {
        return new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    /** 模拟上游拒绝：带 code 的错误体，用于区分 403 access_denied 与 401 invalid_api_key。 */
    private static void fail(HttpExchange ex, int status, String code) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "application/json");
        byte[] bytes = ("{\"error\":{\"code\":\"" + code + "\",\"message\":\"nope\"}}")
                .getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }
}
