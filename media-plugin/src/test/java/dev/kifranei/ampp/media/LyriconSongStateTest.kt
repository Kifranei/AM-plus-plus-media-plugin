package dev.kifranei.ampp.media

import io.github.proify.lyricon.lyric.model.LyricWord
import io.github.proify.lyricon.lyric.model.RichLyricLine
import io.github.proify.lyricon.lyric.model.Song
import org.junit.Assert.*
import org.junit.Test

class LyriconSongStateTest {
    @Test fun `subtitle follows live switches and restores cached translation without reloading`() {
        val output = mutableListOf<Song?>()
        val state = LyriconSongState(output::add)
        val native = Song(id = "1", lyrics = listOf(RichLyricLine(
            text = "Hello", translation = "你好", roma = "hello",
            secondary = "backing", isAlignedRight = true,
        )))
        state.metadata(Song(id = "1"))
        state.lyrics(native, installed = true)
        assertNull(output.last()?.lyrics?.single()?.translation)
        state.auxiliary(LyriconAuxiliarySelection(translation = true))
        assertEquals("你好", output.last()?.lyrics?.single()?.translation)
        state.auxiliary(LyriconAuxiliarySelection())
        assertNull(output.last()?.lyrics?.single()?.translation)
        state.auxiliary(LyriconAuxiliarySelection(pronunciation = true))
        assertEquals("hello", output.last()?.lyrics?.single()?.translation)
        assertNull(output.last()?.lyrics?.single()?.roma)
        state.auxiliary(LyriconAuxiliarySelection(translation = true, pronunciation = true))
        assertEquals("你好", output.last()?.lyrics?.single()?.translation)
        assertTrue(output.last()?.lyrics?.single()?.isAlignedRight == true)
        assertEquals("backing", output.last()?.lyrics?.single()?.secondary)
        assertEquals("你好", native.lyrics?.single()?.translation)
        assertEquals("hello", native.lyrics?.single()?.roma)
    }

    @Test fun `selected pronunciation fills a line without translation and hidden words stay hidden`() {
        val stateOutput = mutableListOf<Song?>()
        val state = LyriconSongState(stateOutput::add)
        state.auxiliary(LyriconAuxiliarySelection(translation = true, pronunciation = true))
        state.metadata(Song(id = "1"))
        state.lyrics(Song(id = "1", lyrics = listOf(RichLyricLine(text = "字", roma = "zi",
            translationWords = listOf(LyricWord(text = "stale"))))))
        assertEquals("zi", stateOutput.last()?.lyrics?.single()?.normalize()?.translation)
        state.auxiliary(LyriconAuxiliarySelection())
        assertNull(stateOutput.last()?.lyrics?.single()?.normalize()?.translation)
        state.metadata(Song(id = "2"))
        assertTrue(stateOutput.last()?.lyrics.isNullOrEmpty())
    }

    @Test fun `new lyric replacement cannot borrow subtitles from an earlier version`() {
        var now = 1_000L
        val output = mutableListOf<Song?>()
        val state = LyriconSongState({ now }, output::add)
        state.auxiliary(LyriconAuxiliarySelection(translation = true))
        state.metadata(Song(id = "1"))
        state.lyrics(Song(id = "1", lyrics = listOf(RichLyricLine(text = "old", translation = "旧"))), installed = true)
        // Genuine replacement after the install race window.
        now += LyriconSongState.RACE_WINDOW_MS + 100L
        state.lyrics(lyrics("1", "replacement"), installed = true)
        assertEquals("replacement", output.last()?.lyrics?.single()?.text)
        assertNull(output.last()?.lyrics?.single()?.translation)
    }

    private fun lyrics(id: String, text: String) = Song(id = id, duration = 3000,
        lyrics = listOf(RichLyricLine(begin = 0, end = 3000, text = text)))

    private fun richLyrics(id: String, text: String, translation: String? = "译文") = Song(
        id = id,
        duration = 3000,
        lyrics = listOf(
            RichLyricLine(
                begin = 0,
                end = 3000,
                text = text,
                translation = translation,
                words = listOf(LyricWord(text = text, begin = 0, end = 3000, duration = 3000)),
            )
        ),
    )

    @Test fun `late previous track lyrics cannot overwrite the current track`() {
        val output = mutableListOf<Song?>()
        val state = LyriconSongState(output::add)
        state.metadata(Song(id = "1", name = "One"))
        state.metadata(Song(id = "2", name = "Two"))
        state.lyrics(lyrics("1", "old"))
        assertEquals(2, output.size)
        assertEquals("2", output.last()?.id)
        state.lyrics(lyrics("2", "new"))
        assertEquals("new", output.last()?.lyrics?.single()?.text)
        assertEquals("Two", output.last()?.name)
    }

    @Test fun `lyrics arriving before metadata are cached and restored on reconnect`() {
        val output = mutableListOf<Song?>()
        val state = LyriconSongState(output::add)
        state.lyrics(lyrics("1", "ready"))
        assertTrue(output.isEmpty())
        assertTrue(state.metadata(Song(id = "1", artist = "Artist")))
        assertTrue(state.hasLyrics)
        assertEquals(3000L, output.last()?.duration)
        assertFalse(state.metadata(Song(id = "1", artist = "Corrected")))
        assertEquals("ready", output.last()?.lyrics?.single()?.text)
        assertEquals("Corrected", output.last()?.artist)
        val count = output.size
        state.lyrics(lyrics("1", "ready"))
        assertEquals(count, output.size)
        state.metadata(null)
        assertNull(output.last())
        state.lyrics(lyrics("1", "late"))
        assertNull(output.last())
    }

    @Test fun `older tracks are evicted from the bounded lyric cache`() {
        val output = mutableListOf<Song?>()
        val state = LyriconSongState(output::add)
        for (id in 1..17) state.lyrics(lyrics(id.toString(), "track"))
        state.metadata(Song(id = "1"))
        assertFalse(state.hasLyrics)
        state.metadata(Song(id = "17"))
        assertTrue(state.hasLyrics)
    }

    @Test fun `installed AM replacement wins over a late official download`() {
        val output = mutableListOf<Song?>()
        val state = LyriconSongState(output::add)
        state.metadata(Song(id = "1"))
        state.lyrics(lyrics("1", "manual"), installed = true)
        state.lyrics(lyrics("1", "official"))
        assertEquals("manual", output.last()?.lyrics?.single()?.text)
        state.lyrics(lyrics("1", "updated translation"), installed = true)
        assertEquals("updated translation", output.last()?.lyrics?.single()?.text)
    }

    @Test fun `ui lyric refresh updates status bar even after initial install`() {
        var now = 1_000L
        val output = mutableListOf<Song?>()
        val state = LyriconSongState({ now }, output::add)
        state.auxiliary(LyriconAuxiliarySelection(translation = true))
        state.metadata(Song(id = "1"))
        state.lyrics(lyrics("1", "old native"), LyriconLyricSource.INSTALLED)
        assertEquals("old native", output.last()?.lyrics?.single()?.text)

        now += 500L
        state.lyrics(richLyrics("1", "plugin updated", "插件新翻译"), LyriconLyricSource.UI_BUILD)
        assertEquals("plugin updated", output.last()?.lyrics?.single()?.text)
        assertEquals("插件新翻译", output.last()?.lyrics?.single()?.translation)
    }

    @Test fun `short-window plain lyric race cannot downgrade rich lyrics`() {
        var now = 10_000L
        val output = mutableListOf<Song?>()
        val state = LyriconSongState({ now }, output::add)
        state.auxiliary(LyriconAuxiliarySelection(translation = true))
        state.metadata(Song(id = "6813022243"))

        state.lyrics(richLyrics("6813022243", "rich updated", "新版翻译"), LyriconLyricSource.UI_BUILD)
        assertEquals("rich updated", output.last()?.lyrics?.single()?.text)

        // 5ms later: stale native plain lyrics arrive from requestModel, UI_BUILD, or INSTALLED
        now += 5L
        state.lyrics(lyrics("6813022243", "stale native req"), LyriconLyricSource.REQUEST_MODEL)
        state.lyrics(lyrics("6813022243", "stale native ui"), LyriconLyricSource.UI_BUILD)
        state.lyrics(lyrics("6813022243", "stale native inst"), LyriconLyricSource.INSTALLED)
        assertEquals("rich updated", output.last()?.lyrics?.single()?.text)
        assertEquals("新版翻译", output.last()?.lyrics?.single()?.translation)

        // After the race window, a genuine UI update is accepted
        now += LyriconSongState.RACE_WINDOW_MS + 100L
        state.lyrics(lyrics("6813022243", "later manual plain"), LyriconLyricSource.UI_BUILD)
        assertEquals("later manual plain", output.last()?.lyrics?.single()?.text)
    }

    @Test fun `requestModel cannot overwrite ui build lyrics even after race window`() {
        var now = 20_000L
        val output = mutableListOf<Song?>()
        val state = LyriconSongState({ now }, output::add)
        state.metadata(Song(id = "1"))
        state.lyrics(lyrics("1", "ui version"), LyriconLyricSource.UI_BUILD)

        now += LyriconSongState.RACE_WINDOW_MS + 5_000L
        state.lyrics(richLyrics("1", "late requestModel"), LyriconLyricSource.REQUEST_MODEL)
        assertEquals("ui version", output.last()?.lyrics?.single()?.text)
    }

    @Test fun `ui build without translation cannot strip translation from installed lyrics even after race window`() {
        var now = 30_000L
        val output = mutableListOf<Song?>()
        val state = LyriconSongState({ now }, output::add)
        state.auxiliary(LyriconAuxiliarySelection(translation = true))
        state.metadata(Song(id = "6786665722"))

        state.lyrics(richLyrics("6786665722", "prophecy line", "预言译文"), LyriconLyricSource.INSTALLED)
        assertEquals("预言译文", output.last()?.lyrics?.single()?.translation)

        // 3.5s later (outside race window): UI_BUILD arrives with word timing but translated=0
        now += 3_500L
        state.lyrics(richLyrics("6786665722", "prophecy line", translation = null), LyriconLyricSource.UI_BUILD)
        assertEquals("预言译文", output.last()?.lyrics?.single()?.translation)
        assertEquals(LyriconLyricSource.INSTALLED, state.currentSource)
    }

    @Test fun `transient installed snapshot without translation for same text cannot wipe existing translation`() {
        var now = 40_000L
        val output = mutableListOf<Song?>()
        val state = LyriconSongState({ now }, output::add)
        state.auxiliary(LyriconAuxiliarySelection(translation = true))
        state.metadata(Song(id = "6786665722"))

        state.lyrics(richLyrics("6786665722", "prophecy line", "预言译文"), LyriconLyricSource.INSTALLED)
        assertEquals("预言译文", output.last()?.lyrics?.single()?.translation)

        // 30s later: rebind emits INSTALLED with same text before setTranslation runs
        now += 30_000L
        state.lyrics(richLyrics("6786665722", "prophecy line", translation = null), LyriconLyricSource.INSTALLED)
        assertEquals("预言译文", output.last()?.lyrics?.single()?.translation)

        // Genuine replacement with different text still updates immediately
        now += 1_000L
        state.lyrics(richLyrics("6786665722", "new prophecy line", translation = null), LyriconLyricSource.INSTALLED)
        assertEquals("new prophecy line", output.last()?.lyrics?.single()?.text)
        assertNull(output.last()?.lyrics?.single()?.translation)
    }

    @Test fun `stale untranslated install cannot wipe translated replacement in race window`() {
        var now = 50_000L
        val output = mutableListOf<Song?>()
        val state = LyriconSongState({ now }, output::add)
        state.auxiliary(LyriconAuxiliarySelection(translation = true))
        state.metadata(Song(id = "1828816996"))

        // 15:46:30.509 translated replacement: 26 lines, translated=22, word timing.
        state.lyrics(
            Song(id = "1828816996", lyrics = listOf(
                RichLyricLine(text = "Washing what you know out to sea, yeah",
                    translation = "洗你读到海上，是的",
                    words = listOf(LyricWord(text = "Washing", begin = 0, end = 500, duration = 500))),
                RichLyricLine(text = "You can see your life", translation = "你今晚可以看到你的生活"),
            )),
            LyriconLyricSource.INSTALLED,
        )
        assertTrue(state.currentHasTranslation)

        // 175ms later the host installs native lyrics: fewer lines, no translation.
        now += 175L
        state.lyrics(lyrics("1828816996", "Washing what you know out to sea, yeah"),
            LyriconLyricSource.INSTALLED)
        assertTrue(state.currentHasTranslation)
        assertEquals(2, output.last()?.lyrics?.size)
        assertEquals("洗你读到海上，是的", output.last()?.lyrics?.first()?.translation)

        // A genuine replacement after the race window still updates.
        now += LyriconSongState.RACE_WINDOW_MS + 100L
        state.lyrics(lyrics("1828816996", "genuine replacement"), LyriconLyricSource.INSTALLED)
        assertEquals("genuine replacement", output.last()?.lyrics?.single()?.text)
        assertFalse(state.currentHasTranslation)
    }

    @Test fun `translation retry can upgrade installed lyrics with same text`() {
        val output = mutableListOf<Song?>()
        val state = LyriconSongState(output::add)
        state.auxiliary(LyriconAuxiliarySelection(translation = true))
        state.metadata(Song(id = "6767506496"))
        state.lyrics(lyrics("6767506496", "I shouldn't blame myself"), LyriconLyricSource.INSTALLED)
        assertFalse(state.currentHasTranslation)
        assertTrue(state.translationSelected)
        assertNull(output.last()?.lyrics?.single()?.translation)

        // Bounded retry re-requests through the request model 5s later.
        state.lyrics(
            Song(id = "6767506496", lyrics = listOf(RichLyricLine(
                text = "I shouldn't blame myself", translation = "我不应该责怪自己"))),
            LyriconLyricSource.REQUEST_MODEL,
        )
        assertTrue(state.currentHasTranslation)
        assertEquals("我不应该责怪自己", output.last()?.lyrics?.single()?.translation)
    }

    @Test fun `translation retry cannot replace different text or lose word timing`() {
        val output = mutableListOf<Song?>()
        val state = LyriconSongState(output::add)
        state.auxiliary(LyriconAuxiliarySelection(translation = true))
        state.metadata(Song(id = "1"))
        state.lyrics(richLyrics("1", "installed line", translation = null), LyriconLyricSource.INSTALLED)

        // Same text + translation but no word timing: keep installed word timing.
        state.lyrics(
            Song(id = "1", lyrics = listOf(RichLyricLine(text = "installed line", translation = "译文"))),
            LyriconLyricSource.REQUEST_MODEL,
        )
        assertEquals(LyriconLyricSource.INSTALLED, state.currentSource)
        assertFalse(state.currentHasTranslation)

        // Different text from the request model never overwrites installed lyrics.
        state.lyrics(richLyrics("1", "other line", "其它译文"), LyriconLyricSource.REQUEST_MODEL)
        assertEquals("installed line", output.last()?.lyrics?.single()?.text)
        assertFalse(state.currentHasTranslation)
    }

    @Test fun `partial translation accepts fuller retry and ui build upgrade`() {
        val output = mutableListOf<Song?>()
        val state = LyriconSongState(output::add)
        state.auxiliary(LyriconAuxiliarySelection(translation = true))
        state.metadata(Song(id = "1"))
        fun song(translated: Int) = Song(id = "1", lyrics = (0 until 4).map { i ->
            RichLyricLine(text = "line$i", translation = if (i < translated) "译$i" else null)
        })
        // Installed snapshot with partial translation (1/4).
        state.lyrics(song(1), LyriconLyricSource.INSTALLED)
        assertFalse(state.translationComplete)
        // Retry through the request model brings the full translation:
        // presence of some translation must not reject the upgrade.
        state.lyrics(song(4), LyriconLyricSource.REQUEST_MODEL)
        assertTrue(state.translationComplete)
        assertEquals("译3", output.last()?.lyrics?.last()?.translation)

        // Same for a UI_BUILD upgrade over a partial installed snapshot,
        // and a same/lower ratio UI snapshot must not churn it back.
        val state2 = LyriconSongState(output::add)
        state2.auxiliary(LyriconAuxiliarySelection(translation = true))
        state2.metadata(Song(id = "1"))
        state2.lyrics(song(1), LyriconLyricSource.INSTALLED)
        state2.lyrics(song(3), LyriconLyricSource.UI_BUILD)
        assertEquals("译2", output.last()?.lyrics?.get(2)?.translation)
        state2.lyrics(song(1), LyriconLyricSource.UI_BUILD)
        assertEquals("译2", output.last()?.lyrics?.get(2)?.translation)
    }

    @Test fun `roma filled subtitle counts complete when pronunciation selected`() {
        val output = mutableListOf<Song?>()
        val state = LyriconSongState(output::add)
        state.auxiliary(LyriconAuxiliarySelection(translation = true, pronunciation = true))
        state.metadata(Song(id = "1"))
        state.lyrics(Song(id = "1", lyrics = listOf(
            RichLyricLine(text = "字", roma = "zi"),
            RichLyricLine(text = "词", roma = "ci"),
        )), LyriconLyricSource.INSTALLED)
        assertFalse(state.translationComplete)
        assertTrue(state.subtitleComplete)
        assertTrue(state.pronunciationSelected)
    }
}
