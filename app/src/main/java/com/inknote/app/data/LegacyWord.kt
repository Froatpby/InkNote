package com.inknote.app.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.*
import com.inknote.app.data.OfficeImporter.DocBlock
import com.inknote.app.data.OfficeImporter.TableCell
import org.apache.poi.EncryptedDocumentException
import org.apache.poi.hwpf.HWPFDocument
import org.apache.poi.hwpf.HWPFOldDocument
import org.apache.poi.hwpf.OldWordFileFormatException
import org.apache.poi.hwpf.converter.AbstractWordUtils
import org.apache.poi.hwpf.usermodel.CharacterRun
import org.apache.poi.hwpf.usermodel.Paragraph
import org.apache.poi.hwpf.usermodel.Range
import org.apache.poi.hwpf.usermodel.Table
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import java.io.DataInputStream
import java.io.File

internal class LegacyWord private constructor() {
    val blocks = ArrayList<DocBlock>()
    private val pictures = HashMap<String, ByteArray>()
    private val numbering = AbstractWordUtils.NumberingState()

    private class Invalid(message: String) : IllegalArgumentException(message)

    companion object {
        private const val LOCKED = "此文档已加密，请在 Word 中移除打开密码后再导入"

        fun read(file: File): LegacyWord {
            val content = LegacyWord()
            try {
                POIFSFileSystem(file, true).use { fs ->
                    val root = fs.root
                    if (root.hasEntry("EncryptedPackage")) throw Invalid(LOCKED)
                    if (!root.hasEntry("WordDocument")) {
                        if (root.hasEntry("PowerPoint Document")) throw Invalid("旧版 PowerPoint 请先另存为 .pptx 或 PDF")
                        throw Invalid("文件中没有 Word 正文，请检查文件格式")
                    }
                    val header = ByteArray(12)
                    root.createDocumentInputStream("WordDocument").use { DataInputStream(it).readFully(header) }
                    if (header[11].toInt() and 1 != 0) throw Invalid(LOCKED)
                    val doc = try {
                        HWPFDocument(fs)
                    } catch (_: OldWordFileFormatException) {
                        HWPFOldDocument(fs).use { content.readPlainText(it.range.text()) }
                        return@use
                    }
                    doc.use { content.readBody(it) }
                }
                if (content.blocks.none { it is DocBlock.Image || it is DocBlock.Table || it is DocBlock.Para && it.text.isNotBlank() })
                    throw Invalid("没有找到可显示的 Word 正文或图片")
                return content
            } catch (e: Invalid) {
                throw e
            } catch (e: EncryptedDocumentException) {
                throw Invalid(LOCKED)
            } catch (e: Exception) {
                throw IllegalArgumentException("无法读取 .doc 正文，请检查文件是否完整，或用 Word 另存为 .docx", e)
            }
        }
    }

    private fun readBody(doc: HWPFDocument) {
        val body = doc.range
        val count = body.numParagraphs()
        var i = 0
        while (i < count) {
            val p = body.getParagraph(i++)
            if (p.isInTable) {
                val table = try { body.getTable(p) } catch (_: IllegalArgumentException) { null }
                if (table != null && addTable(table)) {
                    while (i < count && body.getParagraph(i).startOffset < table.endOffset) i++
                    continue
                }
            }
            addParagraph(doc, p)
        }
    }

    private fun readPlainText(raw: String) {
        Range.stripFields(raw).split('\u000c').forEachIndexed { index, page ->
            if (index > 0) blocks.add(DocBlock.PageBreak)
            for (line in page.split('\r')) {
                val text = clean(line)
                if (text.isNotBlank()) blocks.add(DocBlock.Para(text, Layout.Alignment.ALIGN_NORMAL, 12f,
                    0f, 0f, 4f, null, false, false))
            }
        }
    }

    private fun clean(raw: String) = raw.trimEnd('\r', '\u0007').replace('\u0007','\t')
        .replace('\r','\n').replace('\u000b','\n').replace('\u001e','-')
        .filter { it == '\t' || it == '\n' || it >= ' ' }

    private fun addTable(table: Table): Boolean {
        val rows = ArrayList<List<TableCell>>()
        var widths = FloatArray(0)
        for (i in 0 until table.numRows()) {
            val row = table.getRow(i)
            val count = row.numCells()
            if (count == 0) continue
            if (count > widths.size) widths = FloatArray(count) { row.getCell(it).width.coerceAtLeast(1).toFloat() }
            rows.add(List(count) { j ->
                val cell = row.getCell(j)
                val align = if (cell.numParagraphs() > 0) alignment(cell.getParagraph(0)) else Layout.Alignment.ALIGN_NORMAL
                TableCell(clean(Range.stripFields(cell.text())), align = align)
            })
        }
        if (rows.isEmpty()) return false
        blocks.add(DocBlock.Table(widths, rows))
        return true
    }

    private fun alignment(p: Paragraph) = when (p.justification) {
        1 -> Layout.Alignment.ALIGN_CENTER
        2 -> Layout.Alignment.ALIGN_OPPOSITE
        else -> Layout.Alignment.ALIGN_NORMAL
    }

    private fun addParagraph(doc: HWPFDocument, p: Paragraph) {
        val align = alignment(p)
        if (p.pageBreakBefore()) blocks.add(DocBlock.PageBreak)
        val initial = blocks.size
        var text = SpannableStringBuilder()
        val indent = (p.indentFromLeft / 20f).coerceAtLeast(0f)
        fun flush() {
            if (text.isEmpty()) return
            blocks.add(DocBlock.Para(text, align, 12f, indent, (p.spacingBefore / 20f).coerceIn(0f, 72f),
                (p.spacingAfter / 20f).coerceIn(2f, 72f), null, false, false))
            text = SpannableStringBuilder()
        }
        if (p.isInList) {
            val bullet = runCatching { AbstractWordUtils.getBulletText(numbering, p.list, p.ilvl.toChar()) }
                .getOrNull()?.takeIf { s -> s.isNotBlank() && s.none { it in '\ue000'..'\uf8ff' } } ?: "•"
            text.append(bullet.trimEnd()).append("  ")
        }
        var instruction = false
        for (i in 0 until p.numCharacterRuns()) {
            val run = p.getCharacterRun(i)
            if (run.isMarkedDeleted) continue
            val value = run.text()
            var start = text.length
            for ((offset, c) in value.withIndex()) {
                when (c) {
                    '\u0013' -> instruction = true
                    '\u0014', '\u0015' -> instruction = false
                    else -> if (!instruction && !run.isVanished) when (c) {
                        '\u000c', '\u0001', '\b' -> {
                            applyStyle(run, text, start)
                            flush()
                            start = 0
                            if (c == '\u000c') blocks.add(DocBlock.PageBreak)
                            else addImage(doc, run, offset, align)
                        }
                        '\u000b', '\n' -> text.append('\n')
                        '\t' -> text.append('\t')
                        '\u001e' -> text.append('-')
                        else -> if (c >= ' ') text.append(c)
                    }
                }
            }
            applyStyle(run, text, start)
        }
        flush()
        if (initial == blocks.size && p.text() == "\r")
            blocks.add(DocBlock.Para(" ", align, 8f, 0f, 0f, 2f, null, false, false))
    }

    private fun applyStyle(run: CharacterRun, text: SpannableStringBuilder, start: Int) {
        if (text.length <= start) return
        fun span(style: Any) = text.setSpan(style, start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val size = run.fontSize / 2f
        if (size in 4f..108f && size != 12f) span(RelativeSizeSpan(size / 12f))
        if (run.isBold) span(StyleSpan(Typeface.BOLD))
        if (run.isItalic) span(StyleSpan(Typeface.ITALIC))
        if (run.underlineCode != 0) span(UnderlineSpan())
        if (run.isStrikeThrough || run.isDoubleStrikeThrough) span(StrikethroughSpan())
        when (run.subSuperScriptIndex.toInt()) {
            1 -> span(SuperscriptSpan())
            2 -> span(SubscriptSpan())
        }
        val color = run.ico24
        if (color in 0..0xffffff) span(ForegroundColorSpan(Color.rgb(color and 255, (color shr 8) and 255, color shr 16)))
    }

    private fun addImage(doc: HWPFDocument, run: CharacterRun, offset: Int, align: Layout.Alignment) {
        val picture = runCatching {
            doc.picturesTable.takeIf { it.hasPicture(run) }?.extractPicture(run, true)
        }.getOrNull()
        val data = runCatching { picture?.content ?: doc.officeDrawingsMain
            .getOfficeDrawingAt(run.startOffset + offset)?.pictureData }.getOrNull()
        val key = (run.startOffset + offset).toString()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if (data != null) BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (data == null || bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            blocks.add(DocBlock.Para("［无法显示此嵌入对象］", align, 10f, 0f, 0f, 4f, null, false, false))
            return
        }
        pictures[key] = data
        fun points(goal: Int, ratio: Int) = goal / 20f * (if (ratio > 0) ratio / 1000f else 1f)
        val width = picture?.let { points(it.dxaGoal, it.horizontalScalingFactor) } ?: 0f
        val height = picture?.let { points(it.dyaGoal, it.verticalScalingFactor) } ?: 0f
        blocks.add(DocBlock.Image(key, width, height, align))
    }

    fun decodeImage(key: String): Bitmap? {
        val bytes = pictures[key] ?: return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 1600) options.inSampleSize *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }
}
