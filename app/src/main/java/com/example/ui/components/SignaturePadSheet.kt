package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.ui.theme.SteelMistBlue
import kotlin.math.max
import kotlin.math.min

private data class InkStroke(
    val points: List<Offset>,
    val color: Color,
    val widthPx: Float
)

/**
 * Inspired by spell.sh/docs/signature: smooth vector ink pad with customizable ink,
 * stroke thickness, undo/clear, and high-resolution transparent Bitmap export for PDF stamping.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignaturePadSheet(
    onDismiss: () -> Unit,
    onApplySignature: (signatureBitmap: Bitmap) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val strokes = remember { mutableStateListOf<InkStroke>() }
    var activePoints by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var canvasSize by remember { mutableStateOf(IntSize(800, 420)) }

    val inkColors = listOf(
        Color(0xFF0F172A), // Classic Ink Black (great on white paper)
        Color(0xFF1D4ED8), // Royal Signature Blue
        Color(0xFFDC2626), // Stamp Red
        SteelMistBlue      // Slate Teal Ink
    )
    val tipSizes = listOf(4.5f, 7.5f, 11.5f)
    var selectedColor by remember { mutableStateOf(inkColors[0]) }
    var strokeThickness by remember { mutableFloatStateOf(tipSizes[1]) }

    val currentColor by rememberUpdatedState(selectedColor)
    val currentThickness by rememberUpdatedState(strokeThickness)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Draw,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Digital Signature Pad",
                            style = MaterialTheme.typography.titleLarge
                        )
                        Text(
                            text = "Draw your signature, then tap Ok to move & resize",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row {
                    IconButton(
                        onClick = { if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex) },
                        enabled = strokes.isNotEmpty(),
                        modifier = Modifier.testTag("signature_undo_button")
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo stroke")
                    }
                    IconButton(
                        onClick = {
                            strokes.clear()
                            activePoints = emptyList()
                        },
                        enabled = strokes.isNotEmpty(),
                        modifier = Modifier.testTag("signature_clear_button")
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Clear signature")
                    }
                }
            }

            // Crisp paper-white canvas so signature ink renders identically to page & PDF output
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(210.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFFF8FAFC))
                    .border(1.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
                    .onSizeChanged { canvasSize = it }
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { offset ->
                                activePoints = listOf(offset)
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                activePoints = activePoints + change.position
                            },
                            onDragEnd = {
                                if (activePoints.isNotEmpty()) {
                                    strokes.add(InkStroke(activePoints, currentColor, currentThickness))
                                }
                                activePoints = emptyList()
                            },
                            onDragCancel = {
                                if (activePoints.isNotEmpty()) {
                                    strokes.add(InkStroke(activePoints, currentColor, currentThickness))
                                }
                                activePoints = emptyList()
                            }
                        )
                    }
                    .testTag("signature_canvas")
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    // Subtle baseline guide
                    val baselineY = size.height * 0.78f
                    drawLine(
                        color = Color(0xFFCBD5E1),
                        start = Offset(32f, baselineY),
                        end = Offset(size.width - 32f, baselineY),
                        strokeWidth = 2f
                    )

                    fun drawSmoothStroke(points: List<Offset>, color: Color, width: Float) {
                        if (points.isEmpty()) return
                        if (points.size == 1) {
                            drawCircle(color = color, radius = width / 2f, center = points.first())
                            return
                        }
                        val path = androidx.compose.ui.graphics.Path().apply {
                            moveTo(points.first().x, points.first().y)
                            for (i in 1 until points.size) {
                                val prev = points[i - 1]
                                val curr = points[i]
                                quadraticTo(
                                    prev.x,
                                    prev.y,
                                    (prev.x + curr.x) / 2f,
                                    (prev.y + curr.y) / 2f
                                )
                            }
                            lineTo(points.last().x, points.last().y)
                        }
                        drawPath(
                            path = path,
                            color = color,
                            style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )
                    }

                    strokes.forEach { s -> drawSmoothStroke(s.points, s.color, s.widthPx) }
                    if (activePoints.isNotEmpty()) {
                        drawSmoothStroke(activePoints, selectedColor, strokeThickness)
                    }
                }

                if (strokes.isEmpty() && activePoints.isEmpty()) {
                    Text(
                        text = "Draw signature here",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFF94A3B8),
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
            }

            // Ink colors & pen tip weights
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Ink", style = MaterialTheme.typography.labelMedium)
                    inkColors.forEach { color ->
                        val isSelected = selectedColor == color
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(color)
                                .border(
                                    width = if (isSelected) 2.5.dp else 1.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.5f),
                                    shape = CircleShape
                                )
                                .clickable { selectedColor = color }
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Tip", style = MaterialTheme.typography.labelMedium)
                    tipSizes.forEachIndexed { idx, tip ->
                        val isSelected = strokeThickness == tip
                        val dotDp = when (idx) {
                            0 -> 6.dp
                            1 -> 10.dp
                            else -> 14.dp
                        }
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isSelected) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.surfaceVariant
                                )
                                .border(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                    shape = CircleShape
                                )
                                .clickable { strokeThickness = tip },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(dotDp)
                                    .clip(CircleShape)
                                    .background(selectedColor)
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Text("Cancel")
                }
                Button(
                    onClick = {
                        val bmp = renderSignatureToBitmap(strokes, canvasSize)
                        onApplySignature(bmp)
                        onDismiss()
                    },
                    enabled = strokes.isNotEmpty(),
                    modifier = Modifier
                        .weight(1.4f)
                        .height(48.dp)
                        .testTag("apply_signature_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Ok")
                }
            }
        }
    }
}

private fun renderSignatureToBitmap(strokes: List<InkStroke>, size: IntSize): Bitmap {
    val allPoints = strokes.flatMap { it.points }
    if (allPoints.isEmpty()) {
        return Bitmap.createBitmap(300, 120, Bitmap.Config.ARGB_8888)
    }

    val maxStroke = strokes.maxOfOrNull { it.widthPx } ?: 7f
    val pad = (maxStroke * 2f).coerceAtLeast(18f)

    var minX = Float.MAX_VALUE
    var minY = Float.MAX_VALUE
    var maxX = Float.MIN_VALUE
    var maxY = Float.MIN_VALUE
    for (pt in allPoints) {
        if (pt.x < minX) minX = pt.x
        if (pt.y < minY) minY = pt.y
        if (pt.x > maxX) maxX = pt.x
        if (pt.y > maxY) maxY = pt.y
    }

    val canvasW = size.width.coerceAtLeast(320).toFloat()
    val rawW = (maxX - minX) + pad * 2f
    val minCropW = min(canvasW, max(rawW, 180f))
    val centerX = (minX + maxX) / 2f
    val cropLeft = if (rawW < minCropW) {
        (centerX - minCropW / 2f)
    } else {
        minX - pad
    }
    val cropTop = minY - pad
    val outW = max(rawW, minCropW).toInt().coerceAtLeast(180)
    val outH = ((maxY - minY) + pad * 2f).toInt().coerceAtLeast(72)

    val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.translate(-cropLeft, -cropTop)

    for (stroke in strokes) {
        if (stroke.points.isEmpty()) continue
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = stroke.color.toArgb()
            style = Paint.Style.STROKE
            strokeWidth = stroke.widthPx * 1.6f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        if (stroke.points.size == 1) {
            paint.style = Paint.Style.FILL
            canvas.drawCircle(stroke.points[0].x, stroke.points[0].y, (stroke.widthPx * 1.6f) / 2f, paint)
            continue
        }
        val path = Path().apply {
            moveTo(stroke.points.first().x, stroke.points.first().y)
            for (i in 1 until stroke.points.size) {
                val prev = stroke.points[i - 1]
                val curr = stroke.points[i]
                quadTo(
                    prev.x,
                    prev.y,
                    (prev.x + curr.x) / 2f,
                    (prev.y + curr.y) / 2f
                )
            }
            lineTo(stroke.points.last().x, stroke.points.last().y)
        }
        canvas.drawPath(path, paint)
    }
    return bitmap
}
