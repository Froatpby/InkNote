package com.inknote.app.ui

import android.graphics.RectF
import com.inknote.app.data.Exporter
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.ink.PdfPages
import com.inknote.app.model.Notebook
import com.inknote.app.model.Page
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal class ExcerptRegions private constructor(
    private val indices: List<Int>,
    private val parts: List<Pair<Page, RectF>>,
) {
    val firstPageIndex get() = indices.first()
    val requiresPdf get() = parts.any { it.first.pdfIndex >= 0 }

    fun isCurrent(book: Notebook): Boolean = parts.all { (page, _) ->
        book.pages.any { it.id == page.id }
    }

    fun source(docId: String): JSONObject {
        fun ref(i: Int) = Knowledge.ref(docId, parts[i].first.id, parts[i].second).put("pageNumber",indices[i]+1)
        return ref(0).apply {
            if (parts.size > 1) put("parts", JSONArray().apply {
                for (i in parts.indices) put(ref(i))
            })
        }
    }

    fun render(dir: File, pdf: PdfPages?) = Exporter.renderCroppedRegions(parts, dir, pdf)
    fun renderToFile(dir: File, pdf: PdfPages?, outFile: File) =
        Exporter.renderCroppedRegionsToFile(parts, dir, pdf, outFile)

    companion object {
        fun capture(canvas: InkCanvasView, regions: List<Pair<Int, RectF>>): ExcerptRegions? {
            if (regions.isEmpty()) return null
            val parts = regions.map { (i, rect) ->
                val page = canvas.snapshotPage(i, rect) ?: return null
                page to RectF(rect)
            }
            return ExcerptRegions(regions.map { it.first }, parts)
        }
    }
}
