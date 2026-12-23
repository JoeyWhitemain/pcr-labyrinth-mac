// Adapted from Flysky701/LimingjieDesktop desktop-v2.1.2, CC BY-NC-SA 4.0.
// Mac policy: after combat retries, retain the current run instead of rerolling.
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

/**
 * Sequences many labyrinth runs. Owns nothing but the checkpoint.
 *
 * The controller never touches capture, never taps, and never guesses a run outcome. It reacts
 * to two inputs only: the operator (start/pause/stop) and [LabyrinthRunTerminalEvent] delivered
 * by the single-run FSM. Everything else is delegated through [LabyrinthBatchPorts].
 *
 * Every irreversible step persists the checkpoint before and after so a process restart can
 * report precisely where it stopped.
 */
class LabyrinthBatchController(
    private val ports: LabyrinthBatchPorts,
    private val clock: () -> Long = System::currentTimeMillis,
    private val runIdFactory: (LabyrinthBatchCheckpoint) -> String = { checkpoint ->
        "${checkpoint.batchId}-run${(checkpoint.runsStarted + 1).toString().padStart(3, '0')}"
    },
) {
    private val mutex = Mutex()
    // DesktopAppGraph normally falls through to start() when verification is stale.
    // A reconnect must never use that path.
    @Volatile private var resumeOnly = false
    private var trialTarget: Int? = null
    private var trialCount = 0
    private var failedNode: java.util.function.Function<LabyrinthBatchCheckpoint,Long?>? = null
    @Volatile var verifyingFailure = false
        private set
    fun allowTrialNonBoss(reader: java.util.function.Function<LabyrinthBatchCheckpoint,Long?>) {
        check(_state.value == null)
        failedNode = reader
    }
    private suspend fun retryFailedTrial(record: LabyrinthBatchCheckpoint): Boolean {
        val reader = failedNode ?: return false
        val enter = record.currentEnterId ?: return false
        val guild = record.currentGuildId ?: return false
        if (trialTarget == null || record.currentRunOutcome != LabyrinthRunOutcome.FAILED_MAX_RETRY ||
            record.currentRunId == null || record.currentRunId != record.lastRecordedRunId ||
            record.activeGoal?.isSatisfied != false || record.activeGoal?.guildId != guild) return false
        fun hold(reason: String): Boolean {
            AppLogger.INSTANCE.i("LabyrinthBatch","非首领战续跑暂停：$reason，保留本局",null)
            return false
        }
        val block = reader.apply(record) ?: return hold("原路线未确认非首领节点")
        val opening = LabyrinthBatchReusableOpening(enter,guild,record.currentDifficulty)
        val verified = try {
            verifyingFailure = true
            ports.verifyResumableRun(record.accountId,opening)
        } finally { verifyingFailure = false }
        currentCoroutineContext().ensureActive()
        if (verified !is LabyrinthBatchReusableOpeningCheck.Valid)
            return hold(if (verified is LabyrinthBatchReusableOpeningCheck.Stale) "服务端对局不匹配" else "服务端核验失败")
        if (block != reader.apply(record)) return hold("核验后节点变化")
        AppLogger.INSTANCE.i("LabyrinthBatch","限次续跑：已核验同一非首领战败节点 #$block，失败不计通关，重新筛图",null)
        runCycle(record.advanceGoal(clock()))
        return true
    }
    @JvmOverloads fun limitTrial(count: Int = 3) {
        require(count in 1..3)
        val prior = requireNotNull(_state.value)
        check(prior.stage == LabyrinthBatchStage.PAUSED && trialTarget == null)
        trialCount = count
        trialTarget = prior.goals.sumOf { it.completedCount } + count
    }
    private class RerollStoppedByBatch : CancellationException()
    @Volatile
    private var activeRerollJob: Job? = null
    private val _state = MutableStateFlow<LabyrinthBatchCheckpoint?>(null)
    val state: StateFlow<LabyrinthBatchCheckpoint?> = _state.asStateFlow()

    private val _haltReason = MutableStateFlow<LabyrinthBatchHaltReason?>(null)
    val haltReason: StateFlow<LabyrinthBatchHaltReason?> = _haltReason.asStateFlow()

    /**
     * Starts a fresh batch. By default the first cycle rerolls immediately. When the caller has
     * just read and confirmed [reusableOpening], the matching first goal may start from that
     * opening without another reroll. It is still revalidated and the client is synchronized
     * before the route executor starts.
     */
    suspend fun start(
        batchId: String,
        accountId: Long,
        goals: List<LabyrinthBatchGoal>,
        difficulty: Int,
        reusableOpening: LabyrinthBatchReusableOpening? = null,
    ): Boolean = mutex.withLock {
        val failed = _state.value
        if (failed?.stage == LabyrinthBatchStage.PAUSED && failed.currentRunOutcome == LabyrinthRunOutcome.FAILED_MAX_RETRY) {
            if (failed.accountId != accountId || failed.currentDifficulty != difficulty ||
                goals.firstOrNull()?.guildId != failed.currentGuildId) return@withLock false
            return@withLock retryFailedTrial(failed)
        }
        if (resumeOnly) return false
        if (_state.value?.stage in ACTIVE_STAGES) return false
        _haltReason.value = null
        val initial = LabyrinthBatchCheckpoint(
            batchId = batchId,
            accountId = accountId,
            goals = goals,
            currentDifficulty = difficulty,
            updatedAt = clock(),
        ).advanceGoal(clock())
        persist(initial)
        if (initial.stage == LabyrinthBatchStage.COMPLETED) return true
        val opening = reusableOpening?.takeIf { candidate ->
            initial.activeGoal?.let { candidate.matches(it, difficulty) } == true
        }
        if (opening == null) {
            runCycle(initial)
        } else {
            when (val checked = ports.verifyReusableOpening(accountId, opening)) {
                LabyrinthBatchReusableOpeningCheck.Valid -> startVerifiedOpening(initial, opening)
                is LabyrinthBatchReusableOpeningCheck.Stale -> runCycle(
                    initial.copy(
                        message = "已读取开局不可再复用（${checked.message}），转入正常刷开局",
                        updatedAt = clock(),
                    ),
                )
                is LabyrinthBatchReusableOpeningCheck.Failure -> halt(
                    initial,
                    LabyrinthBatchHaltReason.REUSABLE_OPENING_VALIDATION_FAILED,
                    "无法重新确认已读取开局：${checked.message}",
                )
            }
        }
        true
    }

    /**
     * Resumes a persisted batch. Only stages that are safe to re-enter are resumed
     * automatically; a batch that died mid-run is reported, not replayed.
     */
    suspend fun resume(checkpoint: LabyrinthBatchCheckpoint): Boolean = mutex.withLock {
        if (resumeOnly) return false
        if (_state.value?.stage in ACTIVE_STAGES) return false
        _haltReason.value = null
        when (checkpoint.stage) {
            LabyrinthBatchStage.PAUSED -> {
                if (checkpoint.currentRunOutcome == LabyrinthRunOutcome.FAILED_MAX_RETRY) {
                    persist(checkpoint)
                    return@withLock false
                }
                if (checkpoint.currentRunOutcome == LabyrinthRunOutcome.ABORTED_UNKNOWN &&
                    checkpoint.currentEnterId != null &&
                    checkpoint.currentGuildId != null
                ) {
                    when (resumePausedCheckpointLocked(checkpoint)) {
                        LabyrinthBatchResumeRunResult.Resumed -> true
                        is LabyrinthBatchResumeRunResult.Stale -> {
                            val next = checkpoint.advanceGoal(clock())
                            persist(next)
                            if (next.stage != LabyrinthBatchStage.COMPLETED) runCycle(next)
                            true
                        }
                        is LabyrinthBatchResumeRunResult.Failed -> false
                    }
                } else {
                    val next = checkpoint.advanceGoal(clock())
                    persist(next)
                    if (next.stage != LabyrinthBatchStage.COMPLETED) runCycle(next)
                    true
                }
            }
            LabyrinthBatchStage.IDLE,
            LabyrinthBatchStage.RECORDING_RESULT,
            -> {
                val next = checkpoint.advanceGoal(clock())
                persist(next)
                if (next.stage != LabyrinthBatchStage.COMPLETED) runCycle(next)
                true
            }
            LabyrinthBatchStage.REROLLING,
            LabyrinthBatchStage.INVALIDATING_OLD_CLIENT_SESSION,
            LabyrinthBatchStage.RUNNING_LABYRINTH,
            -> {
                // Unknown client/server state; require the operator to look before repeating
                // an enter, retire or tap.
                persist(
                    checkpoint.copy(
                        stage = LabyrinthBatchStage.PAUSED,
                        message = "上次批量任务停在 ${checkpoint.stage.name}（run=${checkpoint.currentRunId}），" +
                            "需要人工确认客户端状态后再继续",
                        updatedAt = clock(),
                    ),
                )
                false
            }
            LabyrinthBatchStage.COMPLETED,
            LabyrinthBatchStage.FAILED,
            -> {
                _state.value = checkpoint
                false
            }
        }
    }

    /**
     * Protocol-verifies that the server still holds the exact same interrupted run, synchronizes
     * the client session without rerolling, and re-attaches with a fresh [currentRunId] so
     * [onRunTerminal]'s idempotency guard (`lastRecordedRunId == event.runId`) never drops the
     * resumed run's completion event.
     */
    // Rehydrate an interrupted run, including a clean exit before settlement. DesktopAppGraph
    // rechecks enter ID, map, cursor, guild and difficulty against the server.
    // Only the explicit verification button can adopt a run whose owner quit
    // before writing PAUSED. Never use this for ordinary launch or replacement.
    fun restoreInterruptedForVerification(saved: LabyrinthBatchCheckpoint, account: Long,
        goals: List<LabyrinthBatchGoal>, difficulty: Int): Boolean {
        if (saved.stage != LabyrinthBatchStage.RUNNING_LABYRINTH ||
            saved.currentRunOutcome != null || saved.currentRunId.isNullOrBlank() ||
            saved.currentRunId == saved.lastRecordedRunId || saved.runsStarted < 1 ||
            (saved.currentEnterId ?: 0) <= 0 || saved.clientSessionNeedsInvalidation ||
            saved.activeGoal?.isSatisfied != false) return false
        val held = saved.copy(stage = LabyrinthBatchStage.PAUSED,
            currentRunOutcome = LabyrinthRunOutcome.ABORTED_UNKNOWN, message = "中断记录待核验")
        if (!restoreForVerification(held, account, goals, difficulty)) return false
        requireSameRun()
        return true
    }

    fun restoreForVerification(saved: LabyrinthBatchCheckpoint, account: Long,
        goals: List<LabyrinthBatchGoal>, difficulty: Int): Boolean {
        if (saved.accountId != account ||
            saved.currentEnterId == null || saved.currentGuildId == null ||
            saved.currentGuildId != saved.activeGoal?.guildId ||
            saved.currentDifficulty != difficulty || saved.goals.size != goals.size ||
            saved.goals.zip(goals).any { (a,b) -> a.guildId!=b.guildId || a.targetCount!=b.targetCount || a.mode!=b.mode }) return false
        // 1.5.1 wrote FAILED after a cold start timed out. The enter ID now belongs
        // to the NEXT opening, while currentRunId may still refer to the last clear.
        val oldTimeout = saved.stage == LabyrinthBatchStage.FAILED &&
            saved.message == "旧客户端会话未能失效并返回：重置流程 FAILED/ERROR：会话重置超时"
        if (oldTimeout || (saved.stage == LabyrinthBatchStage.PAUSED &&
                saved.rerollCompletedForNextRun && saved.clientSessionNeedsInvalidation &&
                saved.currentRunId == null && saved.currentRunOutcome == LabyrinthRunOutcome.ABORTED_UNKNOWN)) {
            if (!saved.rerollCompletedForNextRun || !saved.clientSessionNeedsInvalidation ||
                saved.currentEnterId <= 0 || saved.activeGoal?.isSatisfied != false ||
                (oldTimeout && (saved.currentRunOutcome != null || saved.currentRunId != saved.lastRecordedRunId))) return false
            val ready = saved.copy(stage = LabyrinthBatchStage.PAUSED, currentRunId = null,
                currentRunOutcome = LabyrinthRunOutcome.ABORTED_UNKNOWN)
            if (!_state.compareAndSet(null, ready)) return false
            requireSameRun()
            return true
        }
        if (saved.stage != LabyrinthBatchStage.PAUSED) return false
        if (saved.currentRunOutcome == LabyrinthRunOutcome.FAILED_MAX_RETRY && failedNode != null)
            return _state.compareAndSet(null,saved)
        val pending = when (saved.currentRunOutcome) {
            LabyrinthRunOutcome.ABORTED_UNKNOWN -> saved
            null -> {
                if (saved.currentRunId.isNullOrBlank() || saved.runsStarted < 1 ||
                    saved.clientSessionNeedsInvalidation || saved.message !in setOf("应用退出", "已停止", "用户停止", "检测到网络错误，暂停识别")) return false
                saved.copy(currentRunOutcome = LabyrinthRunOutcome.ABORTED_UNKNOWN)
            }
            else -> return false
        }
        return _state.compareAndSet(null, pending)
    }

    fun requireSameRun() { resumeOnly = true }

    // stopAll().join() must complete before arming a new session.
    fun prepareReconnect(previous: LabyrinthBatchCheckpoint): Boolean {
        val stopped = _state.value ?: return false
        if (previous.stage != LabyrinthBatchStage.RUNNING_LABYRINTH ||
            previous.currentEnterId == null || previous.currentRunId == null ||
            stopped.stage != LabyrinthBatchStage.PAUSED || stopped.currentRunOutcome != null ||
            stopped.currentRunId != previous.currentRunId || stopped.currentEnterId != previous.currentEnterId ||
            stopped.batchId != previous.batchId || stopped.currentGuildId != previous.currentGuildId ||
            stopped.currentDifficulty != previous.currentDifficulty || stopped.accountId != previous.accountId ||
            stopped.message != "检测到网络错误，暂停识别") return false
        requireSameRun()
        return _state.compareAndSet(stopped, stopped.copy(currentRunOutcome = LabyrinthRunOutcome.ABORTED_UNKNOWN))
    }

    suspend fun resumePausedRun(
        expectedAccountId: Long,
        expectedGuildId: Int,
        expectedDifficulty: Int,
    ): LabyrinthBatchResumeRunResult = mutex.withLock {
        val current = _state.value
            ?: return@withLock LabyrinthBatchResumeRunResult.Stale("没有待恢复的暂停对局")
        if (current.stage != LabyrinthBatchStage.PAUSED ||
            current.currentRunOutcome != LabyrinthRunOutcome.ABORTED_UNKNOWN
        ) {
            return@withLock LabyrinthBatchResumeRunResult.Stale("当前批次不在可恢复的异常暂停状态")
        }
        if (current.accountId != expectedAccountId) {
            return@withLock LabyrinthBatchResumeRunResult.Stale("当前账号与暂停对局不一致")
        }
        if (current.currentGuildId != expectedGuildId || current.currentDifficulty != expectedDifficulty) {
            return@withLock LabyrinthBatchResumeRunResult.Stale("目标公会或难度已变化")
        }
        if (current.currentEnterId == null) {
            return@withLock LabyrinthBatchResumeRunResult.Stale("缺少暂停对局 Enter ID")
        }
        resumePausedCheckpointLocked(current)
    }

    private suspend fun resumePausedCheckpointLocked(
        paused: LabyrinthBatchCheckpoint,
    ): LabyrinthBatchResumeRunResult {
        val enterId = paused.currentEnterId
            ?: return LabyrinthBatchResumeRunResult.Stale("缺少暂停对局 Enter ID")
        val guildId = paused.currentGuildId
            ?: return LabyrinthBatchResumeRunResult.Stale("缺少暂停对局公会信息")
        val opening = LabyrinthBatchReusableOpening(
            enterId = enterId,
            guildId = guildId,
            difficulty = paused.currentDifficulty,
        )
        // Retry only the same read-only server check. Do not replay an enter, retirement,
        // transaction or battle, or retry a different/absent game, login denial or captcha.
        var verification = ports.verifyResumableRun(paused.accountId, opening)
        if (resumeOnly) for (waitMs in listOf(2000L, 6000L)) {
            val failure = verification as? LabyrinthBatchReusableOpeningCheck.Failure ?: break
            val message = failure.message.lowercase()
            if (listOf("验证码", "授权", "账号异常", "登录失效", "captcha", "forbidden", "unauthorized")
                    .any(message::contains)) break
            if (listOf("网络连接", "网络异常", "网络错误", "连接超时", "请求超时", "读取超时",
                    "unknownhost", "unknown host", "cannot resolve", "unable to resolve", "timed out",
                    "connection reset", "temporary failure", "network is unreachable", "failed to connect")
                    .none(message::contains)) break
            persist(paused.copy(message = "网络尚未恢复，${waitMs / 1000} 秒后重试核验原局", updatedAt = clock()))
            kotlinx.coroutines.delay(waitMs)
            currentCoroutineContext().ensureActive()
            verification = ports.verifyResumableRun(paused.accountId, opening)
        }
        when (val checked = verification) {
            LabyrinthBatchReusableOpeningCheck.Valid -> Unit
            is LabyrinthBatchReusableOpeningCheck.Stale -> {
                if (!resumeOnly) return LabyrinthBatchResumeRunResult.Stale(checked.message)
                val reason = "原局核验未通过，未开新局：" + checked.message
                persist(paused.copy(message = reason, updatedAt = clock()))
                return LabyrinthBatchResumeRunResult.Failed(reason)
            }
            is LabyrinthBatchReusableOpeningCheck.Failure -> {
                val reason = "无法通过协议确认暂停对局状态（已保持暂停）：${checked.message}"
                AppLogger.INSTANCE.w("LabyrinthBatch", "恢复暂停对局核对失败（enterId=$enterId）：${checked.message}", null)
                _haltReason.value = LabyrinthBatchHaltReason.REUSABLE_OPENING_VALIDATION_FAILED
                persist(paused.copy(stage = LabyrinthBatchStage.PAUSED, message = reason, updatedAt = clock()))
                return LabyrinthBatchResumeRunResult.Failed(checked.message)
            }
        }

        // Protocol verification took over the server session; resynchronize the game client so it
        // cleanly reloads back into the preserved server run without hitting a 6002 session kick.
        val syncing = paused.copy(
            stage = LabyrinthBatchStage.INVALIDATING_OLD_CLIENT_SESSION,
            clientSessionNeedsInvalidation = true,
            message = "协议已确认同一对局（#$enterId），正在同步客户端状态",
            updatedAt = clock(),
        )
        persist(syncing)
        val syncAction = when (val sync = ports.invalidateClientSessionAndReturn(paused.accountId)) {
            is LabyrinthBatchInvalidationResult.Failure -> {
                val reason = "协议已确认同一对局，但客户端状态未能同步（已保持暂停）：${sync.message}"
                AppLogger.INSTANCE.w("LabyrinthBatch", "恢复暂停对局同步客户端失败（enterId=$enterId）：${sync.message}", null)
                _haltReason.value = LabyrinthBatchHaltReason.CLIENT_INVALIDATION_FAILED
                persist(paused.copy(stage = LabyrinthBatchStage.PAUSED, message = reason, updatedAt = clock()))
                return LabyrinthBatchResumeRunResult.Failed(sync.message)
            }
            is LabyrinthBatchInvalidationResult.Success -> sync.action
        }

        _haltReason.value = null
        val unstarted = paused.currentRunId == null && paused.rerollCompletedForNextRun &&
            paused.clientSessionNeedsInvalidation
        val resumedRunId = nextResumedRunId(paused)
        val running = syncing.copy(
            stage = LabyrinthBatchStage.RUNNING_LABYRINTH,
            currentRunId = resumedRunId,
            runsStarted = if (unstarted) paused.runsStarted + 1 else paused.runsStarted,
            currentRunOutcome = null,
            clientSessionNeedsInvalidation = false,
            lastSessionInvalidationAction = syncAction,
            message = if (unstarted) "已核验筛好的开局，开始第 ${paused.runsStarted + 1} 局" else "已确认同一对局，继续执行：$guildId",
            updatedAt = clock(),
        )
        persist(running)
        val started = ports.startRun(paused.accountId, guildId, resumedRunId)
        if (!started) {
            val reason = "协议已确认同一对局，但无法重启单局识别（已保持暂停）"
            AppLogger.INSTANCE.w("LabyrinthBatch", "恢复暂停对局重启识别失败（enterId=$enterId，runId=$resumedRunId）", null)
            _haltReason.value = LabyrinthBatchHaltReason.RUN_START_FAILED
            persist(paused.copy(stage = LabyrinthBatchStage.PAUSED, message = reason, updatedAt = clock()))
            return LabyrinthBatchResumeRunResult.Failed("无法恢复当前对局")
        }
        return LabyrinthBatchResumeRunResult.Resumed
    }

    private fun nextResumedRunId(checkpoint: LabyrinthBatchCheckpoint): String {
        val base = (checkpoint.currentRunId ?: runIdFactory(checkpoint)).substringBefore("-resume")
        val previousAttempt = checkpoint.currentRunId
            ?.substringAfter("-resume", "")
            ?.toIntOrNull()
            ?: 0
        var attempt = previousAttempt + 1
        var candidate = "$base-resume$attempt"
        while (candidate == checkpoint.currentRunId || candidate == checkpoint.lastRecordedRunId) {
            attempt += 1
            candidate = "$base-resume$attempt"
        }
        return candidate
    }

    /** Delivered by the single-run FSM when a run ends. Idempotent on runId. */
    suspend fun onRunTerminal(event: LabyrinthRunTerminalEvent) = mutex.withLock {
        val current = _state.value ?: return@withLock
        if (current.stage != LabyrinthBatchStage.RUNNING_LABYRINTH) return@withLock
        if (current.currentRunId != event.runId) return@withLock
        if (current.lastRecordedRunId == event.runId) return@withLock

        val recorded = current.recordOutcome(event.runId, event.outcome, clock()).copy(
            lastRunSummary = (event as? LabyrinthRunTerminalEvent.Cleared)?.summary,
        )
        persist(recorded)

        when (event) {
            is LabyrinthRunTerminalEvent.UserStopped -> halt(recorded, LabyrinthBatchHaltReason.USER_STOPPED, "用户停止")
            is LabyrinthRunTerminalEvent.FatalUnknown -> {
                // Keep the run resumable as PAUSED; the next start verifies via protocol that the
                // server still holds the exact same active run before re-attaching.
                _haltReason.value = LabyrinthBatchHaltReason.FATAL_RUN
                persist(
                    recorded.copy(
                        stage = LabyrinthBatchStage.PAUSED,
                        message = "已暂停（可恢复）：${event.reason}",
                        updatedAt = clock(),
                    ),
                )
            }
            is LabyrinthRunTerminalEvent.RetiredScoreTarget -> {
                val updated = recorded.copy(message = "未达刷分目标撤退：${event.reason}")
                val advanced = updated.advanceGoal(clock())
                persist(advanced)
                if (advanced.stage != LabyrinthBatchStage.COMPLETED) runCycle(advanced)
            }
            is LabyrinthRunTerminalEvent.FailedMaxRetry -> {
                if (retryFailedTrial(recorded)) return@withLock
                _haltReason.value = LabyrinthBatchHaltReason.FATAL_RUN
                persist(recorded.copy(
                    stage = LabyrinthBatchStage.PAUSED,
                    message = "战斗重试仍未通过。本局已保留，通关次数不变。请在平板上处理。",
                    updatedAt = clock(),
                ))
            }
            is LabyrinthRunTerminalEvent.Cleared -> {
                val advanced = recorded.advanceGoal(clock())
                persist(advanced)
                if (advanced.stage != LabyrinthBatchStage.COMPLETED) runCycle(advanced)
            }
        }
    }

    suspend fun pause(reason: String) {
        activeRerollJob?.cancel(RerollStoppedByBatch())
        mutex.withLock {
            val current = _state.value ?: return@withLock
            if (current.stage !in ACTIVE_STAGES) return@withLock
            if (current.stage == LabyrinthBatchStage.RUNNING_LABYRINTH) ports.stopRun(reason)
            persist(current.copy(stage = LabyrinthBatchStage.PAUSED, message = reason, updatedAt = clock()))
        }
    }

    suspend fun stop(reason: String) {
        activeRerollJob?.cancel(RerollStoppedByBatch())
        mutex.withLock {
            val current = _state.value ?: return@withLock
            if (current.stage !in ACTIVE_STAGES) return@withLock
            if (current.stage == LabyrinthBatchStage.RUNNING_LABYRINTH) ports.stopRun(reason)
            halt(current, LabyrinthBatchHaltReason.USER_STOPPED, reason)
        }
    }

    /** External safety signal (capture revoked, accessibility gone). Never widens actions. */
    suspend fun haltForEnvironment(reason: LabyrinthBatchHaltReason, message: String) {
        activeRerollJob?.cancel(RerollStoppedByBatch())
        mutex.withLock {
            val current = _state.value ?: return@withLock
            if (current.stage !in ACTIVE_STAGES) return@withLock
            if (current.stage == LabyrinthBatchStage.RUNNING_LABYRINTH) ports.stopRun(message)
            _haltReason.value = reason
            persist(current.copy(stage = LabyrinthBatchStage.PAUSED, message = message, updatedAt = clock()))
        }
    }

    // ---------------------------------------------------------------------------------------------

    /**
     * One cycle: reroll → invalidate stale client → start run. Ends in RUNNING_LABYRINTH and then
     * waits for [onRunTerminal]; or in PAUSED/FAILED with a halt reason.
     */
    private suspend fun runCycle(start: LabyrinthBatchCheckpoint) {
        if (trialTarget?.let { target -> start.goals.sumOf { it.completedCount } >= target } == true) {
            halt(start, LabyrinthBatchHaltReason.USER_STOPPED, "本次新增通关 $trialCount 次，已停止开新局")
            return
        }
        // Do not interrupt an active run or issue another reroll after the overnight window.
        val cutoff = System.getProperty("dawn.lastCycleMillis")?.toLongOrNull()
        if (cutoff != null && System.currentTimeMillis() >= cutoff) {
            halt(start, LabyrinthBatchHaltReason.USER_STOPPED, "夜间循环到点，已停止开新局")
            return
        }
        val goal = start.activeGoal ?: run {
            halt(start, LabyrinthBatchHaltReason.FATAL_RUN, "没有活动目标")
            return
        }

        // 1. Reroll on the server.
        var checkpoint = start.copy(
            stage = LabyrinthBatchStage.REROLLING,
            currentRunId = null,
            currentEnterId = null,
            currentGuildId = goal.guildId,
            currentRunOutcome = null,
            rerollCompletedForNextRun = false,
            clientSessionNeedsInvalidation = false,
            message = "正在准备协议筛图，筛中后自动启动游戏",
            updatedAt = clock(),
        )
        persist(checkpoint)
        val reroll = try {
            coroutineScope {
                val job = async { ports.reroll(checkpoint.accountId, goal.guildId, checkpoint.currentDifficulty) }
                activeRerollJob = job
                try {
                    job.await()
                } finally {
                    if (activeRerollJob === job) activeRerollJob = null
                }
            }
        } catch (_: RerollStoppedByBatch) {
            currentCoroutineContext().ensureActive()
            return
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val reason = AppLogger.INSTANCE.redact(error.message.orEmpty()).ifBlank { error.javaClass.simpleName }.take(200)
            AppLogger.INSTANCE.w("LabyrinthBatch", "批量协议筛图异常（公会 ${goal.guildId}，难度 ${checkpoint.currentDifficulty}）", error)
            halt(checkpoint, LabyrinthBatchHaltReason.REROLL_FAILED, reason)
            return
        }
        checkpoint = when (reroll) {
            is LabyrinthBatchRerollResult.Failure -> {
                AppLogger.INSTANCE.w("LabyrinthBatch", "批量协议筛图失败（公会 ${goal.guildId}，难度 ${checkpoint.currentDifficulty}）：${reroll.message}", null)
                halt(checkpoint, LabyrinthBatchHaltReason.REROLL_FAILED, reroll.message)
                return
            }
            is LabyrinthBatchRerollResult.Success -> checkpoint.copy(
                currentEnterId = reroll.enterId,
                rerollCompletedForNextRun = true,
                clientSessionNeedsInvalidation = true,
                updatedAt = clock(),
            )
        }
        persist(checkpoint)

        // 2. The client still holds the previous run's local state; force it to reload.
        checkpoint = checkpoint.copy(
            stage = LabyrinthBatchStage.INVALIDATING_OLD_CLIENT_SESSION,
            message = "刷取成功，正在使旧客户端会话失效",
            updatedAt = clock(),
        )
        persist(checkpoint)
        var result = ports.invalidateClientSessionAndReturn(checkpoint.accountId)
        if (result is LabyrinthBatchInvalidationResult.Failure &&
            result.message == "重置流程 FAILED/ERROR：会话重置超时" &&
            (cutoff == null || System.currentTimeMillis() < cutoff)) {
            // Reopen the game once, without another protocol entry, purchase or retirement.
            currentCoroutineContext().ensureActive()
            persist(checkpoint.copy(message = "客户端同步超时，保留已筛开局，仅重试启动游戏一次", updatedAt = clock()))
            result = ports.invalidateClientSessionAndReturn(checkpoint.accountId)
        }
        val invalidationAction = when (val invalidation = result) {
            is LabyrinthBatchInvalidationResult.Failure -> {
                _haltReason.value = LabyrinthBatchHaltReason.CLIENT_INVALIDATION_FAILED
                persist(checkpoint.copy(stage = LabyrinthBatchStage.PAUSED,
                    currentRunOutcome = LabyrinthRunOutcome.ABORTED_UNKNOWN,
                    message = "已保留筛好的开局，请核验续跑。客户端同步失败：${invalidation.message}",
                    updatedAt = clock()))
                return
            }
            is LabyrinthBatchInvalidationResult.Success -> invalidation.action
        }
        checkpoint = checkpoint.copy(
            clientSessionNeedsInvalidation = false,
            lastSessionInvalidationAction = invalidationAction,
            updatedAt = clock(),
        )
        persist(checkpoint)

        // 3. Start the run. RUNNING is persisted before the start call so a crash during start
        //    resumes as "needs operator confirmation" rather than a second enter.
        val runId = runIdFactory(checkpoint)
        checkpoint = checkpoint.copy(
            stage = LabyrinthBatchStage.RUNNING_LABYRINTH,
            currentRunId = runId,
            runsStarted = checkpoint.runsStarted + 1,
            message = "第 ${checkpoint.runsStarted + 1} 局开始：${goal.guildId}",
            updatedAt = clock(),
        )
        persist(checkpoint)
        val started = ports.startRun(checkpoint.accountId, goal.guildId, runId)
        if (!started) {
            halt(checkpoint, LabyrinthBatchHaltReason.RUN_START_FAILED, "无法启动单局识别")
        }
    }

    /** Starts the first batch run from the opening explicitly verified by the user in step 1. */
    private suspend fun startVerifiedOpening(
        start: LabyrinthBatchCheckpoint,
        opening: LabyrinthBatchReusableOpening,
    ) {
        val goal = start.activeGoal ?: run {
            halt(start, LabyrinthBatchHaltReason.FATAL_RUN, "没有活动目标")
            return
        }
        var checkpoint = start.copy(
            stage = LabyrinthBatchStage.INVALIDATING_OLD_CLIENT_SESSION,
            currentEnterId = opening.enterId,
            currentGuildId = goal.guildId,
            currentRunOutcome = null,
            rerollCompletedForNextRun = false,
            clientSessionNeedsInvalidation = true,
            message = "已确认首轮开局，正在同步客户端状态",
            updatedAt = clock(),
        )
        persist(checkpoint)
        val synchronizationAction = when (val sync = ports.invalidateClientSessionAndReturn(checkpoint.accountId)) {
            is LabyrinthBatchInvalidationResult.Failure -> {
                halt(
                    checkpoint,
                    LabyrinthBatchHaltReason.CLIENT_INVALIDATION_FAILED,
                    "已读取开局有效，但客户端状态未能同步：${sync.message}",
                )
                return
            }
            is LabyrinthBatchInvalidationResult.Success -> sync.action
        }
        val runId = runIdFactory(checkpoint)
        checkpoint = checkpoint.copy(
            stage = LabyrinthBatchStage.RUNNING_LABYRINTH,
            currentRunId = runId,
            clientSessionNeedsInvalidation = false,
            lastSessionInvalidationAction = synchronizationAction,
            runsStarted = start.runsStarted + 1,
            reusedVerifiedOpeningForFirstRun = true,
            message = "首轮已重新确认并同步客户端：${goal.guildId}",
            updatedAt = clock(),
        )
        persist(checkpoint)
        val started = ports.startRun(checkpoint.accountId, goal.guildId, runId)
        if (!started) {
            halt(checkpoint, LabyrinthBatchHaltReason.RUN_START_FAILED, "无法接续已读取的当前开局")
        }
    }

    private suspend fun halt(checkpoint: LabyrinthBatchCheckpoint, reason: LabyrinthBatchHaltReason, message: String) {
        val terminalStage = when (reason) {
            LabyrinthBatchHaltReason.USER_STOPPED,
            LabyrinthBatchHaltReason.CAPTURE_LOST,
            LabyrinthBatchHaltReason.ACCESSIBILITY_LOST,
            -> LabyrinthBatchStage.PAUSED
            else -> LabyrinthBatchStage.FAILED
        }
        _haltReason.value = reason
        persist(checkpoint.copy(stage = terminalStage, message = message, updatedAt = clock()))
    }

    private suspend fun persist(checkpoint: LabyrinthBatchCheckpoint) {
        _state.value = checkpoint
        ports.saveCheckpoint(checkpoint)
    }

    private companion object {
        val ACTIVE_STAGES = setOf(
            LabyrinthBatchStage.REROLLING,
            LabyrinthBatchStage.INVALIDATING_OLD_CLIENT_SESSION,
            LabyrinthBatchStage.RUNNING_LABYRINTH,
            LabyrinthBatchStage.RECORDING_RESULT,
        )
    }
}
