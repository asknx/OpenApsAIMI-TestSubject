package app.aaps.plugins.aps.nightalarm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeliveryHealthTrackerTest {

    private val t0 = 1_700_000_000_000L
    private val minMs = 60_000L

    @Test
    fun apexBlindSpot_partialSmbWithSuccessTrue_countsAsFailure() {
        val tracker = DeliveryHealthTracker(partialDeliveryEpsilonUnits = 0.025)
        tracker.recordDeliveryAttempt(
            EventDeliveryAttempt(
                kind = DeliveryAttemptKind.SMB,
                requested = 0.30,
                delivered = 0.05,
                success = true,
                enacted = true,
                cancelled = false,
                timestampMs = t0,
                comment = ""
            )
        )
        val snap = tracker.snapshot(t0 + minMs)
        assertEquals(1, snap.consecutiveFailures)
        assertTrue(snap.lastAttemptPartial)
        assertNull(snap.lastSuccessfulDeliveryMs)
    }

    @Test
    fun smbWithinEpsilon_countsAsSuccessAndResetsFailures() {
        val tracker = DeliveryHealthTracker(partialDeliveryEpsilonUnits = 0.025)
        tracker.recordDeliveryAttempt(
            EventDeliveryAttempt(DeliveryAttemptKind.SMB, 0.30, 0.0, false, false, false, t0, "err")
        )
        assertEquals(1, tracker.snapshot(t0).consecutiveFailures)

        tracker.recordDeliveryAttempt(
            EventDeliveryAttempt(DeliveryAttemptKind.SMB, 0.30, 0.29, true, true, false, t0 + minMs, "")
        )
        val snap = tracker.snapshot(t0 + minMs)
        assertEquals(0, snap.consecutiveFailures)
        assertFalse(snap.lastAttemptPartial)
        assertEquals(t0 + minMs, snap.lastSuccessfulDeliveryMs)
    }

    @Test
    fun tbrFailure_incrementsConsecutiveFailures() {
        val tracker = DeliveryHealthTracker()
        tracker.recordDeliveryAttempt(
            EventDeliveryAttempt(DeliveryAttemptKind.TBR, 1.5, 0.0, false, false, false, t0, "timeout")
        )
        val snap = tracker.snapshot(t0)
        assertEquals(1, snap.consecutiveFailures)
        assertEquals(DeliveryAttemptKind.TBR, snap.lastFailureKind)
    }

    @Test
    fun cancelledCommand_isIgnored() {
        val tracker = DeliveryHealthTracker()
        tracker.recordDeliveryAttempt(
            EventDeliveryAttempt(DeliveryAttemptKind.SMB, 0.30, 0.0, false, false, true, t0, "cancelled")
        )
        assertEquals(0, tracker.snapshot(t0).consecutiveFailures)
    }

    @Test
    fun disconnect_doesNotResetLastPumpResponseWallClock() {
        val tracker = DeliveryHealthTracker()
        tracker.recordPumpConnected(t0)
        tracker.recordPumpDisconnected(t0 + 10 * minMs, "ble_lost")
        val snap = tracker.snapshot(t0 + 20 * minMs)
        assertTrue(snap.isCurrentlyDisconnected)
        assertEquals(20.0, snap.minutesSinceLastResponse)
    }

    @Test
    fun reservoir_ignoresUninitializedZeroUntilRealReading() {
        val tracker = DeliveryHealthTracker()
        tracker.recordReservoirReading(units = 0.0, nowMs = t0, fromFreshConnectedPump = false)
        assertFalse(tracker.snapshot(t0).reservoirInitialized)
        assertNull(tracker.snapshot(t0).reservoirUnits)

        tracker.recordReservoirReading(units = 42.5, nowMs = t0 + minMs, fromFreshConnectedPump = true)
        val snap = tracker.snapshot(t0 + minMs)
        assertTrue(snap.reservoirInitialized)
        assertEquals(42.5, snap.reservoirUnits)
    }
}
