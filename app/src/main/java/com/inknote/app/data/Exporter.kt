package com.inknote.app.data

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import com.inknote.app.ink.PageRenderer
import com.inknote.app.ink.PdfPages
import com.inknote.app.ink.PdfTile
import com.inknote.app.model.Notebook
import com.inknote.app.model.Page
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object Exporter {
    internal fun parsePages(raw: String, count: Int): IntArray {
        val pages = linkedSetOf<Int>()
        for (part in raw.split(',', '，', '、')) {
            val ends = part.trim().split(Regex("[-～~—–至]")).map { it.trim().toInt() }
            require(ends.size in 1..2 && ends.first() in 1..count && ends.last() in ends.first()..count)
            for (i in ends.first()..ends.last()) pages.add(i - 1)
        }
        return pages.toIntArray()
    }

    fun writePng(bitmap: Bitmap, output: OutputStream) {
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw java.io.IOException("PNG 编码失败")
    }

    private fun renderPdfBackground(page: Page, pdf: PdfPages?, width: Int): Bitmap? {
        if (page.pdfIndex < 0) return null
        return pdf?.renderSoftware(page.pdfIndex, width) ?: throw java.io.IOException("无法读取第 ${page.pdfIndex + 1} 页 PDF 背景")
    }

    fun exportDir(ctx: Context): File {
        val dir = File(ctx.cacheDir, "export").apply { mkdirs() }
        pruneOldExports(dir)
        return dir
    }

    private fun pruneOldExports(dir: File) {
        try {
            val files = dir.listFiles()?.filter { it.isFile } ?: return
            val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
            for (f in files) {
                if (f.lastModified() < cutoff) f.delete()
            }
            val remaining = dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: return
            if (remaining.size > 20) {
                for (i in 20 until remaining.size) remaining[i].delete()
            }
        } catch (_: Exception) {}
    }

    fun safeFileName(name: String, ext: String): String {
        val clean = name.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_').ifEmpty { "note" }
        return "$clean.$ext"
    }

    fun infiniteContentBounds(page: Page): android.graphics.RectF {
        val b = PageRenderer.visibleContentBounds(page, cacheText = false)
        if (b.isEmpty) return android.graphics.RectF(0f, 0f, page.width, page.height)
        b.inset(-44f, -44f)
        if (b.width() < 400f) b.inset(-(400f - b.width()) / 2f, 0f)
        if (b.height() < 300f) b.inset(0f, -(300f - b.height()) / 2f)
        return b
    }

    fun renderPageBitmap(page: Page, dir: File?, pdf: PdfPages?, targetWidthPx: Int): Bitmap {
        val maxW = targetWidthPx.coerceIn(64, 4096)
        val maxH = 4096
        if (page.isInfinite) {
            val box = infiniteContentBounds(page)
            val bwSrc = box.width().coerceAtLeast(1f)
            val bhSrc = box.height().coerceAtLeast(1f)
            val scale = min(maxW / bwSrc, maxH / bhSrc)
            val w = max(64, (bwSrc * scale).roundToInt()).coerceAtMost(maxW)
            val h = max(64, (bhSrc * scale).roundToInt()).coerceAtMost(maxH)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.save()
            canvas.scale(scale, scale)
            canvas.translate(-box.left, -box.top)
            PageRenderer.drawInfiniteRegion(canvas, page, box, dir, forExport = true)
            canvas.restore()
            return bmp
        }
        val pwSrc = page.width.coerceAtLeast(1f)
        val phSrc = page.height.coerceAtLeast(1f)
        val scale = min(maxW / pwSrc, maxH / phSrc)
        val w = max(64, (pwSrc * scale).roundToInt()).coerceAtMost(maxW)
        val h = max(64, (phSrc * scale).roundToInt()).coerceAtMost(maxH)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val pdfBmp = renderPdfBackground(page, pdf, w)
        try {
            canvas.save()
            canvas.scale(scale, scale)
            PageRenderer.drawPage(canvas, page, pdfBmp, dir, forExport = true)
            canvas.restore()
        } finally {
            pdfBmp?.recycle()
        }
        return bmp
    }

    fun renderCroppedRegionToFile(
        page: Page,
        region: android.graphics.RectF,
        dir: File?,
        pdf: PdfPages?,
        outFile: File,
    ): Pair<Int, Int>? = renderCroppedRegionsToFile(listOf(page to region), dir, pdf, outFile)

    internal fun renderCroppedRegionsToFile(
        parts: List<Pair<Page, RectF>>, dir: File?, pdf: PdfPages?, outFile: File,
    ): Pair<Int, Int>? {
        val bmp = renderCroppedRegions(parts, dir, pdf) ?: return null
        try {
            outFile.parentFile?.mkdirs()
            FileOutputStream(outFile).buffered().use { writePng(bmp, it) }
            return bmp.width to bmp.height
        } finally {
            bmp.recycle()
        }
    }

    internal fun renderCroppedRegion(
        page: Page, region: android.graphics.RectF, dir: File?, pdf: PdfPages?,
        thumbnail: Boolean = false,
    ): Bitmap? = renderCroppedRegions(listOf(page to region), dir, pdf, thumbnail)

    internal fun renderCroppedRegions(
        parts: List<Pair<Page, RectF>>, dir: File?, pdf: PdfPages?, thumbnail: Boolean = false,
    ): Bitmap? {
        if (parts.isEmpty()) return null
        var rw = 0f
        var rh = 0f
        for ((_, rect) in parts) {
            if (rect.width() < 4f || rect.height() < 4f) return null
            rw = max(rw, rect.width())
            rh += rect.height()
        }
        if (!rw.isFinite() || !rh.isFinite()) return null
        val maxScale = min(2000f / rw, 2200f / rh)
        var scale = min(3.0f, maxScale)
        if (rw * scale < 160f) scale = min(160f / rw, maxScale)
        if (thumbnail) scale *= 0.5f
        val outW = (rw * scale).roundToInt().coerceIn(16, 2000)
        val outH = (rh * scale).roundToInt().coerceIn(16, 2200)
        if (outH < parts.size) return null
        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(bmp)
            var top = 0
            for ((i, part) in parts.withIndex()) {
                val (page, region) = part
                val remaining = parts.lastIndex - i
                val height = if (remaining == 0) outH - top
                    else (region.height() * scale).roundToInt().coerceIn(1, outH - top - remaining)
                val width = if (parts.size == 1) outW else (region.width() * scale).roundToInt().coerceIn(1, outW)
                c.save()
                c.translate(0f, top.toFloat())
                c.clipRect(0, 0, outW, height)
                c.drawColor(page.bgColor)
                c.clipRect(0, 0, width, height)
                drawCrop(c, page, region, dir, pdf, scale, width, height)
                c.restore()
                top += height
            }
            return bmp
        } catch (failure: Throwable) {
            bmp.recycle()
            throw failure
        }
    }

    private fun drawCrop(
        c: Canvas, page: Page, region: RectF, dir: File?, pdf: PdfPages?, scale: Float, outW: Int, outH: Int,
    ) {
        val tile = if (!page.isInfinite && page.pdfIndex >= 0) {
            val paper = RectF(page.marginLeft, page.marginTop, page.width - page.marginRight, page.height - page.marginBottom)
            val clip = RectF(region)
            if (clip.intersect(paper)) PdfTile(clip, paper, (clip.height()*scale).roundToInt().coerceIn(1,outH))
            else null
        } else null
        val pdfBmp = tile?.let {
            val width = (it.area.width()*scale).roundToInt().coerceIn(1,outW)
            pdf?.renderSoftware(page.pdfIndex, width, it)
                ?: throw java.io.IOException("无法读取第 ${page.pdfIndex + 1} 页 PDF 背景")
        }
        try {
            c.scale(scale, scale)
            c.translate(-region.left, -region.top)
            if (page.isInfinite) {
                PageRenderer.drawInfiniteRegion(c, page, region, dir, forExport = true)
            } else {
                PageRenderer.drawBackground(c, page, pdfBmp, pdfArea = tile?.area)
                PageRenderer.drawInfiniteItems(c, page, region, dir, null, forExport = true)
            }
        } finally {
            pdfBmp?.recycle()
        }
    }

    internal fun renderCover(firstPage: Page, dir: File, pdfFile: File?): Bitmap {
        val localPdf = if (firstPage.pdfIndex >= 0 && pdfFile != null && pdfFile.exists()) {
            try { PdfPages(pdfFile) } catch (_: Exception) { null }
        } else null
        return try {
            renderPageBitmap(firstPage, dir, localPdf, 420)
        } finally {
            localPdf?.close()
        }
    }

    fun saveCover(nbId: String, firstPage: Page, dir: File, pdfFile: File? = null) {
        try {
            val bmp = renderCover(firstPage, dir, pdfFile)
            val pngBytes = try {
                java.io.ByteArrayOutputStream(32 * 1024).also {
                    writePng(bmp, it)
                }.toByteArray()
            } finally {
                bmp.recycle()
            }
            Repo.writeCoverIfPresent(nbId, pngBytes)
        } catch (e: Exception) {
            android.util.Log.w("InkNote", "无法更新笔记封面：$nbId", e)
        }
    }

    fun exportPdf(pages: List<Page>, dir: File?, source: File?, out: OutputStream) {
        if (pages.isEmpty()) throw IllegalStateException("文档没有任何页面")
        if (pages.any { it.pdfIndex >= 0 }) {
            PdfExport.write(pages, dir, source ?: throw java.io.IOException("找不到 PDF 原文件"), out)
            return
        }
        val doc = PdfDocument()
        try {
            pages.forEachIndexed { idx, page ->
                if (page.isInfinite) {
                    val box = infiniteContentBounds(page)
                    val bw = box.width().coerceAtLeast(1f)
                    val bh = box.height().coerceAtLeast(1f)
                    val sc = min(1f, min(4000f / bw, 4000f / bh))
                    val pw = ceil(bw * sc).toInt().coerceIn(200, 4000)
                    val ph = ceil(bh * sc).toInt().coerceIn(200, 4000)
                    val info = PdfDocument.PageInfo.Builder(pw, ph, idx + 1).create()
                    val pdfPage = doc.startPage(info)
                    val c = pdfPage.canvas
                    c.save()
                    c.scale(sc, sc)
                    c.translate(-box.left, -box.top)
                    PageRenderer.drawInfiniteRegion(c, page, box, dir, forExport = true)
                    c.restore()
                    doc.finishPage(pdfPage)
                    return@forEachIndexed
                }
                val pw = ceil(page.width).toInt().coerceAtLeast(100)
                val ph = ceil(page.height).toInt().coerceAtLeast(100)
                val info = PdfDocument.PageInfo.Builder(pw, ph, idx + 1).create()
                val pdfPage = doc.startPage(info)
                try {
                    PageRenderer.drawPage(pdfPage.canvas, page, null, dir, forExport = true)
                } finally {
                    doc.finishPage(pdfPage)
                }
            }
            doc.writeTo(out)
        } finally {
            doc.close()
        }
    }

    fun exportPdfToFile(ctx: Context, title: String, pages: List<Page>, dir: File?, source: File?): File {
        val file = File(exportDir(ctx), safeFileName(title, "pdf"))
        FileOutputStream(file).use { exportPdf(pages, dir, source, it) }
        return file
    }

    fun exportPngToFile(ctx: Context, title: String, page: Page, dir: File?, pdf: PdfPages?): File {
        val file = File(exportDir(ctx), safeFileName(title, "png"))
        val bmp = renderPageBitmap(page, dir, pdf, 1800)
        try {
            FileOutputStream(file).use { writePng(bmp, it) }
        } finally {
            bmp.recycle()
        }
        return file
    }

    fun exportNotebookPdfById(ctx: Context, nbId: String): File? {
        val nb = Repo.loadNotebook(nbId) ?: return null
        val dir = Repo.notebookDir(nbId)
        val pdfFile = nb.pdfFile?.let { File(dir, it) }?.takeIf { it.exists() }
        return exportPdfToFile(ctx, nb.title, nb.pages, dir, pdfFile)
    }

    fun exportMarkdownToPdf(rendered: CharSequence, outFile: File, density: Float = 1f) {
        val d = density.coerceIn(0.5f, 5f)
        val pw = Page.A4_W.toInt()
        val ph = Page.A4_H.toInt()
        val marginX = 48
        val marginY = 52
        val contentW = ((pw - marginX * 2) * d).roundToInt()
        val contentH = ((ph - marginY * 2) * d).roundToInt()

        val tp = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 12.5f * d
            color = 0xFF1F2430.toInt()
        }
        val layout = StaticLayout.Builder.obtain(rendered, 0, rendered.length, tp, contentW)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(2f * d, 1.35f)
            .build()

        val doc = PdfDocument()
        try {
            var line = 0
            var pageNum = 1
            while (line < layout.lineCount) {
                val startTop = layout.getLineTop(line)
                var endLine = line
                while (endLine < layout.lineCount) {
                    val bot = layout.getLineBottom(endLine) - startTop
                    if (bot > contentH && endLine > line) break
                    endLine++
                }
                val clipH = min(contentH, layout.getLineBottom(endLine - 1) - startTop)
                val info = PdfDocument.PageInfo.Builder(pw, ph, pageNum++).create()
                val page = doc.startPage(info)
                val c = page.canvas
                c.drawColor(Color.WHITE)
                c.save()
                c.translate(marginX.toFloat(), marginY.toFloat())
                c.scale(1f / d, 1f / d)
                c.clipRect(0, 0, contentW, clipH)
                c.translate(0f, -startTop.toFloat())
                layout.draw(c)
                c.restore()
                doc.finishPage(page)
                line = endLine
            }
            outFile.parentFile?.mkdirs()
            FileOutputStream(outFile).use { doc.writeTo(it) }
        } finally {
            doc.close()
        }
    }

    fun shareFile(ctx: Context, file: File, mime: String, chooserTitle: String = "分享笔记") {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(intent, chooserTitle))
    }
}
