package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DocumentDao {
    @Transaction
    @Query("SELECT * FROM documents ORDER BY updatedAt DESC")
    fun observeAllDocumentsWithPages(): Flow<List<DocumentWithPages>>

    @Transaction
    @Query("SELECT * FROM documents WHERE id = :documentId")
    fun observeDocumentWithPages(documentId: String): Flow<DocumentWithPages?>

    @Transaction
    @Query("SELECT * FROM documents WHERE id = :documentId")
    suspend fun getDocumentWithPages(documentId: String): DocumentWithPages?

    @Query("SELECT * FROM document_pages WHERE id = :pageId")
    suspend fun getPageById(pageId: String): DocumentPageEntity?

    @Query("SELECT * FROM documents ORDER BY updatedAt DESC")
    suspend fun getAllDocuments(): List<DocumentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDocument(document: DocumentEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPages(pages: List<DocumentPageEntity>)

    @Update
    suspend fun updateDocument(document: DocumentEntity)

    @Update
    suspend fun updatePage(page: DocumentPageEntity)

    @Query("DELETE FROM documents WHERE id = :documentId")
    suspend fun deleteDocumentById(documentId: String)

    @Query("DELETE FROM document_pages WHERE id = :pageId")
    suspend fun deletePageById(pageId: String)

    @Query("UPDATE documents SET ocrText = :ocrText, updatedAt = :updatedAt, syncStatus = :syncStatus WHERE id = :documentId")
    suspend fun updateOcrText(documentId: String, ocrText: String, updatedAt: Long, syncStatus: String)

    @Query("UPDATE documents SET aiSummary = :summary, updatedAt = :updatedAt, syncStatus = :syncStatus WHERE id = :documentId")
    suspend fun updateAiSummary(documentId: String, summary: String, updatedAt: Long, syncStatus: String)

    @Query("UPDATE documents SET syncStatus = :syncStatus WHERE id = :documentId")
    suspend fun updateSyncStatus(documentId: String, syncStatus: String)

    @Query("UPDATE documents SET driveSynced = :driveSynced, updatedAt = :updatedAt WHERE id = :documentId")
    suspend fun updateDriveSynced(documentId: String, driveSynced: Boolean, updatedAt: Long)

    @Query("SELECT * FROM page_signatures WHERE pageId = :pageId ORDER BY createdAt ASC")
    suspend fun getSignaturesForPage(pageId: String): List<PageSignatureEntity>

    @Query("SELECT * FROM page_signatures WHERE id = :signatureId")
    suspend fun getSignatureById(signatureId: String): PageSignatureEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSignature(signature: PageSignatureEntity)

    @Update
    suspend fun updateSignature(signature: PageSignatureEntity)

    @Query("DELETE FROM page_signatures WHERE id = :signatureId")
    suspend fun deleteSignatureById(signatureId: String)
}
