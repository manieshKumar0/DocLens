package com.example.cloud

import android.graphics.Bitmap
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import kotlin.math.max

data class AiOcrExtraction(
    val documentType: String,
    val cleanedMarkdown: String,
    val keyFields: List<String>,
    val summary: String
)

class AiOcrRepository {
    private val structuredSchema = Schema.obj(
        properties = mapOf(
            "documentType" to Schema.string(description = "Detected document category such as Invoice, Receipt, Contract, Presentation, Notes, or ID"),
            "cleanedMarkdown" to Schema.string(description = "Full high-accuracy transcribed text preserving headings, lists, and Markdown tables"),
            "keyFields" to Schema.array(
                items = Schema.string(),
                description = "Extracted key-value highlights like Date, Total, Author, Invoice Number"
            ),
            "summary" to Schema.string(description = "Concise 1-3 sentence executive summary of the document")
        )
    )

    private val visionStructuredModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.8-flash",
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = structuredSchema
            }
        )
    }

    private val textModel by lazy {
        Firebase.ai.generativeModel(modelName = "gemini-3.8-flash")
    }

    suspend fun enhanceScanWithAi(bitmap: Bitmap): Result<AiOcrExtraction> {
        return try {
            val scaled = downscaleForPayload(bitmap, maxSide = 1600)
            val response = try {
                withTimeout(60_000L) {
                    visionStructuredModel.generateContent(
                        content {
                            image(scaled)
                            text(
                                "Perform top-quality document OCR on this scanned page. " +
                                    "Fix skewed line breaks, preserve tables in Markdown, extract key fields, " +
                                    "and summarize accurately."
                            )
                        }
                    )
                }
            } finally {
                if (scaled !== bitmap) scaled.recycle()
            }
            val rawJson = response.text
                ?: return Result.failure(IllegalStateException("AI model returned an empty response."))

            val json = JSONObject(rawJson)
            val keyFieldsArr = json.optJSONArray("keyFields")
            val keyFields = buildList {
                if (keyFieldsArr != null) {
                    for (i in 0 until keyFieldsArr.length()) {
                        val item = keyFieldsArr.optString(i)
                        if (item.isNotBlank()) add(item)
                    }
                }
            }
            Result.success(
                AiOcrExtraction(
                    documentType = json.optString("documentType", "Document"),
                    cleanedMarkdown = json.optString("cleanedMarkdown", ""),
                    keyFields = keyFields,
                    summary = json.optString("summary", "")
                )
            )
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "AI Pro OCR timed out", e)
            Result.failure(Exception("AI Pro OCR timed out after 60 seconds. Try offline ML Kit OCR or retry."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "AI Pro OCR failed", e)
            Result.failure(Exception(e.localizedMessage ?: "AI Pro OCR requires an active internet connection."))
        }
    }

    suspend fun transformOrSummarizeText(sourceText: String, instruction: String): Result<String> {
        if (sourceText.isBlank()) {
            return Result.failure(IllegalArgumentException("No text available to analyze."))
        }
        return try {
            val clipped = sourceText.take(16000)
            val response = withTimeout(60_000L) {
                textModel.generateContent("$instruction\n\nDocument content:\n$clipped")
            }
            val text = response.text?.trim()
            if (text.isNullOrBlank()) {
                Result.failure(IllegalStateException("AI model returned an empty response."))
            } else {
                Result.success(text)
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "AI text analysis timed out", e)
            Result.failure(Exception("AI analysis timed out. Please try again."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "AI text analysis failed", e)
            Result.failure(Exception(e.localizedMessage ?: "AI analysis failed."))
        }
    }

    private fun downscaleForPayload(source: Bitmap, maxSide: Int): Bitmap {
        val currentMax = max(source.width, source.height)
        if (currentMax <= maxSide) return source
        val scale = maxSide.toFloat() / currentMax.toFloat()
        return Bitmap.createScaledBitmap(
            source,
            (source.width * scale).toInt().coerceAtLeast(100),
            (source.height * scale).toInt().coerceAtLeast(100),
            true
        )
    }

    private companion object {
        const val TAG = "AiOcrRepository"
    }
}
