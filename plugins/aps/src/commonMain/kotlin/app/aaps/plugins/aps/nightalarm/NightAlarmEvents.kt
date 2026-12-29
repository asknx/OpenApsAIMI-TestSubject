package app.aaps.plugins.aps.nightalarm

import app.aaps.core.interfaces.rx.events.Event

enum class DeliveryAttemptKind {
    SMB,
    TBR
}

/**
 * Emitted by `LoopPlugin` right after `applyTBRRequest()` / `applySMBRequest()` finishes.
 * Gives `DeliveryHealthTracker` software-level visibility into every insulin delivery attempt
 * without depending on pump-driver-specific hardware alarm flags.
 */
data class EventDeliveryAttempt(
    val kind: DeliveryAttemptKind,
    val requested: Double,
    val delivered: Double,
    val success: Boolean,
    val enacted: Boolean,
    val cancelled: Boolean,
    val timestampMs: Long,
    val comment: String = ""
) : Event()
