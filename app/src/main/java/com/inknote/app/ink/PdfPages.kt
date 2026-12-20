package com.inknote.app.ink

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.inknote.app.App
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/** Renders pages of a background PDF asynchronously and caches them as GPU (hardware) bitmaps. */
class PdfPages internal constructor(private val source: PdfSource) {
    constructor(file: File) : this(AndroidPdfSource(file))

    private val exec = Executors.newSingleThreadExecutor()
    internal class Preview(val index: Int, val target: Int, val bitmap: Bitmap)

    // A single full-size page can be almost 30 MiB. Each split pane has its
    // own renderer, so budget by pixels rather than by number of pages.
    private val cache = object : LruCache<Int, Preview>(
        (Runtime.getRuntime().maxMemory() / 6).coerceIn(48L shl 20, 96L shl 20).toInt()
    ) {
        override fun sizeOf(key: Int, value: Preview) = value.bitmap.width * value.bitmap.height * 4
    }

    private class Request(val target: Int) {
        var visible = true
        @Volatile var cancelled = false
    }
    private val pending = HashMap<Int, Request>()
    private val closed = AtomicBoolean(false)

    /** Target pixel width for on-screen rendering. */
    @Volatile
    var targetWidth = 1800

    val pageCount: Int = source.pageCount

    /** The view may still hold a visible page that was evicted from the LRU.
     * Keep it on screen while rendering a replacement after a divider drag. */
    internal fun preview(index: Int, previous: Preview?, onReady: () -> Unit): Preview? {
        if (closed.get() || index !in 0 until pageCount) return null
        val cached = cache.get(index)
        if (cached?.target == targetWidth) return cached
        val last = previous?.takeIf { it.index == index }
        if (last?.target == targetWidth) return last
        val active = pending[index]
        if (active != null && active.target == targetWidth) active.visible = true
        else {
            active?.cancelled = true
            request(index, onReady)
        }
        return cached ?: last
    }

    /** Called after all visible pages have requested their images on the UI thread. */
    internal fun finishFrame() {
        if (pending.isEmpty()) return
        val iterator = pending.values.iterator()
        while (iterator.hasNext()) {
            val request = iterator.next()
            if (!request.visible) {
                request.cancelled = true
                iterator.remove()
            } else request.visible = false
        }
    }

    private fun request(index: Int, onReady: () -> Unit) {
        val job = Request(targetWidth)
        pending[index] = job
        try {
            exec.execute {
                if (closed.get() || job.cancelled) return@execute
                val bmp = try {
                    renderInternal(index, job.target)
                } catch (_: OutOfMemoryError) {
                    cache.evictAll()
                    null
                } catch (e: Exception) {
                    e.printStackTrace()
                    null
                }
                val result = bmp?.let { b ->
                    if (job.cancelled || closed.get()) {
                        b.recycle()
                        return@execute
                    }
                    val hw = try { b.copy(Bitmap.Config.HARDWARE, false) }
                    catch (_: OutOfMemoryError) { null }
                    catch (_: Exception) { null }
                    if (hw != null) b.recycle()
                    hw ?: b
                }
                App.ui {
                    if (pending[index] === job) pending.remove(index)
                    if (result != null && !closed.get() && !job.cancelled) {
                        cache.put(index, Preview(index, job.target, result))
                        onReady()
                    } else result?.recycle()
                }
            }
        } catch (_: RejectedExecutionException) {
            pending.remove(index)
        }
    }

    /** Synchronous software render; call from a background thread only. */
    internal fun renderSoftware(index: Int, widthPx: Int, tile: PdfTile? = null): Bitmap? {
        if (closed.get()) return null
        return try { exec.submit(Callable { renderInternal(index, widthPx, tile) }).get() } catch (_: Exception) { null }
    }

    private fun renderInternal(index: Int, widthPx: Int, tile: PdfTile? = null): Bitmap? {
        if (closed.get() || index !in 0 until pageCount) return null
        return source.render(index, widthPx, tile)
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            exec.execute {
                try { source.close() } catch (_: Exception) {}
            }
        } catch (_: RejectedExecutionException) {
        } finally {
            exec.shutdown()
        }
        cache.evictAll()
        App.ui { pending.clear() }
    }
}

/** Project the original PDF directly into the selected area, excluding notebook margins. */
internal class PdfTile(val area: RectF, private val paper: RectF, val heightPx: Int) {
    fun transform(pageWidth: Int, pageHeight: Int, widthPx: Int): Matrix {
        val region = RectF(area)
        region.offset(-paper.left, -paper.top)
        val sx = pageWidth / paper.width()
        val sy = pageHeight / paper.height()
        region.set(region.left*sx, region.top*sy, region.right*sx, region.bottom*sy)
        return Matrix().apply {
            setRectToRect(region, RectF(0f,0f,widthPx.toFloat(),heightPx.toFloat()), Matrix.ScaleToFit.FILL)
        }
    }
}

internal interface PdfSource : java.io.Closeable {
    val pageCount: Int
    fun render(index: Int, widthPx: Int, tile: PdfTile?): Bitmap?
}

private class AndroidPdfSource(file: File) : PdfSource {
    private val renderer: PdfRenderer
    init {
        val openedFd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            renderer = PdfRenderer(openedFd)
        } catch (t: Throwable) {
            try { openedFd.close() } catch (_: Exception) {}
            throw t
        }
    }

    override val pageCount = renderer.pageCount

    override fun render(index: Int, widthPx: Int, tile: PdfTile?): Bitmap? {
        renderer.openPage(index).use { p ->
            if (p.width <= 0 || p.height <= 0) return null
            val maxDim = 3200
            var w = widthPx.coerceIn(16, maxDim)
            var h = (w.toFloat() * p.height / p.width).toInt().coerceAtLeast(16)
            if (h > maxDim) {
                h = maxDim
                w = (h.toFloat() * p.width / p.height).toInt().coerceIn(16, maxDim)
            }
            if (tile != null) {
                w = widthPx
                h = tile.heightPx
            }
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            try {
                bmp.eraseColor(Color.WHITE)
                p.render(bmp, null, tile?.transform(p.width,p.height,w), PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                return bmp
            } catch (failure: Throwable) {
                bmp.recycle()
                throw failure
            }
        }
    }

    // PdfRenderer takes ownership of the descriptor on successful construction.
    override fun close() = renderer.close()
}
