package dev.kifranei.ampp.media

import org.junit.Assert.*
import org.junit.Test

class LyriconNativeSongParserTest {
    @Test fun `native long-index vectors preserve timing translation background and duet`() {
        val line = Line()
        val native = NativeSong(123, Vector(Section(Vector(line))))
        val song = LyriconNativeSongParser { it.replace("<b>", "").replace("</b>", "") }
            .parse(Ptr(native))!!
        assertEquals("123", song.id)
        assertEquals(4000L, song.duration)
        val mapped = song.lyrics!!.single()
        assertEquals(1000L, mapped.begin)
        assertEquals(2000L, mapped.end)
        assertEquals("Hello world", mapped.text)
        assertEquals("你好", mapped.translation)
        assertEquals("backing", mapped.secondary)
        assertEquals("hello", mapped.roma)
        assertTrue(mapped.isAlignedRight)
        assertEquals(listOf("Hello ", "world"), mapped.words!!.map { it.text })
        assertEquals(1000L, mapped.words!!.first().begin)
        assertEquals(250L, mapped.words!!.first().duration)
        assertEquals("backing", mapped.secondaryWords!!.single().text)
        line.value = "changed"
        assertEquals("Hello world", mapped.text)
    }

    @Test fun `invalid identity and null native pointers are ignored`() {
        val parser = LyriconNativeSongParser()
        assertNull(parser.parse(Ptr(null)))
        assertNull(parser.parse(Ptr(NativeSong(0, Vector()))))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `corrupt native vector sizes are rejected before allocation`() {
        LyriconNativeSongParser().parse(Ptr(NativeSong(123, OversizedVector())))
    }

    @Test fun `other agent type and group chorus align non-primary lines right`() {
        val agents = listOf(
            NativeLyricsAgent("v1", NativeLyricsAgentKind.PERSON, 1L),
            NativeLyricsAgent("v1000", NativeLyricsAgentKind.OTHER, 5L),
            NativeLyricsAgent("v3", NativeLyricsAgentKind.GROUP, 3L),
        )
        val right = computeRightAlignedIndices(
            agents = agents,
            lineAgents = listOf("v1", "v1000", "v3", "v1000", "v1"),
            lineTexts = listOf("a", "b", "c", "d", "e"),
        )
        assertEquals(setOf(1, 2, 3), right)
    }

    @Test fun `multi-agent song anchors v1 left and never flips primary right`() {
        val agents = listOf(
            NativeLyricsAgent("v1", NativeLyricsAgentKind.fromTtmlType("person")),
            NativeLyricsAgent("v2", NativeLyricsAgentKind.fromTtmlType("person")),
            NativeLyricsAgent("v3", NativeLyricsAgentKind.fromTtmlType("person")),
            NativeLyricsAgent("g1", NativeLyricsAgentKind.fromTtmlType("group")),
        )
        val right = computeRightAlignedIndices(
            agents = agents,
            lineAgents = listOf("v1", "v2", "g1", "v2", "v3", "v1"),
            lineTexts = listOf("l1", "l2", "all", "l2b", "l3", "l1b"),
        )
        // v1(左) 恒靠左，其余非主声部 v2 / g1 / v3 均靠右。
        assertEquals(setOf(1, 2, 3, 4), right)
    }

    @Test fun `mixed person and other agents parse right-aligned lines and agent summary`() {
        val native = NativeSongWithAgents(
            id = 1679278167,
            agents = Vector(TypedAgent("v1", 1L), TypedAgent("v2", 1L), TypedAgent("v1000", 5L)),
            sections = Vector(
                Section(
                    Vector(
                        LineWithAgent("v1", "lead", begin = 1000),
                        LineWithAgent("v2", "duet", begin = 2000),
                        LineWithAgent("v1000", "call1", begin = 3000),
                        LineWithAgent("v1000", "call2", begin = 4000),
                    ),
                ),
            ),
        )
        val parsed = LyriconNativeSongParser().parseWithMeta(Ptr(native))!!
        assertEquals(listOf(false, true, true, true), parsed.song.lyrics!!.map { it.isAlignedRight })
        assertEquals("v1(person):1,v2(person):1,v1000(other):2", parsed.agentSummary)
    }

    @Test fun `mixed person and group agents right-align v2 and v1000 group`() {
        val native = NativeSongWithAgents(
            id = 1679278167,
            agents = Vector(TypedAgent("v1", 1L), TypedAgent("v2", 1L), TypedAgent("v1000", 3L)),
            sections = Vector(
                Section(
                    Vector(
                        LineWithAgent("v1", "main1", begin = 1000),
                        LineWithAgent("v2", "part2", begin = 2000),
                        LineWithAgent("v1000", "group1", begin = 3000),
                        LineWithAgent("v1000", "group2", begin = 4000),
                        LineWithAgent("v1", "main2", begin = 5000),
                    ),
                ),
            ),
        )
        val parsed = LyriconNativeSongParser().parseWithMeta(Ptr(native))!!
        assertEquals(listOf(false, true, true, true, false), parsed.song.lyrics!!.map { it.isAlignedRight })
        assertEquals("v1(person):2,v2(person):1,v1000(group):2", parsed.agentSummary)
    }

    @Test fun `v1 stays primary after v2000 and lookup handles undeclared or unknown types`() {
        val native = NativeSongWithLookup(
            id = 1679278167,
            agents = Vector(TypedAgent("v2000", 5L), TypedAgent("v1", 1L), TypedAgent("v3", 99L)),
            sections = Vector(
                Section(
                    Vector(
                        LineWithAgent("v2000", "other", begin = 1000),
                        LineWithAgent("v1", "lead", begin = 2000),
                        LineWithAgent("v3", "unknownType", begin = 3000),
                        LineWithAgent("v1000", "undeclared", begin = 4000),
                        LineWithAgent("v4", "lookedUp", begin = 5000),
                    ),
                ),
            ),
            lookup = mapOf("v4" to TypedAgent("v4", 3L)),
        )
        val parsed = LyriconNativeSongParser().parseWithMeta(Ptr(native))!!
        assertEquals(listOf(true, false, true, true, true), parsed.song.lyrics!!.map { it.isAlignedRight })
        assertEquals("v2000(other):1,v1(person):1,v3(type99):1,v4(group):1,v1000(undeclared):1", parsed.agentSummary)
    }

    @Test fun `solo person or solo group song keeps all lines left-aligned`() {
        val soloPerson = computeRightAlignedIndices(
            agents = listOf(NativeLyricsAgent("v1", NativeLyricsAgentKind.PERSON, 1L)),
            lineAgents = listOf("v1", "v1"),
            lineTexts = listOf("a", "b"),
        )
        val soloGroup = computeRightAlignedIndices(
            agents = listOf(NativeLyricsAgent("g1", NativeLyricsAgentKind.GROUP, 3L)),
            lineAgents = listOf("g1", "g1"),
            lineTexts = listOf("a", "b"),
        )
        assertEquals(emptySet<Int>(), soloPerson)
        assertEquals(emptySet<Int>(), soloGroup)
    }

    @Test fun `x-bg standalone and nested lines and word agent fallback behave cleanly`() {
        val native = NativeSongWithAgents(
            id = 1679278167,
            agents = Vector(TypedAgent("v1", 1L), TypedAgent("v1000", 3L)),
            sections = Vector(
                Section(
                    Vector(
                        // 嵌套 x-bg：主文本非空且行 agent=v1，即使背景词带 v1000 也不应抢占主行左对齐。
                        FlexLine(
                            agent = "v1",
                            text = "main line",
                            bgText = "(echo)",
                            begin = 1000,
                            words = Vector(AgentWord("main line", null)),
                            bgWords = Vector(AgentWord("(echo)", "v1000")),
                        ),
                        // 独立 x-bg：主文本为空，应回退读取 bgWords 的 agent=v1000 并右对齐。
                        FlexLine(
                            agent = null,
                            text = "",
                            bgText = "(shout)",
                            begin = 2000,
                            words = Vector(),
                            bgWords = Vector(AgentWord("(shout)", "v1000")),
                        ),
                        // 行未标 agent 但主词带 v1000，应从主词继承并右对齐。
                        FlexLine(
                            agent = null,
                            text = "word tagged",
                            bgText = "",
                            begin = 3000,
                            words = Vector(AgentWord("word tagged", "v1000")),
                            bgWords = Vector(),
                        ),
                        // 后续主唱行仍靠左，不受独立空主文本 x-bg 行影响。
                        FlexLine(
                            agent = "v1",
                            text = "main again",
                            bgText = "",
                            begin = 4000,
                            words = Vector(),
                            bgWords = Vector(),
                        ),
                    ),
                ),
            ),
        )
        val parsed = LyriconNativeSongParser().parseWithMeta(Ptr(native))!!
        assertEquals(listOf(false, true, true, false), parsed.song.lyrics!!.map { it.isAlignedRight })
        assertEquals("v1(person):2,v1000(group):2", parsed.agentSummary)
    }

    @Test fun `missing agent types fall back to line agent order and section agent is inherited`() {
        val section = SectionWithAgent(
            "v1000",
            Vector(LineWithAgent(null, "right line", begin = 2000)),
        )
        val sectionPrimary = SectionWithAgent(
            "v1",
            Vector(LineWithAgent(null, "left line", begin = 1000)),
        )
        val native = NativeSongWithAgents(
            id = 1679278167,
            agents = Vector(TypedAgent("v1", 1L), TypedAgent("v1000", 5L)),
            sections = Vector(section, sectionPrimary),
        )
        val song = LyriconNativeSongParser().parse(Ptr(native))!!
        val lines = song.lyrics!!
        assertEquals(listOf("left line", "right line"), lines.map { it.text })
        assertFalse(lines[0].isAlignedRight)
        assertTrue(lines[1].isAlignedRight)
        assertEquals("翻译", lines[1].translation)
        assertEquals("hatsuon", lines[1].roma)
        assertEquals("bg", lines[1].secondary)

        val fallbackRight = computeRightAlignedIndices(
            agents = emptyList(),
            lineAgents = listOf("a", "b", "a"),
            lineTexts = listOf("x", "y", "z"),
        )
        assertEquals(setOf(1), fallbackRight)
    }

    @Test fun `pickTranslationLanguage excludes Latin transliteration tags`() {
        assertEquals(
            "zh-Hans",
            pickTranslationLanguage("zh-CN", listOf("ja-Latn", "en-Latn", "zh-Hans", "zh-Hant")),
        )
        assertEquals(
            "zh-Hant",
            pickTranslationLanguage("zh-TW", listOf("ja-Latn", "zh-Hans", "zh-Hant")),
        )
        assertNull(pickTranslationLanguage("zh-Hans", listOf("ja-Latn", "en-Latn")))
        assertNull(pickTranslationLanguage("zh-Hans", listOf("zh-Hant")))
        assertEquals(
            "zh-Hans",
            fallbackTranslationCandidates("zh-CN").first(),
        )
    }

    @Test fun `translation language helpers normalize underscore locale tags`() {
        assertEquals(
            "zh_Hans",
            pickTranslationLanguage("zh_CN", listOf("ja_Latn", "zh_Hans", "zh_Hant")),
        )
        assertEquals(
            "zh-Hans-CN",
            pickTranslationLanguage("zh_Hans_CN", listOf("ja_Latn", "zh-Hans-CN")),
        )
        assertEquals(
            "zh-Hant",
            pickTranslationLanguage("zh_TW", listOf("ja_Latn", "zh-Hans", "zh-Hant")),
        )
        assertEquals(
            "en-US",
            pickTranslationLanguage("en_US", listOf("ja-Latn", "en-US")),
        )
        assertNull(pickTranslationLanguage("zh_CN", listOf("ja_Latn", "en_Latn")))
        assertEquals("zh-Hans", fallbackTranslationCandidates("zh_CN").first())
        assertEquals("zh-Hant", fallbackTranslationCandidates("zh_TW").first())
        assertEquals(listOf("en"), fallbackTranslationCandidates("en_US"))
    }

    @Test fun `request model tracker retains recent transient models and clears evicted or closed ones`() {
        val primary = Any()
        val m1 = Any()
        val m2 = Any()
        val m3 = Any()
        val m4 = Any()
        val cleared = mutableListOf<Any>()
        val tracker = LyriconRequestModelTracker(
            primaryModel = primary,
            maxRetainedTransient = 3,
            clearModel = cleared::add,
        )
        assertTrue(tracker.isRequestModel(primary))
        assertFalse(tracker.isRequestModel(Any()))

        tracker.registerTransient(m1)
        tracker.registerTransient(m2)
        tracker.registerTransient(m3)
        assertTrue(cleared.isEmpty())
        assertTrue(tracker.isRequestModel(m1))
        assertTrue(tracker.isRequestModel(m3))

        // 加入第 4 个实例时弹出并清理最旧的 m1，但仍通过弱引用识别 m1 刚迟到的回调。
        tracker.registerTransient(m4)
        assertEquals(listOf(m1), cleared)
        assertTrue(tracker.isRequestModel(m1))
        assertTrue(tracker.isRequestModel(m4))

        tracker.clearAll()
        assertEquals(listOf(m1, m2, m3, m4), cleared)
        assertFalse(tracker.isRequestModel(m4))
        assertTrue(tracker.isRequestModel(primary))
    }

    @Test fun `tcrrry notice gate debounces bursts caps retries per song and resets on song change`() {
        val gate = TcrrryNoticeGate(cooldownMs = 1_500L, maxRequestsPerSong = 3)
        assertEquals(TcrrryNoticeGate.Result.ALLOWED, gate.tryAcquire("1542953977", 1_000L))
        assertEquals(TcrrryNoticeGate.Result.DEBOUNCED, gate.tryAcquire("1542953977", 2_000L))
        assertEquals(TcrrryNoticeGate.Result.ALLOWED, gate.tryAcquire("1542953977", 2_500L))
        assertEquals(TcrrryNoticeGate.Result.ALLOWED, gate.tryAcquire("1542953977", 4_000L))
        assertEquals(TcrrryNoticeGate.Result.EXHAUSTED, gate.tryAcquire("1542953977", 10_000L))

        gate.onSongChanged("6786550325")
        assertEquals(TcrrryNoticeGate.Result.ALLOWED, gate.tryAcquire("6786550325", 10_100L))
    }

    class Ptr(private val value: Any?) { fun get() = value }
    class Vector(vararg values: Any) {
        private val items = values.toList()
        fun size(): Long = items.size.toLong()
        fun get(index: Long): Ptr = Ptr(items[index.toInt()])
    }
    class OversizedVector { fun size(): Long = Long.MAX_VALUE }
    class NativeSong(private val id: Long, private val sections: Any) {
        fun getAdamId() = id
        fun getDuration() = 4000
        fun getAgents() = Vector(Agent("v1"), Agent("v2"))
        fun getSections() = sections
    }
    class NativeSongWithAgents(private val id: Long, private val agents: Vector, private val sections: Vector) {
        fun getAdamId() = id
        fun getDuration() = 4000
        fun getAgents() = agents
        fun getSections() = sections
    }
    class Agent(private val id: String) { fun getId() = id; fun getType_() = 1L }
    class TypedAgent(private val id: String, private val type: Long) { fun getId() = id; fun getType_() = type }
    class Section(private val lines: Vector) { fun getLines() = lines }
    class SectionWithAgent(private val agent: String, private val lines: Vector) {
        fun getAgent() = agent
        fun getLines() = lines
    }
    open class Timing {
        fun getBegin() = 1000
        fun getEnd() = 2000
        fun getDuration() = 1000
        fun getAgent() = "v2"
    }
    class Line : Timing() {
        var value = "<b>Hello</b> world"
        fun getHtmlLineText() = value
        fun getWords() = Vector(Word("Hello"), Word(" "), Word("world"))
        fun getBackgroundWords(parenthesis: Boolean) = Vector(Word("backing"))
        fun getHtmlBackgroundVocalsLineText() = "backing"
        fun getHtmlTranslationLineText() = "你好"
        fun getHtmlTranslatedBackgroundVocalsLineText() = ""
        fun getHtmlPronunciationLineText() = "hello"
    }
    class LineWithAgent(private val agent: String?, private val text: String, private val begin: Int) {
        fun getBegin() = begin
        fun getEnd() = begin + 1000
        fun getDuration() = 1000
        fun getAgent() = agent
        fun getHtmlLineText() = text
        fun getWords() = Vector()
        fun getBackgroundWords(parenthesis: Boolean) = Vector()
        fun getHtmlBackgroundVocalsLineText() = "bg"
        fun getHtmlTranslationLineText() = "翻译"
        fun getHtmlTranslatedBackgroundVocalsLineText() = ""
        fun getHtmlPronunciationLineText() = "hatsuon"
    }
    class Word(private val text: String) {
        fun getHtmlLineText() = text
        fun getBegin() = 1000
        fun getEnd() = 1250
        fun getDuration() = 250
    }
    class AgentWord(private val text: String, private val agent: String?) {
        fun getHtmlLineText() = text
        fun getBegin() = 1000
        fun getEnd() = 1250
        fun getDuration() = 250
        fun getAgent() = agent
    }
    class FlexLine(
        private val agent: String?,
        private val text: String,
        private val bgText: String,
        private val begin: Int,
        private val words: Vector,
        private val bgWords: Vector,
    ) {
        fun getBegin() = begin
        fun getEnd() = begin + 1000
        fun getDuration() = 1000
        fun getAgent() = agent
        fun getHtmlLineText() = text
        fun getWords() = words
        fun getBackgroundWords(parenthesis: Boolean) = bgWords
        fun getHtmlBackgroundVocalsLineText() = bgText
        fun getHtmlTranslationLineText() = ""
        fun getHtmlTranslatedBackgroundVocalsLineText() = ""
        fun getHtmlPronunciationLineText() = ""
    }
    class NativeSongWithLookup(
        private val id: Long,
        private val agents: Vector,
        private val sections: Vector,
        private val lookup: Map<String, TypedAgent>,
    ) {
        fun getAdamId() = id
        fun getDuration() = 4000
        fun getAgents() = agents
        fun getSections() = sections
        fun getAgent(id: String): Ptr? = lookup[id]?.let(::Ptr)
    }
}
