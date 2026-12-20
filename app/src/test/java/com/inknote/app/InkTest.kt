package com.inknote.app

import android.graphics.*
import com.inknote.app.data.*
import com.inknote.app.model.*
import com.inknote.app.ui.*
import java.io.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=App::class)
class InkTest {
    @Test fun exportPages() {
        assertArrayEquals(intArrayOf(2,3,4,5,6,7,10),Exporter.parsePages("3～8，11，5",11))
        assertArrayEquals(intArrayOf(0,2,1),Exporter.parsePages("1, 3, 2",3))
        listOf("0","5-2","1-15","2,,3","","99999999999","-3").forEach {
            assertTrue(runCatching { Exporter.parsePages(it,12) }.isFailure)
        }
    }
    @Test fun nodeLinkSurvivesRoundTrip() {
        val sheets=XMindParser.createBlank("数学")
        val region=RectF(18f,28f,188f,278f)
        val r=Knowledge.ref("book","page",region)
        val node=XMindNode("node","公式",extraJson=org.json.JSONObject().put("inkLink",r).toString())
        sheets[0].root.children.add(node)
        val bytes=XMindParser.serialize(sheets)
        val loaded=XMindParser.parse(bytes.inputStream())
        val n=loaded[0].root.findById("node")!!
        val link=Knowledge.meta(n.extraJson).getJSONObject("inkLink")
        assertEquals("book",link.getString("doc"))
        assertEquals("page",link.getString("page"))
        assertEquals("18.0,28.0,188.0,278.0",link.getString("region"))
    }
    @Test fun pdfTextLayer() {
        val doc=com.tom_roush.pdfbox.pdmodel.PDDocument()
        val page=com.tom_roush.pdfbox.pdmodel.PDPage()
        doc.addPage(page)
        val file=File(App.instance.cacheDir,"lesson.pdf")
        com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc,page).use {
            it.beginText()
            it.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA,16f)
            it.newLineAtOffset(80f,700f)
            it.showText("Index me")
            it.endText()
        }
        doc.save(file)
        doc.close()
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(file).use {
            val reader=com.tom_roush.pdfbox.text.PDFTextStripper()
            assertEquals("Index me",reader.getText(it).trim())
        }
    }
    @Test fun pdfIndexPreservesBlankPagesAndTextBoundaries() {
        val doc = com.tom_roush.pdfbox.pdmodel.PDDocument()
        val lines = listOf("", "First", "", "Fourth", "")
        val bytes = ByteArrayOutputStream()
        doc.use {
            for (line in lines) {
                val page = com.tom_roush.pdfbox.pdmodel.PDPage()
                doc.addPage(page)
                if (line.isEmpty()) continue
                com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc,page).use { stream ->
                    stream.beginText()
                    stream.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA,16f)
                    stream.newLineAtOffset(80f,700f)
                    stream.showText(line)
                    stream.endText()
                }
            }
            doc.save(bytes)
        }
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(bytes.toByteArray()).use {
            val rows = ContentSearch.pdfText(it)
            assertEquals(lines, (0 until rows.length()).map { i -> rows.getString(i).trim() })
        }
    }
    @Test fun binary() {
        val nb=Notebook("one","文字")
        val t=TextItem("Hello 文本",0f,10f,250f,12f,Color.BLACK)
        t.meta="""{"source":{"doc":"x"}}"""
        nb.pages.add(Page(notes="测试",items=arrayListOf(t,Stroke(StrokeKind.BALLPOINT,123,2f,floatArrayOf(2f,3f,1f)))))
        val copy=NotebookSerializer.read("one",NotebookSerializer.write(nb).inputStream())
        val r=copy.pages[0].items[0] as TextItem
        assertEquals(t.uid,r.uid)
        assertEquals(t.meta,r.meta)
        assertEquals(t.uid,r.transformed(Matrix()).uid)
        assertEquals("测试",copy.pages[0].notes)
        assertEquals(StrokeKind.BALLPOINT,(copy.pages[0].items[1] as Stroke).kind)
    }
    @Test fun lightweightIndexKeepsMetadataCoordinatesAndRejectsTruncatedInk() {
        val long = Stroke(StrokeKind.PEN,1,3f,FloatArray(60_000) { it.toFloat() })
        val card = Stroke(StrokeKind.PEN,2,3f,floatArrayOf(5f,10f,1f,20f,30f,1f)).apply {
            meta = """{"question":"test"}"""
            layer = "custom"
        }
        val text = TextItem("after",2f,3f,100f,11f,Color.RED)
        val page = Page(items=arrayListOf(long,card,text,long),notes="notes")
        val bytes = NotebookSerializer.write(Notebook("a","a",arrayListOf(page)))
        val partial = NotebookSerializer.readIndex("a",bytes.inputStream()).pages.single()
        assertEquals("notes",partial.notes)
        assertEquals(listOf(card.uid,text.uid),partial.items.map { it.uid })
        assertEquals(card.bounds, partial.items[0].bounds)
        assertEquals(card.meta, partial.items[0].meta)
        assertEquals(card.layer, partial.items[0].layer)
        assertEquals(4,NotebookSerializer.read("a",bytes.inputStream()).pages.single().items.size)
        assertThrows(EOFException::class.java) {
            NotebookSerializer.readIndex("a",bytes.copyOf(bytes.size-1).inputStream())
        }
    }
    @Test fun longAndShortStrokesShareBufferWithoutChangingCoordinates() {
        val page = Page()
        val nb = Notebook("ink", "笔迹", arrayListOf(page))
        for (count in listOf(1, 1365, 1366, 9000, 2)) {
            val points = FloatArray(count * 3) { if (it % 3 == 2) 0.65f else it * 0.125f - 32f }
            page.items.add(Stroke(StrokeKind.PEN, Color.BLACK, 1.5f, points))
        }
        val bytes = NotebookSerializer.write(nb)
        val copy = NotebookSerializer.read("ink", bytes.inputStream())
        val restored = copy.pages.single().items
        assertEquals(page.items.size, restored.size)
        for (i in restored.indices) {
            assertArrayEquals((page.items[i] as Stroke).points, (restored[i] as Stroke).points, 0f)
        }
        assertArrayEquals(bytes, NotebookSerializer.write(copy))
    }

    @Test fun legacy() {
        for(ver in 1..4) {
            val b=ByteArrayOutputStream()
            DataOutputStream(b).apply {
                fun str(s:String){ writeInt(s.length);writeBytes(s) }
                writeInt(0x494e4b4e);writeInt(ver);str("old");str("");writeInt(0)
                if(ver>=3)writeInt(0)
                writeInt(1);str("p");writeInt(0);writeFloat(595f);writeFloat(842f);writeInt(-1);writeInt(-1)
                if(ver>=2){repeat(4){ writeFloat(0f) };writeBoolean(false);str("")}
                if(ver>=3)writeBoolean(false)
                writeInt(1);writeByte(3);str("note");repeat(4){writeFloat(12f)};writeInt(42)
                if(ver>=4)str("legacy-font")
            }
            val n=NotebookSerializer.read("old",b.toByteArray().inputStream())
            val parsed=NotebookSerializer.read("old",NotebookSerializer.write(n).inputStream())
            assertEquals("note",(parsed.pages.first().items.first() as TextItem).text)
        }
    }
    @Test fun changes() {
        val id=Repo.createNotebook("test",null,0,Template.LINED,-1,590f,820f).id
        val x=Exchange()
        x.read()
        val pi=Repo.loadNotebook(id)!!.pages.first().id
        x.records["$id/i/$pi/box"]=org.json.JSONObject("""{"t":"text","text":"PC","width":250,"size":18,"color":-1,"x":100,"y":200,"order":1}""")
        x.changed.add(id)
        val out=File(App.instance.cacheDir,"tmp")
        x.stage(out);x.applyStage(out)
        assertEquals("PC",(Repo.loadNotebook(id)!!.pages[0].items[0] as TextItem).text)
    }
    @Test fun editor() {
        val id=Repo.createNotebook("新笔记",null,0,Template.GRID,-1,600f,800f).id
        val intent=android.content.Intent(App.instance,EditorActivity::class.java).putExtra(EditorActivity.EXTRA_NOTEBOOK_ID,id)
        val c=Robolectric.buildActivity(EditorActivity::class.java,intent).setup()
        assertFalse(c.get().isFinishing)
        c.pause().stop().destroy()
    }
    @Test fun pairedSync() {
        val code=System.getenv("INKNOTE_TEST_PAIR") ?: return
        val id=Repo.createNotebook("Android",null,0,Template.GRID,-1,600f,800f).id
        val n=Repo.loadNotebook(id)!!
        n.pages[0].items.add(TextItem("平板",10f,10f,170f,16f,-1))
        Repo.saveNotebook(n)
        fun sync() {
            var result=false
            var message=""
            var finished=false
            LanSync.start(code,{ true }) { ok,text->result=ok;message=text;finished=true }
            for(i in 1..500) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                if(finished) break
                Thread.sleep(25)
            }
            assertTrue("未完成 "+message,result)
        }
        sync()
        assertEquals("# Windows",Repo.mdFile("desktop").readText())
        val photo=Repo.loadNotebook("pcbook")!!.pages[0].items.single() as ImageItem
        assertEquals("image-test-contents",File(Repo.notebookDir("pcbook"),photo.fileName).readText())
        val second=Repo.loadNotebook(id)!!
        second.pages[0].items.add(Stroke(StrokeKind.PEN,1,3f,floatArrayOf(1f,2f,.5f)))
        Repo.saveNotebook(second)
        sync()
        val after=Repo.loadNotebook(id)!!.pages[0]
        assertEquals(2,after.items.size)
        assertEquals("电脑改写",(after.items.first() as TextItem).text)
        val intent = android.content.Intent(App.instance, EditorActivity::class.java)
            .putExtra(EditorActivity.EXTRA_NOTEBOOK_ID, id)
        val controller = Robolectric.buildActivity(EditorActivity::class.java, intent).setup().windowFocusChanged(true)
        val editor = controller.get()
        fun findCanvas(view: android.view.View): com.inknote.app.ink.InkCanvasView? {
            if (view is com.inknote.app.ink.InkCanvasView) return view
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) {
                findCanvas(view.getChildAt(i))?.let { return it }
            }
            return null
        }
        val view = requireNotNull(findCanvas(editor.window.decorView))
        val loop = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        val syncViews = arrayListOf<android.view.View>()
        editor.window.decorView.findViewsWithText(syncViews, "编辑时同步设置", android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        val syncPill = syncViews.single() as android.widget.ImageButton
        fun waitUntil(check: () -> Boolean) {
            repeat(180) {
                loop.idleFor(50, java.util.concurrent.TimeUnit.MILLISECONDS)
                if (check()) return
                Thread.sleep(15)
            }
            fail("没有完成编辑器同步 ${syncPill.tooltipText} ${LanSync.status} focus=${editor.hasWindowFocus()}")
        }
        waitUntil { (view.notebook!!.pages[0].items[0] as TextItem).text == "编辑器收到更新" && syncPill.tooltipText == "已同步" }
        assertTrue(Versions.list(id).any { it.reason == "同步前" })
        view.putText(0,null,TextItem("编辑中上传",2f,2f,100f,14f,-1))
        assertEquals("待同步", syncPill.tooltipText)
        waitUntil { syncPill.tooltipText == "已同步" }
        val timestamp = LanSync.status
        loop.idleFor(2450, java.util.concurrent.TimeUnit.MILLISECONDS)
        val running = EditorActivity::class.java.getDeclaredField("exchanging").apply { isAccessible = true }
        waitUntil { !running.getBoolean(editor) }
        assertTrue("空闲检查失败 $timestamp",LanSync.status.startsWith("同步完成"))
        assertTrue(view.undo.canUndo)
        controller.pause().stop().destroy()
    }
    @Test fun abortedStageRestoresPreviousFiles() {
        val root=File(App.instance.cacheDir,"sandbox").apply { mkdirs() }
        val journal=File(root,".lan-commit").apply { mkdirs() }
        File(root,"library.json").writeText("partial")
        File(root,"new.md").writeText("partial")
        File(journal,"previous").mkdirs()
        File(journal,"previous/library.json").writeText("original")
        File(journal,"files").writeText("""["library.json","new.md"]""")
        Exchange.recover(root)
        assertEquals("original",File(root,"library.json").readText())
        assertFalse(File(root,"new.md").exists())
    }
    @Test fun layerAndSelection() {
        val p=Page(layerState="""{"layers":{"base":{"locked":true},"b":{"hidden":true}},"current":"pen"}""")
        val first=TextItem("first",1f,2f,50f,12f,-1)
        val second=ImageItem("p.png",RectF(1f,2f,3f,4f)).apply { layer="b";meta="""{"source":{"doc":"book1"}}""" }
        p.items.addAll(listOf(first,second))
        val nb=Notebook("id","test",arrayListOf(p))
        val read=NotebookSerializer.read("id",NotebookSerializer.write(nb).inputStream()).pages[0]
        assertEquals(1,read.visibleItems().size)
        assertFalse(read.canEdit(read.items[0]))
        assertFalse(read.canEdit(read.items[1]))
        val view=com.inknote.app.ink.InkCanvasView(App.instance)
        view.setDocument(nb,App.instance.cacheDir,null)
        view.putText(0,null,TextItem("new",15f,15f,50f,14f,-1))
        assertEquals("pen",p.items.last().layer)
        view.undoAction()
        assertEquals(2,p.items.size)
        view.redoAction()
        assertEquals(3,p.items.size)
    }
    @Test fun toolsAndImages() {
        val id=Repo.createNotebook("tools",null,0,Template.LINED,-1,595f,842f).id
        val intent=android.content.Intent(App.instance,EditorActivity::class.java).putExtra(EditorActivity.EXTRA_NOTEBOOK_ID,id)
        val c=Robolectric.buildActivity(EditorActivity::class.java,intent).setup()
        val a=c.get()
        val bitmap=Bitmap.createBitmap(300,400,Bitmap.Config.ARGB_8888)
        val view=ScanSheet(a,bitmap,true)
        view.layout(0,0,500,680)
        val target=Bitmap.createBitmap(500,680,Bitmap.Config.ARGB_8888)
        view.draw(Canvas(target))
        InkColors.show(a,Color.BLUE,null) {}
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().dismiss()
        c.pause().stop().destroy()
    }
    @Test fun library() {
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        assertFalse(c.get().isFinishing)
        c.pause().stop().destroy()
    }
}
