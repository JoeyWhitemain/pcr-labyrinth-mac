// Adapted from Flysky701/LimingjieDesktop desktop-v2.1.2, CC BY-NC-SA 4.0.
package com.landosol.toolbox.labyrinth

import com.landosol.toolbox.labyrinth.vision.LabyrinthEntryPageState
/** One tab-switch receipt. No task waiting or extra worker thread is created. */
internal class LabyrinthBossTabReceipt(
    val sourceIndex: Int, val expectedIndex: Int, queuedAt: Long,
    timeoutMillis: Long = 4_000L,
) {
    // USB screenshot + roster recognition can take 2 seconds per sample.
    // Keep the upstream two fresh, stable, matching tab observations.
    private val timeoutMillis = timeoutMillis.coerceAtLeast(14_000L)
    private var dispatchedAt = queuedAt
    private var feedbackAfter: Long? = null
    private var phase = "DISPATCHED"
    private var lastFrameAt = Long.MIN_VALUE
    private var firstAckAt = Long.MIN_VALUE
    private var ackFrames = 0
    init { require(sourceIndex in 1..3 && expectedIndex in 1..3 && sourceIndex != expectedIndex) }

    @Synchronized fun markDispatched(at: Long) { dispatchedAt = at }
    @Synchronized fun inputFinished(at: Long) {
        feedbackAfter = maxOf(dispatchedAt, at); phase = "WAITING_ACK"
    }
    @Synchronized fun rejected() { phase = "REJECTED" }
    @Synchronized fun snapshot(active: Boolean = true) = LabyrinthBossTabDiagnostic(
        sourceIndex, expectedIndex, phase, dispatchedAt, feedbackAfter, ackFrames,
        lastFrameAt.takeIf { it != Long.MIN_VALUE }, active)

    @Synchronized fun observe(page: LabyrinthEntryPageState, stable: Boolean, index: Int?, capturedAt: Long): LabyrinthBossTabAck {
        if (phase == "ACKED") return LabyrinthBossTabAck.ACKNOWLEDGED
        if (phase == "TIMED_OUT" || phase == "REJECTED") return LabyrinthBossTabAck.TIMED_OUT
        val after = feedbackAfter ?: return LabyrinthBossTabAck.WAIT
        if (capturedAt <= after || capturedAt <= lastFrameAt) return LabyrinthBossTabAck.WAIT
        lastFrameAt = capturedAt
        // A streak that began by the deadline has a bounded window to reach 300 ms.
        if (capturedAt - after > timeoutMillis + 600L) {
            phase = "TIMED_OUT"; return LabyrinthBossTabAck.TIMED_OUT
        }
        val valid = page == LabyrinthEntryPageState.BATTLE_TEAM_SELECTION && stable && index == expectedIndex
        if (valid) {
            if (ackFrames == 0) firstAckAt = capturedAt
            ackFrames++
        } else { ackFrames = 0; firstAckAt = Long.MIN_VALUE }
        if (ackFrames >= 2 && capturedAt - firstAckAt >= 300L) {
            phase = "ACKED"; return LabyrinthBossTabAck.ACKNOWLEDGED
        }
        if (capturedAt - after >= timeoutMillis) {
            if (valid && firstAckAt - after <= timeoutMillis) {
                phase = "RECHECK_AFTER_TIMEOUT"
                return LabyrinthBossTabAck.WAIT
            }
            phase = "TIMED_OUT"; return LabyrinthBossTabAck.TIMED_OUT
        }
        return LabyrinthBossTabAck.WAIT
    }
}
