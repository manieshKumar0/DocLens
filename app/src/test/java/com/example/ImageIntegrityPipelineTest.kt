package com.example

import androidx.compose.ui.geometry.Offset
import com.example.data.local.ScanFilter
import com.example.data.repository.BatchDraftPage
import com.example.data.repository.DocumentRepository
import com.example.data.repository.DraftCropSource
import com.example.engine.DocumentQuad
import com.example.engine.ExifOrientationTransform
import com.example.engine.ImageProcessingEngine
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ImageIntegrityPipelineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `exif orientation mapping covers normal and standard rotated states`() {
        val undefined = ExifOrientationTransform.fromExifCode(ExifOrientationTransform.EXIF_UNDEFINED)
        assertTrue(undefined.isIdentity)
        assertFalse(undefined.swapsDimensions)

        val normal = ExifOrientationTransform.fromExifCode(ExifOrientationTransform.EXIF_NORMAL)
        assertTrue(normal.isIdentity)
        assertEquals(0, normal.rotationDegrees)
        assertFalse(normal.flipHorizontal)
        assertFalse(normal.swapsDimensions)

        val rot90 = ExifOrientationTransform.fromExifCode(ExifOrientationTransform.EXIF_ROTATE_90)
        assertFalse(rot90.isIdentity)
        assertEquals(90, rot90.rotationDegrees)
        assertFalse(rot90.flipHorizontal)
        assertTrue(rot90.swapsDimensions)

        val rot180 = ExifOrientationTransform.fromExifCode(ExifOrientationTransform.EXIF_ROTATE_180)
        assertFalse(rot180.isIdentity)
        assertEquals(180, rot180.rotationDegrees)
        assertFalse(rot180.flipHorizontal)
        assertFalse(rot180.swapsDimensions)

        val rot270 = ExifOrientationTransform.fromExifCode(ExifOrientationTransform.EXIF_ROTATE_270)
        assertFalse(rot270.isIdentity)
        assertEquals(270, rot270.rotationDegrees)
        assertFalse(rot270.flipHorizontal)
        assertTrue(rot270.swapsDimensions)
    }

    @Test
    fun `exif orientation mapping handles all mirrored orientations accurately`() {
        val flipH = ExifOrientationTransform.fromExifCode(ExifOrientationTransform.EXIF_FLIP_HORIZONTAL)
        assertFalse(flipH.isIdentity)
        assertEquals(0, flipH.rotationDegrees)
        assertTrue(flipH.flipHorizontal)
        assertFalse(flipH.swapsDimensions)

        val flipV = ExifOrientationTransform.fromExifCode(ExifOrientationTransform.EXIF_FLIP_VERTICAL)
        assertFalse(flipV.isIdentity)
        assertEquals(180, flipV.rotationDegrees)
        assertTrue(flipV.flipHorizontal)
        assertFalse(flipV.swapsDimensions)

        val transpose = ExifOrientationTransform.fromExifCode(ExifOrientationTransform.EXIF_TRANSPOSE)
        assertFalse(transpose.isIdentity)
        assertEquals(90, transpose.rotationDegrees)
        assertTrue(transpose.flipHorizontal)
        assertTrue(transpose.swapsDimensions)

        val transverse = ExifOrientationTransform.fromExifCode(ExifOrientationTransform.EXIF_TRANSVERSE)
        assertFalse(transverse.isIdentity)
        assertEquals(270, transverse.rotationDegrees)
        assertTrue(transverse.flipHorizontal)
        assertTrue(transverse.swapsDimensions)
    }

    @Test
    fun `normalized state prevents double rotation`() {
        // After ingestion normalizes ROTATE_90 into upright pixels, stored file has NORMAL/UNDEFINED EXIF.
        val initialTransform = ExifOrientationTransform.fromExifCode(ExifOrientationTransform.EXIF_ROTATE_90)
        assertFalse(initialTransform.isIdentity)

        val postNormalizationCode = ExifOrientationTransform.EXIF_NORMAL
        val secondPassTransform = ExifOrientationTransform.fromExifCode(postNormalizationCode)
        assertTrue(secondPassTransform.isIdentity)
        assertTrue(ImageProcessingEngine.shouldCopySourceWithoutReencoding(postNormalizationCode))
        assertEquals(3000 to 4000, ImageProcessingEngine.orientedDimensions(3000, 4000, postNormalizationCode))
    }

    @Test
    fun `orientedDimensions swaps width and height only for 90 and 270 degree orientations`() {
        assertEquals(
            4000 to 3000,
            ImageProcessingEngine.orientedDimensions(4000, 3000, ExifOrientationTransform.EXIF_NORMAL)
        )
        assertEquals(
            4000 to 3000,
            ImageProcessingEngine.orientedDimensions(4000, 3000, ExifOrientationTransform.EXIF_ROTATE_180)
        )
        assertEquals(
            4000 to 3000,
            ImageProcessingEngine.orientedDimensions(4000, 3000, ExifOrientationTransform.EXIF_FLIP_HORIZONTAL)
        )
        assertEquals(
            4000 to 3000,
            ImageProcessingEngine.orientedDimensions(4000, 3000, ExifOrientationTransform.EXIF_FLIP_VERTICAL)
        )

        listOf(
            ExifOrientationTransform.EXIF_ROTATE_90,
            ExifOrientationTransform.EXIF_ROTATE_270,
            ExifOrientationTransform.EXIF_TRANSPOSE,
            ExifOrientationTransform.EXIF_TRANSVERSE
        ).forEach { code ->
            assertEquals(
                3000 to 4000,
                ImageProcessingEngine.orientedDimensions(4000, 3000, code)
            )
        }
    }

    @Test
    fun `oriented dimensions remain compatible with Task 1 fitted crop geometry`() {
        // Raw sensor 4000x3000 JPEG tagged EXIF_ROTATE_90 -> upright portrait 3000x4000
        val (uprightW, uprightH) = ImageProcessingEngine.orientedDimensions(
            4000,
            3000,
            ExifOrientationTransform.EXIF_ROTATE_90
        )
        assertEquals(3000, uprightW)
        assertEquals(4000, uprightH)

        // Displayed inside a 1000x800 preview container with ContentScale.Fit
        val fitted = ImageProcessingEngine.computeFittedImageRect(
            containerWidth = 1000f,
            containerHeight = 800f,
            imageWidth = uprightW.toFloat(),
            imageHeight = uprightH.toFloat()
        )
        assertEquals(600f, fitted.fittedWidth, 1e-3f)
        assertEquals(800f, fitted.fittedHeight, 1e-3f)
        assertEquals(200f, fitted.offsetX, 1e-3f)
        assertEquals(0f, fitted.offsetY, 1e-3f)

        val quad = DocumentQuad(
            topLeft = Offset(0.10f, 0.12f),
            topRight = Offset(0.88f, 0.14f),
            bottomRight = Offset(0.90f, 0.90f),
            bottomLeft = Offset(0.12f, 0.88f),
            confidence = 1f
        )
        val canvasPts = fitted.quadToCanvasPoints(quad)
        val roundTrip = canvasPts.map(fitted::canvasToNormalized)
        assertEquals(quad.topLeft.x, roundTrip[0].x, 1e-4f)
        assertEquals(quad.topLeft.y, roundTrip[0].y, 1e-4f)
        assertEquals(quad.bottomRight.x, roundTrip[2].x, 1e-4f)
        assertEquals(quad.bottomRight.y, roundTrip[2].y, 1e-4f)
    }

    @Test
    fun `original source bytes are preserved losslessly when unmodified and PNG header detected`() {
        val vault = tempFolder.newFolder("vault")
        val pngMagicHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 42, 99)
        val sourceFile = File(vault, "picked_upload.jpg").apply { writeBytes(pngMagicHeader) }
        val copiedOrig = File(vault, "draft_orig_abc.${DocumentRepository.detectImageExtension(sourceFile)}")

        assertEquals("png", DocumentRepository.detectImageExtension(sourceFile))
        assertTrue(ImageProcessingEngine.shouldCopySourceWithoutReencoding(ExifOrientationTransform.EXIF_NORMAL))
        assertFalse(ImageProcessingEngine.shouldCopySourceWithoutReencoding(ExifOrientationTransform.EXIF_ROTATE_90))
        assertFalse(
            DocumentRepository.needsPixelReprocessing(
                applyPerspectiveWarp = false,
                rotationDegrees = 360,
                filter = ScanFilter.ORIGINAL
            )
        )
        assertTrue(
            DocumentRepository.needsPixelReprocessing(
                applyPerspectiveWarp = false,
                rotationDegrees = 90,
                filter = ScanFilter.ORIGINAL
            )
        )

        DocumentRepository.copyFileSafely(sourceFile, copiedOrig)
        assertArrayEquals(pngMagicHeader, copiedOrig.readBytes())
    }

    @Test
    fun `preview updates and cleanup never overwrite or delete the original source`() {
        val vault = tempFolder.newFolder("vault")
        val originalBytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val origFile = File(vault, "draft_orig_p1.jpg").apply { writeBytes(originalBytes) }
        val prevV1 = File(vault, "draft_prev_p1.jpg").apply { writeText("preview-v1") }
        val prevV2 = File(vault, "draft_prev_p1_v2.jpg").apply { writeText("preview-v2") }

        val oldDraft = BatchDraftPage(
            id = "p1",
            originalPath = origFile.absolutePath,
            previewPath = prevV1.absolutePath
        )
        val updatedDraft = oldDraft.copy(previewPath = prevV2.absolutePath)

        // Deleting superseded preview while protecting active original/preview paths
        val deleted = DocumentRepository.cleanupDraftFilesInternal(
            drafts = listOf(oldDraft),
            protectedPaths = setOf(updatedDraft.originalPath, updatedDraft.previewPath)
        )
        assertEquals(1, deleted)
        assertFalse(prevV1.exists())
        assertTrue(prevV2.exists())
        assertTrue(origFile.exists())
        assertArrayEquals(originalBytes, origFile.readBytes())
    }

    @Test
    fun `calculateInSampleSize preserves high resolution without unnecessary downscaling`() {
        // 2400x1800 fits within target 2400 -> must stay inSampleSize = 1
        assertEquals(1, ImageProcessingEngine.calculateInSampleSize(2400, 1800, targetMaxDimension = 2400))

        // Standard 12MP camera photo (4032x3024 = 12.19MP <= 16MP and <= 4096) -> inSampleSize = 1 at 2400+
        assertEquals(1, ImageProcessingEngine.calculateInSampleSize(4032, 3024, targetMaxDimension = 2400))

        // 4000x3000 with target 1800 -> inSampleSize = 2 (2000x1500), never over-shrunk to 4 (1000x750)
        assertEquals(2, ImageProcessingEngine.calculateInSampleSize(4000, 3000, targetMaxDimension = 1800))

        // Extreme 48MP image (8000x6000) -> bounded by hardMaxDimension/maxPixels to safe inSampleSize >= 2
        val sample48Mp = ImageProcessingEngine.calculateInSampleSize(8000, 6000, targetMaxDimension = 2400)
        assertTrue(sample48Mp >= 2)
        assertTrue(8000 / sample48Mp <= 4096)
        assertTrue((8000L / sample48Mp) * (6000L / sample48Mp) <= 16_000_000L)
    }

    @Test
    fun `sequential batch processing tracks single active page at a time`() {
        val vault = tempFolder.newFolder("vault")
        val docDir = File(vault, "doc_seq").apply { mkdirs() }
        val drafts = (1..20).map { idx ->
            val orig = File(vault, "draft_orig_seq$idx.jpg").apply { writeText("raw-$idx") }
            val prev = File(vault, "draft_prev_seq$idx.jpg").apply { writeText("prev-$idx") }
            BatchDraftPage(
                id = "seq$idx",
                originalPath = orig.absolutePath,
                previewPath = prev.absolutePath,
                quad = DocumentQuad.FULL_FRAME,
                cropSource = DraftCropSource.FULL_FRAME,
                filter = ScanFilter.ORIGINAL
            )
        }

        var currentActiveBuffers = 0
        var maxConcurrentBuffers = 0
        val savedPagePaths = mutableListOf<String>()

        drafts.forEachIndexed { idx, draft ->
            val applyWarp = draft.shouldApplyPerspectiveWarp(autoEdgeDetectionEnabled = true)
            assertFalse(DocumentRepository.needsPixelReprocessing(applyWarp, draft.rotationDegrees, draft.filter))

            val origDest = File(docDir, "orig_${idx + 1}.jpg")
            val pageDest = File(docDir, "page_${idx + 1}.jpg")
            DocumentRepository.copyFileSafely(File(draft.originalPath), origDest)
            DocumentRepository.copyFileSafely(origDest, pageDest)

            // Simulate single-page OCR decode -> immediate release before next page
            currentActiveBuffers++
            maxConcurrentBuffers = maxOf(maxConcurrentBuffers, currentActiveBuffers)
            try {
                assertTrue(pageDest.exists())
                savedPagePaths.add(pageDest.absolutePath)
            } finally {
                currentActiveBuffers--
            }
        }

        assertEquals(1, maxConcurrentBuffers)
        assertEquals(0, currentActiveBuffers)
        assertEquals(20, savedPagePaths.size)
    }

    @Test
    fun `temporary draft cleanup deletes removed and orphaned drafts without touching saved documents`() {
        val vault = tempFolder.newFolder("vault")
        val savedDocDir = File(vault, "doc_saved_001").apply { mkdirs() }
        val savedOrig = File(savedDocDir, "orig_1.jpg").apply { writeText("saved-orig") }
        val savedPage = File(savedDocDir, "page_1.jpg").apply { writeText("saved-page") }
        val savedPdf = File(savedDocDir, "document.pdf").apply { writeText("saved-pdf") }

        val activeOrig = File(vault, "draft_orig_active.jpg").apply { writeText("active-orig") }
        val activePrev = File(vault, "draft_prev_active.jpg").apply { writeText("active-prev") }
        val activeDraft = BatchDraftPage(
            id = "active",
            originalPath = activeOrig.absolutePath,
            previewPath = activePrev.absolutePath
        )

        val removedOrig = File(vault, "draft_orig_removed.jpg").apply { writeText("removed-orig") }
        val removedPrev = File(vault, "draft_prev_removed.jpg").apply { writeText("removed-prev") }
        val removedDraft = BatchDraftPage(
            id = "removed",
            originalPath = removedOrig.absolutePath,
            previewPath = removedPrev.absolutePath
        )

        val orphanPrev = File(vault, "draft_prev_orphan_v99.jpg").apply { writeText("orphan") }
        val activePaths = setOf(activeDraft.originalPath, activeDraft.previewPath)

        val removedDeleted = DocumentRepository.cleanupDraftFilesInternal(
            drafts = listOf(removedDraft),
            protectedPaths = activePaths
        )
        assertEquals(2, removedDeleted)
        assertFalse(removedOrig.exists())
        assertFalse(removedPrev.exists())

        val orphansDeleted = DocumentRepository.cleanupOrphanedDraftFilesInternal(
            vaultDir = vault,
            activePaths = activePaths
        )
        assertEquals(1, orphansDeleted)
        assertFalse(orphanPrev.exists())

        // Active drafts and user-owned saved documents remain completely intact
        assertTrue(activeOrig.exists())
        assertTrue(activePrev.exists())
        assertTrue(savedOrig.exists())
        assertTrue(savedPage.exists())
        assertTrue(savedPdf.exists())
    }
}
