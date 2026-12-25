package dev.kifranei.ampp.media

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.widget.Toast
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.glass.GlassCard
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme
import kotlinx.coroutines.delay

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
    val context = LocalContext.current
    val styles = PopupGlassStyle.values()
    val styleLabels = listOf(text.popupStyleBottomBar, text.popupStyleMoreMenu, text.popupStyleNoFrost)
    val currentStyleIndex = styles.indexOf(state.popupGlassStyle).coerceAtLeast(0)
    val durations = listOf(0, 4, 6, 8, 12, 20, 30)
    val durationLabels = durations.map { text.autoTransitionDurationLabel(it) }
    val currentDurationIndex = durations.indexOfFirst { it == state.autoTransitionDuration }.let { if (it < 0) 0 else it }
    val monetModes = MonetMode.values()
    val monetLabels = listOf(text.monetOff, text.monetCover, text.monetSystem)
    val currentMonetIndex = monetModes.indexOf(state.monetMode).coerceAtLeast(0)
    fun supported(feature: String) = featureSupport[feature] ?: true

    val listState = rememberLazyListState()
    LaunchedEffect(Unit) {
        FileLogger.log("SETTINGS", "page opened; export enabled=${true}")
    }
    LaunchedEffect(Unit) {
        // The queue ∞ button writes the same setting. Poll the running integration so an
        // already-open settings page cannot keep showing a stale "on" switch.
        while (true) {
            AutoTransitionIntegration.currentRuntimeEnabled()?.let { running ->
                if (running != state.autoTransition) state = state.copy(autoTransition = running)
            }
            delay(500)
        }
    }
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
            containerColor = Color.Transparent,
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
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        if (supported("lyricon")) SwitchPreference(
                            checked = state.lyricon,
                            onCheckedChange = {
                                state = state.copy(lyricon = it)
                                onPersist(state)
                            },
                            title = text.lyricon,
                            summary = text.lyriconDescription,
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
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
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
                        if (supported("playerGlass")) SettingsDropdownPreference(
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
                        SettingsDropdownPreference(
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
                            summary = text.playerHandleDescription,
                        )
                        if (supported("playerAppearance")) SwitchPreference(
                            checked = state.systemCorners,
                            onCheckedChange = {
                                state = state.copy(systemCorners = it)
                                onPersist(state)
                            },
                            title = text.systemCorners,
                            summary = text.systemCornersDescription,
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
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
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
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        if (supported("autoTransition")) SwitchPreference(
                            checked = state.autoTransition,
                            onCheckedChange = {
                                state = state.copy(autoTransition = it)
                                HostAutoMix.setEnabled(context, it)
                                onPersist(state)
                            },
                            title = text.enableAutoTransition,
                            summary = text.autoTransitionDescription,
                        )
                        if (supported("autoTransition")) SettingsDropdownPreference(
                            items = durationLabels,
                            selectedIndex = currentDurationIndex,
                            enabled = state.autoTransition,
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
                            enabled = state.autoTransition,
                            onCheckedChange = {
                                state = state.copy(autoTransitionSpeedMatch = it)
                                onPersist(state)
                            },
                            title = text.autoTransitionSpeedMatch,
                            summary = text.autoTransitionSpeedMatchDescription,
                        )
                        if (supported("autoTransition")) SwitchPreference(
                            checked = state.autoTransitionAnimate,
                            enabled = state.autoTransition,
                            onCheckedChange = {
                                state = state.copy(autoTransitionAnimate = it)
                                onPersist(state)
                            },
                            title = text.autoTransitionAnimate,
                            summary = text.autoTransitionAnimateDescription,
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

                item("diagnostics") {
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                            Text(text = "诊断日志")
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "导出包含设备/宿主/插件版本、插件日志和 Logcat 快照的文本文件到 Download/AM++。复现问题后立即导出，把文件发回即可定位。",
                                style = TextStyle(
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                ),
                            )
                            Spacer(Modifier.height(10.dp))
                            Button(
                                onClick = {
                                    FileLogger.log("SETTINGS", "diagnostics export requested")
                                    Thread {
                                        val result = runCatching { LogExport.export(context) }
                                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                                            result.onSuccess {
                                                Toast.makeText(context, "日志已导出：${it.displayPath}（${it.bytes} bytes）", Toast.LENGTH_LONG).show()
                                            }.onFailure {
                                                FileLogger.log("SETTINGS", "diagnostics export failed", it)
                                                Toast.makeText(context, "导出失败：${it.javaClass.simpleName}: ${it.message}", Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    }.start()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(text = "导出诊断日志")
                            }
                        }
                    }
                }

                item("status") {
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                            Text(text = text.currentRun)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = status.joinToString("\n"),
                                style = TextStyle(
                                    fontSize = 10.sp,
                                    lineHeight = 15.sp,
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

internal const val COMPOSE_COMPUTED_STATE_CLASS = "androidx.compose.runtime.ComputedStateKt"

private object MiuixSettingsPageProbe

/** 检测宿主 Compose 运行时是否提供 `ComputedStateKt`，缺失时避免触发 GlassDropdownPopup 的 NoClassDefFoundError。 */
internal fun isComposeComputedStateAvailable(
    classLoader: ClassLoader? = MiuixSettingsPageProbe::class.java.classLoader,
): Boolean = runCatching {
    Class.forName(COMPOSE_COMPUTED_STATE_CLASS, false, classLoader)
}.isSuccess

/** Android 13+ 且宿主提供 `ComputedStateKt` 时才使用液态玻璃下拉框，否则回退至无该依赖的 OverlayDropdownPreference。 */
internal fun canUseGlassDropdown(
    sdkInt: Int = Build.VERSION.SDK_INT,
    hasComputedState: () -> Boolean = ::isComposeComputedStateAvailable,
): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU && hasComputedState()

@Composable
private fun SettingsDropdownPreference(
    items: List<String>,
    selectedIndex: Int,
    title: String,
    summary: String? = null,
    enabled: Boolean = true,
    onSelectedIndexChange: (Int) -> Unit,
) {
    val useGlass = remember { canUseGlassDropdown() }
    if (useGlass) {
        GlassDropdownPreference(
            items = items,
            selectedIndex = selectedIndex,
            backdrop = null,
            enabled = enabled,
            title = title,
            summary = summary,
            onSelectedIndexChange = onSelectedIndexChange,
        )
    } else {
        OverlayDropdownPreference(
            items = items,
            selectedIndex = selectedIndex,
            enabled = enabled,
            title = title,
            summary = summary,
            onSelectedIndexChange = onSelectedIndexChange,
        )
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
