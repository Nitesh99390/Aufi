package com.nitesh.auficlone.parser

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Zero-dependency standards-compliant EPUB generator.
 * Saves directly to Downloads/ANE/<BookTitle>.epub (works on Android 8-15 without storage permission popups).
 */
object EpubExporter {

    data class ExportResult(
        val ok: Boolean,
        val fileName: String,
        val locationLabel: String,
        val error: String? = null
    )

    suspend fun exportChaptersToEpub(
        context: Context,
        bookTitle: String,
        chapters: List<ExtractedChapter>,
        translatedMap: Map<Int, List<String>> = emptyMap(),
        langCode: String = "en"
    ): ExportResult = withContext(Dispatchers.IO) {
        if (chapters.isEmpty()) {
            return@withContext ExportResult(false, "", "", "No chapters to export")
        }
        val safeName = bookTitle
            .replace(Regex("[\\\\/:*?\"<>|]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(65)
            .ifBlank { "ANE_Book" }
        val langSuffix = if (langCode != "off" && langCode.isNotBlank()) "_${langCode.uppercase()}" else ""
        val fileName = "${safeName}${langSuffix}_${chapters.size}ch.epub"

        var createdUri: android.net.Uri? = null
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/epub+zip")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/ANE")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.applicationContext.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext ExportResult(false, fileName, "", "Failed to create Downloads entry")
                createdUri = uri
                resolver.openOutputStream(uri)?.use { os ->
                    writeEpubStream(os, bookTitle, chapters, translatedMap, langCode)
                } ?: return@withContext ExportResult(false, fileName, "", "Failed to open output stream")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                ExportResult(true, fileName, "Downloads/ANE/$fileName")
            } else {
                // Android 8/9: writing to public Downloads needs WRITE_EXTERNAL_STORAGE (runtime prompt).
                // The app-specific Downloads folder needs no permission, so use that.
                val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: context.filesDir
                val dir = File(base, "ANE")
                if (!dir.exists()) dir.mkdirs()
                val outFile = File(dir, fileName)
                FileOutputStream(outFile).use { os ->
                    writeEpubStream(os, bookTitle, chapters, translatedMap, langCode)
                }
                ExportResult(true, fileName, outFile.absolutePath)
            }
        } catch (t: Throwable) {
            // Don't leave a half-written, invisible "pending" file behind
            try { createdUri?.let { context.applicationContext.contentResolver.delete(it, null, null) } } catch (_: Throwable) {}
            ExportResult(false, fileName, "", t.localizedMessage ?: "EPUB export failed")
        }
    }

    private fun writeEpubStream(
        os: OutputStream,
        bookTitle: String,
        chapters: List<ExtractedChapter>,
        translatedMap: Map<Int, List<String>>,
        langCode: String
    ) {
        val bookUid = "urn:uuid:${UUID.randomUUID()}"
        val xmlLang = if (langCode == "off" || langCode.isBlank()) "en" else langCode

        ZipOutputStream(os).use { zip ->
            // 1. mimetype MUST be first entry and uncompressed (STORED) per EPUB specification
            val mimeBytes = "application/epub+zip".toByteArray(Charsets.US_ASCII)
            val mimeEntry = ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mimeBytes.size.toLong()
                compressedSize = mimeBytes.size.toLong()
                crc = CRC32().apply { update(mimeBytes) }.value
            }
            zip.putNextEntry(mimeEntry)
            zip.write(mimeBytes)
            zip.closeEntry()

            // 2. META-INF/container.xml
            writeUtf8Entry(
                zip,
                "META-INF/container.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>"""
            )

            // 3. Chapter XHTML files
            val manifestItems = StringBuilder()
            val spineItems = StringBuilder()
            val navPoints = StringBuilder()

            chapters.forEachIndexed { idx, ch ->
                val chFile = "ch_%04d.xhtml".format(idx + 1)
                val chId = "ch_${idx + 1}"
                val lines = translatedMap[idx]?.takeIf { it.isNotEmpty() } ?: ch.sentences
                val safeTitle = escapeXml(ch.title)

                val bodyHtml = buildString {
                    append("<h1>").append(safeTitle).append("</h1>\n")
                    for (line in lines) {
                        val trimmed = line.trim()
                        if (trimmed.isNotEmpty()) {
                            append("<p>").append(escapeXml(trimmed)).append("</p>\n")
                        }
                    }
                }

                val xhtml = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.1//EN" "http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd">
<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="$xmlLang">
<head>
  <title>$safeTitle</title>
  <style type="text/css">body { font-family: serif; line-height: 1.6; margin: 5%; } p { margin: 0.6em 0; }</style>
</head>
<body>
$bodyHtml
</body>
</html>"""
                writeUtf8Entry(zip, "OEBPS/$chFile", xhtml)

                manifestItems.append("""    <item id="$chId" href="$chFile" media-type="application/xhtml+xml"/>""").append('\n')
                spineItems.append("""    <itemref idref="$chId"/>""").append('\n')
                navPoints.append(
                    """    <navPoint id="nav_${idx + 1}" playOrder="${idx + 1}">
      <navLabel><text>$safeTitle</text></navLabel>
      <content src="$chFile"/>
    </navPoint>"""
                ).append('\n')
            }

            // 4. OEBPS/toc.ncx
            val escapedBook = escapeXml(bookTitle)
            writeUtf8Entry(
                zip,
                "OEBPS/toc.ncx",
                """<?xml version="1.0" encoding="UTF-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
  <head>
    <meta name="dtb:uid" content="$bookUid"/>
    <meta name="dtb:depth" content="1"/>
  </head>
  <docTitle><text>$escapedBook</text></docTitle>
  <navMap>
$navPoints  </navMap>
</ncx>"""
            )

            // 5. OEBPS/content.opf
            writeUtf8Entry(
                zip,
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" unique-identifier="BookId" version="2.0">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:title>$escapedBook</dc:title>
    <dc:creator>ANE</dc:creator>
    <dc:language>$xmlLang</dc:language>
    <dc:identifier id="BookId">$bookUid</dc:identifier>
  </metadata>
  <manifest>
    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
$manifestItems  </manifest>
  <spine toc="ncx">
$spineItems  </spine>
</package>"""
            )
        }
    }

    private fun writeUtf8Entry(zip: ZipOutputStream, path: String, content: String) {
        zip.putNextEntry(ZipEntry(path))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun escapeXml(input: String): String {
        // Scraped text can contain control characters that are illegal in XML 1.0 and break the whole EPUB
        val cleaned = input.filter { c ->
            c == '\t' || c == '\n' || c == '\r' || (c >= ' ' && c != '\uFFFE' && c != '\uFFFF')
        }
        return cleaned
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }
}
