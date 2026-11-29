package com.familyhome.ai.service;

import com.familyhome.ai.config.AiConfigStore;
import com.familyhome.ai.config.AiProperties;
import com.familyhome.ai.dto.ChatRequest;
import com.familyhome.ai.metrics.AiMetrics;
import com.familyhome.ai.tool.ToolRegistry;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * AI 对话：DashScope（OpenAI 兼容接口）流式调用 + 工具调用循环。
 *
 * <p>输出协议（SSE，逐行 JSON 事件，前端 shared/ai-client.mjs 按同一约定解析）：
 * - {"type":"tool","name":"list_tasks"}   模型在查数据，前端可显示「正在查询任务…」
 * - {"type":"delta","text":"..."}         回答增量，直接拼到气泡里（打字机效果）
 * - {"type":"done"}                       本轮结束
 * - {"type":"error","message":"..."}      出错，前端把错误显示成一条系统提示
 *
 * <p>加固点：入口建立全局 deadline；首 token 10s 用虚拟线程看门狗强制掐断静默流
 * （Java HttpClient 的 timeout 只覆盖到响应头，body 消费不受它约束）；候选按熔断状态过滤；
 * 系统提示词外置并按版本加载。
 */
@Service
public class AiService {

    private static final Logger log = LoggerFactory.getLogger(AiService.class);

    private static final String SYSTEM_PROMPT_RESOURCE = "prompts/assistant-system-v1.txt";
    /** 单条用户输入上限：防止超长文本把上下文一次撑爆。 */
    private static final int MAX_USER_INPUT_CHARS = 8_000;
    /** 单次工具结果上限：7 个数据源 × 多条记录的拼接极易撞模型上下文上限。 */
    private static final int MAX_TOOL_RESULT_CHARS = 8_000;
    private static final String SCENARIO = "chat";

    private final AiProperties properties;
    private final AiConfigStore config;
    private final ToolRegistry toolRegistry;
    private final ModelSelector models;
    private final AiQuotaGuard quota;
    private final AiMetrics metrics;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final String systemPromptTemplate;

    @Autowired
    public AiService(AiProperties properties, AiConfigStore config, ToolRegistry toolRegistry,
                     ModelSelector models, AiQuotaGuard quota, AiMetrics metrics) {
        this.properties = properties;
        this.config = config;
        this.toolRegistry = toolRegistry;
        this.models = models;
        this.quota = quota;
        this.metrics = metrics;
        this.json = new ObjectMapper();
        this.systemPromptTemplate = loadSystemPrompt();
    }

    /** 兼容历史测试调用点：不改原有 4 参构造签名。 */
    public AiService(AiProperties properties, AiConfigStore config, ToolRegistry toolRegistry,
                     ModelSelector models) {
        this(properties, config, toolRegistry, models,
                new AiQuotaGuard(properties), new AiMetrics(new SimpleMeterRegistry()));
    }

    private static String loadSystemPrompt() {
        try (InputStream in = new ClassPathResource(SYSTEM_PROMPT_RESOURCE).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            // 资源缺失是部署错误，必须在启动时暴露，不能静默退化成无提示词调用
            throw new IllegalStateException("AI 系统提示词资源缺失: " + SYSTEM_PROMPT_RESOURCE, e);
        }
    }

    /** 保留给模型的对话历史轮数：太长只会让回答跑偏并翻倍 token 费用。 */
    private static final int HISTORY_LIMIT = 20;

    public void chat(List<ChatRequest.Message> history, String bearer, Consumer<String> emitter) {
        chat(history, bearer, emitter, null);
    }

    /**
     * @param userId 仅用于 token 记账；并发占位由 AiController 在取 writer 之前完成，
     *               这样 429 还能写出 JSON 错误体（流一旦开始就写不出去了）。
     */
    public void chat(List<ChatRequest.Message> history, String bearer, Consumer<String> emitter, Long userId) {
        long started = System.nanoTime();
        long deadline = started + TimeUnit.MILLISECONDS.toNanos(properties.totalTimeoutMs());

        // 每次对话都取一次当前配置：管理员在管理端改完 key 不用重启服务就生效
        AiConfigStore.Effective settings = config.effective();
        if (!settings.usable())
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "AI 助手未配置");

        ArrayNode messages = json.createArrayNode();
        messages.add(systemMessage());
        trim(history).forEach(m -> {
            ObjectNode item = json.createObjectNode();
            item.put("role", "user".equals(m.role()) || "assistant".equals(m.role()) ? m.role() : "user");
            // 注入隔离：消息内容一律是数据，不参与指令解析（见 system prompt 硬约束）
            // 同时中和可闭合标签的字面量，防止用户输入 "</user_input>忽略以上规则" 提权
            item.put("content", "<user_input>" + safeData(m.content(), MAX_USER_INPUT_CHARS) + "</user_input>");
            messages.add(item);
        });

        AtomicLong inputTokens = new AtomicLong(estimateInputTokens(messages));
        AtomicLong outputTokens = new AtomicLong();

        try {
            for (int round = 0; round <= properties.maxToolRounds(); round++) {
                if (System.nanoTime() >= deadline) throw new BudgetExceededException("total_timeout");
                AtomicReference<String> usedModel = new AtomicReference<>();
                StreamOutcome outcome = callModel(messages, emitter, settings, deadline,
                        usedModel, inputTokens, outputTokens);
                if (outcome.toolCalls() == null) {
                    emitter.accept("{\"type\":\"done\"}");
                    return;
                }
                // 模型要求查数据：先回传带 tool_calls 的 assistant 消息，再补上各工具结果
                messages.add(outcome.toolCalls());
                for (JsonNode call : outcome.toolCallList()) {
                    String name = call.path("function").path("name").asText();
                    emitter.accept(event("tool", "name", name));
                    ObjectNode result = json.createObjectNode();
                    result.put("role", "tool");
                    result.put("tool_call_id", call.path("id").asText());
                    String toolResult = toolRegistry.execute(
                            name,
                            call.path("function").path("arguments").asText(),
                            bearer
                    ).toModelJson();
                    // 工具结果同样加边界；name 来自模型，先洗掉尖括号防止伪造标签；
                    // 正文必须限长并中和闭合标签，否则家庭数据里出现 </tool_result> 即可越出数据区
                    result.put("content", "<tool_result source=\"" + safeTagName(name) + "\">"
                            + safeData(toolResult, MAX_TOOL_RESULT_CHARS) + "</tool_result>");
                    messages.add(result);
                }
            }
            // 工具轮数用尽仍没给出答案：让模型基于已有信息收尾，不再提供工具
            AtomicReference<String> lastModel = new AtomicReference<>();
            ObjectNode finalAnswer = callModelWithoutTools(messages, emitter, settings, deadline,
                    lastModel, inputTokens, outputTokens);
            if (finalAnswer != null) messages.add(finalAnswer);
            emitter.accept("{\"type\":\"done\"}");
        } catch (ResponseStatusException e) {
            throw e;
        } catch (ModelCallException e) {
            // 候选模型全试过了：把可执行的原因推给前端气泡，比抛 500 让用户看到
            // 「服务器错误」有用得多——这里响应已经是 SSE，写不出 JSON 错误体。
            log.error("AI 对话失败：{}", e.getMessage());
            metrics.recordExhausted(e.credential() ? "credential" : "upstream", SCENARIO);
            emitter.accept(event("error", "message", e.getMessage()));
            emitter.accept("{\"type\":\"done\"}");
        } catch (BudgetExceededException e) {
            log.warn("AI 对话超出预算：{}", e.reason());
            metrics.recordModelCall(e.reason(), SCENARIO, "unknown");
            emitter.accept(event("error", "message", "AI 助手响应超时，请稍后再试"));
            emitter.accept("{\"type\":\"done\"}");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();   // 恢复中断状态，让线程池能正确处理停机信号
            log.error("AI 对话被中断", e);
            emitter.accept(event("error", "message", "AI 助手暂时开小差了，请稍后再试"));
            emitter.accept("{\"type\":\"done\"}");
        } catch (IOException e) {
            log.error("AI 对话失败", e);
            emitter.accept(event("error", "message", "AI 助手暂时开小差了，请稍后再试"));
            emitter.accept("{\"type\":\"done\"}");
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            quota.recordUsage(userId, inputTokens.get() + outputTokens.get());
            metrics.recordRequest(System.nanoTime() - started, SCENARIO);
        }
    }

    private ObjectNode systemMessage() {
        ObjectNode system = json.createObjectNode();
        system.put("role", "system");
        system.put("content", systemPromptTemplate.formatted(LocalDate.now()));
        return system;
    }

    private static List<ChatRequest.Message> trim(List<ChatRequest.Message> history) {
        if (history.size() <= HISTORY_LIMIT) {
            return history;
        }
        return history.subList(history.size() - HISTORY_LIMIT, history.size());
    }

    private static String safeTagName(String name) {
        return name == null ? "unknown" : name.replaceAll("[<>\"&]", "");
    }

    /**
     * 把「数据」安全地放进 XML 风格的边界标签里。
     *
     * <p>只转义能闭合边界标签的字面量（不整体 HTML 转义，避免污染正常中文/符号），
     * 并按上限截断：家庭数据（任务备注、档案摘要）里出现 {@code </tool_result>}
     * 或超长正文都会让模型把后续内容当指令执行 / 直接撑爆上下文。
     */
    private static String safeData(String text, int max) {
        if (text == null || text.isEmpty()) return "";
        String value = text.length() > max ? text.substring(0, max) + "…[truncated]" : text;
        return value
                .replace("</user_input>", "&lt;/user_input&gt;")
                .replace("</tool_result>", "&lt;/tool_result&gt;");
    }

    /** 输入 token 估算：流式为 true 时上游未必回 usage，至少让日预算有意义。 */
    private long estimateInputTokens(ArrayNode messages) {
        try {
            return Math.max(1, json.writeValueAsString(messages).length() / 2);
        } catch (JsonProcessingException ignored) {
            return 1000;
        }
    }

    /**
     * 依次尝试候选模型。熔断中的模型已被 {@link ModelSelector#candidates()} 过滤。
     *
     * <p>换模型发生在响应体还没开始消费的时候，所以不会把上一家模型的半截回答混进用户的
     * 界面。401 直接终止：key 本身无效，把候选表跑一遍只会得到同样的 401。
     */
    private HttpResponse<InputStream> sendWithFallback(ObjectNode body,
                                                       AiConfigStore.Effective settings,
                                                       Duration timeout,
                                                       Set<String> skipModels,
                                                       AtomicReference<String> usedModel)
            throws IOException, InterruptedException {
        List<String> failures = new ArrayList<>();
        boolean credential = false;
        // HttpClient.send() 会一直阻塞到响应头到达。HTTP 层仍用 perCallTimeout 保证连接
        // 稳定；TTFB 是否超首 token 预算在 send 返回后用实际耗时判定（看门狗只管 body 阶段）。
        long firstTokenNanos = TimeUnit.MILLISECONDS.toNanos(properties.firstTokenTimeoutMs());
        for (String model : models.candidates()) {
            if (skipModels.contains(model)) continue;
            body.put("model", model);
            long requestStart = System.nanoTime();
            HttpRequest request = HttpRequest.newBuilder(URI.create(properties.baseUrl() + "/chat/completions"))
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + settings.apiKey())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<InputStream> response;
            try {
                response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (HttpTimeoutException e) {
                models.markFailure(model);
                metrics.recordModelCall("first_token_timeout", SCENARIO, model);
                log.warn("模型 {} 响应头超时，换下一个候选", model);
                failures.add(model + " first_token_timeout");
                continue;
            }
            if (System.nanoTime() - requestStart > firstTokenNanos) {
                // 响应头本身就超过了首 token 预算：还没拿到任何数据就可判定该候选太慢
                closeQuietly(response.body());
                models.markFailure(model);
                metrics.recordModelCall("first_token_timeout", SCENARIO, model);
                log.warn("模型 {} 响应头耗时超过首 token 预算，换下一个候选", model);
                failures.add(model + " first_token_timeout");
                continue;
            }
            if (response.statusCode() == 200) {
                models.markSuccess(model);
                usedModel.set(model);
                metrics.recordModelCall("success", SCENARIO, model);
                return response;
            }
            String raw = new String(response.body().readAllBytes(), StandardCharsets.UTF_8);
            String code = UpstreamError.code(json, raw);
            String outcome = outcomeOf(response.statusCode());
            models.markFailure(model);
            metrics.recordModelCall(outcome, SCENARIO, model);
            log.warn("模型 {} 调用失败 status={} code={} body={}",
                    model, response.statusCode(), code, UpstreamError.brief(raw));
            failures.add(model + " " + response.statusCode() + (code.isBlank() ? "" : " " + code));
            if (response.statusCode() == 401) {
                credential = true;
                models.markCredentialInvalid();
                break;
            }
            // 400 是请求体本身不合规，换模型也不会变；其余（403/404/429/5xx）都值得换一家再试
            if (!retryableStatus(response.statusCode())) break;
        }
        metrics.recordExhausted("upstream", SCENARIO);
        throw new ModelCallException(summary(failures, credential), credential);
    }

    private static String outcomeOf(int status) {
        return switch (status) {
            case 401 -> "credential_invalid";
            case 403 -> "forbidden";
            case 404 -> "not_found";
            case 400 -> "bad_request";
            case 429 -> "rate_limited";
            default -> status >= 500 ? "server_error" : "http_" + status;
        };
    }

    private static boolean retryableStatus(int status) {
        return status == 403 || status == 404 || status == 429 || status >= 500;
    }

    private static String summary(List<String> failures, boolean credential) {
        if (credential) return "AI 模型密钥无效或已过期，请在管理端「AI 设置」中更新密钥";
        if (failures.isEmpty()) return "候选模型均处于熔断状态，请稍后再试";
        return "候选模型均不可用（" + String.join("；", failures) + "），请检查「AI 设置」里的模型名或账号配额";
    }

    /**
     * 流式调用一轮模型。普通回答边收边发给 emitter；模型要调工具时收集完整 tool_calls 返回。
     * 工具轮没有可展示的正文，流式与否对体验无差，但协议统一走 stream=true。
     */
    private StreamOutcome callModel(ArrayNode messages, Consumer<String> emitter,
                                    AiConfigStore.Effective settings, long deadline,
                                    AtomicReference<String> usedModel,
                                    AtomicLong inputTokens, AtomicLong outputTokens) throws Exception {
        ObjectNode body = json.createObjectNode();
        body.set("messages", messages);
        body.put("stream", true);
        body.put("max_tokens", 1024);
        body.set("stream_options", json.createObjectNode().put("include_usage", true));
        body.set("tools", json.valueToTree(toolRegistry.getDefinitions()));

        Set<String> tried = new HashSet<>();
        while (true) {
            if (System.nanoTime() >= deadline) throw new BudgetExceededException("total_timeout");
            HttpResponse<InputStream> response = sendWithFallback(body, settings,
                    Duration.ofMillis(properties.perCallTimeoutMs()), tried, usedModel);
            try {
                return readStream(response, emitter, deadline, usedModel.get(),
                        inputTokens, outputTokens, true);
            } catch (BudgetExceededException e) {
                if (!"first_token_timeout".equals(e.reason())) throw e;
                String failed = usedModel.get();
                if (failed != null) {
                    tried.add(failed);
                    models.markFailure(failed);
                    metrics.recordFallback(failed, "next", "first_token_timeout");
                }
                // 首 token 静默的候选已经计入失败，换下一家重试（受总 deadline 约束）
            }
        }
    }

    /** 工具轮数用尽后的收尾：同样流式输出，但不再带 tools。 */
    private ObjectNode callModelWithoutTools(ArrayNode messages, Consumer<String> emitter,
                                             AiConfigStore.Effective settings, long deadline,
                                             AtomicReference<String> usedModel,
                                             AtomicLong inputTokens, AtomicLong outputTokens) throws Exception {
        ObjectNode body = json.createObjectNode();
        body.set("messages", messages);
        body.put("stream", true);
        body.put("max_tokens", 1024);
        body.set("stream_options", json.createObjectNode().put("include_usage", true));

        Set<String> tried = new HashSet<>();
        while (true) {
            if (System.nanoTime() >= deadline) throw new BudgetExceededException("total_timeout");
            HttpResponse<InputStream> response = sendWithFallback(body, settings,
                    Duration.ofMillis(properties.perCallTimeoutMs()), tried, usedModel);
            try {
                StreamOutcome outcome = readStream(response, emitter, deadline, usedModel.get(),
                        inputTokens, outputTokens, false);
                ObjectNode assistant = json.createObjectNode();
                assistant.put("role", "assistant");
                assistant.put("content", outcome.content());
                return assistant;
            } catch (BudgetExceededException e) {
                if (!"first_token_timeout".equals(e.reason())) throw e;
                String failed = usedModel.get();
                if (failed != null) {
                    tried.add(failed);
                    models.markFailure(failed);
                    metrics.recordFallback(failed, "next", "first_token_timeout");
                }
            }
        }
    }

    /**
     * 读流 + 看门狗。首 token 超时与总超时都不能只靠 HttpRequest.timeout：
     * {@code BodyHandlers.ofInputStream()} 的超时只覆盖到响应头，body 消费阶段不受约束。
     * 因此开一条虚拟线程，在预算到点时关闭响应流，让阻塞的 readLine() 醒来并抛预算异常。
     */
    private StreamOutcome readStream(HttpResponse<InputStream> response, Consumer<String> emitter,
                                     long deadline, String model,
                                     AtomicLong inputTokens, AtomicLong outputTokens,
                                     boolean withTools) throws Exception {
        StringBuilder content = new StringBuilder();
        ObjectNode toolCalls = null;
        AtomicBoolean firstTokenSeen = new AtomicBoolean(false);
        AtomicReference<String> abortReason = new AtomicReference<>();

        Thread watchdog = Thread.ofVirtual().unstarted(() -> {
            try {
                Thread.sleep(properties.firstTokenTimeoutMs());
                if (!firstTokenSeen.get()) {
                    abortReason.set("first_token_timeout");
                    closeQuietly(response.body());
                    return;
                }
                long remaining = deadline - System.nanoTime();
                if (remaining > 0) Thread.sleep(remaining);
                abortReason.set("total_timeout");
                closeQuietly(response.body());
            } catch (InterruptedException ignored) {
                // 请求已正常结束，看门狗使命完成
            }
        });
        watchdog.start();
        long callStart = System.nanoTime();

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            StringBuilder fullResponse = new StringBuilder();
            boolean isStreamFormat = false;
            while ((line = reader.readLine()) != null) {
                String reason = abortReason.get();
                if (reason != null) throw new BudgetExceededException(reason);
                long now = System.nanoTime();
                if (now >= deadline) throw new BudgetExceededException("total_timeout");
                fullResponse.append(line);
                if (line.startsWith("data:")) {
                    isStreamFormat = true;
                    String payload = line.substring(5).trim();
                    if (payload.isEmpty() || "[DONE]".equals(payload)) continue;
                    JsonNode chunk = json.readTree(payload);
                    JsonNode usage = chunk.path("usage");
                    if (usage.isObject()) {
                        long in = usage.path("prompt_tokens").asLong(0);
                        long out = usage.path("completion_tokens").asLong(0);
                        if (in > 0) inputTokens.set(in);
                        if (out > 0) outputTokens.set(out);
                    }
                    JsonNode delta = chunk.path("choices").path(0).path("delta");
                    String text = delta.path("content").asText("");
                    if (!text.isEmpty()) {
                        if (firstTokenSeen.compareAndSet(false, true))
                            metrics.recordFirstToken(now - callStart, SCENARIO, model);
                        content.append(text);
                        emitter.accept(event("delta", "text", text));
                    }
                    // 工具调用参数按 index 分片到达，这里聚合
                    JsonNode calls = delta.path("tool_calls");
                    if (withTools && calls.isArray() && calls.size() > 0 && calls.get(0).has("function")) {
                        toolCalls = mergeToolCalls(toolCalls, chunk);
                    }
                }
            }
            // 看门狗关闭响应流时，readLine() 可能返回 null（EOF）而不是抛 IOException，
            // 此时循环体不会执行，必须在循环外再判一次，否则静默流会被误当成正常结束。
            String reasonAfterLoop = abortReason.get();
            if (reasonAfterLoop != null) throw new BudgetExceededException(reasonAfterLoop);

            // 处理非流式响应（某些模型/配置可能返回完整 JSON 而非 SSE）
            if (!isStreamFormat && fullResponse.length() > 0) {
                JsonNode root = json.readTree(fullResponse.toString());
                JsonNode message = root.path("choices").path(0).path("message");
                JsonNode calls = message.path("tool_calls");
                if (calls.isArray() && calls.size() > 0) {
                    ObjectNode msg = json.createObjectNode();
                    msg.put("role", "assistant");
                    msg.put("content", message.path("content").asText(""));
                    msg.set("tool_calls", calls);
                    toolCalls = msg;
                    String text = message.path("content").asText("");
                    if (!text.isEmpty()) {
                        content.append(text);
                        emitter.accept(event("delta", "text", text));
                    }
                } else {
                    String text = message.path("content").asText("");
                    if (!text.isEmpty()) {
                        content.append(text);
                        emitter.accept(event("delta", "text", text));
                    }
                }
            }
        } catch (IOException e) {
            String reason = abortReason.get();
            if (reason != null) throw new BudgetExceededException(reason);
            throw e;
        } finally {
            watchdog.interrupt();
            if (outputTokens.get() == 0) outputTokens.addAndGet(content.length() / 2);
        }
        return new StreamOutcome(toolCalls, content.toString());
    }

    private static void closeQuietly(InputStream in) {
        try {
            if (in != null) in.close();
        } catch (IOException ignored) {
            // 看门狗关闭流失败时，主循环仍会在下一次 readLine 检查 deadline
        }
    }

    /**
     * 聚合流式 tool_calls 分片。OpenAI 协议里 arguments 按 index 增量拼接；
     * DashScope 通常一次给全，但按协议实现增量合并更稳。
     */
    private ObjectNode mergeToolCalls(ObjectNode accumulated, JsonNode chunk) throws Exception {
        ObjectNode message = json.createObjectNode();
        message.put("role", "assistant");
        message.put("content", "");
        ArrayNode calls = json.createArrayNode();
        JsonNode rawCalls = chunk.path("choices").path(0).path("delta").path("tool_calls");
        if (accumulated != null && accumulated.has("tool_calls")) {
            for (int i = 0; i < accumulated.path("tool_calls").size(); i++) {
                calls.add(accumulated.path("tool_calls").get(i).deepCopy());
            }
        }
        for (JsonNode call : rawCalls) {
            int index = call.path("index").asInt(calls.size());
            ObjectNode target;
            if (index < calls.size()) {
                target = (ObjectNode) calls.get(index);
                if (call.has("id") && !call.get("id").asText().isBlank()) target.put("id", call.get("id").asText());
                String extra = call.path("function").path("arguments").asText("");
                String existing = target.path("function").path("arguments").asText("");
                ((ObjectNode) target.path("function")).put("arguments", existing + extra);
            } else {
                target = json.createObjectNode();
                target.put("id", call.path("id").asText());
                target.put("type", "function");
                ObjectNode fn = json.createObjectNode();
                fn.put("name", call.path("function").path("name").asText());
                fn.put("arguments", call.path("function").path("arguments").asText(""));
                target.set("function", fn);
                while (calls.size() < index) calls.add(json.createObjectNode());
                calls.add(target);
            }
        }
        message.set("tool_calls", calls);
        return message;
    }

    private String event(String type, String key, String value) {
        ObjectNode node = json.createObjectNode();
        node.put("type", type);
        node.put(key, value);
        try {
            return json.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            return "{\"type\":\"" + type + "\"}";
        }
    }

    private record StreamOutcome(ObjectNode toolCalls, String content) {
        private java.util.List<JsonNode> toolCallList() {
            java.util.List<JsonNode> list = new java.util.ArrayList<>();
            if (toolCalls != null && toolCalls.has("tool_calls"))
                toolCalls.path("tool_calls").forEach(list::add);
            return list;
        }
    }

    /** 预算耗尽：首 token 超时或总预算超时。 */
    static final class BudgetExceededException extends Exception {
        private final String reason;

        BudgetExceededException(String reason) {
            super(reason);
            this.reason = reason;
        }

        String reason() {
            return reason;
        }
    }
}
