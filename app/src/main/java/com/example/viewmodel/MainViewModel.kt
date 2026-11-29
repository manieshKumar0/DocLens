package com.example.viewmodel

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.cloud.AiOcrExtraction
import com.example.cloud.AiOcrRepository
import com.example.data.local.DocType
import com.example.data.local.DocumentPageEntity
import com.example.data.local.DocumentWithPages
import com.example.data.local.ScanFilter
import com.example.data.local.SettingsPreferences
import com.example.data.local.UserPreferences
import com.example.data.repository.BatchDraftPage
import com.example.data.repository.CaptureSource
import com.example.data.repository.DocumentRepository
import com.example.data.repository.ExportFormat
import com.example.engine.DocumentFormatEngine
import com.example.engine.DocumentQuad
import com.example.engine.ImageProcessingEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

sealed interface AiUiState {
    data object Idle : AiUiState
    data object Loading : AiUiState
    data class Success(val result: String, val structured: AiOcrExtraction? = null) : AiUiState
    data class Error(val message: String) : AiUiState
}

data class BatchProgress(
    val isRunning: Boolean = false,
    val current: Int = 0,
    val total: Int = 0,
    val label: String = ""
)

data class OcrLabState(
    val isProcessing: Boolean = false,
    val previewPath: String = "",
    val extractedText: String = "",
    val wordCount: Int = 0,
    val lineCount: Int = 0,
    val sourceTitle: String = "Quick OCR Extract",
    val error: String? = null
)

class MainViewModel(
    private val repository: DocumentRepository,
    private val preferences: SettingsPreferences,
    private val aiRepository: AiOcrRepository = AiOcrRepository()
) : ViewModel() {

    val userPreferences: StateFlow<UserPreferences> = preferences.preferencesFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = UserPreferences()
        )

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedTypeFilter = MutableStateFlow<DocType?>(null)
    val selectedTypeFilter: StateFlow<DocType?> = _selectedTypeFilter.asStateFlow()

    val filteredDocuments: StateFlow<List<DocumentWithPages>> = combine(
        repository.observeAllDocuments(),
        _searchQuery,
        _selectedTypeFilter
    ) { docs, query, typeFilter ->
        docs.filter { item ->
            val docType = item.document.resolvedDocType()
            val matchesType = when (typeFilter) {
                null -> true
                DocType.PDF -> docType == DocType.PDF || docType == DocType.SCAN
                DocType.IMAGE -> docType.isImageType()
                else -> docType == typeFilter
            }
            val q = query.trim()
            val matchesQuery = q.isEmpty() ||
                item.document.title.contains(q, ignoreCase = true) ||
                item.document.ocrText.contains(q, ignoreCase = true) ||
                item.document.folderTag.contains(q, ignoreCase = true)
            matchesType && matchesQuery
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = emptyList()
    )

    val allDocumentsCount: StateFlow<Int> = repository.observeAllDocuments()
        .combine(MutableStateFlow(Unit)) { docs, _ -> docs.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), 0)

    private val _batchQueue = MutableStateFlow<List<BatchDraftPage>>(emptyList())
    val batchQueue: StateFlow<List<BatchDraftPage>> = _batchQueue.asStateFlow()

    private val _batchProgress = MutableStateFlow(BatchProgress())
    val batchProgress: StateFlow<BatchProgress> = _batchProgress.asStateFlow()

    private val _aiState = MutableStateFlow<AiUiState>(AiUiState.Idle)
    val aiState: StateFlow<AiUiState> = _aiState.asStateFlow()

    private val _ocrLabState = MutableStateFlow(OcrLabState())
    val ocrLabState: StateFlow<OcrLabState> = _ocrLabState.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val draftReprocessMutex = Mutex()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            repository.cleanupOrphanedDraftFiles(emptySet())
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setTypeFilter(type: DocType?) {
        _selectedTypeFilter.value = type
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    fun showStatus(message: String) {
        _statusBanner.value = message
    }

    fun observeDocument(docId: String) = repository.observeDocument(docId)

    fun setDarkMode(enabled: Boolean) {
        viewModelScope.launch { preferences.setDarkMode(enabled) }
    }

    fun setAutoEdgeDetection(enabled: Boolean) {
        viewModelScope.launch { preferences.setAutoEdgeDetection(enabled) }
    }

    fun addCapturedFileToBatch(file: File) {
        viewModelScope.launch {
            try {
                val prefs = userPreferences.value
                val draft = repository.createDraftPageFromFile(
                    sourceFile = file,
                    defaultFilter = prefs.defaultFilter,
                    autoEdgeDetection = prefs.autoEdgeDetection,
                    captureSource = CaptureSource.CUSTOM_CAMERA
                )
                _batchQueue.update { it + draft }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _statusBanner.value = e.localizedMessage ?: "Failed to add page to batch."
            } finally {
                withContext(Dispatchers.IO) {
                    file.delete()
                }
            }
        }
    }

    fun addImageUrisToBatch(
        context: android.content.Context,
        uris: List<Uri>,
        captureSource: CaptureSource = CaptureSource.GALLERY_IMPORT
    ) {
        viewModelScope.launch {
            val initialLabel = if (captureSource == CaptureSource.GOOGLE_MLKIT_SCANNER) {
                "Importing scanned pages..."
            } else {
                "Detecting document edges..."
            }
            _batchProgress.value = BatchProgress(true, 0, uris.size, initialLabel)
            try {
                val prefs = userPreferences.value
                uris.forEachIndexed { idx, uri ->
                    _batchProgress.value = BatchProgress(true, idx + 1, uris.size, "Preparing page ${idx + 1}...")
                    val mime = withContext(Dispatchers.IO) {
                        context.contentResolver.getType(uri)
                    }
                    val ext = if (mime.equals("image/png", ignoreCase = true)) "png" else "jpg"
                    val temp = File(context.cacheDir, "batch_pick_${System.currentTimeMillis()}_$idx.$ext")
                    try {
                        withContext(Dispatchers.IO) {
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                temp.outputStream().use { output -> input.copyTo(output) }
                            }
                        }
                        if (temp.exists() && temp.length() > 0) {
                            val draft = repository.createDraftPageFromFile(
                                sourceFile = temp,
                                defaultFilter = prefs.defaultFilter,
                                autoEdgeDetection = prefs.autoEdgeDetection,
                                captureSource = captureSource
                            )
                            _batchQueue.update { it + draft }
                        }
                    } finally {
                        withContext(Dispatchers.IO) {
                            temp.delete()
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _statusBanner.value = e.localizedMessage ?: "Failed to import images."
            } finally {
                _batchProgress.value = BatchProgress()
            }
        }
    }

    fun updateDraftQuad(pageId: String, newQuad: DocumentQuad) {
        _batchQueue.update { list ->
            list.map { if (it.id == pageId) it.withManualQuad(newQuad) else it }
        }
        reprocessDraftPreview(pageId)
    }

    fun updateDraftFilter(pageId: String, filter: ScanFilter) {
        _batchQueue.update { list ->
            list.map { if (it.id == pageId) it.withFilter(filter) else it }
        }
        reprocessDraftPreview(pageId)
    }

    fun rotateDraftPage(pageId: String) {
        _batchQueue.update { list ->
            list.map { if (it.id == pageId) it.withRotationDelta(90) else it }
        }
        reprocessDraftPreview(pageId)
    }

    private fun reprocessDraftPreview(pageId: String) {
        viewModelScope.launch {
            draftReprocessMutex.withLock {
                val latest = _batchQueue.value.find { it.id == pageId } ?: return@withLock
                val applyWarp = latest.shouldApplyPerspectiveWarp(userPreferences.value.autoEdgeDetection)
                try {
                    val updated = repository.reprocessDraftPage(
                        draft = latest,
                        applyPerspectiveWarp = applyWarp
                    )
                    var applied = false
                    _batchQueue.update { list ->
                        list.map { current ->
                            if (current.id == pageId) {
                                applied = true
                                current.copy(previewPath = updated.previewPath)
                            } else {
                                current
                            }
                        }
                    }
                    if (!applied && updated.previewPath != latest.previewPath) {
                        withContext(Dispatchers.IO) {
                            repository.cleanupDraftFiles(listOf(updated))
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _statusBanner.value = e.localizedMessage ?: "Failed to update page preview."
                }
            }
        }
    }

    fun removeDraftPage(pageId: String) {
        var removed: BatchDraftPage? = null
        _batchQueue.update { list ->
            removed = list.find { it.id == pageId }
            list.filterNot { it.id == pageId }
        }
        val target = removed ?: return
        viewModelScope.launch {
            draftReprocessMutex.withLock {
                val activePaths = _batchQueue.value.flatMap { listOf(it.originalPath, it.previewPath) }.toSet()
                withContext(Dispatchers.IO) {
                    repository.cleanupDraftFiles(listOf(target), activePaths)
                }
            }
        }
    }

    fun clearBatchQueue() {
        var previous: List<BatchDraftPage> = emptyList()
        _batchQueue.update { current ->
            previous = current
            emptyList()
        }
        if (previous.isEmpty()) return
        viewModelScope.launch {
            draftReprocessMutex.withLock {
                val activePaths = _batchQueue.value.flatMap { listOf(it.originalPath, it.previewPath) }.toSet()
                withContext(Dispatchers.IO) {
                    repository.cleanupDraftFiles(previous, activePaths)
                }
            }
        }
    }

    fun saveBatchQueue(title: String, folderTag: String, onSaved: (String) -> Unit) {
        if (_batchQueue.value.isEmpty()) return
        viewModelScope.launch {
            val (queue, autoEdgeEnabled) = draftReprocessMutex.withLock {
                _batchQueue.value to userPreferences.value.autoEdgeDetection
            }
            if (queue.isEmpty()) return@launch
            _batchProgress.value = BatchProgress(true, 0, queue.size, "Warping edges & running offline OCR...")
            try {
                val saved = repository.saveBatchScanDocument(
                    title = title,
                    folderTag = folderTag,
                    drafts = queue,
                    autoEdgeDetection = autoEdgeEnabled,
                    onProgress = { current, total ->
                        _batchProgress.value = BatchProgress(true, current, total, "OCR scanning page $current of $total...")
                    }
                )
                val savedIds = queue.map { it.id }.toSet()
                _batchQueue.update { list -> list.filterNot { it.id in savedIds } }
                draftReprocessMutex.withLock {
                    val activePaths = _batchQueue.value.flatMap { listOf(it.originalPath, it.previewPath) }.toSet()
                    withContext(Dispatchers.IO) {
                        repository.cleanupDraftFiles(queue, activePaths)
                    }
                }
                _statusBanner.value = "Saved \"${saved.title}\" (${saved.pageCount} pages)"
                onSaved(saved.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _statusBanner.value = e.localizedMessage ?: "Failed to save scanned document."
            } finally {
                _batchProgress.value = BatchProgress()
            }
        }
    }

    fun importExternalDocuments(uris: List<Uri>, onImportedFirst: ((String) -> Unit)? = null) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _batchProgress.value = BatchProgress(true, 0, uris.size, "Importing & parsing documents...")
            try {
                val docs = repository.importExternalUris(uris) { current, total ->
                    _batchProgress.value = BatchProgress(true, current, total, "Processing file $current of $total...")
                }
                val first = docs.firstOrNull()
                _statusBanner.value = if (docs.size == 1 && first != null) {
                    "Imported ${first.title} (${first.resolvedDocType().label})"
                } else {
                    "Imported ${docs.size} documents offline"
                }
                if (first != null) onImportedFirst?.invoke(first.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _statusBanner.value = e.localizedMessage ?: "Import failed. Ensure file format is supported."
            } finally {
                _batchProgress.value = BatchProgress()
            }
        }
    }

    fun runOfflineOcrOnDocument(docId: String, forceOverwrite: Boolean = false) {
        viewModelScope.launch {
            _batchProgress.value = BatchProgress(true, 1, 1, "Extracting text offline...")
            try {
                val outcome = repository.runOfflineOcrOnDocument(
                    documentId = docId,
                    overwriteExisting = forceOverwrite
                )
                _statusBanner.value = when {
                    outcome.skippedDueToProtection -> "Existing OCR text preserved. Confirm overwrite to replace."
                    outcome.ocrText.isNotBlank() -> "Offline OCR extracted ${outcome.ocrText.split(Regex("\\s+")).size} words"
                    else -> "No legible text detected on pages."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _statusBanner.value = e.localizedMessage ?: "OCR failed."
            } finally {
                _batchProgress.value = BatchProgress()
            }
        }
    }

    fun runAiProEnhanceOnPage(docId: String, pageId: String, pageImagePath: String) {
        viewModelScope.launch {
            _aiState.value = AiUiState.Loading
            try {
                val bmp = withContext(Dispatchers.IO) {
                    ImageProcessingEngine.decodeSampledBitmap(pageImagePath, 1600)
                } ?: throw IllegalStateException("Could not read page image.")
                val res = try {
                    aiRepository.enhanceScanWithAi(bmp)
                } finally {
                    bmp.recycle()
                }
                res.onSuccess { extraction ->
                    val formattedSummary = buildString {
                        append("[${extraction.documentType}] ${extraction.summary}")
                        if (extraction.keyFields.isNotEmpty()) {
                            append("\n\nKey Fields:\n• ")
                            append(extraction.keyFields.joinToString("\n• "))
                        }
                    }
                    repository.updateAiSummary(docId, formattedSummary)
                    if (extraction.cleanedMarkdown.isNotBlank()) {
                        repository.updatePageOcrAndRebuildDocument(
                            documentId = docId,
                            pageId = pageId,
                            pageOcrText = extraction.cleanedMarkdown
                        )
                    }
                    _aiState.value = AiUiState.Success(formattedSummary, extraction)
                    _statusBanner.value = if (extraction.cleanedMarkdown.isNotBlank()) {
                        "AI Pro OCR enhanced page text & summary"
                    } else {
                        "AI Pro summary saved; existing page OCR preserved"
                    }
                }.onFailure { err ->
                    _aiState.value = AiUiState.Error(err.localizedMessage ?: "AI Pro OCR failed.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _aiState.value = AiUiState.Error(e.localizedMessage ?: "AI Pro OCR failed.")
            }
        }
    }

    fun summarizeDocumentTextWithAi(docId: String, sourceText: String, instruction: String) {
        viewModelScope.launch {
            _aiState.value = AiUiState.Loading
            val res = aiRepository.transformOrSummarizeText(sourceText, instruction)
            res.onSuccess { output ->
                repository.updateAiSummary(docId, output)
                _aiState.value = AiUiState.Success(output)
                _statusBanner.value = "AI insight saved to document"
            }.onFailure { err ->
                _aiState.value = AiUiState.Error(err.localizedMessage ?: "AI analysis failed.")
            }
        }
    }

    fun resetAiState() {
        _aiState.value = AiUiState.Idle
    }

    fun updateOcrText(docId: String, text: String) {
        viewModelScope.launch {
            repository.updateOcrText(docId, text)
            _statusBanner.value = "OCR text saved"
        }
    }

    fun renameDocument(docId: String, newTitle: String) {
        viewModelScope.launch {
            repository.renameDocument(docId, newTitle)
            _statusBanner.value = "Renamed to $newTitle"
        }
    }

    fun rotatePage(pageId: String, deltaRotation: Int = 90) {
        viewModelScope.launch {
            try {
                repository.rotatePage(pageId, deltaRotation)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _statusBanner.value = e.localizedMessage ?: "Failed to rotate page."
            }
        }
    }

    fun updatePageFilterAndRotate(page: DocumentPageEntity, filter: ScanFilter, deltaRotation: Int) {
        viewModelScope.launch {
            try {
                repository.updatePageVisuals(page, filter, deltaRotation)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _statusBanner.value = e.localizedMessage ?: "Failed to update page."
            }
        }
    }

    fun saveOrUpdateSignature(
        pageId: String,
        existingSignatureId: String?,
        signatureBitmap: Bitmap?,
        normX: Float,
        normY: Float,
        widthFraction: Float,
        heightFraction: Float,
        rotationDegrees: Float
    ) {
        viewModelScope.launch {
            _batchProgress.value = BatchProgress(true, 1, 1, "Applying signature to page...")
            try {
                repository.saveOrUpdateSignature(
                    pageId = pageId,
                    existingSignatureId = existingSignatureId,
                    signatureBitmap = signatureBitmap,
                    normX = normX,
                    normY = normY,
                    widthFraction = widthFraction,
                    heightFraction = heightFraction,
                    rotationDegrees = rotationDegrees
                )
                _statusBanner.value = "Signature applied & PDF updated"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _statusBanner.value = e.localizedMessage ?: "Failed to apply signature."
            } finally {
                _batchProgress.value = BatchProgress()
            }
        }
    }

    fun deletePageSignature(signatureId: String) {
        viewModelScope.launch {
            _batchProgress.value = BatchProgress(true, 1, 1, "Removing signature...")
            try {
                repository.deletePageSignature(signatureId)
                _statusBanner.value = "Signature removed"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _statusBanner.value = e.localizedMessage ?: "Failed to remove signature."
            } finally {
                _batchProgress.value = BatchProgress()
            }
        }
    }

    fun exportToDevice(docId: String, format: ExportFormat) {
        viewModelScope.launch {
            _batchProgress.value = BatchProgress(true, 1, 1, "Exporting ${format.extension.uppercase()} to device...")
            try {
                val res = repository.exportToDeviceDownloads(docId, format)
                _statusBanner.value = if (res.savedCount > 0) {
                    "Saved directly to ${res.displayLocation}"
                } else {
                    "Failed to save exported file."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _statusBanner.value = e.localizedMessage ?: "Export failed."
            } finally {
                _batchProgress.value = BatchProgress()
            }
        }
    }

    fun exportToUri(docId: String, format: ExportFormat, targetUri: Uri) {
        viewModelScope.launch {
            val ok = repository.writeExportToUri(docId, format, targetUri, markDriveSynced = true)
            _statusBanner.value = if (ok) {
                "Saved ${format.label} (Google Drive / Storage)"
            } else {
                "Failed to write exported file."
            }
        }
    }

    fun shareDocument(context: android.content.Context, docId: String, format: ExportFormat) {
        viewModelScope.launch {
            val files = repository.exportDocumentFiles(docId, format)
            if (files.isNotEmpty()) {
                DocumentFormatEngine.shareFiles(context, files, format.mimeType)
            } else {
                _statusBanner.value = "Nothing to export."
            }
        }
    }

    fun deleteDocument(docId: String, onDeleted: () -> Unit = {}) {
        viewModelScope.launch {
            repository.deleteDocument(docId)
            _statusBanner.value = "Document deleted"
            onDeleted()
        }
    }

    // --- OCR Lab quick standalone image-to-text extractor ---
    fun runOcrLabOnImageUri(context: android.content.Context, uri: Uri) {
        viewModelScope.launch {
            val previousPreviewPath = _ocrLabState.value.previewPath
            _ocrLabState.update { it.copy(isProcessing = true, error = null) }
            val temp = File(context.cacheDir, "ocrlab_${System.currentTimeMillis()}.jpg")
            try {
                val name = withContext(Dispatchers.IO) {
                    DocumentFormatEngine.resolveDisplayName(context, uri)
                }
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        temp.outputStream().use { output -> input.copyTo(output) }
                    }
                }
                val bmp = withContext(Dispatchers.IO) {
                    ImageProcessingEngine.decodeSampledBitmap(temp.absolutePath, 2200)
                } ?: throw IllegalStateException("Could not decode selected image.")
                val res = try {
                    withContext(Dispatchers.Default) {
                        repository.ocrEngine.extractTextOffline(bmp)
                    }
                } finally {
                    bmp.recycle()
                }
                if (previousPreviewPath.isNotBlank() && previousPreviewPath != temp.absolutePath) {
                    withContext(Dispatchers.IO) {
                        val old = File(previousPreviewPath)
                        if (old.name.startsWith("ocrlab_")) old.delete()
                    }
                }
                _ocrLabState.value = OcrLabState(
                    isProcessing = false,
                    previewPath = temp.absolutePath,
                    extractedText = res.fullText,
                    wordCount = res.wordCount,
                    lineCount = res.lineCount,
                    sourceTitle = name.substringBeforeLast('.')
                )
            } catch (e: CancellationException) {
                withContext(Dispatchers.IO) { temp.delete() }
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.IO) { temp.delete() }
                _ocrLabState.update {
                    it.copy(isProcessing = false, error = e.localizedMessage ?: "OCR failed")
                }
            }
        }
    }

    fun updateOcrLabText(newText: String) {
        val words = if (newText.isBlank()) 0 else newText.trim().split(Regex("\\s+")).size
        val lines = if (newText.isBlank()) 0 else newText.lines().size
        _ocrLabState.update {
            it.copy(extractedText = newText, wordCount = words, lineCount = lines)
        }
    }

    fun enhanceOcrLabWithAi(instruction: String) {
        val current = _ocrLabState.value
        viewModelScope.launch {
            _ocrLabState.update { it.copy(isProcessing = true, error = null) }
            val result = if (current.previewPath.isNotBlank() && instruction == "VISION_PRO") {
                val bmp = withContext(Dispatchers.IO) {
                    ImageProcessingEngine.decodeSampledBitmap(current.previewPath, 1600)
                }
                if (bmp != null) {
                    try {
                        aiRepository.enhanceScanWithAi(bmp).map { it.cleanedMarkdown }
                    } finally {
                        bmp.recycle()
                    }
                } else {
                    aiRepository.transformOrSummarizeText(current.extractedText, "Clean and format this OCR text.")
                }
            } else {
                aiRepository.transformOrSummarizeText(current.extractedText, instruction)
            }
            result.onSuccess { text ->
                updateOcrLabText(text)
                _ocrLabState.update { it.copy(isProcessing = false) }
            }.onFailure { err ->
                _ocrLabState.update { it.copy(isProcessing = false, error = err.localizedMessage) }
            }
        }
    }
}
