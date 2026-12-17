package com.agraj.drishti

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PathObstacleAnalyzerTest {

    @Test
    fun ignoresSideObjectsOutsideForwardCorridor() {
        val analyzer = PathObstacleAnalyzer()
        val sideObject = DetectionBox(
            label = "Plant",
            left = 0.01f,
            top = 0.35f,
            right = 0.16f,
            bottom = 0.70f,
            confidence = 0.85f
        )
        assertNull(analyzer.evaluate(listOf(sideObject), nowMs = 1_000L))
    }

    @Test
    fun ignoresFullFrameSceneAndHighOverheadBoxes() {
        val analyzer = PathObstacleAnalyzer()
        val fullScene = DetectionBox("Place", 0.01f, 0.02f, 0.99f, 0.98f, 0.9f)
        val overhead = DetectionBox("Home good", 0.42f, 0.02f, 0.58f, 0.22f, 0.9f)
        assertNull(analyzer.evaluate(listOf(fullScene, overhead), nowMs = 1_000L))
    }

    @Test
    fun classifiesFarVsNearIntensityAndAsksDidYouGetIt() {
        val analyzer = PathObstacleAnalyzer()
        val farBox = DetectionBox(
            label = "Chair",
            left = 0.44f,
            top = 0.40f,
            right = 0.56f,
            bottom = 0.55f,
            confidence = 0.8f,
            trackingId = 7
        )
        val farResult = analyzer.evaluate(listOf(farBox), nowMs = 1_000L)
        assertNotNull(farResult)
        assertEquals(ProximityLevel.LOW, farResult!!.proximity)
        assertTrue(farResult.shouldPromptConfirmation)
        assertTrue(farResult.spokenCue.contains("Did you get it?"))

        val nearBox = DetectionBox(
            label = "Chair",
            left = 0.25f,
            top = 0.28f,
            right = 0.75f,
            bottom = 0.92f,
            confidence = 0.9f,
            trackingId = 7
        )
        val nearResult = analyzer.evaluate(listOf(nearBox), nowMs = 2_000L)
        assertNotNull(nearResult)
        assertEquals(ProximityLevel.CRITICAL, nearResult!!.proximity)
        assertEquals(PathPosition.CENTER_BLOCKING, nearResult.position)
        assertTrue(nearResult.isApproaching)
        assertTrue(nearResult.shouldAlert)
    }

    @Test
    fun confirmationSuppressesNonCriticalRepeatUntilCooldownExpires() {
        val analyzer = PathObstacleAnalyzer()
        val mediumBox = DetectionBox(
            label = "Table",
            left = 0.36f,
            top = 0.45f,
            right = 0.64f,
            bottom = 0.72f,
            confidence = 0.85f,
            trackingId = 12
        )
        val first = analyzer.evaluate(listOf(mediumBox), nowMs = 10_000L)!!
        assertTrue(first.shouldAlert)

        analyzer.confirmObstacle(first.obstacleKey, nowMs = 11_000L)
        val duringAck = analyzer.evaluate(listOf(mediumBox), nowMs = 14_000L)!!
        assertFalse(duringAck.shouldAlert)
        assertFalse(duringAck.shouldPromptConfirmation)

        val afterAck = analyzer.evaluate(listOf(mediumBox), nowMs = 19_000L)!!
        assertTrue(afterAck.shouldAlert)
    }

    @Test
    fun suggestsClearSideForAvoidance() {
        val analyzer = PathObstacleAnalyzer()
        val leftCorridorBox = DetectionBox(
            label = "Bench",
            left = 0.22f,
            top = 0.48f,
            right = 0.44f,
            bottom = 0.80f,
            confidence = 0.8f
        )
        val result = analyzer.evaluate(listOf(leftCorridorBox), nowMs = 5_000L)!!
        assertEquals(PathPosition.LEFT_CORRIDOR, result.position)
        assertEquals("Step slightly right", result.avoidanceHint)

        val rightCorridorBox = DetectionBox(
            label = "Bench",
            left = 0.56f,
            top = 0.48f,
            right = 0.78f,
            bottom = 0.80f,
            confidence = 0.8f
        )
        val rightResult = analyzer.evaluate(listOf(rightCorridorBox), nowMs = 9_000L)!!
        assertEquals(PathPosition.RIGHT_CORRIDOR, rightResult.position)
        assertEquals("Step slightly left", rightResult.avoidanceHint)
    }
}
