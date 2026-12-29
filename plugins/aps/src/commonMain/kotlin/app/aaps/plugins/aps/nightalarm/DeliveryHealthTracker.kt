package app.aaps.plugins.aps.nightalarm

/**
 * Immutable snapshot of pump delivery health derived strictly on the AAPS side
 * using phone wall-clock timestamps (never the pump's internal RTC clock) and
 * actual delivered amounts (catching the partial-delivery blind spot where
 * a driver may report `success = true` with `delivered < requested`).
 */
data class DeliveryHealthSnapshot(
    val consecutiveFailures: Int,
    val lastAttemptPartial: Boolean,
    val lastFailureKind: DeliveryAttemptKind?,
    val lastFailureReason: String,
    val lastSuccessfulDeliveryMs: Long?,
    val lastPumpResponseMs: Long?,
    val lastDisconnectedMs: Long?,
    val isCurrentlyDisconnected: Boolean,
    val minutesSinceLastResponse: Double?,
    val minutesSinceLastDelivery: Double?,
    val reservoirUnits: Double?,
    val reservoirUpdatedMs: Long?,
    val reservoirInitialized: Boolean,
    val reservoirAgeMinutes: Double?
)

/**
 * Stateful software-level delivery & connection tracker for pumps whose hardware alarm flags
 * cannot be trusted (e.g. ApexPump in vibration-only mode or lithium battery sudden death).
 *
 * Thread-safety: all public methods are safe to call sequentially or guarded by caller/lock.
 */
class DeliveryHealthTracker(
    private val partialDeliveryEpsilonUnits: Double = 0.025
) {
    private var consecutiveFailures: Int = 0
    private var lastAttemptPartial: Boolean = false
    private var lastFailureKind: DeliveryAttemptKind? = null
    private var lastFailureReason: String = ""
    private var lastSuccessfulDeliveryMs: Long? = null
    private var lastPumpResponseMs: Long? = null
    private var lastDisconnectedMs: Long? = null
    private var currentlyDisconnected: Boolean = false
    private var reservoirUnits: Double? = null
    private var reservoirUpdatedMs: Long? = null
    private var reservoirInitialized: Boolean = false
    private var trackingStartedMs: Long? = null

    fun ensureStarted(nowMs: Long) {
        if (trackingStartedMs == null) {
            trackingStartedMs = nowMs
        }
    }

    /**
     * Records the outcome of an SMB or TBR attempt from `LoopPlugin`.
     *
     * Rules:
     * - Cancelled commands (`event.cancelled == true`) are ignored (deliberate user/queue drop).
     * - SMB blind spot: if `requested > 0` and `delivered < requested - epsilon`, it is treated
     *   as a **partial delivery failure** even when `success == true`.
     * - TBR failure (`!success && !enacted`) counts as a failure because `LoopPlugin` will not even
     *   attempt SMB when TBR fails.
     * - Clean success resets `consecutiveFailures` and updates wall-clock response timestamps.
     */
    fun recordDeliveryAttempt(event: EventDeliveryAttempt) {
        ensureStarted(event.timestampMs)
        if (event.cancelled) {
            return
        }

        val isPartialSmb = event.kind == DeliveryAttemptKind.SMB &&
            event.requested > 0.0 &&
            event.delivered < (event.requested - partialDeliveryEpsilonUnits)

        val isFailed = (!event.success && !event.enacted) || isPartialSmb

        if (isFailed) {
            consecutiveFailures += 1
            lastAttemptPartial = isPartialSmb
            lastFailureKind = event.kind
            lastFailureReason = when {
                isPartialSmb -> "partial:${event.delivered}/${event.requested}"
                event.comment.isNotBlank() -> event.comment
                else -> "${event.kind.name.lowercase()}_failed"
            }
            // If part of an SMB reached the pump, we know the link answered at least briefly,
            // but DO NOT reset consecutiveFailures or lastSuccessfulDeliveryMs.
            if (isPartialSmb && event.delivered > 0.0) {
                lastPumpResponseMs = event.timestampMs
            }
        } else {
            consecutiveFailures = 0
            lastAttemptPartial = false
            lastFailureKind = null
            lastFailureReason = ""
            lastPumpResponseMs = event.timestampMs
            currentlyDisconnected = false
            if (event.enacted || (event.kind == DeliveryAttemptKind.SMB && event.delivered > 0.0) || event.kind == DeliveryAttemptKind.TBR) {
                lastSuccessfulDeliveryMs = event.timestampMs
            }
        }
    }

    /**
     * Records a successful connection / handshake / live response from the pump
     * using phone wall-clock [nowMs].
     */
    fun recordPumpConnected(nowMs: Long) {
        ensureStarted(nowMs)
        currentlyDisconnected = false
        lastPumpResponseMs = nowMs
    }

    /**
     * Records a disconnect or connection timeout using phone wall-clock [nowMs].
     * Does NOT overwrite [lastPumpResponseMs], so timeout duration keeps growing accurately
     * if a lithium battery dies abruptly.
     */
    fun recordPumpDisconnected(nowMs: Long, reason: String = "") {
        ensureStarted(nowMs)
        currentlyDisconnected = true
        lastDisconnectedMs = nowMs
        if (reason.isNotBlank()) {
            lastFailureReason = reason
        }
    }

    /**
     * Records a reservoir reading from the pump driver.
     *
     * Protects against the uninitialized `0.0` default emitted before the first real `StatusV1`
     * packet: an uninitialized `0.0` (when [fromFreshConnectedPump] is false and we have never seen
     * a real reading) is ignored so we never raise a false "empty reservoir" siren on cold start.
     */
    fun recordReservoirReading(
        units: Double,
        nowMs: Long,
        fromFreshConnectedPump: Boolean
    ) {
        ensureStarted(nowMs)
        if (units.isNaN() || units.isInfinite() || units < 0.0) return

        val shouldInitialize = units > 0.0 || (fromFreshConnectedPump && reservoirInitialized)
        if (!shouldInitialize) {
            return
        }

        // Only bump the wall-clock freshness timestamp when the pump is actually connected/live
        // or the reading value changed, so a frozen cached flow after disconnect does not look fresh.
        val valueChanged = reservoirUnits == null || kotlin.math.abs((reservoirUnits ?: 0.0) - units) > 0.001
        if (fromFreshConnectedPump || valueChanged) {
            reservoirUnits = units
            reservoirUpdatedMs = nowMs
            reservoirInitialized = true
            if (fromFreshConnectedPump) {
                lastPumpResponseMs = nowMs
                currentlyDisconnected = false
            }
        }
    }

    /**
     * Resets transient failure state (e.g. for testing or manual clear after resolving hardware issue).
     */
    fun resetFailures() {
        consecutiveFailures = 0
        lastAttemptPartial = false
        lastFailureKind = null
        lastFailureReason = ""
    }

    fun snapshot(nowMs: Long): DeliveryHealthSnapshot {
        ensureStarted(nowMs)
        val referenceResponseMs = lastPumpResponseMs ?: trackingStartedMs
        val minutesSinceResp = referenceResponseMs?.let { ((nowMs - it).coerceAtLeast(0L)) / 60_000.0 }
        val minutesSinceDeliv = lastSuccessfulDeliveryMs?.let { ((nowMs - it).coerceAtLeast(0L)) / 60_000.0 }
        val reservoirAgeMin = reservoirUpdatedMs?.let { ((nowMs - it).coerceAtLeast(0L)) / 60_000.0 }

        return DeliveryHealthSnapshot(
            consecutiveFailures = consecutiveFailures,
            lastAttemptPartial = lastAttemptPartial,
            lastFailureKind = lastFailureKind,
            lastFailureReason = lastFailureReason,
            lastSuccessfulDeliveryMs = lastSuccessfulDeliveryMs,
            lastPumpResponseMs = lastPumpResponseMs,
            lastDisconnectedMs = lastDisconnectedMs,
            isCurrentlyDisconnected = currentlyDisconnected,
            minutesSinceLastResponse = minutesSinceResp,
            minutesSinceLastDelivery = minutesSinceDeliv,
            reservoirUnits = reservoirUnits,
            reservoirUpdatedMs = reservoirUpdatedMs,
            reservoirInitialized = reservoirInitialized,
            reservoirAgeMinutes = reservoirAgeMin
        )
    }
}
