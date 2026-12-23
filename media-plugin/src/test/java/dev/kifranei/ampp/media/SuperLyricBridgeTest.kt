package dev.kifranei.ampp.media

import com.hchen.superlyricapi.Publisher
import com.hchen.superlyricapi.model.Lyric
import io.github.proify.lyricon.lyric.model.RichLyricLine
import io.github.proify.lyricon.lyric.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SuperLyricBridgeTest {
    private val meta = LiveLyricSongMeta(id = "1001", title = "Song", artist = null, durationMs = 180_000L)

    private fun line(
        text: String,
        begin: Long,
        end: Long,
        words: List<LiveLyricWord> = emptyList(),
        translation: String? = null,
        pronunciation: String? = null,
    ) = LiveLyricLine(text, translation, pronunciation, begin, end, words)

    private fun song(id: String, duration: Long, text: String = "你好世界"): Song = Song(
        id = id,
        name = "Song $id",
        artist = "Artist",
        duration = duration,
        lyrics = listOf(RichLyricLine(text = text, begin = 0L, end = 1_000L)),
    )

    private class FakePublisher(private val results: MutableList<Publisher.PublishResult>) : Publisher {
        val published = mutableListOf<Lyric>()
        var clears = 0

        override fun publish(lyric: Lyric): Publisher.PublishResult {
            published += lyric
            return if (results.size > 1) results.removeAt(0) else results.first()
        }

        override fun clear() {
            clears++
        }
    }

    @Test fun `document carries whole lyric, word timings, translation and phonetic`() {
        val lines = listOf(
            line("下一句", 900, 2000),
            line(
                "你好世界", 0, 900,
                listOf(LiveLyricWord("世界", 400, 900), LiveLyricWord("你好", 0, 400)),
                translation = "Hello World",
                pronunciation = "Ni Hao Shi Jie",
            ),
        )
        val (_, lyric) = SuperLyricBridge.document(meta, lines)!!
        assertEquals("1001", lyric.id)
        assertEquals("Song", lyric.title)
        assertEquals("", lyric.artist)
        assertEquals(180_000L, lyric.duration)
        assertEquals(listOf("你好世界", "下一句"), lyric.lines.map { it.text })
        val first = lyric.lines.first()
        assertEquals(listOf("你好", "世界"), first.words!!.map { it.text })
        assertEquals(listOf(0L, 400L), first.words!!.map { it.start })
        assertEquals("Hello World", first.translation)
        assertEquals("Ni Hao Shi Jie", first.phonetic)
        assertNull(lyric.lines.last().words?.takeIf { it.isNotEmpty() })
    }

    @Test fun `missing id, title or lines produce no document`() {
        val lines = listOf(line("a", 0, 100))
        assertNull(SuperLyricBridge.document(null, lines))
        assertNull(SuperLyricBridge.document(meta.copy(id = " "), lines))
        assertNull(SuperLyricBridge.document(meta.copy(title = null), lines))
        assertNull(SuperLyricBridge.document(meta, emptyList()))
    }

    @Test fun `dedupe key changes with lyric content`() {
        val a = SuperLyricBridge.document(meta, listOf(line("a", 0, 100)))!!.first
        val b = SuperLyricBridge.document(meta, listOf(line("a", 0, 100, translation = "x")))!!.first
        assertEquals(a, SuperLyricBridge.document(meta, listOf(line("a", 0, 100)))!!.first)
        assertNotEquals(a, b)
    }

    @Test fun `onSong falls back to song duration when metadata duration is missing`() {
        var now = 0L
        val fake = FakePublisher(mutableListOf(Publisher.PublishResult.OK))
        val bridge = SuperLyricBridge(clock = { now }, publisher = { fake })
        bridge.setEnabled(true)
        bridge.onSong(meta.copy(durationMs = 0L), song("1001", duration = 215_000L))
        assertEquals(1, fake.published.size)
        assertEquals(215_000L, fake.published.first().duration)
    }

    @Test fun `service unavailable backs off 30s and 60s then publishes when service recovers`() {
        var now = 0L
        val fake = FakePublisher(
            mutableListOf(
                Publisher.PublishResult.SERVICE_UNAVAILABLE,
                Publisher.PublishResult.SERVICE_UNAVAILABLE,
                Publisher.PublishResult.OK,
            ),
        )
        val bridge = SuperLyricBridge(clock = { now }, publisher = { fake })
        bridge.setEnabled(true)
        val track = song("1001", duration = 180_000L)
        val sampleLine = line("你好世界", 0L, 1_000L)

        bridge.onSong(meta, track)
        assertEquals(1, fake.published.size)

        now = 29_999L
        bridge.onLyric(meta, sampleLine, 500L, playing = true)
        assertEquals(1, fake.published.size)

        now = 30_000L
        bridge.onLyric(meta, sampleLine, 600L, playing = true)
        assertEquals(2, fake.published.size)

        now = 89_999L
        bridge.onLyric(meta, sampleLine, 700L, playing = true)
        assertEquals(2, fake.published.size)

        now = 90_000L
        bridge.onLyric(meta, sampleLine, 800L, playing = true)
        assertEquals(3, fake.published.size)

        // 成功后不应再次重复发布。
        now = 200_000L
        bridge.onLyric(meta, sampleLine, 900L, playing = true)
        assertEquals(3, fake.published.size)
    }

    @Test fun `rejected track mismatch retries after 1_5s and succeeds`() {
        var now = 0L
        val fake = FakePublisher(
            mutableListOf(
                Publisher.PublishResult.REJECTED_TRACK_MISMATCH,
                Publisher.PublishResult.OK,
            ),
        )
        val bridge = SuperLyricBridge(clock = { now }, publisher = { fake })
        bridge.setEnabled(true)
        val sampleLine = line("你好世界", 0L, 1_000L)

        bridge.onSong(meta, song("1001", duration = 180_000L))
        assertEquals(1, fake.published.size)

        now = 1_499L
        bridge.onLyric(meta, sampleLine, 100L, playing = true)
        assertEquals(1, fake.published.size)

        now = 1_500L
        bridge.onLyric(meta, sampleLine, 200L, playing = true)
        assertEquals(2, fake.published.size)
    }

    @Test fun `rejected track mismatch stops after 3 transient retries`() {
        var now = 0L
        val fake = FakePublisher(mutableListOf(Publisher.PublishResult.REJECTED_TRACK_MISMATCH))
        val bridge = SuperLyricBridge(clock = { now }, publisher = { fake })
        bridge.setEnabled(true)
        val sampleLine = line("你好世界", 0L, 1_000L)

        bridge.onSong(meta, song("1001", duration = 180_000L))
        assertEquals(1, fake.published.size)
        repeat(3) { step ->
            now = (step + 1) * 1_500L
            bridge.onLyric(meta, sampleLine, now, playing = true)
        }
        assertEquals(4, fake.published.size)

        now = 10_000L
        bridge.onLyric(meta, sampleLine, now, playing = true)
        assertEquals(4, fake.published.size)
    }

    @Test fun `payload too large stops retrying immediately`() {
        var now = 0L
        val fake = FakePublisher(mutableListOf(Publisher.PublishResult.PAYLOAD_TOO_LARGE))
        val bridge = SuperLyricBridge(clock = { now }, publisher = { fake })
        bridge.setEnabled(true)

        bridge.onSong(meta, song("1001", duration = 180_000L))
        assertEquals(1, fake.published.size)

        now = 120_000L
        bridge.onLyric(meta, line("你好世界", 0L, 1_000L), 500L, playing = true)
        assertEquals(1, fake.published.size)
    }

    @Test fun `switching to song without lyrics and destroy invoke clear`() {
        var now = 0L
        val fake = FakePublisher(mutableListOf(Publisher.PublishResult.OK))
        val bridge = SuperLyricBridge(clock = { now }, publisher = { fake })
        bridge.setEnabled(true)

        bridge.onSong(meta, song("1001", duration = 180_000L))
        bridge.onSong(meta.copy(id = "1002", title = "Instrumental"), Song(id = "1002", name = "Instrumental", lyrics = emptyList()))
        assertEquals(1, fake.clears)

        bridge.onSong(meta.copy(id = "1003", title = "Next"), song("1003", duration = 180_000L))
        bridge.destroy()
        assertEquals(2, fake.clears)
    }

    @Test fun `lyric getter bridge loads sdk and stays fail open without receiver`() {
        val bridge = LyricGetterBridge("com.apple.android.music")
        assertTrue(bridge.isSdkLoaded())
        assertFalse(bridge.isReceiverReady())
        bridge.setEnabled(true)
        bridge.sendLyric(line("♪ ♫", 0L, 1_000L))
        bridge.sendLyric(line("你好世界", 1_000L, 2_000L))
        bridge.clearLyric()
    }
}
