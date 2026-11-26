package com.familyhome.ai.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * AI 助手配置。key 一律走环境变量，绝不写进仓库；enabled=false（缺省）时接口返回 503，
 * 客户端按「能力未配置」提示，与微信订阅消息同一套待凭证套路。
 *
 * <p>超时/预算字段是加固项：历史调用点（含现有测试）只传前 12 项，保留同签名的便捷构造器，
 * 新字段在 compact constructor 里补缺省值，避免破坏已有调用。
 */
@ConfigurationProperties(prefix = "family.ai")
public record AiProperties(
        boolean enabled,
        String apiKey,
        String baseUrl,
        String model,
        /**
         * 降级候选模型，逗号分隔。{@code model} 是首选，这里按顺序兜底。
         *
         * <p>用它代替「auto」：DashScope 的 OpenAI 兼容端点不认 {@code model=auto}
         * （返回 403 access_denied），所以自动选择只能在客户端侧按顺序尝试实现。
         * 留空则使用内置顺序（qwen-flash → qwen-max → qwen-long）。
         */
        String models,
        /** 单次对话允许的工具调用轮数上限，防模型陷入循环查个不停。 */
        Integer maxToolRounds,
        /** 语音转写模型（OpenAI 兼容 chat/completions 协议，输入为 input_audio）。 */
        String asrModel,
        /** 下游服务地址（local 直连各服务端口，生产走内网地址）。 */
        String contentUrl,
        String fileUrl,
        String archiveUrl,
        String userUrl,
        /** 管理端保存的运行时设置落盘位置；缺省 .local/ai-settings.json。 */
        String configFile,
        /** 首 token 预算：超时即判定该候选不可用并换模型。 */
        long firstTokenTimeoutMs,
        /** 全局总预算：跨所有工具轮次与所有候选。 */
        long totalTimeoutMs,
        /** 单次模型 HTTP 调用超时。 */
        long perCallTimeoutMs,
        /** 单段录音转写超时（原 180s 过长，占用容器线程）。 */
        long asrTimeoutMs,
        /** 纪要生成超时（原 90s）。 */
        long minutesTimeoutMs,
        /** 每用户每日 token 预算，超出返回 429。 */
        long dailyTokenBudget,
        /** 每用户并发对话数。 */
        int maxConcurrentPerUser,
        /** 连续失败多少次后熔断模型。 */
        int circuitFailureThreshold,
        /** 熔断持续时间（秒）。 */
        int circuitOpenSeconds,
        /** 是否允许管理端把 API key 写入本机文件；生产必须为 false（env-only）。 */
        boolean adminWriteEnabled) {

    public static final long DEFAULT_FIRST_TOKEN_TIMEOUT_MS = 10_000L;
    public static final long DEFAULT_TOTAL_TIMEOUT_MS = 60_000L;
    public static final long DEFAULT_PER_CALL_TIMEOUT_MS = 20_000L;
    public static final long DEFAULT_ASR_TIMEOUT_MS = 60_000L;
    public static final long DEFAULT_MINUTES_TIMEOUT_MS = 60_000L;
    public static final long DEFAULT_DAILY_TOKEN_BUDGET = 100_000L;
    public static final int DEFAULT_MAX_CONCURRENT_PER_USER = 1;
    public static final int DEFAULT_CIRCUIT_FAILURE_THRESHOLD = 3;
    public static final int DEFAULT_CIRCUIT_OPEN_SECONDS = 300;

    public AiProperties {
        if (baseUrl == null || baseUrl.isBlank()) baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1";
        if (model == null || model.isBlank()) model = "qwen-plus";
        if (models == null) models = "";
        if (maxToolRounds == null || maxToolRounds < 1) maxToolRounds = 3;
        if (asrModel == null || asrModel.isBlank()) asrModel = "qwen3-asr-flash";
        if (configFile == null || configFile.isBlank()) configFile = ".local/ai-settings.json";
        // 0 表示配置未绑定（Spring 对未配置的基本类型注入 0），一律回落到安全缺省
        if (firstTokenTimeoutMs <= 0) firstTokenTimeoutMs = DEFAULT_FIRST_TOKEN_TIMEOUT_MS;
        if (totalTimeoutMs <= 0) totalTimeoutMs = DEFAULT_TOTAL_TIMEOUT_MS;
        if (perCallTimeoutMs <= 0) perCallTimeoutMs = DEFAULT_PER_CALL_TIMEOUT_MS;
        if (asrTimeoutMs <= 0) asrTimeoutMs = DEFAULT_ASR_TIMEOUT_MS;
        if (minutesTimeoutMs <= 0) minutesTimeoutMs = DEFAULT_MINUTES_TIMEOUT_MS;
        if (dailyTokenBudget <= 0) dailyTokenBudget = DEFAULT_DAILY_TOKEN_BUDGET;
        if (maxConcurrentPerUser <= 0) maxConcurrentPerUser = DEFAULT_MAX_CONCURRENT_PER_USER;
        if (circuitFailureThreshold <= 0) circuitFailureThreshold = DEFAULT_CIRCUIT_FAILURE_THRESHOLD;
        if (circuitOpenSeconds <= 0) circuitOpenSeconds = DEFAULT_CIRCUIT_OPEN_SECONDS;
    }
}
