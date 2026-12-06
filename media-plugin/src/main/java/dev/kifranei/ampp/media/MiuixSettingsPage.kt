package dev.kifranei.ampp.media

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

/**
 * Miuix (HyperOS) 插件设置页。页面标题由 AM++ 全屏页顶栏提供，这里只渲染分组和开关。
 */
@Composable
internal fun MiuixSettingsPage(
    text: MediaSettingsText,
    initial: MediaSettings,
    @Suppress("UNUSED_PARAMETER") hostVersionCode: Int,
    oplusUnsupported: Boolean,
    featureSupport: Map<String, Boolean> = emptyMap(),
    status: List<String>,
    onPersist: (MediaSettings) -> Unit,
) {
    var state by remember { mutableStateOf(initial) }
    val styles = PopupGlassStyle.values()
    val styleLabels = listOf(text.popupStyleBottomBar, text.popupStyleMoreMenu, text.popupStyleNoFrost)
    val currentStyleIndex = styles.indexOf(state.popupGlassStyle).coerceAtLeast(0)
    val durations = listOf(0, 4, 6, 8, 12, 20, 30)
    val durationLabels = durations.map { text.autoTransitionDurationLabel(it) }
    val currentDurationIndex = durations.indexOfFirst { it == state.autoTransitionDuration }.let { if (it < 0) 0 else it }
    val monetModes = MonetMode.values()
    val monetLabels = listOf(text.monetOff, text.monetPlayer, text.monetApp)
    val currentMonetIndex = monetModes.indexOf(state.monetMode).coerceAtLeast(0)
    fun supported(feature: String) = featureSupport[feature] ?: true

    val listState = rememberLazyListState()
    LaunchedEffect(listState) {
        snapshotFlow {
            if (listState.firstVisibleItemIndex > 0) 1f
            else (listState.firstVisibleItemScrollOffset / 220f).coerceIn(0f, 1f)
        }.collect { fraction ->
            runCatching {
                Class.forName("dev.amenhancer.module.ui.PluginSettingsScrollBridge")
                    .getMethod("report", Float::class.javaPrimitiveType)
                    .invoke(null, fraction)
            }
        }
    }
    MiuixTheme(colors = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MiuixTheme.colorScheme.surface,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
        ) { padding ->
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item("lyrics") {
                    SmallTitle(text = text.lyricsAndMedia)
                    Card(modifier = Modifier.fillMaxWidth()) {
                        if (supported("lyricon")) SwitchPreference(
                            checked = state.lyricon,
                            onCheckedChange = {
                                state = state.copy(lyricon = it)
                                onPersist(state)
                            },
                            title = text.lyricon,
                        )
                        if (supported("systemLyricDelivery")) SwitchPreference(
                            checked = state.meizuTicker,
                            onCheckedChange = {
                                state = state.copy(meizuTicker = it)
                                onPersist(state)
                            },
                            title = text.meizuTicker,
                            summary = text.meizuTickerDescription,
                        )
                        if (supported("systemLyricDelivery")) SwitchPreference(
                            checked = state.superLyric,
                            onCheckedChange = {
                                state = state.copy(superLyric = it)
                                onPersist(state)
                            },
                            title = text.superLyric,
                            summary = text.superLyricDescription,
                        )
                        if (supported("systemLyricDelivery")) SwitchPreference(
                            checked = state.lyricGetter,
                            onCheckedChange = {
                                state = state.copy(lyricGetter = it)
                                onPersist(state)
                            },
                            title = text.lyricGetter,
                            summary = text.lyricGetterDescription,
                        )
                    }
                }

                item("playback") {
                    SmallTitle(text = text.playbackAppearance)
                    Card(modifier = Modifier.fillMaxWidth()) {
                        if (supported("iosControls")) SwitchPreference(
                            checked = state.iosControls,
                            onCheckedChange = {
                                state = state.copy(iosControls = it)
                                onPersist(state)
                            },
                            title = text.iosControls,
                            summary = text.iosControlsDescription,
                        )
                        if (supported("playerGlass")) SwitchPreference(
                            checked = state.playerGlass,
                            onCheckedChange = {
                                state = state.copy(playerGlass = it)
                                onPersist(state)
                            },
                            title = text.playerGlass,
                            summary = text.playerGlassDescription,
                        )
                        if (supported("playerGlass")) OverlayDropdownPreference(
                            items = styleLabels,
                            selectedIndex = currentStyleIndex,
                            title = text.popupGlassStyle,
                            summary = text.popupGlassStyleDescription,
                            onSelectedIndexChange = { index ->
                                styles.getOrNull(index)?.let { style ->
                                    state = state.copy(popupGlassStyle = style)
                                    onPersist(state)
                                }
                            },
                        )
                        OverlayDropdownPreference(
                            items = monetLabels,
                            selectedIndex = currentMonetIndex,
                            title = text.monetCoverColor,
                            summary = text.monetCoverColorDescription,
                            onSelectedIndexChange = { index ->
                                monetModes.getOrNull(index)?.let { mode ->
                                    state = state.copy(monetMode = mode)
                                    onPersist(state)
                                }
                            },
                        )
                        if (supported("playerAppearance")) SwitchPreference(
                            checked = state.playerHandle,
                            onCheckedChange = {
                                state = state.copy(playerHandle = it)
                                onPersist(state)
                            },
                            title = text.playerHandle,
                        )
                        if (supported("playerAppearance")) SwitchPreference(
                            checked = state.systemCorners,
                            onCheckedChange = {
                                state = state.copy(systemCorners = it)
                                onPersist(state)
                            },
                            title = text.systemCorners,
                        )
                        if (supported("volumeBar")) SwitchPreference(
                            checked = state.volumeBar && !oplusUnsupported,
                            enabled = !oplusUnsupported,
                            onCheckedChange = {
                                if (!oplusUnsupported) {
                                    state = state.copy(volumeBar = it)
                                    onPersist(state)
                                }
                            },
                            title = text.volumeBar,
                            summary = if (oplusUnsupported) text.volumeBarOplusUnsupported else null,
                        )
                    }
                }

                item("sharing") {
                    SmallTitle(text = text.shareAndDownload)
                    Card(modifier = Modifier.fillMaxWidth()) {
                        if (supported("sharing")) SwitchPreference(
                            checked = state.sharing,
                            onCheckedChange = {
                                state = state.copy(sharing = it)
                                onPersist(state)
                            },
                            title = text.sharing,
                            summary = text.sharingDescription,
                        )
                        if (supported("contentDownloads")) SwitchPreference(
                            checked = state.contentDownloads,
                            onCheckedChange = {
                                state = state.copy(contentDownloads = it)
                                onPersist(state)
                            },
                            title = text.contentDownloads,
                            summary = text.contentDownloadsDescription,
                        )
                    }
                }

                item("automix") {
                    SmallTitle(text = text.autoTransition)
                    Card(modifier = Modifier.fillMaxWidth()) {
                        if (supported("autoTransition")) SwitchPreference(
                            checked = state.autoTransition,
                            onCheckedChange = {
                                state = state.copy(autoTransition = it)
                                onPersist(state)
                            },
                            title = text.autoTransition,
                            summary = text.autoTransitionDescription,
                        )
                        if (supported("autoTransition")) OverlayDropdownPreference(
                            items = durationLabels,
                            selectedIndex = currentDurationIndex,
                            title = text.autoTransitionDuration,
                            summary = text.autoTransitionDurationDescription,
                            onSelectedIndexChange = { index ->
                                durations.getOrNull(index)?.let { seconds ->
                                    state = state.copy(autoTransitionDuration = seconds)
                                    onPersist(state)
                                }
                            },
                        )
                        if (supported("autoTransition")) SwitchPreference(
                            checked = state.autoTransitionSpeedMatch,
                            onCheckedChange = {
                                state = state.copy(autoTransitionSpeedMatch = it)
                                onPersist(state)
                            },
                            title = text.autoTransitionSpeedMatch,
                            summary = text.autoTransitionSpeedMatchDescription,
                        )
                        if (supported("autoTransition")) SwitchPreference(
                            checked = state.autoTransitionAnimate,
                            onCheckedChange = {
                                state = state.copy(autoTransitionAnimate = it)
                                onPersist(state)
                            },
                            title = text.autoTransitionAnimate,
                        )
                    }
                }

                item("save") {
                    Button(
                        onClick = { onPersist(state) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(text = text.save)
                    }
                }

                item("status") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                            Text(text = text.currentRun)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = status.joinToString("\n"),
                                style = TextStyle(
                                    fontSize = 8.sp,
                                    lineHeight = 12.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun Context.findActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}
