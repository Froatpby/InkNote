package com.inknote.app.data

import android.content.Context
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.*
import android.util.Xml
import com.inknote.app.model.LibEntry
import com.inknote.app.model.Page
import com.inknote.app.model.newId
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin native OOXML importer for Word (.docx) and PowerPoint (.pptx).
 * Parses XML + embedded media directly from the ZIP archive and renders crisp
 * multi-page vector+image PDFs that open natively in InkNote for full annotation
 * and margin expansion.
 */
object OfficeImporter {

    private const val EMU_PER_PT = 12700f

    enum class DocKind(val tag: String, val coverColor: Int) {
        DOCX("DOCX", 0xFF2B579A.toInt()),
        PPTX("PPTX", 0xFFD24726.toInt()),
    }

    fun detectKind(name: String?, mime: String?): DocKind? {
        val n = name?.lowercase() ?: ""
        val m = mime?.lowercase() ?: ""
        return when {
            n.endsWith(".docx") || m.contains("wordprocessingml") -> DocKind.DOCX
            n.endsWith(".pptx") || m.contains("presentationml") -> DocKind.PPTX
            else -> null
        }
    }

    private class ZipArchive(private val zf: ZipFile) : Closeable {
        private val index = LinkedHashMap<String, ZipEntry>()

        init {
            val en = zf.entries()
            while (en.hasMoreElements()) {
                val ze = en.nextElement()
                if (!ze.isDirectory) {
                    val key = ze.name.replace('\\', '/').trimStart('/')
                    index[key] = ze
                }
            }
        }

        val keys: Set<String> get() = index.keys
        fun containsKey(key: String): Boolean = index.containsKey(key)

        operator fun get(key: String): ByteArray? {
            val ze = index[key] ?: return null
            if (ze.size > 64L * 1024L * 1024L) return null
            return zf.getInputStream(ze).use { it.readBytes() }
        }

        fun decodeBitmap(key: String, maxDim: Int = 1800): Bitmap? {
            val ze = index[key] ?: return null
            return try {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                zf.getInputStream(ze).use { BitmapFactory.decodeStream(it, null, opts) }
                if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
                var sample = 1
                while (opts.outWidth / sample > maxDim || opts.outHeight / sample > maxDim) sample *= 2
                zf.getInputStream(ze).use {
                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
                }
            } catch (_: Exception) {
                null
            }
        }

        override fun close() {
            try { zf.close() } catch (_: Exception) {}
        }
    }

    /** Imports a .docx or .pptx URI into the library as an annotatable notebook. Call off UI thread. */
    fun importOffice(ctx: Context, uri: Uri, parentId: String?, forcedKind: DocKind? = null): LibEntry {
        val rawName = Repo.displayName(ctx, uri)
        val mime = try { ctx.contentResolver.getType(uri) } catch (_: Exception) { null }
        val tmpZip = File(ctx.cacheDir, "office_${System.nanoTime()}.zip")
        try {
            val header = ByteArray(4)
            var headerLen = 0
            val inp = ctx.contentResolver.openInputStream(uri) ?: throw IllegalStateException("无法读取所选文件")
            inp.use { src ->
                FileOutputStream(tmpZip).use { dst ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = src.read(buf)
                        if (n <= 0) break
                        if (headerLen < 4) {
                            val take = min(4 - headerLen, n)
                            System.arraycopy(buf, 0, header, headerLen, take)
                            headerLen += take
                        }
                        dst.write(buf, 0, n)
                    }
                }
            }
            if (headerLen < 4 || header[0] != 'P'.code.toByte() || header[1] != 'K'.code.toByte()) {
                throw IllegalArgumentException("暂仅支持新版 .docx / .pptx 格式（不支持旧版 .doc / .ppt 二进制格式，可先另存为 .docx / .pptx 或 PDF）")
            }

            ZipArchive(ZipFile(tmpZip)).use { entries ->
                val kind = forcedKind ?: detectKind(rawName, mime) ?: when {
                    entries.containsKey("word/document.xml") -> DocKind.DOCX
                    entries.containsKey("ppt/presentation.xml") -> DocKind.PPTX
                    else -> throw IllegalArgumentException("无法识别的 Office 文档格式")
                }

                val title = rawName
                    ?.removeSuffix(".docx")?.removeSuffix(".DOCX")
                    ?.removeSuffix(".pptx")?.removeSuffix(".PPTX")
                    ?.ifBlank { null }
                    ?: if (kind == DocKind.DOCX) "Word 文档" else "PPT 演示文稿"

                val id = newId()
                val dir = Repo.notebookDir(id).apply { mkdirs() }
                val pdfFile = File(dir, "source.pdf")
                try {
                    when (kind) {
                        DocKind.DOCX -> renderDocxToPdf(entries, pdfFile)
                        DocKind.PPTX -> renderPptxToPdf(entries, pdfFile)
                    }

                    // Persist origin tag ("DOCX" or "PPTX") for badge display on bookshelf
                    File(dir, "origin.txt").writeText(kind.tag)
                    Repo.invalidateNotebookMeta(id)

                    val entry = Repo.createFromPdfFile(id, pdfFile, title, parentId, kind.coverColor)
                    val nb = Repo.loadNotebook(entry.id)
                    if (nb != null && nb.pages.isNotEmpty()) {
                        Exporter.saveCover(entry.id, nb.pages[0], dir, pdfFile)
                    }
                    return entry
                } catch (t: Throwable) {
                    dir.deleteRecursively()
                    Repo.invalidateNotebookMeta(id)
                    throw t
                }
            }
        } finally {
            tmpZip.delete()
        }
    }

    private fun parseRels(xmlBytes: ByteArray?): Map<String, String> {
        if (xmlBytes == null) return emptyMap()
        val rels = HashMap<String, String>()
        val xp = newParser(xmlBytes)
        while (xp.eventType != XmlPullParser.END_DOCUMENT) {
            if (xp.eventType == XmlPullParser.START_TAG && xp.name == "Relationship") {
                val id = attrByLocalName(xp, "Id")
                val target = attrByLocalName(xp, "Target")
                if (id != null && target != null) rels[id] = target
            }
            xp.next()
        }
        return rels
    }

    private fun resolvePath(baseDir: String, target: String): String {
        if (target.startsWith("/")) return target.trimStart('/')
        val parts = ArrayList<String>()
        if (baseDir.isNotEmpty()) parts.addAll(baseDir.split('/').filter { it.isNotEmpty() })
        for (seg in target.replace('\\', '/').split('/')) {
            when (seg) {
                "", "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(seg)
            }
        }
        return parts.joinToString("/")
    }

    private fun newParser(bytes: ByteArray): XmlPullParser = Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        setInput(ByteArrayInputStream(bytes), "UTF-8")
    }

    private fun parseHexColor(hex: String?, fallback: Int? = null): Int? {
        if (hex.isNullOrBlank() || hex.equals("auto", true) || hex.equals("none", true)) return fallback
        val clean = hex.trim().removePrefix("#")
        return try {
            when (clean.length) {
                6 -> (0xFF000000.toInt() or clean.toInt(16))
                8 -> clean.toLong(16).toInt()
                else -> fallback
            }
        } catch (_: Exception) { fallback }
    }

    // =========================================================================
    // WORD (.docx) PARSER & RENDERER
    // =========================================================================

    private sealed class DocBlock {
        class Para(
            val text: CharSequence,
            val align: Layout.Alignment,
            val baseFontPt: Float,
            val indentLeft: Float,
            val spaceBefore: Float,
            val spaceAfter: Float,
            val bgColor: Int?,
            val hasBottomRule: Boolean,
            val pageBreakBefore: Boolean,
        ) : DocBlock()

        class Image(
            val mediaPath: String,
            val widthPt: Float,
            val heightPt: Float,
            val align: Layout.Alignment,
        ) : DocBlock()

        class Table(
            val colWeights: FloatArray,
            val rows: List<List<TableCell>>,
        ) : DocBlock()

        object PageBreak : DocBlock()
    }

    private class TableCell(
        val text: CharSequence,
        val span: Int = 1,
        val bgColor: Int? = null,
        val align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
    )

    private fun renderDocxToPdf(entries: ZipArchive, outFile: File) {
        val docXml = entries["word/document.xml"] ?: throw IllegalArgumentException("无效的 .docx 文件（缺少 document.xml）")
        val rels = parseRels(entries["word/_rels/document.xml.rels"])
        val styleFontSizes = parseDocxStyles(entries["word/styles.xml"])
        val blocks = parseDocxBody(docXml, rels, styleFontSizes)

        val pw = Page.A4_W.toInt() // 595
        val ph = Page.A4_H.toInt() // 842
        val marginX = 48f
        val marginTop = 50f
        val marginBot = 48f
        val contentW = pw - marginX * 2f
        val contentMaxY = ph - marginBot

        val doc = PdfDocument()
        var pageNum = 0
        var pdfPage: PdfDocument.Page? = null
        var canvas: Canvas? = null
        var curY = marginTop

        val pageNumPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF94A3B8.toInt(); textSize = 9.5f; textAlign = Paint.Align.CENTER
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFCBD5E1.toInt(); strokeWidth = 0.7f }
        val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        fun finishCurrentPage() {
            pdfPage?.let { p ->
                canvas?.drawText("$pageNum", pw / 2f, ph - 22f, pageNumPaint)
                doc.finishPage(p)
            }
            pdfPage = null; canvas = null
        }

        fun startNewPage() {
            finishCurrentPage()
            pageNum++
            val info = PdfDocument.PageInfo.Builder(pw, ph, pageNum).create()
            pdfPage = doc.startPage(info)
            canvas = pdfPage!!.canvas
            canvas!!.drawColor(Color.WHITE)
            curY = marginTop
        }

        try {
            startNewPage()
            if (blocks.isEmpty()) {
                val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f; color = 0xFF64748B.toInt() }
                canvas!!.drawText("（空白 Word 文档）", marginX, curY + 14f, tp)
            }

            for (block in blocks) {
                when (block) {
                    is DocBlock.PageBreak -> {
                        if (curY > marginTop + 2f) startNewPage()
                    }
                    is DocBlock.Para -> {
                        if (block.pageBreakBefore && curY > marginTop + 2f) startNewPage()
                        val left = marginX + block.indentLeft.coerceIn(0f, contentW * 0.45f)
                        val availW = (contentW - (left - marginX)).coerceAtLeast(80f).toInt()
                        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                            textSize = block.baseFontPt
                            color = 0xFF1F2430.toInt()
                        }
                        val layout = StaticLayout.Builder.obtain(block.text, 0, block.text.length, tp, availW)
                            .setAlignment(block.align)
                            .setLineSpacing(1.5f, 1.28f)
                            .build()

                        if (curY > marginTop + 1f) curY += block.spaceBefore

                        var line = 0
                        while (line < layout.lineCount) {
                            val startTop = layout.getLineTop(line)
                            var endLine = line
                            while (endLine < layout.lineCount) {
                                val h = layout.getLineBottom(endLine) - startTop
                                if (curY + h > contentMaxY) break
                                endLine++
                            }
                            if (endLine == line) {
                                // Current line doesn't fit on remaining page
                                if (curY > marginTop + 2f) {
                                    startNewPage()
                                    continue
                                } else {
                                    endLine = line + 1
                                }
                            }
                            val sliceH = (layout.getLineBottom(endLine - 1) - startTop).toFloat()
                            val c = canvas!!
                            block.bgColor?.let { bg ->
                                fillPaint.color = bg
                                c.drawRect(left - 4f, curY - 2f, marginX + contentW + 4f, curY + sliceH + 2f, fillPaint)
                            }
                            c.save()
                            c.translate(left, curY)
                            c.clipRect(0f, 0f, availW.toFloat(), sliceH + 2f)
                            c.translate(0f, -startTop.toFloat())
                            layout.draw(c)
                            c.restore()
                            curY += sliceH
                            line = endLine
                            if (line < layout.lineCount) startNewPage()
                        }
                        if (block.hasBottomRule) {
                            curY += 3f
                            linePaint.color = 0xFFCBD5E1.toInt(); linePaint.strokeWidth = 0.8f
                            canvas!!.drawLine(marginX, curY, marginX + contentW, curY, linePaint)
                            curY += 3f
                        }
                        curY += block.spaceAfter
                    }
                    is DocBlock.Image -> {
                        val bmp = entries.decodeBitmap(block.mediaPath, 1600) ?: continue
                        try {
                            val maxH = (contentMaxY - marginTop) * 0.85f
                            var w = if (block.widthPt > 4f) block.widthPt else bmp.width * 0.5f
                            var h = if (block.heightPt > 4f) block.heightPt else bmp.height * 0.5f
                            val scale = min(1f, min(contentW / w, maxH / h))
                            w *= scale; h *= scale
                            if (curY + h > contentMaxY && curY > marginTop + 2f) startNewPage()
                            val x = when (block.align) {
                                Layout.Alignment.ALIGN_CENTER -> marginX + (contentW - w) / 2f
                                Layout.Alignment.ALIGN_OPPOSITE -> marginX + contentW - w
                                else -> marginX
                            }
                            canvas!!.drawBitmap(bmp, null, RectF(x, curY, x + w, curY + h), bmpPaint)
                            curY += h + 10f
                        } finally {
                            bmp.recycle()
                        }
                    }
                    is DocBlock.Table -> {
                        val nCols = max(1, block.colWeights.size)
                        val wSum = block.colWeights.sum().takeIf { it > 0f } ?: nCols.toFloat()
                        val colW = FloatArray(nCols) { i -> contentW * (block.colWeights[i] / wSum) }
                        val cellPad = 5f
                        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10f; color = 0xFF1F2430.toInt() }

                        for (row in block.rows) {
                            // Measure row height
                            val layouts = ArrayList<Triple<Int, Float, StaticLayout>>()
                            var colCursor = 0
                            var rowH = 18f
                            for (cell in row) {
                                if (colCursor >= nCols) break
                                val span = cell.span.coerceIn(1, nCols - colCursor)
                                var cw = 0f
                                for (k in 0 until span) cw += colW[colCursor + k]
                                val innerW = (cw - cellPad * 2f).coerceAtLeast(16f).toInt()
                                val l = StaticLayout.Builder.obtain(cell.text, 0, cell.text.length, TextPaint(tp), innerW)
                                    .setAlignment(cell.align)
                                    .setLineSpacing(1f, 1.18f)
                                    .build()
                                rowH = max(rowH, l.height + cellPad * 2f)
                                layouts.add(Triple(colCursor, cw, l))
                                colCursor += span
                            }
                            if (curY + rowH > contentMaxY && curY > marginTop + 2f) startNewPage()
                            val c = canvas!!
                            var cx = marginX
                            var cellIdx = 0
                            colCursor = 0
                            for ((colStart, cw, l) in layouts) {
                                // compute exact x
                                cx = marginX
                                for (k in 0 until colStart) cx += colW[k]
                                val cell = row[cellIdx++]
                                cell.bgColor?.let { bg ->
                                    fillPaint.color = bg
                                    c.drawRect(cx, curY, cx + cw, curY + rowH, fillPaint)
                                }
                                linePaint.color = 0xFFCBD5E1.toInt(); linePaint.strokeWidth = 0.6f
                                c.drawRect(cx, curY, cx + cw, curY + rowH, linePaint)
                                c.save()
                                c.translate(cx + cellPad, curY + cellPad)
                                l.draw(c)
                                c.restore()
                            }
                            curY += rowH
                        }
                        curY += 10f
                    }
                }
            }
            finishCurrentPage()
            outFile.parentFile?.mkdirs()
            FileOutputStream(outFile).use { doc.writeTo(it) }
        } finally {
            doc.close()
        }
    }

    private fun parseDocxStyles(bytes: ByteArray?): Map<String, Float> {
        if (bytes == null) return emptyMap()
        val out = HashMap<String, Float>()
        val xp = newParser(bytes)
        var curStyleId: String? = null
        while (xp.eventType != XmlPullParser.END_DOCUMENT) {
            if (xp.eventType == XmlPullParser.START_TAG) {
                when (xp.name) {
                    "style" -> curStyleId = attrByLocalName(xp, "styleId")
                    "sz" -> if (curStyleId != null) {
                        attrByLocalName(xp, "val")?.toFloatOrNull()?.let { out[curStyleId!!] = it / 2f }
                    }
                }
            } else if (xp.eventType == XmlPullParser.END_TAG && xp.name == "style") {
                curStyleId = null
            }
            xp.next()
        }
        return out
    }

    private fun parseDocxBody(
        docXml: ByteArray,
        rels: Map<String, String>,
        styleSizes: Map<String, Float>,
    ): List<DocBlock> {
        val blocks = ArrayList<DocBlock>()
        val xp = newParser(docXml)
        while (xp.eventType != XmlPullParser.END_DOCUMENT) {
            if (xp.eventType == XmlPullParser.START_TAG) {
                when (xp.name) {
                    "p" -> parseDocxParagraph(xp, rels, styleSizes, blocks)
                    "tbl" -> parseDocxTable(xp, rels, styleSizes)?.let { blocks.add(it) }
                }
            }
            xp.next()
        }
        return blocks
    }

    private fun parseDocxParagraph(
        xp: XmlPullParser,
        rels: Map<String, String>,
        styleSizes: Map<String, Float>,
        out: MutableList<DocBlock>,
    ) {
        val startDepth = xp.depth
        var styleId = ""
        var align = Layout.Alignment.ALIGN_NORMAL
        var indentLeft = 0f
        var spaceBefore = 0f
        var spaceAfter = 5f
        var bgColor: Int? = null
        var hasBottomRule = false
        var pageBreakBefore = false
        var isList = false
        var listLevel = 0

        val ssb = SpannableStringBuilder()
        val inlineImages = ArrayList<DocBlock.Image>()
        var trailingPageBreak = false

        var inPPr = false
        var inRPr = false
        var bold = false
        var italic = false
        var underline = false
        var strike = false
        var runFontPt: Float? = null
        var runColor: Int? = null
        var runHighlight: Int? = null

        var imgCx = 0f; var imgCy = 0f
        var skipDepth = -1

        xp.next()
        while (!(xp.eventType == XmlPullParser.END_TAG && xp.name == "p" && xp.depth == startDepth) &&
            xp.eventType != XmlPullParser.END_DOCUMENT
        ) {
            if (skipDepth >= 0) {
                if (xp.eventType == XmlPullParser.END_TAG && xp.depth == skipDepth) skipDepth = -1
                xp.next()
                continue
            }
            when (xp.eventType) {
                XmlPullParser.START_TAG -> {
                    when (xp.name) {
                        "Fallback", "del" -> skipDepth = xp.depth
                        "pPr" -> inPPr = true
                        "r" -> {
                            bold = false; italic = false; underline = false; strike = false
                            runFontPt = null; runColor = null; runHighlight = null
                        }
                        "rPr" -> if (!inPPr) inRPr = true
                        "pStyle" -> if (inPPr) styleId = attrByLocalName(xp, "val") ?: ""
                        "jc" -> if (inPPr) {
                            align = when (attrByLocalName(xp, "val")) {
                                "center" -> Layout.Alignment.ALIGN_CENTER
                                "right", "end" -> Layout.Alignment.ALIGN_OPPOSITE
                                else -> Layout.Alignment.ALIGN_NORMAL
                            }
                        }
                        "ind" -> if (inPPr) {
                            val leftTwips = attrByLocalName(xp, "left")?.toFloatOrNull()
                                ?: attrByLocalName(xp, "start")?.toFloatOrNull() ?: 0f
                            indentLeft = leftTwips / 20f
                        }
                        "spacing" -> if (inPPr) {
                            attrByLocalName(xp, "before")?.toFloatOrNull()?.let { spaceBefore = it / 20f }
                            attrByLocalName(xp, "after")?.toFloatOrNull()?.let { spaceAfter = it / 20f }
                        }
                        "shd" -> if (inPPr) {
                            val fill = attrByLocalName(xp, "fill")
                            if (fill != null && !fill.equals("FFFFFF", true)) bgColor = parseHexColor(fill)
                        }
                        "bottom" -> if (inPPr) {
                            val v = attrByLocalName(xp, "val")
                            if (v != null && v != "none" && v != "nil") hasBottomRule = true
                        }
                        "pageBreakBefore" -> if (inPPr) pageBreakBefore = attrByLocalName(xp, "val") != "0"
                        "numPr" -> if (inPPr) isList = true
                        "ilvl" -> if (inPPr) listLevel = attrByLocalName(xp, "val")?.toIntOrNull() ?: 0
                        "b" -> if (inRPr) bold = attrByLocalName(xp, "val") != "0" && attrByLocalName(xp, "val") != "false"
                        "i" -> if (inRPr) italic = attrByLocalName(xp, "val") != "0" && attrByLocalName(xp, "val") != "false"
                        "u" -> if (inRPr) underline = attrByLocalName(xp, "val") != "none"
                        "strike", "dstrike" -> if (inRPr) strike = attrByLocalName(xp, "val") != "0"
                        "sz" -> if (inRPr) runFontPt = attrByLocalName(xp, "val")?.toFloatOrNull()?.div(2f)
                        "color" -> if (inRPr) runColor = parseHexColor(attrByLocalName(xp, "val"))
                        "highlight" -> if (inRPr) runHighlight = wordHighlightColor(attrByLocalName(xp, "val"))
                        "t" -> {
                            val text = xp.nextText()
                            if (text.isNotEmpty()) {
                                val s = ssb.length
                                ssb.append(text)
                                val e = ssb.length
                                val styleMask = (if (bold) Typeface.BOLD else 0) or (if (italic) Typeface.ITALIC else 0)
                                if (styleMask != 0) ssb.setSpan(StyleSpan(styleMask), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                if (underline) ssb.setSpan(UnderlineSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                if (strike) ssb.setSpan(StrikethroughSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                runColor?.let { ssb.setSpan(ForegroundColorSpan(it), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
                                runHighlight?.let { ssb.setSpan(BackgroundColorSpan(it), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
                                runFontPt?.let { pt ->
                                    ssb.setSpan(AbsoluteSizeSpan(pt.roundToInt().coerceIn(7, 42), false), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                }
                            }
                        }
                        "tab" -> ssb.append("    ")
                        "br" -> {
                            if (attrByLocalName(xp, "type") == "page") {
                                if (ssb.isEmpty()) pageBreakBefore = true else trailingPageBreak = true
                            } else {
                                ssb.append("\n")
                            }
                        }
                        "extent" -> {
                            imgCx = (attrByLocalName(xp, "cx")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                            imgCy = (attrByLocalName(xp, "cy")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        }
                        "blip" -> {
                            val rId = attrByLocalName(xp, "embed")
                            val target = rId?.let { rels[it] }
                            if (target != null) {
                                inlineImages.add(DocBlock.Image(resolvePath("word", target), imgCx, imgCy, align))
                                imgCx = 0f; imgCy = 0f
                            }
                        }
                        "imagedata" -> {
                            val rId = attrByLocalName(xp, "id")
                            val target = rId?.let { rels[it] }
                            if (target != null) {
                                inlineImages.add(DocBlock.Image(resolvePath("word", target), imgCx, imgCy, align))
                                imgCx = 0f; imgCy = 0f
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (xp.name) {
                        "pPr" -> inPPr = false
                        "rPr" -> inRPr = false
                    }
                }
            }
            xp.next()
        }

        // Heading / Title styling defaults
        val lowerStyle = styleId.lowercase()
        var basePt = styleSizes[styleId] ?: 11.5f
        var headingBold = false
        when {
            lowerStyle.contains("title") && !lowerStyle.contains("sub") -> {
                basePt = max(basePt, 20f); headingBold = true; spaceBefore = max(spaceBefore, 8f); spaceAfter = max(spaceAfter, 10f)
            }
            lowerStyle == "heading1" || lowerStyle == "1" -> {
                basePt = max(basePt, 17f); headingBold = true; spaceBefore = max(spaceBefore, 12f); spaceAfter = max(spaceAfter, 6f)
            }
            lowerStyle == "heading2" || lowerStyle == "2" -> {
                basePt = max(basePt, 14.5f); headingBold = true; spaceBefore = max(spaceBefore, 10f); spaceAfter = max(spaceAfter, 5f)
            }
            lowerStyle == "heading3" || lowerStyle == "3" -> {
                basePt = max(basePt, 13f); headingBold = true; spaceBefore = max(spaceBefore, 8f); spaceAfter = max(spaceAfter, 4f)
            }
            lowerStyle.startsWith("heading") -> {
                basePt = max(basePt, 12f); headingBold = true; spaceBefore = max(spaceBefore, 6f); spaceAfter = max(spaceAfter, 4f)
            }
        }
        if (headingBold && ssb.isNotEmpty()) {
            ssb.setSpan(StyleSpan(Typeface.BOLD), 0, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (isList && ssb.isNotEmpty()) {
            val bullet = when (listLevel % 3) { 0 -> "•  "; 1 -> "◦  "; else -> "▪  " }
            ssb.insert(0, bullet)
            indentLeft = max(indentLeft, 14f + listLevel * 14f)
        }

        if (ssb.isNotEmpty() || hasBottomRule) {
            out.add(DocBlock.Para(ssb, align, basePt, indentLeft, spaceBefore, spaceAfter, bgColor, hasBottomRule, pageBreakBefore))
        } else if (inlineImages.isEmpty() && !pageBreakBefore && !trailingPageBreak) {
            // Preserve intentional blank paragraph spacing
            out.add(DocBlock.Para(" ", align, 8f, 0f, 0f, 3f, null, false, false))
        } else if (pageBreakBefore) {
            out.add(DocBlock.PageBreak)
        }
        out.addAll(inlineImages)
        if (trailingPageBreak) out.add(DocBlock.PageBreak)
    }

    private fun parseDocxTable(
        xp: XmlPullParser,
        rels: Map<String, String>,
        styleSizes: Map<String, Float>,
    ): DocBlock.Table? {
        val startDepth = xp.depth
        val gridCols = ArrayList<Float>()
        val rows = ArrayList<List<TableCell>>()
        var curRow: ArrayList<TableCell>? = null
        var curCellSpan = 1
        var curCellBg: Int? = null
        var curCellText = SpannableStringBuilder()
        var curCellAlign = Layout.Alignment.ALIGN_NORMAL
        var inTc = false
        var inTcPr = false

        xp.next()
        while (!(xp.eventType == XmlPullParser.END_TAG && xp.name == "tbl" && xp.depth == startDepth) &&
            xp.eventType != XmlPullParser.END_DOCUMENT
        ) {
            when (xp.eventType) {
                XmlPullParser.START_TAG -> when (xp.name) {
                    "gridCol" -> if (xp.depth == startDepth + 2) {
                        gridCols.add(((attrByLocalName(xp, "w")?.toFloatOrNull() ?: 1000f) / 20f).coerceAtLeast(10f))
                    }
                    "tr" -> if (xp.depth == startDepth + 1) curRow = ArrayList()
                    "tc" -> if (xp.depth == startDepth + 2) {
                        inTc = true; curCellSpan = 1; curCellBg = null
                        curCellText = SpannableStringBuilder(); curCellAlign = Layout.Alignment.ALIGN_NORMAL
                    }
                    "tcPr" -> if (inTc && xp.depth == startDepth + 3) inTcPr = true
                    "gridSpan" -> if (inTcPr) curCellSpan = attrByLocalName(xp, "val")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                    "shd" -> if (inTcPr) {
                        val f = attrByLocalName(xp, "fill")
                        if (f != null && !f.equals("FFFFFF", true)) curCellBg = parseHexColor(f)
                    }
                    "p" -> if (inTc) {
                        val cellBlocks = ArrayList<DocBlock>()
                        parseDocxParagraph(xp, rels, styleSizes, cellBlocks)
                        for (b in cellBlocks) {
                            if (b is DocBlock.Para) {
                                if (curCellText.isNotEmpty()) curCellText.append("\n")
                                curCellText.append(b.text)
                                curCellAlign = b.align
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> when (xp.name) {
                    "tcPr" -> if (xp.depth == startDepth + 3) inTcPr = false
                    "tc" -> if (xp.depth == startDepth + 2) {
                        curRow?.add(TableCell(curCellText, curCellSpan, curCellBg, curCellAlign))
                        inTc = false
                    }
                    "tr" -> if (xp.depth == startDepth + 1) {
                        curRow?.takeIf { it.isNotEmpty() }?.let { rows.add(it) }
                        curRow = null
                    }
                }
            }
            xp.next()
        }
        if (rows.isEmpty()) return null
        val maxCols = max(gridCols.size, rows.maxOf { r -> r.sumOf { it.span } })
        val weights = if (gridCols.size == maxCols) gridCols.toFloatArray() else FloatArray(maxCols) { 1f }
        return DocBlock.Table(weights, rows)
    }

    private fun wordHighlightColor(name: String?): Int? = when (name?.lowercase()) {
        "yellow" -> 0x99FFF176.toInt()
        "green" -> 0x88A5D6A7.toInt()
        "cyan" -> 0x8880DEEA.toInt()
        "magenta", "pink" -> 0x88F48FB1.toInt()
        "blue" -> 0x7790CAF9.toInt()
        "red" -> 0x77EF9A9A.toInt()
        "lightgray", "darkgray" -> 0x77CBD5E1.toInt()
        else -> null
    }

    // =========================================================================
    // POWERPOINT (.pptx) PARSER & RENDERER
    // =========================================================================

    private class PptRect(val x: Float, val y: Float, val w: Float, val h: Float, val rotDeg: Float = 0f)

    private sealed class SlideElem {
        class Shape(
            val rect: PptRect,
            val geom: String,
            val fill: Int?,
            val strokeColor: Int?,
            val strokeWidth: Float,
            val text: CharSequence?,
            val baseFontPt: Float,
            val align: Layout.Alignment,
            val vAnchor: String,
        ) : SlideElem()

        class Picture(val rect: PptRect, val mediaPath: String) : SlideElem()

        class Table(val rect: PptRect, val colWeights: FloatArray, val rows: List<List<TableCell>>) : SlideElem()
    }

    private fun renderPptxToPdf(entries: ZipArchive, outFile: File) {
        val presXml = entries["ppt/presentation.xml"] ?: throw IllegalArgumentException("无效的 .pptx 文件（缺少 presentation.xml）")
        val presRels = parseRels(entries["ppt/_rels/presentation.xml.rels"])
        val themeColors = parsePptTheme(entries)

        // Read slide dimensions & ordered slide list
        var slideW = 960f
        var slideH = 540f
        val slidePaths = ArrayList<String>()
        val xp = newParser(presXml)
        while (xp.eventType != XmlPullParser.END_DOCUMENT) {
            if (xp.eventType == XmlPullParser.START_TAG) {
                when (xp.name) {
                    "sldSz" -> {
                        val cx = attrByLocalName(xp, "cx")?.toFloatOrNull()
                        val cy = attrByLocalName(xp, "cy")?.toFloatOrNull()
                        if (cx != null && cy != null && cx > 0 && cy > 0) {
                            slideW = cx / EMU_PER_PT
                            slideH = cy / EMU_PER_PT
                        }
                    }
                    "sldId" -> {
                        val rId = xp.getAttributeValue("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
                            ?: xp.getAttributeValue("http://purl.oclc.org/ooxml/officeDocument/relationships", "id")
                        val target = rId?.let { presRels[it] }
                        if (target != null) slidePaths.add(resolvePath("ppt", target))
                    }
                }
            }
            xp.next()
        }
        // Fallback: sorted ppt/slides/slide*.xml if sldIdLst wasn't resolved
        if (slidePaths.isEmpty()) {
            entries.keys.filter { it.matches(Regex("ppt/slides/slide\\d+\\.xml")) }
                .sortedBy { Regex("\\d+").find(it)?.value?.toIntOrNull() ?: 0 }
                .forEach { slidePaths.add(it) }
        }
        if (slidePaths.isEmpty()) throw IllegalArgumentException("未在 PPTX 中找到幻灯片页面")

        val fitScale = min(1f, min(1600f / slideW.coerceAtLeast(1f), 1200f / slideH.coerceAtLeast(1f)))
        val pw = ceil(slideW * fitScale).toInt().coerceIn(240, 1600)
        val ph = ceil(slideH * fitScale).toInt().coerceIn(180, 1200)
        val doc = PdfDocument()
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        try {
            slidePaths.forEachIndexed { idx, slidePath ->
                val slideBytes = entries[slidePath] ?: throw IllegalArgumentException("无法读取幻灯片：$slidePath")
                val relsPath = slidePath.substringBeforeLast('/') + "/_rels/" + slidePath.substringAfterLast('/') + ".rels"
                val slideRels = parseRels(entries[relsPath])

                // Load layout placeholder boxes & fallback background if present
                val layoutTarget = slideRels.values.firstOrNull { it.contains("slideLayout") }
                val layoutPath = layoutTarget?.let { resolvePath("ppt/slides", it) }
                val layoutInfo = layoutPath?.let { entries[it] }?.let { parseSlideLayout(it, themeColors) }

                val parsed = parseSlide(slideBytes, slideRels, themeColors, layoutInfo, slideW, slideH)
                val info = PdfDocument.PageInfo.Builder(pw, ph, idx + 1).create()
                val page = doc.startPage(info)
                val c = page.canvas

                // Background
                c.drawColor(parsed.bgColor ?: layoutInfo?.bgColor ?: Color.WHITE)
                c.save()
                if (fitScale < 0.999f) c.scale(fitScale, fitScale)
                parsed.bgImagePath?.let { imgPath ->
                    entries.decodeBitmap(imgPath, 1800)?.let { bmp ->
                        try { c.drawBitmap(bmp, null, RectF(0f, 0f, slideW, slideH), bmpPaint) } finally { bmp.recycle() }
                    }
                }

                // Elements
                for (el in parsed.elements) {
                    when (el) {
                        is SlideElem.Picture -> {
                            val bmp = entries.decodeBitmap(el.mediaPath, 1600) ?: continue
                            try {
                                c.save()
                                if (el.rect.rotDeg != 0f) c.rotate(el.rect.rotDeg, el.rect.x + el.rect.w / 2f, el.rect.y + el.rect.h / 2f)
                                c.drawBitmap(bmp, null, RectF(el.rect.x, el.rect.y, el.rect.x + el.rect.w, el.rect.y + el.rect.h), bmpPaint)
                                c.restore()
                            } finally { bmp.recycle() }
                        }
                        is SlideElem.Shape -> {
                            val r = RectF(el.rect.x, el.rect.y, el.rect.x + el.rect.w, el.rect.y + el.rect.h)
                            c.save()
                            if (el.rect.rotDeg != 0f) c.rotate(el.rect.rotDeg, r.centerX(), r.centerY())
                            el.fill?.let { col ->
                                fillPaint.color = col
                                when (el.geom) {
                                    "ellipse" -> c.drawOval(r, fillPaint)
                                    "roundRect" -> c.drawRoundRect(r, min(r.width(), r.height()) * 0.12f, min(r.width(), r.height()) * 0.12f, fillPaint)
                                    "line", "straightConnector1" -> {}
                                    else -> c.drawRect(r, fillPaint)
                                }
                            }
                            el.strokeColor?.let { col ->
                                strokePaint.color = col
                                strokePaint.strokeWidth = el.strokeWidth.coerceIn(0.6f, 8f)
                                when (el.geom) {
                                    "ellipse" -> c.drawOval(r, strokePaint)
                                    "roundRect" -> c.drawRoundRect(r, min(r.width(), r.height()) * 0.12f, min(r.width(), r.height()) * 0.12f, strokePaint)
                                    "line", "straightConnector1" -> c.drawLine(r.left, r.top, r.right, r.bottom, strokePaint)
                                    else -> c.drawRect(r, strokePaint)
                                }
                            }
                            if (!el.text.isNullOrBlank() && r.width() > 8f) {
                                val padX = 7f; val padY = 5f
                                val availW = (r.width() - padX * 2f).coerceAtLeast(16f).toInt()
                                val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                                    textSize = el.baseFontPt
                                    color = defaultTextColorForBg(el.fill ?: parsed.bgColor ?: Color.WHITE)
                                }
                                val l = StaticLayout.Builder.obtain(el.text, 0, el.text.length, tp, availW)
                                    .setAlignment(el.align)
                                    .setLineSpacing(1.5f, 1.2f)
                                    .build()
                                val ty = when (el.vAnchor) {
                                    "ctr" -> r.top + max(padY, (r.height() - l.height) / 2f)
                                    "b" -> r.bottom - padY - l.height
                                    else -> r.top + padY
                                }
                                c.save()
                                c.translate(r.left + padX, ty)
                                l.draw(c)
                                c.restore()
                            }
                            c.restore()
                        }
                        is SlideElem.Table -> {
                            val r = el.rect
                            val nCols = max(1, el.colWeights.size)
                            val wSum = el.colWeights.sum().takeIf { it > 0f } ?: nCols.toFloat()
                            val colW = FloatArray(nCols) { i -> r.w * (el.colWeights[i] / wSum) }
                            val pad = 5f
                            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f; color = 0xFF1F2430.toInt() }
                            var cy = r.y
                            for (row in el.rows) {
                                var colCursor = 0
                                var rowH = 22f
                                val built = ArrayList<Triple<Int, Float, StaticLayout>>()
                                for (cell in row) {
                                    if (colCursor >= nCols) break
                                    val span = cell.span.coerceIn(1, nCols - colCursor)
                                    var cw = 0f
                                    for (k in 0 until span) cw += colW[colCursor + k]
                                    val l = StaticLayout.Builder.obtain(cell.text, 0, cell.text.length, TextPaint(tp), (cw - pad * 2f).coerceAtLeast(16f).toInt())
                                        .setAlignment(cell.align)
                                        .build()
                                    rowH = max(rowH, l.height + pad * 2f)
                                    built.add(Triple(colCursor, cw, l))
                                    colCursor += span
                                }
                                var cellIdx = 0
                                for ((colStart, cw, l) in built) {
                                    var cx = r.x
                                    for (k in 0 until colStart) cx += colW[k]
                                    val cell = row[cellIdx++]
                                    cell.bgColor?.let { bg ->
                                        fillPaint.color = bg
                                        c.drawRect(cx, cy, cx + cw, cy + rowH, fillPaint)
                                    }
                                    strokePaint.color = 0xFFCBD5E1.toInt(); strokePaint.strokeWidth = 0.7f
                                    c.drawRect(cx, cy, cx + cw, cy + rowH, strokePaint)
                                    c.save(); c.translate(cx + pad, cy + pad); l.draw(c); c.restore()
                                }
                                cy += rowH
                            }
                        }
                    }
                }
                c.restore()
                doc.finishPage(page)
            }
            outFile.parentFile?.mkdirs()
            FileOutputStream(outFile).use { doc.writeTo(it) }
        } finally {
            doc.close()
        }
    }

    private fun defaultTextColorForBg(bg: Int): Int {
        val lum = 0.299 * Color.red(bg) + 0.587 * Color.green(bg) + 0.114 * Color.blue(bg)
        return if (lum < 120) Color.WHITE else 0xFF1F2430.toInt()
    }

    private fun parsePptTheme(entries: ZipArchive): Map<String, Int> {
        val map = HashMap<String, Int>()
        // Default Office theme fallbacks
        map["dk1"] = 0xFF1F2430.toInt(); map["tx1"] = 0xFF1F2430.toInt()
        map["lt1"] = 0xFFFFFFFF.toInt(); map["bg1"] = 0xFFFFFFFF.toInt()
        map["dk2"] = 0xFF334155.toInt(); map["tx2"] = 0xFF334155.toInt()
        map["lt2"] = 0xFFF1F5F9.toInt(); map["bg2"] = 0xFFF1F5F9.toInt()
        map["accent1"] = 0xFF3B66F5.toInt(); map["accent2"] = 0xFFE0563B.toInt()
        map["accent3"] = 0xFF10B981.toInt(); map["accent4"] = 0xFFF59E0B.toInt()
        map["accent5"] = 0xFF8B5CF6.toInt(); map["accent6"] = 0xFF0EA5E9.toInt()

        val themeKey = entries.keys.firstOrNull { it.startsWith("ppt/theme/") && it.endsWith(".xml") } ?: return map
        val bytes = entries[themeKey] ?: return map
        val xp = newParser(bytes)
        var inScheme = false
        var curSlot: String? = null
        while (xp.eventType != XmlPullParser.END_DOCUMENT) {
            when (xp.eventType) {
                XmlPullParser.START_TAG -> when {
                    xp.name == "clrScheme" -> inScheme = true
                    inScheme && curSlot == null -> curSlot = xp.name
                    inScheme && curSlot != null && (xp.name == "srgbClr" || xp.name == "sysClr") -> {
                        val hex = attrByLocalName(xp, "val")?.takeIf { xp.name == "srgbClr" }
                            ?: attrByLocalName(xp, "lastClr")
                        parseHexColor(hex)?.let { c ->
                            map[curSlot!!] = c
                            if (curSlot == "dk1") map["tx1"] = c
                            if (curSlot == "lt1") map["bg1"] = c
                            if (curSlot == "dk2") map["tx2"] = c
                            if (curSlot == "lt2") map["bg2"] = c
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (xp.name == "clrScheme") inScheme = false
                    else if (xp.name == curSlot) curSlot = null
                }
            }
            xp.next()
        }
        return map
    }

    private class LayoutInfo(val bgColor: Int?, val phRects: Map<String, PptRect>)

    private fun parseSlideLayout(bytes: ByteArray, theme: Map<String, Int>): LayoutInfo {
        var bg: Int? = null
        val phRects = HashMap<String, PptRect>()
        val xp = newParser(bytes)
        var inBg = false
        var curPhKey: String? = null
        var x = 0f; var y = 0f; var w = 0f; var h = 0f; var inSp = false
        while (xp.eventType != XmlPullParser.END_DOCUMENT) {
            when (xp.eventType) {
                XmlPullParser.START_TAG -> when (xp.name) {
                    "bg" -> inBg = true
                    "srgbClr" -> if (inBg && bg == null) bg = parseHexColor(attrByLocalName(xp, "val"))
                    "schemeClr" -> if (inBg && bg == null) bg = theme[attrByLocalName(xp, "val")]
                    "sp" -> { inSp = true; curPhKey = null; x = 0f; y = 0f; w = 0f; h = 0f }
                    "ph" -> if (inSp) {
                        val type = attrByLocalName(xp, "type") ?: ""
                        val idx = attrByLocalName(xp, "idx") ?: ""
                        curPhKey = "$type:$idx"
                    }
                    "off" -> if (inSp) {
                        x = (attrByLocalName(xp, "x")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        y = (attrByLocalName(xp, "y")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                    }
                    "ext" -> if (inSp) {
                        w = (attrByLocalName(xp, "cx")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        h = (attrByLocalName(xp, "cy")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                    }
                }
                XmlPullParser.END_TAG -> when (xp.name) {
                    "bg" -> inBg = false
                    "sp" -> {
                        if (curPhKey != null && w > 5f && h > 5f) phRects[curPhKey!!] = PptRect(x, y, w, h)
                        inSp = false
                    }
                }
            }
            xp.next()
        }
        return LayoutInfo(bg, phRects)
    }

    private class ParsedSlide(val bgColor: Int?, val bgImagePath: String?, val elements: List<SlideElem>)

    private fun parseSlide(
        bytes: ByteArray,
        rels: Map<String, String>,
        theme: Map<String, Int>,
        layout: LayoutInfo?,
        slideW: Float,
        slideH: Float,
    ): ParsedSlide {
        var bgColor: Int? = null
        var bgImg: String? = null
        val elems = ArrayList<SlideElem>()
        val xp = newParser(bytes)
        var inBg = false

        while (xp.eventType != XmlPullParser.END_DOCUMENT) {
            when (xp.eventType) {
                XmlPullParser.START_TAG -> when (xp.name) {
                    "bg" -> inBg = true
                    "srgbClr" -> if (inBg && bgColor == null) bgColor = parseHexColor(attrByLocalName(xp, "val"))
                    "schemeClr" -> if (inBg && bgColor == null) bgColor = theme[attrByLocalName(xp, "val")]
                    "blip" -> if (inBg) {
                        val rId = attrByLocalName(xp, "embed")
                        val t = rId?.let { rels[it] }
                        if (t != null) bgImg = resolvePath("ppt/slides", t)
                    }
                    "spTree" -> parseSpTreeChildren(xp, rels, theme, layout, slideW, slideH, 0f, 0f, 1f, 1f, elems)
                }
                XmlPullParser.END_TAG -> if (xp.name == "bg") inBg = false
            }
            xp.next()
        }
        return ParsedSlide(bgColor, bgImg, elems)
    }

    private fun parseSpTreeChildren(
        xp: XmlPullParser,
        rels: Map<String, String>,
        theme: Map<String, Int>,
        layout: LayoutInfo?,
        slideW: Float,
        slideH: Float,
        offX: Float,
        offY: Float,
        scaleX: Float,
        scaleY: Float,
        out: MutableList<SlideElem>,
    ) {
        val parentTag = xp.name
        val parentDepth = xp.depth
        xp.next()
        while (!(xp.eventType == XmlPullParser.END_TAG && xp.name == parentTag && xp.depth == parentDepth) &&
            xp.eventType != XmlPullParser.END_DOCUMENT
        ) {
            if (xp.eventType == XmlPullParser.START_TAG) {
                when (xp.name) {
                    "sp", "cxnSp" -> parsePptShape(xp, theme, layout, slideW, slideH, offX, offY, scaleX, scaleY)?.let { out.add(it) }
                    "pic" -> parsePptPic(xp, rels, offX, offY, scaleX, scaleY)?.let { out.add(it) }
                    "graphicFrame" -> parsePptGraphicFrame(xp, theme, offX, offY, scaleX, scaleY)?.let { out.add(it) }
                    "grpSp" -> parsePptGroup(xp, rels, theme, layout, slideW, slideH, offX, offY, scaleX, scaleY, out)
                }
            }
            xp.next()
        }
    }

    private fun parsePptGroup(
        xp: XmlPullParser,
        rels: Map<String, String>,
        theme: Map<String, Int>,
        layout: LayoutInfo?,
        slideW: Float,
        slideH: Float,
        pOffX: Float,
        pOffY: Float,
        pScaleX: Float,
        pScaleY: Float,
        out: MutableList<SlideElem>,
    ) {
        val depth = xp.depth
        var gx = 0f; var gy = 0f; var gw = 0f; var gh = 0f
        var cx = 0f; var cy = 0f; var cw = 0f; var ch = 0f
        var inGrpSpPr = false
        xp.next()
        while (!(xp.eventType == XmlPullParser.END_TAG && xp.name == "grpSp" && xp.depth == depth) &&
            xp.eventType != XmlPullParser.END_DOCUMENT
        ) {
            when (xp.eventType) {
                XmlPullParser.START_TAG -> when (xp.name) {
                    "grpSpPr" -> inGrpSpPr = true
                    "off" -> if (inGrpSpPr) {
                        gx = (attrByLocalName(xp, "x")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        gy = (attrByLocalName(xp, "y")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                    }
                    "ext" -> if (inGrpSpPr) {
                        gw = (attrByLocalName(xp, "cx")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        gh = (attrByLocalName(xp, "cy")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                    }
                    "chOff" -> if (inGrpSpPr) {
                        cx = (attrByLocalName(xp, "x")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        cy = (attrByLocalName(xp, "y")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                    }
                    "chExt" -> if (inGrpSpPr) {
                        cw = (attrByLocalName(xp, "cx")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        ch = (attrByLocalName(xp, "cy")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                    }
                    "sp", "cxnSp", "pic", "graphicFrame", "grpSp" -> {
                        val sx = if (cw > 1f && gw > 1f) pScaleX * (gw / cw) else pScaleX
                        val sy = if (ch > 1f && gh > 1f) pScaleY * (gh / ch) else pScaleY
                        val nx = pOffX + gx * pScaleX - cx * sx
                        val ny = pOffY + gy * pScaleY - cy * sy
                        when (xp.name) {
                            "sp", "cxnSp" -> parsePptShape(xp, theme, layout, slideW, slideH, nx, ny, sx, sy)?.let { out.add(it) }
                            "pic" -> parsePptPic(xp, rels, nx, ny, sx, sy)?.let { out.add(it) }
                            "graphicFrame" -> parsePptGraphicFrame(xp, theme, nx, ny, sx, sy)?.let { out.add(it) }
                            "grpSp" -> parsePptGroup(xp, rels, theme, layout, slideW, slideH, nx, ny, sx, sy, out)
                        }
                    }
                }
                XmlPullParser.END_TAG -> if (xp.name == "grpSpPr") inGrpSpPr = false
            }
            xp.next()
        }
    }

    private fun parsePptShape(
        xp: XmlPullParser,
        theme: Map<String, Int>,
        layout: LayoutInfo?,
        slideW: Float,
        slideH: Float,
        offX: Float,
        offY: Float,
        scaleX: Float,
        scaleY: Float,
    ): SlideElem.Shape? {
        val tag = xp.name
        val startDepth = xp.depth
        var phType = ""; var phIdx = ""
        var x = Float.NaN; var y = Float.NaN; var w = 0f; var h = 0f; var rot = 0f
        var geom = "rect"
        var fill: Int? = null; var noFill = false
        var strokeColor: Int? = null; var strokeWidth = 1f; var noLine = false
        var vAnchor = "t"
        var align = Layout.Alignment.ALIGN_NORMAL

        var inSpPr = false; var inLn = false; var inSolidFill = false; var inTxBody = false
        var inRPr = false; var inPPr = false; var skipClrDepth = -1

        val ssb = SpannableStringBuilder()
        var paraCount = 0
        var paraBullet = false
        var paraBulletNone = false
        var paraLvl = 0
        var runBold = false; var runItalic = false; var runUnder = false
        var runSizePt: Float? = null; var runColor: Int? = null
        var hasTextInPara = false

        xp.next()
        while (!(xp.eventType == XmlPullParser.END_TAG && xp.name == tag && xp.depth == startDepth) &&
            xp.eventType != XmlPullParser.END_DOCUMENT
        ) {
            if (skipClrDepth >= 0) {
                if (xp.eventType == XmlPullParser.END_TAG && xp.depth == skipClrDepth) skipClrDepth = -1
                xp.next()
                continue
            }
            when (xp.eventType) {
                XmlPullParser.START_TAG -> when (xp.name) {
                    "highlight", "effectLst" -> if (inRPr || inSpPr) skipClrDepth = xp.depth
                    "ph" -> {
                        phType = attrByLocalName(xp, "type") ?: ""
                        phIdx = attrByLocalName(xp, "idx") ?: ""
                    }
                    "spPr" -> inSpPr = true
                    "xfrm" -> if (inSpPr) {
                        rot = (attrByLocalName(xp, "rot")?.toFloatOrNull() ?: 0f) / 60000f
                    }
                    "off" -> if (inSpPr) {
                        x = (attrByLocalName(xp, "x")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        y = (attrByLocalName(xp, "y")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                    }
                    "ext" -> if (inSpPr) {
                        w = (attrByLocalName(xp, "cx")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        h = (attrByLocalName(xp, "cy")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                    }
                    "prstGeom" -> if (inSpPr) geom = attrByLocalName(xp, "prst") ?: "rect"
                    "ln" -> if (inSpPr) {
                        inLn = true
                        attrByLocalName(xp, "w")?.toFloatOrNull()?.let { strokeWidth = it / EMU_PER_PT }
                    }
                    "noFill" -> {
                        if (inLn) noLine = true else if (inSpPr) noFill = true
                    }
                    "solidFill" -> inSolidFill = true
                    "srgbClr" -> {
                        val c = parseHexColor(attrByLocalName(xp, "val"))
                        if (c != null) {
                            when {
                                inRPr -> runColor = c
                                inLn && inSolidFill -> strokeColor = c
                                inSpPr && inSolidFill && !inLn -> fill = c
                            }
                        }
                    }
                    "schemeClr" -> {
                        val c = theme[attrByLocalName(xp, "val")]
                        if (c != null) {
                            when {
                                inRPr -> runColor = c
                                inLn && inSolidFill -> strokeColor = c
                                inSpPr && inSolidFill && !inLn -> fill = c
                            }
                        }
                    }
                    "txBody" -> inTxBody = true
                    "bodyPr" -> if (inTxBody) vAnchor = attrByLocalName(xp, "anchor") ?: "t"
                    "p" -> if (inTxBody) {
                        if (paraCount > 0) ssb.append("\n")
                        paraCount++
                        paraBullet = false; paraBulletNone = false; paraLvl = 0; hasTextInPara = false
                    }
                    "pPr" -> if (inTxBody) {
                        inPPr = true
                        paraLvl = (attrByLocalName(xp, "lvl")?.toIntOrNull() ?: 0).coerceIn(0, 8)
                        if (paraCount == 1) {
                            align = when (attrByLocalName(xp, "algn")) {
                                "ctr" -> Layout.Alignment.ALIGN_CENTER
                                "r" -> Layout.Alignment.ALIGN_OPPOSITE
                                else -> Layout.Alignment.ALIGN_NORMAL
                            }
                        }
                    }
                    "buChar", "buAutoNum" -> if (inPPr) { paraBullet = true; paraBulletNone = false }
                    "buNone" -> if (inPPr) { paraBullet = false; paraBulletNone = true }
                    "r" -> if (inTxBody) {
                        runBold = false; runItalic = false; runUnder = false
                        runSizePt = null; runColor = null
                    }
                    "rPr" -> if (inTxBody && !inPPr) {
                        inRPr = true
                        runBold = attrByLocalName(xp, "b") == "1"
                        runItalic = attrByLocalName(xp, "i") == "1"
                        val u = attrByLocalName(xp, "u")
                        runUnder = u != null && u != "none"
                        attrByLocalName(xp, "sz")?.toFloatOrNull()?.let { runSizePt = it / 100f }
                    }
                    "t" -> if (inTxBody) {
                        val txt = xp.nextText()
                        if (txt.isNotEmpty()) {
                            if (!hasTextInPara && (paraBullet || (phType == "body" && !paraBulletNone))) {
                                ssb.append("  ".repeat(paraLvl.coerceIn(0, 8)) + "• ")
                            }
                            hasTextInPara = true
                            val s = ssb.length
                            ssb.append(txt)
                            val e = ssb.length
                            val mask = (if (runBold) Typeface.BOLD else 0) or (if (runItalic) Typeface.ITALIC else 0)
                            if (mask != 0) ssb.setSpan(StyleSpan(mask), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            if (runUnder) ssb.setSpan(UnderlineSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            runColor?.let { ssb.setSpan(ForegroundColorSpan(it), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
                            runSizePt?.let { pt ->
                                ssb.setSpan(AbsoluteSizeSpan(pt.roundToInt().coerceIn(8, 72), false), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            }
                        }
                    }
                    "br" -> if (inTxBody) ssb.append("\n")
                }
                XmlPullParser.END_TAG -> when (xp.name) {
                    "spPr" -> inSpPr = false
                    "ln" -> inLn = false
                    "solidFill" -> inSolidFill = false
                    "txBody" -> inTxBody = false
                    "rPr" -> inRPr = false
                    "pPr" -> inPPr = false
                }
            }
            xp.next()
        }

        // Resolve missing transform from layout placeholder or sensible slide defaults
        val isLine = geom == "line" || geom == "straightConnector1"
        var rect: PptRect? = if (!x.isNaN() && ((w > 1f && h > 1f) || (isLine && (w > 1f || h > 1f)))) {
            PptRect(offX + x * scaleX, offY + y * scaleY, w * scaleX, h * scaleY, rot)
        } else {
            layout?.phRects?.get("$phType:$phIdx")
                ?: layout?.phRects?.entries?.firstOrNull { it.key.startsWith("$phType:") && phType.isNotEmpty() }?.value
                ?: defaultPlaceholderRect(phType, slideW, slideH)
        }
        if (rect == null) return null

        val finalFill = if (noFill) null else fill
        val finalStroke = if (noLine) null else strokeColor
        if (finalFill == null && finalStroke == null && ssb.isBlank()) return null

        val basePt = when (phType) {
            "ctrTitle", "title" -> {
                if (ssb.isNotEmpty()) ssb.setSpan(StyleSpan(Typeface.BOLD), 0, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                32f
            }
            "subTitle" -> 20f
            "sldNum", "ftr", "dt" -> 11f
            else -> 16f
        }
        return SlideElem.Shape(rect, geom, finalFill, finalStroke, strokeWidth, ssb.takeIf { it.isNotBlank() }, basePt, align, vAnchor)
    }

    private fun defaultPlaceholderRect(phType: String, sw: Float, sh: Float): PptRect? = when (phType) {
        "ctrTitle" -> PptRect(sw * 0.08f, sh * 0.28f, sw * 0.84f, sh * 0.24f)
        "subTitle" -> PptRect(sw * 0.12f, sh * 0.54f, sw * 0.76f, sh * 0.22f)
        "title" -> PptRect(sw * 0.06f, sh * 0.05f, sw * 0.88f, sh * 0.14f)
        "body", "" -> PptRect(sw * 0.06f, sh * 0.22f, sw * 0.88f, sh * 0.70f)
        "sldNum" -> PptRect(sw * 0.86f, sh * 0.92f, sw * 0.1f, sh * 0.06f)
        else -> PptRect(sw * 0.06f, sh * 0.22f, sw * 0.88f, sh * 0.70f)
    }

    private fun parsePptPic(
        xp: XmlPullParser,
        rels: Map<String, String>,
        offX: Float,
        offY: Float,
        scaleX: Float,
        scaleY: Float,
    ): SlideElem.Picture? {
        val startDepth = xp.depth
        var rId: String? = null
        var x = 0f; var y = 0f; var w = 0f; var h = 0f; var rot = 0f
        var inSpPr = false

        xp.next()
        while (!(xp.eventType == XmlPullParser.END_TAG && xp.name == "pic" && xp.depth == startDepth) &&
            xp.eventType != XmlPullParser.END_DOCUMENT
        ) {
            when (xp.eventType) {
                XmlPullParser.START_TAG -> when (xp.name) {
                    "blip" -> rId = attrByLocalName(xp, "embed")
                    "spPr" -> inSpPr = true
                    "xfrm" -> if (inSpPr) rot = (attrByLocalName(xp, "rot")?.toFloatOrNull() ?: 0f) / 60000f
                    "off" -> if (inSpPr) {
                        x = (attrByLocalName(xp, "x")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        y = (attrByLocalName(xp, "y")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                    }
                    "ext" -> if (inSpPr) {
                        w = (attrByLocalName(xp, "cx")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        h = (attrByLocalName(xp, "cy")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                    }
                }
                XmlPullParser.END_TAG -> if (xp.name == "spPr") inSpPr = false
            }
            xp.next()
        }
        val target = rId?.let { rels[it] } ?: return null
        if (w <= 1f || h <= 1f) return null
        return SlideElem.Picture(PptRect(offX + x * scaleX, offY + y * scaleY, w * scaleX, h * scaleY, rot), resolvePath("ppt/slides", target))
    }

    private fun parsePptGraphicFrame(
        xp: XmlPullParser,
        theme: Map<String, Int>,
        offX: Float,
        offY: Float,
        scaleX: Float,
        scaleY: Float,
    ): SlideElem.Table? {
        val startDepth = xp.depth
        var x = 0f; var y = 0f; var w = 0f; var h = 0f
        var inXfrm = false
        val gridCols = ArrayList<Float>()
        val rows = ArrayList<List<TableCell>>()
        var curRow: ArrayList<TableCell>? = null
        var inTc = false; var inTcPr = false; var inTcLn = false; var inTcSolidFill = false
        var cellSpan = 1; var cellBg: Int? = null; var cellSb = SpannableStringBuilder()
        var skipMergedCell = false

        xp.next()
        while (!(xp.eventType == XmlPullParser.END_TAG && xp.name == "graphicFrame" && xp.depth == startDepth) &&
            xp.eventType != XmlPullParser.END_DOCUMENT
        ) {
            when (xp.eventType) {
                XmlPullParser.START_TAG -> when (xp.name) {
                    "xfrm" -> inXfrm = true
                    "off" -> if (inXfrm) {
                        x = (attrByLocalName(xp, "x")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        y = (attrByLocalName(xp, "y")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                    }
                    "ext" -> if (inXfrm) {
                        w = (attrByLocalName(xp, "cx")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        h = (attrByLocalName(xp, "cy")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                    }
                    "gridCol" -> gridCols.add(((attrByLocalName(xp, "w")?.toFloatOrNull() ?: 1270000f) / EMU_PER_PT).coerceAtLeast(10f))
                    "tr" -> curRow = ArrayList()
                    "tc" -> {
                        inTc = true; inTcPr = false; inTcLn = false; inTcSolidFill = false
                        cellBg = null; cellSb = SpannableStringBuilder()
                        cellSpan = attrByLocalName(xp, "gridSpan")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                        val hMerge = attrByLocalName(xp, "hMerge")
                        skipMergedCell = hMerge == "1" || hMerge.equals("true", true)
                    }
                    "tcPr" -> if (inTc) inTcPr = true
                    "lnL", "lnR", "lnT", "lnB", "lnTlToBr", "lnBlToTr" -> if (inTcPr) inTcLn = true
                    "solidFill" -> if (inTcPr && !inTcLn) inTcSolidFill = true
                    "srgbClr" -> if (inTcPr && !inTcLn && inTcSolidFill && cellBg == null) cellBg = parseHexColor(attrByLocalName(xp, "val"))
                    "schemeClr" -> if (inTcPr && !inTcLn && inTcSolidFill && cellBg == null) cellBg = theme[attrByLocalName(xp, "val")]
                    "t" -> if (inTc) {
                        val t = xp.nextText()
                        if (t.isNotEmpty()) cellSb.append(t)
                    }
                    "p" -> if (inTc && cellSb.isNotEmpty()) cellSb.append("\n")
                }
                XmlPullParser.END_TAG -> when (xp.name) {
                    "xfrm" -> inXfrm = false
                    "tcPr" -> { inTcPr = false; inTcLn = false; inTcSolidFill = false }
                    "lnL", "lnR", "lnT", "lnB", "lnTlToBr", "lnBlToTr" -> inTcLn = false
                    "solidFill" -> inTcSolidFill = false
                    "tc" -> {
                        if (!skipMergedCell) curRow?.add(TableCell(cellSb, cellSpan, cellBg))
                        inTc = false
                    }
                    "tr" -> { curRow?.takeIf { it.isNotEmpty() }?.let { rows.add(it) }; curRow = null }
                }
            }
            xp.next()
        }
        if (rows.isEmpty() || w <= 2f) return null
        val nCols = max(gridCols.size, rows.maxOf { r -> r.sumOf { it.span } })
        val weights = if (gridCols.size == nCols) gridCols.toFloatArray() else FloatArray(nCols) { 1f }
        return SlideElem.Table(PptRect(offX + x * scaleX, offY + y * scaleY, w * scaleX, h * scaleY), weights, rows)
    }

    private fun attrByLocalName(xp: XmlPullParser, localName: String): String? {
        for (i in 0 until xp.attributeCount) {
            if (xp.getAttributeName(i) == localName) return xp.getAttributeValue(i)
        }
        return null
    }
}
