package com.inknote.app.data

import android.graphics.pdf.PdfDocument
import com.inknote.app.App
import com.inknote.app.ink.PageRenderer
import com.inknote.app.model.Page
import com.tom_roush.pdfbox.cos.*
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.LayerUtility
import com.tom_roush.pdfbox.pdmodel.*
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream.AppendMode
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.*
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.*
import com.tom_roush.pdfbox.util.Matrix
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import kotlin.math.ceil

internal object PdfExport {
    private fun memory() = MemoryUsageSetting.setupMixed(16L shl 20).setTempDir(App.instance.cacheDir)

    fun write(pages: List<Page>, dir: File?, source: File, out: OutputStream) {
        PDDocument.load(source, memory()).use { original ->
            require(pages.all { it.pdfIndex < original.numberOfPages }) { "PDF 原文件缺少对应页面" }
            val unchangedOrder = pages.size == original.numberOfPages &&
                pages.indices.all { pages[it].pdfIndex == it }
            if (unchangedOrder) {
                original.pages.forEachIndexed { i, pdf -> annotate(original, pdf, pages[i], dir) }
                original.save(out)
            } else {
                PDDocument(memory()).use { result ->
                    result.version = original.version
                    selectPages(original, result, pages)
                    result.pages.forEachIndexed { i, pdf -> annotate(result, pdf, pages[i], dir) }
                    result.save(out)
                }
            }
        }
    }

    private fun selectPages(original: PDDocument, result: PDDocument, pages: List<Page>) {
        val source = original.pages.toList()
        val targets = mutableMapOf<COSDictionary, PDPage>()
        val pairs = mutableListOf<Pair<PDPage, PDPage>>()
        for (page in pages) {
            if (page.pdfIndex < 0) {
                result.addPage(PDPage(PDRectangle(page.width, page.height)))
                continue
            }
            val from = source[page.pdfIndex]
            val copy = PDPage(from.mediaBox)
            copy.cropBox = from.cropBox
            copy.rotation = from.rotation
            copy.resources = from.resources
            for (key in listOf(COSName.CONTENTS, COSName.GROUP, COSName.USER_UNIT)) {
                from.cosObject.getItem(key)?.let { copy.cosObject.setItem(key, it) }
            }
            result.addPage(copy)
            targets.putIfAbsent(from.cosObject, copy)
            pairs.add(from to copy)
        }

        fun remap(dest: PDDestination?): PDDestination? {
            val d = when (dest) {
                is PDNamedDestination -> original.documentCatalog.findNamedDestinationPage(dest)
                is PDPageDestination -> dest
                else -> null
            } ?: return null
            val old = d.page ?: source.getOrNull(d.pageNumber) ?: return null
            val target = targets[old.cosObject] ?: return null
            val array = COSArray().apply { addAll(d.cosObject); set(0, target) }
            return PDDestination.create(array)
        }

        for ((from, to) in pairs) {
            for (annotation in from.annotations) {
                val dict = COSDictionary(annotation.cosObject)
                for (key in listOf("P", "Parent", "Popup", "IRT", "AA", "A", "Dest")) dict.removeItem(COSName.getPDFName(key))
                if (annotation is PDAnnotationLink) {
                    val link = PDAnnotationLink(dict)
                    val action = annotation.action
                    if (action is PDActionURI) {
                        link.action = PDActionURI().apply { uri = action.uri }
                    } else {
                        link.destination = runCatching {
                            remap(annotation.destination ?: (action as? PDActionGoTo)?.destination)
                        }.getOrNull() ?: continue
                    }
                    to.annotations.add(link)
                } else if (annotation.subtype !in setOf("Widget", "Popup", "FileAttachment")) {
                    to.annotations.add(PDAnnotation.createAnnotation(dict))
                }
            }
        }
        val root = original.documentCatalog.documentOutline ?: return
        val seen = hashSetOf<COSDictionary>()
        fun copyChildren(parent: PDOutlineNode, into: PDOutlineNode, depth: Int) {
            if (depth > 64) return
            for (item in parent.children()) {
                if (!seen.add(item.cosObject)) break
                val next = PDOutlineItem()
                next.title = item.title
                val dest = runCatching {
                    remap(item.destination ?: (item.action as? PDActionGoTo)?.destination)
                }.getOrNull()
                if (dest != null) next.destination = dest
                copyChildren(item, next, depth + 1)
                if (dest != null || next.hasChildren()) {
                    into.addLast(next)
                    if (item.isNodeOpen) next.openNode()
                }
            }
        }
        val outline = PDDocumentOutline()
        copyChildren(root, outline, 0)
        if (outline.hasChildren()) result.documentCatalog.documentOutline = outline
    }

    internal fun place(pdf: PDPage, page: Page): Matrix {
        if (page.pdfIndex < 0) return Matrix()
        val crop = pdf.cropBox
        val turns = pdf.rotation / 90
        val sideways = turns % 2 != 0
        val sx = crop.width / (if (sideways) page.contentHeight else page.contentWidth)
        val sy = crop.height / (if (sideways) page.contentWidth else page.contentHeight)
        val edges = floatArrayOf(page.marginLeft, page.marginTop, page.marginRight, page.marginBottom)
        val x = crop.lowerLeftX - edges[turns] * sx
        val y = crop.lowerLeftY - edges[(turns + 3) % 4] * sy
        val w = crop.width + (edges[turns] + edges[(turns + 2) % 4]) * sx
        val h = crop.height + (edges[(turns + 1) % 4] + edges[(turns + 3) % 4]) * sy
        if (page.hasMargins) {
            val expanded = PDRectangle(x, y, w, h)
            pdf.mediaBox = expanded
            pdf.cropBox = expanded
        }
        return when (turns) {
            1 -> Matrix(0f, sy, -sx, 0f, x + w, y)
            2 -> Matrix(-sx, 0f, 0f, -sy, x + w, y + h)
            3 -> Matrix(0f, -sy, sx, 0f, x, y + h)
            else -> Matrix(sx, 0f, 0f, sy, x, y)
        }
    }

    private fun annotate(doc: PDDocument, pdf: PDPage, page: Page, dir: File?) {
        if (page.pdfIndex >= 0 && !page.hasMargins && page.visibleItems().isEmpty()) return
        val matrix = place(pdf, page)
        val contents = pdf.cosObject.getDictionaryObject(COSName.CONTENTS)
        if (contents is COSArray) pdf.cosObject.setItem(COSName.CONTENTS, COSArray().apply { addAll(contents) })
        val resources = pdf.resources?.let { COSDictionary(it.cosObject) } ?: COSDictionary()
        resources.getCOSDictionary(COSName.XOBJECT)?.let { resources.setItem(COSName.XOBJECT, COSDictionary(it)) }
        pdf.resources = PDResources(resources)
        PDDocument.load(overlay(page, dir)).use { layer ->
            val form = LayerUtility(doc).importPageAsForm(layer, 0)
            PDPageContentStream(doc, pdf, AppendMode.APPEND, true, true).use {
                it.transform(matrix)
                it.drawForm(form)
            }
        }
    }

    private fun overlay(page: Page, dir: File?): ByteArray {
        val doc = PdfDocument()
        try {
            val width = ceil(page.width).toInt()
            val height = ceil(page.height).toInt()
            val sheet = doc.startPage(PdfDocument.PageInfo.Builder(width, height, 1).create())
            try {
                val c = sheet.canvas
                c.translate(0f, height - page.height)
                if (page.pdfIndex < 0) {
                    PageRenderer.drawPage(c, page, null, dir, forExport = true)
                } else {
                    if (page.hasMargins) {
                        c.save()
                        c.clipOutRect(page.marginLeft, page.marginTop,
                            page.width - page.marginRight, page.height - page.marginBottom)
                        PageRenderer.drawBackground(c, page, null)
                        c.restore()
                    }
                    PageRenderer.drawItems(c, page.visibleItems(), dir, forExport = true,
                        darkPaper = PageRenderer.isDark(page.bgColor))
                }
            } finally {
                doc.finishPage(sheet)
            }
            return ByteArrayOutputStream().also { doc.writeTo(it) }.toByteArray()
        } finally {
            doc.close()
        }
    }
}
