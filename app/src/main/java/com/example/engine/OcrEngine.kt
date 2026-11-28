package com.example.engine

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.tasks.await

data class OcrBlockInfo(
    val text: String,
    val boundingBox: Rect?,
    val lineCount: Int
)

data class OcrPageResult(
    val fullText: String,
    val blocks: List<OcrBlockInfo>,
    val wordCount: Int,
    val lineCount: Int
)

class OcrEngine {
    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    /**
     * Runs high-accuracy on-device ML Kit OCR completely offline.
     */
    suspend fun extractTextOffline(bitmap: Bitmap): OcrPageResult {
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        val result = recognizer.process(inputImage).await()

        // Sort blocks top-to-bottom, left-to-right for natural reading order
        val sortedBlocks = result.textBlocks.sortedWith(
            compareBy<com.google.mlkit.vision.text.Text.TextBlock>(
                { it.boundingBox?.top ?: 0 },
                { it.boundingBox?.left ?: 0 }
            )
        )

        val blockInfos = sortedBlocks.map { block ->
            OcrBlockInfo(
                text = block.text.trim(),
                boundingBox = block.boundingBox,
                lineCount = block.lines.size
            )
        }

        val cleanText = blockInfos
            .map { it.text }
            .filter { it.isNotBlank() }
            .joinToString(separator = "\n\n")

        val totalLines = blockInfos.sumOf { it.lineCount }
        val totalWords = if (cleanText.isBlank()) 0 else cleanText.split(Regex("\\s+")).size

        return OcrPageResult(
            fullText = cleanText,
            blocks = blockInfos,
            wordCount = totalWords,
            lineCount = totalLines
        )
    }
}
