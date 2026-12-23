// Adapted for Mac from Flysky701/LimingjieDesktop desktop-v2.1.2, CC BY-NC-SA 4.0.
package com.landosol.toolbox.labyrinth

import com.landosol.toolbox.labyrinth.kernel.KernelActionPermit
import com.landosol.toolbox.labyrinth.vision.EntryPixelRect
import com.landosol.toolbox.labyrinth.vision.LabyrinthShopObservation
import com.landosol.toolbox.labyrinth.vision.LabyrinthShopItemStatus
import com.landosol.toolbox.labyrinth.vision.LabyrinthShopItemKind
import com.landosol.toolbox.labyrinth.vision.LabyrinthShopItemVisibility
import com.landosol.toolbox.labyrinth.vision.LabyrinthShopCategoryState
import com.landosol.toolbox.labyrinth.vision.LabyrinthShopItemMatch
import com.landosol.toolbox.labyrinth.vision.LabyrinthShopViewport
import com.landosol.toolbox.labyrinth.vision.LabyrinthShopRecognitionKt
import kotlin.math.abs
import kotlin.math.roundToInt

/** A stable picture permits reading; only a completed visible read permits navigation. */
internal class LabyrinthShopScanController {
    // The supplied desktop jars expose these extensions as JVM static methods.
    private fun LabyrinthShopItemMatch.stockIdentity() = LabyrinthShopRecognitionKt.stockIdentity(this)
    private fun LabyrinthShopItemMatch.skippedAfterReading() = LabyrinthShopPolicyKt.skippedAfterReading(this)
    private fun LabyrinthShopItemMatch.blocksWholeShelf(coins: Int?) = LabyrinthShopPolicyKt.blocksWholeShelf(this, coins)

    enum class Phase { BROWSE, RETURN_TOP, COMPLETE }
    sealed interface Step {
        data class Evaluate(val complete: Boolean, val skipUnresolved: Boolean = false) : Step
        data class Swipe(val up: Boolean) : Step
        data class Reposition(val up: Boolean, val ratio: Float = DEFAULT_REPOSITION_RATIO) : Step
        data class Reacquire(val reason: String) : Step
        data class Wait(val reason: String) : Step
        data class Stop(val reason: String) : Step
    }
    private data class ViewKey(val fingerprint: Long, val position: Int?)
    private data class RecoveryPosition(val viewport: LabyrinthShopViewport?, val rowTops: List<Int>)
    private data class Pending(val id: Long, val permit: KernelActionPermit.Token, val up: Boolean, val alignment: Boolean,
        val requestedAt: Long, val before: ViewKey, val recoveryBefore: RecoveryPosition?, var completedAt: Long? = null)
    @Volatile var phase = Phase.BROWSE
        private set
    val complete: Boolean get() = phase == Phase.COMPLETE
    private var generation = 0L
    private val swipePermit = KernelActionPermit<Long>(ACTION_TIMEOUT, null)
    private var pending: Pending? = null
    private var requiredAfter = Long.MIN_VALUE
    private var lastCapturedAt = Long.MIN_VALUE
    private var lastFreshAt = Long.MIN_VALUE
    private var stable: ViewKey? = null
    private var stableFrames = 0
    private var stabilityStartedAt = Long.MIN_VALUE
    private var viewStartedAt = Long.MIN_VALUE
    private val titleAttempts = mutableMapOf<String, Int>()
    private var lastReadView: ViewKey? = null
    private var lastReadSemantic: String? = null
    private var lastWasTop = false
    private var lastWasBottom = false
    private var mismatchFrames = 0
    private var instabilityEscalation = 0
    private var stabilityResets = 0
    private var lastReacquireReason = "none"
    private var noMotionUp = 0
    private var noMotionDown = 0
    private var directionalSteps = 0
    private var alignmentAttempts = 0
    private var seekTargetKey: String? = null
    private var topCovered = false
    private var bottomCovered = false
    private val completedViews = linkedSetOf<ViewKey>()
    private var pendingSlots = listOf<String>()
    private var failure: String? = null
    private data class Slot(val row: Int, val column: Int)
    private data class Offer(val item: LabyrinthShopItemMatch, val position: Int?, val atTop: Boolean)
    private val shelf = linkedMapOf<Slot, Offer>()
    private var currentOffers = emptyMap<String, LabyrinthShopItemMatch>()
    private var revision = 0L
    private var topY: Int? = null
    private data class LocatedView(val row: Int, val y: Int, val pitch: Int, val lines: List<Int>)
    private var locatedView: LocatedView? = null
    private var lastSwipeUp = true
    private var lastAlignmentUp: Boolean? = null
    private var wholeShelf = false
    // Retain a complete bottom row only across one acknowledged swipe to the top.
    private data class BottomRead(val view: LabyrinthShopObservation, val area: Int?, val time: Long, val key: ViewKey)
    private var bottomRead: BottomRead? = null
    // No cached tap targets. Only memoize an independently confirmed row in this shelf revision.
    private data class RowSignature(val area: Int, val view: ViewKey, val viewport: LabyrinthShopViewport,
        val pitch: Int, val coins: Int, val goods: String,
        val buttons: List<EntryPixelRect>)
    private var precedingRow: RowSignature? = null
    private val verifiedRows = mutableMapOf<RowSignature, Long>()
    private data class Top(val area: Int, val at: Long, val coins: Int, val image: LabyrinthShelfRead)
    private data class Sale(val top: Top, val items: List<LabyrinthShopItemMatch>, val index: Int) {
        val bought get() = items[index]
    }
    private var visibleTop: Top? = null
    private var plannedSale: Sale? = null
    private var receipt: Sale? = null
    private var fifthRetryAt: Long? = null
    private var saleReason = "无上排交易凭据"
    private var lastArea: Int? = null
    private fun fallback(reason: String): Boolean {
        saleReason = reason
        return false
    }
    private var imprintClose = false
    private var previousImage: LabyrinthShelfRead? = null

    // Only a completed imprint may carry one receipt across its reward dialog.
    @Synchronized fun markImprintClose() { imprintClose = true }

    private fun signature(shop: LabyrinthShopObservation, area: Int?, semantic: String?, key: ViewKey): RowSignature? {
        if (!wholeShelf || area == null || area !in 3..5 || semantic == null ||
            instabilityEscalation != 0 || skippedRowRecovery != null || !preciseRow(shop)) return null
        val viewport = shop.viewport ?: return null
        if (viewport.atTop == viewport.atBottom || viewport.scrollOffsetPixels?.isFinite() != true ||
            shop.hasEdgePartial(viewport.atTop)) return null
        return RowSignature(area, key, viewport, shop.rowPitchPixels!!, shop.coinBalance!!, semantic,
            shop.items.filter { it.visibility == LabyrinthShopItemVisibility.FULL }.map { it.buyButtonRect })
    }

    private fun forgetRows() {
        precedingRow = null
        verifiedRows.clear()
    }
    private var lastStableSemantic: String? = null
    private data class SkippedRowRecovery(val missingRow: Int, var moves: Int = 0, var noMotion: Int = 0)
    private var skippedRowRecovery: SkippedRowRecovery? = null
    private enum class MergeResult { MERGED, SKIPPED_ROW, FAILED }

    @Synchronized fun reset(capturedAfter: Long = Long.MIN_VALUE) {
        val reward = receipt?.takeIf { imprintClose && it.bought.kind == LabyrinthShopItemKind.ROLE_IMPRINT &&
            capturedAfter > it.top.at && capturedAfter - it.top.at <= 20_000 }
        clearCoverage()
        receipt = reward
        invalidateView(capturedAfter)
        instabilityEscalation = 0
        stabilityResets = 0
        lastReacquireReason = "none"
    }

    /** Start another top-to-bottom scan pass from the already-read top viewport. */
    @Synchronized fun beginNextPass() {
        forgetRows()
        bottomRead = null
        phase = Phase.BROWSE
        topCovered = false
        bottomCovered = false
        completedViews.clear()
        directionalSteps = 0
        alignmentAttempts = 0
        seekTargetKey = null
        lastAlignmentUp = null
        skippedRowRecovery = null
    }

    @Synchronized fun observe(
        shop: LabyrinthShopObservation, now: Long, capturedAt: Long, currentArea: Int? = null,
        aggregate: Boolean = false,
    ): Step {
        if (wholeShelf != aggregate) {
            clearCoverage()
            invalidateView(requiredAfter)
            wholeShelf = aggregate
        }
        failure?.let { return Step.Stop(it) }
        val action = pending
        if (action == null) bottomRead = null
        if (action != null && action.completedAt == null) {
            if (now - action.requestedAt >= ACTION_TIMEOUT) return fail("商店动作执行超时，保留诊断")
            return Step.Wait("等待商店动作完成")
        }
        if (capturedAt <= requiredAfter || capturedAt <= lastCapturedAt) {
            if (lastFreshAt == Long.MIN_VALUE) lastFreshAt = now
            if (now - lastFreshAt >= ITEM_READ_TIMEOUT)
                return fail("商店未收到动作后的新采集帧，保留诊断")
            return Step.Wait("等待动作后的独立采集帧")
        }
        lastCapturedAt = capturedAt; lastFreshAt = now
        lastArea = currentArea
        currentOffers = emptyMap()
        val missing = unreadSlots(shop)
        val semantic = if (missing.isEmpty()) semanticKey(shop) else null
        val key = readKey(shop, semantic)
        val requiredStable = effectiveStableFrames()
        if (complete && pendingSlots.isEmpty() && lastReadView == stable && stableFrames >= requiredStable &&
            (missing.isNotEmpty() || stable != key)) {
            // Begin a new verification window on the first loss of completed evidence.
            viewStartedAt = now
            stabilityStartedAt = now
        }
        if (missing.isNotEmpty()) {
            pendingSlots = missing
            if (stable == key && pending == null) {
                for (item in shop.items) {
                    if (item.visibility != LabyrinthShopItemVisibility.FULL || item.status != LabyrinthShopItemStatus.AVAILABLE ||
                        item.categoryState != LabyrinthShopCategoryState.READING) continue
                    val previous = titleAttempts.getOrPut(item.slotId) { item.categoryAttempt }
                    if (item.categoryAttempt > previous) {
                        titleAttempts[item.slotId] = item.categoryAttempt
                        viewStartedAt = now
                    }
                }
            }
        }
        if (readTimedOut(now) && missing.isNotEmpty())
            return fail("本页商品读取预算已耗尽，未完成覆盖，不回顶、不刷新")
        val unexpectedPosition = action == null && lastReadView != null && lastReadView?.position != key.position
        val unexpectedSemantic = action == null && lastReadView != null &&
            semantic != null && lastReadSemantic != null && semantic != lastReadSemantic
        val unexpectedChange = unexpectedPosition || unexpectedSemantic
        if (unexpectedChange) forgetRows()
        val row = signature(shop, currentArea, semantic, key)
        if (row != null && verifiedRows.keys.any { it.area != row.area || it.coins != row.coins ||
                (it.view.position == row.view.position && it != row) }) forgetRows()
        val repeatedRow = row != null && precedingRow == row
        precedingRow = row
        val image = if (row != null && (currentArea == 3 || currentArea == 5) &&
            row.viewport.atTop && row.viewport.position == 0 && row.pitch == 381 &&
            row.buttons.map { it.left } == listOf(350,928,1506) && row.buttons.all { it.top in 478..482 })
            LabyrinthShelfRead.read(capturedAt) else null
        val corroborated = image != null && previousImage?.agrees(image) == true
        previousImage = image
        visibleTop = if (row != null && image != null) Top(row.area,capturedAt,row.coins,image) else null
        // A title or wallet can settle one frame later than the button geometry.
        // Wait once, before merge, for an independent second read instead of a round trip.
        if (receipt?.top?.area == 5 && currentArea == 5 && image != null &&
            stableFrames >= requiredStable - 1 && stable == key && semantic != null &&
            !unexpectedChange && (!corroborated || !repeatedRow) && fifthRetryAt == null &&
            capturedAt - receipt!!.top.at in 1..18_000 && !readTimedOut(now)) {
            fifthRetryAt = capturedAt
            return Step.Wait("第五区购后等待独立货架帧")
        }
        // Only a completed scan may revisit a verified boundary. Check the first independent
        // frame AFTER the normal settle gate. Never count it as two fresh observations.
        val revisit = action != null && !action.alignment && stable == null && phase != Phase.BROWSE &&
            row != null && row.viewport.atBottom == action.up && action.before != key &&
            action.before.position != null && (if (action.up) action.before.position < row.viewport.position
                else action.before.position > row.viewport.position) &&
            verifiedRows[row]?.let { capturedAt > it && now - it in 1..12_000 } == true
        if (unexpectedChange) mismatchFrames++ else mismatchFrames = 0
        if (stabilityStartedAt == Long.MIN_VALUE) stabilityStartedAt = now
        val sameGoods = stable == key && semantic != null && semantic == lastStableSemantic
        lastStableSemantic = semantic
        if (stable == key) {
            stableFrames++
        } else {
            if (stable != null && lastReadView == null) {
                stabilityResets++
                if (stabilityResets >= STABILITY_RESETS_PER_ESCALATION) {
                    stabilityResets = 0
                    escalateInstability()
                }
            }
            stable = key
            stableFrames = 1
        }
        if (stableFrames < requiredStable && !revisit) {
            if (now - stabilityStartedAt >= ITEM_READ_TIMEOUT) return fail("商店画面持续不稳定，保留诊断")
            return Step.Wait("等待商店列表位置和画面稳定")
        }
        stabilityStartedAt = now
        if (action != null) {
            val recovery = skippedRowRecovery
            val before = action.recoveryBefore
            val moved = if (recovery != null && before != null) {
                val displaced = before.movedTo(shop.recoveryPosition(), action.up)
                if (displaced) {
                    recovery.moves++
                    recovery.noMotion = 0
                } else recovery.noMotion++
                displaced
            } else action.before != key
            if (moved) {
                noMotionUp = 0
                noMotionDown = 0
            } else if (!action.alignment && key.fingerprint != 0L) {
                // A verified boundary still holds when the opposite swipe leaves this same view in place.
                if (action.up) {
                    noMotionUp++
                    if (noMotionDown < 2) noMotionDown = 0
                } else {
                    noMotionDown++
                    if (noMotionUp < 2) noMotionUp = 0
                }
            }
            pending = null
            lastReadView = null; lastReadSemantic = null
            mismatchFrames = 0
            viewStartedAt = now
        }
        if (viewStartedAt == Long.MIN_VALUE) viewStartedAt = now
        // Completed evidence cannot survive unowned scrolling, stock changes or reinterpretation.
        if (unexpectedChange) {
            if (mismatchFrames < MISMATCH_REACQUIRE_FRAMES) {
                return Step.Wait("商店画面或商品语义变化，等待连续帧复核")
            }
            escalateInstability()
            stabilityResets = 0
            lastReacquireReason = buildReacquireReason(lastReadView?.position, key.position, lastReadSemantic, semantic)
            clearCoverage()
            invalidateView(capturedAt)
            return Step.Reacquire("商店出现非预期位置或库存变化（$lastReacquireReason），撤销旧扫描完成证据")
        }
        // Returning passes already covered views; it still must read the recovered top before ending.
        if (phase == Phase.RETURN_TOP && !atTop(shop)) return swipe(false)
        if (wholeShelf && phase == Phase.BROWSE && shelf.isEmpty()) {
            if (!atTop(shop)) {
                bottomRead = if (currentArea in listOf(3, 5) && sameGoods &&
                    shop.viewport?.atBottom == true && preciseRow(shop) && !shop.hasEdgePartial(false))
                    BottomRead(shop, currentArea, now, key) else null
                if (bottomRead != null && repeatedRow) verifiedRows[row] = capturedAt
                return swipe(false)
            }
            directionalSteps = 0 // The initial top search has its own budget, just like RETURN_TOP.
        }
        if (missing.isNotEmpty()) {
            bottomRead = null
            // Area 4 has three stock rows. A verified forward search can stop between rows;
            // partially exposed cards need another normal forward swipe, not repeated tiny nudges.
            // This is recovery navigation only: it does not mark the unread view as covered.
            val partialOnly = shop.items.none { it.visibility == LabyrinthShopItemVisibility.FULL } &&
                shop.items.any { it.visibility == LabyrinthShopItemVisibility.PARTIAL }
            val recovery = skippedRowRecovery
            if (recovery != null && partialOnly && key.fingerprint != 0L)
                return recoverSkippedRow(recovery, up = recoveryDirection(shop), now = now)
            if (recovery == null && lastAlignmentUp != false && currentArea == 4 && phase == Phase.BROWSE && topCovered &&
                completedViews.isNotEmpty() && shop.viewport?.atBottom == false && !atBottom(shop) &&
                partialOnly && key.fingerprint != 0L)
                return swipe(true)
            val needsAlignment = !shop.layoutReady || shop.items.none { it.visibility == LabyrinthShopItemVisibility.FULL } ||
                shop.items.any { it.visibility == LabyrinthShopItemVisibility.FULL && it.status == LabyrinthShopItemStatus.UNKNOWN }
            if (needsAlignment && now - viewStartedAt >= ALIGN_WAIT) {
                if (recovery != null) return recoverSkippedRow(recovery, up = recoveryDirection(shop), now = now)
                if (alignmentAttempts < MAX_ALIGNMENT_ATTEMPTS) return Step.Reposition(
                    up = if (lastAlignmentUp == false) false
                        else if (currentArea == 4) !atBottom(shop) else shop.viewport?.atBottom != true,
                )
            }
            if (readTimedOut(now)) return fail("商店可见商品未完成识别：" + missing.joinToString("、"))
            return Step.Wait("等待本页可见商品识别完成：" + missing.joinToString("、"))
        }
        pendingSlots = emptyList()
        if (wholeShelf) {
            when (merge(shop, allowNew = phase == Phase.BROWSE)) {
                MergeResult.MERGED -> {
                    if (revisit) verifiedRevisits.incrementAndGet()
                    if (repeatedRow && sameGoods && !unexpectedChange) {
                        if (verifiedRows.size >= 6) verifiedRows.clear()
                        verifiedRows[row] = capturedAt
                    }
                    val recovery = skippedRowRecovery
                    if (recovery != null && shelf.keys.none { it.row == recovery.missingRow })
                        return recoverSkippedRow(recovery, up = true, now = now)
                    skippedRowRecovery = null
                    lastAlignmentUp = null
                }
                MergeResult.SKIPPED_ROW -> return recoverSkippedRow(requireNotNull(skippedRowRecovery), up = false, now = now)
                MergeResult.FAILED -> {
                    skippedRowRecovery?.let { return recoverSkippedRow(it, up = recoveryDirection(shop), now = now) }
                    if (readTimedOut(now)) return fail("商店货架位置或商品无法复核")
                    if (alignmentAttempts < MAX_ALIGNMENT_ATTEMPTS) return Step.Reposition(
                        up = when {
                            lastAlignmentUp == false -> false
                            atTop(shop) && shop.hasEdgePartial(top = true) -> false
                            shop.viewport == null -> !lastSwipeUp
                            else -> !atBottom(shop)
                        },
                    )
                    return Step.Wait("等待可定位的整行商品")
                }
            }
        } else {
            lastAlignmentUp = null
        }
        // Completing here removes a redundant evaluation tick only when the
        // visible goods (including prices) already agree on two fresh frames.
        if (wholeShelf && phase == Phase.BROWSE && sameGoods && shop.coinBalanceConfirmed &&
            shop.coinBalance != null && skippedRowRecovery == null) {
            val bottom = bottomRead
            val reverse = bottom != null && bottom.area == currentArea && now - bottom.time in 0..12_000 &&
                shop.viewport?.atTop == true && !atBottom(shop) && preciseRow(shop) &&
                restoreBottom(shop, bottom)
            val restored = !reverse && repeatedRow && corroborated && restoreSale()
            if (reverse || restored || (shop.viewport?.atBottom == true && (topCovered || atTop(shop)) &&
                    hasContinuousRows(shop))) {
                completedViews += key
                topCovered = true
                bottomCovered = true
                phase = Phase.COMPLETE
                directionalSteps = 0
                alignmentAttempts = 0
                seekTargetKey = null
                viewStartedAt = now
            }
        }
        bottomRead = null
        if (receipt?.top?.area == 5 && !complete) {
            countFallback(when {
                currentArea != 5 -> "区域变化"
                image == null -> "图像或布局"
                !repeatedRow || !corroborated || !sameGoods -> "独立帧不一致"
                else -> saleReason
            })
        }
        receipt = null
        lastReadView = key; lastReadSemantic = semantic
        lastWasTop = atTop(shop)
        lastWasBottom = atBottom(shop)
        if (phase != Phase.COMPLETE) {
            if (!wholeShelf || !atBottom(shop) || !shop.hasEdgePartial(top = false)) alignmentAttempts = 0
        } else if (seekTargetKey != null && seekTargetKey in currentOffers) {
            alignmentAttempts = 0
            seekTargetKey = null
        }
        if (phase == Phase.RETURN_TOP) {
            phase = if (topCovered && bottomCovered) Phase.COMPLETE else Phase.BROWSE
            directionalSteps = 0; alignmentAttempts = 0; seekTargetKey = null; viewStartedAt = now
        }
        return Step.Evaluate(
            complete,
            skipUnresolved = shop.items.any {
                it.visibility == LabyrinthShopItemVisibility.FULL && it.status == LabyrinthShopItemStatus.AVAILABLE &&
                    it.categoryState == LabyrinthShopCategoryState.EXHAUSTED
            },
        )
    }

    @Synchronized fun readTimedOut(now: Long) = viewStartedAt != Long.MIN_VALUE && now - viewStartedAt >= ITEM_READ_TIMEOUT

    @Synchronized fun deferReadTimeout(now: Long) {
        viewStartedAt = maxOf(viewStartedAt, now)
    }

    /** No Buy is insufficient: the exact current visible read must have finished as well. */
    @Synchronized fun advance(shop: LabyrinthShopObservation, now: Long): Step {
        failure?.let { return Step.Stop(it) }
        if (skippedRowRecovery != null) return Step.Wait("商店仍有缺失的商品行，等待补扫")
        if (unreadSlots(shop).isNotEmpty()) {
            if (readTimedOut(now)) return fail("本页商品识别超时，未完成覆盖，不回顶、不刷新")
            return Step.Wait("本页识别尚未完成，不回顶、不刷新")
        }
        val semantic = semanticKey(shop)
        val key = readKey(shop, semantic)
        if (lastReadView != key || lastReadSemantic != semantic)
            return Step.Wait("本页读取证据与当前画面不一致")
        return when (phase) {
            Phase.BROWSE -> {
                completedViews += key
                if (atTop(shop)) topCovered = true
                if (atBottom(shop)) {
                    if (wholeShelf && !hasContinuousRows(shop)) {
                        if (shop.hasEdgePartial(top = false) && alignmentAttempts < MAX_ALIGNMENT_ATTEMPTS)
                            return Step.Reposition(up = true)
                        return fail("整店货架存在未覆盖的商品行")
                    }
                    bottomCovered = true
                    phase = if (topCovered && (wholeShelf || atTop(shop))) Phase.COMPLETE else Phase.RETURN_TOP
                    directionalSteps = 0; alignmentAttempts = 0; seekTargetKey = null; viewStartedAt = now
                    Step.Wait("底部可见商品已读取且无合规购买项，结束本轮搜索并复核")
                } else swipe(true)
            }
            Phase.RETURN_TOP -> Step.Wait("等待回顶部完成识别复核")
            Phase.COMPLETE -> Step.Evaluate(true)
        }
    }

    @Synchronized fun submitSwipe(
        up: Boolean, shop: LabyrinthShopObservation, now: Long, alignment: Boolean = false,
    ): KernelActionPermit.Token {
        receipt = null
        plannedSale = null
        if (up || alignment || bottomRead?.key != ViewKey(shop.visualFingerprint, shop.viewport?.position) ||
            bottomRead?.view?.let { semanticKey(it) != semanticKey(shop) } == true) bottomRead = null
        val id = ++generation
        val permit = swipePermit.issue(id, now, "confirmed")
        val recoveryBefore = if (alignment && skippedRowRecovery != null) shop.recoveryPosition() else null
        pending = Pending(id, permit, up, alignment, now, ViewKey(shop.visualFingerprint, shop.viewport?.position), recoveryBefore)
        return permit
    }
    @Synchronized fun swipeExecuted(permit: KernelActionPermit.Token, completedAt: Long): Boolean {
        val action = pending?.takeIf { it.permit === permit && it.completedAt == null } ?: return false
        swipePermit.revoke("swipe_executed")
        action.completedAt = completedAt
        if (action.alignment) {
            if (action.recoveryBefore == null) alignmentAttempts++
            lastAlignmentUp = action.up
        } else {
            directionalSteps++
            lastSwipeUp = action.up
            lastAlignmentUp = null
        }
        currentOffers = emptyMap()
        requiredAfter = completedAt + effectiveSettleMillis
        clearStability()
        return true
    }
    @Synchronized fun swipeNotExecuted(permit: KernelActionPermit.Token, reason: String? = null) {
        if (pending?.permit !== permit) return
        forgetRows()
        bottomRead = null
        swipePermit.revoke("swipe_cancelled")
        pending = null
        if (reason != null) failure = "商店手势被拒绝：" + reason
        clearStability()
    }

    @Synchronized fun onNonShopFrame(capturedAt: Long) {
        if (capturedAt < lastCapturedAt) return
        forgetRows()
        previousImage = null
        bottomRead = null
        // A slower SHOP detail from before this page change cannot authorize another swipe.
        requiredAfter = maxOf(requiredAfter, capturedAt)
        pending?.let { swipeNotExecuted(it.permit) }
    }

    /** A successful purchase removes stock; it never forces a return swipe. */
    @Synchronized fun purchased(completedAt: Long) {
        val sale = plannedSale?.takeIf { completedAt - it.top.at in 1..15_000 && wholeShelf && complete }
        if (lastArea == 5 && sale == null) countFallback(if (plannedSale == null) saleReason else "收据过期")
        if (wholeShelf) clearCoverage() else {
            if (lastWasTop) topCovered = false
            bottomCovered = false
            completedViews.remove(lastReadView)
        }
        invalidateView(completedAt + effectiveSettleMillis)
        receipt = sale
    }

    @Synchronized fun wholeShelfItems(shop: LabyrinthShopObservation? = null): List<LabyrinthShopItemMatch> {
        if (!wholeShelf || !complete) return emptyList()
        if (shop != null) {
            val semantic = semanticKey(shop)
            if (unreadSlots(shop).isNotEmpty() || lastReadSemantic != semantic || lastReadView != readKey(shop, semantic))
                return emptyList()
        }
        return shelf.values.map(Offer::item)
    }

    @Synchronized fun currentOffer(key: String): LabyrinthShopItemMatch? {
        val offer = currentOffers[key]
        plannedSale = null
        saleReason = if (lastWasTop) "上排证据不足" else "下排购买"
        val top = visibleTop ?: return offer
        if (complete && offer != null && shelf.size == 6 && pending == null) {
            val items = (0..5).map { shelf[Slot(it/3,it%3)]?.item ?: return offer }
            val index = items.indexOfFirst { it.offerKey == key }
            saleReason = "特殊商品或库存不全"
            if (index in 0..2 && items[index].purchasable && items[index].relicMatch?.relicId != "40003" &&
                items[index].stockIdentity() == offer.stockIdentity() && !items[index].choiceRoleImprint &&
                (top.area == 5 || items.none { it.choiceRoleImprint }) &&
                items.drop(3).all { it.status == LabyrinthShopItemStatus.DISABLED ||
                    (top.area == 5 || it.kind == LabyrinthShopItemKind.ROLE_IMPRINT) && LabyrinthShopPolicyKt.isIdentifiedOffer(it) })
                plannedSale = Sale(top,items,index)
        }
        return offer
    }

    // Reconcile a single purchase with two NEW reads of the compacted stock.
    // Only the live top row is in currentOffers. Selecting any lower offer
    // still requires seeking it, full recognition and the engine's price gate.
    private fun restoreSale(): Boolean {
        val before = receipt ?: return false
        val top = visibleTop ?: return false
        if (top.area != before.top.area || top.at - before.top.at !in 1..20_000 ||
            shelf.size != 3 || shelf.keys.any { it.row != 0 }) return fallback("收据过期或布局变化")
        val debit = before.top.coins - top.coins
        val base = LabyrinthShopPolicyKt.shopBasePrice(before.bought) ?: return fallback("价格未知")
        val price = before.bought.observedPrice
        if (debit <= 0 || (if (price != null) debit != price else
            listOf(100,90,75,65).none { debit == base * it / 100 })) return fallback("扣款不符")
        val stock = before.items.takeWhile { it.purchasable }
        if (before.index !in stock.indices || before.items.drop(stock.size).any { it.status != LabyrinthShopItemStatus.DISABLED } ||
            stock.any { !LabyrinthShopPolicyKt.isIdentifiedOffer(it) }) return fallback("库存不完整")
        val remaining = stock.filterIndexed { i,_ -> i != before.index }
        // If affordability could have changed an offscreen button, read it directly.
        if (remaining.drop(3).any { (it.observedPrice ?: LabyrinthShopPolicyKt.shopBasePrice(it)
                ?: Int.MAX_VALUE) > top.coins }) return fallback("余额变化需读按钮")
        for (col in 0..2) {
            val actual = shelf[Slot(0,col)]?.item ?: return false
            val wanted = remaining.getOrNull(col)
            if (wanted == null && actual.status != LabyrinthShopItemStatus.DISABLED ||
                wanted != null && wanted.stockIdentity() != actual.stockIdentity()) return fallback("上排移位不符")
            val after = top.image.cards[col]
            if (before.top.image.cards[col].sold != (col+3 >= stock.size) ||
                after.sold != (col+3 >= remaining.size)) return fallback("售罄标记不符")
            if (!after.sold && (col == 2 || !after.agrees(before.top.image.cards[col+1]))) return fallback("下排图像不符")
        }
        for (col in 0..2) {
            val key = "$revision:1:$col"
            val slot = before.items[col+3]
            val item = remaining.getOrNull(col+3)
            val status = item?.status ?: LabyrinthShopItemStatus.DISABLED
            val model = slot.copy(slot.slotId, slot.screenRect, slot.buyButtonRect, 0.0, 0.0, status,
                item?.relicMatch, item?.kind ?: LabyrinthShopItemKind.UNKNOWN, item?.titleText, item?.roleImprintLabel,
                item?.choiceRoleImprint ?: false, null, LabyrinthShopCategoryState.READY, 0, false, LabyrinthShopItemVisibility.FULL,
                slot.titleRect, key, item?.observedPrice, slot.`getMinRelicConfidence$core`())
            shelf[Slot(1,col)] = Offer(model,1000,false)
        }
        compactReads.incrementAndGet()
        if (top.area == 5) fifthReads.incrementAndGet()
        return true
    }

    @Synchronized fun seekTop(): Step {
        if (complete) {
            phase = Phase.RETURN_TOP
            directionalSteps = 0
            alignmentAttempts = 0
            seekTargetKey = null
        }
        return swipe(up = false)
    }

    @Synchronized fun seek(key: String, shop: LabyrinthShopObservation): Step {
        val targetSlot = shelf.entries.firstOrNull { it.value.item.offerKey == key }
            ?: return Step.Reacquire("商品位置已过期，重新扫描整店")
        if (seekTargetKey != key) {
            seekTargetKey = key
            alignmentAttempts = 0
        }
        val offer = targetSlot.value
        val position = shop.viewport?.position
        val target = offer.position
        if (position == null) locatedView?.let { return swipe(up = targetSlot.key.row > it.row) }
        if (target != null && position == target) return fail("已回到商品视口，但当前画面没有匹配的完整商品")
        val delta = if (position != null && target != null) abs(target - position) else null
        return if (delta != null && delta < SEEK_REPOSITION_MAX_DELTA) {
            if (alignmentAttempts >= MAX_ALIGNMENT_ATTEMPTS) fail("未能对齐目标商品")
            else Step.Reposition(up = target!! > position!!, ratio = seekRepositionRatio(delta))
        } else swipe(up = if (position != null && target != null) target > position else atTop(shop) || !offer.atTop)
    }

    private fun seekRepositionRatio(delta: Int): Float =
        (delta / 1000f * 1.45f + 0.08f).coerceIn(MIN_SEEK_REPOSITION_RATIO, MAX_SEEK_REPOSITION_RATIO)

    private fun recoveryDirection(shop: LabyrinthShopObservation): Boolean = when {
        atTop(shop) -> true
        atBottom(shop) -> false
        else -> lastAlignmentUp == true
    }

    private fun recoverSkippedRow(recovery: SkippedRowRecovery, up: Boolean, now: Long): Step {
        if (readTimedOut(now) || recovery.moves >= MAX_SKIPPED_ROW_MOVES || recovery.noMotion >= MAX_SKIPPED_ROW_NO_MOTION)
            return fail("商店未能补齐第 ${recovery.missingRow + 1} 行商品，保留诊断")
        val ratio = if (up) DEFAULT_REPOSITION_RATIO else SKIPPED_ROW_REPOSITION_RATIO
        return Step.Reposition(up, ratio + recovery.noMotion * SKIPPED_ROW_RETRY_RATIO_STEP)
    }

    private fun LabyrinthShopObservation.recoveryPosition() =
        RecoveryPosition(viewport, items.map { it.buyButtonRect.top }.distinct().sorted())

    private fun RecoveryPosition.movedTo(after: RecoveryPosition, up: Boolean): Boolean {
        val beforeOffset = viewport?.scrollOffsetPixels
        val afterOffset = after.viewport?.scrollOffsetPixels
        if (beforeOffset != null && afterOffset != null && abs(afterOffset - beforeOffset) > RECOVERY_PIXEL_TOLERANCE)
            return true
        if (viewport != null && after.viewport != null && abs(after.viewport.position - viewport.position) > COMPLETE_POSITION_TOLERANCE)
            return true
        // Button rows can still translate when the thumb is absent or stays within a boundary tolerance.
        return rowTops.isNotEmpty() && rowTops.size == after.rowTops.size && rowTops.indices.all { index ->
            val shift = after.rowTops[index] - rowTops[index]
            if (up) shift < -RECOVERY_PIXEL_TOLERANCE else shift > RECOVERY_PIXEL_TOLERANCE
        }
    }

    private fun preciseRow(view: LabyrinthShopObservation): Boolean {
        if (!view.coinBalanceConfirmed || view.coinBalance == null || view.viewport?.scrollOffsetPixels == null ||
            (view.rowPitchPixels ?: 0) <= 0) return false
        val row = view.items.filter { it.visibility == LabyrinthShopItemVisibility.FULL }
        return row.size == 3 && row.map { it.buyButtonRect.top }.distinct().size == 1 &&
            row.map { it.buyButtonRect.left }.distinct().size == 3 &&
            row.all { it.status == LabyrinthShopItemStatus.DISABLED ||
                (it.purchasable && LabyrinthShopPolicyKt.isIdentifiedOffer(it) &&
                    (it.observedPrice ?: LabyrinthShopPolicyKt.shopBasePrice(it)) != null &&
                    it.categoryState == LabyrinthShopCategoryState.READY && !it.imprintLabelPending) }
    }

    private fun restoreBottom(top: LabyrinthShopObservation, saved: BottomRead): Boolean {
        val bottom = saved.view
        if (top.coinBalance != bottom.coinBalance || bottom.rowPitchPixels != top.rowPitchPixels ||
            shelf.size != 3 || shelf.keys.any { it.row != 0 }) return false
        val y = bottom.items.first { it.visibility == LabyrinthShopItemVisibility.FULL }.buyButtonRect.top
        val offset = bottom.viewport?.scrollOffsetPixels ?: return false
        val pitch = top.rowPitchPixels ?: return false
        val distance = (y + offset - (topY ?: return false)) / pitch
        if (!distance.isFinite() || abs(distance - 1.0) > 0.15 || offset <= 0) return false
        // Never expose an offscreen offer as a tap target.
        val live = currentOffers
        val location = locatedView
        val ok = merge(bottom, true) == MergeResult.MERGED && shelf.size == 6 && hasContinuousRows(bottom)
        currentOffers = live
        locatedView = location
        if (ok) completedViews += saved.key else {
            shelf.keys.removeAll { it.row != 0 }
            skippedRowRecovery = null
        }
        return ok
    }

    private fun hasContinuousRows(shop: LabyrinthShopObservation): Boolean {
        val rows = shelf.keys.groupBy(Slot::row)
        if (rows.isEmpty() || rows.keys.sorted() != (0..rows.keys.max()).toList() || shop.hasEdgePartial(top = false)) return false
        return shop.rowPitchPixels == null || rows.values.all { it.map(Slot::column).toSet() == setOf(0, 1, 2) }
    }

    private fun LabyrinthShopObservation.hasEdgePartial(top: Boolean): Boolean {
        val full = items.filter { it.visibility == LabyrinthShopItemVisibility.FULL }
        val edge = if (top) full.minOf { it.buyButtonRect.top } else full.maxOf { it.buyButtonRect.top }
        return items.any { it.visibility == LabyrinthShopItemVisibility.PARTIAL &&
            (if (top) it.buyButtonRect.top < edge else it.buyButtonRect.top > edge) }
    }

    private fun merge(shop: LabyrinthShopObservation, allowNew: Boolean): MergeResult {
        val rows = shop.items.filter { it.visibility == LabyrinthShopItemVisibility.FULL }
            .groupBy { it.buyButtonRect.top }.toSortedMap().values
            .map { row -> row.sortedBy { it.buyButtonRect.left } }
        if (shop.rowPitchPixels != null && rows.any { it.size != 3 }) return MergeResult.FAILED
        val pitch = shop.rowPitchPixels ?: rows.zipWithNext().firstOrNull()?.let { (a, b) ->
            b.first().buyButtonRect.top - a.first().buyButtonRect.top
        }
        val firstY = rows.first().first().buyButtonRect.top
        if (atTop(shop) && shop.hasEdgePartial(top = true)) return MergeResult.FAILED
        if (atTop(shop) && topY == null) topY = firstY
        val relativeRows = rows.mapIndexed { index, row ->
            if (pitch != null && pitch > 0) ((row.first().buyButtonRect.top - firstY) / pitch.toDouble()).roundToInt()
            else index
        }
        fun candidate(first: Int) = rows.flatMapIndexed { index, row ->
            row.mapIndexed { column, item -> Slot(first + relativeRows[index], column) to item }
        }
        fun matches(first: Int, located: Boolean = false) = candidate(first).all { (slot, item) ->
            val prior = shelf[slot]?.item
            slot.row >= 0 && when {
                prior == null -> allowNew
                prior.stockIdentity() == item.stockIdentity() -> true
                // Dimmed icon matches on sold/disabled cards can flicker around the relic confidence
                // threshold; match semanticKey() only when geometry already located this row.
                prior.status == LabyrinthShopItemStatus.DISABLED && item.status == LabyrinthShopItemStatus.DISABLED ->
                    located
                // Only geometry can locate a card whose identification changed across reads.
                else -> located && shop.rowPitchPixels != null &&
                    (prior.status == LabyrinthShopItemStatus.UNCONFIRMED || item.status == LabyrinthShopItemStatus.UNCONFIRMED ||
                        prior.purchasable && item.purchasable && prior.observedPrice == item.observedPrice &&
                        (prior.skippedAfterReading() || item.skippedAfterReading()))
            }
        }
        val geometric = if (pitch != null && pitch > 0 && shop.viewport?.scrollOffsetPixels != null && topY != null) {
            val row = (firstY + shop.viewport!!.scrollOffsetPixels!! - requireNotNull(topY)) / pitch
            row.roundToInt().takeIf { abs(it - row) <= 0.32 && matches(it, located = true) }
        } else if (shop.viewport == null && pitch != null && !atTop(shop)) {
            locatedView?.firstRowAt(firstY, pitch, shop.goodsLines)?.takeIf { matches(it, located = true) }
        } else null
        val first = (if (atTop(shop)) 0.takeIf { matches(it, located = true) } else geometric ?: run {
            val onSamePosition = shelf.entries.filter { it.value.position != null &&
                it.value.position == shop.viewport?.position }.map { it.key.row }.minOrNull()?.takeIf(::matches)
            onSamePosition ?: (0..(shelf.keys.maxOfOrNull(Slot::row) ?: -1)).filter { start ->
                matches(start) && candidate(start).count { (slot, item) ->
                    val earlier = shelf[slot]
                    val from = earlier?.position
                    val to = shop.viewport?.position
                    val movement = earlier?.item?.buyButtonRect?.top?.minus(item.buyButtonRect.top)
                    item.stockIdentity().name != null && !item.skippedAfterReading() && earlier?.item?.skippedAfterReading() == false &&
                        from != null && to != null && movement != null &&
                        ((to > from && movement > 2) || (to < from && movement < -2))
                } >= 2
            }.singleOrNull()
        }) ?: return MergeResult.FAILED
        val mapped = candidate(first)
        // Geometric evidence may establish an adjacent row but cannot certify a skipped row.
        if (allowNew) {
            val missingRow = (0 until first).firstOrNull { row -> shelf.keys.none { it.row == row } }
            if (missingRow != null) {
                if (skippedRowRecovery == null) skippedRowRecovery = SkippedRowRecovery(missingRow)
                return MergeResult.SKIPPED_ROW
            }
        }
        currentOffers = mapped.associate { (slot, item) ->
            val key = "$revision:${slot.row}:${slot.column}"
            val identified = item.run {
                copy(slotId, screenRect, buyButtonRect, buyButtonScore, buyButtonEnabledEvidence, status,
                    relicMatch, kind, titleText, roleImprintLabel, choiceRoleImprint, titleEvidenceId,
                    categoryState, categoryAttempt, imprintLabelPending, visibility, titleRect, key,
                    observedPrice, `getMinRelicConfidence$core`())
            }
            val prior = shelf[slot]?.item
            if (prior == null || prior.status != item.status || prior.skippedAfterReading() != item.skippedAfterReading())
                shelf[slot] = Offer(identified, shop.viewport?.position, atTop(shop))
            key to identified
        }
        locatedView = shop.rowPitchPixels?.let { LocatedView(first, firstY, it, shop.goodsLines) }
        return MergeResult.MERGED
    }

    /** Test the pixel translation for every row offset with observable overlap, including row aliases. */
    private fun LocatedView.firstRowAt(firstY: Int, newPitch: Int, current: List<Int>): Int? {
        val origin = topY ?: return null
        if (pitch <= 0 || pitch != newPitch || current.isEmpty() || current.size != lines.size) return null
        val reach = lines.size / pitch + 2
        val delta = (-reach..reach).singleOrNull { rows ->
            val first = row + rows
            if (first < 0 || origin + first * pitch - firstY < -2) return@singleOrNull false
            val dy = y - firstY + rows * pitch
            (-2..2).any { jitter -> linesMatch(current, dy + jitter) }
        }
        return delta?.let { row + it }
    }

    private fun LocatedView.linesMatch(current: List<Int>, dy: Int): Boolean {
        val start = maxOf(0, -dy)
        val end = minOf(current.size, lines.size - dy)
        if (end - start < pitch / 3) return false
        var compared = 0
        var matched = 0
        val patterns = mutableSetOf<Int>()
        for (i in start until end step 3) {
            val before = lines[i + dy]
            val after = current[i]
            if (maxOf(before.countOneBits(), after.countOneBits()) < 4) continue
            compared++
            if ((before xor after).countOneBits() <= 2) {
                matched++
                patterns += before
            }
        }
        // Flat panels and repeated horizontal borders cannot establish a displacement.
        return patterns.size >= 8 && matched * 10 >= compared * 9
    }

    @Synchronized fun diagnostics(): Map<String, String> = mapOf(
        "phase" to phase.name, "generation" to generation.toString(), "capturedAt" to lastCapturedAt.toString(),
        "stableFrames" to stableFrames.toString(), "position" to (stable?.position?.toString() ?: "unknown"),
        "topRead" to topCovered.toString(), "bottomRead" to bottomCovered.toString(),
        "coveredViews" to completedViews.size.toString(), "unread" to pendingSlots.joinToString("、"),
        "alignmentAttempts" to alignmentAttempts.toString(), "pendingAction" to (pending?.id?.toString() ?: "none"),
        "missingRow" to (skippedRowRecovery?.missingRow?.toString() ?: "none"),
        "escalationTier" to instabilityEscalation.toString(),
        "effectiveSettleMillis" to effectiveSettleMillis.toString(),
        "lastReacquireReason" to lastReacquireReason)

    @Synchronized fun readingReason(shop: LabyrinthShopObservation): String? =
        unreadSlots(shop).takeIf { it.isNotEmpty() }?.joinToString("、")

    private fun unreadSlots(shop: LabyrinthShopObservation): List<String> {
        if (!shop.layoutReady || shop.visualFingerprint == 0L) return listOf("可见卡片布局未对齐")
        val full = shop.items.filter { it.visibility == LabyrinthShopItemVisibility.FULL }
        if (full.isEmpty()) return listOf("没有已对齐的完整可见商品")
        return full.mapNotNull { item -> when {
            wholeShelf && item.blocksWholeShelf(shop.coinBalance?.takeIf { shop.coinBalanceConfirmed }) -> item.slotId
            wholeShelf -> null
            item.status == LabyrinthShopItemStatus.UNKNOWN -> item.slotId + "按钮待确认"
            item.status == LabyrinthShopItemStatus.DISABLED || item.status == LabyrinthShopItemStatus.UNCONFIRMED -> null
            item.categoryState == LabyrinthShopCategoryState.READING -> item.slotId + "类别待确认"
            item.categoryState == LabyrinthShopCategoryState.EXHAUSTED -> null
            item.kind == LabyrinthShopItemKind.UNKNOWN -> item.slotId + "类别待确认"
            item.kind == LabyrinthShopItemKind.ROLE_IMPRINT && item.imprintLabelPending -> item.slotId + "印记形式或职能名待确认"
            else -> null
        } }
    }
    private fun semanticKey(shop: LabyrinthShopObservation) = shop.items.filter { it.visibility == LabyrinthShopItemVisibility.FULL }
        .joinToString("|") { if (it.status == LabyrinthShopItemStatus.DISABLED) it.slotId + ":DISABLED"
            else it.slotId + ":" + it.status + ":" + it.categoryState + ":" + it.kind + ":" +
                (it.relicMatch?.relicId ?: "") + ":" +
                (it.roleImprintLabel ?: "") + ":" + it.choiceRoleImprint + ":" + (it.observedPrice?.toString() ?: "") }
    private fun readKey(shop: LabyrinthShopObservation, semantic: String?): ViewKey {
        val position = shop.viewport?.position
        val last = lastReadView
        if (complete && pending == null && last?.position != null && position != null &&
            semantic != null && semantic == lastReadSemantic &&
            atTop(shop) == lastWasTop && atBottom(shop) == lastWasBottom &&
            abs(position - last.position) <= COMPLETE_POSITION_TOLERANCE) return last
        return ViewKey(shop.visualFingerprint, position)
    }

    private fun invalidateView(capturedAfter: Long) {
        forgetRows()
        bottomRead = null
        swipePermit.revoke("scan_invalidated")
        generation++; phase = Phase.BROWSE; pending = null; requiredAfter = capturedAfter
        lastCapturedAt = Long.MIN_VALUE; lastFreshAt = Long.MIN_VALUE
        lastReadView = null; lastReadSemantic = null; lastWasTop = false; lastWasBottom = false
        noMotionUp = 0; noMotionDown = 0; directionalSteps = 0; alignmentAttempts = 0; seekTargetKey = null; lastAlignmentUp = null; skippedRowRecovery = null; failure = null
        clearStability()
    }
    private fun clearCoverage() {
        fifthRetryAt = null
        receipt = null
        plannedSale = null
        imprintClose = false
        visibleTop = null
        previousImage = null
        forgetRows()
        bottomRead = null
        topCovered = false; bottomCovered = false; completedViews.clear()
        revision++; shelf.clear(); currentOffers = emptyMap(); topY = null; locatedView = null; seekTargetKey = null; lastAlignmentUp = null
    }
    @Synchronized fun atTop(shop: LabyrinthShopObservation) = shop.viewport?.atTop == true || noMotionDown >= 2
    @Synchronized fun atBottom(shop: LabyrinthShopObservation): Boolean {
        val viewport = shop.viewport
        if (viewport?.atBottom == true) return true
        // A measured thumb offset is stronger evidence than unchanged coarse goods pixels.
        return viewport?.scrollOffsetPixels == null && noMotionUp >= 2
    }
    private fun swipe(up: Boolean): Step = if (directionalSteps >= 6) fail("商店搜索达安全上限但未证实边界，保留诊断") else Step.Swipe(up)
    private fun fail(reason: String): Step.Stop { failure = reason; return Step.Stop(reason) }
    private fun clearStability() {
        precedingRow = null
        stable = null
        lastStableSemantic = null
        stableFrames = 0
        stabilityStartedAt = Long.MIN_VALUE
        viewStartedAt = Long.MIN_VALUE
        mismatchFrames = 0
        titleAttempts.clear()
    }
    private fun escalateInstability() {
        if (instabilityEscalation < SETTLE_TIERS.lastIndex) instabilityEscalation++
    }
    internal val effectiveSettleMillis: Long @Synchronized get() = SETTLE_TIERS[instabilityEscalation]
    // Keep the 2-frame match gate unchanged across escalation tiers so noisy captures do not stop on a 20s timeout;
    // escalation adds settle patience via effectiveSettleMillis instead of tightening frame rejection.
    private fun effectiveStableFrames(): Int = STABLE_FRAMES
    private fun buildReacquireReason(oldPos: Int?, newPos: Int?, oldSemantic: String?, newSemantic: String?): String {
        val parts = mutableListOf<String>()
        if (oldPos != newPos) parts += "pos:$oldPos->$newPos"
        if (oldSemantic != null && newSemantic != null && oldSemantic != newSemantic) {
            val oldSlots = oldSemantic.split('|').associateBy { it.substringBefore(':') }
            val newSlots = newSemantic.split('|').associateBy { it.substringBefore(':') }
            val changed = (oldSlots.keys + newSlots.keys).filter { oldSlots[it] != newSlots[it] }
            parts += "slots:${changed.joinToString(",").ifEmpty { "changed" }}"
        }
        return parts.joinToString("; ").ifEmpty { "unknown" }
    }
    companion object {
        @JvmField val fifthReads = java.util.concurrent.atomic.AtomicInteger()
        private val failures = mutableMapOf<String,Int>()
        @Synchronized private fun countFallback(reason: String) { failures[reason] = (failures[reason] ?: 0) + 1 }
        @JvmStatic @Synchronized fun drainFallbacks(): String =
            failures.entries.joinToString("、") { "${it.key} ${it.value} 次" }.also { failures.clear() }
        @JvmField val verifiedRevisits = java.util.concurrent.atomic.AtomicInteger()
        @JvmField val compactReads = java.util.concurrent.atomic.AtomicInteger()
        const val SETTLE_MILLIS = 700L
        private val SETTLE_TIERS = longArrayOf(SETTLE_MILLIS, 1_100L, 1_600L, 2_200L, 3_000L)
        const val ITEM_READ_TIMEOUT = 20_000L
        private const val STABLE_FRAMES = 2
        private const val MISMATCH_REACQUIRE_FRAMES = 2
        private const val STABILITY_RESETS_PER_ESCALATION = 3
        private const val COMPLETE_POSITION_TOLERANCE = 15
        private const val ALIGN_WAIT = 1_500L
        private const val MAX_ALIGNMENT_ATTEMPTS = 2
        private const val ACTION_TIMEOUT = 8_000L
        private const val SEEK_REPOSITION_MAX_DELTA = 350
        const val DEFAULT_REPOSITION_RATIO = 0.15f
        const val SKIPPED_ROW_REPOSITION_RATIO = 0.45f
        private const val SKIPPED_ROW_RETRY_RATIO_STEP = 0.15f
        private const val MAX_SKIPPED_ROW_MOVES = 4
        private const val MAX_SKIPPED_ROW_NO_MOTION = 3
        private const val RECOVERY_PIXEL_TOLERANCE = 2
        private const val MIN_SEEK_REPOSITION_RATIO = 0.20f
        private const val MAX_SEEK_REPOSITION_RATIO = 0.60f
    }
}
