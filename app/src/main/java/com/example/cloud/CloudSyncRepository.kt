package com.example.cloud

import android.content.Context
import androidx.annotation.Keep
import com.example.R
import com.example.data.local.DocType
import com.example.data.local.DocumentEntity
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

@Keep
@IgnoreExtraProperties
data class CloudDocument(
    @DocumentId val id: String = "",
    val userId: String = "",
    val localId: String = "",
    val title: String = "",
    val docType: String = DocType.SCAN.name,
    val pageCount: Long = 1L,
    val ocrText: String = "",
    val aiSummary: String = "",
    val tags: List<String> = emptyList(),
    val driveSynced: Boolean = false,
    val byteSize: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

class CloudSyncRepository(private val db: FirebaseFirestore) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private val auth = Firebase.auth

    private fun requireUserId(): String {
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank()) {
            throw IllegalStateException("User must be signed in with Google before accessing cloud sync.")
        }
        return uid
    }

    private fun sanitizeDocId(rawId: String): String {
        val cleaned = rawId.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(120)
        return cleaned.ifBlank { "doc_${System.currentTimeMillis()}" }
    }

    fun observeCloudDocuments(userId: String): Flow<List<CloudDocument>> = flow {
        if (userId.isBlank()) throw IllegalStateException("User ID cannot be blank.")
        val path = "users/$userId/documents"
        emitAll(
            db.collection("users").document(userId).collection("documents")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        CloudDocument::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.updatedAt ?: it.createdAt ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun upsertDocument(doc: DocumentEntity): Result<Unit> {
        val safeId = sanitizeDocId(doc.id)
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/documents/$safeId"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("users").document(uid).collection("documents").document(safeId)
            docPath = docRef.path

            val safeTitle = doc.title.trim().ifBlank { "Untitled Document" }.take(200)
            val safeDocType = enumValues<DocType>()
                .firstOrNull { it.name == doc.docType }?.name ?: DocType.SCAN.name
            val safePages = doc.pageCount.coerceIn(0, 500).toLong()
            val safeOcr = doc.ocrText.take(200_000).takeIf { it.isNotEmpty() }
            val safeSummary = doc.aiSummary.take(50_000).takeIf { it.isNotEmpty() }
            val safeTags = listOf(doc.folderTag.trim().take(40)).filter { it.isNotBlank() }
            val safeByteSize = doc.byteSize.coerceAtLeast(0L)

            val existing = docRef.get().await()
            if (existing.exists()) {
                // Partial update preserving immutable userId, localId, createdAt
                val updateMap = mapOf<String, Any?>(
                    "title" to safeTitle,
                    "docType" to safeDocType,
                    "pageCount" to safePages,
                    "ocrText" to (safeOcr ?: ""),
                    "aiSummary" to (safeSummary ?: ""),
                    "tags" to safeTags,
                    "driveSynced" to doc.driveSynced,
                    "byteSize" to safeByteSize,
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null }
                @Suppress("UNCHECKED_CAST")
                docRef.update(updateMap as Map<String, Any>).await()
            } else {
                // Create payload matching firestore.rules required + optional keys (NO @DocumentId "id")
                val createMap = mapOf<String, Any?>(
                    "userId" to uid,
                    "localId" to safeId,
                    "title" to safeTitle,
                    "docType" to safeDocType,
                    "pageCount" to safePages,
                    "ocrText" to safeOcr,
                    "aiSummary" to safeSummary,
                    "tags" to safeTags,
                    "driveSynced" to doc.driveSynced,
                    "byteSize" to safeByteSize,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null }
                @Suppress("UNCHECKED_CAST")
                docRef.set(createMap as Map<String, Any>).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteCloudDocument(docId: String): Result<Unit> {
        val safeId = sanitizeDocId(docId)
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/documents/$safeId"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("users").document(uid).collection("documents").document(safeId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }
}
