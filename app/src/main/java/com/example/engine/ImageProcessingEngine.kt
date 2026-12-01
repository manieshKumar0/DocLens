package com.example.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.media.ExifInterface
import androidx.compose.ui.geometry.Offset
import com.example.data.local.ScanFilter
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class ExifOrientationTransform(
    val rotationDegrees: Int,
    val flipHorizontal: Boolean,
    val swapsDimensions: Boolean
) {
    val isIdentity: Boolean
        get() = rotationDegrees == 0 && !flipHorizontal

    companion object {
        const val EXIF_UNDEFINED = 0
        const val EXIF_NORMAL = 1
        const val EXIF_FLIP_HORIZONTAL = 2
        const val EXIF_ROTATE_180 = 3
        const val EXIF_FLIP_VERTICAL = 4
        const val EXIF_TRANSPOSE = 5
        const val EXIF_ROTATE_90 = 6
        const val EXIF_TRANSVERSE = 7
        const val EXIF_ROTATE_270 = 8

        fun fromExifCode(orientation: Int): ExifOrientationTransform = when (orientation) {
            EXIF_FLIP_HORIZONTAL -> ExifOrientationTransform(
                rotationDegrees = 0,
                flipHorizontal = true,
                swapsDimensions = false
            )
            EXIF_ROTATE_180 -> ExifOrientationTransform(
                rotationDegrees = 180,
                flipHorizontal = false,
                swapsDimensions = false
            )
            EXIF_FLIP_VERTICAL -> ExifOrientationTransform(
                rotationDegrees = 180,
                flipHorizontal = true,
                swapsDimensions = false
            )
            EXIF_TRANSPOSE -> ExifOrientationTransform(
                rotationDegrees = 90,
                flipHorizontal = true,
                swapsDimensions = true
            )
            EXIF_ROTATE_90 -> ExifOrientationTransform(
                rotationDegrees = 90,
                flipHorizontal = false,
                swapsDimensions = true
            )
            EXIF_TRANSVERSE -> ExifOrientationTransform(
                rotationDegrees = 270,
                flipHorizontal = true,
                swapsDimensions = true
            )
            EXIF_ROTATE_270 -> ExifOrientationTransform(
                rotationDegrees = 270,
                flipHorizontal = false,
                swapsDimensions = true
            )
            else -> ExifOrientationTransform(
                rotationDegrees = 0,
                flipHorizontal = false,
                swapsDimensions = false
            )
        }
    }
}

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

data class LumaSampleFrame(
    val data: IntArray,
    val width: Int,
    val height: Int,
    val orientedSourceWidth: Int,
    val orientedSourceHeight: Int,
    val sharpnessScore: Float
)

private data class LineModel(
    val slope: Float,
    val intercept: Float,
    val inlierCount: Int,
    val inlierScore: Float
)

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
     * Extracts an aspect-preserving, rotation-corrected luminance frame directly from a CameraX
     * Y-plane buffer, respecting rowStride and pixelStride without JPEG compression or ARGB
     * bitmap allocation. Also measures native-resolution center sharpness for blur gating.
     */
    fun extractOrientedLumaFrame(
        yBuffer: ByteBuffer,
        rowStride: Int,
        pixelStride: Int,
        srcWidth: Int,
        srcHeight: Int,
        rotationDegrees: Int,
        targetMaxDim: Int = 160
    ): LumaSampleFrame? {
        if (srcWidth <= 0 || srcHeight <= 0 || rowStride <= 0 || pixelStride <= 0) return null
        val buf = yBuffer.duplicate().apply { rewind() }
        val limit = buf.limit()
        if (limit <= 0) return null

        val (orientedW, orientedH) = PreviewCoordinateMapper.orientedDimensions(
            rawWidth = srcWidth,
            rawHeight = srcHeight,
            rotationDegrees = rotationDegrees
        )
        val scale = targetMaxDim.toFloat() / max(orientedW, orientedH).toFloat()
        val sampleW = (orientedW * scale).roundToInt().coerceAtLeast(32)
        val sampleH = (orientedH * scale).roundToInt().coerceAtLeast(32)

        val luma = IntArray(sampleW * sampleH)
        for (dy in 0 until sampleH) {
            val ry = (dy + 0.5f) / sampleH
            for (dx in 0 until sampleW) {
                val rx = (dx + 0.5f) / sampleW
                val srcNorm = PreviewCoordinateMapper.mapRotatedNormToSourceNorm(rx, ry, rotationDegrees)
                val sx = (srcNorm.x * (srcWidth - 1)).roundToInt().coerceIn(0, srcWidth - 1)
                val sy = (srcNorm.y * (srcHeight - 1)).roundToInt().coerceIn(0, srcHeight - 1)
                val idx = sy * rowStride + sx * pixelStride
                luma[dy * sampleW + dx] = if (idx in 0 until limit) (buf.get(idx).toInt() and 0xFF) else 0
            }
        }

        val sharpness = computeNativeCenterSharpness(
            buf = buf,
            limit = limit,
            rowStride = rowStride,
            pixelStride = pixelStride,
            srcWidth = srcWidth,
            srcHeight = srcHeight
        )

        return LumaSampleFrame(
            data = luma,
            width = sampleW,
            height = sampleH,
            orientedSourceWidth = orientedW,
            orientedSourceHeight = orientedH,
            sharpnessScore = sharpness
        )
    }

    private fun computeNativeCenterSharpness(
        buf: ByteBuffer,
        limit: Int,
        rowStride: Int,
        pixelStride: Int,
        srcWidth: Int,
        srcHeight: Int
    ): Float {
        if (srcWidth < 16 || srcHeight < 16) return 1f
        val step = if (min(srcWidth, srcHeight) >= 480) 2 else 1
        val halfSpan = 32 * step
        val cx = srcWidth / 2
        val cy = srcHeight / 2
        val startX = (cx - halfSpan).coerceAtLeast(step)
        val endX = (cx + halfSpan).coerceAtMost(srcWidth - 1 - step)
        val startY = (cy - halfSpan).coerceAtLeast(step)
        val endY = (cy + halfSpan).coerceAtMost(srcHeight - 1 - step)

        var lapSum = 0L
        var samples = 0
        var y = startY
        while (y <= endY) {
            val rowBase = y * rowStride
            val upBase = (y - step) * rowStride
            val downBase = (y + step) * rowStride
            var x = startX
            while (x <= endX) {
                val xOff = x * pixelStride
                val cIdx = rowBase + xOff
                val lIdx = rowBase + (x - step) * pixelStride
                val rIdx = rowBase + (x + step) * pixelStride
                val uIdx = upBase + xOff
                val dIdx = downBase + xOff
                if (cIdx in 0 until limit && lIdx in 0 until limit && rIdx in 0 until limit &&
                    uIdx in 0 until limit && dIdx in 0 until limit
                ) {
                    val c = buf.get(cIdx).toInt() and 0xFF
                    val l = buf.get(lIdx).toInt() and 0xFF
                    val r = buf.get(rIdx).toInt() and 0xFF
                    val u = buf.get(uIdx).toInt() and 0xFF
                    val d = buf.get(dIdx).toInt() and 0xFF
                    lapSum += abs(4 * c - l - r - u - d)
                    samples++
                }
                x += step * 2
            }
            y += step * 2
        }
        if (samples == 0) return 0.5f
        val meanLap = lapSum.toFloat() / samples.toFloat()
        return (meanLap / 18f).coerceIn(0f, 1f)
    }

    /**
     * Fast automatic document edge & corner detector using smoothed luminance gradients on an
     * aspect-preserving downscaled bitmap.
     */
    fun detectDocumentCorners(bitmap: Bitmap): DocumentQuad {
        val maxSide = max(bitmap.width, bitmap.height).coerceAtLeast(1)
        val scale = 160f / maxSide.toFloat()
        val sampleW = (bitmap.width * scale).roundToInt().coerceAtLeast(32)
        val sampleH = (bitmap.height * scale).roundToInt().coerceAtLeast(32)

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
        return detectDocumentCornersFromLuma(luma, sampleW, sampleH)
    }

    /**
     * Pure luminance document boundary detector combining 3x3 binomial smoothing, outer-margin
     * directional edge sweeps, trimmed consensus line fitting, and perimeter support validation.
     */
    fun detectDocumentCornersFromLuma(
        luma: IntArray,
        width: Int,
        height: Int
    ): DocumentQuad {
        if (width < 24 || height < 24 || luma.size < width * height) {
            return DocumentQuad(confidence = 0.15f)
        }

        // 3x3 binomial smoothing suppresses shot noise and fine interior print texture
        val smooth = IntArray(width * height)
        for (y in 0 until height) {
            val ym = max(0, y - 1)
            val yp = min(height - 1, y + 1)
            for (x in 0 until width) {
                val xm = max(0, x - 1)
                val xp = min(width - 1, x + 1)
                val acc = luma[ym * width + xm] + 2 * luma[ym * width + x] + luma[ym * width + xp] +
                    2 * luma[y * width + xm] + 4 * luma[y * width + x] + 2 * luma[y * width + xp] +
                    luma[yp * width + xm] + 2 * luma[yp * width + x] + luma[yp * width + xp]
                smooth[y * width + x] = acc shr 4
            }
        }

        val gxArr = IntArray(width * height)
        val gyArr = IntArray(width * height)
        val gradArr = IntArray(width * height)
        var gradSum = 0L
        var gradCount = 0

        for (y in 2 until height - 2) {
            for (x in 2 until width - 2) {
                val idx = y * width + x
                val gx = smooth[idx + 1] - smooth[idx - 1]
                val gy = smooth[idx + width] - smooth[idx - width]
                val g = abs(gx) + abs(gy)
                gxArr[idx] = gx
                gyArr[idx] = gy
                gradArr[idx] = g
                gradSum += g
                gradCount++
            }
        }

        val avgGrad = if (gradCount > 0) gradSum.toFloat() / gradCount.toFloat() else 0f
        if (avgGrad < 2.2f) {
            return DocumentQuad(confidence = 0.15f)
        }
        val edgeThresh = max(18f, avgGrad * 2.1f)

        val lineQuad = detectQuadViaBoundaryLines(
            width = width,
            height = height,
            gxArr = gxArr,
            gyArr = gyArr,
            gradArr = gradArr,
            edgeThresh = edgeThresh
        )
        if (lineQuad != null) {
            return lineQuad
        }

        return detectQuadViaQuadrantFallback(
            width = width,
            height = height,
            gradArr = gradArr,
            edgeThresh = edgeThresh
        )
    }

    private fun detectQuadViaBoundaryLines(
        width: Int,
        height: Int,
        gxArr: IntArray,
        gyArr: IntArray,
        gradArr: IntArray,
        edgeThresh: Float
    ): DocumentQuad? {
        val strips = 24
        val topPts = ArrayList<Offset>(strips)
        val bottomPts = ArrayList<Offset>(strips)
        val leftPts = ArrayList<Offset>(strips)
        val rightPts = ArrayList<Offset>(strips)

        val xMin = max(3, (width * 0.12f).roundToInt())
        val xMax = min(width - 4, (width * 0.88f).roundToInt())
        val yMin = max(3, (height * 0.12f).roundToInt())
        val yMax = min(height - 4, (height * 0.88f).roundToInt())

        val yMidLow = (height * 0.46f).roundToInt()
        val yMidHigh = (height * 0.54f).roundToInt()
        val xMidLow = (width * 0.46f).roundToInt()
        val xMidHigh = (width * 0.54f).roundToInt()

        for (s in 0 until strips) {
            val frac = if (strips == 1) 0.5f else s.toFloat() / (strips - 1).toFloat()
            val x = (xMin + frac * (xMax - xMin)).roundToInt().coerceIn(2, width - 3)
            val y = (yMin + frac * (yMax - yMin)).roundToInt().coerceIn(2, height - 3)

            findOutermostEdgeInColumn(x, 2, yMidLow, 1, width, gyArr, gradArr, edgeThresh)?.let {
                topPts.add(Offset(x.toFloat(), it.toFloat()))
            }
            findOutermostEdgeInColumn(x, height - 3, yMidHigh, -1, width, gyArr, gradArr, edgeThresh)?.let {
                bottomPts.add(Offset(x.toFloat(), it.toFloat()))
            }
            findOutermostEdgeInRow(y, 2, xMidLow, 1, width, gxArr, gradArr, edgeThresh)?.let {
                leftPts.add(Offset(it.toFloat(), y.toFloat()))
            }
            findOutermostEdgeInRow(y, width - 3, xMidHigh, -1, width, gxArr, gradArr, edgeThresh)?.let {
                rightPts.add(Offset(it.toFloat(), y.toFloat()))
            }
        }

        val topLine = fitConsensusLine(topPts, dependentIsY = true) ?: return null
        val bottomLine = fitConsensusLine(bottomPts, dependentIsY = true) ?: return null
        val leftLine = fitConsensusLine(leftPts, dependentIsY = false) ?: return null
        val rightLine = fitConsensusLine(rightPts, dependentIsY = false) ?: return null

        val tlPx = intersectHorizontalAndVertical(topLine, leftLine) ?: return null
        val trPx = intersectHorizontalAndVertical(topLine, rightLine) ?: return null
        val brPx = intersectHorizontalAndVertical(bottomLine, rightLine) ?: return null
        val blPx = intersectHorizontalAndVertical(bottomLine, leftLine) ?: return null

        val candidate = DocumentQuad(
            topLeft = Offset(tlPx.x / width.toFloat(), tlPx.y / height.toFloat()),
            topRight = Offset(trPx.x / width.toFloat(), trPx.y / height.toFloat()),
            bottomRight = Offset(brPx.x / width.toFloat(), brPx.y / height.toFloat()),
            bottomLeft = Offset(blPx.x / width.toFloat(), blPx.y / height.toFloat()),
            confidence = 0f
        )

        val validation = QuadGeometryValidator.validate(candidate)
        if (!validation.isValid) return null

        val support = measurePerimeterEdgeSupport(validation.normalizedQuad, width, height, gradArr, edgeThresh * 0.72f)
        if (support < 0.35f) return null

        val inlierRatio = ((topLine.inlierCount + bottomLine.inlierCount + leftLine.inlierCount + rightLine.inlierCount) /
            (4f * strips.toFloat())).coerceIn(0f, 1f)
        val conf = (0.38f + 0.42f * support + 0.18f * inlierRatio).coerceIn(0.35f, 0.98f)
        return validation.normalizedQuad.copy(confidence = conf)
    }

    private fun findOutermostEdgeInColumn(
        x: Int,
        startY: Int,
        endY: Int,
        step: Int,
        width: Int,
        dirGradArr: IntArray,
        gradArr: IntArray,
        edgeThresh: Float
    ): Int? {
        var y = startY
        while (if (step > 0) y <= endY else y >= endY) {
            val idx = y * width + x
            val g = gradArr[idx]
            if (g >= edgeThresh && abs(dirGradArr[idx]) >= g * 0.45f) {
                var bestY = y
                var bestG = g
                for (offset in 1..3) {
                    val ny = y + step * offset
                    if ((step > 0 && ny <= endY) || (step < 0 && ny >= endY)) {
                        val nIdx = ny * width + x
                        if (gradArr[nIdx] > bestG) {
                            bestG = gradArr[nIdx]
                            bestY = ny
                        }
                    }
                }
                return bestY
            }
            y += step
        }
        return null
    }

    private fun findOutermostEdgeInRow(
        y: Int,
        startX: Int,
        endX: Int,
        step: Int,
        width: Int,
        dirGradArr: IntArray,
        gradArr: IntArray,
        edgeThresh: Float
    ): Int? {
        var x = startX
        val rowOffset = y * width
        while (if (step > 0) x <= endX else x >= endX) {
            val idx = rowOffset + x
            val g = gradArr[idx]
            if (g >= edgeThresh && abs(dirGradArr[idx]) >= g * 0.45f) {
                var bestX = x
                var bestG = g
                for (offset in 1..3) {
                    val nx = x + step * offset
                    if ((step > 0 && nx <= endX) || (step < 0 && nx >= endX)) {
                        val nIdx = rowOffset + nx
                        if (gradArr[nIdx] > bestG) {
                            bestG = gradArr[nIdx]
                            bestX = nx
                        }
                    }
                }
                return bestX
            }
            x += step
        }
        return null
    }

    private fun fitConsensusLine(
        points: List<Offset>,
        dependentIsY: Boolean,
        residualThreshold: Float = 2.6f,
        maxAbsSlope: Float = 0.65f,
        minInliers: Int = 6
    ): LineModel? {
        if (points.size < minInliers) return null
        val coords = points.map { p -> if (dependentIsY) p.x to p.y else p.y to p.x }

        var bestSlope = 0f
        var bestIntercept = 0f
        var bestCount = 0
        var bestScore = -1f

        for (i in 0 until coords.size) {
            val (u1, v1) = coords[i]
            for (j in i + 1 until coords.size) {
                val (u2, v2) = coords[j]
                val du = u2 - u1
                if (abs(du) < 4f) continue
                val slope = (v2 - v1) / du
                if (abs(slope) > maxAbsSlope) continue
                val intercept = v1 - slope * u1

                var count = 0
                var score = 0f
                for ((u, v) in coords) {
                    val res = abs(v - (slope * u + intercept))
                    if (res <= residualThreshold) {
                        count++
                        score += 1f - (res / residualThreshold) * 0.5f
                    }
                }
                if (count > bestCount || (count == bestCount && score > bestScore)) {
                    bestCount = count
                    bestScore = score
                    bestSlope = slope
                    bestIntercept = intercept
                }
            }
        }

        if (bestCount < minInliers) return null

        // Refit least squares across consensus inliers
        var sumU = 0.0
        var sumV = 0.0
        var n = 0
        val inliers = coords.filter { (u, v) ->
            abs(v - (bestSlope * u + bestIntercept)) <= residualThreshold
        }
        if (inliers.size < minInliers) return null
        for ((u, v) in inliers) {
            sumU += u
            sumV += v
            n++
        }
        val meanU = sumU / n
        val meanV = sumV / n
        var num = 0.0
        var den = 0.0
        for ((u, v) in inliers) {
            val du = u - meanU
            num += du * (v - meanV)
            den += du * du
        }
        val refinedSlope = if (den > 1e-4) (num / den).toFloat() else bestSlope
        if (abs(refinedSlope) > maxAbsSlope) return null
        val refinedIntercept = (meanV - refinedSlope * meanU).toFloat()

        return LineModel(
            slope = refinedSlope,
            intercept = refinedIntercept,
            inlierCount = inliers.size,
            inlierScore = bestScore
        )
    }

    private fun intersectHorizontalAndVertical(hLine: LineModel, vLine: LineModel): Offset? {
        // hLine: y = m_h * x + b_h ; vLine: x = m_v * y + b_v
        val denom = 1f - (hLine.slope * vLine.slope)
        if (abs(denom) < 0.12f) return null
        val y = (hLine.slope * vLine.intercept + hLine.intercept) / denom
        val x = vLine.slope * y + vLine.intercept
        if (!x.isFinite() || !y.isFinite()) return null
        return Offset(x, y)
    }

    private fun measurePerimeterEdgeSupport(
        quad: DocumentQuad,
        width: Int,
        height: Int,
        gradArr: IntArray,
        thresh: Float
    ): Float {
        val pts = quad.asList()
        val samplesPerEdge = 16
        var hits = 0
        var total = 0

        for (e in 0 until 4) {
            val a = pts[e]
            val b = pts[(e + 1) % 4]
            for (s in 1 until samplesPerEdge) {
                val t = s.toFloat() / samplesPerEdge.toFloat()
                val px = ((a.x + (b.x - a.x) * t) * width).roundToInt().coerceIn(2, width - 3)
                val py = ((a.y + (b.y - a.y) * t) * height).roundToInt().coerceIn(2, height - 3)

                var maxLocal = 0
                for (oy in -2..2) {
                    val ny = (py + oy).coerceIn(1, height - 2)
                    for (ox in -2..2) {
                        val nx = (px + ox).coerceIn(1, width - 2)
                        val g = gradArr[ny * width + nx]
                        if (g > maxLocal) maxLocal = g
                    }
                }
                if (maxLocal >= thresh) hits++
                total++
            }
        }
        return if (total > 0) hits.toFloat() / total.toFloat() else 0f
    }

    private fun detectQuadViaQuadrantFallback(
        width: Int,
        height: Int,
        gradArr: IntArray,
        edgeThresh: Float
    ): DocumentQuad {
        var bestTL = Offset(0.08f, 0.08f)
        var bestTR = Offset(0.92f, 0.08f)
        var bestBR = Offset(0.92f, 0.92f)
        var bestBL = Offset(0.08f, 0.92f)

        var scoreTL = -1f
        var scoreTR = -1f
        var scoreBR = -1f
        var scoreBL = -1f

        for (y in 4 until height - 4) {
            for (x in 4 until width - 4) {
                val grad = gradArr[y * width + x]
                if (grad < edgeThresh) continue
                val nx = x.toFloat() / width
                val ny = y.toFloat() / height
                val distFromCenter = hypot((nx - 0.5f).toDouble(), (ny - 0.5f).toDouble()).toFloat()
                val score = grad * distFromCenter

                if (nx < 0.45f && ny < 0.45f && nx > 0.03f && ny > 0.03f && score > scoreTL) {
                    scoreTL = score
                    bestTL = Offset(nx, ny)
                } else if (nx > 0.55f && ny < 0.45f && nx < 0.97f && ny > 0.03f && score > scoreTR) {
                    scoreTR = score
                    bestTR = Offset(nx, ny)
                } else if (nx > 0.55f && ny > 0.55f && nx < 0.97f && ny < 0.97f && score > scoreBR) {
                    scoreBR = score
                    bestBR = Offset(nx, ny)
                } else if (nx < 0.45f && ny > 0.55f && nx > 0.03f && ny < 0.97f && score > scoreBL) {
                    scoreBL = score
                    bestBL = Offset(nx, ny)
                }
            }
        }

        if (scoreTL <= 0f || scoreTR <= 0f || scoreBR <= 0f || scoreBL <= 0f) {
            return DocumentQuad(confidence = 0.25f)
        }

        val candidate = DocumentQuad(
            topLeft = bestTL,
            topRight = bestTR,
            bottomRight = bestBR,
            bottomLeft = bestBL,
            confidence = 0f
        )
        val validation = QuadGeometryValidator.validate(candidate)
        if (!validation.isValid) {
            return DocumentQuad(confidence = 0.25f)
        }
        val support = measurePerimeterEdgeSupport(validation.normalizedQuad, width, height, gradArr, edgeThresh * 0.72f)
        if (support < 0.30f) {
            return DocumentQuad(confidence = 0.28f)
        }
        val conf = (0.32f + 0.52f * support).coerceIn(0.30f, 0.84f)
        return validation.normalizedQuad.copy(confidence = conf)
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

        val targetW = max(120, max(topW, bottomW).toInt()).coerceAtMost(2800)
        val targetH = max(120, max(leftH, rightH).toInt()).coerceAtMost(3800)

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
            ScanFilter.ORIGINAL -> source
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
        val normalized = ((degrees % 360f) + 360f) % 360f
        if (normalized == 0f) return source
        val matrix = Matrix().apply { postRotate(normalized) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    fun orientedDimensions(width: Int, height: Int, exifOrientation: Int): Pair<Int, Int> {
        val transform = ExifOrientationTransform.fromExifCode(exifOrientation)
        return if (transform.swapsDimensions) height to width else width to height
    }

    fun shouldCopySourceWithoutReencoding(exifOrientation: Int): Boolean =
        ExifOrientationTransform.fromExifCode(exifOrientation).isIdentity

    fun calculateInSampleSize(
        width: Int,
        height: Int,
        targetMaxDimension: Int,
        hardMaxDimension: Int = 4096,
        maxPixels: Long = 16_000_000L
    ): Int {
        val safeW = max(1, width)
        val safeH = max(1, height)
        val maxSide = max(safeW, safeH)
        val safeTarget = max(1, targetMaxDimension)
        val safeHard = max(safeTarget, hardMaxDimension)

        var inSample = 1
        while (maxSide / inSample > safeHard) {
            inSample *= 2
        }
        while ((safeW.toLong() / inSample) * (safeH.toLong() / inSample) > maxPixels) {
            inSample *= 2
        }
        while ((maxSide / (inSample * 2)) >= safeTarget) {
            inSample *= 2
        }
        return inSample
    }

    fun readExifOrientation(path: String): Int {
        if (path.isBlank()) return ExifOrientationTransform.EXIF_UNDEFINED
        return runCatching {
            ExifInterface(path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_UNDEFINED
            )
        }.getOrDefault(ExifOrientationTransform.EXIF_UNDEFINED)
    }

    fun readOrientedDimensions(path: String): Pair<Int, Int> {
        val file = File(path)
        if (!file.exists()) return 0 to 0
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return 0 to 0
        val exif = readExifOrientation(path)
        return orientedDimensions(opts.outWidth, opts.outHeight, exif)
    }

    fun applyExifOrientation(source: Bitmap, exifOrientation: Int): Bitmap {
        val transform = ExifOrientationTransform.fromExifCode(exifOrientation)
        if (transform.isIdentity) return source
        val matrix = Matrix().apply {
            if (transform.rotationDegrees != 0) {
                postRotate(transform.rotationDegrees.toFloat())
            }
            if (transform.flipHorizontal) {
                postScale(-1f, 1f)
            }
        }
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

    fun decodeSampledBitmap(
        path: String,
        maxDimension: Int = 2400,
        normalizeExif: Boolean = true
    ): Bitmap? {
        val file = File(path)
        if (!file.exists()) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null

        val inSample = calculateInSampleSize(
            width = opts.outWidth,
            height = opts.outHeight,
            targetMaxDimension = maxDimension
        )
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = inSample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(path, decodeOpts) ?: return null
        if (!normalizeExif) return decoded

        val exif = readExifOrientation(path)
        val oriented = applyExifOrientation(decoded, exif)
        if (oriented !== decoded) {
            decoded.recycle()
        }
        return oriented
    }

    fun saveBitmap(
        bitmap: Bitmap,
        file: File,
        preferPng: Boolean = false,
        quality: Int = 95
    ) {
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { out ->
            if (preferPng) {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            } else {
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(1, 100), out)
            }
        }
    }

    fun saveBitmapAsJpeg(bitmap: Bitmap, file: File, quality: Int = 92) {
        saveBitmap(bitmap, file, preferPng = false, quality = quality)
    }
}
