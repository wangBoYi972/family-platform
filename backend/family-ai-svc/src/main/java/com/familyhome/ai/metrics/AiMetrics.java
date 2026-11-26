package com.familyhome.ai.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * AI 可观测性埋点（与 devops 约定的契约）。
 *
 * <p>Micrometer 用点号命名，Prometheus 端点会转成下划线 + {@code _total}/{@code _seconds} 后缀。
 * 这里在构造时预热并缓存 Meter，避免每次事件都走 builder/register。
 *
 * <p>label 只放有限基数的 model / scenario / outcome / reason，
 * 绝不把 userId、householdId、clientId 放进来（会打爆 TSDB）。
 */
@Component
public class AiMetrics {

    private static final Logger log = LoggerFactory.getLogger(AiMetrics.class);

    /** 熔断状态：0=closed，1=open。由 ModelSelector 调用维护。 */
    private final ConcurrentHashMap<String, AtomicLong> circuitStates = new ConcurrentHashMap<>();

    private final MeterRegistry registry;

    @Autowired
    public AiMetrics(MeterRegistry registry) {
        this.registry = registry;
        log.info("AI 指标埋点已注册");
    }

    /** 每次模型尝试记一次，是降级率/限流率的分母。 */
    public void recordModelCall(String outcome, String scenario, String model) {
        counter("family.ai.model.call", "AI 模型调用结果",
                "outcome", outcome, "scenario", scenario, "model", safe(model)).increment();
    }

    /** 换模型事件：429 → fallback → exhausted 三者非互斥，必须单独计数。 */
    public void recordFallback(String from, String to, String reason) {
        counter("family.ai.model.fallback", "AI 模型降级次数",
                "from_model", safe(from), "to_model", safe(to), "reason", safe(reason)).increment();
    }

    /** 所有候选都失败：devops 用 increase(...[5m]) > 0 做立即告警。 */
    public void recordExhausted(String reason, String scenario) {
        counter("family.ai.model.exhausted", "AI 候选模型全部失败次数",
                "reason", safe(reason), "scenario", safe(scenario)).increment();
    }

    /** 本地限流（并发/日配额），是业务行为，只做看板不接可用性告警。 */
    public void recordQuotaReject(String reason) {
        counter("family.ai.quota.reject", "AI 本地配额拒绝次数",
                "reason", safe(reason)).increment();
    }

    /** token 用量，供成本与预算核算。 */
    public void recordTokens(long input, long output, String scenario) {
        if (input > 0) {
            counter("family.ai.tokens", "AI token 用量",
                    "direction", "input", "scenario", safe(scenario)).increment(input);
        }
        if (output > 0) {
            counter("family.ai.tokens", "AI token 用量",
                    "direction", "output", "scenario", safe(scenario)).increment(output);
        }
    }

    /** 首个非空 delta 到达的耗时；超时时调用方另记 outcome=first_token_timeout。 */
    public void recordFirstToken(long elapsedNanos, String scenario, String model) {
        timer("family.ai.first.token.duration", "AI 首 token 耗时",
                "scenario", safe(scenario), "model", safe(model))
                .record(elapsedNanos, TimeUnit.NANOSECONDS);
    }

    /** 一次对话从入口到结束的总耗时。 */
    public void recordRequest(long elapsedNanos, String scenario) {
        timer("family.ai.request.duration", "AI 请求总耗时",
                "scenario", safe(scenario)).record(elapsedNanos, TimeUnit.NANOSECONDS);
    }

    /** 熔断状态切换；Gauge 实例只注册一次，后续改原子值。 */
    public void setCircuitState(String model, boolean open) {
        String safeModel = safe(model);
        AtomicLong value = circuitStates.computeIfAbsent(safeModel, key -> {
            AtomicLong initial = new AtomicLong(0);
            Gauge.builder("family.ai.circuit.state", initial, AtomicLong::get)
                    .description("AI 模型熔断状态：0=closed，1=open")
                    .tag("model", key)
                    .register(registry);
            return initial;
        });
        value.set(open ? 1 : 0);
        if (open) {
            counter("family.ai.circuit.open", "AI 模型熔断触发次数",
                    "model", safeModel).increment();
        }
    }

    private Counter counter(String name, String description, String... tags) {
        return Counter.builder(name).description(description).tags(tags).register(registry);
    }

    private Timer timer(String name, String description, String... tags) {
        return Timer.builder(name).description(description).tags(tags).register(registry);
    }

    private static String safe(String value) {
        return value == null || value.isBlank() ? "unknown" : value;
    }
}
