package dev.kifranei.ampp.media

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.view.View
import android.widget.ImageView
import dev.amenhancer.plugin.api.PluginContext
import dev.amenhancer.plugin.api.PluginObservation
import dev.amenhancer.plugin.api.PluginObserver

/**
 * Records every aspect source Apple Music exposes for the playing artwork:
 * MediaSession bitmap, MediaSession URIs and the ImageView drawable.
 * This decides whether the original (non-square) cover can be recovered at all.
 */
internal object ArtworkAspectDiag {
    @Volatile var lastRatio: Float? = null
        private set
    /** Last ratio from MediaSession metadata (may describe the preloaded next track). */
    @Volatile var lastMetadataRatio: Float? = null
        private set

    fun install(context: PluginContext): AutoCloseable {
        val closes = ArrayList<AutoCloseable>()
        runCatching {
            val method = MediaSession::class.java.getDeclaredMethod("setMetadata", MediaMetadata::class.java)
            context.hooks.observe(method, object : PluginObserver {
                override fun after(call: PluginObservation) {
                    val metadata = call.arguments.firstOrNull() as? MediaMetadata ?: return
                    val art = metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                        ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)
                        ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
                    val uri = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
                        ?: metadata.getString(MediaMetadata.METADATA_KEY_ART_URI)
                        ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
                    val ratio = art?.let { if (it.width > 0 && it.height > 0) it.width.toFloat() / it.height else null }
                    if (ratio != null) {
                        lastRatio = ratio
                        lastMetadataRatio = ratio
                    }
                    FileLogger.log(
                        "artwork_aspect metadata art=${art?.let { "${it.width}x${it.height}" } ?: "-"} " +
                            "ratio=${ratio ?: "-"} uri=${uri ?: "-"}",
                    )
                }
            }).also(closes::add)
        }
        runCatching {
            val setDrawable = ImageView::class.java.getDeclaredMethod("setImageDrawable", Drawable::class.java)
            context.hooks.observe(setDrawable, object : PluginObserver {
                override fun after(call: PluginObservation) = record(
                    call.receiver as? ImageView,
                    call.arguments.firstOrNull() as? Drawable,
                    null,
                )
            }).also(closes::add)
        }
        runCatching {
            val setBitmap = ImageView::class.java.getDeclaredMethod("setImageBitmap", Bitmap::class.java)
            context.hooks.observe(setBitmap, object : PluginObserver {
                override fun after(call: PluginObservation) = record(
                    call.receiver as? ImageView,
                    null,
                    call.arguments.firstOrNull() as? Bitmap,
                )
            }).also(closes::add)
        }
        return AutoCloseable { closes.asReversed().forEach { runCatching { it.close() } } }
    }

    private fun record(view: ImageView?, drawable: Drawable?, bitmap: Bitmap?) {
        if (view == null) return
        val entry = runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull() ?: return
        if (entry != "artwork_image") return
        val source = bitmap ?: PlayerArtworkRecovery.extractBitmap(drawable)
        val ratio = source?.let { if (it.width > 0 && it.height > 0) it.width.toFloat() / it.height else null }
            ?: drawable?.let {
                val (w, h) = PlayerArtworkRecovery.drawableDimensions(it)
                if (w > 0 && h > 0) w.toFloat() / h else null
            }
        if (ratio != null) lastRatio = ratio
        FileLogger.log(
            "artwork_aspect image id=$entry view=${view.width}x${view.height} " +
                "drawable=${drawable?.intrinsicWidth ?: -1}x${drawable?.intrinsicHeight ?: -1} " +
                "bitmap=${source?.let { "${it.width}x${it.height}" } ?: "-"} ratio=${ratio ?: "-"} " +
                "scale=${view.scaleType}",
        )
    }
}
