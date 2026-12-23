package dev.kifranei.ampp.media

import android.content.Context
import cn.lyric.getter.api.API
import cn.lyric.getter.api.data.ExtraData

/**
 * Lyric Getter API bridge adapted from Halcyon's LyricGetterBridge.
 * 直接使用打包进 code.jar 的 Lyric-Getter-Api：`API.sendLyric(String, ExtraData)` / `clearLyric()`
 * 为空实现，由 Lyric Getter 模块 Hook 后转发；`hasEnable` 仅在模块已接管时为 true。
 * 所有调用保持 runCatching 兜底，fail-open。
 */
internal class LyricGetterBridge internal constructor(private val packageName: String) : LiveLyricSink {
    constructor(context: Context) : this(context.packageName)

    @Volatile private var enabled = false
    private var lastPayload: String? = null
    private val api: API? = runCatching { API() }
        .onFailure { MediaRuntime.log("Lyric Getter API init failed", it) }
        .getOrNull()

    fun setEnabled(value: Boolean) {
        enabled = value
        lastPayload = null
        if (!value) clearLyric()
    }

    /** SDK 类是否已随插件加载。 */
    fun isSdkLoaded(): Boolean = api != null

    /** Lyric Getter 模块是否已 Hook 本进程的 API（接收端就绪）。 */
    fun isReceiverReady(): Boolean = api?.let { runCatching { it.hasEnable }.getOrDefault(false) } == true

    override fun onLyric(song: LiveLyricSongMeta?, line: LiveLyricLine?, positionMs: Long, playing: Boolean) {
        if (!enabled) return
        if (!playing || line == null) {
            clearLyric()
            return
        }
        sendLyric(line)
    }

    fun sendLyric(line: LiveLyricLine) {
        val receiver = api ?: return
        if (!enabled) return
        val text = line.text.trim().takeIf { it.isNotBlank() && !it.isMusicSymbolOnly() } ?: return
        val payload = "${line.beginMs}:$text"
        if (payload == lastPayload) return
        lastPayload = payload
        runCatching {
            val extra = ExtraData().apply {
                packageName = this@LyricGetterBridge.packageName
                base64Icon = ""
                useOwnMusicController = false
                delay = (line.endMs - line.beginMs).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
            }
            receiver.sendLyric(text, extra)
        }.onFailure {
            MediaRuntime.log("Lyric Getter send failed", it)
            lastPayload = null
        }
    }

    fun clearLyric() {
        lastPayload = null
        val receiver = api ?: return
        runCatching { receiver.clearLyric() }
    }

    private fun String.isMusicSymbolOnly(): Boolean =
        all { char ->
            char.isWhitespace() ||
                char in setOf('♪', '♫', '♬', '♩', '♭', '♯', '♮') ||
                Character.UnicodeBlock.of(char) == Character.UnicodeBlock.MUSICAL_SYMBOLS
        }

    fun destroy() = clearLyric()
}
