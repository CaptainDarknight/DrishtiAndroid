package com.agraj.drishti

import kotlin.math.max
import kotlin.math.min

enum class ProximityLevel(val rank: Int, val label: String) {
    NONE(0, "Clear"),
    LOW(1, "Far"),
    MEDIUM(2, "Moderate"),
    HIGH(3, "Near"),
    CRITICAL(4, "Very close")
}

enum class PathPosition {
    CENTER_BLOCKING,
    LEFT_CORRIDOR,
    RIGHT_CORRIDOR
}

enum class SensitivityPreset(
    val title: String,
    val description: String,
    val minArea: Float,
    val overlapThreshold: Float
) {
    CONSERVATIVE("Focused", "Alerts mostly for objects squarely in your center path", 0.020f, 0.42f),
    BALANCED("Balanced", "Recommended for everyday outdoor and indoor walking", 0.012f, 0.30f),
    HIGH("Wide", "Earlier alerts including objects near the edges of your path", 0.008f, 0.22f)
}

data class DetectionBox(
    val label: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val confidence: Float,
    val trackingId: Int? = null
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val area: Float get() = width * height

    /** Perspective-shaped corridor centered on the direction the camera faces. */
    fun overlapsForwardPath(sensitivity: SensitivityPreset = SensitivityPreset.BALANCED): Boolean {
        if (width < 0.04f || height < 0.05f || area < sensitivity.minArea) return false
        if (width >= 0.92f && height >= 0.88f) return false
        if (bottom < 0.28f && area < 0.18f) return false

        val groundY = (0.35f * centerY + 0.65f * bottom).coerceIn(0f, 1f)
        val halfCorridor = 0.13f + 0.21f * groundY
        val corridorLeft = (0.5f - halfCorridor).coerceIn(0f, 1f)
        val corridorRight = (0.5f + halfCorridor).coerceIn(0f, 1f)
        val overlap = (min(right, corridorRight) - max(left, corridorLeft)).coerceAtLeast(0f)
        val spansCenter = left <= 0.48f && right >= 0.52f
        return spansCenter || (overlap / width) >= sensitivity.overlapThreshold
    }
}

data class PathObstacleAssessment(
    val box: DetectionBox,
    val position: PathPosition,
    val proximity: ProximityLevel,
    val isApproaching: Boolean,
    val avoidanceHint: String,
    val directionLabel: String,
    val shortStatus: String,
    val spokenCue: String,
    val shouldAlert: Boolean,
    val shouldPromptConfirmation: Boolean,
    val obstacleKey: String
)

/**
 * Evaluates raw camera detections to determine whether objects are genuinely in the user's
 * forward walking corridor, estimates near/far intensity tiers, tracks approach growth,
 * and manages "Did you get it?" user confirmation cooldowns.
 */
class PathObstacleAnalyzer {
    private data class TrackState(
        val initialArea: Float,
        var lastArea: Float,
        var lastSeenMs: Long
    )

    private val trackedObjects = HashMap<Int, TrackState>()
    private val confirmedUntilMs = HashMap<String, Long>()
    private var lastAlertAtMs = 0L
    private var lastAlertLevel = ProximityLevel.NONE
    private var lastPromptedKey: String? = null
    private var lastPromptedAtMs = 0L
    private var lastPromptedLevel = ProximityLevel.NONE

    fun evaluate(
        detections: List<DetectionBox>,
        sensitivity: SensitivityPreset = SensitivityPreset.BALANCED,
        askConfirmation: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): PathObstacleAssessment? {
        pruneStaleState(nowMs)

        val inPath = detections.filter { it.overlapsForwardPath(sensitivity) }
        if (inPath.isEmpty()) {
            lastAlertLevel = ProximityLevel.NONE
            return null
        }

        val scored = inPath.map { box ->
            val position = classifyPosition(box)
            val approaching = updateAndCheckApproach(box, nowMs)
            val proximity = classifyProximity(box, position, approaching)
            Triple(box, position, Pair(proximity, approaching))
        }

        val primary = scored.maxWithOrNull(
            compareBy<Triple<DetectionBox, PathPosition, Pair<ProximityLevel, Boolean>>> {
                it.third.first.rank
            }.thenBy {
                if (it.second == PathPosition.CENTER_BLOCKING) 1 else 0
            }.thenBy {
                it.first.area
            }
        ) ?: return null

        val box = primary.first
        val position = primary.second
        val proximity = primary.third.first
        val isApproaching = primary.third.second

        val directionLabel = when (position) {
            PathPosition.LEFT_CORRIDOR -> "left"
            PathPosition.RIGHT_CORRIDOR -> "right"
            PathPosition.CENTER_BLOCKING -> "ahead"
        }

        val avoidanceHint = computeAvoidanceHint(position, proximity, detections)
        val label = cleanLabel(box.label)
        val obstacleKey = box.trackingId?.let { "track:$it" } ?: "zone:${position.name}:$label"

        val ackExpiry = confirmedUntilMs[obstacleKey] ?: 0L
        val isAcknowledged = nowMs < ackExpiry && proximity != ProximityLevel.CRITICAL

        val cooldownMs = when (proximity) {
            ProximityLevel.CRITICAL -> 750L
            ProximityLevel.HIGH -> 1_150L
            ProximityLevel.MEDIUM -> 1_800L
            ProximityLevel.LOW -> 2_600L
            ProximityLevel.NONE -> 3_000L
        }

        val escalated = proximity.rank > lastAlertLevel.rank
        val shouldAlert = !isAcknowledged && (escalated || nowMs - lastAlertAtMs >= cooldownMs)
        if (shouldAlert) {
            lastAlertAtMs = nowMs
            lastAlertLevel = proximity
        }

        val promptExpired = obstacleKey != lastPromptedKey ||
            (nowMs - lastPromptedAtMs >= 11_000L) ||
            (proximity.rank > lastPromptedLevel.rank && proximity.rank >= ProximityLevel.HIGH.rank)

        val shouldPromptConfirmation = askConfirmation && shouldAlert && !isAcknowledged && promptExpired
        if (shouldPromptConfirmation) {
            lastPromptedKey = obstacleKey
            lastPromptedAtMs = nowMs
            lastPromptedLevel = proximity
        }

        val spokenCue = buildSpokenCue(
            label = label,
            position = position,
            proximity = proximity,
            isApproaching = isApproaching,
            avoidanceHint = avoidanceHint,
            askConfirmation = shouldPromptConfirmation
        )

        val shortStatus = buildString {
            append(proximity.label)
            if (isApproaching) append(" · approaching")
            append(" · ")
            append(
                when (position) {
                    PathPosition.CENTER_BLOCKING -> "in your path"
                    PathPosition.LEFT_CORRIDOR -> "on your left"
                    PathPosition.RIGHT_CORRIDOR -> "on your right"
                }
            )
            append(" · ")
            append(avoidanceHint)
        }

        return PathObstacleAssessment(
            box = box,
            position = position,
            proximity = proximity,
            isApproaching = isApproaching,
            avoidanceHint = avoidanceHint,
            directionLabel = directionLabel,
            shortStatus = shortStatus,
            spokenCue = spokenCue,
            shouldAlert = shouldAlert,
            shouldPromptConfirmation = shouldPromptConfirmation,
            obstacleKey = obstacleKey
        )
    }

    fun confirmObstacle(obstacleKey: String, nowMs: Long = System.currentTimeMillis()) {
        confirmedUntilMs[obstacleKey] = nowMs + 7_000L
    }

    fun reset() {
        trackedObjects.clear()
        confirmedUntilMs.clear()
        lastAlertAtMs = 0L
        lastAlertLevel = ProximityLevel.NONE
        lastPromptedKey = null
        lastPromptedAtMs = 0L
        lastPromptedLevel = ProximityLevel.NONE
    }

    private fun pruneStaleState(nowMs: Long) {
        val trackedIterator = trackedObjects.entries.iterator()
        while (trackedIterator.hasNext()) {
            if (nowMs - trackedIterator.next().value.lastSeenMs > 4_000L) {
                trackedIterator.remove()
            }
        }
        val ackIterator = confirmedUntilMs.entries.iterator()
        while (ackIterator.hasNext()) {
            if (nowMs >= ackIterator.next().value) {
                ackIterator.remove()
            }
        }
    }

    private fun updateAndCheckApproach(box: DetectionBox, nowMs: Long): Boolean {
        val id = box.trackingId ?: return false
        val current = box.area
        val state = trackedObjects[id]
        if (state == null) {
            trackedObjects[id] = TrackState(initialArea = current, lastArea = current, lastSeenMs = nowMs)
            return false
        }
        val grewSignificantly = (current - state.initialArea >= 0.020f) ||
            (current / state.initialArea.coerceAtLeast(0.002f) >= 1.28f && current - state.initialArea >= 0.010f)
        state.lastArea = current
        state.lastSeenMs = nowMs
        return grewSignificantly
    }

    private fun classifyPosition(box: DetectionBox): PathPosition {
        val groundY = (0.35f * box.centerY + 0.65f * box.bottom).coerceIn(0f, 1f)
        val innerHalf = 0.06f + 0.08f * groundY
        val innerLeft = 0.5f - innerHalf
        val innerRight = 0.5f + innerHalf
        val innerOverlap = (min(box.right, innerRight) - max(box.left, innerLeft)).coerceAtLeast(0f)
        val innerRatio = if (box.width > 0f) innerOverlap / box.width else 0f
        val spansCenter = box.left <= 0.48f && box.right >= 0.52f
        return when {
            spansCenter || innerRatio >= 0.40f || box.centerX in 0.42f..0.58f -> PathPosition.CENTER_BLOCKING
            box.centerX < 0.5f -> PathPosition.LEFT_CORRIDOR
            else -> PathPosition.RIGHT_CORRIDOR
        }
    }

    private fun classifyProximity(
        box: DetectionBox,
        position: PathPosition,
        isApproaching: Boolean
    ): ProximityLevel {
        val area = box.area
        val nearFeet = box.bottom >= 0.82f
        val midGround = box.bottom >= 0.68f
        return when {
            area >= 0.26f || (position == PathPosition.CENTER_BLOCKING && area >= 0.18f && box.bottom >= 0.78f) ->
                ProximityLevel.CRITICAL
            area >= 0.13f || (nearFeet && area >= 0.06f) || (isApproaching && area >= 0.08f) ->
                ProximityLevel.HIGH
            area >= 0.045f || (midGround && area >= 0.025f) || (isApproaching && area >= 0.022f) ->
                ProximityLevel.MEDIUM
            else ->
                ProximityLevel.LOW
        }
    }

    private fun computeAvoidanceHint(
        position: PathPosition,
        proximity: ProximityLevel,
        allDetections: List<DetectionBox>
    ): String {
        if (proximity == ProximityLevel.CRITICAL && position == PathPosition.CENTER_BLOCKING) {
            return "Stop and check ahead"
        }
        return when (position) {
            PathPosition.LEFT_CORRIDOR -> "Step slightly right"
            PathPosition.RIGHT_CORRIDOR -> "Step slightly left"
            PathPosition.CENTER_BLOCKING -> {
                val leftPressure = allDetections
                    .filter { it.centerX < 0.42f && it.area >= 0.015f }
                    .sumOf { it.area.toDouble() }
                val rightPressure = allDetections
                    .filter { it.centerX > 0.58f && it.area >= 0.015f }
                    .sumOf { it.area.toDouble() }
                when {
                    rightPressure + 0.015 < leftPressure -> "Step slightly right"
                    leftPressure + 0.015 < rightPressure -> "Step slightly left"
                    proximity.rank >= ProximityLevel.HIGH.rank -> "Stop and check ahead"
                    else -> "Step carefully around"
                }
            }
        }
    }

    private fun cleanLabel(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.isBlank() || trimmed.equals("possible obstacle", ignoreCase = true) -> "object"
            else -> trimmed.lowercase()
        }
    }

    private fun buildSpokenCue(
        label: String,
        position: PathPosition,
        proximity: ProximityLevel,
        isApproaching: Boolean,
        avoidanceHint: String,
        askConfirmation: Boolean
    ): String {
        val locationPhrase = when (position) {
            PathPosition.CENTER_BLOCKING -> "directly in your way"
            PathPosition.LEFT_CORRIDOR -> "in your path on the left"
            PathPosition.RIGHT_CORRIDOR -> "in your path on the right"
        }
        val lead = when (proximity) {
            ProximityLevel.CRITICAL -> "Stop! Very close $label $locationPhrase"
            ProximityLevel.HIGH -> if (isApproaching) {
                "Caution, $label approaching near $locationPhrase"
            } else {
                "Near $label $locationPhrase"
            }
            ProximityLevel.MEDIUM -> "$label $locationPhrase"
            ProximityLevel.LOW -> "Far $label detected $locationPhrase"
            ProximityLevel.NONE -> return ""
        }
        val tail = if (askConfirmation) " Did you get it?" else ""
        return "$lead. $avoidanceHint.$tail"
    }
}
