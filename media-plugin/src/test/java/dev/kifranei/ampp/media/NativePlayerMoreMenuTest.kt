package dev.kifranei.ampp.media

import org.junit.Assert.*
import org.junit.Test

class NativePlayerMoreMenuTest {
    private enum class FakeCmd(val label: String) {
        ADD_TO_LIBRARY("添加到资料库"),
        SHARE_SONG("分享歌曲"),
        SLEEP_TIMER("睡眠定时"),
        FAVORITE_ITEM("喜爱"),
        PLAY_NEXT("插播"),
    }

    private data class FakeHeader(val name: String)
    private data class FakeRow(val title: String)

    @Test fun `standard sheet with header and footer resolves exact native positions`() {
        val main = listOf(FakeCmd.ADD_TO_LIBRARY, FakeCmd.SHARE_SONG, FakeCmd.FAVORITE_ITEM)
        val pinned = listOf(FakeCmd.PLAY_NEXT)
        val adapter = listOf<Any>(FakeHeader("Track")) + main.map { FakeRow(it.label) }
        val rows = resolveMoreMenuRows(
            totalCount = adapter.size,
            main = main,
            pinned = pinned,
            getItem = { adapter[it] },
            makeItem = { FakeRow((it as FakeCmd).label) },
            isRowModel = { it is FakeRow },
            readTitle = { (it as FakeRow).title },
        )
        assertEquals(
            listOf("ADD_TO_LIBRARY" to 1, "SHARE_SONG" to 2, "FAVORITE_ITEM" to 3, "PLAY_NEXT" to 4),
            rows.map { it.key to it.index },
        )
    }

    @Test fun `injected rows in the middle preserve native keys and shifted adapter positions`() {
        val main = listOf(FakeCmd.ADD_TO_LIBRARY, FakeCmd.SHARE_SONG, FakeCmd.SLEEP_TIMER, FakeCmd.FAVORITE_ITEM)
        val pinned = listOf(FakeCmd.PLAY_NEXT)
        // Simulate another plugin hooking getItemCount()/getItemAtIndex() to inject two lyric rows before SLEEP_TIMER.
        val adapter = listOf<Any>(
            FakeHeader("Track"),
            FakeRow("添加到资料库"),
            FakeRow("分享歌曲"),
            FakeRow("隐藏发音"),
            FakeRow("隐藏翻译"),
            FakeRow("睡眠定时"),
            FakeRow("喜爱"),
        )
        val rows = resolveMoreMenuRows(
            totalCount = adapter.size,
            main = main,
            pinned = pinned,
            getItem = { adapter[it] },
            makeItem = { FakeRow((it as FakeCmd).label) },
            isRowModel = { it is FakeRow },
            readTitle = { (it as FakeRow).title },
        )
        assertEquals(
            listOf(
                "ADD_TO_LIBRARY" to 1,
                "SHARE_SONG" to 2,
                "EXTRA:隐藏发音" to 3,
                "EXTRA:隐藏翻译" to 4,
                "SLEEP_TIMER" to 5,
                "FAVORITE_ITEM" to 6,
                "PLAY_NEXT" to 7,
            ),
            rows.map { it.key to it.index },
        )
        val grouped = PlayerMenuLayout.groups(rows.map { PlayerMenuAction(it.key, it.index) })
        assertEquals(listOf("ADD_TO_LIBRARY", "FAVORITE_ITEM", "SHARE_SONG"), grouped.shortcuts.map { it?.key })
    }

    @Test fun `headerless sheet with one injected row does not misclassify index zero as header`() {
        val main = listOf(FakeCmd.ADD_TO_LIBRARY, FakeCmd.FAVORITE_ITEM)
        val adapter = listOf<Any>(
            FakeRow("添加到资料库"),
            FakeRow("隐藏发音"),
            FakeRow("喜爱"),
        )
        val rows = resolveMoreMenuRows(
            totalCount = adapter.size,
            main = main,
            pinned = emptyList<Any>(),
            getItem = { adapter[it] },
            makeItem = { FakeRow((it as FakeCmd).label) },
            isRowModel = { it is FakeRow },
            readTitle = { (it as FakeRow).title },
        )
        assertEquals(
            listOf("ADD_TO_LIBRARY" to 0, "EXTRA:隐藏发音" to 1, "FAVORITE_ITEM" to 2),
            rows.map { it.key to it.index },
        )
    }

    @Test fun `duplicate extra titles receive unique keys`() {
        val main = listOf(FakeCmd.ADD_TO_LIBRARY)
        val adapter = listOf<Any>(FakeHeader("Track"), FakeRow("添加到资料库"), FakeRow("自定义"), FakeRow("自定义"))
        val rows = resolveMoreMenuRows(
            totalCount = adapter.size,
            main = main,
            pinned = emptyList<Any>(),
            getItem = { adapter[it] },
            makeItem = { FakeRow((it as FakeCmd).label) },
            isRowModel = { it is FakeRow },
            readTitle = { (it as FakeRow).title },
        )
        assertEquals(
            listOf("ADD_TO_LIBRARY" to 1, "EXTRA:自定义" to 2, "EXTRA:自定义#2" to 3),
            rows.map { it.key to it.index },
        )
    }
}
