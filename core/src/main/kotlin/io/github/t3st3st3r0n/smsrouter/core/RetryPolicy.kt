package io.github.t3st3st3r0n.smsrouter.core

object RetryPolicy {
    private const val FIRST_MS = 10_000L

    /** No delay is ever longer. */
    const val LONGEST_MS = 3_600_000L

    /** Enough doublings to pass [LONGEST_MS], and few enough to never overflow. */
    private const val MAX_DOUBLINGS = 9

    /**
     * How long to wait after [failedAttempts] failures in a row: 10 seconds, doubled each time, up to one hour.
     * A longer delay asked by the server wins, up to the same hour.
     */
    fun delayMs(failedAttempts: Int, serverAskedMs: Long? = null): Long {
        val doublings = (failedAttempts.coerceAtLeast(1) - 1).coerceAtMost(MAX_DOUBLINGS)
        return maxOf(FIRST_MS shl doublings, serverAskedMs ?: 0).coerceAtMost(LONGEST_MS)
    }
}
