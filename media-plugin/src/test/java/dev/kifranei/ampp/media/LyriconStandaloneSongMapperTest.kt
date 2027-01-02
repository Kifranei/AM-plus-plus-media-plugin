package dev.kifranei.ampp.media

import io.github.proify.lyricon.lyric.model.RichLyricLine
import io.github.proify.lyricon.lyric.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyriconStandaloneSongMapperTest {
    @Test fun `maps Idol style PreparedSong with duetRightAligned fallback word spacing and background`() {
        val songDoc = FakeLyricSong(
            duration = 213_000L,
            agents = linkedMapOf(
                "v1" to FakeAgent("person"),
                "v2" to FakeAgent("other"),
            ),
            lines = listOf(
                // 行 2 故意放在前面以验证按 begin 稳定排序。
                FakeLyricLine(
                    begin = 2_000L,
                    end = 4_000L,
                    agent = "v2",
                    duetRightAligned = null,
                    main = FakeLyricVoice(
                        text = "Oshi no Ko",
                        tokens = listOf(
                            FakeLyricToken("Oshi", 2_000L, 2_500L, spaceAfter = true),
                            FakeLyricToken("no", 2_500L, 2_900L, spaceAfter = true),
                            FakeLyricToken("Ko", 2_900L, 4_000L, spaceAfter = false),
                        ),
                        translation = "我推的孩子",
                        pronunciation = "oshi no ko",
                    ),
                    background = FakeLyricVoice(
                        text = "Hey!",
                        agent = "v2",
                        tokens = listOf(FakeLyricToken("Hey!", 3_500L, 4_000L, spaceAfter = false)),
                        translation = "嘿",
                    ),
                ),
                // 行 1 主声部 v1 带嵌套 v2 背景声，主行仍靠左。
                FakeLyricLine(
                    begin = 1_000L,
                    end = 2_000L,
                    agent = "v1",
                    duetRightAligned = null,
                    main = FakeLyricVoice(
                        text = "無敵の笑顔",
                        tokens = listOf(
                            FakeLyricToken("無敵の", 1_000L, 1_500L, spaceAfter = false),
                            FakeLyricToken("笑顔", 1_500L, 2_000L, spaceAfter = false),
                        ),
                        translation = "无敌的笑容",
                        pronunciation = "muteki no egao",
                    ),
                    background = FakeLyricVoice(
                        text = "woo",
                        agent = "v2",
                        tokens = emptyList(),
                        translation = null,
                    ),
                ),
                // 行 3 显式 duetRightAligned = false 应覆盖 agent 兜底规则。
                FakeLyricLine(
                    begin = 4_000L,
                    end = 5_000L,
                    agent = "v2",
                    duetRightAligned = false,
                    main = FakeLyricVoice(text = "explicit left"),
                ),
                // 行 4 显式 duetRightAligned = true 应覆盖 v1 声部。
                FakeLyricLine(
                    begin = 5_000L,
                    end = 6_000L,
                    agent = "v1",
                    duetRightAligned = true,
                    main = FakeLyricVoice(text = "explicit right"),
                ),
            ),
        )
        val parsed = LyriconStandaloneSongMapper().parseWithMeta("1679278167", FakePreparedSong(songDoc))!!
        assertEquals("1679278167", parsed.song.id)
        assertEquals(213_000L, parsed.song.duration)
        assertEquals("v1(person):2,v2(other):2", parsed.agentSummary)

        val lines = parsed.song.lyrics!!
        assertEquals(listOf("無敵の笑顔", "Oshi no Ko", "explicit left", "explicit right"), lines.map { it.text })
        assertEquals(listOf(false, true, false, true), lines.map { it.isAlignedRight })

        val line1 = lines[0]
        assertEquals("无敌的笑容", line1.translation)
        assertEquals("muteki no egao", line1.roma)
        assertEquals("woo", line1.secondary)

        val line2 = lines[1]
        assertEquals("我推的孩子 (嘿)", line2.translation)
        assertEquals("oshi no ko", line2.roma)
        assertEquals("Hey!", line2.secondary)
        assertEquals(listOf("Oshi ", "no ", "Ko"), line2.words!!.map { it.text })
        assertEquals(line2.text, line2.words!!.joinToString("") { it.text.orEmpty() })
        assertEquals(listOf("Hey!"), line2.secondaryWords!!.map { it.text })
    }

    @Test fun `standalone installed lyrics upgrade untranslated ui build with different line count and resist downgrade`() {
        var now = 10_000L
        val output = mutableListOf<Song?>()
        val decisions = mutableListOf<String>()
        val state = LyriconSongState({ now }, output::add, decisions::add)
        state.auxiliary(LyriconAuxiliarySelection(translation = true, pronunciation = true))
        state.metadata(Song(id = "1542953977"))

        // 先收到 66 行无翻译 UI_BUILD（仅 roma=66）。
        val uiLines = (0 until 66).map { i ->
            RichLyricLine(
                begin = i * 1_000L,
                end = (i + 1) * 1_000L,
                text = "native-$i",
                roma = "roma-$i",
                translation = null,
            )
        }
        state.lyrics(
            song = Song(id = "1542953977", lyrics = uiLines),
            source = LyriconLyricSource.UI_BUILD,
            translationTargetLanguage = "zh-CN",
        )
        assertFalse(state.currentHasTranslation)
        assertEquals(66, output.last()?.lyrics?.size)

        // 外挂 StandalonePluginLyricsView 送入 63 行 AMLL LyricSong（含翻译、发音、v2 右对齐）。
        val amllLines = (0 until 63).map { i ->
            FakeLyricLine(
                begin = i * 1_000L,
                end = (i + 1) * 1_000L,
                agent = if (i % 5 == 0) "v2" else "v1",
                duetRightAligned = if (i % 5 == 0) true else false,
                main = FakeLyricVoice(
                    text = "amll-$i",
                    translation = "译文-$i",
                    pronunciation = "amll-roma-$i",
                ),
            )
        }
        val mapped = LyriconStandaloneSongMapper().parseWithMeta(
            "1542953977",
            FakePreparedSong(FakeLyricSong(duration = 250_000L, agents = mapOf("v1" to FakeAgent("person"), "v2" to FakeAgent("other")), lines = amllLines)),
        )!!
        now += 500L
        state.lyrics(
            song = mapped.song,
            source = LyriconLyricSource.INSTALLED,
            agentSummary = mapped.agentSummary,
            translationTargetLanguage = "zh-CN",
            translationLanguage = "standalone_plugin",
        )
        assertEquals(LyriconLyricSource.INSTALLED, state.currentSource)
        assertTrue(state.currentHasTranslation)
        assertEquals(63, output.last()?.lyrics?.size)
        assertEquals("译文-0", output.last()?.lyrics?.first()?.translation)
        assertEquals("amll-roma-0", output.last()?.lyrics?.first()?.roma)
        assertTrue(output.last()?.lyrics?.first()?.isAlignedRight == true)

        // 超过 RACE_WINDOW_MS 后再次收到无翻译 UI_BUILD，必须被 ui_downgrade_over_inst 拦截。
        now += LyriconSongState.RACE_WINDOW_MS + 5_000L
        state.lyrics(
            song = Song(id = "1542953977", lyrics = uiLines),
            source = LyriconLyricSource.UI_BUILD,
            translationTargetLanguage = "zh-CN",
        )
        assertEquals(LyriconLyricSource.INSTALLED, state.currentSource)
        assertEquals(63, output.last()?.lyrics?.size)
        assertEquals("译文-0", output.last()?.lyrics?.first()?.translation)
        assertTrue(decisions.any { it.contains("drop song=1542953977") && it.contains("ui_downgrade_over_inst") })
    }

    @Test fun `handles line-synced lyrics token synthesis document field fallback and playbackId parsing`() {
        val doc = FakeLyricSong(
            duration = 0L,
            agents = emptyMap(),
            lines = listOf(
                // main.text 为空，需从 tokens + spaceAfter 合成整行文本；无 timed token 时不生成 words。
                FakeLyricLine(
                    begin = 1_000L,
                    end = 3_500L,
                    agent = null,
                    duetRightAligned = null,
                    main = FakeLyricVoice(
                        text = null,
                        tokens = listOf(
                            FakeLyricToken("One", 0L, 0L, spaceAfter = true),
                            FakeLyricToken("Last", 0L, 0L, spaceAfter = true),
                            FakeLyricToken("Kiss", 0L, 0L, spaceAfter = false),
                        ),
                    ),
                ),
            ),
        )
        val parsed = LyriconStandaloneSongMapper().parseWithMeta("1542953977", FakePreparedFieldOnly(doc))!!
        assertEquals(3_500L, parsed.song.duration)
        val line = parsed.song.lyrics!!.single()
        assertEquals("One Last Kiss", line.text)
        assertTrue(line.words.isNullOrEmpty())
        assertFalse(line.isAlignedRight)
        assertEquals("none:1", parsed.agentSummary)

        assertEquals("1542953977", extractSongIdFromPlaybackId(1542953977L))
        assertEquals("1679278167", extractSongIdFromPlaybackId(" 1679278167 "))
        assertNull(extractSongIdFromPlaybackId(0L))
        assertNull(extractSongIdFromPlaybackId(-1L))
        assertNull(extractSongIdFromPlaybackId("abc"))
        assertNull(extractSongIdFromPlaybackId("123a"))
        assertNull(extractSongIdFromPlaybackId("0"))
        assertNull(extractSongIdFromPlaybackId(Any()))
        assertNull(extractSongIdFromPlaybackId(null))
    }

    private class FakePreparedSong(private val doc: FakeLyricSong) {
        @Suppress("FunctionName")
        fun `getDocument$lyrics`(): FakeLyricSong = doc
    }

    private class FakePreparedFieldOnly(
        @Suppress("unused") val document: FakeLyricSong,
    )

    private class FakeLyricSong(
        private val duration: Long,
        private val agents: Map<String, FakeAgent>,
        private val lines: List<FakeLyricLine>,
    ) {
        fun getDuration(): Long = duration
        fun getAgents(): Map<String, FakeAgent> = agents
        fun getLines(): List<FakeLyricLine> = lines
    }

    private class FakeAgent(private val type: String?) {
        fun getType(): String? = type
    }

    private class FakeLyricLine(
        private val begin: Long,
        private val end: Long,
        private val agent: String?,
        private val duetRightAligned: Boolean?,
        private val main: FakeLyricVoice?,
        private val background: FakeLyricVoice? = null,
    ) {
        fun getBegin(): Long = begin
        fun getEnd(): Long = end
        fun getAgent(): String? = agent
        fun getDuetRightAligned(): Boolean? = duetRightAligned
        fun getMain(): FakeLyricVoice? = main
        fun getBackground(): FakeLyricVoice? = background
    }

    private class FakeLyricVoice(
        private val text: String?,
        private val tokens: List<FakeLyricToken> = emptyList(),
        private val translation: String? = null,
        private val pronunciation: String? = null,
        private val agent: String? = null,
    ) {
        fun getText(): String? = text
        fun getTokens(): List<FakeLyricToken> = tokens
        fun getTranslation(): String? = translation
        fun getPronunciation(): String? = pronunciation
        fun getAgent(): String? = agent
    }

    private class FakeLyricToken(
        private val text: String?,
        private val begin: Long,
        private val end: Long,
        private val spaceAfter: Boolean,
    ) {
        fun getText(): String? = text
        fun getBegin(): Long = begin
        fun getEnd(): Long = end
        fun getSpaceAfter(): Boolean = spaceAfter
    }
}
