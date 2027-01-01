package com.inknote.app.data

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class WordImportTest {
    private val runner get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = runner.targetContext

    private fun verify(name: String, bytes: ByteArray, origin: String, pages: Int) {
        val directory = kotlin.io.path.createTempDirectory(ctx.cacheDir.toPath(), "office-test-").toFile()
        try {
            val source = File(directory, name).apply { writeBytes(bytes) }
            val before = Repo.all().size
            val entry = OfficeImporter.importOffice(ctx, Uri.fromFile(source), null)
            try {
                assertEquals(name.substringBeforeLast('.'), entry.name)
                assertEquals(origin, Repo.notebookOrigin(entry.id))
                assertEquals(before + 1, Repo.all().size)
                val notebook = checkNotNull(Repo.loadNotebook(entry.id))
                assertEquals((0 until pages).toList(), notebook.pages.map { it.pdfIndex })
                val pdfFile = File(Repo.notebookDir(entry.id), checkNotNull(notebook.pdfFile))
                PDDocument.load(pdfFile).use { pdf ->
                    assertEquals(pages, pdf.numberOfPages)
                    if (origin == "DOC") assertTrue(pdf.getPage(0).resources.xObjectNames.any())
                }
                assertTrue(Repo.coverFile(entry.id).length() > 0)
                assertArrayEquals(bytes,source.readBytes())
            } finally {
                Repo.delete(entry.id)
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun word97CreatesOneAnnotatableBookWithPictureAndPageBreak() {
        val bytes = runner.context.assets.open("word-exam.doc").use { it.readBytes() }
        verify("操作系统试卷.DOC",bytes,"DOC",2)
    }

    @Test fun modernWordWithOldSuffixStillUsesXmlReader() {
        val bytes = java.io.ByteArrayOutputStream()
        ZipOutputStream(bytes).use {
            it.putNextEntry(ZipEntry("word/document.xml"))
            it.write("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>现代 Word</w:t></w:r></w:p></w:body></w:document>""".toByteArray())
            it.closeEntry()
        }
        verify("答卷.doc",bytes.toByteArray(),"DOCX",1)
    }
}
