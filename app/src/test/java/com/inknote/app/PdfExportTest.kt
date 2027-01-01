package com.inknote.app

import com.inknote.app.data.Exporter
import com.inknote.app.data.PdfExport
import com.inknote.app.model.Page
import com.tom_roush.pdfbox.pdmodel.*
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], application=App::class)
class PdfExportTest {
    private fun fixture(): File {
        val file = File.createTempFile("chapters", ".pdf", App.instance.cacheDir)
        PDDocument().use { doc ->
            val outline = PDDocumentOutline()
            doc.documentCatalog.documentOutline = outline
            for (title in listOf("Alpha", "Beta", "Gamma")) {
                val page = PDPage()
                doc.addPage(page)
                outline.addLast(PDOutlineItem().apply { this.title = title; setDestination(page) })
                PDPageContentStream(doc, page).use {
                    it.beginText()
                    it.setFont(PDType1Font.HELVETICA, 12f)
                    it.newLineAtOffset(40f, 200f)
                    it.showText(title)
                    it.endText()
                }
            }
            val first = doc.getPage(0)
            for (index in 1..2) first.annotations.add(PDAnnotationLink().apply {
                rectangle = PDRectangle(40f, index * 30f, 100f, 20f)
                action = PDActionGoTo().apply {
                    destination = PDPageFitDestination().apply { page = doc.getPage(index) }
                }
            })
            first.annotations.add(PDAnnotationLink().apply {
                rectangle = PDRectangle(40f, 90f, 100f, 20f)
                action = PDActionURI().apply { uri = "https://example.org/" }
            })
            doc.save(file)
        }
        return file
    }

    private fun export(file: File, vararg indices: Int): PDDocument {
        val bytes = ByteArrayOutputStream()
        Exporter.exportPdf(indices.map { Page(pdfIndex = it) }, file.parentFile, file, bytes)
        return PDDocument.load(bytes.toByteArray())
    }

    @Test fun wholeBookRetainsSearchableTextAndNavigationWithoutChangingSource() {
        val file = fixture()
        val before = file.readBytes()
        export(file, 0, 1, 2).use {
            assertEquals(listOf("Alpha","Beta","Gamma"), PDFTextStripper().getText(it).trim().lines())
            assertEquals(3, it.getPage(0).annotations.size)
            assertEquals("Alpha", it.documentCatalog.documentOutline.firstChild.title)
        }
        assertArrayEquals(before, file.readBytes())
    }

    @Test fun rangeRemapsLinksDropsOmittedPagesAndAllowsCopies() {
        export(fixture(), 2, 0, 0).use { doc ->
            assertEquals(listOf("Gamma","Alpha","Alpha"), PDFTextStripper().getText(doc).trim().lines())
            val nodes = doc.documentCatalog.documentOutline.children().toList()
            assertEquals(listOf("Alpha","Gamma"), nodes.map { it.title })
            assertEquals(listOf(1,0), nodes.map { doc.pages.indexOf(it.findDestinationPage(doc)) })
            for (index in 1..2) {
                val links = doc.getPage(index).annotations.filterIsInstance<PDAnnotationLink>()
                assertEquals(2, links.size)
                val target = links[0].destination as PDPageDestination
                assertEquals(0, doc.pages.indexOf(target.page))
                assertEquals("https://example.org/", (links[1].action as PDActionURI).uri)
            }
            assertEquals(3, doc.document.objects.count {
                (it.`object` as? com.tom_roush.pdfbox.cos.COSDictionary)?.getNameAsString("Type") == "Page"
            })
        }
    }

    @Test fun asymmetricMarginsPreserveOriginalCoordinatesAtEveryRotation() {
        val expected = listOf(20f to 430f, 20f to 30f, 320f to 30f, 320f to 430f)
        for (turn in 0..3) {
            val pdf = PDPage(PDRectangle(350f,470f))
            pdf.rotation = turn * 90
            pdf.cropBox = PDRectangle(20f,30f,300f,400f)
            val page = Page(pdfIndex = 0, width = if (turn % 2 == 0) 390f else 490f,
                height = if (turn % 2 == 0) 460f else 360f,
                marginLeft = 30f, marginRight = 60f, marginTop = 20f, marginBottom = 40f)
            val matrix = PdfExport.place(pdf, page)
            val topLeft = matrix.transformPoint(30f, page.height - 20f)
            assertEquals(expected[turn].first, topLeft.x, .001f)
            assertEquals(expected[turn].second, topLeft.y, .001f)
            assertEquals(if (turn % 2 == 0) 390f else 360f, pdf.cropBox.width, .001f)
        }
    }

    @Test fun insertedPaperNeverReceivesDoubleMargins() {
        val page = Page(width = 390f, height = 460f, marginLeft = 30f, marginTop = 20f)
        val pdf = PDPage(PDRectangle(page.width,page.height))
        val matrix = PdfExport.place(pdf,page)
        assertEquals(page.width, pdf.cropBox.width, .001f)
        assertEquals(page.height, pdf.cropBox.height, .001f)
        assertEquals(1f, matrix.scaleX, .001f)
        assertEquals(1f, matrix.scaleY, .001f)
    }
}
