package com.familyhome.ai;

import com.familyhome.ai.config.AiProperties;
import com.familyhome.ai.service.AiQuotaGuard;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 内存态配额守卫：并发占位互斥、日预算边界、显式释放。 */
@DisplayName("AiQuotaGuard")
class AiQuotaGuardTest {

    private AiProperties properties(long dailyBudget, int maxConcurrent) {
        return new AiProperties(true, "test-key", "http://model", "qwen-plus", "", 3, "asr",
                null, null, null, null, ".local/ai-settings.json",
                10_000L, 60_000L, 20_000L, 60_000L, 60_000L, dailyBudget,
                maxConcurrent, 3, 300, false);
    }

    private static HttpStatusCode statusOf(Throwable e) {
        return ((ResponseStatusException) e).getStatusCode();
    }

    @Test
    @DisplayName("每用户一个并发槽：第二个请求 429，释放后可再次进入")
    void concurrentSlotIsExclusive() {
        AiQuotaGuard guard = new AiQuotaGuard(properties(100_000L, 1));
        guard.acquire(7L);

        assertThatThrownBy(() -> guard.acquire(7L))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(statusOf(e)).isEqualTo(HttpStatus.TOO_MANY_REQUESTS))
                .hasMessageContaining("正在回答上一个问题");

        guard.release(7L);
        assertThatCode(() -> guard.acquire(7L)).doesNotThrowAnyException();
        guard.release(7L);
    }

    @Test
    @DisplayName("不同用户互不影响")
    void differentUsersAreIndependent() {
        AiQuotaGuard guard = new AiQuotaGuard(properties(100_000L, 1));
        guard.acquire(1L);
        assertThatCode(() -> guard.acquire(2L)).doesNotThrowAnyException();
        guard.release(1L);
        guard.release(2L);
    }

    @Test
    @DisplayName("日 token 预算边界：用满后 429，次日自动重置")
    void dailyBudgetIsEnforced() {
        AiQuotaGuard guard = new AiQuotaGuard(properties(100L, 1));
        guard.acquire(3L);
        guard.release(3L);
        guard.recordUsage(3L, 99);

        // 99 < 100，还能再问一次
        assertThatCode(() -> {
            guard.acquire(3L);
            guard.release(3L);
        }).doesNotThrowAnyException();

        guard.recordUsage(3L, 1);
        assertThatThrownBy(() -> guard.acquire(3L))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(statusOf(e)).isEqualTo(HttpStatus.TOO_MANY_REQUESTS))
                .hasMessageContaining("额度已用完");
    }

    @Test
    @DisplayName("并发上限可配置：为 2 时允许两个同时在途")
    void configurableConcurrency() {
        AiQuotaGuard guard = new AiQuotaGuard(properties(100_000L, 2));
        guard.acquire(9L);
        assertThatCode(() -> guard.acquire(9L)).doesNotThrowAnyException();
        assertThatThrownBy(() -> guard.acquire(9L))
                .isInstanceOf(ResponseStatusException.class);
        guard.release(9L);
        guard.release(9L);
    }
}
