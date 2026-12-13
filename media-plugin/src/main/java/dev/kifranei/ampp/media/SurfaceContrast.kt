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

    fun pillFor(ink: Int): Int =
        if (ink == Color.WHITE) Color.argb(128, 0, 0, 0) else Color.argb(180, 255, 255, 255)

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
