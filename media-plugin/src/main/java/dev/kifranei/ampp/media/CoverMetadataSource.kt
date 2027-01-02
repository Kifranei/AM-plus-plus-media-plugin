package dev.kifranei.ampp.media

import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaSession
import dev.amenhancer.plugin.api.PluginContext
import dev.amenhancer.plugin.api.PluginObservation
import dev.amenhancer.plugin.api.PluginObserver

/**
 * Observes the host's MediaSession metadata (public framework API, so it needs no host symbols) and hands the
 * cover to the background pipeline. The main-thread part is a few bundle reads and one executor submit.
 */
internal class CoverMetadataSource(private val pipeline: CoverColorPipeline) {
    fun install(context: PluginContext): AutoCloseable {
        val method = MediaSession::class.java.getDeclaredMethod("setMetadata", MediaMetadata::class.java)
        var registration: AutoCloseable? = null
        val guard = FailOpen("MediaSession.setMetadata observer") { registration?.close() }
        return context.hooks.observe(method, object : PluginObserver {
            override fun after(call: PluginObservation) = guard.run(Unit) { observed(call) }
            private fun observed(call: PluginObservation) {
                val metadata = call.arguments.firstOrNull() as? MediaMetadata ?: return
                if (MediaNotificationLyricBridge.isPatchedMetadata(metadata)) return
                val key = coverKey(
                    mediaId = metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID),
                    album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM),
                    albumArtist = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                        ?: metadata.getString(MediaMetadata.METADATA_KEY_ARTIST),
                )
                val art: Any? = metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                    ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)
                    ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
                    ?: metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)?.takeIf { it.isNotBlank() }
                    ?: metadata.getString(MediaMetadata.METADATA_KEY_ART_URI)?.takeIf { it.isNotBlank() }
                    ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)?.takeIf { it.isNotBlank() }
                if (art == null || key == null) return
                pipeline.submit(key, art)
            }
        }).also { registration = it }
    }

    companion object {
        /** Album + artist identify a cover across tracks of one album; the media id is the fallback. */
        fun coverKey(mediaId: String?, album: String?, albumArtist: String?): String? = when {
            !album.isNullOrBlank() -> "album:$album|${albumArtist.orEmpty()}"
            !mediaId.isNullOrBlank() -> "id:$mediaId"
            else -> null
        }
    }
}
