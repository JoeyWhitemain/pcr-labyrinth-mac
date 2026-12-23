// Compile-time declarations from Flysky701/LimingjieDesktop desktop-v2.1.2, CC BY-NC-SA 4.0. Not shipped.
package com.landosol.toolbox.labyrinth.batch

import com.landosol.toolbox.core.logging.AppLogger

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Outcome of the client-session invalidation step. */
sealed interface LabyrinthBatchInvalidationResult {
    /** [action] names the invalidation trigger used, for the checkpoint and the debug bundle. */
    data class Success(val action: String) : LabyrinthBatchInvalidationResult
    data class Failure(val message: String) : LabyrinthBatchInvalidationResult
}

/** Outcome of the network reroll requested by the batch. */
sealed interface LabyrinthBatchRerollResult {
    data class Success(val enterId: Long) : LabyrinthBatchRerollResult
    data class Failure(val message: String) : LabyrinthBatchRerollResult
}

/** Fresh server-side validation of a one-shot opening selected by the UI. */
sealed interface LabyrinthBatchReusableOpeningCheck {
    data object Valid : LabyrinthBatchReusableOpeningCheck

    /** The opening was consumed or replaced; the batch may safely fall back to its normal reroll. */
    data class Stale(val message: String) : LabyrinthBatchReusableOpeningCheck

    /** The server could not be queried, so changing or entering anything would be unsafe. */
    data class Failure(val message: String) : LabyrinthBatchReusableOpeningCheck
}

/** Result of attempting to protocol-verify and resume a paused mid-run checkpoint. */
sealed interface LabyrinthBatchResumeRunResult {
    data object Resumed : LabyrinthBatchResumeRunResult
    data class Stale(val reason: String) : LabyrinthBatchResumeRunResult
    data class Failed(val reason: String) : LabyrinthBatchResumeRunResult
}

/**
 * Ports the batch controller depends on. Each is a thin, suspendable boundary over an existing
 * component so the sequencing can be tested without capture, recognition or the network.
 */
interface LabyrinthBatchPorts {
    /** Runs the network reroll for [guildId] / [difficulty] and returns the new enterId. */
    suspend fun reroll(accountId: Long, guildId: Int, difficulty: Int): LabyrinthBatchRerollResult

    /** Re-reads the server immediately before a previously read opening is consumed. */
    suspend fun verifyReusableOpening(
        accountId: Long,
        opening: LabyrinthBatchReusableOpening,
    ): LabyrinthBatchReusableOpeningCheck

    /**
     * Re-reads the server via protocol (top + resume) before resuming an interrupted mid-run
     * checkpoint, verifying that the server still holds the exact same active run.
     */
    suspend fun verifyResumableRun(
        accountId: Long,
        opening: LabyrinthBatchReusableOpening,
    ): LabyrinthBatchReusableOpeningCheck = verifyReusableOpening(accountId, opening)

    /**
     * Makes the client drop its stale local labyrinth state and navigate back to the labyrinth
     * home ready for a fresh entry. [accountId] is the batch's account, so state the reroll left
     * behind for another account is never acted on.
     */
    suspend fun invalidateClientSessionAndReturn(accountId: Long): LabyrinthBatchInvalidationResult

    /** Starts one labyrinth run. Returns a stable run id, or null if the run could not start. */
    suspend fun startRun(accountId: Long, guildId: Int, runId: String): Boolean

    /** Stops a run that the batch is abandoning (pause/stop). Capture must be left alive. */
    suspend fun stopRun(reason: String)

    suspend fun saveCheckpoint(checkpoint: LabyrinthBatchCheckpoint)
}

/** Explicit reasons the batch cannot continue; surfaced verbatim to the user. */
enum class LabyrinthBatchHaltReason {
    CAPTURE_LOST,
    ACCESSIBILITY_LOST,
    REROLL_FAILED,
    REUSABLE_OPENING_VALIDATION_FAILED,
    CLIENT_INVALIDATION_FAILED,
    RUN_START_FAILED,
    FATAL_RUN,
    USER_STOPPED,
}
