package com.inknote.app.ink

import android.graphics.Bitmap
import android.graphics.Color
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
class PdfPages(file: File) {
    private val exec = Executors.newSingleThreadExecutor()
    private val fd: ParcelFileDescriptor
    private val renderer: PdfRenderer
    private val cache = LruCache<Int, Bitmap>(14)
    private val pending = HashSet<Int>()
    private val closed = AtomicBoolean(false)

    @Volatile
    private var cacheGen = 0

    init {
        val openedFd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            renderer = PdfRenderer(openedFd)
            fd = openedFd
        } catch (t: Throwable) {
            try { openedFd.close() } catch (_: Exception) {}
            exec.shutdownNow()
            throw t
        }
    }

    /** Target pixel width for on-screen rendering. */
    @Volatile
    var targetWidth = 1800

    val pageCount: Int = renderer.pageCount

    fun get(index: Int): Bitmap? = if (closed.get()) null else cache.get(index)

    fun request(index: Int, onReady: (Int) -> Unit) {
        if (closed.get() || cache.get(index) != null || !pending.add(index)) return
        val tw = targetWidth
        val gen = cacheGen
        try {
            exec.execute {
                if (closed.get() || gen != cacheGen) {
                    App.ui { if (gen == cacheGen) pending.remove(index) }
                    return@execute
                }
                val bmp = try { renderInternal(index, tw) } catch (e: Exception) { e.printStackTrace(); null }
                val cachedBmp = bmp?.let { b ->
                    val hw = try {
                        b.copy(Bitmap.Config.HARDWARE, false)
                    } catch (_: Throwable) {
                        null
                    }
                    if (hw != null) {
                        b.recycle()
                        hw
                    } else {
                        // Fall back to software bitmap so page never stays permanently blank
                        b
                    }
                }
                App.ui {
                    if (gen == cacheGen) pending.remove(index)
                    if (cachedBmp != null && !closed.get() && gen == cacheGen) {
                        cache.put(index, cachedBmp)
                        onReady(index)
                    } else {
                        cachedBmp?.recycle()
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            pending.remove(index)
        }
    }

    /** Synchronous software render; call from a background thread only. */
    fun renderSoftware(index: Int, widthPx: Int): Bitmap? {
        if (closed.get()) return null
        return try { exec.submit(Callable { renderInternal(index, widthPx) }).get() } catch (_: Exception) { null }
    }

    private fun renderInternal(index: Int, widthPx: Int): Bitmap? {
        if (closed.get() || index < 0 || index >= pageCount) return null
        renderer.openPage(index).use { p ->
            if (p.width <= 0 || p.height <= 0) return null
            val maxDim = 3200
            var w = widthPx.coerceIn(16, maxDim)
            var h = (w.toFloat() * p.height / p.width).toInt().coerceAtLeast(16)
            if (h > maxDim) {
                h = maxDim
                w = (h.toFloat() * p.width / p.height).toInt().coerceIn(16, maxDim)
            }
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bmp
        }
    }

    fun clearCache() {
        cacheGen++
        cache.evictAll()
        pending.clear()
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            exec.execute {
                try { renderer.close() } catch (_: Exception) {}
                try { fd.close() } catch (_: Exception) {}
            }
        } catch (_: RejectedExecutionException) {
        } finally {
            exec.shutdown()
        }
        cache.evictAll()
        App.ui { pending.clear() }
    }
}
