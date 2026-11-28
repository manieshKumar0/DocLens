package com.example.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.example.cloud.CloudDocument
import com.example.data.local.DocType
import com.example.data.local.DocumentDao
import com.example.data.local.DocumentEntity
import com.example.data.local.DocumentPageEntity
import com.example.data.local.DocumentWithPages
import com.example.data.local.PageSignatureEntity
import com.example.data.local.ScanFilter
import com.example.data.local.SyncStatus
import com.example.engine.DocumentFormatEngine
import com.example.engine.DocumentQuad
import com.example.engine.ImageProcessingEngine
import com.example.engine.OcrEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

enum class DraftCropSource {
    FULL_FRAME,
    AUTO_DETECTED,
    MANUAL
}

data class BatchDraftPage(
    val id: String = UUID.randomUUID().toString(),
    val originalPath: String,
    val previewPath: String,
    val quad: DocumentQuad = DocumentQuad.FULL_FRAME,
    val cropSource: DraftCropSource = DraftCropSource.FULL_FRAME,
    val filter: ScanFilter = ScanFilter.MAGIC_COLOR,
    val rotationDegrees: Int = 0,
    val extractedText: String = ""
) {
    fun shouldApplyPerspectiveWarp(autoEdgeDetectionEnabled: Boolean): Boolean {
        if (quad.isFullFrame()) return false
        return when (cropSource) {
            DraftCropSource.MANUAL -> true
            DraftCropSource.AUTO_DETECTED -> autoEdgeDetectionEnabled
            DraftCropSource.FULL_FRAME -> false
        }
    }

    fun withManualQuad(newQuad: DocumentQuad): BatchDraftPage = copy(
        quad = newQuad,
        cropSource = DraftCropSource.MANUAL
    )

    fun withFilter(newFilter: ScanFilter): BatchDraftPage = copy(
        filter = newFilter
    )

    fun withRotationDelta(deltaDegrees: Int = 90): BatchDraftPage = copy(
        rotationDegrees = ((rotationDegrees + deltaDegrees) % 360 + 360) % 360
    )
}

enum class ExportFormat(
    val label: String,
    val subtitle: String,
    val mimeType: String,
    val extension: String
) {
    PDF("PDF Document (.pdf)", "Multi-page searchable-ready PDF", "application/pdf", "pdf"),
    DOCX("Word Document (.docx)", "OpenXML Word with text & summary", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "docx"),
    PPTX("PowerPoint (.pptx)", "OpenXML slides for PowerPoint & Slides", "application/vnd.openxmlformats-officedocument.presentationml.presentation", "pptx"),
    MARKDOWN("Markdown (.md)", "Structured Markdown for notes & docs", "text/markdown", "md"),
    TXT("Plain Text (.txt)", "Raw extracted OCR text offline", "text/plain", "txt"),
    CSV("CSV Table (.csv)", "Page-by-page text for Excel & Sheets", "text/csv", "csv"),
    JPG("JPEG Image (.jpg)", "High-quality compressed page image(s)", "image/jpeg", "jpg"),
    PNG("PNG Image (.png)", "Lossless high-resolution page image(s)", "image/png", "png")
}

class DocumentRepository(
    private val context: Context,
    private val dao: DocumentDao,
    val ocrEngine: OcrEngine = OcrEngine()
) {
    private val pageMutationMutex = Mutex()

    private val vaultDir: File
        get() = File(context.filesDir, "doclens_vault").apply { mkdirs() }

    fun observeAllDocuments(): Flow<List<DocumentWithPages>> = dao.observeAllDocumentsWithPages()

    fun observeDocument(documentId: String): Flow<DocumentWithPages?> =
        dao.observeDocumentWithPages(documentId)

    suspend fun getAllDocuments(): List<DocumentEntity> = withContext(Dispatchers.IO) {
        dao.getAllDocuments()
    }

    suspend fun createDraftPageFromFile(
        sourceFile: File,
        defaultFilter: ScanFilter,
        autoEdgeDetection: Boolean = true
    ): BatchDraftPage =
        withContext(Dispatchers.IO) {
            val pageId = UUID.randomUUID().toString().replace("-", "").take(16)
            val rawBmp = ImageProcessingEngine.decodeSampledBitmap(sourceFile.absolutePath, 1800)
                ?: throw IllegalStateException("Unable to decode captured image.")

            val origFile = File(vaultDir, "draft_orig_$pageId.jpg")
            ImageProcessingEngine.saveBitmapAsJpeg(rawBmp, origFile, 92)

            val detectedQuad = if (autoEdgeDetection) {
                ImageProcessingEngine.detectDocumentCorners(rawBmp)
            } else {
                DocumentQuad.FULL_FRAME
            }
            val hasValidAutoQuad = autoEdgeDetection &&
                detectedQuad.confidence > 0.30f &&
                !detectedQuad.isFullFrame()
            val initialQuad = if (hasValidAutoQuad) detectedQuad else DocumentQuad.FULL_FRAME
            val cropSource = if (hasValidAutoQuad) {
                DraftCropSource.AUTO_DETECTED
            } else {
                DraftCropSource.FULL_FRAME
            }

            val previewSource = if (hasValidAutoQuad) {
                ImageProcessingEngine.warpPerspective(rawBmp, initialQuad)
            } else {
                rawBmp
            }
            val processed = ImageProcessingEngine.applyDocumentFilter(previewSource, defaultFilter)
            val prevFile = File(vaultDir, "draft_prev_$pageId.jpg")
            ImageProcessingEngine.saveBitmapAsJpeg(processed, prevFile, 88)

            if (processed != previewSource) processed.recycle()
            if (previewSource != rawBmp) previewSource.recycle()
            rawBmp.recycle()

            BatchDraftPage(
                id = pageId,
                originalPath = origFile.absolutePath,
                previewPath = prevFile.absolutePath,
                quad = initialQuad,
                cropSource = cropSource,
                filter = defaultFilter
            )
        }

    suspend fun reprocessDraftPage(
        draft: BatchDraftPage,
        applyPerspectiveWarp: Boolean
    ): BatchDraftPage = withContext(Dispatchers.IO) {
        val rawBmp = ImageProcessingEngine.decodeSampledBitmap(draft.originalPath, 1800)
            ?: return@withContext draft
        val warped = if (applyPerspectiveWarp) {
            ImageProcessingEngine.warpPerspective(rawBmp, draft.quad)
        } else {
            rawBmp
        }
        val rotated = ImageProcessingEngine.rotateBitmap(warped, draft.rotationDegrees.toFloat())
        val filtered = ImageProcessingEngine.applyDocumentFilter(rotated, draft.filter)

        val prevFile = File(vaultDir, "draft_prev_${draft.id}_v${System.nanoTime()}.jpg")
        ImageProcessingEngine.saveBitmapAsJpeg(filtered, prevFile, 90)

        if (filtered != rotated) filtered.recycle()
        if (rotated != warped) rotated.recycle()
        if (warped != rawBmp) warped.recycle()
        rawBmp.recycle()

        val oldPreview = draft.previewPath
        if (oldPreview != draft.originalPath && oldPreview != prevFile.absolutePath) {
            File(oldPreview).delete()
        }

        draft.copy(previewPath = prevFile.absolutePath)
    }

    suspend fun saveBatchScanDocument(
        title: String,
        folderTag: String,
        drafts: List<BatchDraftPage>,
        autoEdgeDetection: Boolean = true,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): DocumentEntity = withContext(Dispatchers.IO) {
        val docId = "doc_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val docDir = File(vaultDir, docId).apply { mkdirs() }
        val pageEntities = mutableListOf<DocumentPageEntity>()
        val bitmapsForPdf = mutableListOf<Bitmap>()
        val combinedOcr = StringBuilder()

        drafts.forEachIndexed { idx, draft ->
            onProgress(idx + 1, drafts.size)
            val rawBmp = ImageProcessingEngine.decodeSampledBitmap(draft.originalPath, 1800)
            if (rawBmp != null) {
                val origDest = File(docDir, "orig_${idx + 1}.jpg")
                ImageProcessingEngine.saveBitmapAsJpeg(rawBmp, origDest, 92)

                val warped = if (draft.shouldApplyPerspectiveWarp(autoEdgeDetection)) {
                    ImageProcessingEngine.warpPerspective(rawBmp, draft.quad)
                } else {
                    rawBmp
                }
                val rotated = ImageProcessingEngine.rotateBitmap(warped, draft.rotationDegrees.toFloat())
                val filtered = ImageProcessingEngine.applyDocumentFilter(rotated, draft.filter)

                val pageDest = File(docDir, "page_${idx + 1}.jpg")
                ImageProcessingEngine.saveBitmapAsJpeg(filtered, pageDest, 92)

                val ocrResult = ocrEngine.extractTextOffline(filtered)
                if (ocrResult.fullText.isNotBlank()) {
                    if (drafts.size > 1) {
                        combinedOcr.append("--- Page ${idx + 1} ---\n")
                    }
                    combinedOcr.append(ocrResult.fullText).append("\n\n")
                }

                bitmapsForPdf.add(filtered)
                if (rotated != warped) rotated.recycle()
                if (warped != rawBmp) warped.recycle()
                rawBmp.recycle()

                pageEntities.add(
                    DocumentPageEntity(
                        id = "${docId}_p${idx + 1}",
                        documentId = docId,
                        pageIndex = idx,
                        imagePath = pageDest.absolutePath,
                        originalImagePath = origDest.absolutePath,
                        baseImagePath = pageDest.absolutePath,
                        filterMode = draft.filter.name,
                        extractedText = ocrResult.fullText,
                        rotationDegrees = draft.rotationDegrees
                    )
                )
            }
        }

        val pdfOut = File(docDir, "${title.replace(Regex("[^a-zA-Z0-9._-]"), "_")}.pdf")
        if (bitmapsForPdf.isNotEmpty()) {
            DocumentFormatEngine.exportBitmapsToPdf(bitmapsForPdf, pdfOut)
            bitmapsForPdf.forEach { it.recycle() }
        }

        val now = System.currentTimeMillis()
        val totalBytes = pdfOut.length().takeIf { it > 0L }
            ?: pageEntities.sumOf { File(it.imagePath).length() }

        val entity = DocumentEntity(
            id = docId,
            title = title.trim().ifBlank { "Scan ${pageEntities.size}p" },
            docType = DocType.SCAN.name,
            folderTag = folderTag.ifBlank { "Scans" },
            pageCount = pageEntities.size,
            ocrText = combinedOcr.toString().trim(),
            sourceFilePath = if (pdfOut.exists()) pdfOut.absolutePath else "",
            thumbnailPath = pageEntities.firstOrNull()?.imagePath.orEmpty(),
            byteSize = totalBytes,
            syncStatus = SyncStatus.PENDING_SYNC.name,
            createdAt = now,
            updatedAt = now
        )

        dao.insertDocument(entity)
        dao.insertPages(pageEntities)
        entity
    }

    suspend fun importExternalUris(
        uris: List<Uri>,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): List<DocumentEntity> = withContext(Dispatchers.IO) {
        val importedDocs = mutableListOf<DocumentEntity>()
        uris.forEachIndexed { uriIdx, uri ->
            onProgress(uriIdx + 1, uris.size)
            val imported = DocumentFormatEngine.importDocument(context, uri, ocrEngine)
            val docId = "doc_${UUID.randomUUID().toString().replace("-", "").take(16)}"
            val docDir = File(vaultDir, docId).apply { mkdirs() }

            val pageEntities = mutableListOf<DocumentPageEntity>()
            val ocrBuilder = StringBuilder(imported.extractedText)

            imported.pageBitmaps.forEachIndexed { pageIdx, bmp ->
                val pageFile = File(docDir, "page_${pageIdx + 1}.jpg")
                ImageProcessingEngine.saveBitmapAsJpeg(bmp, pageFile, 90)

                var pageText = ""
                if (imported.docType == DocType.PDF || imported.docType.isImageType()) {
                    val ocr = ocrEngine.extractTextOffline(bmp)
                    pageText = ocr.fullText
                    if (pageText.isNotBlank()) {
                        if (imported.pageBitmaps.size > 1) {
                            ocrBuilder.append("--- Page ${pageIdx + 1} ---\n")
                        }
                        ocrBuilder.append(pageText).append("\n\n")
                    }
                }

                pageEntities.add(
                    DocumentPageEntity(
                        id = "${docId}_p${pageIdx + 1}",
                        documentId = docId,
                        pageIndex = pageIdx,
                        imagePath = pageFile.absolutePath,
                        originalImagePath = pageFile.absolutePath,
                        baseImagePath = pageFile.absolutePath,
                        filterMode = ScanFilter.ORIGINAL.name,
                        extractedText = pageText
                    )
                )
            }

            // Also persist a PDF copy if images were imported
            val sourceOut = File(docDir, "document.${imported.docType.extension}")
            if (imported.docType == DocType.PDF || imported.docType.isImageType()) {
                if (imported.pageBitmaps.isNotEmpty()) {
                    DocumentFormatEngine.exportBitmapsToPdf(imported.pageBitmaps, File(docDir, "document.pdf"))
                }
            } else {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(sourceOut).use { output -> input.copyTo(output) }
                }
            }
            imported.pageBitmaps.forEach { it.recycle() }

            val now = System.currentTimeMillis()
            val entity = DocumentEntity(
                id = docId,
                title = imported.title.take(180),
                docType = imported.docType.name,
                folderTag = imported.docType.label,
                pageCount = pageEntities.size.coerceAtLeast(1),
                ocrText = ocrBuilder.toString().trim(),
                sourceFilePath = if (File(docDir, "document.pdf").exists()) {
                    File(docDir, "document.pdf").absolutePath
                } else {
                    sourceOut.absolutePath
                },
                thumbnailPath = pageEntities.firstOrNull()?.imagePath.orEmpty(),
                byteSize = imported.byteSize,
                syncStatus = SyncStatus.PENDING_SYNC.name,
                createdAt = now,
                updatedAt = now
            )
            dao.insertDocument(entity)
            dao.insertPages(pageEntities)
            importedDocs.add(entity)
        }
        importedDocs
    }

    suspend fun runOfflineOcrOnDocument(documentId: String): String = withContext(Dispatchers.IO) {
        val docWithPages = dao.getDocumentWithPages(documentId) ?: return@withContext ""
        val combined = StringBuilder()
        docWithPages.orderedPages.forEachIndexed { idx, page ->
            val bmp = ImageProcessingEngine.decodeSampledBitmap(page.imagePath, 1800)
            if (bmp != null) {
                val res = ocrEngine.extractTextOffline(bmp)
                bmp.recycle()
                dao.updatePage(page.copy(extractedText = res.fullText))
                if (res.fullText.isNotBlank()) {
                    if (docWithPages.orderedPages.size > 1) {
                        combined.append("--- Page ${idx + 1} ---\n")
                    }
                    combined.append(res.fullText).append("\n\n")
                }
            }
        }
        val finalText = combined.toString().trim()
        if (finalText.isNotBlank()) {
            dao.updateOcrText(
                documentId = documentId,
                ocrText = finalText,
                updatedAt = System.currentTimeMillis(),
                syncStatus = SyncStatus.PENDING_SYNC.name
            )
        }
        finalText
    }

    suspend fun updateOcrText(documentId: String, text: String) = withContext(Dispatchers.IO) {
        dao.updateOcrText(
            documentId = documentId,
            ocrText = text,
            updatedAt = System.currentTimeMillis(),
            syncStatus = SyncStatus.PENDING_SYNC.name
        )
    }

    suspend fun updateAiSummary(documentId: String, summary: String) = withContext(Dispatchers.IO) {
        dao.updateAiSummary(
            documentId = documentId,
            summary = summary,
            updatedAt = System.currentTimeMillis(),
            syncStatus = SyncStatus.PENDING_SYNC.name
        )
    }

    suspend fun renameDocument(documentId: String, newTitle: String) = withContext(Dispatchers.IO) {
        val existing = dao.getDocumentWithPages(documentId)?.document ?: return@withContext
        val clean = newTitle.trim().ifBlank { return@withContext }.take(180)
        dao.updateDocument(
            existing.copy(
                title = clean,
                updatedAt = System.currentTimeMillis(),
                syncStatus = SyncStatus.PENDING_SYNC.name
            )
        )
    }

    suspend fun rotatePage(pageId: String, deltaRotation: Int = 90) = withContext(Dispatchers.IO) {
        pageMutationMutex.withLock {
            val latestPage = dao.getPageById(pageId) ?: return@withLock
            val oldBase = latestPage.resolvedBaseImagePath()
            val currentBmp = ImageProcessingEngine.decodeSampledBitmap(oldBase, 1800)
                ?: ImageProcessingEngine.decodeSampledBitmap(latestPage.originalImagePath, 1800)
                ?: return@withLock
            val oldW = currentBmp.width.toFloat().coerceAtLeast(1f)
            val oldH = currentBmp.height.toFloat().coerceAtLeast(1f)
            val rotated = ImageProcessingEngine.rotateBitmap(currentBmp, deltaRotation.toFloat())
            val docDir = File(vaultDir, latestPage.documentId).apply { mkdirs() }
            val newBaseFile = File(docDir, "base_${latestPage.pageIndex + 1}_v${System.nanoTime()}.jpg")
            ImageProcessingEngine.saveBitmapAsJpeg(rotated, newBaseFile, 94)
            if (rotated != currentBmp) rotated.recycle()
            currentBmp.recycle()

            val steps = (((deltaRotation / 90) % 4) + 4) % 4
            if (steps != 0) {
                val sigs = dao.getSignaturesForPage(latestPage.id)
                sigs.forEach { sig ->
                    var cx = sig.centerX
                    var cy = sig.centerY
                    var wf = sig.widthFraction
                    var hf = sig.heightFraction
                    var rot = sig.rotationDegrees
                    var stepW = oldW
                    var stepH = oldH
                    repeat(steps) {
                        val nextCx = 1f - cy
                        val nextCy = cx
                        val nextWf = (wf * stepW) / stepH
                        val nextHf = (hf * stepH) / stepW
                        cx = nextCx
                        cy = nextCy
                        wf = nextWf
                        hf = nextHf
                        rot = ((rot + 90f) % 360f + 360f) % 360f
                        val tmp = stepW
                        stepW = stepH
                        stepH = tmp
                    }
                    dao.updateSignature(
                        sig.copy(
                            centerX = cx,
                            centerY = cy,
                            widthFraction = wf,
                            heightFraction = hf,
                            rotationDegrees = rot
                        )
                    )
                }
            }

            val newRot = ((latestPage.rotationDegrees + deltaRotation) % 360 + 360) % 360
            val updatedPage = latestPage.copy(
                baseImagePath = newBaseFile.absolutePath,
                rotationDegrees = newRot
            )
            dao.updatePage(updatedPage)
            if (oldBase != latestPage.originalImagePath && oldBase != latestPage.imagePath && oldBase != newBaseFile.absolutePath) {
                File(oldBase).delete()
            }
            recompositePageWithSignatures(updatedPage)
            rebuildPdfFromPages(latestPage.documentId)
        }
    }

    suspend fun updatePageVisuals(
        page: DocumentPageEntity,
        newFilter: ScanFilter,
        deltaRotation: Int
    ) = withContext(Dispatchers.IO) {
        pageMutationMutex.withLock {
            val latestPage = dao.getPageById(page.id) ?: page
            val oldBase = latestPage.resolvedBaseImagePath()
            val raw = ImageProcessingEngine.decodeSampledBitmap(latestPage.originalImagePath, 1800)
                ?: ImageProcessingEngine.decodeSampledBitmap(oldBase, 1800)
                ?: return@withLock
            val newRot = ((latestPage.rotationDegrees + deltaRotation) % 360 + 360) % 360
            val rotated = ImageProcessingEngine.rotateBitmap(raw, newRot.toFloat())
            val filtered = ImageProcessingEngine.applyDocumentFilter(rotated, newFilter)

            val docDir = File(vaultDir, latestPage.documentId).apply { mkdirs() }
            val newBaseFile = File(docDir, "base_${latestPage.pageIndex + 1}_v${System.nanoTime()}.jpg")
            ImageProcessingEngine.saveBitmapAsJpeg(filtered, newBaseFile, 92)
            if (filtered != rotated) filtered.recycle()
            if (rotated != raw) rotated.recycle()
            raw.recycle()

            val updatedPage = latestPage.copy(
                baseImagePath = newBaseFile.absolutePath,
                filterMode = newFilter.name,
                rotationDegrees = newRot
            )
            dao.updatePage(updatedPage)
            if (oldBase != latestPage.originalImagePath && oldBase != latestPage.imagePath && oldBase != newBaseFile.absolutePath) {
                File(oldBase).delete()
            }
            recompositePageWithSignatures(updatedPage)
            rebuildPdfFromPages(latestPage.documentId)
        }
    }

    suspend fun saveOrUpdateSignature(
        pageId: String,
        existingSignatureId: String?,
        signatureBitmap: Bitmap?,
        normX: Float,
        normY: Float,
        widthFraction: Float,
        heightFraction: Float,
        rotationDegrees: Float
    ) = withContext(Dispatchers.IO) {
        pageMutationMutex.withLock {
            val latestPage = dao.getPageById(pageId)
            if (latestPage == null) {
                signatureBitmap?.recycle()
                return@withLock
            }
            val docDir = File(vaultDir, latestPage.documentId).apply { mkdirs() }
            val basePath = latestPage.resolvedBaseImagePath()
            val normalizedPage = if (latestPage.baseImagePath.isBlank()) {
                latestPage.copy(baseImagePath = basePath).also { dao.updatePage(it) }
            } else {
                latestPage
            }

            val existingSig = existingSignatureId?.let { dao.getSignatureById(it) }
            if (existingSig != null) {
                dao.updateSignature(
                    existingSig.copy(
                        centerX = normX,
                        centerY = normY,
                        widthFraction = widthFraction,
                        heightFraction = heightFraction,
                        rotationDegrees = rotationDegrees
                    )
                )
                signatureBitmap?.recycle()
            } else if (signatureBitmap != null) {
                val sigId = "sig_${UUID.randomUUID().toString().replace("-", "").take(12)}"
                val sigFile = File(docDir, "$sigId.png")
                FileOutputStream(sigFile).use { fos ->
                    signatureBitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
                }
                signatureBitmap.recycle()
                dao.insertSignature(
                    PageSignatureEntity(
                        id = sigId,
                        pageId = normalizedPage.id,
                        documentId = normalizedPage.documentId,
                        signatureImagePath = sigFile.absolutePath,
                        centerX = normX,
                        centerY = normY,
                        widthFraction = widthFraction,
                        heightFraction = heightFraction,
                        rotationDegrees = rotationDegrees
                    )
                )
            }

            recompositePageWithSignatures(normalizedPage)
            rebuildPdfFromPages(normalizedPage.documentId)
        }
    }

    suspend fun deletePageSignature(signatureId: String) = withContext(Dispatchers.IO) {
        pageMutationMutex.withLock {
            val sig = dao.getSignatureById(signatureId) ?: return@withLock
            dao.deleteSignatureById(signatureId)
            File(sig.signatureImagePath).delete()
            val latestPage = dao.getPageById(sig.pageId) ?: return@withLock
            recompositePageWithSignatures(latestPage)
            rebuildPdfFromPages(latestPage.documentId)
        }
    }

    private suspend fun recompositePageWithSignatures(page: DocumentPageEntity) {
        val signatures = dao.getSignaturesForPage(page.id)
        val basePath = page.resolvedBaseImagePath()
        val oldImagePath = page.imagePath

        if (signatures.isEmpty()) {
            if (oldImagePath != basePath) {
                dao.updatePage(page.copy(imagePath = basePath, baseImagePath = basePath))
                if (oldImagePath != page.originalImagePath) {
                    File(oldImagePath).delete()
                }
            }
            return
        }

        val baseBmp = ImageProcessingEngine.decodeSampledBitmap(basePath, 1800) ?: return
        var composite = baseBmp.copy(Bitmap.Config.ARGB_8888, true)
        baseBmp.recycle()

        for (sig in signatures) {
            val sigBmp = BitmapFactory.decodeFile(sig.signatureImagePath) ?: continue
            val next = ImageProcessingEngine.stampSignatureOnBitmap(
                pageBitmap = composite,
                signatureBitmap = sigBmp,
                normalizedCenterX = sig.centerX,
                normalizedCenterY = sig.centerY,
                widthFraction = sig.widthFraction,
                heightFraction = sig.heightFraction,
                rotationDegrees = sig.rotationDegrees
            )
            sigBmp.recycle()
            composite.recycle()
            composite = next
        }

        val docDir = File(vaultDir, page.documentId).apply { mkdirs() }
        val newPageFile = File(docDir, "page_${page.pageIndex + 1}_v${System.nanoTime()}.jpg")
        ImageProcessingEngine.saveBitmapAsJpeg(composite, newPageFile, 94)
        composite.recycle()

        dao.updatePage(page.copy(imagePath = newPageFile.absolutePath, baseImagePath = basePath))
        if (oldImagePath != page.originalImagePath && oldImagePath != basePath && oldImagePath != newPageFile.absolutePath) {
            File(oldImagePath).delete()
        }
    }

    private suspend fun rebuildPdfFromPages(documentId: String) {
        val docWithPages = dao.getDocumentWithPages(documentId) ?: return
        val docDir = File(vaultDir, documentId).apply { mkdirs() }
        val ordered = docWithPages.orderedPages
        val bitmaps = ordered.mapNotNull {
            ImageProcessingEngine.decodeSampledBitmap(it.imagePath, 1600)
        }
        val updatedThumb = ordered.firstOrNull()?.imagePath ?: docWithPages.document.thumbnailPath
        if (bitmaps.isNotEmpty()) {
            val pdfFile = File(docDir, "document.pdf")
            DocumentFormatEngine.exportBitmapsToPdf(bitmaps, pdfFile)
            bitmaps.forEach { it.recycle() }
            dao.updateDocument(
                docWithPages.document.copy(
                    sourceFilePath = pdfFile.absolutePath,
                    thumbnailPath = updatedThumb,
                    byteSize = pdfFile.length(),
                    updatedAt = System.currentTimeMillis(),
                    syncStatus = SyncStatus.PENDING_SYNC.name
                )
            )
        }
    }

    suspend fun exportDocumentFiles(documentId: String, format: ExportFormat): List<File> =
        withContext(Dispatchers.IO) {
            val docWithPages = dao.getDocumentWithPages(documentId) ?: return@withContext emptyList()
            val safeName = docWithPages.document.title.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .ifBlank { "DocLens_Export" }
            val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }

            when (format) {
                ExportFormat.PDF -> {
                    val outFile = File(exportDir, "$safeName.pdf")
                    val bitmaps = docWithPages.orderedPages.mapNotNull {
                        ImageProcessingEngine.decodeSampledBitmap(it.imagePath, 1600)
                    }
                    if (bitmaps.isNotEmpty()) {
                        DocumentFormatEngine.exportBitmapsToPdf(bitmaps, outFile)
                        bitmaps.forEach { it.recycle() }
                    } else {
                        val fallbackPages = DocumentFormatEngine.renderTextToPreviewPages(
                            docWithPages.document.title,
                            "EXPORTED PDF",
                            docWithPages.document.ocrText
                        )
                        DocumentFormatEngine.exportBitmapsToPdf(fallbackPages, outFile)
                        fallbackPages.forEach { it.recycle() }
                    }
                    listOf(outFile)
                }
                ExportFormat.DOCX -> {
                    val outFile = File(exportDir, "$safeName.docx")
                    val text = buildExportBodyText(docWithPages.document)
                    DocumentFormatEngine.exportTextToDocx(docWithPages.document.title, text, outFile)
                    listOf(outFile)
                }
                ExportFormat.PPTX -> {
                    val outFile = File(exportDir, "$safeName.pptx")
                    val bitmaps = docWithPages.orderedPages.mapNotNull {
                        ImageProcessingEngine.decodeSampledBitmap(it.imagePath, 1600)
                    }
                    DocumentFormatEngine.exportToPptx(
                        title = docWithPages.document.title,
                        pageBitmaps = bitmaps,
                        fallbackText = buildExportBodyText(docWithPages.document),
                        outFile = outFile
                    )
                    bitmaps.forEach { it.recycle() }
                    listOf(outFile)
                }
                ExportFormat.TXT, ExportFormat.MARKDOWN -> {
                    val outFile = File(exportDir, "$safeName.${format.extension}")
                    outFile.writeText(buildExportBodyText(docWithPages.document), Charsets.UTF_8)
                    listOf(outFile)
                }
                ExportFormat.CSV -> {
                    val outFile = File(exportDir, "$safeName.csv")
                    outFile.writeText(buildExportCsv(docWithPages), Charsets.UTF_8)
                    listOf(outFile)
                }
                ExportFormat.JPG, ExportFormat.PNG -> {
                    val compressFormat = if (format == ExportFormat.JPG) {
                        Bitmap.CompressFormat.JPEG
                    } else {
                        Bitmap.CompressFormat.PNG
                    }
                    val quality = if (format == ExportFormat.JPG) 94 else 100
                    val ordered = docWithPages.orderedPages
                    val outputFiles = mutableListOf<File>()
                    if (ordered.isNotEmpty()) {
                        ordered.forEachIndexed { idx, page ->
                            val bmp = ImageProcessingEngine.decodeSampledBitmap(page.imagePath, 2000)
                            if (bmp != null) {
                                val suffix = if (ordered.size == 1) "" else "_page_${idx + 1}"
                                val imgOut = File(exportDir, "$safeName$suffix.${format.extension}")
                                FileOutputStream(imgOut).use { fos ->
                                    bmp.compress(compressFormat, quality, fos)
                                }
                                bmp.recycle()
                                outputFiles.add(imgOut)
                            }
                        }
                    } else {
                        val rendered = DocumentFormatEngine.renderTextToPreviewPages(
                            docWithPages.document.title,
                            docWithPages.document.resolvedDocType().label.uppercase(),
                            docWithPages.document.ocrText
                        )
                        rendered.forEachIndexed { idx, bmp ->
                            val suffix = if (rendered.size == 1) "" else "_page_${idx + 1}"
                            val imgOut = File(exportDir, "$safeName$suffix.${format.extension}")
                            FileOutputStream(imgOut).use { fos ->
                                bmp.compress(compressFormat, quality, fos)
                            }
                            bmp.recycle()
                            outputFiles.add(imgOut)
                        }
                    }
                    outputFiles
                }
            }
        }

    suspend fun exportDocumentFile(documentId: String, format: ExportFormat): File? =
        exportDocumentFiles(documentId, format).firstOrNull()

    suspend fun exportToDeviceDownloads(
        documentId: String,
        format: ExportFormat
    ): com.example.engine.DeviceSaveResult = withContext(Dispatchers.IO) {
        val files = exportDocumentFiles(documentId, format)
        if (files.isEmpty()) return@withContext com.example.engine.DeviceSaveResult(0, "")
        DocumentFormatEngine.saveFilesToDeviceDownloads(context, files, format.mimeType)
    }

    suspend fun writeExportToUri(
        documentId: String,
        format: ExportFormat,
        targetUri: Uri,
        markDriveSynced: Boolean = true
    ): Boolean = withContext(Dispatchers.IO) {
        val file = exportDocumentFile(documentId, format) ?: return@withContext false
        context.contentResolver.openOutputStream(targetUri)?.use { out ->
            file.inputStream().use { input -> input.copyTo(out) }
        } ?: return@withContext false

        if (markDriveSynced) {
            dao.updateDriveSynced(documentId, true, System.currentTimeMillis())
            dao.updateSyncStatus(documentId, SyncStatus.PENDING_SYNC.name)
        }
        true
    }

    private fun buildExportCsv(docWithPages: DocumentWithPages): String {
        fun csvCell(value: String): String {
            val escaped = value.replace("\"", "\"\"")
            return "\"$escaped\""
        }
        val sb = StringBuilder()
        sb.append("Page,Title,Extracted Text\n")
        val doc = docWithPages.document
        val pages = docWithPages.orderedPages
        if (pages.isEmpty()) {
            sb.append("1,${csvCell(doc.title)},${csvCell(doc.ocrText)}\n")
        } else {
            pages.forEachIndexed { idx, page ->
                val text = page.extractedText.ifBlank {
                    if (idx == 0) doc.ocrText else ""
                }
                sb.append("${idx + 1},${csvCell(doc.title)},${csvCell(text)}\n")
            }
        }
        return sb.toString()
    }

    private fun buildExportBodyText(doc: DocumentEntity): String {
        val sb = StringBuilder()
        if (doc.aiSummary.isNotBlank()) {
            sb.append("## Summary\n").append(doc.aiSummary).append("\n\n")
        }
        if (doc.ocrText.isNotBlank()) {
            sb.append("## Extracted Content\n").append(doc.ocrText)
        } else {
            sb.append("Document: ").append(doc.title)
        }
        return sb.toString()
    }

    suspend fun deleteDocument(documentId: String) = withContext(Dispatchers.IO) {
        dao.deleteDocumentById(documentId)
        File(vaultDir, documentId).deleteRecursively()
    }

    suspend fun markSynced(documentId: String) = withContext(Dispatchers.IO) {
        dao.updateSyncStatus(documentId, SyncStatus.SYNCED.name)
    }

    suspend fun importCloudRecordToLocal(cloudDoc: CloudDocument) = withContext(Dispatchers.IO) {
        val existing = dao.getDocumentWithPages(cloudDoc.localId)
        if (existing != null) return@withContext

        val docId = cloudDoc.localId.ifBlank { cloudDoc.id }
        val docDir = File(vaultDir, docId).apply { mkdirs() }
        val previewPages = DocumentFormatEngine.renderTextToPreviewPages(
            title = cloudDoc.title,
            badge = "CLOUD SYNCED ${cloudDoc.docType}",
            text = cloudDoc.ocrText.ifBlank { cloudDoc.aiSummary.ifBlank { "Synced from cloud." } }
        )
        val pageEntities = previewPages.mapIndexed { idx, bmp ->
            val file = File(docDir, "page_${idx + 1}.jpg")
            ImageProcessingEngine.saveBitmapAsJpeg(bmp, file, 88)
            bmp.recycle()
            DocumentPageEntity(
                id = "${docId}_p${idx + 1}",
                documentId = docId,
                pageIndex = idx,
                imagePath = file.absolutePath,
                originalImagePath = file.absolutePath,
                filterMode = ScanFilter.ORIGINAL.name,
                extractedText = if (idx == 0) cloudDoc.ocrText else ""
            )
        }
        val now = System.currentTimeMillis()
        val entity = DocumentEntity(
            id = docId,
            title = cloudDoc.title,
            docType = cloudDoc.docType,
            folderTag = cloudDoc.tags.firstOrNull() ?: "Cloud",
            pageCount = cloudDoc.pageCount.toInt().coerceAtLeast(pageEntities.size),
            ocrText = cloudDoc.ocrText,
            aiSummary = cloudDoc.aiSummary,
            thumbnailPath = pageEntities.firstOrNull()?.imagePath.orEmpty(),
            byteSize = cloudDoc.byteSize,
            driveSynced = cloudDoc.driveSynced,
            syncStatus = SyncStatus.SYNCED.name,
            createdAt = cloudDoc.createdAt?.toDate()?.time ?: now,
            updatedAt = cloudDoc.updatedAt?.toDate()?.time ?: now
        )
        dao.insertDocument(entity)
        dao.insertPages(pageEntities)
    }
}
