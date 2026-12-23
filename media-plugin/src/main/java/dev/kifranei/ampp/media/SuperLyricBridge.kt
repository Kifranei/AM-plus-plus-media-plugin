package dev.kifranei.ampp.media

import android.os.SystemClock
import com.hchen.superlyricapi.Publisher
import com.hchen.superlyricapi.SuperLyric
import com.hchen.superlyricapi.model.Line
import com.hchen.superlyricapi.model.Lyric
import com.hchen.superlyricapi.model.Word
import dev.kifranei.ampp.media.LiveLyricIndexer.toLiveLine
import io.github.proify.lyricon.lyric.model.Song

/**
 * SuperLyric 发布端：直接使用打包进 code.jar 的 SuperLyricApi（`SuperLyric.publisher()`）。
 * 每首歌只 publish 一次整首歌词（含逐字时间戳、翻译与音译），播放进度由 SuperLyric 服务端
 * 跟随系统 MediaSession。接收端未就绪（SERVICE_UNAVAILABLE）时按指数退避静默重试，fail-open。
 */
internal class SuperLyricBridge(
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val publisher: () -> Publisher = SuperLyric::publisher,
) : LiveLyricSink {
    @Volatile private var enabled = false
    /** 已交给服务端（或已确认无法投递）的曲目 key，避免重复 publish。 */
    private var publishedKey: String? = null
    /** 等待接收端就绪后重试的整首歌词。 */
    private var pending: Pair<String, Lyric>? = null
    /** 最近一次成功交给服务端的曲目 id；非空表示需要 clear()。 */
    private var publishedId: String? = null
    private var consecutiveFailures = 0
    private var retryAfterElapsedMs = 0L
    private var transientRetries = 0
    /** 跨曲目保留，避免未安装 SuperLyric 服务时每次切歌都重复刷日志。 */
    private var serviceUnavailableLogged = false

    fun setEnabled(value: Boolean) {
        if (enabled == value) return
        enabled = value
        resetRetry()
        if (!value) {
            serviceUnavailableLogged = false
            clear()
        }
    }

    /** SDK 类是否已随插件加载（打包缺失时为 false）。 */
    fun isSdkLoaded(): Boolean = runCatching {
        Class.forName("com.hchen.superlyricapi.SuperLyric", false, SuperLyricBridge::class.java.classLoader)
    }.isSuccess

    /** SuperLyric 接收端服务是否已在系统中注册。 */
    fun isServiceReady(): Boolean = isSdkLoaded() && runCatching { SuperLyric.isAvailable() }.getOrDefault(false)

    /** 曲目或歌词变化时调用；整首歌词去重后 publish。 */
    fun onSong(meta: LiveLyricSongMeta?, song: Song?) {
        if (!enabled) return
        val resolvedMeta = if (meta != null && meta.durationMs <= 0L && (song?.duration ?: 0L) > 0L) {
            meta.copy(durationMs = song!!.duration)
        } else {
            meta
        }
        val lines = song?.lyrics.orEmpty().map { it.toLiveLine() }
        val built = runCatching { document(resolvedMeta, lines) }
            .onFailure { MediaRuntime.log("SuperLyric document build failed", it) }
            .getOrNull()
        if (built == null) {
            pending = null
            // 切到无歌词（或无元数据）的曲目时撤下上一首，避免接收端残留旧歌词。
            if (resolvedMeta?.id == null || resolvedMeta.id != publishedId) clear()
            return
        }
        if (built.first == publishedKey || built.first == pending?.first) return
        pending = built
        // 切歌仅重置退避计数与瞬时重试，保留 serviceUnavailableLogged 防止每次切歌刷屏。
        resetRetry()
        flush()
    }

    override fun onLyric(song: LiveLyricSongMeta?, line: LiveLyricLine?, positionMs: Long, playing: Boolean) {
        // 播放状态由服务端跟随 MediaSession；这里只在播放中为未就绪的接收端做退避重试。
        if (enabled && playing && pending != null) flush()
    }

    private fun flush() {
        val (key, lyric) = pending ?: return
        if (!enabled || clock() < retryAfterElapsedMs) return
        val result = runCatching { publisher().publish(lyric) }.getOrElse {
            recordFailure("publish", it)
            return
        }
        when (result) {
            Publisher.PublishResult.OK -> {
                publishedKey = key
                pending = null
                publishedId = lyric.id
                resetRetry()
                serviceUnavailableLogged = false
            }
            Publisher.PublishResult.SERVICE_UNAVAILABLE -> {
                recordServiceUnavailable()
            }
            Publisher.PublishResult.REJECTED_TRACK_MISMATCH,
            Publisher.PublishResult.REJECTED_NOT_REGISTERED -> {
                // MediaSession.setMetadata 与服务端状态同步可能存在异步时差，允许最多 3 次短延迟重试。
                if (transientRetries < MAX_TRANSIENT_RETRIES) {
                    transientRetries++
                    retryAfterElapsedMs = clock() + TRANSIENT_RETRY_DELAY_MS
                } else {
                    publishedKey = key
                    pending = null
                    transientRetries = 0
                    MediaRuntime.log("SuperLyric publish rejected after retries: $result")
                }
            }
            else -> {
                // 被服务端拒绝（数据过大/格式/配额等）：本曲不再重试，避免刷屏。
                publishedKey = key
                pending = null
                transientRetries = 0
                MediaRuntime.log("SuperLyric publish rejected: $result")
            }
        }
    }

    private fun clear() {
        pending = null
        publishedKey = null
        if (publishedId == null) return
        publishedId = null
        runCatching { publisher().clear() }
    }

    private fun recordServiceUnavailable() {
        consecutiveFailures++
        val exp = (consecutiveFailures - 1).coerceIn(0, 4)
        val delay = (30_000L * (1L shl exp)).coerceAtMost(5 * 60_000L)
        retryAfterElapsedMs = clock() + delay
        if (!serviceUnavailableLogged) {
            serviceUnavailableLogged = true
            MediaRuntime.log("SuperLyric service unavailable; retry with backoff")
        }
    }

    private fun recordFailure(op: String, cause: Throwable? = null) {
        consecutiveFailures++
        val exp = (consecutiveFailures - 1).coerceIn(0, 4)
        val delay = (30_000L * (1L shl exp)).coerceAtMost(5 * 60_000L)
        retryAfterElapsedMs = clock() + delay
        // 只记录首次失败，后续退避静默，避免日志刷屏。
        if (consecutiveFailures == 1) MediaRuntime.log("SuperLyric $op; retry with backoff", cause)
    }

    private fun resetRetry() {
        consecutiveFailures = 0
        retryAfterElapsedMs = 0L
        transientRetries = 0
    }

    fun destroy() {
        serviceUnavailableLogged = false
        clear()
        resetRetry()
    }

    companion object {
        internal const val MAX_TRANSIENT_RETRIES = 3
        internal const val TRANSIENT_RETRY_DELAY_MS = 1_500L

        /** 构建整首歌词文档；返回 (去重 key, Lyric)，数据不足时返回 null。 */
        fun document(meta: LiveLyricSongMeta?, lines: List<LiveLyricLine>): Pair<String, Lyric>? {
            val id = meta?.id?.takeIf { it.isNotBlank() } ?: return null
            val title = meta.title?.takeIf { it.isNotBlank() } ?: return null
            if (lines.isEmpty()) return null
            val sorted = lines.sortedBy { it.beginMs }
            fun build(withWords: Boolean) = Lyric(
                id, title, meta.artist.orEmpty(), "", meta.durationMs.coerceAtLeast(0L),
                sorted.map { line ->
                    val start = line.beginMs.coerceAtLeast(0L)
                    Line(
                        line.text, start, line.endMs.coerceAtLeast(start),
                        if (withWords) line.words.sortedBy { it.beginMs }
                            .map { Word(it.text, it.beginMs.coerceAtLeast(0L), it.endMs.coerceAtLeast(it.beginMs.coerceAtLeast(0L))) }
                            .takeIf { it.isNotEmpty() } else null,
                        line.translation, line.pronunciation,
                    )
                },
            )
            // 逐字数据未通过 SDK 校验时退化为逐行，保证歌词仍能投递。
            val lyric = runCatching { build(withWords = true) }.getOrElse { build(withWords = false) }
            val key = "$id:${sorted.size}:${sorted.first().beginMs}:${sorted.last().endMs}:${sorted.hashCode()}"
            return key to lyric
        }
    }
}
