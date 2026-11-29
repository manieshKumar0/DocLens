package com.example.engine

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import com.example.data.local.DocType
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.max
import kotlin.math.min

data class ImportedDocContent(
    val title: String,
    val docType: DocType,
    val extractedText: String,
    val pageBitmaps: List<Bitmap>,
    val byteSize: Long
)

data class DeviceSaveResult(
    val savedCount: Int,
    val displayLocation: String
)

object DocumentFormatEngine {

    fun resolveDisplayName(context: Context, uri: Uri): String {
        var name = "Document_${System.currentTimeMillis()}"
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val found = cursor.getString(idx)
                    if (!found.isNullOrBlank()) name = found
                }
            }
        }
        return name
    }

    fun detectDocType(fileName: String, mimeType: String?): DocType {
        val lower = fileName.lowercase()
        val mime = mimeType?.lowercase().orEmpty()
        return when {
            lower.endsWith(".pdf") || mime.contains("pdf") -> DocType.PDF
            lower.endsWith(".docx") || lower.endsWith(".doc") ||
                mime.contains("wordprocessingml") || mime.contains("msword") -> DocType.DOCX
            lower.endsWith(".pptx") || lower.endsWith(".ppt") ||
                mime.contains("presentationml") || mime.contains("powerpoint") -> DocType.PPTX
            lower.endsWith(".md") || lower.endsWith(".markdown") ||
                mime.contains("markdown") -> DocType.MARKDOWN
            lower.endsWith(".csv") || mime.contains("csv") -> DocType.CSV
            lower.endsWith(".txt") || mime.startsWith("text/") -> DocType.TXT
            lower.endsWith(".png") || mime == "image/png" -> DocType.PNG
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") || mime.startsWith("image/") -> DocType.JPG
            else -> DocType.JPG
        }
    }

    fun importDocument(context: Context, uri: Uri, ocrEngine: OcrEngine? = null): ImportedDocContent {
        val fileName = resolveDisplayName(context, uri)
        val mime = context.contentResolver.getType(uri)
        val docType = detectDocType(fileName, mime)
        val cleanTitle = fileName.substringBeforeLast('.').ifBlank { fileName }

        val tempFile = File(context.cacheDir, "import_${System.currentTimeMillis()}_${fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")}")
        var byteSize = 0L
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tempFile).use { output ->
                byteSize = input.copyTo(output)
            }
        }

        return try {
            when (docType) {
                DocType.PDF -> {
                    val bitmaps = renderPdfToBitmaps(tempFile)
                    ImportedDocContent(
                        title = cleanTitle,
                        docType = DocType.PDF,
                        extractedText = "",
                        pageBitmaps = bitmaps,
                        byteSize = byteSize
                    )
                }
                DocType.DOCX -> {
                    val text = if (fileName.lowercase().endsWith(".docx")) {
                        tempFile.inputStream().use { parseDocxText(it) }
                    } else {
                        extractPrintableStringsFromLegacyBinary(tempFile.readBytes())
                    }
                    val rendered = renderTextToPreviewPages(cleanTitle, "WORD DOCUMENT", text, accentColor = 0xFF598392.toInt())
                    ImportedDocContent(
                        title = cleanTitle,
                        docType = DocType.DOCX,
                        extractedText = text,
                        pageBitmaps = rendered,
                        byteSize = byteSize
                    )
                }
                DocType.PPTX -> {
                    val slides = if (fileName.lowercase().endsWith(".pptx")) {
                        tempFile.inputStream().use { parsePptxSlides(it) }
                    } else {
                        listOf(extractPrintableStringsFromLegacyBinary(tempFile.readBytes()))
                    }
                    val combinedText = slides.mapIndexed { idx, slideText ->
                        "--- Slide ${idx + 1} ---\n$slideText"
                    }.joinToString("\n\n")
                    val rendered = slides.mapIndexed { idx, slideText ->
                        renderSlidePreviewBitmap(cleanTitle, idx + 1, slides.size, slideText)
                    }.ifEmpty {
                        renderTextToPreviewPages(cleanTitle, "PRESENTATION", combinedText, accentColor = 0xFFD4A359.toInt())
                    }
                    ImportedDocContent(
                        title = cleanTitle,
                        docType = DocType.PPTX,
                        extractedText = combinedText,
                        pageBitmaps = rendered,
                        byteSize = byteSize
                    )
                }
                DocType.MARKDOWN -> {
                    val text = tempFile.readText(Charsets.UTF_8)
                    val rendered = renderTextToPreviewPages(cleanTitle, "MARKDOWN DOCUMENT", text, accentColor = 0xFF475569.toInt())
                    ImportedDocContent(
                        title = cleanTitle,
                        docType = DocType.MARKDOWN,
                        extractedText = text,
                        pageBitmaps = rendered,
                        byteSize = byteSize
                    )
                }
                DocType.CSV -> {
                    val text = tempFile.readText(Charsets.UTF_8)
                    val rendered = renderTextToPreviewPages(cleanTitle, "CSV TABLE", text, accentColor = 0xFF2D7A5E.toInt())
                    ImportedDocContent(
                        title = cleanTitle,
                        docType = DocType.CSV,
                        extractedText = text,
                        pageBitmaps = rendered,
                        byteSize = byteSize
                    )
                }
                DocType.TXT -> {
                    val text = tempFile.readText(Charsets.UTF_8)
                    val rendered = renderTextToPreviewPages(cleanTitle, "TEXT DOCUMENT", text, accentColor = 0xFF8FB89B.toInt())
                    ImportedDocContent(
                        title = cleanTitle,
                        docType = DocType.TXT,
                        extractedText = text,
                        pageBitmaps = rendered,
                        byteSize = byteSize
                    )
                }
                DocType.JPG, DocType.PNG, DocType.IMAGE -> {
                    val bmp = ImageProcessingEngine.decodeSampledBitmap(tempFile.absolutePath, 1800)
                    ImportedDocContent(
                        title = cleanTitle,
                        docType = docType,
                        extractedText = "",
                        pageBitmaps = listOfNotNull(bmp),
                        byteSize = byteSize
                    )
                }
                else -> {
                    val bmp = ImageProcessingEngine.decodeSampledBitmap(tempFile.absolutePath, 1800)
                    ImportedDocContent(
                        title = cleanTitle,
                        docType = DocType.IMAGE,
                        extractedText = "",
                        pageBitmaps = listOfNotNull(bmp),
                        byteSize = byteSize
                    )
                }
            }
        } finally {
            tempFile.delete()
        }
    }

    fun renderPdfToBitmaps(pdfFile: File, maxPages: Int = 25): List<Bitmap> {
        val result = mutableListOf<Bitmap>()
        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                val count = min(renderer.pageCount, maxPages)
                for (i in 0 until count) {
                    renderer.openPage(i).use { page ->
                        val scale = (1240f / max(1, page.width)).coerceIn(1f, 2.5f)
                        val w = (page.width * scale).toInt().coerceAtLeast(300)
                        val h = (page.height * scale).toInt().coerceAtLeast(400)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        result.add(bmp)
                    }
                }
            }
        }
        return result
    }

    inline fun renderPdfPagesSequentially(
        pdfFile: File,
        maxPages: Int = 25,
        onPage: (pageIndex: Int, bitmap: Bitmap) -> Unit
    ): Int {
        var renderedCount = 0
        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                val count = min(renderer.pageCount, maxPages)
                for (i in 0 until count) {
                    renderer.openPage(i).use { page ->
                        val scale = (1440f / max(1, page.width)).coerceIn(1f, 2.5f)
                        val w = (page.width * scale).toInt().coerceAtLeast(300)
                        val h = (page.height * scale).toInt().coerceAtLeast(400)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        try {
                            bmp.eraseColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            onPage(i, bmp)
                            renderedCount++
                        } finally {
                            bmp.recycle()
                        }
                    }
                }
            }
        }
        return renderedCount
    }

    fun exportBitmapsToPdf(bitmaps: List<Bitmap>, outFile: File) {
        outFile.parentFile?.mkdirs()
        val pdfDocument = PdfDocument()
        try {
            bitmaps.forEachIndexed { index, bitmap ->
                val pageWidth = 1240
                val ratio = bitmap.height.toFloat() / max(1, bitmap.width).toFloat()
                val pageHeight = max(800, (pageWidth * ratio).toInt())
                val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, index + 1).create()
                val page = pdfDocument.startPage(pageInfo)
                val destRect = RectF(0f, 0f, pageWidth.toFloat(), pageHeight.toFloat())
                page.canvas.drawBitmap(bitmap, null, destRect, Paint(Paint.FILTER_BITMAP_FLAG))
                pdfDocument.finishPage(page)
            }
            FileOutputStream(outFile).use { fos ->
                pdfDocument.writeTo(fos)
            }
        } finally {
            pdfDocument.close()
        }
    }

    fun exportImagePathsToPdf(
        imagePaths: List<String>,
        outFile: File,
        maxDimension: Int = 2400
    ): Int {
        if (imagePaths.isEmpty()) return 0
        outFile.parentFile?.mkdirs()
        val pdfDocument = PdfDocument()
        var writtenPages = 0
        try {
            imagePaths.forEachIndexed { index, path ->
                val bitmap = ImageProcessingEngine.decodeSampledBitmap(path, maxDimension)
                if (bitmap != null) {
                    try {
                        val pageWidth = bitmap.width.coerceIn(720, 1654)
                        val ratio = bitmap.height.toFloat() / max(1, bitmap.width).toFloat()
                        val pageHeight = max(400, (pageWidth * ratio).toInt())
                        val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, index + 1).create()
                        val page = pdfDocument.startPage(pageInfo)
                        val destRect = RectF(0f, 0f, pageWidth.toFloat(), pageHeight.toFloat())
                        page.canvas.drawBitmap(bitmap, null, destRect, Paint(Paint.FILTER_BITMAP_FLAG))
                        pdfDocument.finishPage(page)
                        writtenPages++
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
            if (writtenPages > 0) {
                FileOutputStream(outFile).use { fos ->
                    pdfDocument.writeTo(fos)
                }
            }
        } finally {
            pdfDocument.close()
        }
        return writtenPages
    }

    /**
     * Parses OpenXML Word (.docx) paragraphs cleanly offline without heavy external libraries.
     */
    fun parseDocxText(inputStream: InputStream): String {
        val sb = StringBuilder()
        ZipInputStream(inputStream).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                if (entry.name == "word/document.xml") {
                    val xmlBytes = zis.readBytes()
                    val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
                    parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")
                    var eventType = parser.eventType
                    var inText = false
                    while (eventType != XmlPullParser.END_DOCUMENT) {
                        when (eventType) {
                            XmlPullParser.START_TAG -> {
                                when (parser.name) {
                                    "t" -> inText = true
                                    "tab" -> sb.append("\t")
                                    "br" -> sb.append("\n")
                                }
                            }
                            XmlPullParser.TEXT -> {
                                if (inText) sb.append(parser.text)
                            }
                            XmlPullParser.END_TAG -> {
                                when (parser.name) {
                                    "t" -> inText = false
                                    "p" -> sb.append("\n")
                                }
                            }
                        }
                        eventType = parser.next()
                    }
                    break
                }
                entry = zis.nextEntry
            }
        }
        return sb.toString().replace(Regex("\n{3,}"), "\n\n").trim()
    }

    /**
     * Parses OpenXML PowerPoint (.pptx) slides in slide-number order.
     */
    fun parsePptxSlides(inputStream: InputStream): List<String> {
        val slidesMap = mutableMapOf<Int, String>()
        ZipInputStream(inputStream).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                val match = Regex("ppt/slides/slide(\\d+)\\.xml").matchEntire(entry.name)
                if (match != null) {
                    val slideNum = match.groupValues[1].toIntOrNull() ?: 0
                    val xmlBytes = zis.readBytes()
                    val slideText = extractDrawingMlText(xmlBytes)
                    slidesMap[slideNum] = slideText
                }
                entry = zis.nextEntry
            }
        }
        return slidesMap.entries.sortedBy { it.key }.map { it.value.ifBlank { "(Visual Slide ${it.key})" } }
    }

    private fun extractDrawingMlText(xmlBytes: ByteArray): String {
        val sb = StringBuilder()
        val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
        parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")
        var eventType = parser.eventType
        var inText = false
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> if (parser.name == "t") inText = true
                XmlPullParser.TEXT -> if (inText) sb.append(parser.text)
                XmlPullParser.END_TAG -> {
                    if (parser.name == "t") inText = false
                    if (parser.name == "p") sb.append("\n")
                }
            }
            eventType = parser.next()
        }
        return sb.toString().replace(Regex("\n{2,}"), "\n").trim()
    }

    /**
     * Creates a valid OpenXML Word (.docx) file from OCR or document text.
     */
    fun exportTextToDocx(title: String, bodyText: String, outFile: File) {
        outFile.parentFile?.mkdirs()
        val escapedTitle = escapeXml(title)
        val paragraphs = bodyText.split("\n").joinToString("") { line ->
            "<w:p><w:r><w:t xml:space=\"preserve\">${escapeXml(line)}</w:t></w:r></w:p>"
        }

        val contentTypes = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
</Types>"""

        val rels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""

        val documentXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:body>
    <w:p><w:r><w:rPr><w:b/><w:sz w:val="32"/></w:rPr><w:t>$escapedTitle</w:t></w:r></w:p>
    $paragraphs
  </w:body>
</w:document>"""

        ZipOutputStream(FileOutputStream(outFile)).use { zos ->
            fun putTextEntry(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            putTextEntry("[Content_Types].xml", contentTypes)
            putTextEntry("_rels/.rels", rels)
            putTextEntry("word/document.xml", documentXml)
        }
    }

    fun exportImagePathsToPptx(
        title: String,
        imagePaths: List<String>,
        fallbackText: String,
        outFile: File,
        maxDimension: Int = 2000
    ) {
        val validPaths = imagePaths.filter { File(it).exists() }
        if (validPaths.isEmpty()) {
            exportToPptx(title, emptyList(), fallbackText, outFile)
            return
        }
        exportToPptxInternal(
            title = title,
            slideCount = validPaths.size,
            fallbackText = fallbackText,
            outFile = outFile
        ) { idx ->
            val bmp = ImageProcessingEngine.decodeSampledBitmap(validPaths[idx], maxDimension)
            bmp to true
        }
    }

    /**
     * Creates a valid OpenXML PowerPoint (.pptx) presentation from document page bitmaps and/or text.
     */
    fun exportToPptx(
        title: String,
        pageBitmaps: List<Bitmap>,
        fallbackText: String,
        outFile: File
    ) {
        exportToPptxInternal(
            title = title,
            slideCount = pageBitmaps.size,
            fallbackText = fallbackText,
            outFile = outFile
        ) { idx ->
            pageBitmaps[idx] to false
        }
    }

    private fun exportToPptxInternal(
        title: String,
        slideCount: Int,
        fallbackText: String,
        outFile: File,
        bitmapProvider: (Int) -> Pair<Bitmap?, Boolean>
    ) {
        outFile.parentFile?.mkdirs()
        val slideWidthEmu = 12192000L
        val slideHeightEmu = 6858000L

        val effectiveSlideCount = max(1, slideCount)
        val hasImageSlides = slideCount > 0

        val slideOverrides = (0 until effectiveSlideCount).joinToString("") { idx ->
            """<Override PartName="/ppt/slides/slide${idx + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>"""
        }

        val contentTypes = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Default Extension="jpg" ContentType="image/jpeg"/>
  <Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>
  <Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/>
  <Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/>
  <Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>
  $slideOverrides
</Types>"""

        val rootRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>
</Relationships>"""

        val presRelsEntries = (0 until effectiveSlideCount).joinToString("") { idx ->
            """<Relationship Id="rId${idx + 3}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide${idx + 1}.xml"/>"""
        }
        val presentationRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="slideMasters/slideMaster1.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="theme/theme1.xml"/>
  $presRelsEntries
</Relationships>"""

        val sldIdEntries = (0 until effectiveSlideCount).joinToString("") { idx ->
            """<p:sldId id="${256 + idx}" r:id="rId${idx + 3}"/>"""
        }
        val presentationXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
  <p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst>
  <p:sldIdLst>$sldIdEntries</p:sldIdLst>
  <p:sldSz cx="$slideWidthEmu" cy="$slideHeightEmu"/>
  <p:notesSz cx="6858000" cy="9144000"/>
</p:presentation>"""

        val slideMasterXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sldMaster xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
  <p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/></p:spTree></p:cSld>
  <p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/>
  <p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst>
</p:sldMaster>"""

        val slideMasterRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="../theme/theme1.xml"/>
</Relationships>"""

        val slideLayoutXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sldLayout xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" type="blank">
  <p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/></p:spTree></p:cSld>
</p:sldLayout>"""

        val slideLayoutRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/>
</Relationships>"""

        val themeXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" name="DocLens Theme">
  <a:themeElements>
    <a:clrScheme name="LightSteel">
      <a:dk1><a:srgbClr val="212529"/></a:dk1>
      <a:lt1><a:srgbClr val="F8F9FA"/></a:lt1>
      <a:dk2><a:srgbClr val="343A40"/></a:dk2>
      <a:lt2><a:srgbClr val="E9ECEF"/></a:lt2>
      <a:accent1><a:srgbClr val="3B6684"/></a:accent1>
      <a:accent2><a:srgbClr val="2D7A5E"/></a:accent2>
      <a:accent3><a:srgbClr val="B5761E"/></a:accent3>
      <a:accent4><a:srgbClr val="B84240"/></a:accent4>
      <a:accent5><a:srgbClr val="495057"/></a:accent5>
      <a:accent6><a:srgbClr val="6C757D"/></a:accent6>
      <a:hlink><a:srgbClr val="3B6684"/></a:hlink>
      <a:folHlink><a:srgbClr val="495057"/></a:folHlink>
    </a:clrScheme>
    <a:fontScheme name="DocLensFonts">
      <a:majorFont><a:latin typeface="Calibri"/></a:majorFont>
      <a:minorFont><a:latin typeface="Calibri"/></a:minorFont>
    </a:fontScheme>
    <a:fmtScheme name="DocLensFmt">
      <a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:fillStyleLst>
      <a:lnStyleLst><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln></a:lnStyleLst>
      <a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst>
      <a:bgFillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:bgFillStyleLst>
    </a:fmtScheme>
  </a:themeElements>
</a:theme>"""

        ZipOutputStream(FileOutputStream(outFile)).use { zos ->
            fun putTextEntry(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            putTextEntry("[Content_Types].xml", contentTypes)
            putTextEntry("_rels/.rels", rootRels)
            putTextEntry("ppt/_rels/presentation.xml.rels", presentationRels)
            putTextEntry("ppt/presentation.xml", presentationXml)
            putTextEntry("ppt/slideMasters/slideMaster1.xml", slideMasterXml)
            putTextEntry("ppt/slideMasters/_rels/slideMaster1.xml.rels", slideMasterRels)
            putTextEntry("ppt/slideLayouts/slideLayout1.xml", slideLayoutXml)
            putTextEntry("ppt/slideLayouts/_rels/slideLayout1.xml.rels", slideLayoutRels)
            putTextEntry("ppt/theme/theme1.xml", themeXml)

            for (idx in 0 until effectiveSlideCount) {
                val slideNum = idx + 1
                val (bmp, shouldRecycle) = if (hasImageSlides) bitmapProvider(idx) else (null to false)
                try {
                    if (bmp != null) {
                        val imgBytes = ByteArrayOutputStream().apply {
                            bmp.compress(Bitmap.CompressFormat.JPEG, 92, this)
                        }.toByteArray()
                        zos.putNextEntry(ZipEntry("ppt/media/image$slideNum.jpg"))
                        zos.write(imgBytes)
                        zos.closeEntry()

                        val aspect = bmp.width.toDouble() / max(1, bmp.height).toDouble()
                        val slideAspect = slideWidthEmu.toDouble() / slideHeightEmu.toDouble()
                        val (cx, cy) = if (aspect > slideAspect) {
                            val w = slideWidthEmu - 457200L
                            val h = (w / aspect).toLong().coerceAtMost(slideHeightEmu - 457200L)
                            w to h
                        } else {
                            val h = slideHeightEmu - 457200L
                            val w = (h * aspect).toLong().coerceAtMost(slideWidthEmu - 457200L)
                            w to h
                        }
                        val offX = (slideWidthEmu - cx) / 2L
                        val offY = (slideHeightEmu - cy) / 2L

                        val slideRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/image$slideNum.jpg"/>
</Relationships>"""
                        val slideXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
  <p:cSld>
    <p:spTree>
      <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
      <p:grpSpPr/>
      <p:pic>
        <p:nvPicPr><p:cNvPr id="2" name="Page $slideNum"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr>
        <p:blipFill><a:blip r:embed="rId2"/><a:stretch><a:fillRect/></a:stretch></p:blipFill>
        <p:spPr>
          <a:xfrm><a:off x="$offX" y="$offY"/><a:ext cx="$cx" cy="$cy"/></a:xfrm>
          <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
        </p:spPr>
      </p:pic>
    </p:spTree>
  </p:cSld>
</p:sld>"""
                        putTextEntry("ppt/slides/_rels/slide$slideNum.xml.rels", slideRels)
                        putTextEntry("ppt/slides/slide$slideNum.xml", slideXml)
                    } else {
                        val slideRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
</Relationships>"""
                        val textParagraphs = (listOf(title) + fallbackText.lines().take(24)).joinToString("") { line ->
                            "<a:p><a:r><a:t>${escapeXml(line)}</a:t></a:r></a:p>"
                        }
                        val slideXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
  <p:cSld>
    <p:spTree>
      <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
      <p:grpSpPr/>
      <p:sp>
        <p:nvSpPr><p:cNvPr id="2" name="Text"/><p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr>
        <p:spPr>
          <a:xfrm><a:off x="609600" y="457200"/><a:ext cx="10972800" cy="5943600"/></a:xfrm>
          <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
        </p:spPr>
        <p:txBody><a:bodyPr wrap="square"/><a:lstStyle/>$textParagraphs</p:txBody>
      </p:sp>
    </p:spTree>
  </p:cSld>
</p:sld>"""
                        putTextEntry("ppt/slides/_rels/slide$slideNum.xml.rels", slideRels)
                        putTextEntry("ppt/slides/slide$slideNum.xml", slideXml)
                    }
                } finally {
                    if (shouldRecycle) {
                        bmp?.recycle()
                    }
                }
            }
        }
    }

    private fun escapeXml(input: String): String = input
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun extractPrintableStringsFromLegacyBinary(bytes: ByteArray): String {
        val sb = StringBuilder()
        var current = StringBuilder()
        for (b in bytes) {
            val ch = (b.toInt() and 0xFF).toChar()
            if (ch in ' '..'~' || ch == '\n' || ch == '\t') {
                current.append(ch)
            } else {
                if (current.length >= 6) {
                    sb.append(current).append("\n")
                }
                current = StringBuilder()
            }
        }
        if (current.length >= 6) sb.append(current)
        return sb.toString().take(25000).ifBlank { "Legacy binary document imported. Run AI Pro OCR or inspect preview." }
    }

    fun renderTextToPreviewPages(
        title: String,
        badge: String,
        text: String,
        accentColor: Int = 0xFF598392.toInt()
    ): List<Bitmap> {
        val width = 1080
        val height = 1440
        val content = text.ifBlank { "(Empty document)" }
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF1E293B.toInt()
            textSize = 30f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val contentWidth = width - 140
        val layout = StaticLayout.Builder.obtain(content, 0, content.length, textPaint, contentWidth)
            .setLineSpacing(10f, 1.15f)
            .build()

        val usableHeight = height - 260
        val pages = mutableListOf<Bitmap>()
        var lineIndex = 0
        var pageNum = 1
        while (lineIndex < layout.lineCount && pages.size < 15) {
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.WHITE)

            // Header stripe
            val barPaint = Paint().apply { color = accentColor }
            canvas.drawRect(0f, 0f, width.toFloat(), 14f, barPaint)

            val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = accentColor
                textSize = 24f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            }
            canvas.drawText("$badge  •  PAGE $pageNum", 70f, 76f, badgePaint)

            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF0F172A.toInt()
                textSize = 40f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            canvas.drawText(title.take(36), 70f, 130f, titlePaint)

            val dividerPaint = Paint().apply {
                color = 0xFFE2E8F0.toInt()
                strokeWidth = 2f
            }
            canvas.drawLine(70f, 156f, width - 70f, 156f, dividerPaint)

            canvas.save()
            canvas.translate(70f, 190f)
            val startY = layout.getLineTop(lineIndex)
            var endLine = lineIndex
            while (endLine < layout.lineCount && (layout.getLineBottom(endLine) - startY) <= usableHeight) {
                endLine++
            }
            if (endLine == lineIndex) endLine++
            for (l in lineIndex until endLine) {
                val lineStart = layout.getLineStart(l)
                val lineEnd = layout.getLineEnd(l)
                val lineText = content.substring(lineStart, lineEnd).trimEnd('\n')
                val yPos = (layout.getLineBaseline(l) - startY).toFloat()
                canvas.drawText(lineText, 0f, yPos, textPaint)
            }
            canvas.restore()

            pages.add(bmp)
            lineIndex = endLine
            pageNum++
        }
        return pages
    }

    private fun renderSlidePreviewBitmap(
        deckTitle: String,
        slideIndex: Int,
        totalSlides: Int,
        slideText: String
    ): Bitmap {
        val width = 1280
        val height = 720
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(0xFF01161E.toInt())

        val accentPaint = Paint().apply { color = 0xFFAEC3B0.toInt() }
        canvas.drawRect(0f, 0f, 16f, height.toFloat(), accentPaint)

        val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFAEC3B0.toInt()
            textSize = 24f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        canvas.drawText("${deckTitle.take(28)}  •  SLIDE $slideIndex / $totalSlides", 64f, 68f, metaPaint)

        val lines = slideText.lines().filter { it.isNotBlank() }
        val heading = lines.firstOrNull().orEmpty()
        val body = lines.drop(1).joinToString("\n")

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 44f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        canvas.drawText(heading.take(44), 64f, 146f, titlePaint)

        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFCBD5E1.toInt()
            textSize = 30f
        }
        val layout = StaticLayout.Builder.obtain(body, 0, body.length, bodyPaint, width - 128)
            .setLineSpacing(8f, 1.15f)
            .build()
        canvas.save()
        canvas.translate(64f, 200f)
        layout.draw(canvas)
        canvas.restore()

        return bmp
    }

    fun saveFilesToDeviceDownloads(
        context: Context,
        files: List<File>,
        mimeType: String
    ): DeviceSaveResult {
        if (files.isEmpty()) return DeviceSaveResult(0, "")
        var savedCount = 0
        var lastDisplayName = files.first().name

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val relPath = "${Environment.DIRECTORY_DOWNLOADS}/DocLens"
            for (src in files) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, src.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { out ->
                        src.inputStream().use { input -> input.copyTo(out) }
                    }
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    savedCount++
                    lastDisplayName = src.name
                }
            }
            if (savedCount > 0) {
                val summary = if (savedCount == 1) {
                    "Downloads/DocLens/$lastDisplayName"
                } else {
                    "Downloads/DocLens ($savedCount files)"
                }
                return DeviceSaveResult(savedCount, summary)
            }
        }

        // Fallback for API < 29 without needing WRITE_EXTERNAL_STORAGE
        val destDir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "DocLens").apply { mkdirs() }
        for (src in files) {
            val dest = File(destDir, src.name)
            src.inputStream().use { input ->
                FileOutputStream(dest).use { out -> input.copyTo(out) }
            }
            savedCount++
            lastDisplayName = src.name
        }
        val summary = if (savedCount == 1) {
            "DocLens Downloads/$lastDisplayName"
        } else {
            "DocLens Downloads ($savedCount files)"
        }
        return DeviceSaveResult(savedCount, summary)
    }

    fun shareFiles(
        context: Context,
        files: List<File>,
        mimeType: String,
        chooserTitle: String = "Share Document"
    ) {
        if (files.isEmpty()) return
        if (files.size == 1) {
            shareFile(context, files.first(), mimeType, chooserTitle)
            return
        }
        val uris = ArrayList<Uri>(files.map {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it)
        })
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = mimeType
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, chooserTitle))
    }

    fun shareFile(context: Context, file: File, mimeType: String, chooserTitle: String = "Share Document") {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.nameWithoutExtension)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, chooserTitle))
    }
}
