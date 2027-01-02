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
        assertNull(output.last()?.lyrics?.single()?.roma)
        state.auxiliary(LyriconAuxiliarySelection(translation = true))
        assertEquals("你好", output.last()?.lyrics?.single()?.translation)
        assertNull(output.last()?.lyrics?.single()?.roma)
        state.auxiliary(LyriconAuxiliarySelection())
        assertNull(output.last()?.lyrics?.single()?.translation)
        assertNull(output.last()?.lyrics?.single()?.roma)
        state.auxiliary(LyriconAuxiliarySelection(pronunciation = true))
        assertNull(output.last()?.lyrics?.single()?.translation)
        assertEquals("hello", output.last()?.lyrics?.single()?.roma)
        state.auxiliary(LyriconAuxiliarySelection(translation = true, pronunciation = true))
        assertEquals("你好", output.last()?.lyrics?.single()?.translation)
        assertEquals("hello", output.last()?.lyrics?.single()?.roma)
        assertTrue(output.last()?.lyrics?.single()?.isAlignedRight == true)
        assertEquals("backing", output.last()?.lyrics?.single()?.secondary)
        assertEquals("你好", native.lyrics?.single()?.translation)
        assertEquals("hello", native.lyrics?.single()?.roma)
    }

    @Test fun `selected pronunciation stays in roma slot and never overwrites translation`() {
        val stateOutput = mutableListOf<Song?>()
        val state = LyriconSongState(stateOutput::add)
        state.auxiliary(LyriconAuxiliarySelection(translation = true, pronunciation = true))
        state.metadata(Song(id = "1"))
        state.lyrics(Song(id = "1", lyrics = listOf(RichLyricLine(text = "字", roma = "zi",
            translationWords = listOf(LyricWord(text = "stale"))))))
        val pushed = stateOutput.last()?.lyrics?.single()?.normalize()
        assertNull(pushed?.translation)
        assertEquals("zi", pushed?.roma)
        assertFalse(state.currentHasTranslation)
        assertTrue(state.currentHasRoma)
        assertFalse(state.translationComplete)
        state.auxiliary(LyriconAuxiliarySelection())
        val cleared = stateOutput.last()?.lyrics?.single()?.normalize()
        assertNull(cleared?.translation)
        assertNull(cleared?.roma)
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

    @Test fun `auxiliary switch always forces republish even when track only has roma`() {
        val output = mutableListOf<Song?>()
        val state = LyriconSongState(output::add)
        state.metadata(Song(id = "1542953977"))
        state.lyrics(Song(id = "1542953977", lyrics = listOf(
            RichLyricLine(text = "初めての", roma = "hajimete no"),
        )), LyriconLyricSource.REQUEST_MODEL)
        val before = output.size
        state.auxiliary(LyriconAuxiliarySelection(translation = false, pronunciation = true))
        assertEquals(before + 1, output.size)
        assertNull(output.last()?.lyrics?.single()?.translation)
        assertEquals("hajimete no", output.last()?.lyrics?.single()?.roma)

        state.auxiliary(LyriconAuxiliarySelection(translation = true, pronunciation = true))
        assertEquals(before + 2, output.size)
        assertNull(output.last()?.lyrics?.single()?.translation)
        assertEquals("hajimete no", output.last()?.lyrics?.single()?.roma)
        assertFalse(state.translationComplete)
    }

    @Test fun `same-text sources merge translation and roma without borrowing across different text`() {
        var now = 1_000L
        val output = mutableListOf<Song?>()
        val state = LyriconSongState({ now }, output::add)
        state.auxiliary(LyriconAuxiliarySelection(translation = true, pronunciation = true))
        state.metadata(Song(id = "1542953977"))

        // 场景 A：INSTALLED 先有翻译无发音，随后 REQUEST_MODEL 带来同文本发音，只补全 roma 并保留翻译与来源。
        state.lyrics(Song(id = "1542953977", lyrics = listOf(
            RichLyricLine(text = "line1", translation = "译文1", words = listOf(LyricWord(text = "line1"))),
        )), LyriconLyricSource.INSTALLED)
        state.lyrics(Song(id = "1542953977", lyrics = listOf(
            RichLyricLine(text = "line1", roma = "roma1"),
        )), LyriconLyricSource.REQUEST_MODEL)
        assertEquals(LyriconLyricSource.INSTALLED, state.currentSource)
        assertEquals("译文1", output.last()?.lyrics?.single()?.translation)
        assertEquals("roma1", output.last()?.lyrics?.single()?.roma)

        // 场景 B：不同文本替换（越过竞态窗口）不会借用旧翻译或旧 roma。
        now += LyriconSongState.RACE_WINDOW_MS + 100L
        state.lyrics(Song(id = "1542953977", lyrics = listOf(
            RichLyricLine(text = "new-line", words = listOf(LyricWord(text = "new-line"))),
        )), LyriconLyricSource.INSTALLED)
        assertNull(output.last()?.lyrics?.single()?.translation)
        assertNull(output.last()?.lyrics?.single()?.roma)
    }

    @Test fun `mergeTranslations and auxiliary toggles preserve isAlignedRight and agentSummary`() {
        val output = mutableListOf<Song?>()
        val state = LyriconSongState(output::add)
        state.metadata(Song(id = "1679278167"))
        val summary = "v1(person):1,v2(person):1,v1000(other):1"
        state.lyrics(
            Song(
                id = "1679278167",
                lyrics = listOf(
                    RichLyricLine(text = "lead", roma = "r0", isAlignedRight = false),
                    RichLyricLine(text = "duet", roma = "r1", isAlignedRight = true),
                    RichLyricLine(text = "call", roma = "r2", isAlignedRight = true),
                ),
            ),
            LyriconLyricSource.REQUEST_MODEL,
            summary,
        )
        assertEquals(summary, state.currentAgentSummary)
        state.mergeTranslations("1679278167", mapOf(0 to "主", 1 to "副", 2 to "呼"))
        state.auxiliary(LyriconAuxiliarySelection(translation = true, pronunciation = true))
        assertEquals(listOf(false, true, true), output.last()?.lyrics?.map { it.isAlignedRight })
        assertEquals(listOf("主", "副", "呼"), output.last()?.lyrics?.map { it.translation })
        assertEquals(listOf("r0", "r1", "r2"), output.last()?.lyrics?.map { it.roma })
        assertEquals(summary, state.currentAgentSummary)

        state.auxiliary(LyriconAuxiliarySelection(translation = false, pronunciation = true))
        assertEquals(listOf(false, true, true), output.last()?.lyrics?.map { it.isAlignedRight })
        assertEquals(summary, state.currentAgentSummary)
    }

    @Test fun `same-text cross-source merges and retries preserve alignment and summary bidirectionally`() {
        var now = 1_000L
        val output = mutableListOf<Song?>()
        val state = LyriconSongState({ now }, output::add)
        state.auxiliary(LyriconAuxiliarySelection(translation = true, pronunciation = true))
        state.metadata(Song(id = "1679278167"))

        // 场景 A：INSTALLED 有右对齐和声部摘要，随后同文本无声部 REQUEST_MODEL 翻译重试升级，保留右对齐与摘要。
        val richSummary = "v1(person):1,v1000(group):1"
        state.lyrics(
            Song(
                id = "1679278167",
                lyrics = listOf(
                    RichLyricLine(text = "a", isAlignedRight = false, words = listOf(LyricWord(text = "a"))),
                    RichLyricLine(text = "b", isAlignedRight = true, words = listOf(LyricWord(text = "b"))),
                ),
            ),
            LyriconLyricSource.INSTALLED,
            richSummary,
        )
        state.lyrics(
            Song(
                id = "1679278167",
                lyrics = listOf(
                    RichLyricLine(text = "a", translation = "甲", words = listOf(LyricWord(text = "a"))),
                    RichLyricLine(text = "b", translation = "乙", words = listOf(LyricWord(text = "b"))),
                ),
            ),
            LyriconLyricSource.REQUEST_MODEL,
            "none",
        )
        assertEquals(listOf(false, true), output.last()?.lyrics?.map { it.isAlignedRight })
        assertEquals(listOf("甲", "乙"), output.last()?.lyrics?.map { it.translation })
        assertEquals(richSummary, state.currentAgentSummary)

        // 场景 B：INSTALLED 有翻译但无右对齐，同文本 UI_BUILD 被拒收时仍补齐右对齐与摘要并重推。
        state.metadata(Song(id = "200"))
        state.lyrics(
            Song(
                id = "200",
                lyrics = listOf(
                    RichLyricLine(text = "x", translation = "译x", words = listOf(LyricWord(text = "x"))),
                    RichLyricLine(text = "y", translation = "译y", words = listOf(LyricWord(text = "y"))),
                ),
            ),
            LyriconLyricSource.INSTALLED,
            "none",
        )
        assertEquals(listOf(false, false), output.last()?.lyrics?.map { it.isAlignedRight })
        val uiSummary = "v1(person):1,v2(person):1"
        state.lyrics(
            Song(
                id = "200",
                lyrics = listOf(
                    RichLyricLine(text = "x", isAlignedRight = false, words = listOf(LyricWord(text = "x"))),
                    RichLyricLine(text = "y", isAlignedRight = true, words = listOf(LyricWord(text = "y"))),
                ),
            ),
            LyriconLyricSource.UI_BUILD,
            uiSummary,
        )
        assertEquals(LyriconLyricSource.INSTALLED, state.currentSource)
        assertEquals(listOf("译x", "译y"), output.last()?.lyrics?.map { it.translation })
        assertEquals(listOf(false, true), output.last()?.lyrics?.map { it.isAlignedRight })
        assertEquals(uiSummary, state.currentAgentSummary)

        // 场景 C：越过竞态窗口后不同文本替换，不借用旧 right-align 或旧摘要。
        now += LyriconSongState.RACE_WINDOW_MS + 100L
        state.lyrics(
            Song(
                id = "200",
                lyrics = listOf(RichLyricLine(text = "new-solo", isAlignedRight = false)),
            ),
            LyriconLyricSource.INSTALLED,
            "v1(person):1",
        )
        assertEquals(listOf(false), output.last()?.lyrics?.map { it.isAlignedRight })
        assertEquals("v1(person):1", state.currentAgentSummary)
    }

    @Test fun `ui build without translation cannot overwrite cached request model translation after race window`() {
        var now = 1_000L
        val output = mutableListOf<Song?>()
        val decisions = mutableListOf<String>()
        val state = LyriconSongState({ now }, output::add, decisions::add)
        state.auxiliary(LyriconAuxiliarySelection(translation = true, pronunciation = true))
        state.metadata(Song(id = "6786550325"))

        // 模拟 19:02:57 已缓存 src=req 完整翻译。
        state.lyrics(
            song = Song(
                id = "6786550325",
                lyrics = listOf(RichLyricLine(text = "line one", translation = "第一行", roma = "l1")),
            ),
            source = LyriconLyricSource.REQUEST_MODEL,
            translationTargetLanguage = "zh-CN",
            translationLanguage = "zh-Hans",
        )
        assertTrue(state.currentHasTranslation)
        assertEquals("zh-Hans", state.currentTranslationLanguage)

        // 91s 后（远超竞态窗口），同一首歌同目标语言收到文本略有差异且 translated=0 的 src=ui，不得覆写。
        now += 91_000L
        state.lyrics(
            song = Song(
                id = "6786550325",
                lyrics = listOf(RichLyricLine(text = "line one (alt)", translation = null, roma = "l1")),
            ),
            source = LyriconLyricSource.UI_BUILD,
            translationTargetLanguage = "zh_CN",
            translationLanguage = null,
        )
        assertEquals(LyriconLyricSource.REQUEST_MODEL, state.currentSource)
        assertEquals("第一行", output.last()?.lyrics?.single()?.translation)
        assertTrue(decisions.any { it.contains("drop song=6786550325") && it.contains("ui_downgrade_over_req") })

        // 同曲同目标语言下，无翻译的 src=req 也不得降级覆写已有带翻译的 src=req。
        now += 10_000L
        state.lyrics(
            song = Song(
                id = "6786550325",
                lyrics = listOf(RichLyricLine(text = "line one (alt2)", translation = null, roma = "l1")),
            ),
            source = LyriconLyricSource.REQUEST_MODEL,
            translationTargetLanguage = "zh-CN",
        )
        assertEquals("第一行", output.last()?.lyrics?.single()?.translation)
        assertTrue(decisions.any { it.contains("req_downgrade_translation") })
    }

    @Test fun `target language switch allows same-song refresh even without translation`() {
        var now = 1_000L
        val output = mutableListOf<Song?>()
        val state = LyriconSongState({ now }, output::add)
        state.auxiliary(LyriconAuxiliarySelection(translation = true))
        state.metadata(Song(id = "1542953977"))

        state.lyrics(
            song = Song(
                id = "1542953977",
                lyrics = listOf(RichLyricLine(text = "初めての", translation = "第一次")),
            ),
            source = LyriconLyricSource.REQUEST_MODEL,
            translationTargetLanguage = "zh-CN",
            translationLanguage = "zh-Hans",
        )
        assertEquals("第一次", output.last()?.lyrics?.single()?.translation)

        // 切换目标翻译语言（zh-CN -> en-US）时允许正常刷新，不被防降级规则误拦截。
        now += 10_000L
        state.lyrics(
            song = Song(
                id = "1542953977",
                lyrics = listOf(RichLyricLine(text = "初めての", translation = "First time")),
            ),
            source = LyriconLyricSource.UI_BUILD,
            translationTargetLanguage = "en-US",
            translationLanguage = "en",
        )
        assertEquals(LyriconLyricSource.UI_BUILD, state.currentSource)
        assertEquals("First time", output.last()?.lyrics?.single()?.translation)
        assertEquals("en", state.currentTranslationLanguage)

        // 同曲目标语言切至 fr-FR 且暂时无译文时同样允许刷新。
        now += 10_000L
        state.lyrics(
            song = Song(
                id = "1542953977",
                lyrics = listOf(RichLyricLine(text = "初めての", translation = null)),
            ),
            source = LyriconLyricSource.REQUEST_MODEL,
            translationTargetLanguage = "fr-FR",
            translationLanguage = null,
        )
        assertNull(output.last()?.lyrics?.single()?.translation)
        assertNull(state.currentTranslationLanguage)
    }

    @Test fun `switching back logs cache hit and whitespace normalization allows late request upgrade`() {
        var now = 1_000L
        val output = mutableListOf<Song?>()
        val decisions = mutableListOf<String>()
        val state = LyriconSongState({ now }, output::add, decisions::add)
        state.auxiliary(LyriconAuxiliarySelection(translation = true, pronunciation = true))

        // 先缓存 6786550325 的带翻译 src=req，切去其它歌后再切回，应触发 cache_hit 日志并立即推送翻译。
        state.metadata(Song(id = "6786550325"))
        state.lyrics(
            song = Song(
                id = "6786550325",
                lyrics = listOf(RichLyricLine(text = "hello", translation = "你好")),
            ),
            source = LyriconLyricSource.REQUEST_MODEL,
            translationTargetLanguage = "zh-CN",
            translationLanguage = "zh-Hans",
        )
        state.metadata(Song(id = "999"))
        state.metadata(Song(id = "6786550325"))
        assertEquals("你好", output.last()?.lyrics?.single()?.translation)
        assertTrue(decisions.any { it.contains("cache_hit song=6786550325") && it.contains("translated=1/1") })

        // 模拟 1542953977 先收到带多余空白的 src=ui（translated=0, roma=1），
        // 超过重试窗口很久后才收到迟到的 src=req（空白规范化一致且带翻译），仍应升级并重推。
        state.metadata(Song(id = "1542953977"))
        state.lyrics(
            song = Song(
                id = "1542953977",
                lyrics = listOf(
                    RichLyricLine(
                        text = "One  Last  Kiss ",
                        roma = "One Last Kiss",
                        words = listOf(LyricWord(text = "One Last Kiss")),
                    ),
                ),
            ),
            source = LyriconLyricSource.UI_BUILD,
            translationTargetLanguage = "zh-CN",
        )
        assertFalse(state.currentHasTranslation)

        now += 60_000L
        state.lyrics(
            song = Song(
                id = "1542953977",
                lyrics = listOf(
                    RichLyricLine(
                        text = "One Last Kiss",
                        translation = "最后的吻",
                        roma = "One Last Kiss",
                        words = listOf(LyricWord(text = "One Last Kiss")),
                    ),
                ),
            ),
            source = LyriconLyricSource.REQUEST_MODEL,
            translationTargetLanguage = "zh-CN",
            translationLanguage = "zh-Hans",
        )
        assertTrue(state.currentHasTranslation)
        assertEquals("最后的吻", output.last()?.lyrics?.single()?.translation)
        assertEquals("One Last Kiss", output.last()?.lyrics?.single()?.roma)
        assertEquals(LyriconLyricSource.REQUEST_MODEL, state.currentSource)
    }
}
