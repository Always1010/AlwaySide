package com.alwayside.android

internal data class ScrollTarget(val owner: String, val windowId: Int)

/** Window removal, input focus and the accessibility window list update independently. */
internal class ScrollTargetWait(private val expectedOwner: String?, private val startedAt: Long) {
    enum class Result { WAIT, READY, OTHER_APP, UNAVAILABLE }

    private var candidate: ScrollTarget? = null
    private var candidateSince = startedAt

    fun observe(target: ScrollTarget?, now: Long): Result {
        if (target != candidate) {
            candidate = target
            candidateSince = now
        }
        val stable = target != null && now - candidateSince >= POLL_MS
        val otherApp = expectedOwner != null && target?.owner != expectedOwner
        if (stable && !otherApp) return Result.READY
        if (now - startedAt < TIMEOUT_MS) return Result.WAIT
        return if (stable && otherApp) Result.OTHER_APP else Result.UNAVAILABLE
    }

    companion object {
        const val POLL_MS = 120L
        private const val TIMEOUT_MS = 2500L
    }
}
