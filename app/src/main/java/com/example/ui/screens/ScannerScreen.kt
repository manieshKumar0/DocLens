package com.example.ui.screens

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Camera
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.data.local.ScanFilter
import com.example.data.repository.BatchDraftPage
import com.example.data.repository.CaptureSource
import com.example.engine.DocumentBoundaryStabilizer
import com.example.engine.DocumentQuad
import com.example.engine.ImageProcessingEngine
import com.example.engine.PreviewCoordinateMapper
import com.example.engine.PreviewScaleMode
import com.example.engine.StabilizedBoundaryState
import com.example.engine.TrackingStatus
import com.example.ui.theme.DeepInkAbyss
import com.example.ui.theme.DeepInkSurface
import com.example.ui.theme.MutedSteelBlue
import com.example.ui.theme.SteelBorder
import com.example.ui.theme.SteelMuted
import com.example.ui.theme.SteelOffWhite
import com.example.ui.theme.WarmSandAmber
import com.example.viewmodel.MainViewModel
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.hypot

@Composable
fun ScannerScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit,
    onSavedDocument: (String) -> Unit
) {

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val batchQueue by viewModel.batchQueue.collectAsStateWithLifecycle()
    val batchProgress by viewModel.batchProgress.collectAsStateWithLifecycle()
    val prefs by viewModel.userPreferences.collectAsStateWithLifecycle()

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    var isReviewMode by remember { mutableStateOf(false) }
    var flashEnabled by remember { mutableStateOf(false) }
    var autoCaptureEnabled by remember { mutableStateOf(false) }
    var stabilizedState by remember { mutableStateOf(StabilizedBoundaryState()) }
    var analysisFrameSize by remember { mutableStateOf(IntSize(480, 640)) }
    var docTitle by remember { mutableStateOf("Scan_${System.currentTimeMillis() % 10000}") }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var cameraUnavailable by remember { mutableStateOf(false) }
    var shutterFlash by remember { mutableStateOf(false) }
    var isCaptureInFlight by remember { mutableStateOf(false) }
    var focusIndicatorCenter by remember { mutableStateOf<Offset?>(null) }
    val scope = rememberCoroutineScope()

    val stabilizer = remember { DocumentBoundaryStabilizer() }
    val stabilizerLock = remember { Any() }
    val captureInFlightAtomic = remember { AtomicBoolean(false) }
    val autoEdgeEnabledRef = remember { AtomicBoolean(prefs.autoEdgeDetection) }
    val autoCaptureEnabledRef = remember { AtomicBoolean(autoCaptureEnabled) }
    val latestBatchCount by rememberUpdatedState(batchQueue.size)

    val previewViewRef = remember { AtomicReference<PreviewView?>(null) }
    val activeProviderRef = remember { AtomicReference<ProcessCameraProvider?>(null) }
    val activeAnalyzerRef = remember { AtomicReference<ImageAnalysis?>(null) }
    val isViewfinderDisposedRef = remember { AtomicBoolean(false) }

    SideEffect {
        autoEdgeEnabledRef.set(prefs.autoEdgeDetection)
        autoCaptureEnabledRef.set(autoCaptureEnabled)
    }

    LaunchedEffect(prefs.autoEdgeDetection, isReviewMode) {
        if (!prefs.autoEdgeDetection || isReviewMode) {
            synchronized(stabilizerLock) { stabilizer.reset() }
            stabilizedState = StabilizedBoundaryState()
        }
    }

    LaunchedEffect(focusIndicatorCenter) {
        if (focusIndicatorCenter != null) {
            delay(950L)
            focusIndicatorCenter = null
        }
    }

    BackHandler {
        if (isReviewMode) {
            isReviewMode = false
        } else {
            onBack()
        }
    }

    LaunchedEffect(flashEnabled, boundCamera) {
        runCatching {
            boundCamera?.cameraControl?.enableTorch(flashEnabled)
        }
    }

    // Zero-permission Photo Picker for Batch Multi-Page Import
    val batchPhotoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20)
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.addImageUrisToBatch(context, uris, CaptureSource.GALLERY_IMPORT)
            isReviewMode = true
        }
    }

    // Google ML Kit Document Scanner (Play Services hardware-accelerated CamScanner UI when available)
    val mlKitScannerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val scanResult = GmsDocumentScanningResult.fromActivityResultIntent(result.data)
            val uris = scanResult?.pages?.map { it.imageUri }.orEmpty()
            if (uris.isNotEmpty()) {
                viewModel.addImageUrisToBatch(context, uris, CaptureSource.GOOGLE_MLKIT_SCANNER)
                isReviewMode = true
            }
        }
    }

    val previewResolutionSelector = remember {
        ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .build()
    }
    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(previewResolutionSelector)
            .build()
    }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) {
        onDispose {
            isViewfinderDisposedRef.set(true)
            runCatching { activeAnalyzerRef.getAndSet(null)?.clearAnalyzer() }
            runCatching { activeProviderRef.getAndSet(null)?.unbindAll() }
            analysisExecutor.shutdown()
        }
    }

    fun captureNow() {
        if (!captureInFlightAtomic.compareAndSet(false, true)) return
        isCaptureInFlight = true
        val captureStartMs = System.currentTimeMillis()
        synchronized(stabilizerLock) {
            stabilizer.notifyCaptureStarted(captureStartMs)
        }
        shutterFlash = true
        scope.launch {
            delay(160)
            shutterFlash = false
        }
        val outFile = File(context.cacheDir, "cam_${captureStartMs}.jpg")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(outFile).build()
        imageCapture.flashMode = if (flashEnabled) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        imageCapture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    captureInFlightAtomic.set(false)
                    isCaptureInFlight = false
                    val newCount = latestBatchCount + 1
                    viewModel.addCapturedFileToBatch(outFile)
                    viewModel.showStatus("Page $newCount captured — tap Batch to review")
                }

                override fun onError(exception: ImageCaptureException) {
                    captureInFlightAtomic.set(false)
                    isCaptureInFlight = false
                    viewModel.showStatus("Capture failed: ${exception.localizedMessage}")
                }
            }
        )
    }
    val captureNowAction by rememberUpdatedState(::captureNow)

    if (isReviewMode && batchQueue.isNotEmpty()) {
        BatchReviewStudio(
            queue = batchQueue,
            docTitle = docTitle,
            onTitleChange = { docTitle = it },
            isSaving = batchProgress.isRunning,
            progressLabel = batchProgress.label,
            onBackToCamera = { isReviewMode = false },
            onUpdateQuad = { id, quad -> viewModel.updateDraftQuad(id, quad) },
            onSelectFilter = { id, filter -> viewModel.updateDraftFilter(id, filter) },
            onRotatePage = { id -> viewModel.rotateDraftPage(id) },
            onRemovePage = { id ->
                viewModel.removeDraftPage(id)
                if (batchQueue.size <= 1) isReviewMode = false
            },
            onSaveBatch = {
                viewModel.saveBatchQueue(docTitle, "Scans", onSavedDocument)
            }
        )
        return
    }

    // Live CameraX + Real-Time Automatic Edge Detection Scanner
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DeepInkAbyss)
    ) {
        // Top Camera Toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("scanner_back_button")
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = autoCaptureEnabled,
                    onClick = { autoCaptureEnabled = !autoCaptureEnabled },
                    label = { Text(if (autoCaptureEnabled) "Auto Shoot ON" else "Manual") },
                    leadingIcon = {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                )
                IconButton(onClick = { flashEnabled = !flashEnabled }) {
                    Icon(
                        imageVector = if (flashEnabled) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                        contentDescription = "Toggle flash",
                        tint = if (flashEnabled) WarmSandAmber else Color.White
                    )
                }
            }
        }

        // Camera Viewfinder + Real-Time Edge Detection Quad Overlay
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(DeepInkSurface)
                .pointerInput(hasCameraPermission, cameraUnavailable) {
                    if (!hasCameraPermission || cameraUnavailable) return@pointerInput
                    detectTapGestures { tapOffset ->
                        val pv = previewViewRef.get() ?: return@detectTapGestures
                        val cam = boundCamera ?: return@detectTapGestures
                        focusIndicatorCenter = tapOffset
                        val point = pv.meteringPointFactory.createPoint(tapOffset.x, tapOffset.y)
                        val action = FocusMeteringAction.Builder(
                            point,
                            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                        )
                            .setAutoCancelDuration(3, TimeUnit.SECONDS)
                            .build()
                        runCatching { cam.cameraControl.startFocusAndMetering(action) }
                    }
                }
        ) {
            if (hasCameraPermission && !cameraUnavailable) {
                DisposableEffect(Unit) {
                    isViewfinderDisposedRef.set(false)
                    onDispose {
                        isViewfinderDisposedRef.set(true)
                        runCatching { activeAnalyzerRef.getAndSet(null)?.clearAnalyzer() }
                        runCatching { activeProviderRef.getAndSet(null)?.unbindAll() }
                        boundCamera = null
                    }
                }
                AndroidView(
                    factory = { ctx ->
                        isViewfinderDisposedRef.set(false)
                        val previewView = PreviewView(ctx).apply {
                            scaleType = PreviewView.ScaleType.FILL_CENTER
                        }
                        previewViewRef.set(previewView)
                        val mainExecutor = ContextCompat.getMainExecutor(ctx)
                        val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                        cameraProviderFuture.addListener({
                            runCatching {
                                if (isViewfinderDisposedRef.get()) return@addListener
                                val cameraProvider = cameraProviderFuture.get()
                                activeProviderRef.set(cameraProvider)
                                val preview = Preview.Builder()
                                    .setResolutionSelector(previewResolutionSelector)
                                    .build()
                                    .also {
                                        it.surfaceProvider = previewView.surfaceProvider
                                    }
                                val analysisResolutionSelector = ResolutionSelector.Builder()
                                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                                    .setResolutionStrategy(
                                        ResolutionStrategy(
                                            Size(960, 720),
                                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                                        )
                                    )
                                    .build()
                                val analyzer = ImageAnalysis.Builder()
                                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .setResolutionSelector(analysisResolutionSelector)
                                    .build()
                                activeAnalyzerRef.set(analyzer)

                                var lastAnalyzeMs = 0L
                                analyzer.setAnalyzer(analysisExecutor) { proxy ->
                                    try {
                                        if (isViewfinderDisposedRef.get() || !autoEdgeEnabledRef.get()) {
                                            return@setAnalyzer
                                        }
                                        val nowMs = System.currentTimeMillis()
                                        if (nowMs - lastAnalyzeMs < 150L) {
                                            return@setAnalyzer
                                        }
                                        lastAnalyzeMs = nowMs

                                        val yPlane = proxy.planes.firstOrNull() ?: return@setAnalyzer
                                        val sampleFrame = ImageProcessingEngine.extractOrientedLumaFrame(
                                            yBuffer = yPlane.buffer,
                                            rowStride = yPlane.rowStride,
                                            pixelStride = yPlane.pixelStride,
                                            srcWidth = proxy.width,
                                            srcHeight = proxy.height,
                                            rotationDegrees = proxy.imageInfo.rotationDegrees
                                        ) ?: return@setAnalyzer

                                        val rawQuad = ImageProcessingEngine.detectDocumentCornersFromLuma(
                                            luma = sampleFrame.data,
                                            width = sampleFrame.width,
                                            height = sampleFrame.height
                                        )
                                        val nextState = synchronized(stabilizerLock) {
                                            stabilizer.update(
                                                rawDetection = rawQuad,
                                                nowMs = nowMs,
                                                autoCaptureEnabled = autoCaptureEnabledRef.get(),
                                                isCaptureInFlight = captureInFlightAtomic.get(),
                                                sharpnessScore = sampleFrame.sharpnessScore
                                            )
                                        }
                                        val orientedSize = IntSize(
                                            sampleFrame.orientedSourceWidth,
                                            sampleFrame.orientedSourceHeight
                                        )
                                        mainExecutor.execute {
                                            if (!isViewfinderDisposedRef.get() && autoEdgeEnabledRef.get()) {
                                                if (analysisFrameSize != orientedSize) {
                                                    analysisFrameSize = orientedSize
                                                }
                                                stabilizedState = nextState
                                                if (nextState.shouldTriggerAutoCapture) {
                                                    captureNowAction()
                                                }
                                            }
                                        }
                                    } finally {
                                        proxy.close()
                                    }
                                }

                                cameraProvider.unbindAll()
                                val selector = if (cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                                    CameraSelector.DEFAULT_BACK_CAMERA
                                } else {
                                    CameraSelector.DEFAULT_FRONT_CAMERA
                                }
                                boundCamera = cameraProvider.bindToLifecycle(
                                    lifecycleOwner,
                                    selector,
                                    preview,
                                    imageCapture,
                                    analyzer
                                )
                            }.onFailure {
                                cameraUnavailable = true
                            }
                        }, mainExecutor)
                        previewView
                    },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = if (cameraUnavailable) {
                            "Camera hardware unavailable on this device"
                        } else {
                            "Camera permission needed for live scanning"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White
                    )
                    Text(
                        text = "You can grant Camera access or batch-import document photos directly from your gallery for auto edge detection & OCR.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF94A3B8)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (!hasCameraPermission) {
                            Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                                Text("Grant Camera")
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                batchPhotoPicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                        ) {
                            Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Import Photos")
                        }
                    }
                }
            }

            // Shutter flash feedback overlay
            val flashAlpha by animateFloatAsState(
                targetValue = if (shutterFlash) 0.55f else 0f,
                animationSpec = tween(durationMillis = 150),
                label = "shutter_flash"
            )
            if (flashAlpha > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.White.copy(alpha = flashAlpha))
                )
            }

            // Live Automatic Edge Detection Polygon Overlay (mapped to PreviewView FILL_CENTER transform)
            if (prefs.autoEdgeDetection && stabilizedState.hasValidLock) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val transform = PreviewCoordinateMapper.computeTransform(
                        analysisWidth = analysisFrameSize.width.toFloat(),
                        analysisHeight = analysisFrameSize.height.toFloat(),
                        viewWidth = size.width,
                        viewHeight = size.height,
                        scaleMode = PreviewScaleMode.FILL_CENTER
                    )
                    val corners = transform.quadToPreviewPoints(stabilizedState.displayQuad)
                    val tl = corners[0]
                    val tr = corners[1]
                    val br = corners[2]
                    val bl = corners[3]

                    val quadColor = when (stabilizedState.trackingStatus) {
                        TrackingStatus.LOCKED_STABLE -> SteelOffWhite
                        TrackingStatus.TRACKING -> if (stabilizedState.displayQuad.confidence >= 0.6f) {
                            SteelOffWhite
                        } else {
                            SteelMuted.copy(alpha = 0.9f)
                        }
                        TrackingStatus.HOLDING -> SteelMuted.copy(alpha = 0.65f)
                        TrackingStatus.SEARCHING -> SteelMuted.copy(alpha = 0.5f)
                    }
                    val path = Path().apply {
                        moveTo(tl.x, tl.y)
                        lineTo(tr.x, tr.y)
                        lineTo(br.x, br.y)
                        lineTo(bl.x, bl.y)
                        close()
                    }
                    val fillAlpha = if (stabilizedState.isStableForCapture) 0.14f else 0.08f
                    drawPath(path = path, color = quadColor.copy(alpha = fillAlpha))
                    drawPath(
                        path = path,
                        color = quadColor,
                        style = Stroke(width = if (stabilizedState.isStableForCapture) 5f else 4f)
                    )

                    corners.forEach { corner ->
                        drawCircle(color = quadColor, radius = 10f, center = corner)
                    }
                }
            }

            // Tap-to-focus visual ring
            focusIndicatorCenter?.let { focusPt ->
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawCircle(
                        color = WarmSandAmber.copy(alpha = 0.85f),
                        radius = 30.dp.toPx(),
                        center = focusPt,
                        style = Stroke(width = 2.dp.toPx())
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.75f),
                        radius = 3.5.dp.toPx(),
                        center = focusPt
                    )
                }
            }

            // Edge Confidence Chip
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 14.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                val edgeStatus = when {
                    !prefs.autoEdgeDetection -> "Edge Detection Paused"
                    isCaptureInFlight -> "Capturing Page…"
                    stabilizedState.trackingStatus == TrackingStatus.LOCKED_STABLE -> "Document Edges Locked • Ready"
                    stabilizedState.trackingStatus == TrackingStatus.TRACKING -> "Tracking Document • Hold Steady"
                    stabilizedState.trackingStatus == TrackingStatus.HOLDING -> "Stabilizing Boundary…"
                    else -> "Align document inside frame"
                }
                Text(
                    text = edgeStatus,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (stabilizedState.trackingStatus == TrackingStatus.LOCKED_STABLE) {
                        SteelOffWhite
                    } else {
                        SteelBorder
                    }
                )
            }

            // Smart Pro Scanner (ML Kit Document Scanner launcher)
            OutlinedButton(
                onClick = {
                    val activity = context as? Activity ?: return@OutlinedButton
                    val options = GmsDocumentScannerOptions.Builder()
                        .setGalleryImportAllowed(true)
                        .setPageLimit(20)
                        .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
                        .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
                        .build()
                    GmsDocumentScanning.getClient(options)
                        .getStartScanIntent(activity)
                        .addOnSuccessListener { intentSender ->
                            mlKitScannerLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
                        }
                        .addOnFailureListener {
                            viewModel.showStatus("Using built-in DocLens CameraX edge scanner")
                        }
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp)
                    .testTag("mlkit_smart_scanner_button"),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = Color.Black.copy(alpha = 0.65f),
                    contentColor = SteelOffWhite
                )
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("AI Auto-Scanner Mode")
            }
        }

        // Bottom Capture + Batch Queue Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Batch Photo Picker Import
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                IconButton(
                    onClick = {
                        batchPhotoPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1A2232))
                        .testTag("scanner_gallery_batch_button")
                ) {
                    Icon(Icons.Rounded.PhotoLibrary, contentDescription = "Batch import photos", tint = Color.White)
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text("Gallery", style = MaterialTheme.typography.labelSmall, color = Color(0xFF94A3B8))
            }

            // Shutter Capture Button
            Box(
                modifier = Modifier
                    .size(74.dp)
                    .clip(CircleShape)
                    .border(4.dp, SteelOffWhite, CircleShape)
                    .padding(6.dp)
                    .clip(CircleShape)
                    .background(if (hasCameraPermission && !cameraUnavailable && !isCaptureInFlight) Color.White else Color.White.copy(alpha = 0.4f))
                    .clickable(enabled = hasCameraPermission && !cameraUnavailable && !isCaptureInFlight) { captureNow() }
                    .testTag("scanner_shutter_button"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Camera,
                    contentDescription = "Capture page",
                    tint = Color(0xFF090B10),
                    modifier = Modifier.size(30.dp)
                )
            }

            // Batch Queue Pill with latest thumbnail preview
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Button(
                    onClick = { if (batchQueue.isNotEmpty()) isReviewMode = true },
                    enabled = batchQueue.isNotEmpty(),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .height(52.dp)
                        .testTag("scanner_review_batch_button")
                ) {
                    val lastDraft = batchQueue.lastOrNull()
                    if (lastDraft != null) {
                        AsyncImage(
                            model = File(lastDraft.previewPath),
                            contentDescription = "Last captured page",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(28.dp)
                                .clip(RoundedCornerShape(6.dp))
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text("Batch (${batchQueue.size})")
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text("Review", style = MaterialTheme.typography.labelSmall, color = Color(0xFF94A3B8))
            }
        }
    }
}

@Composable
private fun BatchReviewStudio(
    queue: List<BatchDraftPage>,
    docTitle: String,
    onTitleChange: (String) -> Unit,
    isSaving: Boolean,
    progressLabel: String,
    onBackToCamera: () -> Unit,
    onUpdateQuad: (String, DocumentQuad) -> Unit,
    onSelectFilter: (String, ScanFilter) -> Unit,
    onRotatePage: (String) -> Unit,
    onRemovePage: (String) -> Unit,
    onSaveBatch: () -> Unit
) {
    var selectedIdx by remember { mutableIntStateOf(0) }
    val safeIdx = selectedIdx.coerceIn(0, (queue.size - 1).coerceAtLeast(0))
    val currentPage = queue[safeIdx]
    var isCropEditMode by remember { mutableStateOf(false) }
    var editableQuad by remember(currentPage.id, currentPage.quad) { mutableStateOf(currentPage.quad) }
    var previewSize by remember { mutableStateOf(IntSize(1, 1)) }
    val originalImageSize = remember(currentPage.originalPath) {
        val (w, h) = ImageProcessingEngine.readOrientedDimensions(currentPage.originalPath)
        if (w > 0 && h > 0) IntSize(w, h) else IntSize(1, 1)
    }
    val fittedRect = remember(previewSize, originalImageSize) {
        ImageProcessingEngine.computeFittedImageRect(
            containerWidth = previewSize.width.toFloat(),
            containerHeight = previewSize.height.toFloat(),
            imageWidth = originalImageSize.width.toFloat(),
            imageHeight = originalImageSize.height.toFloat()
        )
    }

    val commitPendingCropIfEditing = {
        if (isCropEditMode) {
            onUpdateQuad(currentPage.id, editableQuad)
            isCropEditMode = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f).padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        commitPendingCropIfEditing()
                        onBackToCamera()
                    }
                ) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Add more pages")
                }
                Column {
                    Text("Batch Studio", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "${queue.size} page(s) • Adjust edges, filters & OCR",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            FilledIconButton(
                onClick = {
                    commitPendingCropIfEditing()
                    onSaveBatch()
                },
                enabled = !isSaving,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("save_batch_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "OCR and Save"
                )
            }
        }

        if (isSaving) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(progressLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }

        OutlinedTextField(
            value = docTitle,
            onValueChange = onTitleChange,
            label = { Text("Document Title") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp)
        )

        // Main Preview / Perspective 4-Corner Crop Editor
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
                .onSizeChanged { previewSize = it }
        ) {
            val imagePath = if (isCropEditMode) currentPage.originalPath else currentPage.previewPath
            AsyncImage(
                model = File(imagePath),
                contentDescription = "Scanned page ${safeIdx + 1}",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )

            if (isCropEditMode) {
                val currentFittedRect by rememberUpdatedState(fittedRect)
                val currentQuad by rememberUpdatedState(editableQuad)
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(currentPage.id) {
                            var activeCorner = -1
                            var grabOffset = Offset.Zero
                            detectDragGestures(
                                onDragStart = { pos ->
                                    val corners = currentFittedRect.quadToCanvasPoints(currentQuad)
                                    val nearestIdx = corners.indices.minByOrNull { idx ->
                                        hypot((corners[idx].x - pos.x).toDouble(), (corners[idx].y - pos.y).toDouble())
                                    } ?: -1
                                    activeCorner = nearestIdx
                                    grabOffset = if (nearestIdx >= 0) corners[nearestIdx] - pos else Offset.Zero
                                },
                                onDragEnd = {
                                    activeCorner = -1
                                    grabOffset = Offset.Zero
                                },
                                onDragCancel = {
                                    activeCorner = -1
                                    grabOffset = Offset.Zero
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    if (activeCorner < 0) return@detectDragGestures
                                    val normalizedTarget = currentFittedRect.canvasToNormalized(change.position + grabOffset)
                                    editableQuad = ImageProcessingEngine.updateQuadCorner(
                                        quad = currentQuad,
                                        cornerIndex = activeCorner,
                                        normalizedTarget = normalizedTarget
                                    )
                                }
                            )
                        }
                ) {
                    val rect = ImageProcessingEngine.computeFittedImageRect(
                        containerWidth = size.width,
                        containerHeight = size.height,
                        imageWidth = originalImageSize.width.toFloat(),
                        imageHeight = originalImageSize.height.toFloat()
                    )
                    val tl = rect.normalizedToCanvas(editableQuad.topLeft)
                    val tr = rect.normalizedToCanvas(editableQuad.topRight)
                    val br = rect.normalizedToCanvas(editableQuad.bottomRight)
                    val bl = rect.normalizedToCanvas(editableQuad.bottomLeft)
                    val path = Path().apply {
                        moveTo(tl.x, tl.y)
                        lineTo(tr.x, tr.y)
                        lineTo(br.x, br.y)
                        lineTo(bl.x, bl.y)
                        close()
                    }
                    drawPath(path, MutedSteelBlue, style = Stroke(width = 4f))
                    listOf(tl, tr, br, bl).forEach { pt ->
                        drawCircle(MutedSteelBlue, radius = 18f, center = pt)
                        drawCircle(Color.White, radius = 9f, center = pt)
                    }
                }
            }
        }

        // Page Tools (Perspective Crop, Rotate, Delete, Filter Chips)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = isCropEditMode,
                onClick = {
                    if (isCropEditMode) {
                        onUpdateQuad(currentPage.id, editableQuad)
                        isCropEditMode = false
                    } else {
                        editableQuad = currentPage.quad
                        isCropEditMode = true
                    }
                },
                label = { Text(if (isCropEditMode) "Apply Perspective Crop" else "Adjust Corners") },
                leadingIcon = { Icon(Icons.Rounded.Crop, contentDescription = null, modifier = Modifier.size(16.dp)) }
            )
            IconButton(
                onClick = {
                    commitPendingCropIfEditing()
                    onRotatePage(currentPage.id)
                }
            ) {
                Icon(Icons.AutoMirrored.Rounded.RotateRight, contentDescription = "Rotate page")
            }
            IconButton(
                onClick = {
                    isCropEditMode = false
                    onRemovePage(currentPage.id)
                }
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "Remove page", tint = MaterialTheme.colorScheme.error)
            }
        }

        // Filter Selector Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            ScanFilter.entries.forEach { filter ->
                FilterChip(
                    selected = currentPage.filter == filter,
                    onClick = {
                        commitPendingCropIfEditing()
                        onSelectFilter(currentPage.id, filter)
                    },
                    label = { Text(filter.label) }
                )
            }
        }

        // Batch Pages Strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            queue.forEachIndexed { idx, page ->
                Surface(
                    modifier = Modifier
                        .size(width = 56.dp, height = 72.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .border(
                            width = if (idx == safeIdx) 2.dp else 1.dp,
                            color = if (idx == safeIdx) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            shape = RoundedCornerShape(10.dp)
                        )
                        .clickable {
                            if (idx != safeIdx) {
                                commitPendingCropIfEditing()
                                selectedIdx = idx
                            }
                        },
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Box {
                        AsyncImage(
                            model = File(page.previewPath),
                            contentDescription = "Batch thumbnail ${idx + 1}",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        Text(
                            text = "${idx + 1}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .background(Color.Black.copy(alpha = 0.7f))
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
            }
        }
    }
}
