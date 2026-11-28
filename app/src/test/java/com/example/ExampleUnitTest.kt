package com.example

import com.example.data.local.DocType
import com.example.data.repository.ExportFormat
import com.example.engine.DocumentFormatEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

  @Test
  fun `detectDocType maps all supported extensions accurately`() {
    assertEquals(DocType.PDF, DocumentFormatEngine.detectDocType("contract.pdf", null))
    assertEquals(DocType.DOCX, DocumentFormatEngine.detectDocType("report.docx", null))
    assertEquals(DocType.DOCX, DocumentFormatEngine.detectDocType("legacy.doc", "application/msword"))
    assertEquals(DocType.PPTX, DocumentFormatEngine.detectDocType("deck.pptx", null))
    assertEquals(DocType.MARKDOWN, DocumentFormatEngine.detectDocType("notes.md", "text/markdown"))
    assertEquals(DocType.CSV, DocumentFormatEngine.detectDocType("budget.csv", "text/csv"))
    assertEquals(DocType.TXT, DocumentFormatEngine.detectDocType("readme.txt", "text/plain"))
    assertEquals(DocType.PNG, DocumentFormatEngine.detectDocType("scan.png", "image/png"))
    assertEquals(DocType.JPG, DocumentFormatEngine.detectDocType("photo.jpeg", "image/jpeg"))
  }

  @Test
  fun `docType extension labels are concise and image types group cleanly`() {
    assertEquals("DOCX", DocType.DOCX.label)
    assertEquals("PPT", DocType.PPTX.label)
    assertEquals("MD", DocType.MARKDOWN.label)
    assertEquals("TXT", DocType.TXT.label)
    assertEquals("CSV", DocType.CSV.label)
    assertTrue(DocType.JPG.isImageType())
    assertTrue(DocType.PNG.isImageType())
    assertTrue(DocType.IMAGE.isImageType())
    assertFalse(DocType.PDF.isImageType())
  }

  @Test
  fun `export formats cover all 8 expected extensions`() {
    val extensions = ExportFormat.entries.map { it.extension }.toSet()
    assertEquals(setOf("pdf", "docx", "pptx", "md", "txt", "csv", "jpg", "png"), extensions)
  }
}
