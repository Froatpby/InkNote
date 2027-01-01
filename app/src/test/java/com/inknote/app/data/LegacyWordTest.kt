package com.inknote.app.data

import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.Spanned
import android.text.style.StyleSpan
import com.inknote.app.App
import com.inknote.app.data.OfficeImporter.DocBlock
import com.inknote.app.data.OfficeImporter.DocKind
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LegacyWordTest {
    private val ctx get() = App.instance

    private fun exam() = File(ctx.cacheDir, "操作系统试卷.DOC").apply {
        checkNotNull(LegacyWordTest::class.java.getResourceAsStream("/word-exam.doc")).use { input ->
            outputStream().use { input.copyTo(it) }
        }
    }

    @Test fun detectsWordByNameMimeAndContent() {
        assertEquals(DocKind.DOC, OfficeImporter.detectKind("试卷.DoC", "application/octet-stream"))
        assertEquals(DocKind.DOC, OfficeImporter.detectKind("123", "APPLICATION/MSWORD; charset=utf-8"))
        assertEquals(DocKind.DOCX, OfficeImporter.detectKind("试卷.docx", "application/msword"))
        assertEquals(DocKind.PPTX, OfficeImporter.detectKind("课件.pptx", null))
        assertNull(OfficeImporter.detectKind("试卷.doc.exe", null))
        assertTrue(OfficeImporter.isCompoundDocument(exam().readBytes().copyOf(8)))
    }

    @Test fun word97PreservesChineseRunsTablePictureAndExplicitBreak() {
        val word = LegacyWord.read(exam())
        val title = word.blocks.first() as DocBlock.Para
        assertEquals("操作系统原理 · 期末测试 A 卷", title.text.toString())
        assertEquals(Layout.Alignment.ALIGN_CENTER, title.align)
        assertTrue((title.text as Spanned).getSpans(0, title.text.length, StyleSpan::class.java).any { it.style == Typeface.BOLD })
        val table = word.blocks.filterIsInstance<DocBlock.Table>().single()
        assertEquals(3, table.rows.size)
        assertEquals(listOf("P1","0","3"), table.rows[1].map { it.text.toString() })
        val image = word.blocks.filterIsInstance<DocBlock.Image>().single()
        assertEquals(240f, image.widthPt, 1f)
        val bitmap = checkNotNull(word.decodeImage(image.mediaPath))
        assertEquals(800, bitmap.width)
        bitmap.recycle()
        val at = word.blocks.indexOf(DocBlock.PageBreak)
        assertTrue(at > word.blocks.indexOf(image))
        assertTrue(word.blocks.drop(at + 1).filterIsInstance<DocBlock.Para>().any { it.text.contains("参考答案") })
    }

    @Test fun badProtectedOrNonWordFileLeavesNoPartialNotebook() {
        val before = Repo.all().map { it.id }
        val file = File(ctx.cacheDir, "bad.doc")
        fun failWith(expected: String) {
            val failure = assertThrows(IllegalArgumentException::class.java) {
                OfficeImporter.importOffice(ctx, Uri.fromFile(file), null)
            }
            assertTrue(failure.message, failure.message!!.contains(expected))
            assertEquals(before, Repo.all().map { it.id })
            assertTrue(ctx.cacheDir.listFiles().orEmpty().none { it.name.startsWith("office_") })
        }
        file.writeBytes(exam().readBytes().copyOf(140))
        failWith("无法读取")
        for (name in listOf("WordDocument","PowerPoint Document","EncryptedPackage")) {
            POIFSFileSystem().use { fs ->
                fs.createDocument(ByteArray(16).apply { this[11] = 1 }.inputStream(), name)
                file.outputStream().use { fs.writeFilesystem(it) }
            }
            failWith(if (name.startsWith("PowerPoint")) "PowerPoint" else "加密")
        }
    }
}
