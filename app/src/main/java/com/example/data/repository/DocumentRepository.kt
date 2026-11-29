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

enum class CaptureSource(
    val isPreCropped: Boolean,
    val isPreEnhanced: Boolean
) {
    CUSTOM_CAMERA(isPreCropped = false, isPreEnhanced = false),
    GALLERY_IMPORT(isPreCropped = false, isPreEnhanced = false),
    GOOGLE_MLKIT_SCANNER(isPreCropped = true, isPreEnhanced = true)
}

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
    val extractedText: String = "",
    val captureSource: CaptureSource = CaptureSource.CUSTOM_CAMERA
) {
    val isPreCropped: Boolean
        get() = captureSource.isPreCropped

    val isPreEnhanced: Boolean
        get() = captureSource.isPreEnhanced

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

data class IngestionPolicy(
    val runAutoEdgeDetection: Boolean,
    val initialFilter: ScanFilter
)

data class OcrRerunOutcome(
    val ocrText: String,
    val overwritten: Boolean,
    val skippedDueToProtection: Boolean
)

data class OcrEditSyncResult(
    val updatedPages: List<DocumentPageEntity>,
    val combinedDocumentOcr: String
)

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
        autoEdgeDetection: Boolean = true,
        captureSource: CaptureSource = CaptureSource.CUSTOM_CAMERA
    ): BatchDraftPage =
        withContext(Dispatchers.IO) {
            val pageId = UUID.randomUUID().toString().replace("-", "").take(16)
            val ext = detectImageExtension(sourceFile)
            val preferPng = ext == "png"
            val origFile = File(vaultDir, "draft_orig_$pageId.$ext")
            val prevFile = File(vaultDir, "draft_prev_$pageId.jpg")
            val exifOrientation = ImageProcessingEngine.readExifOrientation(sourceFile.absolutePath)
            val policy = resolveIngestionPolicy(
                captureSource = captureSource,
                preferredFilter = defaultFilter,
                autoEdgeDetection = autoEdgeDetection
            )
            val needsInitialPreviewGeneration = policy.runAutoEdgeDetection || policy.initialFilter != ScanFilter.ORIGINAL

            var previewWorkBmp: Bitmap? = null
            var previewSource: Bitmap? = null
            var processed: Bitmap? = null
            try {
                if (!needsInitialPreviewGeneration) {
                    if (ImageProcessingEngine.shouldCopySourceWithoutReencoding(exifOrientation)) {
                        copyFileSafely(sourceFile, origFile)
                    } else {
                        val decoded = ImageProcessingEngine.decodeSampledBitmap(
                            path = sourceFile.absolutePath,
                            maxDimension = 4096,
                            normalizeExif = false
                        ) ?: throw IllegalStateException("Unable to decode captured image.")
                        val upright = try {
                            ImageProcessingEngine.applyExifOrientation(decoded, exifOrientation)
                        } catch (e: Exception) {
                            decoded.recycle()
                            throw e
                        }
                        if (upright !== decoded) decoded.recycle()
                        try {
                            ImageProcessingEngine.saveBitmap(
                                bitmap = upright,
                                file = origFile,
                                preferPng = preferPng,
                                quality = 95
                            )
                        } finally {
                            if (!upright.isRecycled) upright.recycle()
                        }
                    }

                    return@withContext BatchDraftPage(
                        id = pageId,
                        originalPath = origFile.absolutePath,
                        previewPath = origFile.absolutePath,
                        quad = DocumentQuad.FULL_FRAME,
                        cropSource = DraftCropSource.FULL_FRAME,
                        filter = policy.initialFilter,
                        captureSource = captureSource
                    )
                }

                val workBmp: Bitmap = if (ImageProcessingEngine.shouldCopySourceWithoutReencoding(exifOrientation)) {
                    copyFileSafely(sourceFile, origFile)
                    val preview = ImageProcessingEngine.decodeSampledBitmap(
                        path = origFile.absolutePath,
                        maxDimension = 1400,
                        normalizeExif = false
                    ) ?: throw IllegalStateException("Unable to decode captured image.")
                    previewWorkBmp = preview
                    preview
                } else {
                    val decoded = ImageProcessingEngine.decodeSampledBitmap(
                        path = sourceFile.absolutePath,
                        maxDimension = 4096,
                        normalizeExif = false
                    ) ?: throw IllegalStateException("Unable to decode captured image.")
                    val upright = try {
                        ImageProcessingEngine.applyExifOrientation(decoded, exifOrientation)
                    } catch (e: Exception) {
                        decoded.recycle()
                        throw e
                    }
                    if (upright !== decoded) decoded.recycle()
                    try {
                        ImageProcessingEngine.saveBitmap(
                            bitmap = upright,
                            file = origFile,
                            preferPng = preferPng,
                            quality = 95
                        )
                        val preview = if (maxOf(upright.width, upright.height) <= 1400) {
                            upright
                        } else {
                            upright.recycle()
                            ImageProcessingEngine.decodeSampledBitmap(
                                path = origFile.absolutePath,
                                maxDimension = 1400,
                                normalizeExif = false
                            ) ?: throw IllegalStateException("Unable to prepare image preview.")
                        }
                        previewWorkBmp = preview
                        preview
                    } catch (e: Exception) {
                        if (!upright.isRecycled) upright.recycle()
                        throw e
                    }
                }
                val detectedQuad = if (policy.runAutoEdgeDetection) {
                    ImageProcessingEngine.detectDocumentCorners(workBmp)
                } else {
                    DocumentQuad.FULL_FRAME
                }
                val hasValidAutoQuad = policy.runAutoEdgeDetection &&
                    detectedQuad.confidence > 0.30f &&
                    !detectedQuad.isFullFrame()
                val initialQuad = if (hasValidAutoQuad) detectedQuad else DocumentQuad.FULL_FRAME
                val cropSource = if (hasValidAutoQuad) {
                    DraftCropSource.AUTO_DETECTED
                } else {
                    DraftCropSource.FULL_FRAME
                }

                previewSource = if (hasValidAutoQuad) {
                    ImageProcessingEngine.warpPerspective(workBmp, initialQuad)
                } else {
                    workBmp
                }
                processed = ImageProcessingEngine.applyDocumentFilter(previewSource, policy.initialFilter)
                ImageProcessingEngine.saveBitmapAsJpeg(processed, prevFile, 88)

                BatchDraftPage(
                    id = pageId,
                    originalPath = origFile.absolutePath,
                    previewPath = prevFile.absolutePath,
                    quad = initialQuad,
                    cropSource = cropSource,
                    filter = policy.initialFilter,
                    captureSource = captureSource
                )
            } catch (e: Exception) {
                origFile.delete()
                prevFile.delete()
                throw e
            } finally {
                if (processed != null && processed !== previewSource) processed.recycle()
                if (previewSource != null && previewSource !== previewWorkBmp) previewSource.recycle()
                previewWorkBmp?.recycle()
            }
        }

    suspend fun reprocessDraftPage(
        draft: BatchDraftPage,
        applyPerspectiveWarp: Boolean
    ): BatchDraftPage = withContext(Dispatchers.IO) {
        if (!needsPixelReprocessing(applyPerspectiveWarp, draft.rotationDegrees, draft.filter)) {
            val oldPreview = draft.previewPath
            if (oldPreview != draft.originalPath) {
                File(oldPreview).takeIf { isDraftTempFileName(it.name) }?.delete()
            }
            return@withContext draft.copy(previewPath = draft.originalPath)
        }

        val rawBmp = ImageProcessingEngine.decodeSampledBitmap(
            path = draft.originalPath,
            maxDimension = 1400,
            normalizeExif = true
        ) ?: return@withContext draft

        val prevFile = File(vaultDir, "draft_prev_${draft.id}_v${System.nanoTime()}.jpg")
        var warped: Bitmap? = null
        var rotated: Bitmap? = null
        var filtered: Bitmap? = null
        try {
            warped = if (applyPerspectiveWarp) {
                ImageProcessingEngine.warpPerspective(rawBmp, draft.quad)
            } else {
                rawBmp
            }
            rotated = ImageProcessingEngine.rotateBitmap(warped, draft.rotationDegrees.toFloat())
            filtered = ImageProcessingEngine.applyDocumentFilter(rotated, draft.filter)
            ImageProcessingEngine.saveBitmapAsJpeg(filtered, prevFile, 90)
        } catch (e: Exception) {
            prevFile.delete()
            throw e
        } finally {
            if (filtered != null && filtered !== rotated) filtered.recycle()
            if (rotated != null && rotated !== warped) rotated.recycle()
            if (warped != null && warped !== rawBmp) warped.recycle()
            rawBmp.recycle()
        }

        val oldPreview = draft.previewPath
        if (oldPreview != draft.originalPath && oldPreview != prevFile.absolutePath) {
            File(oldPreview).takeIf { isDraftTempFileName(it.name) }?.delete()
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
        val pageImagePaths = mutableListOf<String>()

        try {
            drafts.forEachIndexed { idx, draft ->
                onProgress(idx + 1, drafts.size)
                val origSource = File(draft.originalPath)
                if (!origSource.exists()) return@forEachIndexed

                val origExt = detectImageExtension(origSource)
                val origDest = File(docDir, "orig_${idx + 1}.$origExt")
                copyFileSafely(origSource, origDest)

                val applyWarp = draft.shouldApplyPerspectiveWarp(autoEdgeDetection)
                val needsTransform = needsPixelReprocessing(
                    applyPerspectiveWarp = applyWarp,
                    rotationDegrees = draft.rotationDegrees,
                    filter = draft.filter
                )
                val preservePng = origExt == "png" && draft.filter == ScanFilter.ORIGINAL
                val pageExt = if (preservePng) "png" else "jpg"
                val pageDest = File(docDir, "page_${idx + 1}.$pageExt")

                val pageOcrText: String
                if (!needsTransform) {
                    copyFileSafely(origDest, pageDest)
                    val ocrBmp = ImageProcessingEngine.decodeSampledBitmap(
                        path = pageDest.absolutePath,
                        maxDimension = 2200,
                        normalizeExif = true
                    )
                    pageOcrText = if (ocrBmp != null) {
                        try {
                            ocrEngine.extractTextOffline(ocrBmp).fullText
                        } finally {
                            ocrBmp.recycle()
                        }
                    } else {
                        ""
                    }
                } else {
                    val rawBmp = ImageProcessingEngine.decodeSampledBitmap(
                        path = origDest.absolutePath,
                        maxDimension = 3000,
                        normalizeExif = true
                    ) ?: return@forEachIndexed

                    var warped: Bitmap? = null
                    var rotated: Bitmap? = null
                    var filtered: Bitmap? = null
                    pageOcrText = try {
                        warped = if (applyWarp) {
                            ImageProcessingEngine.warpPerspective(rawBmp, draft.quad)
                        } else {
                            rawBmp
                        }
                        rotated = ImageProcessingEngine.rotateBitmap(warped, draft.rotationDegrees.toFloat())
                        filtered = ImageProcessingEngine.applyDocumentFilter(rotated, draft.filter)
                        ImageProcessingEngine.saveBitmap(
                            bitmap = filtered,
                            file = pageDest,
                            preferPng = preservePng,
                            quality = 95
                        )
                        ocrEngine.extractTextOffline(filtered).fullText
                    } finally {
                        if (filtered != null && filtered !== rotated) filtered.recycle()
                        if (rotated != null && rotated !== warped) rotated.recycle()
                        if (warped != null && warped !== rawBmp) warped.recycle()
                        rawBmp.recycle()
                    }
                }

                pageImagePaths.add(pageDest.absolutePath)
                pageEntities.add(
                    DocumentPageEntity(
                        id = "${docId}_p${idx + 1}",
                        documentId = docId,
                        pageIndex = idx,
                        imagePath = pageDest.absolutePath,
                        originalImagePath = origDest.absolutePath,
                        baseImagePath = pageDest.absolutePath,
                        filterMode = draft.filter.name,
                        extractedText = pageOcrText.trim(),
                        rotationDegrees = draft.rotationDegrees
                    )
                )
            }

            val pdfOut = File(docDir, "${title.replace(Regex("[^a-zA-Z0-9._-]"), "_")}.pdf")
            if (pageImagePaths.isNotEmpty()) {
                DocumentFormatEngine.exportImagePathsToPdf(pageImagePaths, pdfOut, maxDimension = 2400)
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
                ocrText = buildCombinedOcrText(pageEntities),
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
        } catch (e: Exception) {
            docDir.deleteRecursively()
            throw e
        }
    }

    suspend fun importExternalUris(
        uris: List<Uri>,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): List<DocumentEntity> = withContext(Dispatchers.IO) {
        val importedDocs = mutableListOf<DocumentEntity>()
        uris.forEachIndexed { uriIdx, uri ->
            onProgress(uriIdx + 1, uris.size)
            val fileName = DocumentFormatEngine.resolveDisplayName(context, uri)
            val mime = context.contentResolver.getType(uri)
            val docType = DocumentFormatEngine.detectDocType(fileName, mime)
            val cleanTitle = fileName.substringBeforeLast('.').ifBlank { fileName }

            val docId = "doc_${UUID.randomUUID().toString().replace("-", "").take(16)}"
            val docDir = File(vaultDir, docId).apply { mkdirs() }
            val pageEntities = mutableListOf<DocumentPageEntity>()

            try {
                when {
                    docType == DocType.PDF -> {
                        val pdfDest = File(docDir, "document.pdf")
                        val byteSize = context.contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(pdfDest).use { output -> input.copyTo(output) }
                        } ?: 0L

                        val pageCount = DocumentFormatEngine.renderPdfPagesSequentially(pdfDest, maxPages = 25) { pageIdx, bmp ->
                            val pageFile = File(docDir, "page_${pageIdx + 1}.jpg")
                            ImageProcessingEngine.saveBitmapAsJpeg(bmp, pageFile, 92)
                            val pageText = ocrEngine.extractTextOffline(bmp).fullText.trim()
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

                        val now = System.currentTimeMillis()
                        val entity = DocumentEntity(
                            id = docId,
                            title = cleanTitle.take(180),
                            docType = DocType.PDF.name,
                            folderTag = DocType.PDF.label,
                            pageCount = pageCount.coerceAtLeast(1),
                            ocrText = buildCombinedOcrText(pageEntities),
                            sourceFilePath = pdfDest.absolutePath,
                            thumbnailPath = pageEntities.firstOrNull()?.imagePath.orEmpty(),
                            byteSize = byteSize.takeIf { it > 0L } ?: pdfDest.length(),
                            syncStatus = SyncStatus.PENDING_SYNC.name,
                            createdAt = now,
                            updatedAt = now
                        )
                        dao.insertDocument(entity)
                        dao.insertPages(pageEntities)
                        importedDocs.add(entity)
                    }

                    docType.isImageType() -> {
                        val tempImg = File(
                            context.cacheDir,
                            "import_img_${System.currentTimeMillis()}_${fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")}"
                        )
                        val byteSize = try {
                            val copiedBytes = context.contentResolver.openInputStream(uri)?.use { input ->
                                FileOutputStream(tempImg).use { output -> input.copyTo(output) }
                            } ?: 0L

                            val ext = detectImageExtension(tempImg)
                            val pageFile = File(docDir, "page_1.$ext")
                            val exifOrientation = ImageProcessingEngine.readExifOrientation(tempImg.absolutePath)
                            if (ImageProcessingEngine.shouldCopySourceWithoutReencoding(exifOrientation)) {
                                copyFileSafely(tempImg, pageFile)
                            } else {
                                val decoded = ImageProcessingEngine.decodeSampledBitmap(
                                    path = tempImg.absolutePath,
                                    maxDimension = 4096,
                                    normalizeExif = false
                                )
                                if (decoded != null) {
                                    val oriented = ImageProcessingEngine.applyExifOrientation(decoded, exifOrientation)
                                    if (oriented !== decoded) decoded.recycle()
                                    try {
                                        ImageProcessingEngine.saveBitmap(
                                            bitmap = oriented,
                                            file = pageFile,
                                            preferPng = (ext == "png"),
                                            quality = 95
                                        )
                                    } finally {
                                        oriented.recycle()
                                    }
                                }
                            }
                            copiedBytes
                        } finally {
                            tempImg.delete()
                        }

                        val ext = detectImageExtension(File(docDir, "page_1.${if (File(docDir, "page_1.png").exists()) "png" else "jpg"}"))
                        val pageFile = File(docDir, "page_1.$ext")
                        var pageText = ""
                        if (pageFile.exists()) {
                            val ocrBmp = ImageProcessingEngine.decodeSampledBitmap(
                                path = pageFile.absolutePath,
                                maxDimension = 2200,
                                normalizeExif = true
                            )
                            if (ocrBmp != null) {
                                try {
                                    pageText = ocrEngine.extractTextOffline(ocrBmp).fullText
                                } finally {
                                    ocrBmp.recycle()
                                }
                            }
                            pageEntities.add(
                                DocumentPageEntity(
                                    id = "${docId}_p1",
                                    documentId = docId,
                                    pageIndex = 0,
                                    imagePath = pageFile.absolutePath,
                                    originalImagePath = pageFile.absolutePath,
                                    baseImagePath = pageFile.absolutePath,
                                    filterMode = ScanFilter.ORIGINAL.name,
                                    extractedText = pageText
                                )
                            )
                            DocumentFormatEngine.exportImagePathsToPdf(
                                listOf(pageFile.absolutePath),
                                File(docDir, "document.pdf"),
                                maxDimension = 2400
                            )
                        }

                        val pdfFile = File(docDir, "document.pdf")
                        val now = System.currentTimeMillis()
                        val entity = DocumentEntity(
                            id = docId,
                            title = cleanTitle.take(180),
                            docType = docType.name,
                            folderTag = docType.label,
                            pageCount = pageEntities.size.coerceAtLeast(1),
                            ocrText = pageText.trim(),
                            sourceFilePath = if (pdfFile.exists()) pdfFile.absolutePath else pageFile.absolutePath,
                            thumbnailPath = pageEntities.firstOrNull()?.imagePath.orEmpty(),
                            byteSize = byteSize,
                            syncStatus = SyncStatus.PENDING_SYNC.name,
                            createdAt = now,
                            updatedAt = now
                        )
                        dao.insertDocument(entity)
                        dao.insertPages(pageEntities)
                        importedDocs.add(entity)
                    }

                    else -> {
                        val imported = DocumentFormatEngine.importDocument(context, uri, ocrEngine)
                        try {
                            imported.pageBitmaps.forEachIndexed { pageIdx, bmp ->
                                val pageFile = File(docDir, "page_${pageIdx + 1}.jpg")
                                ImageProcessingEngine.saveBitmapAsJpeg(bmp, pageFile, 90)
                                pageEntities.add(
                                    DocumentPageEntity(
                                        id = "${docId}_p${pageIdx + 1}",
                                        documentId = docId,
                                        pageIndex = pageIdx,
                                        imagePath = pageFile.absolutePath,
                                        originalImagePath = pageFile.absolutePath,
                                        baseImagePath = pageFile.absolutePath,
                                        filterMode = ScanFilter.ORIGINAL.name,
                                        extractedText = ""
                                    )
                                )
                            }
                        } finally {
                            imported.pageBitmaps.forEach { it.recycle() }
                        }

                        val sourceOut = File(docDir, "document.${imported.docType.extension}")
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(sourceOut).use { output -> input.copyTo(output) }
                        }

                        val now = System.currentTimeMillis()
                        val entity = DocumentEntity(
                            id = docId,
                            title = imported.title.take(180),
                            docType = imported.docType.name,
                            folderTag = imported.docType.label,
                            pageCount = pageEntities.size.coerceAtLeast(1),
                            ocrText = imported.extractedText.trim(),
                            sourceFilePath = sourceOut.absolutePath,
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
                }
            } catch (e: Exception) {
                docDir.deleteRecursively()
                throw e
            }
        }
        importedDocs
    }

    suspend fun runOfflineOcrOnDocument(
        documentId: String,
        overwriteExisting: Boolean = false
    ): OcrRerunOutcome = withContext(Dispatchers.IO) {
        pageMutationMutex.withLock {
            val docWithPages = dao.getDocumentWithPages(documentId)
                ?: return@withLock OcrRerunOutcome("", overwritten = false, skippedDueToProtection = false)
            if (!overwriteExisting && hasProtectedOcrContent(docWithPages)) {
                return@withLock OcrRerunOutcome(
                    ocrText = docWithPages.document.ocrText,
                    overwritten = false,
                    skippedDueToProtection = true
                )
            }
            val ordered = docWithPages.orderedPages
            val updatedPages = mutableListOf<DocumentPageEntity>()
            ordered.forEach { page ->
                val bmp = ImageProcessingEngine.decodeSampledBitmap(page.imagePath, 2200)
                if (bmp != null) {
                    val res = try {
                        ocrEngine.extractTextOffline(bmp)
                    } finally {
                        bmp.recycle()
                    }
                    updatedPages.add(page.copy(extractedText = res.fullText.trim()))
                } else {
                    updatedPages.add(page)
                }
            }
            val finalText = buildCombinedOcrText(updatedPages)
            if (finalText.isNotBlank()) {
                updatedPages.forEach { updated ->
                    dao.updatePage(updated)
                }
                dao.updateOcrText(
                    documentId = documentId,
                    ocrText = finalText,
                    updatedAt = System.currentTimeMillis(),
                    syncStatus = SyncStatus.PENDING_SYNC.name
                )
                OcrRerunOutcome(
                    ocrText = finalText,
                    overwritten = true,
                    skippedDueToProtection = false
                )
            } else {
                OcrRerunOutcome(
                    ocrText = "",
                    overwritten = false,
                    skippedDueToProtection = false
                )
            }
        }
    }

    suspend fun updatePageOcrAndRebuildDocument(
        documentId: String,
        pageId: String,
        pageOcrText: String
    ): String = withContext(Dispatchers.IO) {
        pageMutationMutex.withLock {
            val docWithPages = dao.getDocumentWithPages(documentId) ?: return@withLock ""
            val ordered = docWithPages.orderedPages
            if (ordered.none { it.id == pageId }) {
                return@withLock docWithPages.document.ocrText
            }
            val syncResult = mergePageOcrUpdate(
                currentDocumentOcr = docWithPages.document.ocrText,
                pages = ordered,
                targetPageId = pageId,
                newPageOcrText = pageOcrText
            )
            syncResult.updatedPages.forEach { updatedPage ->
                val existing = ordered.firstOrNull { it.id == updatedPage.id }
                if (existing != updatedPage) {
                    dao.updatePage(updatedPage)
                }
            }
            if (syncResult.combinedDocumentOcr != docWithPages.document.ocrText) {
                dao.updateOcrText(
                    documentId = documentId,
                    ocrText = syncResult.combinedDocumentOcr,
                    updatedAt = System.currentTimeMillis(),
                    syncStatus = SyncStatus.PENDING_SYNC.name
                )
            }
            syncResult.combinedDocumentOcr
        }
    }

    suspend fun updateOcrText(documentId: String, text: String) = withContext(Dispatchers.IO) {
        pageMutationMutex.withLock {
            val docWithPages = dao.getDocumentWithPages(documentId)
            if (docWithPages == null) {
                dao.updateOcrText(
                    documentId = documentId,
                    ocrText = text.trim(),
                    updatedAt = System.currentTimeMillis(),
                    syncStatus = SyncStatus.PENDING_SYNC.name
                )
                return@withLock
            }
            val ordered = docWithPages.orderedPages
            val syncResult = synchronizeOcrEdit(ordered, text)
            syncResult.updatedPages.forEach { updatedPage ->
                val existing = ordered.firstOrNull { it.id == updatedPage.id }
                if (existing != updatedPage) {
                    dao.updatePage(updatedPage)
                }
            }
            dao.updateOcrText(
                documentId = documentId,
                ocrText = syncResult.combinedDocumentOcr,
                updatedAt = System.currentTimeMillis(),
                syncStatus = SyncStatus.PENDING_SYNC.name
            )
        }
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
            val currentBmp = ImageProcessingEngine.decodeSampledBitmap(oldBase, 2400)
                ?: ImageProcessingEngine.decodeSampledBitmap(latestPage.originalImagePath, 2400)
                ?: return@withLock
            val oldW = currentBmp.width.toFloat().coerceAtLeast(1f)
            val oldH = currentBmp.height.toFloat().coerceAtLeast(1f)
            val docDir = File(vaultDir, latestPage.documentId).apply { mkdirs() }
            val newBaseFile = File(docDir, "base_${latestPage.pageIndex + 1}_v${System.nanoTime()}.jpg")
            var rotated: Bitmap? = null
            try {
                rotated = ImageProcessingEngine.rotateBitmap(currentBmp, deltaRotation.toFloat())
                ImageProcessingEngine.saveBitmapAsJpeg(rotated, newBaseFile, 95)
            } catch (e: Exception) {
                newBaseFile.delete()
                throw e
            } finally {
                if (rotated != null && rotated !== currentBmp) rotated.recycle()
                currentBmp.recycle()
            }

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
            val raw = ImageProcessingEngine.decodeSampledBitmap(latestPage.originalImagePath, 2400)
                ?: ImageProcessingEngine.decodeSampledBitmap(oldBase, 2400)
                ?: return@withLock
            val newRot = ((latestPage.rotationDegrees + deltaRotation) % 360 + 360) % 360
            val docDir = File(vaultDir, latestPage.documentId).apply { mkdirs() }
            val newBaseFile = File(docDir, "base_${latestPage.pageIndex + 1}_v${System.nanoTime()}.jpg")
            var rotated: Bitmap? = null
            var filtered: Bitmap? = null
            try {
                rotated = ImageProcessingEngine.rotateBitmap(raw, newRot.toFloat())
                filtered = ImageProcessingEngine.applyDocumentFilter(rotated, newFilter)
                ImageProcessingEngine.saveBitmapAsJpeg(filtered, newBaseFile, 95)
            } catch (e: Exception) {
                newBaseFile.delete()
                throw e
            } finally {
                if (filtered != null && filtered !== rotated) filtered.recycle()
                if (rotated != null && rotated !== raw) rotated.recycle()
                raw.recycle()
            }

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
        val imagePaths = ordered.map { it.imagePath }
        val updatedThumb = ordered.firstOrNull()?.imagePath ?: docWithPages.document.thumbnailPath
        if (imagePaths.isNotEmpty()) {
            val pdfFile = File(docDir, "document.pdf")
            val written = DocumentFormatEngine.exportImagePathsToPdf(imagePaths, pdfFile, maxDimension = 2200)
            if (written > 0) {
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
                    val pagePaths = docWithPages.orderedPages.map { it.imagePath }
                    val written = DocumentFormatEngine.exportImagePathsToPdf(pagePaths, outFile, maxDimension = 2400)
                    if (written == 0) {
                        val fallbackPages = DocumentFormatEngine.renderTextToPreviewPages(
                            docWithPages.document.title,
                            "EXPORTED PDF",
                            docWithPages.document.ocrText
                        )
                        try {
                            DocumentFormatEngine.exportBitmapsToPdf(fallbackPages, outFile)
                        } finally {
                            fallbackPages.forEach { it.recycle() }
                        }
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
                    DocumentFormatEngine.exportImagePathsToPptx(
                        title = docWithPages.document.title,
                        imagePaths = docWithPages.orderedPages.map { it.imagePath },
                        fallbackText = buildExportBodyText(docWithPages.document),
                        outFile = outFile,
                        maxDimension = 2000
                    )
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
                    val quality = if (format == ExportFormat.JPG) 95 else 100
                    val ordered = docWithPages.orderedPages
                    val outputFiles = mutableListOf<File>()
                    if (ordered.isNotEmpty()) {
                        ordered.forEachIndexed { idx, page ->
                            val suffix = if (ordered.size == 1) "" else "_page_${idx + 1}"
                            val imgOut = File(exportDir, "$safeName$suffix.${format.extension}")
                            val sourceFile = File(page.imagePath)
                            val sourceExt = detectImageExtension(sourceFile)
                            val exif = ImageProcessingEngine.readExifOrientation(sourceFile.absolutePath)
                            val sameFormat = (format == ExportFormat.JPG && sourceExt == "jpg") ||
                                (format == ExportFormat.PNG && sourceExt == "png")
                            if (sameFormat && ImageProcessingEngine.shouldCopySourceWithoutReencoding(exif) && sourceFile.exists()) {
                                copyFileSafely(sourceFile, imgOut)
                                outputFiles.add(imgOut)
                            } else {
                                val bmp = ImageProcessingEngine.decodeSampledBitmap(page.imagePath, 3000)
                                if (bmp != null) {
                                    try {
                                        FileOutputStream(imgOut).use { fos ->
                                            bmp.compress(compressFormat, quality, fos)
                                        }
                                        outputFiles.add(imgOut)
                                    } finally {
                                        bmp.recycle()
                                    }
                                }
                            }
                        }
                    } else {
                        val rendered = DocumentFormatEngine.renderTextToPreviewPages(
                            docWithPages.document.title,
                            docWithPages.document.resolvedDocType().label.uppercase(),
                            docWithPages.document.ocrText
                        )
                        try {
                            rendered.forEachIndexed { idx, bmp ->
                                val suffix = if (rendered.size == 1) "" else "_page_${idx + 1}"
                                val imgOut = File(exportDir, "$safeName$suffix.${format.extension}")
                                FileOutputStream(imgOut).use { fos ->
                                    bmp.compress(compressFormat, quality, fos)
                                }
                                outputFiles.add(imgOut)
                            }
                        } finally {
                            rendered.forEach { it.recycle() }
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
        try {
            DocumentFormatEngine.saveFilesToDeviceDownloads(context, files, format.mimeType)
        } finally {
            files.forEach { it.delete() }
        }
    }

    suspend fun writeExportToUri(
        documentId: String,
        format: ExportFormat,
        targetUri: Uri,
        markDriveSynced: Boolean = true
    ): Boolean = withContext(Dispatchers.IO) {
        val file = exportDocumentFile(documentId, format) ?: return@withContext false
        try {
            context.contentResolver.openOutputStream(targetUri)?.use { out ->
                file.inputStream().use { input -> input.copyTo(out) }
            } ?: return@withContext false

            if (markDriveSynced) {
                dao.updateDriveSynced(documentId, true, System.currentTimeMillis())
                dao.updateSyncStatus(documentId, SyncStatus.PENDING_SYNC.name)
            }
            true
        } finally {
            file.delete()
        }
    }

    private fun buildExportCsv(docWithPages: DocumentWithPages): String =
        buildExportCsvText(docWithPages)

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

    fun cleanupDraftFiles(
        drafts: Collection<BatchDraftPage>,
        protectedPaths: Set<String> = emptySet()
    ): Int = cleanupDraftFilesInternal(drafts, protectedPaths)

    fun cleanupOrphanedDraftFiles(activePaths: Set<String> = emptySet()): Int =
        cleanupOrphanedDraftFilesInternal(vaultDir, activePaths)

    companion object {
        private val PAGE_HEADER_REGEX = Regex("""^---\s*Page\s+(\d+)\s*---\s*$""", RegexOption.MULTILINE)
        private val AI_PAGE_HEADER_REGEX = Regex("""^---\s*Page\s+(\d+)\s+\(AI OCR\)\s*---\s*$""", RegexOption.MULTILINE)

        private fun normalizeLineEndings(text: String): String = text.replace("\r\n", "\n").trim()

        fun resolveIngestionPolicy(
            captureSource: CaptureSource,
            preferredFilter: ScanFilter,
            autoEdgeDetection: Boolean
        ): IngestionPolicy = IngestionPolicy(
            runAutoEdgeDetection = if (captureSource.isPreCropped) false else autoEdgeDetection,
            initialFilter = if (captureSource.isPreEnhanced) ScanFilter.ORIGINAL else preferredFilter
        )

        fun hasProtectedOcrContent(docWithPages: DocumentWithPages): Boolean =
            hasProtectedOcrContent(
                documentOcrText = docWithPages.document.ocrText,
                aiSummary = docWithPages.document.aiSummary,
                pageTexts = docWithPages.pages.map { it.extractedText }
            )

        fun hasProtectedOcrContent(
            documentOcrText: String,
            aiSummary: String = "",
            pageTexts: List<String> = emptyList()
        ): Boolean =
            documentOcrText.isNotBlank() ||
                aiSummary.isNotBlank() ||
                pageTexts.any { it.isNotBlank() }

        fun buildCombinedOcrText(pages: List<DocumentPageEntity>): String {
            if (pages.isEmpty()) return ""
            val ordered = pages.sortedBy { it.pageIndex }
            if (ordered.size == 1) {
                return ordered.first().extractedText.trim()
            }
            val sb = StringBuilder()
            ordered.forEachIndexed { idx, page ->
                val pageText = page.extractedText.trim()
                if (pageText.isNotBlank()) {
                    if (sb.isNotEmpty()) sb.append("\n\n")
                    sb.append("--- Page ${idx + 1} ---\n").append(pageText)
                }
            }
            return sb.toString().trim()
        }

        fun parsePageOcrSections(text: String, pageCount: Int): Map<Int, String>? {
            if (pageCount <= 1) return null
            val matches = PAGE_HEADER_REGEX.findAll(text).toList()
            if (matches.isEmpty()) return null
            val preamble = text.substring(0, matches.first().range.first)
            if (preamble.isNotBlank()) return null

            val sections = linkedMapOf<Int, String>()
            for (i in matches.indices) {
                val match = matches[i]
                val pageNum = match.groupValues[1].toIntOrNull() ?: return null
                if (pageNum < 1 || pageNum > pageCount) return null
                val pageIdx = pageNum - 1
                if (sections.containsKey(pageIdx)) return null
                val contentStart = match.range.last + 1
                val contentEnd = if (i + 1 < matches.size) matches[i + 1].range.first else text.length
                val body = text.substring(contentStart, contentEnd).trim()
                sections[pageIdx] = body
            }
            return sections
        }

        fun synchronizeOcrEdit(
            pages: List<DocumentPageEntity>,
            editedText: String
        ): OcrEditSyncResult {
            val ordered = pages.sortedBy { it.pageIndex }
            val trimmed = editedText.trim()
            if (ordered.isEmpty()) {
                return OcrEditSyncResult(emptyList(), trimmed)
            }
            if (ordered.size == 1) {
                val updated = listOf(ordered.first().copy(extractedText = trimmed))
                return OcrEditSyncResult(updated, trimmed)
            }
            if (trimmed.isEmpty()) {
                val cleared = ordered.map { it.copy(extractedText = "") }
                return OcrEditSyncResult(cleared, "")
            }
            val parsed = parsePageOcrSections(editedText, ordered.size)
            if (parsed != null) {
                val updated = ordered.mapIndexed { idx, page ->
                    page.copy(extractedText = parsed[idx].orEmpty())
                }
                return OcrEditSyncResult(updated, buildCombinedOcrText(updated))
            }
            // UI only edited document-wide text without page markers; do not fabricate per-page splits
            return OcrEditSyncResult(ordered, trimmed)
        }

        fun extractAiPageSections(text: String, pageCount: Int): Pair<String, Map<Int, String>> {
            val trimmed = text.trim()
            if (trimmed.isEmpty() || pageCount <= 0) return trimmed to emptyMap()
            val matches = AI_PAGE_HEADER_REGEX.findAll(trimmed).toList()
            if (matches.isEmpty()) return trimmed to emptyMap()

            val baseText = trimmed.substring(0, matches.first().range.first).trim()
            val sections = sortedMapOf<Int, String>()
            for (i in matches.indices) {
                val match = matches[i]
                val pageNum = match.groupValues[1].toIntOrNull()
                if (pageNum == null || pageNum < 1 || pageNum > pageCount) {
                    return trimmed to emptyMap()
                }
                val contentStart = match.range.last + 1
                val contentEnd = if (i + 1 < matches.size) matches[i + 1].range.first else trimmed.length
                val body = trimmed.substring(contentStart, contentEnd).trim()
                if (body.isNotEmpty()) {
                    sections[pageNum] = body
                }
            }
            return baseText to sections
        }

        fun mergePageOcrUpdate(
            currentDocumentOcr: String,
            pages: List<DocumentPageEntity>,
            targetPageId: String,
            newPageOcrText: String
        ): OcrEditSyncResult {
            val ordered = pages.sortedBy { it.pageIndex }
            val targetIdx = ordered.indexOfFirst { it.id == targetPageId }
            val priorDocOcr = currentDocumentOcr.trim()
            if (targetIdx == -1) {
                return OcrEditSyncResult(ordered, priorDocOcr)
            }

            val cleanedPageText = newPageOcrText.trim()
            if (ordered.size == 1) {
                if (cleanedPageText.isEmpty() && priorDocOcr.isNotBlank() && ordered.first().extractedText.isBlank()) {
                    return OcrEditSyncResult(ordered, priorDocOcr)
                }
                val updated = listOf(ordered.first().copy(extractedText = cleanedPageText))
                return OcrEditSyncResult(updated, cleanedPageText)
            }

            val priorCombined = buildCombinedOcrText(ordered)
            val isPageDataReliable = priorDocOcr.isEmpty() ||
                normalizeLineEndings(priorDocOcr) == normalizeLineEndings(priorCombined)

            val updatedOrdered = ordered.mapIndexed { idx, page ->
                if (idx == targetIdx) page.copy(extractedText = cleanedPageText) else page
            }

            if (isPageDataReliable) {
                return OcrEditSyncResult(updatedOrdered, buildCombinedOcrText(updatedOrdered))
            }

            val (baseText, existingAiSections) = extractAiPageSections(priorDocOcr, ordered.size)
            val updatedAiSections = sortedMapOf<Int, String>().apply {
                putAll(existingAiSections)
                val targetPageNumber = targetIdx + 1
                if (cleanedPageText.isNotEmpty()) {
                    put(targetPageNumber, cleanedPageText)
                } else {
                    remove(targetPageNumber)
                }
            }

            val mergedDocOcr = buildString {
                if (baseText.isNotBlank()) {
                    append(baseText)
                }
                updatedAiSections.forEach { (pageNum, body) ->
                    if (body.isNotBlank()) {
                        if (isNotEmpty()) append("\n\n")
                        append("--- Page ").append(pageNum).append(" (AI OCR) ---\n").append(body)
                    }
                }
            }.trim()

            return OcrEditSyncResult(updatedOrdered, mergedDocOcr)
        }

        fun buildExportCsvText(docWithPages: DocumentWithPages): String {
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
                return sb.toString()
            }
            val combinedFromPages = buildCombinedOcrText(pages)
            val docOcrTrimmed = doc.ocrText.trim()
            val hasDocumentLevelOverride = normalizeLineEndings(docOcrTrimmed) != normalizeLineEndings(combinedFromPages) &&
                (docOcrTrimmed.isNotEmpty() || pages.any { it.extractedText.isNotBlank() })

            if (hasDocumentLevelOverride) {
                val (baseText, aiSections) = extractAiPageSections(docOcrTrimmed, pages.size)
                pages.forEachIndexed { idx, _ ->
                    val pageAi = aiSections[idx + 1].orEmpty()
                    val text = when {
                        idx == 0 && baseText.isNotBlank() && pageAi.isNotBlank() -> "$baseText\n\n$pageAi"
                        idx == 0 && baseText.isNotBlank() -> baseText
                        else -> pageAi
                    }
                    sb.append("${idx + 1},${csvCell(doc.title)},${csvCell(text)}\n")
                }
            } else {
                pages.forEachIndexed { idx, page ->
                    val text = if (pages.size == 1) {
                        page.extractedText.ifBlank { docOcrTrimmed }
                    } else {
                        page.extractedText
                    }
                    sb.append("${idx + 1},${csvCell(doc.title)},${csvCell(text)}\n")
                }
            }
            return sb.toString()
        }

        fun isDraftTempFileName(name: String): Boolean =
            name.startsWith("draft_orig_") || name.startsWith("draft_prev_")

        fun needsPixelReprocessing(
            applyPerspectiveWarp: Boolean,
            rotationDegrees: Int,
            filter: ScanFilter
        ): Boolean {
            val normalizedRot = ((rotationDegrees % 360) + 360) % 360
            return applyPerspectiveWarp || normalizedRot != 0 || filter != ScanFilter.ORIGINAL
        }

        fun detectImageExtension(file: File): String {
            if (file.name.lowercase().endsWith(".png")) return "png"
            if (file.exists() && file.length() >= 4L) {
                val isPngHeader = runCatching {
                    file.inputStream().use { stream ->
                        val header = ByteArray(4)
                        stream.read(header) == 4 &&
                            header[0] == 0x89.toByte() &&
                            header[1] == 0x50.toByte() &&
                            header[2] == 0x4E.toByte() &&
                            header[3] == 0x47.toByte()
                    }
                }.getOrDefault(false)
                if (isPngHeader) return "png"
            }
            return "jpg"
        }

        fun copyFileSafely(source: File, dest: File) {
            if (source.absolutePath == dest.absolutePath) return
            dest.parentFile?.mkdirs()
            source.inputStream().use { input ->
                FileOutputStream(dest).use { output ->
                    input.copyTo(output)
                }
            }
        }

        fun cleanupDraftFilesInternal(
            drafts: Collection<BatchDraftPage>,
            protectedPaths: Set<String> = emptySet()
        ): Int {
            var deleted = 0
            drafts.forEach { draft ->
                listOf(draft.originalPath, draft.previewPath)
                    .distinct()
                    .filter { it.isNotBlank() && it !in protectedPaths }
                    .forEach { path ->
                        val file = File(path)
                        if (file.exists() && file.isFile && isDraftTempFileName(file.name) && file.delete()) {
                            deleted++
                        }
                    }
            }
            return deleted
        }

        fun cleanupOrphanedDraftFilesInternal(
            vaultDir: File,
            activePaths: Set<String> = emptySet()
        ): Int {
            if (!vaultDir.exists() || !vaultDir.isDirectory) return 0
            var deleted = 0
            vaultDir.listFiles()?.forEach { file ->
                if (file.isFile && isDraftTempFileName(file.name) && file.absolutePath !in activePaths) {
                    if (file.delete()) deleted++
                }
            }
            return deleted
        }
    }
}
