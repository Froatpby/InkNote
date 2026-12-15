package com.inknote.app.data

import android.graphics.RectF
import com.inknote.app.model.*
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

object NotebookSerializer {
    private const val MAGIC = 0x494E4B4E // "INKN"
    private const val VERSION = 5
    private const val MAX_READ_VERSION = 5

    fun write(nb: Notebook): ByteArray {
        val bos = ByteArrayOutputStream(64 * 1024)
        val out = DataOutputStream(BufferedOutputStream(bos, 64 * 1024))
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
            // v2 fields
            out.writeFloat(p.marginLeft)
            out.writeFloat(p.marginTop)
            out.writeFloat(p.marginRight)
            out.writeFloat(p.marginBottom)
            out.writeBoolean(p.bookmarked)
            writeStr(out, p.bookmarkLabel)
            // v3 fields
            out.writeBoolean(p.isInfinite)
            writeStr(out, p.notes)
            writeStr(out, p.layerState)

            out.writeInt(p.items.size)
            for (it in p.items) {
                writeStr(out, it.uid)
                writeStr(out, it.meta)
                writeStr(out, it.layer)
                when (it) {
                    is Stroke -> {
                        out.writeByte(1)
                        out.writeByte(it.kind.ordinal)
                        out.writeInt(it.color)
                        out.writeFloat(it.width)
                        out.writeInt(it.points.size)
                        val bb = ByteBuffer.allocate(it.points.size * 4).order(ByteOrder.BIG_ENDIAN)
                        bb.asFloatBuffer().put(it.points)
                        out.write(bb.array())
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
        return bos.toByteArray()
    }

    fun read(id: String, input: InputStream): Notebook {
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
        val pages = ArrayList<Page>(nPages)
        val templates = Template.entries
        val kinds = StrokeKind.entries
        repeat(nPages) {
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
            val items = ArrayList<PageItem>(n)
            repeat(n) { pos ->
                val uid = if (ver >= 5) readStr(inp) else "legacy_$pos"
                val meta = if (ver >= 5) readStr(inp) else ""
                val layer=if(ver>=5) readStr(inp) else "base"
                val oldCount = items.size
                when (inp.readByte().toInt()) {
                    1 -> {
                        val kind = kinds.getOrElse(inp.readByte().toInt()) { StrokeKind.PEN }
                        val color = inp.readInt()
                        val width = inp.readFloat()
                        val sz = inp.readInt()
                        if (sz < 0 || sz > 3_000_000) throw IOException("Bad stroke size: $sz")
                        val bytes = ByteArray(sz * 4)
                        inp.readFully(bytes)
                        val pts = FloatArray(sz)
                        ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).asFloatBuffer().get(pts)
                        if (sz >= 3) {
                            val validSz = (sz / 3) * 3
                            items.add(Stroke(kind, color, width, if (validSz == sz) pts else pts.copyOf(validSz)))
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
                        if (ver == 4) readStr(inp) // legacy v4 fontId (removed)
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
            pages.add(Page(pid, tpl, w, h, pdfIdx, bg, items, ml, mt, mr, mb, bookmarked, bookmarkLabel, isInfinite, notes, layers))
        }
        return Notebook(id, title, pages, pdf, last, layoutMode)
    }

    private fun writeStr(out: DataOutputStream, s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        out.writeInt(b.size); out.write(b)
    }

    private fun readStr(inp: DataInputStream): String {
        val n = inp.readInt()
        if (n < 0 || n > 16 * 1024 * 1024) throw IOException("Bad string length: $n")
        val b = ByteArray(n); inp.readFully(b)
        return String(b, Charsets.UTF_8)
    }
}
