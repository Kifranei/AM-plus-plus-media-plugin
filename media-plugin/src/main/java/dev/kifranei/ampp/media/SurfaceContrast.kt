package dev.kifranei.ampp.media

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 从“实际显示背景”求前景色的小工具，按 Monet 模块的原则实现：
 *  - 只读像素，不修改任何页面结构；
 *  - 纯函数决定黑白前景（WCAG 对比度优先）；
 *  - 所有平台调用都 fail-open，失败就不改颜色；
 *  - 同一 View 的采样节流，避免每次布局都发起 PixelCopy。
 */
internal object SurfaceContrast {
    private const val SAMPLE_EDGE = 8
    private val main = Handler(Looper.getMainLooper())
    private val busy = java.util.WeakHashMap<View, Long>()

    fun inkFor(background: Int): Int {
        val white = Color.WHITE
        val black = Color.rgb(24, 24, 24)
        return if (MonetCoverPalette.contrast(white, background) >= MonetCoverPalette.contrast(black, background)) white else black
    }

    /** Translucent pill behind [ink]; decided by luminance so tinted title inks work too. */
    fun pillFor(ink: Int): Int {
        val luminance = 0.299 * Color.red(ink) + 0.587 * Color.green(ink) + 0.114 * Color.blue(ink)
        return if (luminance >= 128) Color.argb(128, 0, 0, 0) else Color.argb(180, 255, 255, 255)
    }

    /**
     * Contrasting ink for the surface around [anchor].
     *
     * The old left-of-anchor probe landed inside the Compose title glyphs on 7.1.0
     * (sample=white on a light page). Capture a ring around the button instead: skip
     * the button's own pixels, take the per-channel median so a few glyph/artwork
     * edges cannot dominate, then choose a contrasting ink.
     */
    fun sampleAround(activity: Activity, anchor: View, onInk: (Int) -> Unit) {
        val now = android.os.SystemClock.uptimeMillis()
        synchronized(busy) {
            val last = busy[anchor] ?: 0L
            if (now - last < 250L) return
            busy[anchor] = now
        }
        anchor.post {
            runCatching {
                val decor = activity.window.decorView
                val loc = IntArray(2); val win = IntArray(2)
                anchor.getLocationOnScreen(loc)
                decor.getLocationOnScreen(win)
                val width = decor.width; val height = decor.height
                if (anchor.width <= 0 || anchor.height <= 0 || width <= 0 || height <= 0) return@runCatching
                val density = activity.resources.displayMetrics.density
                val margin = maxOf(8, (16f * density).toInt())
                val left = maxOf(0, loc[0] - win[0] - margin)
                val top = maxOf(0, loc[1] - win[1] - margin)
                val right = minOf(width, loc[0] - win[0] + anchor.width + margin)
                val bottom = minOf(height, loc[1] - win[1] + anchor.height + margin)
                if (right - left < 4 || bottom - top < 4) return@runCatching
                val bmp = Bitmap.createBitmap(right - left, bottom - top, Bitmap.Config.ARGB_8888)
                PixelCopy.request(activity.window, Rect(left, top, right, bottom), bmp, { result ->
                    try {
                        if (result != PixelCopy.SUCCESS) return@request
                        val anchorLeft = loc[0] - win[0] - left
                        val anchorTop = loc[1] - win[1] - top
                        val samples = IntArray(bmp.width * bmp.height)
                        var count = 0
                        for (py in 0 until bmp.height) for (px in 0 until bmp.width) {
                            // The button paints its own pill/icon; never sample it as background.
                            if (px in (anchorLeft - 1)..(anchorLeft + anchor.width + 1) &&
                                py in (anchorTop - 1)..(anchorTop + anchor.height + 1)) continue
                            val color = bmp.getPixel(px, py)
                            if (Color.alpha(color) < 200) continue
                            samples[count++] = color
                        }
                        if (count < 24) return@request
                        val reds = IntArray(count); val greens = IntArray(count); val blues = IntArray(count)
                        for (index in 0 until count) {
                            val color = samples[index]
                            reds[index] = Color.red(color); greens[index] = Color.green(color); blues[index] = Color.blue(color)
                        }
                        reds.sort(); greens.sort(); blues.sort()
                        val median = Color.rgb(reds[count / 2], greens[count / 2], blues[count / 2])
                        onInk(inkFor(median))
                    } finally {
                        bmp.recycle()
                    }
                }, main)
            }
        }
    }

    /** 采样 anchor 左侧 dx 处的真实背景；成功才回调，失败保持原样。 */
    fun sampleBehind(activity: Activity, anchor: View, dx: Int = 14, onInk: (Int) -> Unit) {
        val now = android.os.SystemClock.uptimeMillis()
        synchronized(busy) {
            val last = busy[anchor] ?: 0L
            if (now - last < 250L) return
            busy[anchor] = now
        }
        anchor.post {
            runCatching {
                val loc = IntArray(2); val win = IntArray(2)
                anchor.getLocationOnScreen(loc)
                activity.window.decorView.getLocationOnScreen(win)
                val x = (loc[0] - win[0] - dx).coerceIn(0, (activity.window.decorView.width - 1).coerceAtLeast(0))
                val y = (loc[1] - win[1] + anchor.height / 2).coerceIn(0, (activity.window.decorView.height - 1).coerceAtLeast(0))
                val bmp = Bitmap.createBitmap(SAMPLE_EDGE, SAMPLE_EDGE, Bitmap.Config.ARGB_8888)
                PixelCopy.request(activity.window, Rect(x, y, x + SAMPLE_EDGE, y + SAMPLE_EDGE), bmp, { result ->
                    if (result == PixelCopy.SUCCESS) {
                        var r = 0L; var g = 0L; var b = 0L; var n = 0
                        for (py in 0 until SAMPLE_EDGE) for (px in 0 until SAMPLE_EDGE) {
                            val c = bmp.getPixel(px, py); r += Color.red(c); g += Color.green(c); b += Color.blue(c); n++
                        }
                        if (n > 0) onInk(inkFor(Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())))
                    }
                    bmp.recycle()
                }, main)
            }
        }
    }

    /** 对已经铺满的玻璃卡片，取卡片中心背后（activity window 不含 dialog）的背景。 */
    fun sampleCard(activity: Activity, card: View, onInk: (Int) -> Unit) {
        val now = android.os.SystemClock.uptimeMillis()
        synchronized(busy) {
            val last = busy[card] ?: 0L
            if (now - last < 300L) return
            busy[card] = now
        }
        card.post {
            runCatching {
                val loc = IntArray(2); val win = IntArray(2)
                card.getLocationOnScreen(loc)
                activity.window.decorView.getLocationOnScreen(win)
                val x = (loc[0] - win[0] + card.width / 2 - 4).coerceIn(0, (activity.window.decorView.width - 1).coerceAtLeast(0))
                val y = (loc[1] - win[1] + card.height / 2 - 4).coerceIn(0, (activity.window.decorView.height - 1).coerceAtLeast(0))
                val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                PixelCopy.request(activity.window, Rect(x, y, x + 8, y + 8), bmp, { result ->
                    if (result == PixelCopy.SUCCESS) {
                        var r = 0L; var g = 0L; var b = 0L; var n = 0
                        for (py in 0 until 8) for (px in 0 until 8) {
                            val c = bmp.getPixel(px, py); r += Color.red(c); g += Color.green(c); b += Color.blue(c); n++
                        }
                        if (n > 0) onInk(inkFor(Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())))
                    }
                    bmp.recycle()
                }, main)
            }
        }
    }
}
