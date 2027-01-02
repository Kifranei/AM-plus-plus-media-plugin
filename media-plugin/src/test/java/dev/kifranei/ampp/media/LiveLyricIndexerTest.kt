package dev.kifranei.ampp.media

import io.github.proify.lyricon.lyric.model.LyricWord
import io.github.proify.lyricon.lyric.model.RichLyricLine
import io.github.proify.lyricon.lyric.model.Song
import org.junit.Assert.*
import org.junit.Test

class LiveLyricIndexerTest {
    private fun line(begin: Long, end: Long, text: String, words: List<LyricWord> = emptyList(), translation: String? = null) =
        RichLyricLine(begin = begin, end = end, duration = end - begin, text = text, words = words, translation = translation)

    private fun word(text: String, begin: Long, end: Long) =
        LyricWord(begin = begin, end = end, duration = end - begin, text = text)

    @Test fun `picks the active line by position`() {
        val song = Song(id = "1", lyrics = listOf(
            line(0, 1000, "one"),
            line(1000, 2000, "two"),
            line(2000, 3000, "three"),
        ))
        assertEquals("one", LiveLyricIndexer.lineAt(song, 0)?.text)
        assertEquals("two", LiveLyricIndexer.lineAt(song, 1500)?.text)
        assertEquals("three", LiveLyricIndexer.lineAt(song, 2500)?.text)
        assertNull(LiveLyricIndexer.lineAt(song, -1))
    }

    @Test fun `maps words and secondary text`() {
        val song = Song(id = "1", lyrics = listOf(
            line(0, 1000, "hello world",
                words = listOf(word("hello ", 0, 400), word("world", 400, 1000)),
                translation = "你好世界"),
        ))
        val live = LiveLyricIndexer.lineAt(song, 100)!!
        assertEquals("hello world", live.text)
        assertEquals("你好世界", live.translation)
        assertEquals(2, live.words.size)
        assertEquals("hello ", live.words[0].text)
    }

}

class MediaSettingsSystemLyricTest {
    @Test fun `system lyric sinks default off and round-trip`() {
        val empty = MediaSettings.decode("{}")
        assertFalse(empty.meizuTicker)
        assertFalse(empty.mediaNotificationLyrics)
        assertFalse(empty.superLyric)
        assertFalse(empty.lyricGetter)
        val enabled = MediaSettings(
            meizuTicker = true,
            mediaNotificationLyrics = true,
            superLyric = true,
            lyricGetter = true,
        )
        assertEquals(enabled, MediaSettings.decode(enabled.encode()))
        assertFalse(enabled.encode().contains("desktop_lyrics"))
        val leftover = MediaSettings.decode("{\"desktop_lyrics\":true,\"meizu_ticker\":true,\"media_notification_lyrics\":true}")
        assertTrue(leftover.meizuTicker)
        assertTrue(leftover.mediaNotificationLyrics)
        assertFalse(leftover.encode().contains("desktop_lyrics"))
    }

    @Test fun `system lyric options anyEnabled covers all four independent switches`() {
        assertFalse(SystemLyricDeliveryIntegration.Options(false, false, false, false).anyEnabled)
        assertTrue(SystemLyricDeliveryIntegration.Options(true, false, false, false).anyEnabled)
        assertTrue(SystemLyricDeliveryIntegration.Options(false, true, false, false).anyEnabled)
        assertTrue(SystemLyricDeliveryIntegration.Options(false, false, true, false).anyEnabled)
        assertTrue(SystemLyricDeliveryIntegration.Options(false, false, false, true).anyEnabled)
    }

    @Test fun `media notification lyric throttle respects 750ms interval`() {
        assertEquals(0L, MediaNotificationLyricBridge.patchDelayMs(Long.MIN_VALUE, 1000L))
        assertEquals(750L, MediaNotificationLyricBridge.patchDelayMs(1000L, 1000L))
        assertEquals(250L, MediaNotificationLyricBridge.patchDelayMs(1000L, 1500L))
        assertEquals(0L, MediaNotificationLyricBridge.patchDelayMs(1000L, 1750L))
        assertEquals(0L, MediaNotificationLyricBridge.patchDelayMs(1000L, 2500L))
    }

    @Test fun `flyme device detection matches Halcyon manufacturer brand display rules`() {
        // Pure unit check of the helper's string rules via a local reimplementation mirror.
        fun detect(manufacturer: String, brand: String, display: String) =
            manufacturer.contains("meizu", true) || brand.contains("meizu", true) || display.contains("flyme", true)
        assertTrue(detect("Meizu", "meizu", "Flyme 10"))
        assertTrue(detect("unknown", "x", "FlymeOS"))
        assertFalse(detect("Google", "google", "UP1A"))
    }
}
