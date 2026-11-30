package com.alwayside.android

internal enum class ScrollMatch { ADDED, STATIONARY, LIMIT, UNMATCHED }
internal enum class ScrollDecision { SAMPLE, ADVANCE, END, LIMIT, WAIT_FOR_OVERLAP, NO_MOVEMENT, NO_FRAME }

/** Decide when another page turn is safe. A missing frame is normal on a static display. */
internal class ScrollCapturePacing {
    var extended = false
        private set
    private var connecting = true
    private var started = 0L
    private var lastAdded = 0L
    private var matched = false
    private var uncertain = false
    private var emptyTurns = 0

    fun begin(now: Long, connecting: Boolean) {
        this.connecting = connecting
        started = now
        lastAdded = 0L
        matched = false
        uncertain = false
        if (connecting) emptyTurns = 0
    }

    fun observe(match: ScrollMatch?, now: Long, lastScroll: Long, atEnd: Boolean): ScrollDecision {
        when (match) {
            ScrollMatch.ADDED -> {
                extended = true
                matched = true
                uncertain = false
                lastAdded = now
                emptyTurns = 0
            }
            ScrollMatch.STATIONARY -> { matched = true; uncertain = false }
            ScrollMatch.UNMATCHED -> uncertain = true
            ScrollMatch.LIMIT -> return ScrollDecision.LIMIT
            null -> Unit
        }
        val elapsed = now - maxOf(started, lastAdded)
        if (uncertain) return if (elapsed >= 1600) ScrollDecision.WAIT_FOR_OVERLAP else ScrollDecision.SAMPLE
        if (connecting && !matched) return if (elapsed >= 1800) ScrollDecision.NO_FRAME else ScrollDecision.SAMPLE
        val quietFor = now - maxOf(started, lastAdded, lastScroll)
        if (atEnd) return if (quietFor >= 600 || elapsed >= 3500) ScrollDecision.END else ScrollDecision.SAMPLE
        if (quietFor >= 240 && (connecting || lastAdded != 0L)) return ScrollDecision.ADVANCE
        if (elapsed >= 1800) {
            if (lastAdded != 0L) return ScrollDecision.ADVANCE
            return if (++emptyTurns < 2) ScrollDecision.ADVANCE else ScrollDecision.NO_MOVEMENT
        }
        return ScrollDecision.SAMPLE
    }
}
