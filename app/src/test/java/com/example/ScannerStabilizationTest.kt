package com.example

import androidx.compose.ui.geometry.Offset
import com.example.engine.DocumentBoundaryStabilizer
import com.example.engine.DocumentQuad
import com.example.engine.ImageProcessingEngine
import com.example.engine.PreviewCoordinateMapper
import com.example.engine.PreviewScaleMode
import com.example.engine.QuadGeometryValidator
import com.example.engine.TrackingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.abs

class ScannerStabilizationTest {

    // 1. Y-Plane Luma Extraction, Stride & Rotation Tests

    @Test
    fun `extractOrientedLumaFrame respects padded rowStride and pixelStride greater than 1`() {
        val srcW = 160
        val srcH = 120
        val pixelStride = 2
        val rowStride = srcW * pixelStride + 36 // non-packed padded stride

        val bytes = ByteArray(rowStride * srcH) { 30.toByte() } // dark background + padding noise
        // Fill padding bytes with misleading bright 250 values to prove they are ignored
        for (y in 0 until srcH) {
            for (x in 0 until srcW) {
                val base = y * rowStride + x * pixelStride
                bytes[base] = 40.toByte() // actual Y plane sample
                if (base + 1 < bytes.size) {
                    bytes[base + 1] = 250.toByte() // interleaved UV/padding byte
                }
            }
            for (pad in (srcW * pixelStride) until rowStride) {
                bytes[y * rowStride + pad] = 255.toByte()
            }
        }
        // Draw bright white document rectangle in center of Y samples
        for (y in 24 until 96) {
            for (x in 32 until 128) {
                bytes[y * rowStride + x * pixelStride] = 230.toByte()
            }
        }

        val frame = ImageProcessingEngine.extractOrientedLumaFrame(
            yBuffer = ByteBuffer.wrap(bytes),
            rowStride = rowStride,
            pixelStride = pixelStride,
            srcWidth = srcW,
            srcHeight = srcH,
            rotationDegrees = 0,
            targetMaxDim = 160
        )

        assertNotNull(frame)
        frame!!
        assertEquals(160, frame.width)
        assertEquals(120, frame.height)
        assertEquals(160, frame.orientedSourceWidth)
        assertEquals(120, frame.orientedSourceHeight)

        // Corner background must be dark (~40), not polluted by padding/chroma (250/255)
        assertEquals(40, frame.data[5 * frame.width + 5])
        // Center of document must be bright (~230)
        assertEquals(230, frame.data[(frame.height / 2) * frame.width + (frame.width / 2)])
    }

    @Test
    fun `extractOrientedLumaFrame maps 0 90 180 and 270 rotations consistently into upright frame`() {
        val rawW = 120
        val rawH = 80
        // Target upright normalized position for marker: top-left quadrant (rx ~ 0.20, ry ~ 0.20)
        for (rot in listOf(0, 90, 180, 270)) {
            val bytes = ByteArray(rawW * rawH) { 30.toByte() }
            // Paint a bright patch around where upright (rx in 0.10..0.30, ry in 0.10..0.30) maps in source
            for (y in 0 until rawH) {
                for (x in 0 until rawW) {
                    // Check reverse: which upright point maps near (x, y)? Or directly paint mapped points
                }
            }
            for (ryStep in 10..30) {
                for (rxStep in 10..30) {
                    val srcNorm = PreviewCoordinateMapper.mapRotatedNormToSourceNorm(
                        rx = rxStep / 100f,
                        ry = ryStep / 100f,
                        rotationDegrees = rot
                    )
                    val sx = (srcNorm.x * (rawW - 1)).toInt().coerceIn(0, rawW - 1)
                    val sy = (srcNorm.y * (rawH - 1)).toInt().coerceIn(0, rawH - 1)
                    bytes[sy * rawW + sx] = 240.toByte()
                }
            }

            val frame = ImageProcessingEngine.extractOrientedLumaFrame(
                yBuffer = ByteBuffer.wrap(bytes),
                rowStride = rawW,
                pixelStride = 1,
                srcWidth = rawW,
                srcHeight = rawH,
                rotationDegrees = rot,
                targetMaxDim = 120
            )!!

            val expectedSwapped = (rot == 90 || rot == 270)
            assertEquals(if (expectedSwapped) rawH else rawW, frame.orientedSourceWidth)
            assertEquals(if (expectedSwapped) rawW else rawH, frame.orientedSourceHeight)

            // Upright top-left marker center (0.20, 0.20) must be bright; bottom-right (0.80, 0.80) dark
            val tlX = (0.20f * frame.width).toInt()
            val tlY = (0.20f * frame.height).toInt()
            val brX = (0.80f * frame.width).toInt()
            val brY = (0.80f * frame.height).toInt()
            assertTrue("Rotation $rot failed TL brightness", frame.data[tlY * frame.width + tlX] > 200)
            assertTrue("Rotation $rot failed BR darkness", frame.data[brY * frame.width + brX] < 60)
        }
    }

    @Test
    fun `extractOrientedLumaFrame distinguishes sharp textured frame from blurry uniform frame`() {
        val w = 200
        val h = 200
        val uniformBytes = ByteArray(w * h) { 128.toByte() }
        val sharpBytes = ByteArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            if ((x / 4 + y / 4) % 2 == 0) 240.toByte() else 20.toByte()
        }

        val uniformFrame = ImageProcessingEngine.extractOrientedLumaFrame(
            ByteBuffer.wrap(uniformBytes), w, 1, w, h, 0
        )!!
        val sharpFrame = ImageProcessingEngine.extractOrientedLumaFrame(
            ByteBuffer.wrap(sharpBytes), w, 1, w, h, 0
        )!!

        assertTrue(sharpFrame.sharpnessScore > 0.5f)
        assertEquals(0f, uniformFrame.sharpnessScore, 1e-4f)
    }

    // 2. PreviewView <-> ImageAnalysis Coordinate Mapping Tests

    @Test
    fun `PreviewCoordinateMapper handles FILL_CENTER horizontal crop on tall viewfinder accurately`() {
        // Portrait 4:3 analysis (720x960) inside 20:9 PreviewView (1080x2400)
        val transform = PreviewCoordinateMapper.computeTransform(
            analysisWidth = 720f,
            analysisHeight = 960f,
            viewWidth = 1080f,
            viewHeight = 2400f,
            scaleMode = PreviewScaleMode.FILL_CENTER
        )

        // scale = max(1080/720=1.5, 2400/960=2.5) = 2.5 -> displayed = 1800 x 2400 -> offsetX = -360
        assertEquals(2.5f, transform.scale, 1e-4f)
        assertEquals(1800f, transform.displayedWidth, 1e-3f)
        assertEquals(2400f, transform.displayedHeight, 1e-3f)
        assertEquals(-360f, transform.offsetX, 1e-3f)
        assertEquals(0f, transform.offsetY, 1e-3f)

        // Normalized center stays exact center of PreviewView
        val centerPt = transform.analysisToPreview(Offset(0.5f, 0.5f))
        assertEquals(540f, centerPt.x, 1e-3f)
        assertEquals(1200f, centerPt.y, 1e-3f)

        // Visible left edge of PreviewView (x=0) corresponds to normalized x = 360/1800 = 0.20 in analysis frame
        val leftVisibleAnalysis = transform.previewToAnalysis(Offset(0f, 1200f))
        assertEquals(0.20f, leftVisibleAnalysis.x, 1e-4f)
        assertEquals(0.50f, leftVisibleAnalysis.y, 1e-4f)

        // Round-trip arbitrary normalized point
        val testNorm = Offset(0.31f, 0.74f)
        val roundTrip = transform.previewToAnalysis(transform.analysisToPreview(testNorm))
        assertEquals(testNorm.x, roundTrip.x, 1e-4f)
        assertEquals(testNorm.y, roundTrip.y, 1e-4f)
    }

    @Test
    fun `PreviewCoordinateMapper handles FIT_CENTER letterboxing and vertical FILL_CENTER cropping`() {
        val fitTransform = PreviewCoordinateMapper.computeTransform(
            analysisWidth = 960f,
            analysisHeight = 720f,
            viewWidth = 1000f,
            viewHeight = 1200f,
            scaleMode = PreviewScaleMode.FIT_CENTER
        )
        assertEquals(1000f / 960f, fitTransform.scale, 1e-4f)
        assertEquals(0f, fitTransform.offsetX, 1e-3f)
        assertTrue(fitTransform.offsetY > 0f)

        val fillVerticalCrop = PreviewCoordinateMapper.computeTransform(
            analysisWidth = 720f,
            analysisHeight = 1280f,
            viewWidth = 1000f,
            viewHeight = 1000f,
            scaleMode = PreviewScaleMode.FILL_CENTER
        )
        assertEquals(1000f / 720f, fillVerticalCrop.scale, 1e-4f)
        assertEquals(0f, fillVerticalCrop.offsetX, 1e-3f)
        assertTrue(fillVerticalCrop.offsetY < 0f)
    }

    // 3. Quad Geometry Validator & Canonical Ordering Tests

    @Test
    fun `QuadGeometryValidator rejects degenerate concave self-intersecting and extreme aspect quads`() {
        // Concave chevron
        val concave = DocumentQuad(
            topLeft = Offset(0.1f, 0.1f),
            topRight = Offset(0.9f, 0.1f),
            bottomRight = Offset(0.4f, 0.4f),
            bottomLeft = Offset(0.1f, 0.9f),
            confidence = 0.9f
        )
        assertFalse(QuadGeometryValidator.validate(concave).isValid)

        // Raw self-intersecting bowtie fails ordered convexity check
        val bowtie = DocumentQuad(
            topLeft = Offset(0.1f, 0.1f),
            topRight = Offset(0.9f, 0.9f),
            bottomRight = Offset(0.9f, 0.1f),
            bottomLeft = Offset(0.1f, 0.9f),
            confidence = 0.9f
        )
        assertFalse(QuadGeometryValidator.isStrictlyConvexClockwise(bowtie.asList()))

        // Extreme aspect-ratio sliver (> maxAspectRatio / < minSideLength)
        val sliver = DocumentQuad(
            topLeft = Offset(0.05f, 0.42f),
            topRight = Offset(0.95f, 0.42f),
            bottomRight = Offset(0.95f, 0.56f),
            bottomLeft = Offset(0.05f, 0.56f),
            confidence = 0.9f
        )
        assertFalse(QuadGeometryValidator.validate(sliver).isValid)

        // Severely skewed collapsed angle
        val collapsedAngle = DocumentQuad(
            topLeft = Offset(0.10f, 0.10f),
            topRight = Offset(0.90f, 0.10f),
            bottomRight = Offset(0.92f, 0.25f),
            bottomLeft = Offset(0.86f, 0.85f),
            confidence = 0.9f
        )
        assertFalse(QuadGeometryValidator.validate(collapsedAngle).isValid)

        // Tiny collapsed box (< minArea)
        val tiny = DocumentQuad(
            topLeft = Offset(0.45f, 0.45f),
            topRight = Offset(0.55f, 0.45f),
            bottomRight = Offset(0.55f, 0.55f),
            bottomLeft = Offset(0.45f, 0.55f),
            confidence = 0.9f
        )
        assertFalse(QuadGeometryValidator.validate(tiny).isValid)

        // NaN coordinate
        val nanQuad = DocumentQuad(topLeft = Offset(Float.NaN, 0.1f), confidence = 0.9f)
        assertFalse(QuadGeometryValidator.validate(nanQuad).isValid)
    }

    @Test
    fun `QuadGeometryValidator normalizes shuffled corner order and aligns to reference consistently`() {
        val expectedTL = Offset(0.15f, 0.12f)
        val expectedTR = Offset(0.84f, 0.16f)
        val expectedBR = Offset(0.88f, 0.86f)
        val expectedBL = Offset(0.12f, 0.82f)

        // Supply corners completely shuffled: BR, TL, BL, TR
        val shuffled = DocumentQuad(
            topLeft = expectedBR,
            topRight = expectedTL,
            bottomRight = expectedBL,
            bottomLeft = expectedTR,
            confidence = 0.85f
        )

        val validation = QuadGeometryValidator.validate(shuffled)
        assertTrue(validation.isValid)
        assertEquals(expectedTL, validation.normalizedQuad.topLeft)
        assertEquals(expectedTR, validation.normalizedQuad.topRight)
        assertEquals(expectedBR, validation.normalizedQuad.bottomRight)
        assertEquals(expectedBL, validation.normalizedQuad.bottomLeft)

        // Align slightly shifted candidate against reference
        val shifted = DocumentQuad(
            topLeft = Offset(0.16f, 0.13f),
            topRight = Offset(0.85f, 0.17f),
            bottomRight = Offset(0.87f, 0.87f),
            bottomLeft = Offset(0.13f, 0.83f),
            confidence = 0.85f
        )
        val aligned = QuadGeometryValidator.alignToReference(shifted, validation.normalizedQuad)
        assertTrue(QuadGeometryValidator.maxCornerDistance(aligned, validation.normalizedQuad) < 0.02f)
    }

    // 4. Temporal Stabilization & Auto-Capture Gating Tests

    @Test
    fun `stabilizer damps micro-jitter and does not trigger auto-capture on a single frame`() {
        val stabilizer = DocumentBoundaryStabilizer()
        val base = DocumentQuad(
            topLeft = Offset(0.15f, 0.15f),
            topRight = Offset(0.85f, 0.15f),
            bottomRight = Offset(0.85f, 0.85f),
            bottomLeft = Offset(0.15f, 0.85f),
            confidence = 0.82f
        )

        val first = stabilizer.update(base, nowMs = 1000L, autoCaptureEnabled = true, sharpnessScore = 0.6f)
        assertTrue(first.hasValidLock)
        assertFalse("Single high-confidence frame must not trigger auto-capture", first.shouldTriggerAutoCapture)
        assertFalse(first.isStableForCapture)

        // Feed jittery frame displaced by 0.012 on every corner; EMA should damp displacement significantly
        val jittered = DocumentQuad(
            topLeft = Offset(0.162f, 0.162f),
            topRight = Offset(0.862f, 0.162f),
            bottomRight = Offset(0.862f, 0.862f),
            bottomLeft = Offset(0.162f, 0.862f),
            confidence = 0.80f
        )
        val second = stabilizer.update(jittered, nowMs = 1160L, autoCaptureEnabled = true, sharpnessScore = 0.6f)
        val rawJump = QuadGeometryValidator.maxCornerDistance(jittered, first.displayQuad)
        val smoothedMove = QuadGeometryValidator.maxCornerDistance(second.displayQuad, first.displayQuad)
        assertTrue("Smoothed movement ($smoothedMove) must be smaller than raw jump ($rawJump)", smoothedMove < rawJump * 0.5f)
    }

    @Test
    fun `stabilizer reaches LOCKED_STABLE and gates auto-capture by frame count sharpness inFlight and cooldown`() {
        val stabilizer = DocumentBoundaryStabilizer(requiredStableFrames = 4, autoCaptureCooldownMs = 1800L)
        val doc = DocumentQuad(
            topLeft = Offset(0.18f, 0.16f),
            topRight = Offset(0.82f, 0.16f),
            bottomRight = Offset(0.82f, 0.84f),
            bottomLeft = Offset(0.18f, 0.84f),
            confidence = 0.84f
        )

        // Acquire
        stabilizer.update(doc, nowMs = 5000L, autoCaptureEnabled = true, sharpnessScore = 0.6f)
        // Blurry frames reset/prevent stable count
        repeat(5) { i ->
            val blurryState = stabilizer.update(
                doc,
                nowMs = 5160L + i * 160L,
                autoCaptureEnabled = true,
                sharpnessScore = 0.05f
            )
            assertFalse("Blurry frames must never trigger capture", blurryState.shouldTriggerAutoCapture)
            assertEquals(0, blurryState.consecutiveStableFrames)
        }

        // Sharp stable frames accumulate up to trigger
        var state = stabilizer.update(doc, nowMs = 6000L, autoCaptureEnabled = true, sharpnessScore = 0.55f)
        assertEquals(1, state.consecutiveStableFrames)
        assertFalse(state.shouldTriggerAutoCapture)

        state = stabilizer.update(doc, nowMs = 6160L, autoCaptureEnabled = true, sharpnessScore = 0.55f)
        assertEquals(2, state.consecutiveStableFrames)
        assertFalse(state.shouldTriggerAutoCapture)

        // While inFlight=true, frame 3 & 4 must NOT fire capture trigger
        state = stabilizer.update(doc, nowMs = 6320L, autoCaptureEnabled = true, isCaptureInFlight = true, sharpnessScore = 0.55f)
        assertFalse(state.shouldTriggerAutoCapture)
        state = stabilizer.update(doc, nowMs = 6480L, autoCaptureEnabled = true, isCaptureInFlight = true, sharpnessScore = 0.55f)
        assertEquals(TrackingStatus.LOCKED_STABLE, state.trackingStatus)
        assertFalse("In-flight capture guard must block trigger", state.shouldTriggerAutoCapture)

        // Once inFlight clears, next steady frame fires exactly once
        val triggerState = stabilizer.update(doc, nowMs = 6640L, autoCaptureEnabled = true, isCaptureInFlight = false, sharpnessScore = 0.55f)
        assertTrue(triggerState.shouldTriggerAutoCapture)

        // Immediately after capture trigger, cooldown blocks repeat fire
        val cooldownBlocked = stabilizer.update(doc, nowMs = 6800L, autoCaptureEnabled = true, isCaptureInFlight = false, sharpnessScore = 0.55f)
        assertFalse(cooldownBlocked.shouldTriggerAutoCapture)

        // Even 1s later (< 1800ms cooldown) after 4 stable frames, cooldown still prevents duplicate trigger
        var t = 7000L
        repeat(4) {
            val s = stabilizer.update(doc, nowMs = t, autoCaptureEnabled = true, isCaptureInFlight = false, sharpnessScore = 0.55f)
            assertFalse("Within 1800ms cooldown must still block duplicate auto-capture", s.shouldTriggerAutoCapture)
            t += 160L
        }
    }

    @Test
    fun `stabilizer rejects single-frame sudden jump and holds across brief missed frames`() {
        val stabilizer = DocumentBoundaryStabilizer(
            maxHoldMissedFrames = 3,
            requiredReacquireFrames = 2
        )
        val anchor = DocumentQuad(
            topLeft = Offset(0.15f, 0.15f),
            topRight = Offset(0.85f, 0.15f),
            bottomRight = Offset(0.85f, 0.85f),
            bottomLeft = Offset(0.15f, 0.85f),
            confidence = 0.82f
        )
        stabilizer.update(anchor, nowMs = 1000L, autoCaptureEnabled = false)

        // Single outlier frame shifted by 0.35 -> rejected, anchor held
        val outlier = DocumentQuad(
            topLeft = Offset(0.50f, 0.50f),
            topRight = Offset(0.95f, 0.50f),
            bottomRight = Offset(0.95f, 0.95f),
            bottomLeft = Offset(0.50f, 0.95f),
            confidence = 0.78f
        )
        val afterOutlier = stabilizer.update(outlier, nowMs = 1160L, autoCaptureEnabled = false)
        assertEquals(TrackingStatus.TRACKING, afterOutlier.trackingStatus)
        assertEquals(0.15f, afterOutlier.displayQuad.topLeft.x, 1e-3f)

        // Consistent second frame at new position reacquires cleanly
        val afterConfirm = stabilizer.update(outlier, nowMs = 1320L, autoCaptureEnabled = false)
        assertTrue(afterConfirm.displayQuad.topLeft.x > 0.45f)

        // Temporary detection failures enter HOLDING for up to maxHoldMissedFrames
        val blank = DocumentQuad(confidence = 0.15f)
        repeat(3) { i ->
            val held = stabilizer.update(blank, nowMs = 1500L + i * 160L, autoCaptureEnabled = false)
            assertTrue(held.hasValidLock)
            assertEquals(TrackingStatus.HOLDING, held.trackingStatus)
        }
        // 4th consecutive missed frame clears lock back to SEARCHING
        val lost = stabilizer.update(blank, nowMs = 2000L, autoCaptureEnabled = false)
        assertFalse(lost.hasValidLock)
        assertEquals(TrackingStatus.SEARCHING, lost.trackingStatus)
    }

    @Test
    fun `stabilizer tracks deliberate smooth motion smoothly while deferring capture until steady`() {
        val stabilizer = DocumentBoundaryStabilizer()
        var currentX = 0.12f
        repeat(6) { step ->
            val movingQuad = DocumentQuad(
                topLeft = Offset(currentX, 0.16f),
                topRight = Offset(currentX + 0.50f, 0.16f),
                bottomRight = Offset(currentX + 0.50f, 0.82f),
                bottomLeft = Offset(currentX, 0.82f),
                confidence = 0.85f
            )
            val s = stabilizer.update(
                movingQuad,
                nowMs = 1000L + step * 160L,
                autoCaptureEnabled = true,
                sharpnessScore = 0.7f
            )
            assertTrue(s.hasValidLock)
            if (step > 0) {
                assertFalse("Should not trigger capture while document is shifting 0.04/frame", s.shouldTriggerAutoCapture)
                assertEquals(TrackingStatus.TRACKING, s.trackingStatus)
            }
            currentX += 0.04f
        }
        // Final stabilized quad should have followed rightward well past initial 0.12
        val probe = stabilizer.update(
            DocumentQuad(
                topLeft = Offset(currentX, 0.16f),
                topRight = Offset(currentX + 0.50f, 0.16f),
                bottomRight = Offset(currentX + 0.50f, 0.82f),
                bottomLeft = Offset(currentX, 0.82f),
                confidence = 0.85f
            ),
            nowMs = 2100L,
            autoCaptureEnabled = true,
            sharpnessScore = 0.7f
        )
        assertTrue("Expected stabilized quad to follow motion", probe.displayQuad.topLeft.x > 0.25f)
    }

    // 5. End-to-End Luma Detector Tests

    @Test
    fun `detectDocumentCornersFromLuma detects synthetic sharp skewed document and rejects blank frame`() {
        val w = 120
        val h = 160
        // Blank low-contrast frame
        val blankLuma = IntArray(w * h) { 110 }
        val blankResult = ImageProcessingEngine.detectDocumentCornersFromLuma(blankLuma, w, h)
        assertTrue("Blank frame confidence (${blankResult.confidence}) should be low", blankResult.confidence < 0.30f)

        // Synthetic crisp bright page [0.18..0.82] x [0.15..0.85] with subtle keystone tilt on dark background
        val docLuma = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            val nx = x.toFloat() / w.toFloat()
            val ny = y.toFloat() / h.toFloat()
            // Subtle trapezoid margins
            val leftBound = 0.20f - 0.04f * ny
            val rightBound = 0.80f + 0.04f * ny
            val topBound = 0.15f + 0.02f * nx
            val bottomBound = 0.86f - 0.02f * nx
            if (nx in leftBound..rightBound && ny in topBound..bottomBound) 235 else 35
        }
        val detected = ImageProcessingEngine.detectDocumentCornersFromLuma(docLuma, w, h)
        assertTrue("Expected high detection confidence, got ${detected.confidence}", detected.confidence >= 0.65f)
        assertTrue("Detected quad must pass geometry validation", QuadGeometryValidator.validate(detected).isValid)

        // Verify detected corners stay close to actual synthetic boundary (within 0.05 normalized)
        assertTrue(abs(detected.topLeft.x - 0.194f) < 0.05f)
        assertTrue(abs(detected.topLeft.y - 0.154f) < 0.05f)
        assertTrue(abs(detected.topRight.x - 0.806f) < 0.05f)
        assertTrue(abs(detected.topRight.y - 0.166f) < 0.05f)
        assertTrue(abs(detected.bottomRight.x - 0.834f) < 0.05f)
        assertTrue(abs(detected.bottomRight.y - 0.843f) < 0.05f)
        assertTrue(abs(detected.bottomLeft.x - 0.166f) < 0.05f)
        assertTrue(abs(detected.bottomLeft.y - 0.857f) < 0.05f)
    }
}
