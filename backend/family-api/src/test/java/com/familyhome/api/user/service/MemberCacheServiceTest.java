package com.familyhome.api.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.familyhome.api.user.feign.UserFeignClient;
import com.familyhome.api.user.vo.MemberApiVO;
import com.familyhome.common.api.ApiResponse;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class MemberCacheServiceTest {

    @Mock UserFeignClient users;
    @InjectMocks MemberCacheService service;

    private static final long HOUSEHOLD = 101L;
    private static final String BEARER = "bearer-101";
    private long now = 1_000_000L;

    @BeforeEach
    void setUp() {
        // @Value 在纯单测里不会注入，显式设定与生产默认值一致。
        service.cacheTtlMs = 60_000L;
        service.clock = () -> now;
    }

    private static MemberApiVO member() {
        return new MemberApiVO(11L, "爸爸", "ADMIN");
    }

    private static int statusOf(Throwable ex) {
        return ((ResponseStatusException) ex).getStatusCode().value();
    }

    @Test
    @DisplayName("明确 not-found 写 10s 短负缓存：命中期间不再打下游，过期后自愈")
    void notFoundSentinelIsShortLived() {
        when(users.members(BEARER)).thenReturn(ApiResponse.failure(404, "家庭不存在"));

        assertThatThrownBy(() -> service.getMembers(BEARER, HOUSEHOLD))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(statusOf(ex)).isEqualTo(404));
        now += 9_000L;
        assertThatThrownBy(() -> service.getMembers(BEARER, HOUSEHOLD))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(statusOf(ex)).isEqualTo(404));
        verify(users, times(1)).members(BEARER);

        // 超过 10s 后重新查下游，成功即可恢复正常
        now += 2_000L;
        when(users.members(BEARER)).thenReturn(ApiResponse.success(List.of(member())));
        assertThat(service.getMembers(BEARER, HOUSEHOLD)).containsExactly(member());
        verify(users, times(2)).members(BEARER);
    }

    @Test
    @DisplayName("正向缓存 60s 内命中，过期后重新拉取")
    void positiveTtlIsSixtySeconds() {
        when(users.members(BEARER)).thenReturn(ApiResponse.success(List.of(member())));
        service.getMembers(BEARER, HOUSEHOLD);

        now += 59_000L;
        assertThat(service.getMembers(BEARER, HOUSEHOLD)).containsExactly(member());
        verify(users, times(1)).members(BEARER);

        now += 2_000L;
        assertThat(service.getMembers(BEARER, HOUSEHOLD)).containsExactly(member());
        verify(users, times(2)).members(BEARER);
    }

    @Test
    @DisplayName("下游返回失败不写缓存：恢复后立即拿到新数据，不再重复 503")
    void downstreamFailureIsNotCached() {
        when(users.members(BEARER)).thenReturn(ApiResponse.failure(500, "boom"));
        assertThatThrownBy(() -> service.getMembers(BEARER, HOUSEHOLD))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(statusOf(ex)).isEqualTo(503));

        when(users.members(BEARER)).thenReturn(ApiResponse.success(List.of(member())));
        assertThat(service.getMembers(BEARER, HOUSEHOLD)).containsExactly(member());
        verify(users, times(2)).members(BEARER);
    }

    @Test
    @DisplayName("Feign 抛异常且不缓存：有非标记 stale 时回退旧值")
    void staleFallbackOnException() {
        when(users.members(BEARER)).thenReturn(ApiResponse.success(List.of(member())));
        service.getMembers(BEARER, HOUSEHOLD);

        now += 60_001L; // 正向缓存过期，迫使重新调用下游
        when(users.members(BEARER)).thenThrow(new RuntimeException("read timeout"));
        assertThat(service.getMembers(BEARER, HOUSEHOLD)).containsExactly(member());
        verify(users, times(2)).members(BEARER);
    }

    @Test
    @DisplayName("无 stale 且下游不可用：抛 503 而不是误报 404")
    void unavailableWithoutStaleIsServiceUnavailable() {
        when(users.members(BEARER)).thenReturn(ApiResponse.failure(503, "依赖不可用"));
        assertThatThrownBy(() -> service.getMembers(BEARER, HOUSEHOLD))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(statusOf(ex)).isEqualTo(503));
    }

    @Test
    @DisplayName("条件释放锁：不会误删别的线程刚放入的锁对象")
    void conditionalLockReleaseDoesNotRemoveOtherLock() throws Exception {
        Object mine = new Object();
        Object other = new Object();
        Map<Long, Object> locks = locks();

        service.releaseLock(HOUSEHOLD, mine); // 键不存在，空操作
        locks.put(HOUSEHOLD, other);
        service.releaseLock(HOUSEHOLD, mine); // 与当前值不同，不得删除
        assertThat(locks.get(HOUSEHOLD)).isSameAs(other);

        service.releaseLock(HOUSEHOLD, other);
        assertThat(locks).isEmpty();
    }

    @Test
    @DisplayName("并发缓存击穿：同一家庭 8 个并发只调用一次下游")
    void concurrentMissCallsDownstreamOnce() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        when(users.members(BEARER)).thenAnswer(invocation -> {
            calls.incrementAndGet();
            Thread.sleep(30L);
            return ApiResponse.success(List.of(member()));
        });

        int n = 8;
        CountDownLatch ready = new CountDownLatch(n);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            List<Future<List<MemberApiVO>>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < n; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return service.getMembers(BEARER, HOUSEHOLD);
                }));
            }
            ready.await();
            start.countDown();
            for (Future<List<MemberApiVO>> f : futures) {
                assertThat(f.get()).containsExactly(member());
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(calls.get()).isEqualTo(1);
        assertThat(locks()).isEmpty();
    }

    @SuppressWarnings("unchecked")
    private Map<Long, Object> locks() throws Exception {
        Field field = MemberCacheService.class.getDeclaredField("locks");
        field.setAccessible(true);
        return (Map<Long, Object>) field.get(service);
    }
}
