package com.example

import androidx.compose.ui.geometry.Offset
import com.example.data.local.ScanFilter
import com.example.data.repository.BatchDraftPage
import com.example.data.repository.DraftCropSource
import com.example.engine.DocumentQuad
import com.example.engine.ImageProcessingEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchCropGeometryTest {

    @Test
    fun `portrait image in landscape container computes horizontal letterboxing`() {
        val rect = ImageProcessingEngine.computeFittedImageRect(
            containerWidth = 1000f,
            containerHeight = 500f,
            imageWidth = 600f,
            imageHeight = 1200f
        )

        val expectedScale = 500f / 1200f
        assertEquals(expectedScale, rect.scale, 1e-4f)
        assertEquals(250f, rect.fittedWidth, 1e-3f)
        assertEquals(500f, rect.fittedHeight, 1e-3f)
        assertEquals(375f, rect.offsetX, 1e-3f)
        assertEquals(0f, rect.offsetY, 1e-3f)
    }

    @Test
    fun `landscape image in portrait container computes vertical letterboxing`() {
        val rect = ImageProcessingEngine.computeFittedImageRect(
            containerWidth = 600f,
            containerHeight = 1000f,
            imageWidth = 1600f,
            imageHeight = 800f
        )

        val expectedScale = 600f / 1600f
        assertEquals(expectedScale, rect.scale, 1e-4f)
        assertEquals(600f, rect.fittedWidth, 1e-3f)
        assertEquals(300f, rect.fittedHeight, 1e-3f)
        assertEquals(0f, rect.offsetX, 1e-3f)
        assertEquals(350f, rect.offsetY, 1e-3f)
    }

    @Test
    fun `square image in non-square container centers within shorter dimension`() {
        val wideContainer = ImageProcessingEngine.computeFittedImageRect(
            containerWidth = 1200f,
            containerHeight = 800f,
            imageWidth = 1000f,
            imageHeight = 1000f
        )
        assertEquals(0.8f, wideContainer.scale, 1e-4f)
        assertEquals(800f, wideContainer.fittedWidth, 1e-3f)
        assertEquals(800f, wideContainer.fittedHeight, 1e-3f)
        assertEquals(200f, wideContainer.offsetX, 1e-3f)
        assertEquals(0f, wideContainer.offsetY, 1e-3f)

        val tallContainer = ImageProcessingEngine.computeFittedImageRect(
            containerWidth = 700f,
            containerHeight = 1100f,
            imageWidth = 1000f,
            imageHeight = 1000f
        )
        assertEquals(0.7f, tallContainer.scale, 1e-4f)
        assertEquals(700f, tallContainer.fittedWidth, 1e-3f)
        assertEquals(700f, tallContainer.fittedHeight, 1e-3f)
        assertEquals(0f, tallContainer.offsetX, 1e-3f)
        assertEquals(200f, tallContainer.offsetY, 1e-3f)
    }

    @Test
    fun `horizontal letterboxed image leaves positive x offset and zero y offset`() {
        val rect = ImageProcessingEngine.computeFittedImageRect(
            containerWidth = 1080f,
            containerHeight = 900f,
            imageWidth = 3000f,
            imageHeight = 4000f
        )

        assertTrue(rect.offsetX > 0f)
        assertEquals(0f, rect.offsetY, 1e-4f)
        assertEquals(rect.containerWidth, rect.fittedWidth + rect.offsetX * 2f, 1e-3f)
        assertEquals(rect.containerHeight, rect.fittedHeight, 1e-3f)
    }

    @Test
    fun `vertical letterboxed image leaves positive y offset and zero x offset`() {
        val rect = ImageProcessingEngine.computeFittedImageRect(
            containerWidth = 900f,
            containerHeight = 1200f,
            imageWidth = 4000f,
            imageHeight = 3000f
        )

        assertEquals(0f, rect.offsetX, 1e-4f)
        assertTrue(rect.offsetY > 0f)
        assertEquals(rect.containerWidth, rect.fittedWidth, 1e-3f)
        assertEquals(rect.containerHeight, rect.fittedHeight + rect.offsetY * 2f, 1e-3f)
    }

    @Test
    fun `normalizedToCanvas and canvasToNormalized round-trip accurately`() {
        val rect = ImageProcessingEngine.computeFittedImageRect(
            containerWidth = 1080f,
            containerHeight = 1440f,
            imageWidth = 3024f,
            imageHeight = 4032f
        )
        val letterboxedRect = ImageProcessingEngine.computeFittedImageRect(
            containerWidth = 1000f,
            containerHeight = 800f,
            imageWidth = 1080f,
            imageHeight = 1920f
        )

        val testPoints = listOf(
            Offset(0.125f, 0.25f),
            Offset(0.875f, 0.33f),
            Offset(0.5f, 0.5f),
            Offset(0.22f, 0.91f)
        )

        listOf(rect, letterboxedRect).forEach { r ->
            testPoints.forEach { norm ->
                val canvas = r.normalizedToCanvas(norm)
                val roundTrip = r.canvasToNormalized(canvas)
                assertEquals(norm.x, roundTrip.x, 1e-4f)
                assertEquals(norm.y, roundTrip.y, 1e-4f)
            }
        }
    }

    @Test
    fun `all four corners map to exact fitted rectangle borders and round-trip`() {
        val rect = ImageProcessingEngine.computeFittedImageRect(
            containerWidth = 1000f,
            containerHeight = 600f,
            imageWidth = 1200f,
            imageHeight = 1600f
        )
        // fittedWidth = 450, fittedHeight = 600, offsetX = 275, offsetY = 0
        val corners = rect.quadToCanvasPoints(DocumentQuad.FULL_FRAME)
        assertEquals(Offset(275f, 0f), corners[0])
        assertEquals(Offset(725f, 0f), corners[1])
        assertEquals(Offset(725f, 600f), corners[2])
        assertEquals(Offset(275f, 600f), corners[3])

        val roundTripped = corners.map(rect::canvasToNormalized)
        assertEquals(0f, roundTripped[0].x, 1e-4f)
        assertEquals(0f, roundTripped[0].y, 1e-4f)
        assertEquals(1f, roundTripped[1].x, 1e-4f)
        assertEquals(0f, roundTripped[1].y, 1e-4f)
        assertEquals(1f, roundTripped[2].x, 1e-4f)
        assertEquals(1f, roundTripped[2].y, 1e-4f)
        assertEquals(0f, roundTripped[3].x, 1e-4f)
        assertEquals(1f, roundTripped[3].y, 1e-4f)
    }

    @Test
    fun `dragging corners clamps to fitted bounds and prevents crossover`() {
        val rect = ImageProcessingEngine.computeFittedImageRect(
            containerWidth = 1000f,
            containerHeight = 600f,
            imageWidth = 1200f,
            imageHeight = 1600f
        )
        val startQuad = DocumentQuad(
            topLeft = Offset(0.15f, 0.15f),
            topRight = Offset(0.85f, 0.15f),
            bottomRight = Offset(0.85f, 0.85f),
            bottomLeft = Offset(0.15f, 0.85f),
            confidence = 0.9f
        )

        // Drag top-left far left into the letterbox padding (x = 50px < offsetX 275px)
        val clampedNorm = rect.canvasToNormalized(Offset(50f, -40f))
        val clampedQuad = ImageProcessingEngine.updateQuadCorner(startQuad, 0, clampedNorm)
        assertEquals(0f, clampedQuad.topLeft.x, 1e-4f)
        assertEquals(0f, clampedQuad.topLeft.y, 1e-4f)

        // Attempt to drag top-left past top-right/bottom-left: must preserve minSpan = 0.08f
        val crossedQuad = ImageProcessingEngine.updateQuadCorner(
            quad = startQuad,
            cornerIndex = 0,
            normalizedTarget = Offset(0.95f, 0.95f),
            minSpan = 0.08f
        )
        assertTrue(crossedQuad.topLeft.x <= startQuad.topRight.x - 0.08f + 1e-4f)
        assertTrue(crossedQuad.topLeft.y <= startQuad.bottomLeft.y - 0.08f + 1e-4f)

        // Drag bottom-right corner inside valid fitted region
        val targetCanvas = rect.normalizedToCanvas(Offset(0.72f, 0.80f))
        val draggedNorm = rect.canvasToNormalized(targetCanvas)
        val movedQuad = ImageProcessingEngine.updateQuadCorner(startQuad, 2, draggedNorm)
        assertEquals(0.72f, movedQuad.bottomRight.x, 1e-4f)
        assertEquals(0.80f, movedQuad.bottomRight.y, 1e-4f)
    }

    @Test
    fun `crop quad and manual source persist across filter changes`() {
        val customQuad = DocumentQuad(
            topLeft = Offset(0.10f, 0.12f),
            topRight = Offset(0.91f, 0.09f),
            bottomRight = Offset(0.88f, 0.93f),
            bottomLeft = Offset(0.14f, 0.89f),
            confidence = 1f
        )
        val draft = BatchDraftPage(
            id = "page1",
            originalPath = "/tmp/orig.jpg",
            previewPath = "/tmp/prev.jpg"
        ).withManualQuad(customQuad)

        val bw = draft.withFilter(ScanFilter.CRISP_BW)
        val magic = bw.withFilter(ScanFilter.MAGIC_COLOR)
        val orig = magic.withFilter(ScanFilter.ORIGINAL)

        assertEquals(customQuad, orig.quad)
        assertEquals(DraftCropSource.MANUAL, orig.cropSource)
        assertEquals(ScanFilter.ORIGINAL, orig.filter)
        assertTrue(orig.shouldApplyPerspectiveWarp(autoEdgeDetectionEnabled = true))
        assertTrue(orig.shouldApplyPerspectiveWarp(autoEdgeDetectionEnabled = false))
    }

    @Test
    fun `crop quad and manual source persist across rotation changes`() {
        val customQuad = DocumentQuad(
            topLeft = Offset(0.11f, 0.14f),
            topRight = Offset(0.86f, 0.16f),
            bottomRight = Offset(0.89f, 0.84f),
            bottomLeft = Offset(0.09f, 0.88f),
            confidence = 1f
        )
        val draft = BatchDraftPage(
            id = "page2",
            originalPath = "/tmp/orig2.jpg",
            previewPath = "/tmp/prev2.jpg",
            filter = ScanFilter.GRAYSCALE
        ).withManualQuad(customQuad)

        val r90 = draft.withRotationDelta(90)
        val r180 = r90.withRotationDelta(90)
        val r270 = r180.withRotationDelta(90)
        val r360 = r270.withRotationDelta(90)

        assertEquals(90, r90.rotationDegrees)
        assertEquals(180, r180.rotationDegrees)
        assertEquals(270, r270.rotationDegrees)
        assertEquals(0, r360.rotationDegrees)

        listOf(r90, r180, r270, r360).forEach { rotatedDraft ->
            assertEquals(customQuad, rotatedDraft.quad)
            assertEquals(DraftCropSource.MANUAL, rotatedDraft.cropSource)
            assertEquals(ScanFilter.GRAYSCALE, rotatedDraft.filter)
            assertTrue(rotatedDraft.shouldApplyPerspectiveWarp(autoEdgeDetectionEnabled = false))
        }
    }

    @Test
    fun `manual crop warps even when autoEdgeDetection is disabled`() {
        val croppedQuad = DocumentQuad(
            topLeft = Offset(0.12f, 0.10f),
            topRight = Offset(0.88f, 0.12f),
            bottomRight = Offset(0.90f, 0.90f),
            bottomLeft = Offset(0.10f, 0.88f),
            confidence = 0.85f
        )

        val manualDraft = BatchDraftPage(
            id = "manual",
            originalPath = "/tmp/m_orig.jpg",
            previewPath = "/tmp/m_prev.jpg"
        ).withManualQuad(croppedQuad)

        val autoDraft = BatchDraftPage(
            id = "auto",
            originalPath = "/tmp/a_orig.jpg",
            previewPath = "/tmp/a_prev.jpg",
            quad = croppedQuad,
            cropSource = DraftCropSource.AUTO_DETECTED
        )

        val fullFrameManualDraft = BatchDraftPage(
            id = "full_manual",
            originalPath = "/tmp/f_orig.jpg",
            previewPath = "/tmp/f_prev.jpg"
        ).withManualQuad(DocumentQuad.FULL_FRAME)

        assertTrue(manualDraft.shouldApplyPerspectiveWarp(autoEdgeDetectionEnabled = false))
        assertTrue(manualDraft.shouldApplyPerspectiveWarp(autoEdgeDetectionEnabled = true))

        assertFalse(autoDraft.shouldApplyPerspectiveWarp(autoEdgeDetectionEnabled = false))
        assertTrue(autoDraft.shouldApplyPerspectiveWarp(autoEdgeDetectionEnabled = true))

        assertFalse(fullFrameManualDraft.shouldApplyPerspectiveWarp(autoEdgeDetectionEnabled = false))
        assertFalse(fullFrameManualDraft.shouldApplyPerspectiveWarp(autoEdgeDetectionEnabled = true))
    }
}
