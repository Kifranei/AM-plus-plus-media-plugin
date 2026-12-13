package dev.kifranei.ampp.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.net.HttpURLConnection
import java.net.URL

/** Runs on the background executor only. Never mutates or recycles the host's bitmap. */
internal object ArtworkSampler {
    private const val EDGE = 24
    private const val CONNECT_TIMEOUT_MS = 3_000
    private const val READ_TIMEOUT_MS = 3_000

    fun pixels(artwork: Any): IntArray? {
        val owned: Bitmap?
        val source: Bitmap = when (artwork) {
            is Bitmap -> {
                owned = null
                artwork
            }
            is String -> {
                owned = decodeUri(artwork) ?: return null
                owned
            }
            else -> return null
        }
        if (source.isRecycled || source.width <= 0 || source.height <= 0) {
            owned?.recycle()
            return null
        }
        val temporary = ArrayList<Bitmap>(2)
        try {
            // Hardware bitmaps cannot be read directly; a software copy of a downscale is cheap.
            var readable = source
            if (source.config == Bitmap.Config.HARDWARE) {
                readable = source.copy(Bitmap.Config.ARGB_8888, false) ?: return null
                temporary += readable
            }
            val small = Bitmap.createScaledBitmap(readable, EDGE, EDGE, true)
            if (small !== readable) temporary += small
            val out = IntArray(EDGE * EDGE)
            small.getPixels(out, 0, EDGE, 0, 0, EDGE, EDGE)
            return out
        } finally {
            temporary.forEach { if (it !== source) it.recycle() }
            owned?.recycle()
        }
    }

    private fun decodeUri(raw: String): Bitmap? = runCatching {
        val opts = BitmapFactory.Options().apply {
            inSampleSize = 4
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        when {
            raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true) -> {
                val conn = (URL(raw).openConnection() as? HttpURLConnection) ?: return null
                try {
                    conn.connectTimeout = CONNECT_TIMEOUT_MS
                    conn.readTimeout = READ_TIMEOUT_MS
                    conn.instanceFollowRedirects = true
                    conn.inputStream.use { BitmapFactory.decodeStream(it, null, opts) }
                } finally {
                    conn.disconnect()
                }
            }
            raw.startsWith("content://", ignoreCase = true) || raw.startsWith("file://", ignoreCase = true) -> {
                val app = runCatching { MediaRuntime.context.application }.getOrNull() ?: return null
                app.contentResolver.openInputStream(Uri.parse(raw))?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                }
            }
            else -> BitmapFactory.decodeFile(raw, opts)
        }
    }.getOrNull()
}
