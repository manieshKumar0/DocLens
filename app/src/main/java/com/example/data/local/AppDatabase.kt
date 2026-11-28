package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [DocumentEntity::class, DocumentPageEntity::class, PageSignatureEntity::class],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun documentDao(): DocumentDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE document_pages ADD COLUMN baseImagePath TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE document_pages SET baseImagePath = imagePath WHERE baseImagePath = ''")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS page_signatures (
                        id TEXT NOT NULL PRIMARY KEY,
                        pageId TEXT NOT NULL,
                        documentId TEXT NOT NULL,
                        signatureImagePath TEXT NOT NULL,
                        centerX REAL NOT NULL,
                        centerY REAL NOT NULL,
                        widthFraction REAL NOT NULL,
                        heightFraction REAL NOT NULL,
                        rotationDegrees REAL NOT NULL,
                        createdAt INTEGER NOT NULL,
                        FOREIGN KEY(pageId) REFERENCES document_pages(id) ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_page_signatures_pageId ON page_signatures(pageId)")
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "doclens_offline_vault.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
