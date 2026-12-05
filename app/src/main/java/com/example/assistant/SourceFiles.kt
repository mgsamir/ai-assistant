package com.example.assistant

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.util.zip.ZipInputStream

// Project ke "Sources" ke liye file se text nikalna: PDF, Word (.docx), aur saada text files.
object SourceFiles {
    const val MAX_CHARS = 100_000
    private val TEXT_EXT = setOf("txt", "md", "csv", "json", "log", "xml", "html", "htm", "kt", "java", "py", "js", "yml", "yaml")

    // (source, error): sahi hua to source milega, warna error ka message
    fun read(c: Context, uri: Uri): Pair<Projects.Src?, String> {
        return try {
            val name = nameOf(c, uri)
            val lower = name.lowercase()
            val ext = lower.substringAfterLast('.', "")
            val mime = c.contentResolver.getType(uri).orEmpty()
            val text = when {
                ext == "pdf" || mime == "application/pdf" -> pdfText(c, uri)
                ext == "docx" || mime.contains("wordprocessingml") -> docxText(c, uri)
                ext == "doc" -> throw IllegalArgumentException("Old .doc files are not supported. Save the file as .docx and try again.")
                ext in TEXT_EXT || mime.startsWith("text/") -> c.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
                else -> throw IllegalArgumentException("This file type is not supported. Use PDF, Word (.docx) or a text file.")
            }.trim()
            if (text.isEmpty()) return null to "No readable text found in this file. Scanned PDFs are not supported yet."
            Projects.Src(name.take(60), text.take(MAX_CHARS)) to ""
        } catch (e: IllegalArgumentException) {
            null to (e.message ?: "Unsupported file")
        } catch (e: Exception) {
            null to ("Could not read the file: " + (e.message ?: "unknown error").take(100))
        }
    }

    private fun nameOf(c: Context, uri: Uri): String {
        c.contentResolver.query(uri, null, null, null, null)?.use { cur ->
            val i = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (i >= 0 && cur.moveToFirst()) return cur.getString(i) ?: "File"
        }
        return uri.lastPathSegment ?: "File"
    }

    private fun pdfText(c: Context, uri: Uri): String {
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(c.applicationContext)
        val stream = c.contentResolver.openInputStream(uri) ?: return ""
        return stream.use { s ->
            com.tom_roush.pdfbox.pdmodel.PDDocument.load(s).use { doc ->
                com.tom_roush.pdfbox.text.PDFTextStripper().getText(doc)
            }
        }
    }

    // .docx ek zip file hai; asli text word/document.xml mein hota hai
    private fun docxText(c: Context, uri: Uri): String {
        val stream = c.contentResolver.openInputStream(uri) ?: return ""
        ZipInputStream(stream).use { z ->
            var e = z.nextEntry
            while (e != null) {
                if (e.name == "word/document.xml") {
                    val xml = z.readBytes().toString(Charsets.UTF_8)
                    return xml.replace("</w:p>", "\n").replace("<w:tab/>", "\t")
                        .replace(Regex("<[^>]+>"), "")
                        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
                }
                e = z.nextEntry
            }
        }
        return ""
    }
}
