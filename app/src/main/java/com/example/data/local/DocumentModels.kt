package com.example.data.local

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

enum class DocType(val label: String, val extension: String) {
    SCAN("Scan", "pdf"),
    PDF("PDF", "pdf"),
    DOCX("DOCX", "docx"),
    PPTX("PPT", "pptx"),
    MARKDOWN("MD", "md"),
    TXT("TXT", "txt"),
    CSV("CSV", "csv"),
    JPG("JPG", "jpg"),
    PNG("PNG", "png"),
    IMAGE("IMG", "jpg");

    fun isImageType(): Boolean = this == IMAGE || this == JPG || this == PNG
}

enum class ScanFilter(val label: String) {
    ORIGINAL("Original"),
    MAGIC_COLOR("Magic Color"),
    GRAYSCALE("Grayscale"),
    CRISP_BW("Crisp B&W")
}

enum class SyncStatus(val label: String) {
    LOCAL_ONLY("Offline"),
    PENDING_SYNC("Pending"),
    SYNCED("Synced")
}

@Entity(tableName = "documents")
data class DocumentEntity(
    @PrimaryKey val id: String,
    val title: String,
    val docType: String,
    val folderTag: String = "General",
    val pageCount: Int = 1,
    val ocrText: String = "",
    val aiSummary: String = "",
    val sourceFilePath: String = "",
    val thumbnailPath: String = "",
    val byteSize: Long = 0L,
    val driveSynced: Boolean = false,
    val syncStatus: String = SyncStatus.LOCAL_ONLY.name,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    fun resolvedDocType(): DocType =
        enumValues<DocType>().firstOrNull { it.name == docType } ?: DocType.SCAN

    fun resolvedSyncStatus(): SyncStatus =
        enumValues<SyncStatus>().firstOrNull { it.name == syncStatus } ?: SyncStatus.LOCAL_ONLY
}

@Entity(
    tableName = "document_pages",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("documentId")]
)
data class DocumentPageEntity(
    @PrimaryKey val id: String,
    val documentId: String,
    val pageIndex: Int,
    val imagePath: String,
    val originalImagePath: String,
    val baseImagePath: String = "",
    val filterMode: String = ScanFilter.MAGIC_COLOR.name,
    val extractedText: String = "",
    val rotationDegrees: Int = 0
) {
    fun resolvedFilter(): ScanFilter =
        enumValues<ScanFilter>().firstOrNull { it.name == filterMode } ?: ScanFilter.MAGIC_COLOR

    fun resolvedBaseImagePath(): String =
        baseImagePath.ifBlank { imagePath }
}

@Entity(
    tableName = "page_signatures",
    foreignKeys = [
        ForeignKey(
            entity = DocumentPageEntity::class,
            parentColumns = ["id"],
            childColumns = ["pageId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("pageId")]
)
data class PageSignatureEntity(
    @PrimaryKey val id: String,
    val pageId: String,
    val documentId: String,
    val signatureImagePath: String,
    val centerX: Float,
    val centerY: Float,
    val widthFraction: Float,
    val heightFraction: Float,
    val rotationDegrees: Float = 0f,
    val createdAt: Long = System.currentTimeMillis()
)

data class DocumentWithPages(
    @Embedded val document: DocumentEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "documentId"
    )
    val pages: List<DocumentPageEntity>,
    @Relation(
        parentColumn = "id",
        entityColumn = "documentId"
    )
    val signatures: List<PageSignatureEntity> = emptyList()
) {
    val orderedPages: List<DocumentPageEntity>
        get() = pages.sortedBy { it.pageIndex }

    fun signaturesForPage(pageId: String): List<PageSignatureEntity> =
        signatures.filter { it.pageId == pageId }.sortedBy { it.createdAt }
}
