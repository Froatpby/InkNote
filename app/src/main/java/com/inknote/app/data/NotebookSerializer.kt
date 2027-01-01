package com.inknote.app.data

import android.graphics.RectF
import com.inknote.app.model.*
import java.io.*
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

object NotebookSerializer {
    private const val MAGIC = 0x494E4B4E
    private const val VERSION = 5
    private const val MAX_READ_VERSION = 5
    private val baseLayer = "base".toByteArray(Charsets.UTF_8)

    private fun pageMetadata(page: Page): String {
        if (page.paperStyle == PaperStyle.DEFAULT) return page.layerState
        val state = page.layerState
        val json = runCatching { JSONObject(state) }.getOrNull()
        val paper = page.paperStyle.encode()
        if (json == null || state == "{}") paper.put("raw", state)
        return (json ?: JSONObject()).put("_paperStyle", paper).toString()
    }

    private fun Page.readMetadata(state: String) {
        layerState = state
        if (!state.contains("\"_paperStyle\"")) return
        val json = runCatching { JSONObject(state) }.getOrNull() ?: return
        val paper = json.remove("_paperStyle") as? JSONObject ?: return
        paperStyle = PaperStyle.decode(paper)
        layerState = if (json.length() == 0) paper.optString("raw", "") else json.toString()
    }

    private class PointBuffer {
        private val bytes = ByteArray(16 * 1024)
        private val floats = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).asFloatBuffer()

        fun field(input: DataInputStream) = readStr(input,bytes)

        fun write(out: DataOutputStream, points: FloatArray) {
            var offset = 0
            while (offset < points.size) {
                val n = minOf(floats.capacity(), points.size - offset)
                floats.clear()
                floats.put(points, offset, n)
                out.write(bytes, 0, n * 4)
                offset += n
            }
        }

        fun read(input: DataInputStream, count: Int): FloatArray {
            val points = FloatArray(count)
            var offset = 0
            while (offset < count) {
                val n = minOf(floats.capacity(), count - offset)
                input.readFully(bytes, 0, n * 4)
                floats.clear()
                floats.get(points, offset, n)
                offset += n
            }
            return points
        }

        fun discard(input: DataInputStream, count: Int) {
            var left = count * 4
            while (left > 0) {
                val n = minOf(bytes.size, left)
                input.readFully(bytes, 0, n)
                left -= n
            }
        }
    }

    fun write(nb: Notebook): ByteArray {
        val bos = ByteArrayOutputStream(64 * 1024)
        write(nb, bos)
        return bos.toByteArray()
    }

    internal fun write(nb: Notebook, output: OutputStream) {
        val buffer = PointBuffer()
        val out = DataOutputStream(BufferedOutputStream(output, 64 * 1024))
        out.writeInt(MAGIC)
        out.writeInt(VERSION)
        writeStr(out, nb.title)
        writeStr(out, nb.pdfFile ?: "")
        out.writeInt(nb.lastPage)
        out.writeInt(nb.layoutMode.ordinal)
        out.writeInt(nb.pages.size)
        for (p in nb.pages) {
            writeStr(out, p.id)
            out.writeInt(p.template.ordinal)
            out.writeFloat(p.width)
            out.writeFloat(p.height)
            out.writeInt(p.pdfIndex)
            out.writeInt(p.bgColor)
            out.writeFloat(p.marginLeft)
            out.writeFloat(p.marginTop)
            out.writeFloat(p.marginRight)
            out.writeFloat(p.marginBottom)
            out.writeBoolean(p.bookmarked)
            writeStr(out, p.bookmarkLabel)
            out.writeBoolean(p.isInfinite)
            writeStr(out, p.notes)
            writeStr(out, pageMetadata(p))

            out.writeInt(p.items.size)
            for (it in p.items) {
                writeStr(out, it.uid)
                writeStr(out, StrokeStyleCodec.metadata(it))
                writeStr(out, it.layer)
                when (it) {
                    is Stroke -> {
                        out.writeByte(1)
                        out.writeByte(StrokeStyleCodec.legacyId(it.kind))
                        out.writeInt(it.color)
                        out.writeFloat(it.width)
                        out.writeInt(it.points.size)
                        buffer.write(out, it.points)
                    }
                    is ImageItem -> {
                        out.writeByte(2)
                        writeStr(out, it.fileName)
                        out.writeFloat(it.rect.left); out.writeFloat(it.rect.top)
                        out.writeFloat(it.rect.right); out.writeFloat(it.rect.bottom)
                    }
                    is TextItem -> {
                        out.writeByte(3)
                        writeStr(out, it.text)
                        out.writeFloat(it.x); out.writeFloat(it.y)
                        out.writeFloat(it.boxWidth); out.writeFloat(it.fontSize)
                        out.writeInt(it.color)
                    }
                    is TapeItem -> {
                        out.writeByte(4)
                        out.writeFloat(it.x1); out.writeFloat(it.y1)
                        out.writeFloat(it.x2); out.writeFloat(it.y2)
                        out.writeFloat(it.thickness)
                        out.writeInt(it.color)
                        out.writeBoolean(it.revealed)
                    }
                }
            }
        }
        out.flush()
    }

    fun read(id: String, input: InputStream): Notebook = decode(id, input, false)

    internal fun readFirstPage(id: String, input: InputStream) = decode(id, input, false, firstOnly = true)

    internal class Index(val id: String, val pdfFile: String?, val pages: List<Page>, val lastPage: Int,
                         private val skippedLayers: Map<String,Set<String>>) {
        fun hasItems(page:Page,layer:String) =
            skippedLayers[page.id]?.contains(layer)==true || page.items.any { it.layer==layer }
    }

    internal fun readIndex(id: String, input: InputStream): Index {
        val skippedLayers=mutableMapOf<String,MutableSet<String>>()
        val book = decode(id, input, true, skippedLayers)
        return Index(id, book.pdfFile, book.pages, book.lastPage, skippedLayers)
    }

    private fun decode(id: String, input: InputStream, indexOnly: Boolean,
                       skippedLayers:MutableMap<String,MutableSet<String>>?=null, firstOnly: Boolean = false): Notebook {
        val inp = DataInputStream(BufferedInputStream(input, 64 * 1024))
        if (inp.readInt() != MAGIC) throw IOException("Bad notebook file")
        val ver = inp.readInt()
        if (ver !in 1..MAX_READ_VERSION) throw IOException("Unsupported version $ver")
        val title = readStr(inp)
        val pdf = readStr(inp).ifEmpty { null }
        val last = inp.readInt()
        val layoutMode = if (ver >= 3) LayoutMode.entries.getOrElse(inp.readInt()) { LayoutMode.VERTICAL } else LayoutMode.VERTICAL
        val nPages = inp.readInt()
        if (nPages < 0 || nPages > 10000) throw IOException("Bad page count: $nPages")
        val limit = if (firstOnly) minOf(nPages, 1) else nPages
        val pages = ArrayList<Page>(limit)
        val templates = Template.entries
        val buffer = PointBuffer()
        repeat(limit) {
            val pid = readStr(inp)
            val tpl = templates.getOrElse(inp.readInt()) { Template.BLANK }
            val w = inp.readFloat(); val h = inp.readFloat()
            val pdfIdx = inp.readInt()
            val bg = inp.readInt()
            var ml = 0f; var mt = 0f; var mr = 0f; var mb = 0f
            var bookmarked = false; var bookmarkLabel = ""
            var isInfinite = false
            if (ver >= 2) {
                ml = inp.readFloat(); mt = inp.readFloat()
                mr = inp.readFloat(); mb = inp.readFloat()
                bookmarked = inp.readBoolean()
                bookmarkLabel = readStr(inp)
            }
            if (ver >= 3) {
                isInfinite = inp.readBoolean()
            }
            val notes = if (ver >= 5) readStr(inp) else ""
            val layers=if(ver>=5) readStr(inp) else ""
            val n = inp.readInt()
            if (n < 0 || n > 500000) throw IOException("Bad item count: $n")
            val items = ArrayList<PageItem>(if (indexOnly) minOf(n, 32) else n)
            repeat(n) { pos ->
                val uid = if (ver >= 5) buffer.field(inp) else "legacy_$pos"
                var meta = if (ver >= 5) buffer.field(inp) else ""
                val layer=if(ver>=5) buffer.field(inp) else "base"
                val oldCount = items.size
                when (inp.readByte().toInt()) {
                    1 -> {
                        val style = StrokeStyleCodec.decode(inp.readUnsignedByte(), meta)
                        meta = style.meta
                        val color = inp.readInt()
                        val width = inp.readFloat()
                        val sz = inp.readInt()
                        if (sz < 0 || sz > 3_000_000) throw IOException("Bad stroke size: $sz")
                        if (indexOnly && (meta.isEmpty() || StrokeTip.onlyTip(meta))) {
                            if (layer!="base" && sz>=3) skippedLayers?.getOrPut(pid) { hashSetOf() }?.add(layer)
                            buffer.discard(inp, sz)
                        } else {
                            val pts = buffer.read(inp, sz)
                            val validSz = (sz / 3) * 3
                            if (validSz >= 3) items.add(Stroke(style.kind, color, width, if (validSz == sz) pts else pts.copyOf(validSz)))
                        }
                    }
                    2 -> {
                        val f = readStr(inp)
                        val r = RectF(inp.readFloat(), inp.readFloat(), inp.readFloat(), inp.readFloat())
                        items.add(ImageItem(f, r))
                    }
                    3 -> {
                        val t = readStr(inp)
                        val tx = inp.readFloat(); val ty = inp.readFloat()
                        val bw = inp.readFloat(); val fs = inp.readFloat()
                        val col = inp.readInt()
                        if (ver == 4) readStr(inp)
                        items.add(TextItem(t, tx, ty, bw, fs, col))
                    }
                    4 -> {
                        items.add(
                            TapeItem(
                                inp.readFloat(), inp.readFloat(),
                                inp.readFloat(), inp.readFloat(),
                                inp.readFloat(), inp.readInt(), inp.readBoolean(),
                            )
                        )
                    }
                    else -> throw IOException("Bad item")
                }
                if (items.size > oldCount) {
                    items.last().uid = uid
                    items.last().meta = meta
                    items.last().layer = layer
                }
            }
            pages.add(Page(pid, tpl, w, h, pdfIdx, bg, items, ml, mt, mr, mb, bookmarked, bookmarkLabel, isInfinite, notes).apply { readMetadata(layers) })
        }
        return Notebook(id, title, pages, pdf, last, layoutMode)
    }

    private fun writeStr(out: DataOutputStream, s: String) {
        if (s.isEmpty()) { out.writeInt(0); return }
        val b = if (s == "base") baseLayer else s.toByteArray(Charsets.UTF_8)
        out.writeInt(b.size); out.write(b)
    }

    private fun readStr(inp: DataInputStream, scratch: ByteArray? = null): String {
        val n = inp.readInt()
        if (n < 0 || n > 16 * 1024 * 1024) throw IOException("Bad string length: $n")
        if (n == 0) return ""
        val b = scratch?.takeIf { it.size >= n } ?: ByteArray(n)
        inp.readFully(b,0,n)
        if (n == baseLayer.size && baseLayer.indices.all { b[it] == baseLayer[it] }) return "base"
        return String(b,0,n,Charsets.UTF_8)
    }
}
