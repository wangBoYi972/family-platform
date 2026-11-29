package com.familyhome.ai;

import com.familyhome.ai.metrics.AiMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** 指标契约：上游限流与本地配额分离、各事件独立计数、无高基数 label。 */
@DisplayName("AiMetrics")
class AiMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AiMetrics metrics = new AiMetrics(registry);

    @Test
    @DisplayName("上游 429 与本地配额拒绝是两个独立指标，绝不合并")
    void upstreamRateLimitAndLocalQuotaAreSeparate() {
        metrics.recordModelCall("rate_limited", "chat", "qwen-plus");
        metrics.recordQuotaReject("daily");

        assertThat(registry.find("family.ai.model.call").counter().count()).isEqualTo(1);
        assertThat(registry.find("family.ai.quota.reject").counter().count()).isEqualTo(1);
        assertThat(registry.find("family.ai.model.call").counter().getId().getTag("outcome"))
                .isEqualTo("rate_limited");
        assertThat(registry.find("family.ai.quota.reject").counter().getId().getTag("reason"))
                .isEqualTo("daily");
    }

    @Test
    @DisplayName("fallback 与 exhausted 独立计数，不与 model.call 混在一个 Counter")
    void fallbackAndExhaustedAreIndependent() {
        metrics.recordModelCall("rate_limited", "chat", "qwen-plus");
        metrics.recordFallback("qwen-plus", "qwen-flash", "rate_limited");
        metrics.recordExhausted("upstream", "chat");

        assertThat(registry.find("family.ai.model.call").counter().count()).isEqualTo(1);
        assertThat(registry.find("family.ai.model.fallback").counter().count()).isEqualTo(1);
        assertThat(registry.find("family.ai.model.exhausted").counter().count()).isEqualTo(1);
    }

    @Test
    @DisplayName("熔断 Gauge 可切换且 Meter 不重复注册")
    void circuitGaugeTogglesWithoutReregistration() {
        metrics.setCircuitState("qwen-plus", true);
        assertThat(registry.find("family.ai.circuit.state").gauge().value()).isEqualTo(1.0);
        assertThat(registry.find("family.ai.circuit.open").counter().count()).isEqualTo(1);

        metrics.setCircuitState("qwen-plus", false);
        assertThat(registry.find("family.ai.circuit.state").gauge().value()).isEqualTo(0.0);
        assertThat(registry.find("family.ai.circuit.open").counter().count()).isEqualTo(1);
    }

    @Test
    @DisplayName("token 按输入/输出方向分别计数，供成本监控")
    void tokensCountedByDirection() {
        metrics.recordTokens(1000, 200, "chat");

        assertThat(registry.find("family.ai.tokens").tag("direction", "input").counter().count())
                .isEqualTo(1000);
        assertThat(registry.find("family.ai.tokens").tag("direction", "output").counter().count())
                .isEqualTo(200);
    }

    @Test
    @DisplayName("scenario=minutes/asr 复用同组指标，且 label 无高基数字段")
    void otherScenariosReuseSameMetersWithoutHighCardinality() {
        metrics.recordModelCall("success", "minutes", "qwen-plus");
        metrics.recordModelCall("success", "asr", "qwen3-asr-flash");

        Counter minutes = registry.find("family.ai.model.call").tag("scenario", "minutes").counter();
        Counter asr = registry.find("family.ai.model.call").tag("scenario", "asr").counter();
        assertThat(minutes).isNotNull();
        assertThat(asr).isNotNull();
        assertThat(minutes.getId().getTags()).extracting(Tag::getKey)
                .doesNotContain("userId", "householdId", "clientId");
    }
}
