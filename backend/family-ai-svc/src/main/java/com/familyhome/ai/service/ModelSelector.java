package com.familyhome.ai.service;

import com.familyhome.ai.config.AiProperties;
import com.familyhome.ai.metrics.AiMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 模型选择：首选失败后按候选顺序换下一个；连续失败的模型熔断一段时间。
 *
 * <p>这是「auto」的本地实现。DashScope 的 OpenAI 兼容端点不接受 {@code model=auto}
 * （返回 403 access_denied，与「模型不存在」的 404 是两种错误），所以自动选模型只能
 * 在客户端侧做：依次尝试，谁先成功就用谁。
 *
 * <p>候选顺序 = 上次成功的模型 → 配置的首选 → 降级列表。把上次成功的挪到最前，
 * 是为了避免每轮对话都先撞一次 403 再降级——那会白白多一次往返和一条告警日志。
 *
 * <p>熔断状态是本进程内的：多副本各自计数。这是刻意的取舍——避免为 AI 再引入 Redis
 * 依赖；代价是某副本熔断时另一副本仍可能尝试该模型，属于可接受的概率。
 */
@Component
public class ModelSelector {

    private static final Logger log = LoggerFactory.getLogger(ModelSelector.class);

    /** 没配 {@code family.ai.models} 时用这套顺序：质量相近、可用性互不重叠。 */
    private static final String DEFAULT_FALLBACKS = "qwen-flash,qwen-max,qwen-long";

    private final AiProperties properties;
    private final AiMetrics metrics;

    /** 上次成功的模型；null 表示还没成功过。 */
    private volatile String preferred;

    private final ConcurrentHashMap<String, AtomicInteger> failures = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicLong> openUntil = new ConcurrentHashMap<>();

    public ModelSelector(AiProperties properties) {
        this(properties, null);
    }

    @Autowired
    public ModelSelector(AiProperties properties, AiMetrics metrics) {
        this.properties = properties;
        this.metrics = metrics;
    }

    /** 本轮要依次尝试的模型，首项优先；已熔断的被剔除，可能返回空列表。 */
    public List<String> candidates() {
        LinkedHashSet<String> ordered = new LinkedHashSet<>();
        String lastGood = preferred;
        if (lastGood != null && !lastGood.isBlank()) ordered.add(lastGood);
        ordered.add(properties.model());
        String extra = properties.models() == null || properties.models().isBlank()
                ? DEFAULT_FALLBACKS
                : properties.models();
        for (String item : extra.split(",")) {
            if (!item.isBlank()) ordered.add(item.trim());
        }
        long now = System.currentTimeMillis();
        List<String> available = new ArrayList<>();
        for (String model : ordered) {
            AtomicLong until = openUntil.get(model);
            if (until != null && until.get() > now) continue;
            available.add(model);
        }
        return List.copyOf(available);
    }

    /** 记录一次成功：后续优先用它，并清零该模型的失败计数与熔断状态。 */
    public void markSuccess(String model) {
        if (model == null || model.isBlank()) return;
        AtomicInteger count = failures.get(model);
        if (count != null) count.set(0);
        AtomicLong until = openUntil.get(model);
        if (until != null && until.get() > 0) {
            until.set(0);
            if (metrics != null) metrics.setCircuitState(model, false);
        }
        if (model.equals(preferred)) return;
        if (preferred == null) {
            log.info("AI 模型：{}", model);
        } else {
            log.info("AI 模型切换到 {}（上一个 {} 不可用或被限流）", model, preferred);
        }
        preferred = model;
    }

    /**
     * 记录一次失败；连续失败达到阈值即熔断。
     *
     * <p>401 走 {@link #markCredentialInvalid()}，不计入模型失败——那是 key 的问题，
     * 换哪个模型都不会好，熔断模型只会掩盖真正原因。
     */
    public void markFailure(String model) {
        if (model == null || model.isBlank()) return;
        AtomicInteger count = failures.computeIfAbsent(model, key -> new AtomicInteger());
        int times = count.incrementAndGet();
        if (times < properties.circuitFailureThreshold()) return;
        AtomicLong until = openUntil.computeIfAbsent(model, key -> new AtomicLong());
        long previous = until.get();
        until.set(System.currentTimeMillis() + properties.circuitOpenSeconds() * 1000L);
        if (metrics != null) metrics.setCircuitState(model, true);
        if (previous <= System.currentTimeMillis()) {
            log.warn("AI 模型 {} 连续失败 {} 次，熔断 {} 秒",
                    model, times, properties.circuitOpenSeconds());
        }
    }

    /** 密钥无效：立即终止候选遍历，不熔断任何模型。 */
    public void markCredentialInvalid() {
        log.warn("AI 模型密钥无效，跳过剩余候选");
    }

    /** 当前优先使用的模型，供管理端回显。 */
    public String current() {
        String lastGood = preferred;
        return lastGood == null || lastGood.isBlank() ? properties.model() : lastGood;
    }

    /** 展示用的候选清单（不含缓存影响，按配置顺序）。 */
    public List<String> configured() {
        LinkedHashSet<String> ordered = new LinkedHashSet<>();
        ordered.add(properties.model());
        String extra = properties.models() == null || properties.models().isBlank()
                ? DEFAULT_FALLBACKS
                : properties.models();
        for (String item : extra.split(",")) {
            if (!item.isBlank()) ordered.add(item.trim());
        }
        return new ArrayList<>(ordered);
    }

    /** 测试用：该模型是否处于熔断状态。 */
    boolean isCircuitOpen(String model) {
        AtomicLong until = openUntil.get(model);
        return until != null && until.get() > System.currentTimeMillis();
    }
}
