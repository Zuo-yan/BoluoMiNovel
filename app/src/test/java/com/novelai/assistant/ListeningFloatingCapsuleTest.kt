package com.novelai.assistant

import com.novelai.assistant.ui.listening.clampCapsuleOffset
import com.novelai.assistant.ui.listening.computeCapsuleBounds
import com.novelai.assistant.ui.listening.isCapsuleFractionMatched
import com.novelai.assistant.ui.listening.offsetForCapsuleFraction
import com.novelai.assistant.ui.listening.resolveCapsuleDragEnd
import com.novelai.assistant.ui.listening.resolveDragEndFallbackFraction
import com.novelai.assistant.ui.listening.resolveEffectiveCapsuleFraction
import com.novelai.assistant.ui.listening.shouldAwaitIntermediateBeforeTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningFloatingCapsuleTest {

    @Test
    fun clampCapsuleOffset_clampsOutOfBoundsCoordinatesToSafeRange() {
        val leftTop = clampCapsuleOffset(
            x = -40f,
            y = 10f,
            minX = 24f,
            maxX = 800f,
            minY = 80f,
            maxY = 1600f
        )
        assertEquals(24f, leftTop.x, 1e-4f)
        assertEquals(80f, leftTop.y, 1e-4f)

        val rightBottom = clampCapsuleOffset(
            x = 950f,
            y = 2000f,
            minX = 24f,
            maxX = 800f,
            minY = 80f,
            maxY = 1600f
        )
        assertEquals(800f, rightBottom.x, 1e-4f)
        assertEquals(1600f, rightBottom.y, 1e-4f)

        val inside = clampCapsuleOffset(
            x = 320f,
            y = 640f,
            minX = 24f,
            maxX = 800f,
            minY = 80f,
            maxY = 1600f
        )
        assertEquals(320f, inside.x, 1e-4f)
        assertEquals(640f, inside.y, 1e-4f)
    }

    @Test
    fun clampCapsuleOffset_handlesInvertedBoundsAndNonFiniteInputsSafely() {
        val inverted = clampCapsuleOffset(
            x = 120f,
            y = 300f,
            minX = 200f,
            maxX = 100f,
            minY = 400f,
            maxY = 250f
        )
        assertEquals(200f, inverted.x, 1e-4f)
        assertEquals(400f, inverted.y, 1e-4f)

        val nonFinite = clampCapsuleOffset(
            x = Float.NaN,
            y = Float.POSITIVE_INFINITY,
            minX = 16f,
            maxX = 500f,
            minY = 60f,
            maxY = 1000f
        )
        assertEquals(16f, nonFinite.x, 1e-4f)
        assertEquals(60f, nonFinite.y, 1e-4f)
    }

    @Test
    fun resolveCapsuleDragEnd_snapsLeftWhenCenterIsLeftOfMidpoint() {
        // minX=100, maxX=700, capsuleWidth=200 => midpoint x is 400 (center 500)
        val result = resolveCapsuleDragEnd(
            x = 399f,
            y = 450f,
            minX = 100f,
            maxX = 700f,
            minY = 100f,
            maxY = 1100f,
            capsuleWidth = 200f
        )
        assertTrue(result.snappedLeft)
        assertEquals(100f, result.targetX, 1e-4f)
        assertEquals(450f, result.targetY, 1e-4f)
        assertEquals(0f, result.xFrac, 1e-4f)
        assertEquals(0.35f, result.yFrac, 1e-4f)
    }

    @Test
    fun resolveCapsuleDragEnd_snapsRightAtOrPastMidpointAndClampsOvershoot() {
        val atMidpoint = resolveCapsuleDragEnd(
            x = 400f,
            y = 850f,
            minX = 100f,
            maxX = 700f,
            minY = 100f,
            maxY = 1100f,
            capsuleWidth = 200f
        )
        assertFalse(atMidpoint.snappedLeft)
        assertEquals(700f, atMidpoint.targetX, 1e-4f)
        assertEquals(850f, atMidpoint.targetY, 1e-4f)
        assertEquals(1f, atMidpoint.xFrac, 1e-4f)
        assertEquals(0.75f, atMidpoint.yFrac, 1e-4f)

        val overshotRight = resolveCapsuleDragEnd(
            x = 1200f,
            y = 1400f,
            minX = 100f,
            maxX = 700f,
            minY = 100f,
            maxY = 1100f,
            capsuleWidth = 200f
        )
        assertFalse(overshotRight.snappedLeft)
        assertEquals(700f, overshotRight.targetX, 1e-4f)
        assertEquals(1100f, overshotRight.targetY, 1e-4f)
        assertEquals(1f, overshotRight.xFrac, 1e-4f)
        assertEquals(1f, overshotRight.yFrac, 1e-4f)
    }

    @Test
    fun narrowAndShortScreenDegradation_producesValidNonCollapsedBoundsAndZeroDivSafeFractions() {
        val narrowBounds = computeCapsuleBounds(
            screenWidthPx = 240f,
            screenHeightPx = 180f,
            capsuleWidthPx = 228f,
            capsuleHeightPx = 56f,
            marginPx = 12f,
            railClearancePx = 88f,
            minTopPx = 120f,
            bottomClearancePx = 90f
        )
        assertEquals(narrowBounds.minX, narrowBounds.maxX, 1e-4f)
        assertEquals(12f, narrowBounds.minX, 1e-4f)
        assertEquals(narrowBounds.minY, narrowBounds.maxY, 1e-4f)
        assertEquals(120f, narrowBounds.minY, 1e-4f)

        val resolved = resolveCapsuleDragEnd(
            x = 5f,
            y = 140f,
            minX = narrowBounds.minX,
            maxX = narrowBounds.maxX,
            minY = narrowBounds.minY,
            maxY = narrowBounds.maxY,
            capsuleWidth = 228f
        )
        assertFalse(resolved.snappedLeft)
        assertEquals(12f, resolved.targetX, 1e-4f)
        assertEquals(120f, resolved.targetY, 1e-4f)
        assertEquals(1f, resolved.xFrac, 1e-4f)
        assertEquals(0f, resolved.yFrac, 1e-4f)
    }

    @Test
    fun offsetForCapsuleFraction_restoresSavedPositionWithinNormalAndNarrowBounds() {
        val normal = offsetForCapsuleFraction(
            xFrac = 0f,
            yFrac = 0.5f,
            minX = 100f,
            maxX = 700f,
            minY = 100f,
            maxY = 1100f
        )
        assertEquals(100f, normal.x, 1e-4f)
        assertEquals(600f, normal.y, 1e-4f)

        val narrow = offsetForCapsuleFraction(
            xFrac = 0.78f,
            yFrac = 0.52f,
            minX = 12f,
            maxX = 12f,
            minY = 120f,
            maxY = 120f
        )
        assertEquals(12f, narrow.x, 1e-4f)
        assertEquals(120f, narrow.y, 1e-4f)
    }

    @Test
    fun resolveCapsuleDragEnd_preservesFallbackFractionsWhenAxisIsCollapsed() {
        // Horizontal collapsed (narrow window) preserves left-docked fallbackXFrac = 0f while updating yFrac
        val narrowHorizontal = resolveCapsuleDragEnd(
            x = 40f,
            y = 600f,
            minX = 12f,
            maxX = 12f,
            minY = 100f,
            maxY = 1100f,
            capsuleWidth = 228f,
            fallbackXFrac = 0f,
            fallbackYFrac = 0.2f
        )
        assertTrue(narrowHorizontal.snappedLeft)
        assertEquals(12f, narrowHorizontal.targetX, 1e-4f)
        assertEquals(600f, narrowHorizontal.targetY, 1e-4f)
        assertEquals(0f, narrowHorizontal.xFrac, 1e-4f)
        assertEquals(0.5f, narrowHorizontal.yFrac, 1e-4f)

        // Vertical collapsed (short split-screen) preserves fallbackYFrac while still snapping horizontally
        val shortVertical = resolveCapsuleDragEnd(
            x = 120f,
            y = 200f,
            minX = 24f,
            maxX = 700f,
            minY = 120f,
            maxY = 120f,
            capsuleWidth = 200f,
            fallbackXFrac = 1f,
            fallbackYFrac = 0.64f
        )
        assertTrue(shortVertical.snappedLeft)
        assertEquals(24f, shortVertical.targetX, 1e-4f)
        assertEquals(120f, shortVertical.targetY, 1e-4f)
        assertEquals(0f, shortVertical.xFrac, 1e-4f)
        assertEquals(0.64f, shortVertical.yFrac, 1e-4f)

        // Both collapsed with non-finite fallback safely clamps to defaults
        val bothCollapsedNonFinite = resolveCapsuleDragEnd(
            x = 12f,
            y = 120f,
            minX = 12f,
            maxX = 12f,
            minY = 120f,
            maxY = 120f,
            capsuleWidth = 228f,
            fallbackXFrac = Float.NaN,
            fallbackYFrac = Float.POSITIVE_INFINITY
        )
        assertFalse(bothCollapsedNonFinite.snappedLeft)
        assertEquals(1f, bothCollapsedNonFinite.xFrac, 1e-4f)
        assertEquals(0f, bothCollapsedNonFinite.yFrac, 1e-4f)
    }

    @Test
    fun rapidSequentialDrags_ignoreStaleDataStoreWriteAndPreservePendingFallbackOnCollapsedAxis() {
        val targetB = 0f to 0.35f
        val targetC = 1f to 0.72f

        // Drag 1 -> B, Drag 2 -> C before B's DataStore write commits.
        // When stale write B arrives, pending target C must NOT be cleared.
        val staleBState = resolveEffectiveCapsuleFraction(
            positionFrac = targetB,
            pendingSaveTarget = targetC
        )
        assertEquals(targetC, staleBState.effectiveFrac)
        assertEquals(targetC, staleBState.nextPendingTarget)
        assertFalse(staleBState.nextAwaitingIntermediate)

        // When C commits within tolerance, pendingSaveTarget clears cleanly.
        val committedCWithFloatJitter = 1f to (0.72f + 5e-5f)
        assertTrue(isCapsuleFractionMatched(committedCWithFloatJitter, targetC))
        val committedCState = resolveEffectiveCapsuleFraction(
            positionFrac = committedCWithFloatJitter,
            pendingSaveTarget = targetC
        )
        assertEquals(committedCWithFloatJitter, committedCState.effectiveFrac)
        assertNull(committedCState.nextPendingTarget)
        assertFalse(committedCState.nextAwaitingIntermediate)

        // Non-finite values never falsely match pending target.
        assertFalse(isCapsuleFractionMatched(Float.NaN to 0.72f, targetC))

        // During rapid second drag on a collapsed horizontal axis (A -> B -> C),
        // fallback must use uncommitted B rather than stale confirmed A.
        val confirmedA = 1f to 0.2f
        val fallbackForSecondDrag = resolveDragEndFallbackFraction(
            pendingSaveTarget = targetB,
            confirmedPositionFrac = confirmedA
        )
        val narrowSecondDragEnd = resolveCapsuleDragEnd(
            x = 12f,
            y = 700f,
            minX = 12f,
            maxX = 12f,
            minY = 100f,
            maxY = 1100f,
            capsuleWidth = 228f,
            fallbackXFrac = fallbackForSecondDrag.first,
            fallbackYFrac = fallbackForSecondDrag.second
        )
        assertTrue(narrowSecondDragEnd.snappedLeft)
        assertEquals(0f, narrowSecondDragEnd.xFrac, 1e-4f)
        assertEquals(0.6f, narrowSecondDragEnd.yFrac, 1e-4f)
    }

    @Test
    fun rapidRoundTripDragToOrigin_awaitsIntermediateBeforeClearingPendingTarget() {
        val originA = 1f to 0.25f
        val midB = 0f to 0.65f
        val returnC = 1f to 0.25f // C == A

        // Drag 1: A -> B (no previous pending target)
        assertFalse(
            shouldAwaitIntermediateBeforeTarget(
                previousPendingTarget = null,
                newTarget = midB,
                confirmedPositionFrac = originA
            )
        )

        // Drag 2: B -> A before B commits from DataStore (confirmedPositionFrac is still A)
        val awaiting = shouldAwaitIntermediateBeforeTarget(
            previousPendingTarget = midB,
            newTarget = returnC,
            confirmedPositionFrac = originA
        )
        assertTrue(awaiting)

        // Step 1: positionFrac is still A immediately after drag 2 -> keep pending C and keep awaiting B.
        val whileStillAtA = resolveEffectiveCapsuleFraction(
            positionFrac = originA,
            pendingSaveTarget = returnC,
            awaitingIntermediateBeforeTarget = true
        )
        assertEquals(returnC, whileStillAtA.effectiveFrac)
        assertEquals(returnC, whileStillAtA.nextPendingTarget)
        assertTrue(whileStillAtA.nextAwaitingIntermediate)

        // Step 2: stale B arrives -> capsule still stays at C, and awaiting flag clears to wait for final A.
        val whenIntermediateBArrives = resolveEffectiveCapsuleFraction(
            positionFrac = midB,
            pendingSaveTarget = returnC,
            awaitingIntermediateBeforeTarget = whileStillAtA.nextAwaitingIntermediate
        )
        assertEquals(returnC, whenIntermediateBArrives.effectiveFrac)
        assertEquals(returnC, whenIntermediateBArrives.nextPendingTarget)
        assertFalse(whenIntermediateBArrives.nextAwaitingIntermediate)

        // Step 3: final A arrives -> pending target clears cleanly.
        val whenFinalAArrives = resolveEffectiveCapsuleFraction(
            positionFrac = returnC,
            pendingSaveTarget = whenIntermediateBArrives.nextPendingTarget,
            awaitingIntermediateBeforeTarget = whenIntermediateBArrives.nextAwaitingIntermediate
        )
        assertEquals(returnC, whenFinalAArrives.effectiveFrac)
        assertNull(whenFinalAArrives.nextPendingTarget)
        assertFalse(whenFinalAArrives.nextAwaitingIntermediate)
    }
}
