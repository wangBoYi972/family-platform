package com.familyhome.api.user.service;

import com.familyhome.api.user.feign.UserFeignClient;
import com.familyhome.api.user.vo.MemberApiVO;
import com.familyhome.common.api.ApiResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * 成员信息缓存服务
 * 减少对 user-svc 的频繁调用。
 *
 * <p>缓存语义：正向成员列表与「明确不存在」是两种独立状态；下游不可用不再写入缓存，
 * 避免一次 Feign 抖动被当成业务上的「家庭不存在」持续返回 404。
 */
@Slf4j
@Service
public class MemberCacheService {

    /** 正向缓存 TTL，可通过 family.member-cache.ttl-ms 调整，默认 60s。 */
    @Value("${family.member-cache.ttl-ms:60000}")
    long cacheTtlMs = TimeUnit.SECONDS.toMillis(60);

    /** 仅「明确不存在」使用的短负缓存；TTL 远小于正向缓存，误判可快速自愈。 */
    private static final long NOT_FOUND_TTL_MS = TimeUnit.SECONDS.toMillis(10);

    /** user-svc 明确表达「家庭不存在」时的业务码；若契约调整，只改这一处。 */
    private static final int NOT_FOUND_CODE = 404;

    private static final int MAX_CACHE_SIZE = 1000;

    /** 明确不存在的家庭（短 TTL，命中返回 404）。 */
    private static final List<MemberApiVO> NEGATIVE_NOT_FOUND =
            Collections.unmodifiableList(new ArrayList<>());

    /** 下游不可用哨兵：只用于内部判定，绝不写入缓存、绝不当成业务结论返回。 */
    private static final List<MemberApiVO> NEGATIVE_UNAVAILABLE =
            Collections.unmodifiableList(new ArrayList<>());

    @Autowired
    private UserFeignClient userClient;

    // 缓存结构: householdId -> CacheEntry
    private final Map<Long, CacheEntry> cache = new ConcurrentHashMap<>();
    // 单个家庭维度的锁，防止缓存击穿
    private final Map<Long, Object> locks = new ConcurrentHashMap<>();

    /** 可控时钟，便于单测确定性地验证 TTL；生产使用系统时钟。 */
    LongSupplier clock = System::currentTimeMillis;

    /**
     * 获取家庭成员列表(带缓存)
     */
    public List<MemberApiVO> getMembers(String bearer, Long householdId) {
        long now = clock.getAsLong();
        CacheEntry entry = cache.get(householdId);
        List<MemberApiVO> fresh = freshMembers(entry, now);
        if (fresh != null) {
            log.debug("成员缓存命中,家庭ID: {}", householdId);
            return asResult(fresh);
        }

        // 双重检查锁 + 单家庭锁粒度，防止缓存击穿和并发调用
        Object lock = locks.computeIfAbsent(householdId, k -> new Object());
        synchronized (lock) {
            try {
                now = clock.getAsLong();
                entry = cache.get(householdId);
                fresh = freshMembers(entry, now);
                if (fresh != null) return asResult(fresh);

                // 缓存未命中或已过期,调用远程服务
                log.debug("成员缓存未命中,调用远程服务,家庭ID: {}", householdId);
                ApiResponse<List<MemberApiVO>> response;
                try {
                    response = userClient.members(bearer);
                } catch (RuntimeException ex) {
                    // Feign 超时/异常同样属于「不可用」，不得写入任何缓存。
                    return unavailable(entry, householdId, ex.getMessage());
                }

                if (response == null || response.code() != 0 || response.data() == null) {
                    if (response != null && response.code() == NOT_FOUND_CODE) {
                        // 只有明确的不存在才写短负缓存，防止穿透且不会长时间误 404。
                        evictIfNeeded(now);
                        cache.put(
                                householdId,
                                new CacheEntry(now, NEGATIVE_NOT_FOUND, NOT_FOUND_TTL_MS));
                        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "家庭不存在");
                    }
                    String reason = response == null ? "空响应" : response.msg();
                    return unavailable(entry, householdId, reason);
                }

                // 成功结果才更新缓存
                evictIfNeeded(now);
                cache.put(householdId, new CacheEntry(now, response.data(), cacheTtlMs));
                return response.data();
            } finally {
                // 必须按 (key, value) 条件删除：无条件 remove 会误删别的线程刚放入的锁，
                // 导致两个线程同时进入临界区、重复调用下游。
                releaseLock(householdId, lock);
            }
        }
    }

    /** 下游不可用：有非标记旧数据则回退，否则抛 503；任何情况下都不写缓存。 */
    private List<MemberApiVO> unavailable(CacheEntry entry, Long householdId, String reason) {
        if (entry != null && !isMarker(entry.members)) {
            log.warn("远程调用失败,返回过期缓存,家庭ID: {}", householdId);
            return entry.members;
        }
        log.warn("远程调用失败且不缓存,家庭ID: {},原因: {}", householdId, reason);
        throw new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE, "无法获取成员信息: " + reason);
    }

    /** 缓存命中（含短负缓存）转成业务结果。 */
    private List<MemberApiVO> asResult(List<MemberApiVO> members) {
        if (members == NEGATIVE_NOT_FOUND) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "家庭不存在");
        }
        // NEGATIVE_UNAVAILABLE 永不入缓存；防御性兜底，避免被误当成空成员列表。
        if (members == NEGATIVE_UNAVAILABLE) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "无法获取成员信息");
        }
        return members;
    }

    private boolean isMarker(List<MemberApiVO> members) {
        return members == NEGATIVE_NOT_FOUND || members == NEGATIVE_UNAVAILABLE;
    }

    /** 未命中或已过期返回 null；注意命中值本身可能是空集合，不能用 null 表示。 */
    private List<MemberApiVO> freshMembers(CacheEntry entry, long now) {
        if (entry == null) return null;
        return (now - entry.timestamp) < entry.ttlMs ? entry.members : null;
    }

    /**
     * 根据成员ID查找成员
     */
    public MemberApiVO getMemberById(String bearer, Long householdId, Long memberId) {
        List<MemberApiVO> members = getMembers(bearer, householdId);
        return members.stream()
                .filter(m -> m.id().equals(memberId))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "负责人必须是本家庭启用成员"));
    }

    /**
     * 清除指定家庭的缓存
     */
    public void evict(Long householdId) {
        cache.remove(householdId);
        log.debug("清除成员缓存,家庭ID: {}", householdId);
    }

    /**
     * 清除所有缓存
     */
    public void evictAll() {
        cache.clear();
        log.info("清除所有成员缓存");
    }

    /** 条件释放锁：只删自己持有的那把锁。包可见，便于单测验证语义。 */
    void releaseLock(Long householdId, Object lock) {
        locks.remove(householdId, lock);
    }

    /**
     * 缓存大小超限时清理过期项
     */
    private void evictIfNeeded(long now) {
        if (cache.size() >= MAX_CACHE_SIZE) {
            cache.entrySet().removeIf(e ->
                    (now - e.getValue().timestamp) >= e.getValue().ttlMs);
        }
    }

    private static class CacheEntry {
        final long timestamp;
        final List<MemberApiVO> members;
        final long ttlMs;

        CacheEntry(long timestamp, List<MemberApiVO> members, long ttlMs) {
            this.timestamp = timestamp;
            this.members = members;
            this.ttlMs = ttlMs;
        }
    }
}
