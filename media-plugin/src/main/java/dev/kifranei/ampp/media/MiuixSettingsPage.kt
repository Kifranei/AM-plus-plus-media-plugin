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
    val monetModes = MonetMode.values()
    val monetLabels = listOf(text.monetOff, text.monetCover, text.monetSystem)
    val currentMonetIndex = monetModes.indexOf(state.monetMode).coerceAtLeast(0)
    fun supported(feature: String) = featureSupport[feature] ?: true

    val listState = rememberLazyListState()
    LaunchedEffect(Unit) {
        FileLogger.log("SETTINGS", "page opened; export enabled=${true}")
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
                if (supported("lyricon") || supported("systemLyricDelivery")) item("lyrics") {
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

                // hdCover/artistGpuFix run independently of iosControls/monet, so this
                // group must always be reachable; only the ios/monet rows are gated.
                item("playback") {
                    SmallTitle(text = text.playbackAppearance)
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        if (supported("hdCover")) SwitchPreference(
                            checked = state.hdCover,
                            onCheckedChange = {
                                state = state.copy(hdCover = it)
                                onPersist(state)
                            },
                            title = text.hdCover,
                            summary = text.hdCoverDescription,
                        )
                        if (supported("hdCover")) SwitchPreference(
                            checked = state.hdCoverHome,
                            onCheckedChange = {
                                state = state.copy(hdCoverHome = it)
                                onPersist(state)
                            },
                            title = text.hdCoverHome,
                            summary = text.hdCoverHomeDescription,
                        )
                        if (supported("artistGpuFix")) SwitchPreference(
                            checked = state.artistGpuFix,
                            onCheckedChange = { state = state.copy(artistGpuFix = it); onPersist(state) },
                            title = text.artistGpuFix,
                            summary = text.artistGpuFixDescription,
                        )
                        if (supported("iosControls")) SwitchPreference(
                            checked = state.iosControls,
                            onCheckedChange = {
                                state = state.copy(iosControls = it)
                                onPersist(state)
                            },
                            title = text.iosControls,
                            summary = text.iosControlsDescription,
                        )
                        if (supported("monet")) SettingsDropdownPreference(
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

                item("logCleanup") {
                    SmallTitle(text = text.logCleanup)
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        SwitchPreference(
                            checked = state.fantasticLogGuard,
                            onCheckedChange = { enabled ->
                                if (!enabled) {
                                    state = state.copy(fantasticLogGuard = false); onPersist(state)
                                } else {
                                    // 二次确认：只应在调试时开启，避免掩盖真实报错。
                                    android.app.AlertDialog.Builder(context)
                                        .setTitle(text.fantasticLogGuard)
                                        .setMessage(
                                            "此功能只应在调试时开启，正常使用可不开启：它会把 Fantastic 歌词的红色报错降级为诊断信息，" +
                                                "可能掩盖真实问题。确定开启吗？")
                                        .setPositiveButton("确认") { _, _ ->
                                            state = state.copy(fantasticLogGuard = true); onPersist(state)
                                        }
                                        .setNegativeButton("取消", null)
                                        .show()
                                }
                            },
                            title = text.fantasticLogGuard,
                            summary = text.fantasticLogGuardDescription,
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
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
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
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp,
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
