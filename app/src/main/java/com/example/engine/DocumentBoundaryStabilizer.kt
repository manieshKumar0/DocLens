package com.example.engine

import androidx.compose.ui.geometry.Offset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class PreviewScaleMode {
    FILL_CENTER,
    FIT_CENTER
}

data class PreviewTransform(
    val analysisWidth: Float,
    val analysisHeight: Float,
    val viewWidth: Float,
    val viewHeight: Float,
    val displayedWidth: Float,
    val displayedHeight: Float,
    val offsetX: Float,
    val offsetY: Float,
    val scale: Float
) {
    fun analysisToPreview(norm: Offset): Offset = Offset(
        x = offsetX + norm.x * displayedWidth,
        y = offsetY + norm.y * displayedHeight
    )

    fun previewToAnalysis(viewPoint: Offset): Offset {
        val safeW = displayedWidth.coerceAtLeast(1f)
        val safeH = displayedHeight.coerceAtLeast(1f)
        return Offset(
            x = (viewPoint.x - offsetX) / safeW,
            y = (viewPoint.y - offsetY) / safeH
        )
    }

    fun quadToPreviewPoints(quad: DocumentQuad): List<Offset> =
        quad.asList().map(::analysisToPreview)
}

object PreviewCoordinateMapper {

    fun orientedDimensions(
        rawWidth: Int,
        rawHeight: Int,
        rotationDegrees: Int
    ): Pair<Int, Int> {
        val normalizedRot = ((rotationDegrees % 360) + 360) % 360
        return if (normalizedRot == 90 || normalizedRot == 270) {
            rawHeight to rawWidth
        } else {
            rawWidth to rawHeight
        }
    }

    /**
     * Maps normalized (rx, ry) coordinates in the upright rotated image back to
     * normalized coordinates in the raw unrotated ImageProxy buffer.
     */
    fun mapRotatedNormToSourceNorm(
        rx: Float,
        ry: Float,
        rotationDegrees: Int
    ): Offset {
        val cx = rx.coerceIn(0f, 1f)
        val cy = ry.coerceIn(0f, 1f)
        return when (((rotationDegrees % 360) + 360) % 360) {
            90 -> Offset(x = cy, y = 1f - cx)
            180 -> Offset(x = 1f - cx, y = 1f - cy)
            270 -> Offset(x = 1f - cy, y = cx)
            else -> Offset(x = cx, y = cy)
        }
    }

    fun computeTransform(
        analysisWidth: Float,
        analysisHeight: Float,
        viewWidth: Float,
        viewHeight: Float,
        scaleMode: PreviewScaleMode = PreviewScaleMode.FILL_CENTER
    ): PreviewTransform {
        val safeAnalysisW = analysisWidth.coerceAtLeast(1f)
        val safeAnalysisH = analysisHeight.coerceAtLeast(1f)
        val safeViewW = viewWidth.coerceAtLeast(1f)
        val safeViewH = viewHeight.coerceAtLeast(1f)

        val scale = when (scaleMode) {
            PreviewScaleMode.FILL_CENTER -> max(safeViewW / safeAnalysisW, safeViewH / safeAnalysisH)
            PreviewScaleMode.FIT_CENTER -> min(safeViewW / safeAnalysisW, safeViewH / safeAnalysisH)
        }
        val displayedW = (safeAnalysisW * scale).coerceAtLeast(1f)
        val displayedH = (safeAnalysisH * scale).coerceAtLeast(1f)
        val offsetX = (safeViewW - displayedW) / 2f
        val offsetY = (safeViewH - displayedH) / 2f

        return PreviewTransform(
            analysisWidth = safeAnalysisW,
            analysisHeight = safeAnalysisH,
            viewWidth = safeViewW,
            viewHeight = safeViewH,
            displayedWidth = displayedW,
            displayedHeight = displayedH,
            offsetX = offsetX,
            offsetY = offsetY,
            scale = scale
        )
    }
}

data class QuadValidationResult(
    val isValid: Boolean,
    val normalizedQuad: DocumentQuad,
    val area: Float,
    val minOppositeEdgeRatio: Float,
    val aspectRatio: Float
)

object QuadGeometryValidator {

    fun normalizeCornerOrder(points: List<Offset>): List<Offset> {
        if (points.size != 4) return points
        var cx = 0f
        var cy = 0f
        for (p in points) {
            cx += p.x
            cy += p.y
        }
        cx /= 4f
        cy /= 4f

        // Sort clockwise in screen space (+x right, +y down)
        val clockwise = points.sortedBy { p ->
            atan2((p.y - cy).toDouble(), (p.x - cx).toDouble())
        }

        // Rotate cycle so index 0 is top-left (smallest x + y, tie-break smallest y)
        var tlIdx = 0
        var bestScore = Float.POSITIVE_INFINITY
        for (i in clockwise.indices) {
            val score = clockwise[i].x + clockwise[i].y
            if (score < bestScore - 1e-5f ||
                (abs(score - bestScore) <= 1e-5f && clockwise[i].y < clockwise[tlIdx].y)
            ) {
                bestScore = score
                tlIdx = i
            }
        }
        return List(4) { i -> clockwise[(tlIdx + i) % 4] }
    }

    fun polygonArea(points: List<Offset>): Float {
        if (points.size < 3) return 0f
        var sum = 0f
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            sum += (a.x * b.y) - (b.x * a.y)
        }
        return abs(sum) * 0.5f
    }

    fun isStrictlyConvexClockwise(points: List<Offset>, epsilon: Float = 1e-4f): Boolean {
        if (points.size != 4) return false
        for (i in 0 until 4) {
            val a = points[i]
            val b = points[(i + 1) % 4]
            val c = points[(i + 2) % 4]
            val abx = b.x - a.x
            val aby = b.y - a.y
            val bcx = c.x - b.x
            val bcy = c.y - b.y
            val cross = abx * bcy - aby * bcx
            if (cross <= epsilon) return false
        }
        return true
    }

    fun validate(
        quad: DocumentQuad,
        minArea: Float = 0.08f,
        maxArea: Float = 0.98f,
        minSideLength: Float = 0.12f,
        minOppositeEdgeRatio: Float = 0.42f,
        minAspectRatio: Float = 0.25f,
        maxAspectRatio: Float = 4.0f,
        maxAngleCosAbs: Float = 0.84f
    ): QuadValidationResult {
        val rawPts = quad.asList()
        if (rawPts.any { !it.x.isFinite() || !it.y.isFinite() || it.x < -0.05f || it.x > 1.05f || it.y < -0.05f || it.y > 1.05f }) {
            return QuadValidationResult(false, quad, 0f, 0f, 0f)
        }
        val clamped = rawPts.map { Offset(it.x.coerceIn(0f, 1f), it.y.coerceIn(0f, 1f)) }
        val ordered = normalizeCornerOrder(clamped)
        val normalizedQuad = DocumentQuad(
            topLeft = ordered[0],
            topRight = ordered[1],
            bottomRight = ordered[2],
            bottomLeft = ordered[3],
            confidence = quad.confidence
        )

        if (!isStrictlyConvexClockwise(ordered)) {
            return QuadValidationResult(false, normalizedQuad, 0f, 0f, 0f)
        }

        val area = polygonArea(ordered)
        if (area < minArea || area > maxArea) {
            return QuadValidationResult(false, normalizedQuad, area, 0f, 0f)
        }

        val topW = hypot((ordered[1].x - ordered[0].x).toDouble(), (ordered[1].y - ordered[0].y).toDouble()).toFloat()
        val rightH = hypot((ordered[2].x - ordered[1].x).toDouble(), (ordered[2].y - ordered[1].y).toDouble()).toFloat()
        val bottomW = hypot((ordered[2].x - ordered[3].x).toDouble(), (ordered[2].y - ordered[3].y).toDouble()).toFloat()
        val leftH = hypot((ordered[3].x - ordered[0].x).toDouble(), (ordered[3].y - ordered[0].y).toDouble()).toFloat()

        if (min(min(topW, bottomW), min(leftH, rightH)) < minSideLength) {
            return QuadValidationResult(false, normalizedQuad, area, 0f, 0f)
        }

        val widthRatio = min(topW, bottomW) / max(topW, bottomW).coerceAtLeast(1e-5f)
        val heightRatio = min(leftH, rightH) / max(leftH, rightH).coerceAtLeast(1e-5f)
        val minOppRatio = min(widthRatio, heightRatio)
        if (minOppRatio < minOppositeEdgeRatio) {
            return QuadValidationResult(false, normalizedQuad, area, minOppRatio, 0f)
        }

        val avgW = (topW + bottomW) * 0.5f
        val avgH = (leftH + rightH) * 0.5f
        val aspect = avgW / avgH.coerceAtLeast(1e-5f)
        if (aspect < minAspectRatio || aspect > maxAspectRatio) {
            return QuadValidationResult(false, normalizedQuad, area, minOppRatio, aspect)
        }

        // Check interior angles aren't severely collapsed (< ~33 deg or > ~147 deg)
        for (i in 0 until 4) {
            val prev = ordered[(i + 3) % 4]
            val curr = ordered[i]
            val next = ordered[(i + 1) % 4]
            val v1x = prev.x - curr.x
            val v1y = prev.y - curr.y
            val v2x = next.x - curr.x
            val v2y = next.y - curr.y
            val len1 = hypot(v1x.toDouble(), v1y.toDouble()).toFloat().coerceAtLeast(1e-5f)
            val len2 = hypot(v2x.toDouble(), v2y.toDouble()).toFloat().coerceAtLeast(1e-5f)
            val cosAngle = (v1x * v2x + v1y * v2y) / (len1 * len2)
            if (abs(cosAngle) > maxAngleCosAbs) {
                return QuadValidationResult(false, normalizedQuad, area, minOppRatio, aspect)
            }
        }

        return QuadValidationResult(
            isValid = true,
            normalizedQuad = normalizedQuad,
            area = area,
            minOppositeEdgeRatio = minOppRatio,
            aspectRatio = aspect
        )
    }

    fun alignToReference(candidate: DocumentQuad, reference: DocumentQuad): DocumentQuad {
        val candPts = normalizeCornerOrder(candidate.asList())
        val refPts = reference.asList()
        var bestShift = 0
        var bestCost = Float.POSITIVE_INFINITY
        for (shift in 0 until 4) {
            var cost = 0f
            for (i in 0 until 4) {
                val c = candPts[(i + shift) % 4]
                val r = refPts[i]
                val dx = c.x - r.x
                val dy = c.y - r.y
                cost += dx * dx + dy * dy
            }
            if (cost < bestCost) {
                bestCost = cost
                bestShift = shift
            }
        }
        return DocumentQuad(
            topLeft = candPts[bestShift % 4],
            topRight = candPts[(bestShift + 1) % 4],
            bottomRight = candPts[(bestShift + 2) % 4],
            bottomLeft = candPts[(bestShift + 3) % 4],
            confidence = candidate.confidence
        )
    }

    fun maxCornerDistance(a: DocumentQuad, b: DocumentQuad): Float {
        val pa = a.asList()
        val pb = b.asList()
        var maxDist = 0f
        for (i in 0 until 4) {
            val d = hypot((pa[i].x - pb[i].x).toDouble(), (pa[i].y - pb[i].y).toDouble()).toFloat()
            if (d > maxDist) maxDist = d
        }
        return maxDist
    }

    fun rmsCornerDistance(a: DocumentQuad, b: DocumentQuad): Float {
        val pa = a.asList()
        val pb = b.asList()
        var sumSq = 0f
        for (i in 0 until 4) {
            val dx = pa[i].x - pb[i].x
            val dy = pa[i].y - pb[i].y
            sumSq += dx * dx + dy * dy
        }
        return sqrt(sumSq / 4f)
    }

    fun blend(from: DocumentQuad, to: DocumentQuad, alpha: Float, confidence: Float): DocumentQuad {
        val a = alpha.coerceIn(0f, 1f)
        val inv = 1f - a
        return DocumentQuad(
            topLeft = Offset(from.topLeft.x * inv + to.topLeft.x * a, from.topLeft.y * inv + to.topLeft.y * a),
            topRight = Offset(from.topRight.x * inv + to.topRight.x * a, from.topRight.y * inv + to.topRight.y * a),
            bottomRight = Offset(from.bottomRight.x * inv + to.bottomRight.x * a, from.bottomRight.y * inv + to.bottomRight.y * a),
            bottomLeft = Offset(from.bottomLeft.x * inv + to.bottomLeft.x * a, from.bottomLeft.y * inv + to.bottomLeft.y * a),
            confidence = confidence
        )
    }
}

enum class TrackingStatus {
    SEARCHING,
    TRACKING,
    HOLDING,
    LOCKED_STABLE
}

data class StabilizedBoundaryState(
    val displayQuad: DocumentQuad = DocumentQuad(),
    val hasValidLock: Boolean = false,
    val isStableForCapture: Boolean = false,
    val stabilityProgress: Float = 0f,
    val trackingStatus: TrackingStatus = TrackingStatus.SEARCHING,
    val lastDisplacement: Float = 0f,
    val consecutiveStableFrames: Int = 0,
    val shouldTriggerAutoCapture: Boolean = false
)

class DocumentBoundaryStabilizer(
    private val minAcquireConfidence: Float = 0.48f,
    private val instantAcquireConfidence: Float = 0.58f,
    private val minTrackConfidence: Float = 0.42f,
    private val autoCaptureConfidence: Float = 0.68f,
    private val maxJumpBeforeReacquire: Float = 0.22f,
    private val reacquireConsistencyThreshold: Float = 0.06f,
    private val requiredReacquireFrames: Int = 2,
    private val maxHoldMissedFrames: Int = 4,
    private val stableCornerThreshold: Float = 0.018f,
    private val stableRmsThreshold: Float = 0.012f,
    private val requiredStableFrames: Int = 4,
    private val minSharpnessScore: Float = 0.16f,
    private val autoCaptureCooldownMs: Long = 1800L
) {
    private var stabilizedQuad: DocumentQuad? = null
    private var lastObservedValidQuad: DocumentQuad? = null
    private var missedFrames: Int = 0

    private var pendingAcquireQuad: DocumentQuad? = null
    private var pendingAcquireCount: Int = 0

    private var pendingReacquireQuad: DocumentQuad? = null
    private var pendingReacquireCount: Int = 0

    private var stableFrames: Int = 0
    private var lastCaptureTimestampMs: Long = -10_000L

    fun notifyCaptureStarted(nowMs: Long) {
        lastCaptureTimestampMs = nowMs
        stableFrames = 0
    }

    fun reset() {
        stabilizedQuad = null
        lastObservedValidQuad = null
        missedFrames = 0
        pendingAcquireQuad = null
        pendingAcquireCount = 0
        pendingReacquireQuad = null
        pendingReacquireCount = 0
        stableFrames = 0
    }

    fun update(
        rawDetection: DocumentQuad,
        nowMs: Long,
        autoCaptureEnabled: Boolean,
        isCaptureInFlight: Boolean = false,
        sharpnessScore: Float = 1.0f
    ): StabilizedBoundaryState {
        val validation = QuadGeometryValidator.validate(rawDetection)
        val hasUsableConfidence = rawDetection.confidence >= minTrackConfidence
        val currentValid = if (validation.isValid && hasUsableConfidence) validation.normalizedQuad else null

        val activeLock = stabilizedQuad
        if (activeLock == null) {
            if (currentValid == null || rawDetection.confidence < minAcquireConfidence) {
                pendingAcquireQuad = null
                pendingAcquireCount = 0
                stableFrames = 0
                return StabilizedBoundaryState()
            }

            if (rawDetection.confidence >= instantAcquireConfidence) {
                stabilizedQuad = currentValid
                lastObservedValidQuad = currentValid
                missedFrames = 0
                pendingAcquireQuad = null
                pendingAcquireCount = 0
                stableFrames = 0
                return StabilizedBoundaryState(
                    displayQuad = currentValid,
                    hasValidLock = true,
                    isStableForCapture = false,
                    stabilityProgress = 0f,
                    trackingStatus = TrackingStatus.TRACKING,
                    lastDisplacement = 0f,
                    consecutiveStableFrames = 0,
                    shouldTriggerAutoCapture = false
                )
            }

            val prevAcquire = pendingAcquireQuad
            if (prevAcquire != null) {
                val aligned = QuadGeometryValidator.alignToReference(currentValid, prevAcquire)
                val dist = QuadGeometryValidator.maxCornerDistance(aligned, prevAcquire)
                if (dist <= reacquireConsistencyThreshold) {
                    pendingAcquireCount++
                    val blended = QuadGeometryValidator.blend(prevAcquire, aligned, 0.5f, rawDetection.confidence)
                    if (pendingAcquireCount >= requiredReacquireFrames) {
                        stabilizedQuad = blended
                        lastObservedValidQuad = blended
                        missedFrames = 0
                        pendingAcquireQuad = null
                        pendingAcquireCount = 0
                        stableFrames = 0
                        return StabilizedBoundaryState(
                            displayQuad = blended,
                            hasValidLock = true,
                            trackingStatus = TrackingStatus.TRACKING
                        )
                    }
                    pendingAcquireQuad = blended
                } else {
                    pendingAcquireQuad = currentValid
                    pendingAcquireCount = 1
                }
            } else {
                pendingAcquireQuad = currentValid
                pendingAcquireCount = 1
            }

            return StabilizedBoundaryState()
        }

        // Handle temporary detection failure while locked
        if (currentValid == null) {
            pendingReacquireQuad = null
            pendingReacquireCount = 0
            stableFrames = 0
            missedFrames++
            if (missedFrames > maxHoldMissedFrames) {
                reset()
                return StabilizedBoundaryState()
            }
            val decayedConf = (activeLock.confidence * 0.90f).coerceAtLeast(0.35f)
            val held = activeLock.copy(confidence = decayedConf)
            stabilizedQuad = held
            return StabilizedBoundaryState(
                displayQuad = held,
                hasValidLock = true,
                isStableForCapture = false,
                stabilityProgress = 0f,
                trackingStatus = TrackingStatus.HOLDING,
                lastDisplacement = 0f,
                consecutiveStableFrames = 0,
                shouldTriggerAutoCapture = false
            )
        }

        missedFrames = 0
        val aligned = QuadGeometryValidator.alignToReference(currentValid, activeLock)
        val maxDist = QuadGeometryValidator.maxCornerDistance(aligned, activeLock)
        val rmsDist = QuadGeometryValidator.rmsCornerDistance(aligned, activeLock)

        // Reject large single-frame jump unless consecutive frames consistently confirm new location
        if (maxDist > maxJumpBeforeReacquire) {
            stableFrames = 0
            val prevReacquire = pendingReacquireQuad
            if (prevReacquire != null) {
                val alignedPending = QuadGeometryValidator.alignToReference(currentValid, prevReacquire)
                val pendingDist = QuadGeometryValidator.maxCornerDistance(alignedPending, prevReacquire)
                if (pendingDist <= reacquireConsistencyThreshold) {
                    pendingReacquireCount++
                    val blended = QuadGeometryValidator.blend(prevReacquire, alignedPending, 0.5f, rawDetection.confidence)
                    if (pendingReacquireCount >= requiredReacquireFrames) {
                        stabilizedQuad = blended
                        lastObservedValidQuad = blended
                        pendingReacquireQuad = null
                        pendingReacquireCount = 0
                        return StabilizedBoundaryState(
                            displayQuad = blended,
                            hasValidLock = true,
                            isStableForCapture = false,
                            stabilityProgress = 0f,
                            trackingStatus = TrackingStatus.TRACKING,
                            lastDisplacement = maxDist,
                            consecutiveStableFrames = 0,
                            shouldTriggerAutoCapture = false
                        )
                    }
                    pendingReacquireQuad = blended
                } else {
                    pendingReacquireQuad = currentValid
                    pendingReacquireCount = 1
                }
            } else {
                pendingReacquireQuad = currentValid
                pendingReacquireCount = 1
            }

            // Hold previous stabilized quad while checking if the jump persists
            return StabilizedBoundaryState(
                displayQuad = activeLock,
                hasValidLock = true,
                isStableForCapture = false,
                stabilityProgress = 0f,
                trackingStatus = TrackingStatus.TRACKING,
                lastDisplacement = maxDist,
                consecutiveStableFrames = 0,
                shouldTriggerAutoCapture = false
            )
        }

        pendingReacquireQuad = null
        pendingReacquireCount = 0

        // Adaptive smoothing gain: suppress micro-jitter when steady, track faster during deliberate motion
        val alpha = when {
            maxDist < 0.004f -> 0.12f
            maxDist < 0.025f -> 0.24f
            maxDist < 0.080f -> 0.45f
            else -> 0.68f
        }
        val smoothedConfidence = (activeLock.confidence * 0.4f + rawDetection.confidence * 0.6f)
            .coerceIn(0f, 1f)
        val nextStabilized = QuadGeometryValidator.blend(activeLock, aligned, alpha, smoothedConfidence)

        val prevObserved = lastObservedValidQuad ?: activeLock
        val observedMoveMax = QuadGeometryValidator.maxCornerDistance(aligned, prevObserved)
        val observedMoveRms = QuadGeometryValidator.rmsCornerDistance(aligned, prevObserved)
        lastObservedValidQuad = aligned
        stabilizedQuad = nextStabilized

        val isMotionSteady = observedMoveMax <= stableCornerThreshold &&
            observedMoveRms <= stableRmsThreshold &&
            maxDist <= stableCornerThreshold * 1.25f
        val isSharpEnough = sharpnessScore >= minSharpnessScore
        val isConfidentEnough = rawDetection.confidence >= autoCaptureConfidence

        if (isMotionSteady && isSharpEnough && isConfidentEnough) {
            stableFrames++
        } else {
            stableFrames = 0
        }

        val clampedProgress = (stableFrames.toFloat() / requiredStableFrames.toFloat()).coerceIn(0f, 1f)
        val isStableNow = stableFrames >= requiredStableFrames
        val cooldownElapsed = (nowMs - lastCaptureTimestampMs) >= autoCaptureCooldownMs
        val shouldTrigger = autoCaptureEnabled && !isCaptureInFlight && isStableNow && cooldownElapsed

        if (shouldTrigger) {
            notifyCaptureStarted(nowMs)
        }

        return StabilizedBoundaryState(
            displayQuad = nextStabilized,
            hasValidLock = true,
            isStableForCapture = isStableNow,
            stabilityProgress = clampedProgress,
            trackingStatus = if (isStableNow) TrackingStatus.LOCKED_STABLE else TrackingStatus.TRACKING,
            lastDisplacement = observedMoveMax,
            consecutiveStableFrames = if (shouldTrigger) requiredStableFrames else stableFrames,
            shouldTriggerAutoCapture = shouldTrigger
        )
    }
}
