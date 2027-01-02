package dev.kifranei.ampp.media

import android.media.MediaMetadata
import android.media.session.MediaSession
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * 媒体通知歌词桥接（恢复自历史提交 `2a80165^` 并精简冗余局部变量）：
 * 将当前歌词写入正在活跃的 [MediaSession] 标题（次要歌词写入歌手），
 * 供蓝牙设备、车机及系统媒体中心展示；全程 fail-open。
 */
internal class MediaNotificationLyricBridge : LiveLyricSink {
    companion object {
        const val MIN_PATCH_INTERVAL_MS = 750L
        const val MARKER_KEY = "ampp.lyric.marker"

        /** 识别由本桥接写入的回声 metadata，避免污染歌词/封面/词幕监听。 */
        fun isPatchedMetadata(metadata: MediaMetadata?): Boolean =
            metadata?.getString(MARKER_KEY) == "1"

        /** 计算距下次允许 patch 的等待毫秒数。 */
        internal fun patchDelayMs(lastPatchElapsedMs: Long, nowElapsedMs: Long): Long =
            if (lastPatchElapsedMs == Long.MIN_VALUE) 0L
            else (MIN_PATCH_INTERVAL_MS - (nowElapsedMs - lastPatchElapsedMs)).coerceAtLeast(0L)
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var enabled = false
    @Volatile private var session: MediaSession? = null
    @Volatile private var baseMetadata: MediaMetadata? = null
    private var lastPayload: Pair<String?, String?>? = null
    private var lastPatchElapsedMs = Long.MIN_VALUE
    private var applyingPatch = false
    private var pending: Runnable? = null

    fun setEnabled(value: Boolean) {
        if (enabled == value) return
        enabled = value
        if (!value) restore() else lastPayload = null
    }

    fun attachSession(owner: MediaSession?, metadata: MediaMetadata?) {
        if (owner == null) return
        if (applyingPatch) return
        if (isPatchedMetadata(metadata)) return
        session = owner
        if (metadata != null) baseMetadata = metadata
        if (enabled) lastPayload = null
    }

    override fun onLyric(song: LiveLyricSongMeta?, line: LiveLyricLine?, positionMs: Long, playing: Boolean) {
        if (!enabled) return
        if (!playing || line == null || line.text.isBlank()) {
            restore()
            return
        }
        patch(line.text, line.secondary)
    }

    private fun patch(text: String, secondary: String?) {
        val payload = text to secondary
        if (payload == lastPayload) return
        val wait = patchDelayMs(lastPatchElapsedMs, SystemClock.elapsedRealtime())
        pending?.let(main::removeCallbacks)
        if (wait > 0L) {
            val task = Runnable {
                pending = null
                applyPatch(text, secondary)
            }
            pending = task
            main.postDelayed(task, wait)
            return
        }
        applyPatch(text, secondary)
    }

    private fun applyPatch(text: String, secondary: String?) {
        val owner = session ?: return
        val base = baseMetadata ?: return
        val payload = text to secondary
        if (payload == lastPayload) return
        try {
            val builder = MediaMetadata.Builder(base)
            builder.putString(MediaMetadata.METADATA_KEY_TITLE, text)
            if (!secondary.isNullOrBlank()) {
                builder.putString(MediaMetadata.METADATA_KEY_ARTIST, secondary)
            }
            builder.putString(MARKER_KEY, "1")
            val patched = builder.build()
            applyingPatch = true
            owner.setMetadata(patched)
            lastPayload = payload
            lastPatchElapsedMs = SystemClock.elapsedRealtime()
        } catch (error: Throwable) {
            MediaRuntime.log("media notification lyric patch failed", error)
        } finally {
            applyingPatch = false
        }
    }

    fun restore() {
        pending?.let(main::removeCallbacks)
        pending = null
        if (lastPayload == null) return
        lastPayload = null
        val owner = session ?: return
        val base = baseMetadata ?: return
        try {
            applyingPatch = true
            owner.setMetadata(base)
        } catch (error: Throwable) {
            MediaRuntime.log("media notification lyric restore failed", error)
        } finally {
            applyingPatch = false
        }
    }

    fun destroy() {
        pending?.let(main::removeCallbacks)
        restore()
        session = null
        baseMetadata = null
    }
}
