// 역할: 엔트리별 독립 TTL 및 windowId 검증 노드 캐시와 windowEventSeq 기반 루트 재사용 정책을 제공해 추가 Binder IPC 부하를 최소화합니다.
package com.example.gemgemgen.automation.android

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Short-lived node cache for specific target nodes within an active window.
 * Avoids materializing entire tree lists (.toList()) while caching frequently accessed
 * nodes (input, send, toolbar) during the 400ms settle/retry cycles.
 */
internal class AccessibilityNodeSnapshotCache(
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS
) {
    private class CacheEntry(
        val node: AccessibilityNodeInfo,
        val cachedAtMillis: Long
    )

    private var cachedWindowId: Int = -1
    private val cachedNamedNodes = mutableMapOf<String, CacheEntry>()

    fun getOrFind(
        key: String,
        root: AccessibilityNodeInfo?,
        nowMillis: Long = SystemClock.uptimeMillis(),
        find: () -> AccessibilityNodeInfo?
    ): AccessibilityNodeInfo? {
        if (root == null) {
            clear()
            return null
        }

        val windowId = runCatching { root.windowId }.getOrDefault(-1)
        if (windowId == -1 || windowId != cachedWindowId) {
            clear()
            cachedWindowId = windowId
        } else {
            val entry = cachedNamedNodes[key]
            if (entry != null) {
                val isTtlValid = nowMillis - entry.cachedAtMillis <= cacheTtlMs
                val isWindowMatching = runCatching { entry.node.windowId == windowId }.getOrDefault(false)

                if (isTtlValid && isWindowMatching) {
                    return entry.node
                } else {
                    cachedNamedNodes.remove(key)
                }
            }
        }

        val result = find()
        if (result != null) {
            cachedNamedNodes[key] = CacheEntry(result, nowMillis)
        } else {
            cachedNamedNodes.remove(key)
        }
        return result
    }

    fun invalidate(key: String) {
        cachedNamedNodes.remove(key)
    }

    fun clear() {
        cachedWindowId = -1
        cachedNamedNodes.clear()
    }

    private companion object {
        const val DEFAULT_CACHE_TTL_MS = 400L
    }
}

internal object AccessibilityRootCachePolicy {
    const val MAX_CACHE_AGE_MS = 80L

    /**
     * 윈도우 변경 이벤트 추적이 켜져 있고 직전 조회 이후 이벤트가 없으며 80ms 이내라면
     * 중복 clearCache() 및 windows Binder IPC를 생략하고 기존 루트 스냅샷을 재사용합니다.
     */
    fun canReuseCachedRoots(
        isWindowEventTrackingEnabled: Boolean,
        hasCachedRoots: Boolean,
        cachedEventSeq: Long,
        currentEventSeq: Long,
        elapsedSinceFetchMs: Long
    ): Boolean {
        if (!isWindowEventTrackingEnabled || !hasCachedRoots) return false
        if (cachedEventSeq != currentEventSeq) return false
        return elapsedSinceFetchMs in 0L..MAX_CACHE_AGE_MS
    }
}
