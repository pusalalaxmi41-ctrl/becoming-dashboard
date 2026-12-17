package com.becoming.dashboard.domain

interface MonotonicClock {
    fun nowEpochMs(): Long
    fun elapsedRealtimeMs(): Long
}

class MutableFakeClock(
    private var currentEpochMs: Long,
    private var currentElapsedMs: Long = 1_000L
) : MonotonicClock {
    override fun nowEpochMs(): Long = currentEpochMs
    override fun elapsedRealtimeMs(): Long = currentElapsedMs

    fun advanceMillis(deltaMs: Long) {
        require(deltaMs >= 0L) { "Delta must be non-negative" }
        currentEpochMs += deltaMs
        currentElapsedMs += deltaMs
    }

    fun simulateWallClockJump(newEpochMs: Long) {
        currentEpochMs = newEpochMs
    }

    fun simulateReboot(bootDurationMs: Long = 30_000L) {
        currentEpochMs += bootDurationMs
        currentElapsedMs = 500L
    }
}
