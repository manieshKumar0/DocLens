package com.example

import androidx.compose.ui.geometry.Offset
import com.example.data.local.DocType
import com.example.data.local.DocumentEntity
import com.example.data.local.DocumentPageEntity
import com.example.data.local.DocumentWithPages
import com.example.data.local.ScanFilter
import com.example.data.repository.BatchDraftPage
import com.example.data.repository.CaptureSource
import com.example.data.repository.DocumentRepository
import com.example.data.repository.DraftCropSource
import com.example.engine.DocumentQuad
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UnifiedIngestionAndOcrSyncTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // ---------------------------------------------------------------------
    // Part A: Unified Ingestion Metadata & Google ML Kit Preservation Tests
    // ---------------------------------------------------------------------

    @Test
    fun `captureSource metadata accurately distinguishes pre-cropped and pre-enhanced sources`() {
        assertFalse(CaptureSource.CUSTOM_CAMERA.isPreCropped)
        assertFalse(CaptureSource.CUSTOM_CAMERA.isPreEnhanced)

        assertFalse(CaptureSource.GALLERY_IMPORT.isPreCropped)
        assertFalse(CaptureSource.GALLERY_IMPORT.isPreEnhanced)

        assertTrue(CaptureSource.GOOGLE_MLKIT_SCANNER.isPreCropped)
        assertTrue(CaptureSource.GOOGLE_MLKIT_SCANNER.isPreEnhanced)

        val mlKitDraft = BatchDraftPage(
            id = "ml1",
            originalPath = "/tmp/ml_orig.jpg",
            previewPath = "/tmp/ml_orig.jpg",
            quad = DocumentQuad.FULL_FRAME,
            cropSource = DraftCropSource.FULL_FRAME,
            filter = ScanFilter.ORIGINAL,
            captureSource = CaptureSource.GOOGLE_MLKIT_SCANNER
        )
        assertTrue(mlKitDraft.isPreCropped)
        assertTrue(mlKitDraft.isPreEnhanced)

        val camDraft = BatchDraftPage(
            id = "cam1",
            originalPath = "/tmp/cam_orig.jpg",
            previewPath = "/tmp/cam_prev.jpg",
            captureSource = CaptureSource.CUSTOM_CAMERA
        )
        assertFalse(camDraft.isPreCropped)
        assertFalse(camDraft.isPreEnhanced)
    }

    @Test
    fun `google mlkit scanner policy skips auto edge detection and defaults filter to ORIGINAL`() {
        val policy = DocumentRepository.resolveIngestionPolicy(
            captureSource = CaptureSource.GOOGLE_MLKIT_SCANNER,
            preferredFilter = ScanFilter.MAGIC_COLOR,
            autoEdgeDetection = true
        )

        assertFalse(policy.runAutoEdgeDetection)
        assertEquals(ScanFilter.ORIGINAL, policy.initialFilter)

        val policyWithCrispPref = DocumentRepository.resolveIngestionPolicy(
            captureSource = CaptureSource.GOOGLE_MLKIT_SCANNER,
            preferredFilter = ScanFilter.CRISP_BW,
            autoEdgeDetection = true
        )
        assertFalse(policyWithCrispPref.runAutoEdgeDetection)
        assertEquals(ScanFilter.ORIGINAL, policyWithCrispPref.initialFilter)
    }

    @Test
    fun `custom camera and gallery import policies honor user preferences`() {
        listOf(CaptureSource.CUSTOM_CAMERA, CaptureSource.GALLERY_IMPORT).forEach { source ->
            val enabledPolicy = DocumentRepository.resolveIngestionPolicy(
                captureSource = source,
                preferredFilter = ScanFilter.MAGIC_COLOR,
                autoEdgeDetection = true
            )
            assertTrue(enabledPolicy.runAutoEdgeDetection)
            assertEquals(ScanFilter.MAGIC_COLOR, enabledPolicy.initialFilter)

            val disabledEdgePolicy = DocumentRepository.resolveIngestionPolicy(
                captureSource = source,
                preferredFilter = ScanFilter.CRISP_BW,
                autoEdgeDetection = false
            )
            assertFalse(disabledEdgePolicy.runAutoEdgeDetection)
            assertEquals(ScanFilter.CRISP_BW, disabledEdgePolicy.initialFilter)
        }
    }

    @Test
    fun `unmodified google scanner draft uses FULL_FRAME ORIGINAL and skips warp and reprocessing`() {
        val mlKitDraft = BatchDraftPage(
            id = "ml_clean",
            originalPath = "/vault/draft_orig_ml.jpg",
            previewPath = "/vault/draft_orig_ml.jpg",
            quad = DocumentQuad.FULL_FRAME,
            cropSource = DraftCropSource.FULL_FRAME,
            filter = ScanFilter.ORIGINAL,
            rotationDegrees = 0,
            captureSource = CaptureSource.GOOGLE_MLKIT_SCANNER
        )

        val applyWarp = mlKitDraft.shouldApplyPerspectiveWarp(autoEdgeDetectionEnabled = true)
        assertFalse(applyWarp)
        assertFalse(
            DocumentRepository.needsPixelReprocessing(
                applyPerspectiveWarp = applyWarp,
                rotationDegrees = mlKitDraft.rotationDegrees,
                filter = mlKitDraft.filter
            )
        )
    }

    @Test
    fun `google scanner image bytes and extension remain lossless under copyFileSafely`() {
        val dir = tempFolder.newFolder("mlkit_bytes")
        val jpgBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 11, 22, 33, 44)
        val jpgSrc = File(dir, "mlkit_page_1.jpg").apply { writeBytes(jpgBytes) }
        val jpgOrig = File(dir, "draft_orig_1.${DocumentRepository.detectImageExtension(jpgSrc)}")
        val jpgSaved = File(dir, "page_1.jpg")

        DocumentRepository.copyFileSafely(jpgSrc, jpgOrig)
        DocumentRepository.copyFileSafely(jpgOrig, jpgSaved)

        assertEquals("jpg", DocumentRepository.detectImageExtension(jpgSrc))
        assertArrayEquals(jpgBytes, jpgOrig.readBytes())
        assertArrayEquals(jpgBytes, jpgSaved.readBytes())

        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 77, 88)
        val pngSrc = File(dir, "mlkit_page_2").apply { writeBytes(pngBytes) }
        val pngExt = DocumentRepository.detectImageExtension(pngSrc)
        val pngOrig = File(dir, "draft_orig_2.$pngExt")
        DocumentRepository.copyFileSafely(pngSrc, pngOrig)

        assertEquals("png", pngExt)
        assertArrayEquals(pngBytes, pngOrig.readBytes())
    }

    @Test
    fun `manual quad adjustment on google scanner draft enables warp and reprocessing`() {
        val mlKitDraft = BatchDraftPage(
            id = "ml_crop",
            originalPath = "/vault/draft_orig_ml.jpg",
            previewPath = "/vault/draft_orig_ml.jpg",
            quad = DocumentQuad.FULL_FRAME,
            cropSource = DraftCropSource.FULL_FRAME,
            filter = ScanFilter.ORIGINAL,
            captureSource = CaptureSource.GOOGLE_MLKIT_SCANNER
        )
        val userQuad = DocumentQuad(
            topLeft = Offset(0.08f, 0.08f),
            topRight = Offset(0.92f, 0.08f),
            bottomRight = Offset(0.92f, 0.92f),
            bottomLeft = Offset(0.08f, 0.92f),
            confidence = 1f
        )

        val edited = mlKitDraft.withManualQuad(userQuad)
        val applyWarp = edited.shouldApplyPerspectiveWarp(autoEdgeDetectionEnabled = false)

        assertEquals(CaptureSource.GOOGLE_MLKIT_SCANNER, edited.captureSource)
        assertEquals(DraftCropSource.MANUAL, edited.cropSource)
        assertTrue(applyWarp)
        assertTrue(
            DocumentRepository.needsPixelReprocessing(
                applyPerspectiveWarp = applyWarp,
                rotationDegrees = edited.rotationDegrees,
                filter = edited.filter
            )
        )
    }

    @Test
    fun `explicit filter change on google scanner draft triggers reprocessing`() {
        val mlKitDraft = BatchDraftPage(
            id = "ml_filter",
            originalPath = "/vault/draft_orig_ml.jpg",
            previewPath = "/vault/draft_orig_ml.jpg",
            quad = DocumentQuad.FULL_FRAME,
            cropSource = DraftCropSource.FULL_FRAME,
            filter = ScanFilter.ORIGINAL,
            captureSource = CaptureSource.GOOGLE_MLKIT_SCANNER
        )

        val filtered = mlKitDraft.withFilter(ScanFilter.CRISP_BW)
        val applyWarp = filtered.shouldApplyPerspectiveWarp(autoEdgeDetectionEnabled = true)

        assertFalse(applyWarp)
        assertTrue(
            DocumentRepository.needsPixelReprocessing(
                applyPerspectiveWarp = applyWarp,
                rotationDegrees = filtered.rotationDegrees,
                filter = filtered.filter
            )
        )
        assertEquals(CaptureSource.GOOGLE_MLKIT_SCANNER, filtered.captureSource)

        val reverted = filtered.withFilter(ScanFilter.ORIGINAL)
        assertFalse(
            DocumentRepository.needsPixelReprocessing(
                applyPerspectiveWarp = reverted.shouldApplyPerspectiveWarp(true),
                rotationDegrees = reverted.rotationDegrees,
                filter = reverted.filter
            )
        )
    }

    @Test
    fun `explicit rotation on google scanner draft triggers reprocessing and full cycle restores zero`() {
        val mlKitDraft = BatchDraftPage(
            id = "ml_rot",
            originalPath = "/vault/draft_orig_ml.jpg",
            previewPath = "/vault/draft_orig_ml.jpg",
            quad = DocumentQuad.FULL_FRAME,
            cropSource = DraftCropSource.FULL_FRAME,
            filter = ScanFilter.ORIGINAL,
            captureSource = CaptureSource.GOOGLE_MLKIT_SCANNER
        )

        val r90 = mlKitDraft.withRotationDelta(90)
        assertEquals(90, r90.rotationDegrees)
        assertTrue(DocumentRepository.needsPixelReprocessing(false, r90.rotationDegrees, r90.filter))

        val r360 = r90.withRotationDelta(90).withRotationDelta(90).withRotationDelta(90)
        assertEquals(0, r360.rotationDegrees)
        assertFalse(DocumentRepository.needsPixelReprocessing(false, r360.rotationDegrees, r360.filter))
    }

    @Test
    fun `captureSource metadata survives multiple BatchReviewStudio edits`() {
        val initial = BatchDraftPage(
            id = "ml_multi",
            originalPath = "/vault/draft_orig_multi.jpg",
            previewPath = "/vault/draft_orig_multi.jpg",
            quad = DocumentQuad.FULL_FRAME,
            cropSource = DraftCropSource.FULL_FRAME,
            filter = ScanFilter.ORIGINAL,
            captureSource = CaptureSource.GOOGLE_MLKIT_SCANNER
        )
        val quad = DocumentQuad(
            topLeft = Offset(0.1f, 0.1f),
            topRight = Offset(0.9f, 0.1f),
            bottomRight = Offset(0.9f, 0.9f),
            bottomLeft = Offset(0.1f, 0.9f),
            confidence = 1f
        )

        val edited = initial
            .withFilter(ScanFilter.MAGIC_COLOR)
            .withRotationDelta(90)
            .withManualQuad(quad)

        assertEquals(CaptureSource.GOOGLE_MLKIT_SCANNER, edited.captureSource)
        assertTrue(edited.isPreCropped)
        assertTrue(edited.isPreEnhanced)
        assertEquals(ScanFilter.MAGIC_COLOR, edited.filter)
        assertEquals(90, edited.rotationDegrees)
        assertEquals(DraftCropSource.MANUAL, edited.cropSource)
        assertEquals(quad, edited.quad)
    }

    @Test
    fun `auto detected quad honors autoEdgeDetection preference while manual quad overrides`() {
        val quad = DocumentQuad(
            topLeft = Offset(0.12f, 0.14f),
            topRight = Offset(0.88f, 0.12f),
            bottomRight = Offset(0.90f, 0.86f),
            bottomLeft = Offset(0.10f, 0.88f),
            confidence = 0.8f
        )
        val autoDetected = BatchDraftPage(
            id = "cam_auto",
            originalPath = "/tmp/c_orig.jpg",
            previewPath = "/tmp/c_prev.jpg",
            quad = quad,
            cropSource = DraftCropSource.AUTO_DETECTED,
            captureSource = CaptureSource.CUSTOM_CAMERA
        )

        assertTrue(autoDetected.shouldApplyPerspectiveWarp(autoEdgeDetectionEnabled = true))
        assertFalse(autoDetected.shouldApplyPerspectiveWarp(autoEdgeDetectionEnabled = false))

        val manualOverride = autoDetected.withManualQuad(quad)
        assertTrue(manualOverride.shouldApplyPerspectiveWarp(autoEdgeDetectionEnabled = false))
    }

    // ---------------------------------------------------------------------
    // Part B: OCR Synchronization & Multi-Page Data Integrity Tests
    // ---------------------------------------------------------------------

    private fun sampleDoc(
        id: String = "doc1",
        title: String = "Contract",
        ocrText: String = "",
        aiSummary: String = ""
    ) = DocumentEntity(
        id = id,
        title = title,
        docType = DocType.SCAN.name,
        pageCount = 3,
        ocrText = ocrText,
        aiSummary = aiSummary
    )

    private fun samplePage(
        docId: String = "doc1",
        index: Int,
        text: String
    ) = DocumentPageEntity(
        id = "${docId}_p${index + 1}",
        documentId = docId,
        pageIndex = index,
        imagePath = "/vault/$docId/page_${index + 1}.jpg",
        originalImagePath = "/vault/$docId/orig_${index + 1}.jpg",
        extractedText = text
    )

    @Test
    fun `buildCombinedOcrText formats single-page and out-of-order multi-page texts cleanly`() {
        val single = listOf(samplePage(index = 0, text = "  Single Page Receipt  "))
        assertEquals("Single Page Receipt", DocumentRepository.buildCombinedOcrText(single))

        val multiOutOfOrder = listOf(
            samplePage(index = 2, text = "Third page footer "),
            samplePage(index = 0, text = " First page header"),
            samplePage(index = 1, text = "Second page body")
        )
        val expected = """
            --- Page 1 ---
            First page header

            --- Page 2 ---
            Second page body

            --- Page 3 ---
            Third page footer
        """.trimIndent()
        assertEquals(expected, DocumentRepository.buildCombinedOcrText(multiOutOfOrder))
    }

    @Test
    fun `single page AI OCR update preserves sibling pages and rebuilds document OCR in page order`() {
        val pages = listOf(
            samplePage(index = 0, text = "Offline Page 1"),
            samplePage(index = 1, text = "Offline Page 2"),
            samplePage(index = 2, text = "Offline Page 3")
        )

        // Simulate updating only page 2 with cleaned AI Pro OCR markdown
        val targetId = "doc1_p2"
        val updatedPages = pages.map { page ->
            if (page.id == targetId) page.copy(extractedText = "# AI Cleaned Page 2\nAmount: \$420.00") else page
        }
        val rebuilt = DocumentRepository.buildCombinedOcrText(updatedPages)

        assertEquals("Offline Page 1", updatedPages[0].extractedText)
        assertEquals("# AI Cleaned Page 2\nAmount: \$420.00", updatedPages[1].extractedText)
        assertEquals("Offline Page 3", updatedPages[2].extractedText)

        val expected = """
            --- Page 1 ---
            Offline Page 1

            --- Page 2 ---
            # AI Cleaned Page 2
            Amount: $420.00

            --- Page 3 ---
            Offline Page 3
        """.trimIndent()
        assertEquals(expected, rebuilt)
    }

    @Test
    fun `empty OCR on middle page omits empty section without corrupting sibling page numbers`() {
        val pages = listOf(
            samplePage(index = 0, text = "Alpha"),
            samplePage(index = 1, text = "   "),
            samplePage(index = 2, text = "Gamma")
        )
        val rebuilt = DocumentRepository.buildCombinedOcrText(pages)
        val expected = """
            --- Page 1 ---
            Alpha

            --- Page 3 ---
            Gamma
        """.trimIndent()
        assertEquals(expected, rebuilt)
        assertEquals("", DocumentRepository.buildCombinedOcrText(emptyList()))
    }

    @Test
    fun `synchronizeOcrEdit on single-page document updates both page and document OCR`() {
        val pages = listOf(samplePage(index = 0, text = "Old single text"))
        val sync = DocumentRepository.synchronizeOcrEdit(pages, "  Edited invoice total \$99  ")

        assertEquals(1, sync.updatedPages.size)
        assertEquals("Edited invoice total \$99", sync.updatedPages[0].extractedText)
        assertEquals("Edited invoice total \$99", sync.combinedDocumentOcr)
    }

    @Test
    fun `synchronizeOcrEdit on multi-page structured text updates changed pages and clears omitted page`() {
        val pages = listOf(
            samplePage(index = 0, text = "Original P1"),
            samplePage(index = 1, text = "Original P2"),
            samplePage(index = 2, text = "Original P3")
        )
        val edited = """
            --- Page 1 ---
            Revised P1
            
            --- Page 3 ---
            Revised P3
        """.trimIndent()

        val sync = DocumentRepository.synchronizeOcrEdit(pages, edited)

        assertEquals("Revised P1", sync.updatedPages[0].extractedText)
        assertEquals("", sync.updatedPages[1].extractedText)
        assertEquals("Revised P3", sync.updatedPages[2].extractedText)
        assertEquals(
            "--- Page 1 ---\nRevised P1\n\n--- Page 3 ---\nRevised P3",
            sync.combinedDocumentOcr
        )
    }

    @Test
    fun `synchronizeOcrEdit rejects ambiguous or unmapped edits without fabricating page splits`() {
        val pages = listOf(
            samplePage(index = 0, text = "P1 original"),
            samplePage(index = 1, text = "P2 original")
        )

        // Plain document-wide edit without --- Page N --- headers
        val unmappedSync = DocumentRepository.synchronizeOcrEdit(pages, "Completely rewritten summary")
        assertEquals("P1 original", unmappedSync.updatedPages[0].extractedText)
        assertEquals("P2 original", unmappedSync.updatedPages[1].extractedText)
        assertEquals("Completely rewritten summary", unmappedSync.combinedDocumentOcr)

        // Duplicate headers or out-of-range page headers must fail closed in parsePageOcrSections
        assertNull(
            DocumentRepository.parsePageOcrSections(
                "--- Page 1 ---\nA\n--- Page 1 ---\nB",
                pageCount = 2
            )
        )
        assertNull(
            DocumentRepository.parsePageOcrSections(
                "--- Page 3 ---\nOut of range",
                pageCount = 2
            )
        )
        assertNull(
            DocumentRepository.parsePageOcrSections(
                "Unmarked preamble text\n--- Page 1 ---\nA",
                pageCount = 2
            )
        )

        // Clearing entire document text clears all pages safely
        val clearedSync = DocumentRepository.synchronizeOcrEdit(pages, "   ")
        assertTrue(clearedSync.updatedPages.all { it.extractedText.isEmpty() })
        assertEquals("", clearedSync.combinedDocumentOcr)
    }

    @Test
    fun `buildExportCsvText uses edited document OCR override when unmapped and stays synced otherwise`() {
        val pages = listOf(
            samplePage(index = 0, text = "Stale P1"),
            samplePage(index = 1, text = "Stale P2")
        )

        // Case 1: Synchronized pages + doc.ocrText
        val syncedCombined = DocumentRepository.buildCombinedOcrText(pages)
        val syncedDoc = DocumentWithPages(
            document = sampleDoc(ocrText = syncedCombined),
            pages = pages
        )
        val syncedCsv = DocumentRepository.buildExportCsvText(syncedDoc)
        assertTrue(syncedCsv.contains("1,\"Contract\",\"Stale P1\""))
        assertTrue(syncedCsv.contains("2,\"Contract\",\"Stale P2\""))

        // Case 2: Unmapped document-wide edit overrides stale per-page text in CSV
        val unmappedSync = DocumentRepository.synchronizeOcrEdit(pages, "Corrected full text \"with quotes\"")
        val overriddenDoc = DocumentWithPages(
            document = sampleDoc(ocrText = unmappedSync.combinedDocumentOcr),
            pages = unmappedSync.updatedPages
        )
        val overriddenCsv = DocumentRepository.buildExportCsvText(overriddenDoc)
        assertFalse(overriddenCsv.contains("Stale P1"))
        assertFalse(overriddenCsv.contains("Stale P2"))
        assertTrue(overriddenCsv.contains("1,\"Contract\",\"Corrected full text \"\"with quotes\"\"\""))
        assertTrue(overriddenCsv.contains("2,\"Contract\",\"\""))
    }

    @Test
    fun `hasProtectedOcrContent prevents unconfirmed overwrite of existing offline, edited, or AI OCR`() {
        assertFalse(
            DocumentRepository.hasProtectedOcrContent(
                documentOcrText = "",
                aiSummary = "",
                pageTexts = listOf("", "   ")
            )
        )
        assertTrue(
            DocumentRepository.hasProtectedOcrContent(
                documentOcrText = "Manual edit",
                aiSummary = "",
                pageTexts = emptyList()
            )
        )
        assertTrue(
            DocumentRepository.hasProtectedOcrContent(
                documentOcrText = "",
                aiSummary = "[Receipt] Summary",
                pageTexts = emptyList()
            )
        )
        assertTrue(
            DocumentRepository.hasProtectedOcrContent(
                documentOcrText = "",
                aiSummary = "",
                pageTexts = listOf("", "Extracted on page 2")
            )
        )
    }

    // ---------------------------------------------------------------------
    // Task 4.1: OCR Edge-Case Protection & Unmapped Edit Synchronization
    // ---------------------------------------------------------------------

    @Test
    fun `imported multi-page doc with empty page OCR protects doc OCR when one page updated`() {
        val importedDocOcr = "Full imported DOCX body across multiple sections."
        val pages = listOf(
            samplePage(index = 0, text = ""),
            samplePage(index = 1, text = ""),
            samplePage(index = 2, text = "")
        )

        val merged = DocumentRepository.mergePageOcrUpdate(
            currentDocumentOcr = importedDocOcr,
            pages = pages,
            targetPageId = "doc1_p2",
            newPageOcrText = "AI Pro OCR for diagram on page 2"
        )

        // Target page gets AI OCR, sibling pages stay empty (no fabricated splits)
        assertEquals("", merged.updatedPages[0].extractedText)
        assertEquals("AI Pro OCR for diagram on page 2", merged.updatedPages[1].extractedText)
        assertEquals("", merged.updatedPages[2].extractedText)

        // Pre-existing imported document OCR is preserved intact alongside Page 2 AI section
        val expected = """
            Full imported DOCX body across multiple sections.

            --- Page 2 (AI OCR) ---
            AI Pro OCR for diagram on page 2
        """.trimIndent()
        assertEquals(expected, merged.combinedDocumentOcr)
    }

    @Test
    fun `multiple out-of-order AI updates on unmapped doc order deterministically without duplicating`() {
        val importedDocOcr = "Original imported presentation overview."
        val initialPages = listOf(
            samplePage(index = 0, text = ""),
            samplePage(index = 1, text = ""),
            samplePage(index = 2, text = "")
        )

        val step1 = DocumentRepository.mergePageOcrUpdate(
            currentDocumentOcr = importedDocOcr,
            pages = initialPages,
            targetPageId = "doc1_p3",
            newPageOcrText = "Slide 3 notes v1"
        )
        val step2 = DocumentRepository.mergePageOcrUpdate(
            currentDocumentOcr = step1.combinedDocumentOcr,
            pages = step1.updatedPages,
            targetPageId = "doc1_p1",
            newPageOcrText = "Slide 1 title text"
        )
        // Re-run Page 3 AI OCR -> must replace Slide 3 section cleanly without duplication
        val step3 = DocumentRepository.mergePageOcrUpdate(
            currentDocumentOcr = step2.combinedDocumentOcr,
            pages = step2.updatedPages,
            targetPageId = "doc1_p3",
            newPageOcrText = "Slide 3 notes v2"
        )

        assertEquals("Slide 1 title text", step3.updatedPages[0].extractedText)
        assertEquals("", step3.updatedPages[1].extractedText)
        assertEquals("Slide 3 notes v2", step3.updatedPages[2].extractedText)
        assertFalse(step3.combinedDocumentOcr.contains("Slide 3 notes v1"))

        val expected = """
            Original imported presentation overview.

            --- Page 1 (AI OCR) ---
            Slide 1 title text

            --- Page 3 (AI OCR) ---
            Slide 3 notes v2
        """.trimIndent()
        assertEquals(expected, step3.combinedDocumentOcr)
    }

    @Test
    fun `partially populated page OCR with document override preserves override and ignores stale pages`() {
        val partialPages = listOf(
            samplePage(index = 0, text = "Old unverified P1"),
            samplePage(index = 1, text = ""),
            samplePage(index = 2, text = "")
        )
        val docOverride = "Authoritative document-level summary from import."

        val merged = DocumentRepository.mergePageOcrUpdate(
            currentDocumentOcr = docOverride,
            pages = partialPages,
            targetPageId = "doc1_p2",
            newPageOcrText = "AI extracted Page 2 table"
        )

        assertEquals("Old unverified P1", merged.updatedPages[0].extractedText)
        assertEquals("AI extracted Page 2 table", merged.updatedPages[1].extractedText)
        assertFalse(merged.combinedDocumentOcr.contains("Old unverified P1"))
        assertEquals(
            "Authoritative document-level summary from import.\n\n--- Page 2 (AI OCR) ---\nAI extracted Page 2 table",
            merged.combinedDocumentOcr
        )

        val csv = DocumentRepository.buildExportCsvText(
            DocumentWithPages(
                document = sampleDoc(ocrText = merged.combinedDocumentOcr),
                pages = merged.updatedPages
            )
        )
        assertFalse(csv.contains("Old unverified P1"))
        assertTrue(csv.contains("1,\"Contract\",\"Authoritative document-level summary from import.\""))
        assertTrue(csv.contains("2,\"Contract\",\"AI extracted Page 2 table\""))
        assertTrue(csv.contains("3,\"Contract\",\"\""))
    }

    @Test
    fun `unmapped manual OCR edit followed by page AI OCR preserves both edit and AI page update`() {
        val scannedPages = listOf(
            samplePage(index = 0, text = "Stale scan 1"),
            samplePage(index = 1, text = "Stale scan 2"),
            samplePage(index = 2, text = "Stale scan 3")
        )

        // User manually edits document OCR without --- Page N --- headers
        val manualSync = DocumentRepository.synchronizeOcrEdit(
            pages = scannedPages,
            editedText = "User curated invoice summary across pages."
        )
        assertEquals("User curated invoice summary across pages.", manualSync.combinedDocumentOcr)

        // Later user runs AI Pro OCR on Page 2 only
        val afterAi = DocumentRepository.mergePageOcrUpdate(
            currentDocumentOcr = manualSync.combinedDocumentOcr,
            pages = manualSync.updatedPages,
            targetPageId = "doc1_p2",
            newPageOcrText = "Line items total: \$1,250.00"
        )

        assertEquals("Stale scan 1", afterAi.updatedPages[0].extractedText)
        assertEquals("Line items total: \$1,250.00", afterAi.updatedPages[1].extractedText)
        assertEquals("Stale scan 3", afterAi.updatedPages[2].extractedText)

        assertTrue(afterAi.combinedDocumentOcr.contains("User curated invoice summary across pages."))
        assertTrue(afterAi.combinedDocumentOcr.contains("Line items total: \$1,250.00"))
        assertFalse(afterAi.combinedDocumentOcr.contains("Stale scan 1"))
        assertFalse(afterAi.combinedDocumentOcr.contains("Stale scan 2"))
        assertFalse(afterAi.combinedDocumentOcr.contains("Stale scan 3"))

        val csv = DocumentRepository.buildExportCsvText(
            DocumentWithPages(
                document = sampleDoc(ocrText = afterAi.combinedDocumentOcr),
                pages = afterAi.updatedPages
            )
        )
        assertTrue(csv.contains("1,\"Contract\",\"User curated invoice summary across pages.\""))
        assertTrue(csv.contains("2,\"Contract\",\"Line items total: \$1,250.00\""))
        assertTrue(csv.contains("3,\"Contract\",\"\""))
        assertFalse(csv.contains("Stale scan"))
    }

    @Test
    fun `empty OCR updates handle unmapped, synced, and single-page states intentionally`() {
        // 1. Imported multi-page doc: blank page update preserves imported document OCR and clears prior AI block if any
        val importedPages = listOf(
            samplePage(index = 0, text = ""),
            samplePage(index = 1, text = "Old AI P2")
        )
        val afterBlankOnUnmapped = DocumentRepository.mergePageOcrUpdate(
            currentDocumentOcr = "Imported contract body\n\n--- Page 2 (AI OCR) ---\nOld AI P2",
            pages = importedPages,
            targetPageId = "doc1_p2",
            newPageOcrText = "   "
        )
        assertEquals("", afterBlankOnUnmapped.updatedPages[1].extractedText)
        assertEquals("Imported contract body", afterBlankOnUnmapped.combinedDocumentOcr)

        // 2. Synced multi-page doc: blank page update removes only that page section cleanly
        val syncedPages = listOf(
            samplePage(index = 0, text = "Page 1 text"),
            samplePage(index = 1, text = "Page 2 text")
        )
        val afterBlankOnSynced = DocumentRepository.mergePageOcrUpdate(
            currentDocumentOcr = DocumentRepository.buildCombinedOcrText(syncedPages),
            pages = syncedPages,
            targetPageId = "doc1_p1",
            newPageOcrText = ""
        )
        assertEquals("", afterBlankOnSynced.updatedPages[0].extractedText)
        assertEquals("--- Page 2 ---\nPage 2 text", afterBlankOnSynced.combinedDocumentOcr)

        // Ensure CSV row 1 does NOT duplicate Page 2's combined header into Row 1
        val sparseCsv = DocumentRepository.buildExportCsvText(
            DocumentWithPages(
                document = sampleDoc(ocrText = afterBlankOnSynced.combinedDocumentOcr),
                pages = afterBlankOnSynced.updatedPages
            )
        )
        assertTrue(sparseCsv.contains("1,\"Contract\",\"\""))
        assertTrue(sparseCsv.contains("2,\"Contract\",\"Page 2 text\""))

        // 3. Unmapped single-page doc: blank update does not wipe unmapped doc OCR
        val unmappedSingle = listOf(samplePage(index = 0, text = ""))
        val preservedSingle = DocumentRepository.mergePageOcrUpdate(
            currentDocumentOcr = "Imported 1-page note",
            pages = unmappedSingle,
            targetPageId = "doc1_p1",
            newPageOcrText = ""
        )
        assertEquals("Imported 1-page note", preservedSingle.combinedDocumentOcr)
    }

    @Test
    fun `complete page-level OCR and single-page mergePageOcrUpdate remain strictly consistent`() {
        // Complete 3-page synced document
        val syncedPages = listOf(
            samplePage(index = 0, text = "Scan P1"),
            samplePage(index = 1, text = "Scan P2"),
            samplePage(index = 2, text = "Scan P3")
        )
        val updatedMulti = DocumentRepository.mergePageOcrUpdate(
            currentDocumentOcr = DocumentRepository.buildCombinedOcrText(syncedPages),
            pages = syncedPages,
            targetPageId = "doc1_p2",
            newPageOcrText = "AI Enhanced P2"
        )
        assertEquals(
            "--- Page 1 ---\nScan P1\n\n--- Page 2 ---\nAI Enhanced P2\n\n--- Page 3 ---\nScan P3",
            updatedMulti.combinedDocumentOcr
        )

        // Single-page document AI Pro OCR update
        val singlePage = listOf(samplePage(index = 0, text = "Offline single"))
        val updatedSingle = DocumentRepository.mergePageOcrUpdate(
            currentDocumentOcr = "Offline single",
            pages = singlePage,
            targetPageId = "doc1_p1",
            newPageOcrText = "AI cleaned single"
        )
        assertEquals("AI cleaned single", updatedSingle.updatedPages.first().extractedText)
        assertEquals("AI cleaned single", updatedSingle.combinedDocumentOcr)
    }
}
