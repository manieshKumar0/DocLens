package com.example.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.automirrored.rounded.TextSnippet
import androidx.compose.material.icons.rounded.AddToDrive
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import com.example.data.local.DocumentPageEntity
import com.example.data.local.PageSignatureEntity
import com.example.data.local.ScanFilter
import com.example.data.repository.ExportFormat
import com.example.ui.components.SignaturePadSheet
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalDocLensAccents
import com.example.viewmodel.AiUiState
import com.example.viewmodel.MainViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private enum class TransferActionMode {
    EXPORT,
    SHARE
}

private data class ActiveSignatureEdit(
    val existingSignatureId: String?,
    val pageId: String,
    val bitmap: Bitmap,
    val centerNormX: Float,
    val centerNormY: Float,
    val widthFraction: Float,
    val heightFraction: Float,
    val rotationDegrees: Float
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentDetailScreen(
    documentId: String,
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    val accents = LocalDocLensAccents.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val density = LocalDensity.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current

    val docWithPages by viewModel.observeDocument(documentId).collectAsStateWithLifecycle(initialValue = null)
    val aiState by viewModel.aiState.collectAsStateWithLifecycle()
    val batchProgress by viewModel.batchProgress.collectAsStateWithLifecycle()

    var activePageIndex by remember { mutableIntStateOf(0) }
    var showSignatureSheet by remember { mutableStateOf(false) }
    var activeSigEdit by remember { mutableStateOf<ActiveSignatureEdit?>(null) }

    var showOcrSheet by remember { mutableStateOf(false) }
    var showOfflineOcrOverwriteDialog by remember { mutableStateOf(false) }
    var transferSheetMode by remember { mutableStateOf<TransferActionMode?>(null) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var pendingExportFormat by remember { mutableStateOf(ExportFormat.PDF) }
    val rotationTriggers = remember { mutableStateMapOf<String, Int>() }

    BackHandler {
        val currentEdit = activeSigEdit
        if (currentEdit != null) {
            currentEdit.bitmap.recycle()
            activeSigEdit = null
        } else {
            onBack()
        }
    }

    val saveToDriveSafLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        if (uri != null) {
            viewModel.exportToUri(documentId, pendingExportFormat, uri)
        }
    }

    val item = docWithPages
    if (item == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    val doc = item.document
    val pages = item.orderedPages
    val safePageIdx = activePageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
    val currentPage = pages.getOrNull(safePageIdx)

    var editableOcr by remember(doc.id, doc.ocrText) { mutableStateOf(doc.ocrText) }

    LaunchedEffect(doc.id) {
        viewModel.resetAiState()
    }

    if (showSignatureSheet && currentPage != null) {
        SignaturePadSheet(
            onDismiss = { showSignatureSheet = false },
            onApplySignature = { bmp ->
                val basePath = currentPage.resolvedBaseImagePath()
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(basePath, opts)
                val imgW = opts.outWidth.coerceAtLeast(100).toFloat()
                val imgH = opts.outHeight.coerceAtLeast(100).toFloat()
                val initWf = 0.36f
                val sigAspect = bmp.height.toFloat() / bmp.width.coerceAtLeast(1).toFloat()
                val initHf = ((sigAspect * (initWf * imgW)) / imgH).coerceIn(0.05f, 0.45f)

                activeSigEdit?.bitmap?.recycle()
                activeSigEdit = ActiveSignatureEdit(
                    existingSignatureId = null,
                    pageId = currentPage.id,
                    bitmap = bmp,
                    centerNormX = 0.50f,
                    centerNormY = 0.72f,
                    widthFraction = initWf,
                    heightFraction = initHf,
                    rotationDegrees = 0f
                )
            }
        )
    }

    if (showRenameDialog) {
        var draftTitle by remember { mutableStateOf(doc.title) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Rename Document") },
            text = {
                OutlinedTextField(
                    value = draftTitle,
                    onValueChange = { draftTitle = it },
                    singleLine = true,
                    label = { Text("Title") }
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.renameDocument(doc.id, draftTitle)
                    showRenameDialog = false
                }) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (transferSheetMode != null) {
        val mode = transferSheetMode!!
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { transferSheetMode = null },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = if (mode == TransferActionMode.EXPORT) "Export to Device" else "Share Document",
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    text = if (mode == TransferActionMode.EXPORT) {
                        "Tap any format to save directly to Downloads/DocLens, or use the Drive icon to pick a folder."
                    } else {
                        "Choose a format to share with another app."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                ExportFormat.entries.forEach { format ->
                    val (icon, accent) = when (format) {
                        ExportFormat.PDF -> Icons.Rounded.PictureAsPdf to accents.terracotta
                        ExportFormat.DOCX -> Icons.Rounded.Description to accents.steelBlue
                        ExportFormat.PPTX -> Icons.Rounded.Slideshow to accents.amber
                        ExportFormat.MARKDOWN -> Icons.AutoMirrored.Rounded.TextSnippet to accents.neutral
                        ExportFormat.TXT -> Icons.AutoMirrored.Rounded.TextSnippet to accents.sage
                        ExportFormat.CSV -> Icons.Rounded.TableChart to accents.sage
                        ExportFormat.JPG -> Icons.Rounded.Image to accents.steelBlue
                        ExportFormat.PNG -> Icons.Rounded.Image to accents.terracotta
                    }
                    val formatSubtitle = when (format) {
                        ExportFormat.PDF -> "${pages.size} page(s) • ${format.subtitle}"
                        ExportFormat.PPTX -> "${pages.size} slide(s) • ${format.subtitle}"
                        ExportFormat.JPG, ExportFormat.PNG -> "${pages.size} image(s) • ${format.subtitle}"
                        else -> format.subtitle
                    }
                    FormatOptionRow(
                        title = format.label,
                        subtitle = formatSubtitle,
                        icon = icon,
                        accent = accent,
                        isExportMode = mode == TransferActionMode.EXPORT,
                        testTag = "format_option_${format.extension}",
                        onClick = {
                            transferSheetMode = null
                            if (mode == TransferActionMode.EXPORT) {
                                viewModel.exportToDevice(doc.id, format)
                            } else {
                                viewModel.shareDocument(context, doc.id, format)
                            }
                        },
                        onPickLocationClick = if (mode == TransferActionMode.EXPORT) {
                            {
                                transferSheetMode = null
                                pendingExportFormat = format
                                saveToDriveSafLauncher.launch("${doc.title}.${format.extension}")
                            }
                        } else {
                            null
                        }
                    )
                }

                if (mode == TransferActionMode.EXPORT) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    TextButton(
                        onClick = {
                            transferSheetMode = null
                            viewModel.deleteDocument(doc.id, onBack)
                        },
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .testTag("delete_document_button")
                    ) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            tint = accents.terracotta,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Delete Document", color = accents.terracotta)
                    }
                }
            }
        }
    }

    if (showOcrSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showOcrSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("OCR & AI Text", style = MaterialTheme.typography.titleLarge)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val hasExistingOcr = editableOcr.isNotBlank() ||
                                doc.ocrText.isNotBlank() ||
                                pages.any { it.extractedText.isNotBlank() }
                            if (hasExistingOcr) {
                                showOfflineOcrOverwriteDialog = true
                            } else {
                                viewModel.runOfflineOcrOnDocument(doc.id, forceOverwrite = true)
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("run_offline_ocr_button")
                    ) {
                        Text("Offline OCR")
                    }
                    Button(
                        onClick = {
                            val pagePath = currentPage?.imagePath
                            if (currentPage != null && pagePath != null) {
                                viewModel.runAiProEnhanceOnPage(doc.id, currentPage.id, pagePath)
                            } else {
                                viewModel.summarizeDocumentTextWithAi(
                                    doc.id,
                                    editableOcr,
                                    "Clean, structure into Markdown, and summarize key points."
                                )
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("run_ai_pro_ocr_button")
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("AI Pro OCR")
                    }
                }

                if (showOfflineOcrOverwriteDialog) {
                    AlertDialog(
                        onDismissRequest = { showOfflineOcrOverwriteDialog = false },
                        title = { Text("Replace Existing OCR Text?") },
                        text = {
                            Text("Running Offline OCR again will overwrite current manual edits or AI-enhanced text across all pages of this document.")
                        },
                        confirmButton = {
                            Button(onClick = {
                                showOfflineOcrOverwriteDialog = false
                                viewModel.runOfflineOcrOnDocument(doc.id, forceOverwrite = true)
                            }) {
                                Text("Replace OCR")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showOfflineOcrOverwriteDialog = false }) {
                                Text("Cancel")
                            }
                        }
                    )
                }

                when (val ai = aiState) {
                    is AiUiState.Loading -> {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(12.dp))
                                Text("Running Gemini AI Pro Vision OCR & structuring...")
                            }
                        }
                    }
                    is AiUiState.Error -> {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = ai.message,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                    else -> Unit
                }

                if (doc.aiSummary.isNotBlank()) {
                    Surface(
                        color = accents.steelBlue.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, accents.steelBlue.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("AI INSIGHTS & KEY FIELDS", style = MaterialTheme.typography.labelSmall, color = accents.steelBlue)
                            Text(doc.aiSummary, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }

                val words = if (editableOcr.isBlank()) 0 else editableOcr.trim().split(Regex("\\s+")).size
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Extracted Text • $words words",
                        style = MaterialTheme.typography.labelMedium,
                        color = accents.sage
                    )
                    Row {
                        IconButton(onClick = {
                            clipboard.setText(AnnotatedString(editableOcr))
                            viewModel.showStatus("OCR text copied to clipboard")
                        }) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy text")
                        }
                        IconButton(onClick = { viewModel.updateOcrText(doc.id, editableOcr) }) {
                            Icon(Icons.Rounded.Save, contentDescription = "Save OCR edits")
                        }
                    }
                }

                OutlinedTextField(
                    value = editableOcr,
                    onValueChange = { editableOcr = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .testTag("ocr_editor_field"),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                    placeholder = { Text("No OCR text yet. Tap 'Offline OCR' or 'AI Pro OCR'.") },
                    shape = RoundedCornerShape(16.dp)
                )
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Top Bar: Back + Clickable Title (Rename) + Export & Share icons only
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("detail_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showRenameDialog = true }
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                            .testTag("rename_document_title")
                    ) {
                        Text(
                            text = doc.title,
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${doc.resolvedDocType().label} • ${pages.size} page(s)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row {
                    IconButton(
                        onClick = { transferSheetMode = TransferActionMode.EXPORT },
                        modifier = Modifier.testTag("export_document_button")
                    ) {
                        Icon(
                            Icons.Rounded.SaveAlt,
                            contentDescription = "Export document",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    IconButton(
                        onClick = { transferSheetMode = TransferActionMode.SHARE },
                        modifier = Modifier.testTag("share_document_button")
                    ) {
                        Icon(
                            Icons.Rounded.Share,
                            contentDescription = "Share document",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            if (batchProgress.isRunning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            // Expanded Document View Area (Swipeable HorizontalPager) + Bottom Current Page Pill
            if (pages.isNotEmpty() && currentPage != null) {
                val pagerState = rememberPagerState(
                    initialPage = safePageIdx,
                    pageCount = { pages.size }
                )
                val thumbListState = rememberLazyListState()

                LaunchedEffect(pagerState.currentPage) {
                    activePageIndex = pagerState.currentPage
                    thumbListState.animateScrollToItem(pagerState.currentPage)
                }

                var viewerBoxSize by remember { mutableStateOf(IntSize.Zero) }
                val currentEdit = activeSigEdit
                val pageSignatures = item.signaturesForPage(currentPage.id)

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
                        .onSizeChanged { viewerBoxSize = it },
                    contentAlignment = Alignment.Center
                ) {
                    HorizontalPager(
                        state = pagerState,
                        key = { idx -> pages[idx].id },
                        userScrollEnabled = currentEdit == null,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("document_pages_pager")
                    ) { pageIdx ->
                        val pageItem = pages[pageIdx]
                        val pageSigs = item.signaturesForPage(pageItem.id)
                        val isEditingThisPage = currentEdit?.pageId == pageItem.id
                        val overridePath = if (isEditingThisPage) pageItem.resolvedBaseImagePath() else null
                        var pageBoxSize by remember { mutableStateOf(IntSize.Zero) }

                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .onSizeChanged { pageBoxSize = it }
                                .then(
                                    if (currentEdit == null && pageSigs.isNotEmpty() && pageBoxSize.width > 0 && pageBoxSize.height > 0) {
                                        Modifier.pointerInput(pageItem.id, pageSigs, pageBoxSize, pageItem.imagePath) {
                                            detectTapGestures { tapOffset ->
                                                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                                BitmapFactory.decodeFile(pageItem.imagePath, opts)
                                                val imgW = opts.outWidth.coerceAtLeast(100).toFloat()
                                                val imgH = opts.outHeight.coerceAtLeast(100).toFloat()
                                                val boxW = pageBoxSize.width.toFloat()
                                                val boxH = pageBoxSize.height.toFloat()
                                                val fitScale = min(boxW / imgW, boxH / imgH)
                                                val fittedW = (imgW * fitScale).coerceAtLeast(1f)
                                                val fittedH = (imgH * fitScale).coerceAtLeast(1f)
                                                val fittedLeft = (boxW - fittedW) / 2f
                                                val fittedTop = (boxH - fittedH) / 2f
                                                val touchSlopPx = with(density) { 18.dp.toPx() }

                                                val hitSig = pageSigs.asReversed().firstOrNull { sig ->
                                                    val sigCxPx = fittedLeft + sig.centerX * fittedW
                                                    val sigCyPx = fittedTop + sig.centerY * fittedH
                                                    val dx = tapOffset.x - sigCxPx
                                                    val dy = tapOffset.y - sigCyPx
                                                    val rad = Math.toRadians(-sig.rotationDegrees.toDouble())
                                                    val cosA = cos(rad).toFloat()
                                                    val sinA = sin(rad).toFloat()
                                                    val localX = dx * cosA - dy * sinA
                                                    val localY = dx * sinA + dy * cosA
                                                    val halfW = (sig.widthFraction * fittedW) / 2f + touchSlopPx
                                                    val halfH = (sig.heightFraction * fittedH) / 2f + touchSlopPx
                                                    abs(localX) <= halfW && abs(localY) <= halfH
                                                }

                                                if (hitSig != null) {
                                                    val decoded = BitmapFactory.decodeFile(hitSig.signatureImagePath)
                                                    if (decoded != null) {
                                                        activeSigEdit?.bitmap?.recycle()
                                                        activeSigEdit = ActiveSignatureEdit(
                                                            existingSignatureId = hitSig.id,
                                                            pageId = pageItem.id,
                                                            bitmap = decoded,
                                                            centerNormX = hitSig.centerX,
                                                            centerNormY = hitSig.centerY,
                                                            widthFraction = hitSig.widthFraction,
                                                            heightFraction = hitSig.heightFraction,
                                                            rotationDegrees = hitSig.rotationDegrees
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        Modifier
                                    }
                                )
                        ) {
                            SmoothRotatablePageImage(
                                page = pageItem,
                                overrideImagePath = overridePath,
                                tapCount = rotationTriggers[pageItem.id] ?: 0,
                                contentDescription = "Page ${pageIdx + 1}",
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }

                    if (currentEdit != null && viewerBoxSize.width > 0 && viewerBoxSize.height > 0) {
                        val basePath = currentPage.resolvedBaseImagePath()
                        val imgSize = remember(basePath) {
                            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeFile(basePath, opts)
                            IntSize(opts.outWidth.coerceAtLeast(100), opts.outHeight.coerceAtLeast(100))
                        }
                        val boxW = viewerBoxSize.width.toFloat()
                        val boxH = viewerBoxSize.height.toFloat()
                        val fitScale = min(boxW / imgSize.width.toFloat(), boxH / imgSize.height.toFloat())
                        val fittedW = (imgSize.width * fitScale).coerceAtLeast(1f)
                        val fittedH = (imgSize.height * fitScale).coerceAtLeast(1f)
                        val fittedLeft = (boxW - fittedW) / 2f
                        val fittedTop = (boxH - fittedH) / 2f

                        val otherSigs = remember(pageSignatures, currentEdit.existingSignatureId) {
                            pageSignatures.filter { it.id != currentEdit.existingSignatureId }
                        }

                        val sigW = (fittedW * currentEdit.widthFraction).coerceIn(fittedW * 0.08f, fittedW * 0.95f)
                        val sigH = (fittedH * currentEdit.heightFraction).coerceIn(fittedH * 0.03f, fittedH * 0.75f)
                        val clampedNormX = currentEdit.centerNormX.coerceIn(0.02f, 0.98f)
                        val clampedNormY = currentEdit.centerNormY.coerceIn(0.02f, 0.98f)
                        val sigLeftPx = fittedLeft + clampedNormX * fittedW - sigW / 2f
                        val sigTopPx = fittedTop + clampedNormY * fittedH - sigH / 2f

                        Box(modifier = Modifier.fillMaxSize()) {
                            // Render any other saved signatures on the same page passively underneath
                            otherSigs.forEach { other ->
                                val oW = (fittedW * other.widthFraction).coerceAtLeast(12f)
                                val oH = (fittedH * other.heightFraction).coerceAtLeast(8f)
                                val oLeft = fittedLeft + other.centerX * fittedW - oW / 2f
                                val oTop = fittedTop + other.centerY * fittedH - oH / 2f
                                AsyncImage(
                                    model = File(other.signatureImagePath),
                                    contentDescription = "Saved signature",
                                    contentScale = ContentScale.FillBounds,
                                    modifier = Modifier
                                        .offset { IntOffset(oLeft.roundToInt(), oTop.roundToInt()) }
                                        .size(
                                            width = with(density) { oW.toDp() },
                                            height = with(density) { oH.toDp() }
                                        )
                                        .graphicsLayer { rotationZ = other.rotationDegrees }
                                )
                            }

                            // Full-area two-finger pinch, 360-deg twist & drag gesture surface
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .pointerInput(currentEdit.pageId, fittedW, fittedH) {
                                        detectTransformGestures { _, pan, zoom, rotation ->
                                            val cur = activeSigEdit ?: return@detectTransformGestures
                                            val nextWf = if (zoom != 1f) {
                                                (cur.widthFraction * zoom).coerceIn(0.08f, 0.95f)
                                            } else {
                                                cur.widthFraction
                                            }
                                            val nextHf = if (zoom != 1f) {
                                                (cur.heightFraction * zoom).coerceIn(0.03f, 0.75f)
                                            } else {
                                                cur.heightFraction
                                            }
                                            val nextRot = if (rotation != 0f) {
                                                ((cur.rotationDegrees + rotation) % 360f + 360f) % 360f
                                            } else {
                                                cur.rotationDegrees
                                            }
                                            val nextX = (cur.centerNormX + pan.x / fittedW).coerceIn(0.02f, 0.98f)
                                            val nextY = (cur.centerNormY + pan.y / fittedH).coerceIn(0.02f, 0.98f)
                                            activeSigEdit = cur.copy(
                                                centerNormX = nextX,
                                                centerNormY = nextY,
                                                widthFraction = nextWf,
                                                heightFraction = nextHf,
                                                rotationDegrees = nextRot
                                            )
                                        }
                                    }
                            )

                            // Top placement instruction hint
                            Text(
                                text = "Pinch & twist with 2 fingers, or drag corners • × to delete",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 10.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.80f))
                                    .padding(horizontal = 12.dp, vertical = 5.dp)
                            )

                            // Interactive Freeform Signature Outline Box (Top-Right Cross, Quiet Minimalist Corner Knobs)
                            Box(
                                modifier = Modifier
                                    .offset { IntOffset(sigLeftPx.roundToInt(), sigTopPx.roundToInt()) }
                                    .size(
                                        width = with(density) { sigW.toDp() },
                                        height = with(density) { sigH.toDp() }
                                    )
                                    .graphicsLayer { rotationZ = currentEdit.rotationDegrees }
                                    .testTag("draggable_signature_box")
                            ) {
                                // Outline & signature image drawn underneath corner handles so handles stay forward of outline
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.White.copy(alpha = 0.06f), RoundedCornerShape(4.dp))
                                        .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.85f), RoundedCornerShape(4.dp))
                                ) {
                                    Image(
                                        bitmap = currentEdit.bitmap.asImageBitmap(),
                                        contentDescription = "Placed signature",
                                        contentScale = ContentScale.FillBounds,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }

                                // Top-right Cross (×) button to remove/delete signature (same size as rotate icon, forward of outline)
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .offset(x = 24.dp, y = (-24).dp)
                                        .size(48.dp)
                                        .zIndex(2f)
                                        .clickable {
                                            val cur = activeSigEdit ?: return@clickable
                                            val deleteId = cur.existingSignatureId
                                            activeSigEdit = null
                                            cur.bitmap.recycle()
                                            if (deleteId != null) {
                                                viewModel.deletePageSignature(deleteId)
                                            }
                                        }
                                        .testTag("remove_signature_button"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clip(CircleShape)
                                            .background(accents.terracotta)
                                            .border(1.5.dp, Color.White, CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "Delete signature",
                                            tint = Color.White,
                                            modifier = Modifier.size(10.dp)
                                        )
                                    }
                                }

                                // Bottom-left quiet circular ring handle (360-degree rotate, same 16dp size, forward of outline)
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .offset(x = (-24).dp, y = 24.dp)
                                        .size(48.dp)
                                        .zIndex(2f)
                                        .semantics { contentDescription = "Rotate signature 360 degrees" }
                                        .pointerInput(currentEdit.pageId, fittedW, fittedH) {
                                            detectDragGestures { change, dragAmount ->
                                                change.consume()
                                                val cur = activeSigEdit ?: return@detectDragGestures
                                                val curW = (fittedW * cur.widthFraction).coerceAtLeast(24f)
                                                val curH = (fittedH * cur.heightFraction).coerceAtLeast(16f)
                                                val rx = -curW / 2f
                                                val ry = curH / 2f
                                                val denom = (rx * rx + ry * ry).coerceAtLeast(100f)
                                                val dRad = (rx * dragAmount.y - ry * dragAmount.x) / denom
                                                val dDeg = Math.toDegrees(dRad.toDouble()).toFloat()
                                                val nextRot = ((cur.rotationDegrees + dDeg) % 360f + 360f) % 360f
                                                activeSigEdit = cur.copy(rotationDegrees = nextRot)
                                            }
                                        }
                                        .testTag("rotate_signature_handle"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clip(CircleShape)
                                            .background(Color.White)
                                            .border(2.dp, accents.steelBlue, CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(5.dp)
                                                .clip(CircleShape)
                                                .background(accents.steelBlue)
                                        )
                                    }
                                }

                                // Bottom-right quiet square corner knob (freeform width & height resize, forward of outline)
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .offset(x = 24.dp, y = 24.dp)
                                        .size(48.dp)
                                        .zIndex(2f)
                                        .semantics { contentDescription = "Freeform resize signature" }
                                        .pointerInput(currentEdit.pageId, fittedW, fittedH) {
                                            detectDragGestures { change, dragAmount ->
                                                change.consume()
                                                val cur = activeSigEdit ?: return@detectDragGestures
                                                val nextWf = (cur.widthFraction + (dragAmount.x * 2f) / fittedW)
                                                    .coerceIn(0.08f, 0.95f)
                                                val nextHf = (cur.heightFraction + (dragAmount.y * 2f) / fittedH)
                                                    .coerceIn(0.03f, 0.75f)
                                                activeSigEdit = cur.copy(
                                                    widthFraction = nextWf,
                                                    heightFraction = nextHf
                                                )
                                            }
                                        }
                                        .testTag("resize_signature_handle"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(14.dp)
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(Color.White)
                                            .border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp))
                                    )
                                }
                            }
                        }
                    } else {
                        val pagePillText = if (pageSignatures.isNotEmpty()) {
                            "Page ${pagerState.currentPage + 1} / ${pages.size} • Tap sign to edit"
                        } else {
                            "Page ${pagerState.currentPage + 1} / ${pages.size}"
                        }
                        Text(
                            text = pagePillText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(10.dp)
                                .clip(RoundedCornerShape(50))
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f))
                                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(50))
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                }

                if (currentEdit != null) {
                    // Single Apply Button (no Redraw/Cancel buttons — top-right Cross removes/deletes)
                    Button(
                        onClick = {
                            val toSave = currentEdit
                            activeSigEdit = null
                            viewModel.saveOrUpdateSignature(
                                pageId = toSave.pageId,
                                existingSignatureId = toSave.existingSignatureId,
                                signatureBitmap = if (toSave.existingSignatureId == null) toSave.bitmap else null.also {
                                    toSave.bitmap.recycle()
                                },
                                normX = toSave.centerNormX,
                                normY = toSave.centerNormY,
                                widthFraction = toSave.widthFraction,
                                heightFraction = toSave.heightFraction,
                                rotationDegrees = toSave.rotationDegrees
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("confirm_place_signature_button")
                    ) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Apply")
                    }
                } else {
                    // Compact Page Action Controls (Sign, OCR & AI, Rotate, Filters)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = { showSignatureSheet = true },
                            modifier = Modifier.testTag("open_signature_pad_button")
                        ) {
                            Icon(Icons.Rounded.Draw, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Sign")
                        }
                        OutlinedButton(
                            onClick = { showOcrSheet = true },
                            modifier = Modifier.testTag("open_ocr_ai_sheet_button")
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(modifier = Modifier.width(5.dp))
                            Text("OCR & AI")
                        }
                        OutlinedButton(
                            onClick = {
                                val targetPage = currentPage
                                rotationTriggers[targetPage.id] = (rotationTriggers[targetPage.id] ?: 0) + 1
                                viewModel.rotatePage(targetPage.id, 90)
                            },
                            modifier = Modifier.testTag("rotate_page_button")
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.RotateRight, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Rotate")
                        }
                        ScanFilter.entries.forEach { filter ->
                            FilterChip(
                                selected = currentPage.resolvedFilter() == filter,
                                onClick = {
                                    viewModel.updatePageFilterAndRotate(currentPage, filter, 0)
                                },
                                label = { Text(filter.label) }
                            )
                        }
                    }
                }

                if (pages.size > 1) {
                    LazyRow(
                        state = thumbListState,
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(pages, key = { _, page -> page.id }) { idx, p ->
                            val isSelected = idx == pagerState.currentPage
                            Box(
                                modifier = Modifier
                                    .size(width = 48.dp, height = 60.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .border(
                                        width = if (isSelected) 2.dp else 1.dp,
                                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                        shape = RoundedCornerShape(10.dp)
                                    )
                                    .clickable {
                                        scope.launch { pagerState.animateScrollToPage(idx) }
                                    }
                            ) {
                                AsyncImage(
                                    model = File(p.imagePath),
                                    contentDescription = "Page ${idx + 1}",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                Text(
                                    text = "${idx + 1}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isSelected) MaterialTheme.colorScheme.onPrimary else Color.White,
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .background(
                                            if (isSelected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.65f)
                                        )
                                        .padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FormatOptionRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accent: Color,
    isExportMode: Boolean,
    testTag: String,
    onClick: () -> Unit,
    onPickLocationClick: (() -> Unit)? = null
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag(testTag),
        color = MaterialTheme.colorScheme.background
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = if (onPickLocationClick != null) 4.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            if (isExportMode) {
                Icon(
                    imageVector = Icons.Rounded.SaveAlt,
                    contentDescription = "Save to device",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(horizontal = 6.dp)
                        .size(20.dp)
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Share",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            if (onPickLocationClick != null) {
                IconButton(onClick = onPickLocationClick) {
                    Icon(
                        imageVector = Icons.Rounded.AddToDrive,
                        contentDescription = "Save to Google Drive or pick folder",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SmoothRotatablePageImage(
    page: DocumentPageEntity,
    overrideImagePath: String? = null,
    tapCount: Int,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val desiredPath = overrideImagePath ?: page.imagePath
    var displayedPath by remember(page.id) { mutableStateOf(desiredPath) }
    var committedRotationDeg by remember(page.id) { mutableIntStateOf(page.rotationDegrees) }
    var lastHandledTaps by remember(page.id) { mutableIntStateOf(tapCount) }
    val rotationAnim = remember(page.id) { Animatable(0f) }
    var targetVisualAngle by remember(page.id) { mutableFloatStateOf(0f) }

    LaunchedEffect(tapCount) {
        val diff = tapCount - lastHandledTaps
        if (diff > 0) {
            lastHandledTaps = tapCount
            targetVisualAngle += diff * 90f
        }
    }

    LaunchedEffect(targetVisualAngle) {
        if (abs(rotationAnim.value - targetVisualAngle) > 0.5f) {
            rotationAnim.animateTo(
                targetValue = targetVisualAngle,
                animationSpec = tween(durationMillis = 230, easing = FastOutSlowInEasing)
            )
        }
    }

    LaunchedEffect(desiredPath, page.rotationDegrees, tapCount) {
        if (desiredPath != displayedPath) {
            val req = ImageRequest.Builder(context)
                .data(File(desiredPath))
                .build()
            context.imageLoader.execute(req)

            val committedDelta = ((page.rotationDegrees - committedRotationDeg) + 360) % 360
            if (committedDelta > 0) {
                while (rotationAnim.isRunning && rotationAnim.value < committedDelta) {
                    delay(16)
                }
            }

            displayedPath = desiredPath
            committedRotationDeg = page.rotationDegrees
            if (committedDelta > 0) {
                val newTarget = (targetVisualAngle - committedDelta).coerceAtLeast(0f)
                val newCurrent = (rotationAnim.value - committedDelta).coerceAtLeast(0f)
                rotationAnim.snapTo(newCurrent)
                targetVisualAngle = newTarget
            }
        }
    }

    val angle = rotationAnim.value
    val rad = Math.toRadians(angle.toDouble())
    val spinScale = 1f - 0.12f * abs(sin(2.0 * rad)).toFloat()

    AsyncImage(
        model = ImageRequest.Builder(context)
            .data(File(displayedPath))
            .crossfade(false)
            .build(),
        contentDescription = contentDescription,
        contentScale = ContentScale.Fit,
        modifier = modifier.graphicsLayer {
            rotationZ = angle
            scaleX = spinScale
            scaleY = spinScale
        }
    )
}
