# 更新日志 / Changelog

## v1.4.9 / 31

- 合入上游 v1.4.2 之后 main 上的三项改进（此前 1.4.8-beta.1 误用旧文件覆盖）：
  - SuperLyric / LyricGetter 客户端 SDK 打包进 code.jar，修复系统歌词桥接在未内置 SDK 的宿主环境不可用的问题；
  - 上游 irregular artwork recovery 修复与 ArtworkAspectDiag 更新；
  - 设置页下拉框回退：当 Compose `ComputedStateKt` 缺失或 Android < 13 时改用 `OverlayDropdownPreference`，避免 `NoClassDefFoundError`；同时保留本 fork 对液态玻璃开关、自动过渡、把手/圆角/音量条的删除。
- 保留 1.4.7/1.4.8 的 AM++ 1.7.6 独立播放器兼容检测与精简设置。

## v1.4.8 / 30

- 移除播放页顶部拖拽把手、跟随系统屏幕圆角、播放页音量条三项功能：设置页删除对应开关，插件不再安装 PlayerPageChromeIntegration 与 PlayerVolumeIntegration；旧 settings.json 中的 player_handle / system_corners / volume_bar 不再生效。

## v1.4.7 / 29

- 适配 AM++ 1.7.6-beta.4 的独立 Compose 播放器（StandalonePlayer）：启动时检测宿主独立播放器，停用基于 Apple 原生播放页 View 的旧能力（词幕/系统歌词投递、iOS 控制按钮、音量条、播放页把手/圆角、莫奈取色、封面恢复、播放页 TTML 下载），避免对宿主自绘界面做无效注入或干扰；保留专辑/艺术家页内容下载与卡片分享。
- 彻底移除自动过渡功能：设置页删除「自动过渡」分组（开关、时长、速度匹配、封面动画），插件不再安装 AutoTransitionIntegration、队列 ∞ 按钮、进度条和音频分析 Hook。
- 液态玻璃播放页与玻璃弹窗样式保持移除；设置页只保留下载、分享、诊断日志与运行状态（旧版宿主仍显示其余可用增强）。
- 设置页继续即时保存，无底部重复保存按钮；诊断与状态文字使用更大字号。

## v1.4.6 / 28

- 移除「启用液态玻璃界面」与「玻璃弹窗样式」设置项，并停止安装音质弹窗、播放页更多菜单、删除确认、睡眠定时四项玻璃能力；旧配置里的 `player_glass` 不再生效。
- 设置页随开关即时保存，移除底部重复的「保存设置」按钮。
- 诊断日志说明与运行状态文字调大一号，便于阅读。

## v1.4.5 / 27

- 修复 Apple Music 7.1.0 / 1635 下载按钮取色：7.1.0 的专辑/艺术家标题由 Compose 绘制、取不到原生 TextView，改为对按钮四周 16dp 环带（跳过按钮自身像素）逐通道取中位数，再按 WCAG 对比度选白色或深色；250ms 节流，新颜色需连续两次采样一致才切换，消除艺术家页在白色/深色之间跳动。按钮现在始终绘制圆底（浅底→深色图标+浅色圆底，深底→白色图标+深色圆底），并保留按下 ripple。日志仍为 `content_download: ink source=sample color=…`；`source=title` 仅用于仍有原生 TextView 的旧版页面。
- 关闭自动过渡后重开 Apple Music，播放队列的 ∞ 胶囊以未激活样式保留（不再消失）：自动过渡模块改为按 profile 支持安装，是否运行仍由运行态开关门控；点击 ∞ 可开启宿主 AutoMix，再点关闭；关闭期间不调用 Apple crossfade、不运行过渡计划。
- 修复宿主「自动混音」关闭后插件自动过渡被写回开启：新增纯路由 `AutoMixRouting`（OFF / HOST / PLUGIN），宿主关闭后保持关闭，不再静默接管；宿主开启时插件仍让位；插件设置页开关不再直接改写宿主 `auto_mix_enabled`。

## v1.4.2 / 24

上一正式版：**v1.4.1 / 23**。本版适配 **Apple Music 7.1.0 / 1635**，并合入歌词翻译实时刷新、AutoMix 高清封面保留、液态玻璃「更多」菜单兼容、AM++ 1.7.5 设置页对齐和全局系统莫奈取色。

### 适配

- 新增 `7.1.0 / 1635` profile（`applemusic-1635.json`）。上游在 Pixel 8 Pro / Android 17 上真机验证：播放页、动态封面视频、音量条、词幕、分享、下载、液态玻璃、莫奈取色与自动过渡全部启用。
- 保留 1606、1607、1609、1611、1613、1614、1622、1626、1629、1631 旧 profile；1631 profile 同步更新 Lyricon observer 与莫奈契约。

### 词幕与系统歌词

- 修复切歌后延迟到达的歌词或翻译不刷新：歌词、翻译到达或切换翻译开关时立即刷新词幕与系统歌词投递。
- 同曲目键重复更新时不再丢弃翻译；三句系统歌词投递通道同步行为一致。

### 自动过渡

- 过渡期间持续记录最新到达的高清封面；溶解结束或超时后使用最新图，不再被模糊低清占位封面覆盖。
- 按剩余曲目时长校准过渡时长和等功率淡入淡出曲线，避免播完后音量突跳。
- 取消全局 session-0 Equalizer，避免 Android 12–17 过渡开始/结束时出现突然的音量下降与回升。
- 保留本 fork 的队列 ∞ 总开关、宿主/插件互斥接管和 ExoMediaPlayer 重捕获逻辑；1635 上仍按 1631 的流程接管。

### 液态玻璃与设置页

- 液态玻璃「更多」菜单容忍第三方插件注入的额外条目，注入项正常显示并可点击。
- 1631 的懒加载 ActionSheet 在 `Dialog.show` 时先 `create()` 再读取 decor，恢复液态玻璃菜单。
- 对齐宿主 AM++ 1.7.5：Miuix 0.9.5-rc05、navigationevent 1.2.0；移除会在新宿主上直接失败的无用契约解析。
- 设置页创建失败时降级为原生错误页，不再让宿主停用整个插件；损坏的 settings JSON 回退默认值。

### 莫奈取色

- 新增全局「系统动态取色」模式，支持浅色/深色主题，排除播放页与歌词页；原「歌曲封面」模式保持仅控制件/强调色范围。
- 旧版设置值保持兼容解码。

### 兼容性

- 面向 Apple Music 7.1.0 / 1635 与 AM++ 1.7.5 验证；旧 profile 保留。
- 1635 的真机验证来自上游 PR #16；本 fork 新增的队列 ∞ 总开关、宿主/插件互斥和 1631 上的本地修复仍需真机复测。

## v1.4.1 / 23

上一正式版：**v1.4.0 / 22**。本版适配 **Apple Music 7.1.0-beta / 1631**，并集中修复队列 AutoMix、宿主/插件自动过渡联动、异形封面和下载按钮问题。

### 适配

- 新增 Apple Music **7.1.0-beta / 1631** profile，播放页、词幕、分享、下载、液态玻璃、音量条、莫奈取色和自动过渡全部启用。
- 保留 1606、1607、1609、1611、1613、1614、1622、1626、1629 profile。

### 队列页 AutoMix

- 修复重复注入和旧按钮残留：注入前递归清理旧 marker，只有位于当前 `player_action_buttons` 行的按钮才算有效。
- 四个按钮统一等宽、等间距并居中，修复 ∞ 与右侧按钮贴紧、整体偏左的问题。
- 关闭状态图标改为高不透明白色，打开状态按按钮背景自动取黑/白，修复浅色背景上看不见的问题。
- 队列 ∞ 改为**总自动过渡开关**：
  - 宿主 AutoMix 打开时，插件自动过渡强制关闭，设置页开关自动关闭，∞ 保持点亮；
  - 宿主 AutoMix 关闭时，插件自动过渡自动接管，设置页开关自动打开，∞ 保持点亮；
  - 点击已点亮的 ∞ 会同时关闭宿主和插件；再次点击会打开宿主 AutoMix。
- 设置页与队列按钮双向同步；设置页每 500ms 跟随实际运行态。

### 自动过渡

- 修复关闭宿主 AutoMix 后插件自动过渡不生效：重新把 Apple crossfade 状态恢复为 `AUTOMATIC`。
- 修复设置页保存导致插件重载后 `ExoMediaPlayer` 丢失、crossfade 未重新应用的问题：在 `getCurrentPosition/getDuration` 首次捕获 player 时恢复状态。
- 修复插件接管后封面过渡不触发：宿主空白占位期间保留上一张封面，真正新图到达时进入 `triggerCoverDissolve`。
- 宿主 AutoMix 与插件自动过渡保持运行时互斥，避免两套过渡同时处理同一次切歌。
- 手动切歌不再出现约 1 秒白色占位。

### 异形封面

- Card 比例改为按实际 `ImageView` drawable 计算，不再被下一首预加载的 MediaSession metadata 提前改形状。
- 异形封面保持竖长，正常封面恢复方形；修复正常封面被裁成上一首异形比例且不恢复的问题。
- 新图切换时避免旧 card 中绘制新图造成的一帧裁切/拉伸。
- 宿主 AutoMix 过渡期间不改 card、不调用会取消宿主动画的 `player-artwork-resize`；宿主动画结束后再恢复正确比例。

### 下载按钮

- 专辑页下载按钮优先使用原生 `collection_header_title` 文字色作为 ink，同时设置图标与胶囊背景，实现浅色/深色自动取色。
- 保持 PixelCopy 采样作为增强；滚动时按钮保持在最前，避免被列表覆盖。
- 艺术家页下载按钮继续使用原生标题色，并保留现有定位逻辑。

### 诊断日志

- 设置页新增「诊断日志 → 导出诊断日志」，输出到 `Download/AM++/ampp-diagnostics-*.txt`。
- 导出文件包含插件/宿主/Android/设备/PID、插件日志和 Logcat 快照；新增未捕获异常记录。
- 日志头部 `host` 改为真实 AM++ 版本，不再显示 `unknown`。
- 发布版默认降噪：不再逐帧打印 `artwork_aspect`、`player_artwork`、封面占位、`TRANSITION tick`、UI 调度等噪声，只保留启动、安装、Hook、状态切换、错误和崩溃等主要日志。

### 兼容性

- 面向 Apple Music 7.1.0-beta / 1631 与 AM++ 1.7.4 验证。
- 旧 profile 保留；仍未验证的宿主构建继续按 profile 门控。

## v1.4.0 / 22

- 合并原独立「AM 莫奈取色」插件：关闭 / 仅播放页 / 整个应用三档，后台封面取色、按封面缓存、Oklab 色彩推导、资源 Hook、已 inflate 视图渐变和状态色重建均并入媒体插件。
- 包含 Monet 1.0.1 对非液态玻璃底栏的修复（对应原 Monet 仓库 issue #1）：`ColorStateList` 选择器逐个状态替换已知原生/插件颜色，不要求开启液态玻璃。
- 1622/1626 使用资源名自校验 Monet 契约；缺少资源时 fail-open。原 Monet 仓库 issue #2 的 1622 请求由合并后的媒体插件承接，但仍需真实设备确认视觉效果。
- 完成 Apple Music 7.1.0-beta / 1629 适配：1629 大规模重新混淆（AndroidX/media3/compose 符号全部重排），全部方法/字段契约已按 1629 APKM 逐项重映射——101 项方法契约、39 项字段契约静态验证全部命中，profile 验证证据 190/190 通过。Monet、词幕、系统歌词投递、iOS 控制按钮、液态玻璃弹窗、音量条、播放页外观、AutoMix、更多菜单定制均按证据开启。
- 1629 上**内容下载与卡片分享未适配**：分享面板结构重做（原歌曲分享 Fragment 已不存在）、compose 语义内部结构与 TTML 加载回调捕获方式变化过大，无法在不猜测的情况下安全映射；两项功能在 1629 隐藏且不安装 hook，待后续版本补齐。
- 1629 适配仅有静态 DEX 证据，未经真机运行验证；`runtimeVerified` 保持 false。
- 1629 卡片分享完整重映射：分享流程在 1629 被重构（统一分享对话框 `erg`、分享源 `jbj`、选项 `jbj$a`、歌曲分享面板 `naj`、贴纸视图 `hcj`），全部零件已按签名与语义逐项定位并静态验证，卡片分享在 1629 重新开启。
- 移除「媒体通知歌词」投递方式：改写媒体会话标题的实现被报告无效，剩余投递方式（魅族 Ticker、SuperLyric、Lyric Getter）不受影响。
- 1629 内容下载完整重映射：compose 语义体系（`fzi`/`bzi`/`syi`/`ieh`/`del`/`qzi`/`y9`/`dh0`）逐项定位；TTML 加载捕获逻辑重写——1629 的协程状态机不再携带 resume-label（其「是否重入」标记被压缩成布尔位），捕获改为可选读取并在缺失时回退到加载器首参，老版本行为不变。内容下载在 1629 重新开启。
- 新增 `featureSupport` profile 门控，部分适配的宿主版本可以只暴露有证据支持的功能。

## v1.3.7 / 19

**v1.3.7 (19)** — Apple Music 7.0.1 (1622) 适配：新增 1622 宿主 profile，更新播放器按钮行、播放页进度/音量、歌词 Fragment、分享与下载等契约映射；AM++ 宿主需使用 v1.6.9 或更新版本。（HXJ）
Apple Music 7.0.1 (1622) adaptation: adds the 1622 host profile and remaps player buttons, progress/volume, lyrics fragment, sharing and download contracts. Requires AM++ host v1.6.9 or newer. (HXJ)

- 新增 Apple Music 7.0.1 (1622) profile / Adds the Apple Music 7.0.1 (1622) profile.
- 更新 1622 类名、字段、方法与资源映射 / Updates 1622 class, field, method and resource mappings.
- 播放页音量条、自动过渡、iOS 控制按钮、音质/删除/睡眠弹窗在新版本上保持可用 / Volume bar, AutoMix, iOS controls and glass dialogs remain available on the new version.

最新版本在前。Newest first.

## v1.3.6 / 18

**v1.3.6 (18)** — 正式版：设置页改由 AM++ 宿主提供标题栏，插件通过滚动比例桥接驱动宿主 Miuix 大标题折叠/展开；按 Miuix 官方设置页标准重做分类卡片、开关、保存按钮和「弹窗液态玻璃样式」下拉；修复 1614 上「词幕集成」被旧 1613 条件隐藏；同步上游最新歌词投递能力（魅族 Ticker、媒体通知歌词、SuperLyric、Lyric Getter）；自动过渡说明补充需关闭 Apple Music 交叉渐入渐出。（HXJ）
Official release: works with the full-screen plugin settings page in AM++ 1.6.9 and rebuilds it with Miuix's standard settings components (grouped cards, switches, save button and the popup-glass dropdown); restores the Lyricon switch on 1614 which an old 1613-only condition hid; syncs the latest upstream lyric delivery options (Meizu Ticker, media notification, SuperLyric, Lyric Getter); adds the note that Apple Music Crossfade must be off for Auto-Transition. (HXJ)

- 插件设置页改为全屏页面，不再使用二级弹窗 / Plugin settings is a full-screen page instead of a secondary popup.
- 设置页按 Miuix 官方设置示例重做：`Scaffold`、`Card`、`SmallTitle`、`SwitchPreference`、`Button` 均使用默认主题样式 / Rebuilt following Miuix's official settings example; Scaffold, Card, SmallTitle, SwitchPreference and Button use defaults.
- 「弹窗液态玻璃样式」改用 Miuix 官方 `OverlayDropdownPreference`，删除自定义 Popup 定位和阴影 / Uses Miuix's official OverlayDropdownPreference; custom Popup positioning and shadow removed.
- 设置页背景改为 `MiuixTheme.colorScheme.surface`，与 AM++ 设置页一致 / Background now uses MiuixTheme.colorScheme.surface, matching AM++ settings.
- 1614 上「词幕集成」恢复显示，不再被 `hostVersionCode < 1613` 条件隐藏 / Lyricon is visible again on 1614, no longer hidden by the hostVersionCode < 1613 condition.
- 新增「状态栏歌词（魅族 Ticker）」「媒体通知歌词」「SuperLyric 投递」「Lyric Getter 投递」设置项，跟随上游 1.3.5 / Adds the Meizu Ticker, media notification, SuperLyric and Lyric Getter settings from upstream 1.3.5.
- AutoMix 自动过渡、变速匹配和切歌封面过渡保持 / AutoMix transition, beat match and cover transition are retained.
- 自动过渡说明补充：「开启自动过渡需关闭 Apple Music 交叉渐入渐出功能，否则无法生效」 / Adds the note that Auto-Transition requires Apple Music Crossfade to be off.
- 插件设置页改由宿主提供标题栏和返回按钮，插件仅上报滚动比例；宿主 Miuix `TopAppBar` 负责上滑折叠/下拉展开和退出动画 / Host-owned title bar and back; the plugin reports scroll fraction so the host Miuix TopAppBar collapses/expands and animates the exit.
- 播放页音量条改用原生播放进度条取色（`player_seekbar_color` / `player_progress_path_color`），保留原生 alpha，音量填充与轨道可见 / Player volume bar now uses the native seek-bar colors and alpha.
- 队列页自动过渡按钮改用相邻原生按钮的实时激活/未激活颜色，移除固定叠加色 / AutoMix queue button uses the live native active/inactive colors, with no hardcoded tint overlay.

更新日志 / Changelog: [CHANGELOG.md](https://github.com/Kifranei/AM-plus-plus-media-plugin/blob/v1.3.6/CHANGELOG.md)

## v1.3.5 / 17

- 移除桌面歌词（逐字）悬浮窗及设置开关；状态栏歌词（魅族 Ticker）、媒体通知歌词、SuperLyric、Lyric Getter 保留。
  Removes the desktop/floating word-by-word lyrics overlay and its setting; status-bar (Meizu Ticker), media-notification, SuperLyric and Lyric Getter delivery remain.
- 自动过渡（AI DJ / AutoMix）：恢复封面溶解与进度条光效，修复歌词页标志残留导致跳过封面溶解；音频过渡不变（HXJ）。
  AutoMix: restores the cover dissolve and progress glow, fixing a stuck lyrics-page flag that skipped the dissolve; audio transitions unchanged (HXJ).
- 项目介绍更新为 Apple Music 7.0.0 / 1614（HXJ）。 / Project intro updated for Apple Music 7.0.0 / 1614 (HXJ).

## v1.3.5-Pre / 17（预发布 / Pre-release）

新增五个系统歌词投递选项，复用词幕的 Apple Music 歌词与时间轴捕获，**全部默认关闭**，适配 Apple Music 1606–1614。
Adds five system lyric delivery options that reuse the Lyricon lyric/timing capture; **all off by default**; Apple Music 1606–1614.

- 状态栏歌词（魅族 Ticker）：通过 Flyme Ticker 通知在魅族状态栏显示当前歌词 — **待测试** / Status-bar lyrics (Meizu Ticker) — **Pending testing**
- 桌面歌词（逐字）：系统悬浮窗显示当前歌词，有逐字时间轴时高亮到字；需为 Apple Music 开启「显示在其他应用上层」 — **待测试** / Desktop lyrics (word-by-word overlay; requires "Display over other apps" for Apple Music) — **Pending testing**
- 媒体通知歌词：将当前歌词写入媒体通知标题，供蓝牙设备、车机或系统媒体中心显示 — **待测试** / Media notification lyrics — **Pending testing**
- SuperLyric 投递：向 SuperLyric 模块发送当前歌词（含逐字，若可用），未安装时跳过 — **待测试** / SuperLyric delivery — **Pending testing**
- Lyric Getter 投递：向 Lyric Getter 发送当前歌词，未安装时跳过 — **待测试** / Lyric Getter delivery — **Pending testing**

## v1.3.4 / 16

v1.3.4 / 16 适配 Apple Music 7.0.0-beta / 1613，并修复 1613 上词幕状态栏歌词无法启动（1613 的歌词指针字段由 `g1` 改为 `f1`，旧名称仍存在但类型为 int）；平板横屏双栏播放页不再显示重复的把手（宽度 ≥ 600dp 时由宿主/AM++ 提供把手）。profile 校验脚本现按精确类型／签名检查词幕、音质对话框和卡片分享的命名成员。新增 Apple Music 7.0.0-beta / 1613 profile `applemusic-1613.json`，由 1611 逐项按 1613 DEX 重新映射（39 个类改名（含 a7.d），如 `player.y`→`x`、`fragment.m`→`l`、`fragment.e`→`d`、`androidx.fragment.app.l`→`n`；字段普遍前移一位，如 `PlayerMainFragment.b0`→`a0`、`BottomSheetBehavior.o0`→`n0`；卡片分享观察者 `commerce.activities.m`→`a7.d`；「更多」菜单点击方法改回 `z(int, View, item)`），并用 1613 APK 校验全部符号与资源名。Hook 改为严格失败开放：回调在暂存副本上运行，抛出异常时宿主调用保持原样、不再让 AM++ 停用整个插件，同一 Hook 失败 3 次后仅注销该 Hook。新增测试诊断：所有诊断行以 `media-diag:` 开头，写入 LSPosed 日志、logcat 标签 `AMPP-media` 及插件数据目录 `media-diag.log`，包括启动时的宿主版本／profile、每个功能的 ACTIVE／UNSUPPORTED／FAILED、启动自检列出的全部无法解析的合约（类.方法(参数) 或 类.字段:类型），以及运行中失败的 Hook 成员。测试者提交日志时请过滤 `media-diag:`。

v1.3.4 / 16 adapts to Apple Music 7.0.0-beta / 1613 and fixes Lyricon status-bar lyrics not starting on 1613 (the lyrics pointer field moved from `g1` to `f1`; the old name still exists as an int); the two-pane tablet-landscape player no longer shows a duplicate drag handle (at ≥ 600dp the host/AM++ provides it). The profile verifier now checks exact types/signatures for the Lyricon, audio-quality dialog and card-sharing named members. Adds the Apple Music 7.0.0-beta / 1613 profile `applemusic-1613.json`, remapped from 1611 against the 1613 DEX (39 class renames, most fields shifted by one letter, card-sharing observer `commerce.activities.m` → `a7.d`, More-menu click back to `z(int, View, item)`), with all symbols and resource names verified against the 1613 APK. Hooks are now strictly fail-open: callbacks run on a staged copy of the call, a throwing callback leaves the host call untouched and no longer makes AM++ stop the whole plugin, and a hook failing 3 times unregisters only itself. Tester diagnostics: every line starts with `media-diag:` (LSPosed log, logcat tag `AMPP-media`, and `media-diag.log` in the plugin data directory) and covers host build/profile at startup, each capability's ACTIVE/UNSUPPORTED/FAILED result, a startup self-check listing every unresolved contract, and any failing hook member at runtime.

v1.3.4 / 16 同时新增 Apple Music 7.0.0 / 1614 profile `applemusic-1614.json`（1614 的 versionName 为 `7.0.0`，不再带 `-beta`；profile 仍按包名 + 版本名 + 版本号精确匹配）。由 1613 逐项按 1614 DEX 重新核对：引用的类均未改名，仅 `utils.Q0$a`→`R0$a`（CJK 判定）；RecyclerView.Adapter 覆写方法整体后移一位：`player.x` 的 `V`→`W`（CJK 逐字动画）、`k`→`l`、`m`→`n`、`n0`→`o0`，「更多」菜单适配器 `Z6.d.m`→`n`、`Z6.b.l`→`m`，`ea.a` 的 `w`→`x`、`k`→`l`；其余字段、方法与资源名不变，并用 1614 APK 校验全部符号与资源名。

v1.3.4 / 16 also adds the Apple Music 7.0.0 / 1614 profile `applemusic-1614.json` (1614 reports versionName `7.0.0` without `-beta`; selection is still exact on package + version name + version code). Re-resolved from 1613 against the 1614 DEX: no referenced class was renamed except `utils.Q0$a` → `R0$a` (CJK predicate); RecyclerView.Adapter overrides shifted by one letter: `player.x` `V`→`W` (CJK karaoke animation), `k`→`l`, `m`→`n`, `n0`→`o0`; More-menu adapter `Z6.d.m`→`n`, `Z6.b.l`→`m`; `ea.a` `w`→`x`, `k`→`l`. All other fields, methods and resource names are unchanged, and every symbol and resource name is verified against the 1614 APK.

## v1.3.3 / 15

v1.3.3 / 15 修复专辑详情页标题带「E」（Explicit）标识时下载按钮消失：标题行把标识与标题放在同一文本节点（内联占位符／附加「E」），旧逻辑要求文本与专辑名严格相等，匹配失败后按钮被隐藏。现改为容忍标题后仅跟随 Explicit／Clean 标识的文本（精确匹配优先），按钮定位到包含标识的行尾；原生 TextView 标题若以复合图标显示标识也会避开。适用于 Apple Music 1606/1607/1609/1611（共用同一实现），并新增单元测试。

v1.3.3 / 15 fixes the album-page download button disappearing when the title carries the "E" (explicit) badge: the title row puts the badge in the same text node (inline placeholder / trailing "E"), while the old lookup required the text to equal the album name exactly, so no anchor was found and the button was hidden. Matching now tolerates a title followed only by an Explicit/Clean badge (exact matches still win) and places the button after the end of the line including the badge; a native TextView title whose badge is a compound drawable is also cleared. Applies to Apple Music 1606/1607/1609/1611 (shared code); unit tests added.

## v1.3.2 / 14

v1.3.2 / 14 新增专辑详情页「专辑封面（静态 JPEG，原始最大尺寸）」下载，与动态封面分开，适用于 Apple Music 1606/1607/1609/1611；另修复在较新 AM++（含 Apple Music 1611 适配构建）上打开播放页「更多」菜单时的崩溃 `NoSuchMethodError: drawBackdrop-QPzRGKA$default`：AM++ 的 `drawBackdrop` 签名（编译器改写的方法名与参数）已变化（新增 `minLayerSize`），旧版插件按旧签名直接调用。现通过反射解析宿主实际签名（兼容旧 14 参数与新 15 参数），并在不可用或失败时退回为普通半透明圆角面板，不再让宿主崩溃。「更多」菜单、音质弹窗、删除确认/睡眠定时弹窗均已改用该兼容层；校验脚本禁止直接引用该改写方法名。同时修复弹窗回归：兼容层的 Kotlin `$default` 掩码曾把扩展接收者计入位序，导致高光与着色表面丢失（磨砂变透明）；现按声明参数位序计算并加单元测试。音质弹窗、删除确认等弹窗改用与 AM++ 底栏一致的液态玻璃材质（vibrancy + 4dp 模糊、24dp 透镜、0xFF121212 40% 着色面、宿主默认高光描边，无蓝色边框）；删除确认弹窗文字为白色，主要按钮=白色胶囊（「从资料库删除」为红字），次要=半透明玻璃胶囊。新增「弹窗液态玻璃样式」下拉设置（同底栏 / 同更多菜单 / 无磨砂（早期效果），默认同底栏）；「无磨砂」补回与更多菜单相同的中性白渐变描边（仍无着色面、不启用宿主默认高光）；「同底栏」裁剪到 32dp 圆角避免方角描边；睡眠定时／删除确认／音质弹窗统一实时取样背景（与更多菜单相同的 live PixelCopy）。

v1.3.2 / 14 adds a separate "Album cover (still JPEG, full resolution)" download on the album page (distinct from the animated cover; Apple Music 1606/1607/1609/1611) and fixes a crash when opening the player More menu on newer AM++ builds (including the Apple Music 1611 build): `NoSuchMethodError: drawBackdrop-QPzRGKA\$default`. AM++'s `drawBackdrop` signature (compiler-mangled name and parameters) changed (`minLayerSize` was added) while the plugin called the old one directly. The plugin now resolves the host's real signature reflectively (older 14-parameter and newer 15-parameter forms) and falls back to a plain translucent rounded panel if unavailable or failing, so the host cannot crash. The More menu, audio-quality card and delete/sleep-timer dialogs all use this layer; the verifier forbids direct references to the mangled method. Also fixes a popup regression: the compat layer's Kotlin `$default` mask counted the extension receiver as a bit, dropping the highlight and tint surface (frosted → transparent); it now indexes declared parameters, with unit tests. The audio-quality card, delete confirmation and similar popups now use the same liquid glass as the AM++ bottom bar (vibrancy + 4dp blur, 24dp lens, 0xFF121212 @ 40% tint, host-default highlight rim, no blue rim); delete-dialog text is white, primary = white pill ("从资料库删除" in red), secondary = translucent glass pill. Adds a "Popup Liquid Glass style" dropdown (Same as bottom bar / Same as More menu / No frost (early look); default bottom bar); "No frost" restores the same neutral white gradient rim as the More menu (still no surface tint; host-default highlight stays off); "Same as bottom bar" clips to 32dp rounded corners (no square rim peek); sleep timer / delete confirmation / audio quality popups all use live PixelCopy backdrop sampling like the More menu.

## v1.3.1 / 13

v1.3.1 / 13 修复 Apple Music 1611 的歌曲／歌词卡片图片分享与保存：1611 把分享进度页的 LiveData 观察者由 `commerce.activities.l` 改为 `commerce.activities.m`，旧 profile 沿用了 1609 的类名，导致 hook 未命中、原生流程接管（与商店地区无关）。1606/1607/1609 不变。同时加强 APK 校验：除符号存在外，还检查分享进度页确实实例化该观察者类，观察者持有／转换进度页与结果封装类型，且结构候选唯一（1606 的类型化字段与 1607+ 的 check-cast 均接受）。新增 DexKit 辅助的后台结构检查（试点，仅卡片分享）：JSON profile 优先；profile 观察者通过反射校验即立即安装全部 hook（含分享按钮），DexKit 仅在后台核对，确认「profile 观察者并非由进度页实例化」且候选唯一时才缓存（按 Apple Music `versionCode`+`lastUpdateTime`，SharedPreferences）并于下次启动生效；DexKit 或原生库不可用只记录 `card_sharing:` 日志，不影响按钮。仅当 profile 观察者本身不可用且 DexKit 无法唯一解析时才不安装。插件包只含 DexKit Java API，`libdexkit.so` 从 AM++ 模块加载。

v1.3.1 / 13 fixes image sharing/saving of song and lyrics cards on Apple Music 1611: 1611 renamed the share-progress LiveData observer from `commerce.activities.l` to `commerce.activities.m`, but the profile kept the 1609 name, so the hook never matched. 1606/1607/1609 are unchanged. The APK verifier is stricter: besides symbol existence it checks that the progress fragment instantiates the observer, the observer holds/casts the progress and result types, and the structural candidate is unique. Adds a DexKit-assisted background structure check (pilot, card sharing only): JSON profile first; if the profile observer passes reflection checks, all hooks (including the share buttons) install immediately, and DexKit only verifies in the background — a confirmed unique mismatch is cached (Apple Music `versionCode`+`lastUpdateTime`, SharedPreferences) and applied on the next launch. DexKit/native problems only log `card_sharing:` and never affect the buttons. Hooks are skipped only if the profile observer itself is unusable and DexKit cannot resolve a unique one. The plugin ZIP ships the DexKit Java API only; `libdexkit.so` loads from the AM++ module.

## v1.3.0 / 12（含 1.2.0 / 11）

v1.3.0 / 12 同时支持 Apple Music 7.0.0-beta / 1606、1607、1609、1611：`assets/profiles.json` 列出全部 profile，插件启动时按宿主的包名 + 版本名 + 版本号精确选择 `applemusic-<版本号>.json`（不做范围或最近版本回退）；新增一个宿主版本只需增加一个 profile JSON 及索引条目，并运行 `scripts/verify-all-profiles.py`。音质弹窗的玻璃现与「更多」菜单一样持续实时取样背景。1611 的宿主 profile（`applemusic-1611.json`，类名、方法名和字段名按 1609 → 1611 重新映射；「更多」菜单点击方法的参数顺序由 `(int, View, item)` 变为 `(item, View, int)`，插件按参数类型传参）。以下为 1.2.0 / 11（1609）适配说明：重新适配 Apple Music 7.0.0-beta / 1609（宿主 profile `applemusic-1611.json`）；移除了平板播放界面的全部修改（平板双栏/紧凑控件/歌词收起等），并移除对封面尺寸设置方法 `fragment.l.E1(boolean, Size)`（1609 中为 `fragment.m`）的 hook，以消除与其他注册的冲突。同时在欧加真（ColorOS / realme UI / OxygenOS）系统上自动禁用播放页音量条：按 `Build.MANUFACTURER`/`Build.BRAND` 及系统属性识别，即使已保存为开启也不安装，设置开关显示为关闭且不可切换。此版本还新增「艺术家特色字标」下载：读取原生 `editorialArtwork["musicContentColorLogoTrimmed"]`（1609 `EditorialImageType.ARTIST_LOGO`），按原始尺寸请求透明 PNG 并保存到 `Download/AM++`，仅在艺术家有字标时显示；CI 改为从 `media-plugin/plugin.json` 读取版本号校验 ZIP。

## v1.1.0 / 10

v1.1.0 将四个玻璃功能合并为「播放页界面启用液态玻璃」。升级时，旧版任一玻璃开关已开启则迁移为开启；明确保存的新开关值优先。把手与系统圆角仍各有独立开关，旧版合并的播放页外观设置会迁移到两项。此版本同时修复媒体按钮冷启动和蓝牙连接后隐藏、全屏封面把手、玻璃动画切角、菜单背景跟手及关闭崩溃，并加入蓝牙设备名称与图标、播放页音量条。

以下为 `1.1.0 / 10` 的历史说明：音量条适应平板、横竖屏及不同 DPI；平板使用较小的歌曲信息和紧凑的底部控件，双栏按 iPad 风格排列，歌词可收起后居中。下方区域按播放时完整封面宽度对齐，暂停时保持宽度，轻微拖动和回弹后保留布局。手机切页保留三个原生动作按钮。静态封面尺寸跟随原生容器，旋转和后台返回时修复失效的背景缓存；保留原生播放／暂停缩放。更多玻璃菜单固定在窗口右上安全区。详情页提供内容下载，兼容动态视频时间轴和 Apple HLS 扩展属性；支持特殊 Logo 字标艺人的下载入口。构建及设备验证范围见 [验证记录](VALIDATION.md) 和 [布局验证](LAYOUT_VALIDATION.md)。

内部10进一步缩小平板播放按钮图形，保留触摸范围；双栏歌词可点击收起，封面和播放控件整列居中，再点重新展开。平板下面的区域按播放时完整封面宽度对齐，暂停时保持宽度，音量条两端的 Flamingo 喇叭图标也收在该范围内；切页临时画面保留原生封面和队列胶囊的圆角，音质标签采用更小的尺寸和适当留白。手机切页保留三个原生动作按钮。音量条的空间预留只使用完成原生布局的实际尺寸，避免高 DPI 下的错误预测量和切页后残留的约束。特殊 Logo 字标艺人页的下载入口位于原生顶部栏的安全空位。验证范围见 [布局修正](LAYOUT_VALIDATION.md)。
