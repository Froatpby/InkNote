package com.inknote.app.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.RectF
import com.inknote.app.model.Page
import com.inknote.app.model.PaperStyle
import com.inknote.app.model.TextItem
import com.inknote.app.model.Template
import com.inknote.app.data.Exporter
import com.inknote.app.App
import com.inknote.app.model.Stroke
import com.inknote.app.model.StrokeKind
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StrokeRenderingTest {
    @Test fun changingPenDoesNotCarryOverTextureAlphaWidthOrBlend() {
        val points = floatArrayOf(6f,20f,.8f,30f,20f,.4f,54f,20f,.8f)
        val pen = Stroke(StrokeKind.PEN,Color.BLACK,5f,points)
        val pencil = Stroke(StrokeKind.PENCIL,0x88992211.toInt(),7f,points)
        val marker = Stroke(StrokeKind.HIGHLIGHTER,Color.YELLOW,12f,points)
        val line = Stroke(StrokeKind.BALLPOINT,Color.BLUE,3f,points)
        val dot = Stroke(StrokeKind.PEN,Color.BLACK,1f,points.copyOf(3))
        fun render(s: Stroke, export: Boolean = false, dark: Boolean = false, min: Float = 0f): Bitmap {
            val b = Bitmap.createBitmap(60,40,Bitmap.Config.ARGB_8888)
            b.eraseColor(Color.LTGRAY)
            PageRenderer.drawStroke(Canvas(b),s,export,dark,min)
            return b
        }
        fun sequence() = listOf(render(pen),render(pencil),render(pencil,export=true),
            render(pencil,min=10f),render(marker),render(marker,dark=true),
            render(line),render(dot,min=8f),render(line),render(pencil),render(pen))
        val frames = sequence()
        assertTrue(frames.first().sameAs(frames.last()))
        assertTrue(frames[1].sameAs(frames[9]))
        assertFalse(frames[1].sameAs(frames[2]))
        assertFalse(frames[4].sameAs(frames[5]))
        assertTrue(frames[6].sameAs(frames[8]))
        sequence().forEachIndexed { i, b ->
            assertTrue(b.sameAs(frames[i]))
            b.recycle()
            frames[i].recycle()
        }
    }

    @Test fun dottedPaperRetainsGridPhaseInsideZoomedCrops() {
        val p = Page(width=595f,height=842f,template=Template.DOTTED)
        val full = Exporter.renderPageBitmap(p,null,null,1785)
        val crop = Exporter.renderCroppedRegion(p,RectF(47f,81f,247f,281f),null,null)!!
        val expected = Bitmap.createBitmap(full,141,243,600,600)
        val colors = IntArray(600*600)
        val target = IntArray(colors.size)
        crop.getPixels(colors,0,600,0,0,600,600)
        expected.getPixels(target,0,600,0,0,600,600)
        for (i in colors.indices) if (colors[i] != target[i]) {
            assertTrue(i%600 == 0 || i%600 == 599 || i < 600 || i >= colors.size-600)
            for (shift in 0..24 step 8) {
                assertTrue(abs(((colors[i] ushr shift) and 255) - ((target[i] ushr shift) and 255)) <= 8)
            }
        }
        assertNotEquals(Color.WHITE,crop.getPixel(61,60))
        assertEquals(Color.WHITE,crop.getPixel(30,30))
        full.recycle()
        crop.recycle()
        expected.recycle()
    }

    @Test fun mixedImageAndInkCellsKeepPainterOrderAcrossReusedViews() {
        val page = Page(isInfinite = true)
        val random = java.util.Random(91)
        repeat(5000) { i ->
            val x = (random.nextInt(120)-60)*256f
            val y = (random.nextInt(80)-40)*128f
            val size = when(i%5) { 0 -> 40f; 1 -> 256f; 2 -> 340f; 3 -> 512f; else -> 1100f }
            page.items.add(com.inknote.app.model.ImageItem("clip$i.png",RectF(x,y,x+size,y+size/2)))
        }
        fun verify(x:Float,y:Float) {
            val area = RectF(x,y,x+850,y+500)
            val nearby = page.candidates(area)
            assertTrue(nearby.size < page.items.size / 4)
            assertEquals(page.items.filter { RectF.intersects(it.bounds,area) },
                nearby.filter { RectF.intersects(it.bounds,area) })
        }
        for (n in -30..30) {
            verify(n*256f,n*128f)
            verify(n*256f + 4,n*128f + 2)
        }
        page.items.add(Stroke(StrokeKind.PEN,Color.BLUE,2f,floatArrayOf(7700f,3900f,1f)))
        page.touchStroke(page.items.lastIndex)
        verify(7684f,3842f)
    }

    @Test fun smallEditsAfterLayoutAndTruncationMatchAFullScan() {
        val page = Page(isInfinite = true)
        repeat(2500) { i ->
            val x = (i%50-25)*180f
            val y = (i/50-25)*180f
            page.items.add(Stroke(StrokeKind.PEN,Color.BLACK,2f,floatArrayOf(x,y,1f)))
        }
        val text = TextItem("sample ".repeat(10),-40f,0f,90f,16f,Color.BLACK)
        val tape = com.inknote.app.model.TapeItem(50f,80f,450f,80f,34f,Color.RED)
        page.items.add(text)
        page.items.add(tape)
        val area = RectF(-100f,-100f,500f,500f)
        fun checkVisible() {
            val hits = page.candidates(area)
            assertTrue(hits.size < 100)
            assertEquals(page.items.filter { RectF.intersects(it.bounds,area) },
                hits.filter { RectF.intersects(it.bounds,area) })
        }
        checkVisible()
        PageRenderer.layoutText(text)
        val last = page.items.lastIndex
        page.replaceAt(intArrayOf(last-1,last),listOf(text.with(color=Color.BLUE),tape.withRevealed(true)))
        checkVisible()
        val saved = ArrayList(page.items)
        page.items.removeAt(last-1)
        page.touchItems(saved)
        checkVisible()
        val smaller = page.items
        page.items = saved
        page.touchItems(smaller)
        checkVisible()
        val previous = ArrayList(page.items)
        page.items.reverse()
        page.touchItems(previous)
        checkVisible()
    }

    @Test fun imagePreviewUpgradesWithoutLosingExportResolution() {
        val file = App.instance.cacheDir.resolve("large-clip.png")
        val bitmap = Bitmap.createBitmap(1600,800,Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.RED)
        file.outputStream().use { Exporter.writePng(bitmap,it) }
        bitmap.recycle()
        ImageCache.clear()
        try {
            val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            var callbacks = 0
            val ready = { callbacks++; Unit }
            fun waitFor(n: Int) {
                for (i in 0..200) {
                    main.idle()
                    if (callbacks == n) return
                    Thread.sleep(10)
                }
                fail("Missing image callback $n")
            }
            assertNull(ImageCache.getOrRequest(file,48f,ready))
            assertNull(ImageCache.getOrRequest(file,48f,ready))
            waitFor(1)
            val tiny = ImageCache.getOrRequest(file,48f,ready)!!
            assertEquals(100,tiny.width)
            assertSame(tiny,ImageCache.getOrRequest(file,200f,ready))
            waitFor(2)
            val low = ImageCache.getOrRequest(file,200f,ready)!!
            assertEquals(400,low.width)
            assertSame(low,ImageCache.getOrRequest(file,1200f,ready))
            waitFor(3)
            val full = ImageCache.get(file)!!
            assertEquals(1600,full.width)
            assertSame(full,ImageCache.getOrRequest(file,100f,ready))
            assertEquals(Color.RED,full.getPixel(600,250))
        } finally {
            ImageCache.clear()
            file.delete()
        }
    }

    @Test fun practicePaperRepeatsAcrossNegativeCanvasCoordinates() {
        for (template in listOf(Template.MI, Template.TIAN, Template.ENGLISH)) {
            val page = Page(template = template, isInfinite = true, paperStyle = PaperStyle(125, Color.RED, 80))
            val step = if (template == Template.ENGLISH) 80 else 65
            fun render(x: Int): Bitmap {
                val result = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(result)
                canvas.translate(-x.toFloat(), -x.toFloat())
                PageRenderer.drawInfiniteBackground(canvas, page, RectF(x.toFloat(), x.toFloat(), x + 120f, x + 120f))
                return result
            }
            val first = render(-step)
            val second = render(0)
            val pixels = IntArray(120 * 120)
            first.getPixels(pixels, 0, 120, 0, 0, 120, 120)
            assertTrue(pixels.any { Color.red(it) > Color.green(it) })
            assertTrue(template.name, first.sameAs(second))
            first.recycle()
            second.recycle()
        }
    }

    @Test fun farAwayCanvasTemplatesFinishWhenFloatStepsRoundToZero() {
        val bmp = Bitmap.createBitmap(80,60,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        for (template in Template.entries) {
            val page = Page(template=template,isInfinite=true)
            PageRenderer.drawInfiniteBackground(canvas,page,RectF(1e10f,1e10f,1e10f+4096,1e10f+4096))
        }
        bmp.recycle()
    }
    @Test fun denseOverviewQueriesKeepOverlappingItemsInPaintOrderAfterEdits() {
        val page = Page(isInfinite = true)
        fun mark(x: Float) = Stroke(StrokeKind.PEN,Color.BLACK,4f,floatArrayOf(x,10f,.5f,x+20f,10f,.5f))
        repeat(5000) { i ->
            page.items.add(mark(if (i%6 == 0) (i%11-5)*128f else 4500f + i))
        }
        val region = RectF(-800f,0f,800f,30f)
        fun checkView() {
            val hits = page.candidates(region)
            assertTrue(hits.size in 800..900)
            assertEquals(page.items.filter { RectF.intersects(it.bounds,region) },hits)
        }
        checkView()
        page.replaceAt(intArrayOf(0,1,100,120),listOf(mark(5000f),mark(-420f),mark(20f),mark(700f)))
        checkView()
        region.offset(100f,0f)
        checkView()
    }

    @Test fun indexedRenderingMatchesFullScanAcrossNegativeCellsEditsAndLayers() {
        val page = Page(isInfinite = true, template = Template.BLANK)
        page.layerState = """{"layers":{"private":{"hidden":true}}}"""
        fun line(x: Float, y: Float, length: Float = 65f, color: Int = Color.BLUE) =
            Stroke(StrokeKind.PEN, color, 6f, floatArrayOf(x,y,1f,x+length,y+10f,1f))
        repeat(2000) { page.items.add(line(it % 50 * 170f - 4250f, it / 50 * 140f - 2800f)) }
        page.items.add(line(-800f, -240f, 1300f, Color.GREEN))
        page.items.add(line(-270f, -240f, 90f, Color.RED))
        page.items.add(TextItem("自动换行".repeat(30), -232f,-360f,135f,15f, Color.BLACK))
        page.items.add(line(-250f, -240f, color = Color.BLACK).apply { layer = "private" })
        val region = RectF(-256f,-256f,0f,0f)
        fun checkView() {
            val hits = page.candidates(region)
            assertTrue(hits.size < 100)
            fun render(indexed: Boolean): Bitmap {
                val out = Bitmap.createBitmap(256,256,Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                canvas.translate(-region.left,-region.top)
                PageRenderer.drawInfiniteRegion(canvas, page, region, null, useIndex = indexed)
                return out
            }
            val indexed = render(true)
            val full = render(false)
            assertTrue(indexed.sameAs(full))
            indexed.recycle()
            full.recycle()
        }
        checkView()
        page.items.add(line(-220f,-128f))
        page.touchStroke(page.items.lastIndex)
        assertTrue(page.candidates(region).contains(page.items.last()))
        checkView()
        page.items.removeAt(page.items.lastIndex)
        page.touchStroke(page.items.size)
        checkView()
        page.items[0] = line(-160f, -122f)
        page.touch()
        checkView()
        region.offset(256f,256f)
        checkView()
        assertSame(page.items, page.candidates(RectF(-1e8f,-1e8f,1e8f,1e8f)))
    }

    @Test fun croppedPixelsMatchUnfilteredDrawingIncludingWrappedTextAndCrossingStrokes() {
        val page = Page(width=320f,height=320f,template=Template.GRID)
        val offscreen = TextItem("offscreen",264f,3f,50f,10f,Color.RED)
        page.items.add(offscreen)
        page.items.add(TextItem("abcdef ".repeat(50),15f,5f,135f,16f,Color.BLACK))
        page.items.add(Stroke(StrokeKind.PEN,Color.BLUE,5f,floatArrayOf(0f,100f,1f,300f,260f,1f)))
        val clip = Exporter.renderCroppedRegion(page, RectF(40f,84f,220f,210f),null,null)!!
        assertNull(offscreen.cachedLayout)
        val expected = Bitmap.createBitmap(540,378,Bitmap.Config.ARGB_8888)
        Canvas(expected).apply {
            drawColor(page.bgColor)
            scale(3f,3f)
            translate(-40f,-84f)
            PageRenderer.drawPage(this,page,null,null,forExport=true)
        }
        assertTrue(expected.sameAs(clip))
        expected.recycle()
        clip.recycle()
    }

    @Test fun minimumScreenWidthProtectsVariableInkAndDoesNotAlterExportOrHighlighter() {
        val pts = floatArrayOf(30f, 80f, 0.55f, 130f, 80f, 0.55f, 245f, 80f, 0.55f)
        fun render(stroke: Stroke, min: Float, export: Boolean = false): Bitmap {
            val bitmap = Bitmap.createBitmap(100, 60, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            val canvas = Canvas(bitmap)
            canvas.scale(0.35f, 0.35f)
            PageRenderer.drawStroke(canvas, stroke, forExport = export, minInkWidth = min)
            return bitmap
        }
        val width = PageRenderer.minimumScreenWidth(0.35f)
        val pen = Stroke(StrokeKind.PEN, Color.BLACK, 0.5f, pts)
        val baseline = render(pen, 0f)
        val adjusted = render(pen, width)
        assertTrue(Color.red(adjusted.getPixel(40, 28)) + 50 < Color.red(baseline.getPixel(40, 28)))
        assertTrue(baseline.sameAs(render(pen, width, export = true)))
        assertTrue(baseline.sameAs(render(pen, 0f)))
        val dot = Stroke(StrokeKind.PEN, Color.BLACK, 0.5f, pts.copyOf(3))
        assertFalse(render(dot, 0f).sameAs(render(dot, width)))
        assertTrue(render(dot, 0f).sameAs(render(dot, width, export = true)))
        for (size in listOf(0.5f, 7f)) {
            val pressure = Stroke(StrokeKind.PEN, Color.BLACK, size, pts.copyOf().apply {
                this[2] = 0.9f
                this[5] = 0.05f
                this[8] = 0.05f
            })
            val raw = render(pressure, 0f)
            val screen = render(pressure, width)
            assertFalse(raw.sameAs(screen))
            assertTrue(raw.sameAs(render(pressure, width, export = true)))
            assertTrue(raw.sameAs(render(pressure, 0f)))
            assertTrue(screen.sameAs(render(pressure, width)))
        }
        for (stroke in listOf(
            Stroke(StrokeKind.HIGHLIGHTER, Color.YELLOW, 1.5f, pts),
            Stroke(StrokeKind.PEN, Color.BLACK, 10f, pts)
        )) assertTrue(render(stroke, 0f).sameAs(render(stroke, width)))
    }

    @Test fun pdfCropUsesOnlyIntersectingPixelsAndRespectsMargins() {
        var calls = 0
        val pdf = PdfPages(object : PdfSource {
            override val pageCount = 1
            override fun render(index: Int, widthPx: Int, tile: PdfTile?): Bitmap {
                calls++
                checkNotNull(tile)
                val bmp = Bitmap.createBitmap(widthPx, tile.heightPx, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                val canvas = Canvas(bmp)
                canvas.concat(tile.transform(1200,1600,widthPx))
                canvas.drawRect(20f,200f,60f,240f, android.graphics.Paint().apply { color = Color.BLUE })
                return bmp
            }
            override fun close() {}
        })
        val page = Page(template=Template.BLANK, width=700f, height=900f, pdfIndex=0,
            marginLeft=50f,marginRight=50f,marginTop=50f,marginBottom=50f, bgColor=Color.YELLOW)
        try {
            val clip = Exporter.renderCroppedRegion(page,RectF(20f,130f,120f,230f),null,pdf)!!
            assertEquals(Color.YELLOW,clip.getPixel(45,120))
            assertEquals(Color.BLUE,clip.getPixel(150,90))
            assertEquals(Color.WHITE,clip.getPixel(270,90))
            clip.recycle()
            val margin = Exporter.renderCroppedRegion(page,RectF(1f,2f,47f,82f),null,pdf)!!
            assertEquals(Color.YELLOW,margin.getPixel(15,15))
            margin.recycle()
            assertEquals(1,calls)
        } finally { pdf.close() }
    }

    @Test fun pdfPreviewStaysAvailableUntilItsNewSizeIsReady() {
        val pdf = PdfPages(object : PdfSource {
            override val pageCount = 1
            override fun render(index: Int, widthPx: Int, tile: PdfTile?) =
                Bitmap.createBitmap(widthPx, 300, Bitmap.Config.ARGB_8888)
            override fun close() {}
        })
        try {
            var received = 0
            fun load(old: PdfPages.Preview?) = pdf.preview(0, old) { received++ }.also { pdf.finishFrame() }
            fun drain() {
                pdf.renderSoftware(0, 100)!!.recycle()
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            }
            pdf.targetWidth = 420
            assertNull(load(null))
            drain()
            val first = load(null)!!
            assertEquals(420, first.bitmap.width)
            pdf.targetWidth = 660
            assertSame(first, load(first))
            drain()
            val resized = load(first)!!
            assertEquals(660, resized.bitmap.width)
            assertFalse(first.bitmap.isRecycled)
            assertNull(pdf.preview(1, resized) { fail() })
            pdf.targetWidth = 600
            assertSame(resized, load(resized))
            pdf.finishFrame()
            drain()
            assertEquals(2, received)
        } finally {
            pdf.close()
        }
    }

    @Test fun changingZoomOnlyRebuildsPressureOutlinesWhenGeometryChanges() {
        val pen = Stroke(StrokeKind.PEN, Color.BLACK, 8f, floatArrayOf(
            1f, 3f, 0.65f, 10f, 12f, 0.7f, 30f, 12f, 0.8f, 40f, 8f, 0.65f))
        val base = StrokeBuilder.pathFor(pen, 0f)
        assertSame(base, StrokeBuilder.pathFor(pen, 0.5f))
        assertSame(base, StrokeBuilder.pathFor(pen, 1.4f))
        val thin = StrokeBuilder.pathFor(pen, 7.8f)
        assertNotSame(base, thin)
        assertNotSame(thin, StrokeBuilder.pathFor(pen, 1f))
    }

    @Test fun lowZoomInkKeepsTheLiveAndFinalPathInSyncAsScaleChanges() {
        val points = FloatArray(3 * 185)
        for (i in 0 until 185) {
            points[3 * i] = 30f + i * 4f
            points[3 * i + 1] = 100f + 10f * sin(i / 12f)
            points[3 * i + 2] = if (i % 60 < 30) 0.05f else 0.95f
        }
        for (size in listOf(0.5f, 8f)) {
            val pen = Stroke(StrokeKind.PEN, Color.BLACK, size, points)
            val live = StrokeBuilder.LivePath()
            val path = Path()
            for (scale in listOf(0.35f, 0.16f, 0.5f, 0.35f)) {
                val min = PageRenderer.minimumScreenWidth(scale)
                val preview = Bitmap.createBitmap(420, 100, Bitmap.Config.ARGB_8888)
                val saved = Bitmap.createBitmap(420, 100, Bitmap.Config.ARGB_8888)
                live.update(pen.kind, points, 185, 185, size, false, path, min)
                val target = Canvas(preview).apply { scale(scale, scale) }
                PageRenderer.drawStrokePath(target, path, pen.kind, pen.color, size, points[2],
                    StrokeBuilder.useCenterline(false, size, min), false, minInkWidth = min)
                PageRenderer.drawStroke(Canvas(saved).apply { scale(scale, scale) }, pen, minInkWidth = min)
                assertTrue("scale=$scale width=$size", preview.sameAs(saved))
                for (x in (32 * scale).toInt() + 1 until (764 * scale).toInt()) {
                    val coverage = (0 until saved.height).maxOf { y -> Color.alpha(saved.getPixel(x, y)) }
                    assertTrue("scale=$scale width=$size x=$x coverage=$coverage", coverage >= 96)
                }
                preview.recycle()
                saved.recycle()
            }
        }
    }

    @Test fun incrementalPreviewMatchesFinalInkAcrossChunkBoundaries() {
        val live = StrokeBuilder.LivePath()
        val path = Path()
        val size = 384
        val preview = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val saved = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val a = IntArray(size * size)
        val b = IntArray(a.size)
        for (kind in StrokeKind.entries) for (variable in listOf(false, true)) {
            live.reset()
            val pts = FloatArray(310 * 3)
            for (i in 0 until 310) {
                pts[i * 3] = 32f + i
                pts[i * 3 + 1] = 180f + 50f * sin(i / 12f)
                pts[i * 3 + 2] = if (variable) 0.5f + 0.4f * sin(i / 6f) else 0.55f
            }
            for (n in listOf(1, 2, 65, 66, 70, 71, 134, 200, 300)) {
                val stroke = Stroke(kind, 0x82224381.toInt(), 10f, pts.copyOf(n * 3))
                if (n > 2) live.update(kind, pts, n, n + 3, stroke.width, stroke.constantWidth, path)
                live.update(kind, pts, n, n, stroke.width, stroke.constantWidth, path)
                preview.eraseColor(Color.WHITE)
                saved.eraseColor(Color.WHITE)
                PageRenderer.drawStrokePath(Canvas(preview), path, kind, stroke.color, stroke.width, pts[2],
                    stroke.constantWidth && n > 1, darkPaper = false)
                PageRenderer.drawStroke(Canvas(saved), stroke)
                preview.getPixels(a, 0, size, 0, 0, size, size)
                saved.getPixels(b, 0, size, 0, 0, size, size)
                assertTrue(a.any { it != Color.WHITE })
                val diff = a.indices.count { abs(Color.red(a[it]) - Color.red(b[it])) > 2 }
                assertTrue("$kind variable=$variable count=$n differs at $diff pixels", diff <= 4)
            }
        }
    }
}
