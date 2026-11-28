package com.example.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.example.data.local.ScanFilter
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class DocumentQuad(
    val topLeft: Offset = Offset(0.08f, 0.08f),
    val topRight: Offset = Offset(0.92f, 0.08f),
    val bottomRight: Offset = Offset(0.92f, 0.92f),
    val bottomLeft: Offset = Offset(0.08f, 0.92f),
    val confidence: Float = 0.0f
) {
    fun asList(): List<Offset> = listOf(topLeft, topRight, bottomRight, bottomLeft)

    fun isFullFrame(tolerance: Float = 1e-4f): Boolean =
        abs(topLeft.x - 0f) <= tolerance && abs(topLeft.y - 0f) <= tolerance &&
            abs(topRight.x - 1f) <= tolerance && abs(topRight.y - 0f) <= tolerance &&
            abs(bottomRight.x - 1f) <= tolerance && abs(bottomRight.y - 1f) <= tolerance &&
            abs(bottomLeft.x - 0f) <= tolerance && abs(bottomLeft.y - 1f) <= tolerance

    companion object {
        val FULL_FRAME = DocumentQuad(
            topLeft = Offset(0f, 0f),
            topRight = Offset(1f, 0f),
            bottomRight = Offset(1f, 1f),
            bottomLeft = Offset(0f, 1f),
            confidence = 1f
        )
    }
}

data class FittedImageRect(
    val containerWidth: Float,
    val containerHeight: Float,
    val imageWidth: Float,
    val imageHeight: Float,
    val fittedWidth: Float,
    val fittedHeight: Float,
    val offsetX: Float,
    val offsetY: Float,
    val scale: Float
) {
    fun normalizedToCanvas(norm: Offset): Offset = Offset(
        x = offsetX + norm.x.coerceIn(0f, 1f) * fittedWidth,
        y = offsetY + norm.y.coerceIn(0f, 1f) * fittedHeight
    )

    fun canvasToNormalized(canvasPoint: Offset): Offset {
        val safeW = fittedWidth.coerceAtLeast(1f)
        val safeH = fittedHeight.coerceAtLeast(1f)
        return Offset(
            x = ((canvasPoint.x - offsetX) / safeW).coerceIn(0f, 1f),
            y = ((canvasPoint.y - offsetY) / safeH).coerceIn(0f, 1f)
        )
    }

    fun quadToCanvasPoints(quad: DocumentQuad): List<Offset> =
        quad.asList().map(::normalizedToCanvas)
}

object ImageProcessingEngine {

    fun computeFittedImageRect(
        containerWidth: Float,
        containerHeight: Float,
        imageWidth: Float,
        imageHeight: Float
    ): FittedImageRect {
        val safeContainerW = containerWidth.coerceAtLeast(1f)
        val safeContainerH = containerHeight.coerceAtLeast(1f)
        val safeImageW = imageWidth.coerceAtLeast(1f)
        val safeImageH = imageHeight.coerceAtLeast(1f)
        val scale = min(safeContainerW / safeImageW, safeContainerH / safeImageH)
        val fittedW = (safeImageW * scale).coerceAtLeast(1f)
        val fittedH = (safeImageH * scale).coerceAtLeast(1f)
        val offsetX = (safeContainerW - fittedW) / 2f
        val offsetY = (safeContainerH - fittedH) / 2f
        return FittedImageRect(
            containerWidth = safeContainerW,
            containerHeight = safeContainerH,
            imageWidth = safeImageW,
            imageHeight = safeImageH,
            fittedWidth = fittedW,
            fittedHeight = fittedH,
            offsetX = offsetX,
            offsetY = offsetY,
            scale = scale
        )
    }

    fun updateQuadCorner(
        quad: DocumentQuad,
        cornerIndex: Int,
        normalizedTarget: Offset,
        minSpan: Float = 0.08f
    ): DocumentQuad {
        val tx = normalizedTarget.x.coerceIn(0f, 1f)
        val ty = normalizedTarget.y.coerceIn(0f, 1f)
        return when (cornerIndex) {
            0 -> {
                val maxX = (min(quad.topRight.x, quad.bottomRight.x) - minSpan).coerceAtLeast(0f)
                val maxY = (min(quad.bottomLeft.y, quad.bottomRight.y) - minSpan).coerceAtLeast(0f)
                quad.copy(topLeft = Offset(tx.coerceIn(0f, maxX), ty.coerceIn(0f, maxY)))
            }
            1 -> {
                val minX = (max(quad.topLeft.x, quad.bottomLeft.x) + minSpan).coerceAtMost(1f)
                val maxY = (min(quad.bottomLeft.y, quad.bottomRight.y) - minSpan).coerceAtLeast(0f)
                quad.copy(topRight = Offset(tx.coerceIn(minX, 1f), ty.coerceIn(0f, maxY)))
            }
            2 -> {
                val minX = (max(quad.topLeft.x, quad.bottomLeft.x) + minSpan).coerceAtMost(1f)
                val minY = (max(quad.topLeft.y, quad.topRight.y) + minSpan).coerceAtMost(1f)
                quad.copy(bottomRight = Offset(tx.coerceIn(minX, 1f), ty.coerceIn(minY, 1f)))
            }
            3 -> {
                val maxX = (min(quad.topRight.x, quad.bottomRight.x) - minSpan).coerceAtLeast(0f)
                val minY = (max(quad.topLeft.y, quad.topRight.y) + minSpan).coerceAtMost(1f)
                quad.copy(bottomLeft = Offset(tx.coerceIn(0f, maxX), ty.coerceIn(minY, 1f)))
            }
            else -> quad
        }
    }

    /**
     * Fast automatic document edge & corner detector using luminance gradients on a downscaled
     * image. Works offline in real-time on CameraX ImageAnalysis frames and imported photos.
     */
    fun detectDocumentCorners(bitmap: Bitmap): DocumentQuad {
        val sampleW = 96
        val sampleH = 128
        val scaled = Bitmap.createScaledBitmap(bitmap, sampleW, sampleH, true)
        val pixels = IntArray(sampleW * sampleH)
        scaled.getPixels(pixels, 0, sampleW, 0, 0, sampleW, sampleH)
        if (scaled != bitmap) scaled.recycle()

        val luma = IntArray(sampleW * sampleH)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            luma[i] = (r * 77 + g * 150 + b * 29) shr 8
        }

        // Find strong edge points in each quadrant relative to image center
        val centerLuma = luma[(sampleH / 2) * sampleW + (sampleW / 2)]
        val minEdgeThreshold = 28

        var bestTL = Offset(0.08f, 0.08f)
        var bestTR = Offset(0.92f, 0.08f)
        var bestBR = Offset(0.92f, 0.92f)
        var bestBL = Offset(0.08f, 0.92f)

        var scoreTL = -1f
        var scoreTR = -1f
        var scoreBR = -1f
        var scoreBL = -1f
        var edgeHits = 0

        for (y in 4 until sampleH - 4) {
            for (x in 4 until sampleW - 4) {
                val idx = y * sampleW + x
                val gx = abs(luma[idx + 1] - luma[idx - 1])
                val gy = abs(luma[idx + sampleW] - luma[idx - sampleW])
                val grad = gx + gy
                if (grad < minEdgeThreshold) continue

                // Prefer edges separating bright paper interior from darker background
                val nx = x.toFloat() / sampleW
                val ny = y.toFloat() / sampleH
                val distFromCenter = hypot((nx - 0.5f).toDouble(), (ny - 0.5f).toDouble()).toFloat()
                val paperBonus = if (abs(luma[idx] - centerLuma) < 75) 1.25f else 0.85f
                val score = grad * distFromCenter * paperBonus
                edgeHits++

                if (nx < 0.45f && ny < 0.45f && nx > 0.03f && ny > 0.03f) {
                    if (score > scoreTL) {
                        scoreTL = score
                        bestTL = Offset(nx, ny)
                    }
                } else if (nx > 0.55f && ny < 0.45f && nx < 0.97f && ny > 0.03f) {
                    if (score > scoreTR) {
                        scoreTR = score
                        bestTR = Offset(nx, ny)
                    }
                } else if (nx > 0.55f && ny > 0.55f && nx < 0.97f && ny < 0.97f) {
                    if (score > scoreBR) {
                        scoreBR = score
                        bestBR = Offset(nx, ny)
                    }
                } else if (nx < 0.45f && ny > 0.55f && nx > 0.03f && ny < 0.97f) {
                    if (score > scoreBL) {
                        scoreBL = score
                        bestBL = Offset(nx, ny)
                    }
                }
            }
        }

        // Validate quad geometry (minimum area & convexity sanity)
        val widthTop = bestTR.x - bestTL.x
        val widthBottom = bestBR.x - bestBL.x
        val heightLeft = bestBL.y - bestTL.y
        val heightRight = bestBR.y - bestTR.y

        val valid = widthTop > 0.25f && widthBottom > 0.25f &&
            heightLeft > 0.25f && heightRight > 0.25f &&
            scoreTL > 0f && scoreTR > 0f && scoreBR > 0f && scoreBL > 0f

        if (!valid) {
            return DocumentQuad(confidence = 0.25f)
        }

        val conf = min(0.98f, 0.45f + (edgeHits / 900f))
        return DocumentQuad(
            topLeft = bestTL,
            topRight = bestTR,
            bottomRight = bestBR,
            bottomLeft = bestBL,
            confidence = conf
        )
    }

    /**
     * Performs 4-corner perspective warp (like CamScanner) using Android Matrix.setPolyToPoly.
     */
    fun warpPerspective(source: Bitmap, quad: DocumentQuad): Bitmap {
        val w = source.width.toFloat()
        val h = source.height.toFloat()

        val tlX = quad.topLeft.x.coerceIn(0f, 1f) * w
        val tlY = quad.topLeft.y.coerceIn(0f, 1f) * h
        val trX = quad.topRight.x.coerceIn(0f, 1f) * w
        val trY = quad.topRight.y.coerceIn(0f, 1f) * h
        val brX = quad.bottomRight.x.coerceIn(0f, 1f) * w
        val brY = quad.bottomRight.y.coerceIn(0f, 1f) * h
        val blX = quad.bottomLeft.x.coerceIn(0f, 1f) * w
        val blY = quad.bottomLeft.y.coerceIn(0f, 1f) * h

        val topW = hypot((trX - tlX).toDouble(), (trY - tlY).toDouble()).toFloat()
        val bottomW = hypot((brX - blX).toDouble(), (brY - blY).toDouble()).toFloat()
        val leftH = hypot((blX - tlX).toDouble(), (blY - tlY).toDouble()).toFloat()
        val rightH = hypot((brX - trX).toDouble(), (brY - trY).toDouble()).toFloat()

        val targetW = max(120, max(topW, bottomW).toInt()).coerceAtMost(2200)
        val targetH = max(120, max(leftH, rightH).toInt()).coerceAtMost(3000)

        val srcPoints = floatArrayOf(tlX, tlY, trX, trY, brX, brY, blX, blY)
        val dstPoints = floatArrayOf(
            0f, 0f,
            targetW.toFloat(), 0f,
            targetW.toFloat(), targetH.toFloat(),
            0f, targetH.toFloat()
        )

        val matrix = Matrix()
        val mapped = matrix.setPolyToPoly(srcPoints, 0, dstPoints, 0, 4)
        if (!mapped) return source.copy(Bitmap.Config.ARGB_8888, false)

        val output = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(source, matrix, paint)
        return output
    }

    fun applyDocumentFilter(source: Bitmap, filter: ScanFilter): Bitmap {
        return when (filter) {
            ScanFilter.ORIGINAL -> source.copy(Bitmap.Config.ARGB_8888, false)
            ScanFilter.MAGIC_COLOR -> applyColorMatrix(
                source,
                contrast = 1.32f,
                brightness = 14f,
                saturation = 1.18f
            )
            ScanFilter.GRAYSCALE -> applyColorMatrix(
                source,
                contrast = 1.38f,
                brightness = 10f,
                saturation = 0f
            )
            ScanFilter.CRISP_BW -> applyAdaptiveCrispThreshold(source)
        }
    }

    private fun applyColorMatrix(
        source: Bitmap,
        contrast: Float,
        brightness: Float,
        saturation: Float
    ): Bitmap {
        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        val satMatrix = ColorMatrix().apply { setSaturation(saturation) }
        val translate = (-0.5f * contrast + 0.5f) * 255f + brightness
        val contrastMatrix = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, translate,
                0f, contrast, 0f, 0f, translate,
                0f, 0f, contrast, 0f, translate,
                0f, 0f, 0f, 1f, 0f
            )
        )
        satMatrix.postConcat(contrastMatrix)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(satMatrix)
        }
        canvas.drawBitmap(source, 0f, 0f, paint)
        return out
    }

    private fun applyAdaptiveCrispThreshold(source: Bitmap): Bitmap {
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)

        val luma = IntArray(w * h)
        var sum = 0L
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val y = (r * 77 + g * 150 + b * 29) shr 8
            luma[i] = y
            sum += y
        }
        val globalMean = (sum / max(1, pixels.size)).toInt()
        val cutoff = (globalMean * 0.88f).toInt().coerceIn(70, 200)

        for (i in pixels.indices) {
            val v = luma[i]
            val outGray = when {
                v >= cutoff + 18 -> 255
                v <= cutoff - 18 -> 18
                else -> (((v - (cutoff - 18)) * 237) / 36).coerceIn(18, 255)
            }
            pixels[i] = (0xFF shl 24) or (outGray shl 16) or (outGray shl 8) or outGray
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    fun rotateBitmap(source: Bitmap, degrees: Float): Bitmap {
        if (degrees % 360f == 0f) return source
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    fun stampSignatureOnBitmap(
        pageBitmap: Bitmap,
        signatureBitmap: Bitmap,
        normalizedCenterX: Float = 0.50f,
        normalizedCenterY: Float = 0.72f,
        widthFraction: Float = 0.36f,
        heightFraction: Float = 0.14f,
        rotationDegrees: Float = 0f
    ): Bitmap {
        val out = pageBitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val targetW = (out.width * widthFraction).coerceAtLeast(48f)
        val targetH = (out.height * heightFraction).coerceAtLeast(24f)

        val cx = out.width * normalizedCenterX.coerceIn(0.02f, 0.98f)
        val cy = out.height * normalizedCenterY.coerceIn(0.02f, 0.98f)

        val dst = RectF(
            -targetW / 2f,
            -targetH / 2f,
            targetW / 2f,
            targetH / 2f
        )
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(rotationDegrees)
        canvas.drawBitmap(signatureBitmap, null, dst, paint)
        canvas.restore()
        return out
    }

    fun decodeSampledBitmap(path: String, maxDimension: Int = 1800): Bitmap? {
        val file = File(path)
        if (!file.exists()) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        val maxSide = max(opts.outWidth, opts.outHeight)
        var inSample = 1
        while (maxSide / inSample > maxDimension) {
            inSample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = inSample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(path, decodeOpts)
    }

    fun saveBitmapAsJpeg(bitmap: Bitmap, file: File, quality: Int = 92) {
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
        }
    }
}
