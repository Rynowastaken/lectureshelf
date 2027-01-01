package com.ryno.classrecorder.core

/**
 * One explicit dashboard sign-in session. Android drives this on its main thread.
 * An attempt is invalid as soon as the page, foreground state, or session changes.
 * Polling limits live here rather than in the WebView's (potentially suspended) timers.
 */
internal class PortalDashboardProbe(
    private val maxAttempts: Int = 36,
    private val windowMs: Long = 180_000,
    private val intervalMs: Long = 5_000,
    private val requestTimeoutMs: Long = 8_000
) {
    data class Ticket(val serial: Long, val expiresAt: Long)
    data class Budget(val attempts: Int, val deadline: Long, val nextAt: Long)
    enum class Completion { Ignored, Retry, Import }

    var enabled = false
        private set
    var foreground = false
        private set
    var pageReady = false
        private set
    var imported = false
        private set
    var attempts = 0
        private set
    private var deadline = 0L
    private var nextAt = 0L
    private var serial = 0L
    private var active: Ticket? = null

    fun open(budget: Budget? = null) {
        enabled = true
        pageReady = false
        imported = false
        active = null
        attempts = budget?.attempts?.coerceIn(0, maxAttempts) ?: 0
        deadline = budget?.deadline ?: 0L
        nextAt = budget?.nextAt ?: 0L
    }

    fun budget() = Budget(attempts, deadline, nextAt)

    fun close() {
        enabled = false
        updatePageReady(false)
    }

    fun updateForeground(ready: Boolean) {
        foreground = ready
        if (!ready) active = null
    }

    fun updatePageReady(ready: Boolean) {
        pageReady = ready
        if (!ready) active = null
    }

    private fun eligible() = enabled && foreground && pageReady && !imported

    fun exhausted(now: Long) = attempts >= maxAttempts || deadline != 0L && now >= deadline

    /** Null means parked until lifecycle/navigation changes or the user retries. */
    fun nextDelay(now: Long): Long? =
        if (!eligible() || active != null || exhausted(now)) null
        else (nextAt - now).coerceAtLeast(0L)

    fun begin(now: Long): Ticket? {
        if (nextDelay(now) != 0L) return null
        if (deadline == 0L) deadline = now + windowMs
        attempts++
        nextAt = now + intervalMs
        return Ticket(++serial, minOf(now + requestTimeoutMs, deadline)).also { active = it }
    }

    fun owns(ticket: Ticket) = eligible() && active == ticket

    fun complete(ticket: Ticket, valid: Boolean, now: Long): Completion {
        if (!owns(ticket)) return Completion.Ignored
        active = null
        if (valid && now < ticket.expiresAt) {
            imported = true
            return Completion.Import
        }
        return Completion.Retry
    }
}
