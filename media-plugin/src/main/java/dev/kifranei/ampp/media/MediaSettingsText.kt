package dev.kifranei.ampp.media

/** Plugin ZIPs have no Android resource table; keep settings copy in both supported languages. */
internal class MediaSettingsText private constructor(private val chinese: Boolean) {
    private fun text(zh: String, en: String) = if (chinese) zh else en
    val name get() = text("AM 媒体增强", "AM Media Integrations")
    val introduction get() = text("各功能可在下方启用；保存后需完全停止并重新打开 Apple Music 才会生效。",
        "Enable features below. After saving, fully stop and reopen Apple Music for changes to take effect.")
    val lyricon get() = text("启用词幕集成", "Enable Lyricon integration")
    val hdCover get() = text("播放页高清封面", "Player HD artwork")
    val hdCoverDescription get() = text("封面请求放大到 1440px，预取下几首；请先停用独立高清封面插件。新版 AM++ 默认修改播放器，已有该功能，可不开启。", "Upscale artwork requests to 1440px and prefetch upcoming tracks; disable the standalone HD cover plugin first. New AM++ replaces the player by default and already has this; you can leave it off.")
    val hdCoverHome get() = text("主页高清封面", "Home HD artwork")
    val hdCoverHomeDescription get() = text("主页封面（500-849px）放大到 1440px，可单独开启，不依赖播放页高清封面。保存后重开生效。", "Upscale home artwork (500-849px) to 1440px; independent of player HD artwork. Reopen after saving.")
    val artistGpuFix get() = text("歌手页滑动优化", "Artist page scroll optimization")
    val artistGpuFixDescription get() = text("滚动时冻结模糊/渐变层合成（含歌手简介页），停滚恢复原效果，降低 GPU 占用。保存后重开生效。", "Freeze blur/gradient compositing while scrolling and restore on stop. Reopen after saving.")
    val lyriconDescription get() = text("通过词幕模块在播放页显示增强歌词。", "Show enhanced lyrics on the player screen through the Lyricon module.")
    val iosControls get() = text("iOS 媒体输出按钮", "iOS media output button")
    val iosControlsDescription get() = text("使用系统音频输出按钮，并在图标下方显示当前输出设备名称。",
        "Use the system audio output button and show the current output device under the icon.")
    val sharing get() = text("启用系统分享", "Enable system sharing")
    val sharingDescription get() = text("为歌曲卡片和歌词卡片增加系统图片分享和保存到相册入口。",
        "Add system image sharing and Save to Photos to song and lyrics cards.")
    val playerGlass get() = text("启用液态玻璃界面", "Enable Liquid Glass surfaces")
    val playerGlassDescription get() = text("为更多菜单、音质弹窗、删除确认和睡眠定时启用液态玻璃效果。",
        "Apply Liquid Glass to the More menu, audio quality dialog, deletion confirmation, and sleep timer.")
    val popupGlassStyle get() = text("玻璃弹窗样式", "Glass popup style")
    val popupGlassStyleDescription get() = text("作用于睡眠定时、删除确认和音质弹窗；更多菜单保持自身效果。保存后重开 Apple Music 生效。",
        "Applies to the sleep timer, deletion confirmation and audio quality popups; the More menu keeps its own look. Reopen Apple Music after saving.")
    val popupStyleBottomBar get() = text("同底栏", "Same as bottom bar")
    val popupStyleMoreMenu get() = text("同更多菜单", "Same as More menu")
    val popupStyleNoFrost get() = text("无磨砂（早期效果）", "No frost (early look)")
    val qualityGlass get() = text("液态玻璃音质弹窗", "Liquid Glass audio quality dialog")
    val moreGlass get() = text("液态玻璃更多菜单", "Liquid Glass More menu")
    val confirmationGlass get() = text("液态玻璃删除确认弹窗", "Liquid Glass deletion confirmation dialog")
    val sleepGlass get() = text("液态玻璃睡眠定时", "Liquid Glass sleep timer")
    val playerHandle get() = text("播放页拖拽把手", "Player drag handle")
    val playerHandleDescription get() = text("在播放页顶部显示可拖拽的把手。", "Show a draggable handle at the top of the player screen.")
    val systemCorners get() = text("跟随系统屏幕圆角", "Follow system corner radius")
    val systemCornersDescription get() = text("让播放页使用与系统一致的屏幕圆角。", "Match the player screen to the system corner radius.")
    val volumeBar get() = text("播放页音量条", "Player screen volume slider")
    val volumeBarOplusUnsupported get() = text("欧加真（ColorOS / realme UI / OxygenOS）系统暂不支持，已自动禁用",
        "Not supported on ColorOS / realme UI / OxygenOS (OPPO, realme, OnePlus) yet; disabled automatically.")
    val contentDownloads get() = text("页面资源下载", "Page artwork & lyrics downloads")
    val contentDownloadsDescription get() = text("在艺术家和专辑详情页下载图片、MP4 动态封面及介绍；播放页更多菜单或长按歌词按钮下载原始 TTML。保存到 Download/AM++。",
        "Download artwork (including the full-resolution still album cover), MP4 motion artwork and descriptions from artist and album pages. Export original TTML from the player More menu or by holding the lyrics button. Save to Download/AM++.")
    val playerAppearance get() = text("播放页外观", "Player screen appearance")
    val disabled get() = text("已关闭", "Disabled")
    val startupFailed get() = text("启动失败", "Startup failed")
    val save get() = text("保存设置", "Save settings")
    val saved get() = text("已保存，重开 Apple Music 后生效", "Saved. Reopen Apple Music to apply.")
    val saveFailed get() = text("保存失败，点击保存设置重试", "Could not save. Tap Save settings to retry.")
    val lyricsAndMedia get() = text("歌词", "Lyrics")
    val playbackAppearance get() = text("播放页与外观", "Player screen & appearance")
    val shareAndDownload get() = text("分享与下载", "Sharing & downloads")
    val logCleanup get() = text("日志与诊断", "Logs & diagnostics")
    val fantasticLogGuard get() = text("抑制 Fantastic 歌词红色报错", "Suppress Fantastic lyric red error")
    val fantasticLogGuardDescription get() = text("AM++ Fantastic 歌词找不到原生滚动监听时会打红色报错，但不闪退、会自动回退歌词显示，容易误导排查。开启后只把这一条降级为媒体增强诊断信息，其他报错不受影响。保存后重开生效。", "AM++ Fantastic lyrics log a red error when the native scroll listener is missing, but it does not crash and falls back automatically. This downgrades only that entry to media diagnostics; other errors are untouched. Reopen after saving.")
    val currentRun get() = text("本次运行状态", "Current session status")
    val autoTransition get() = text("自动过渡", "Auto-Transition")
    val enableAutoTransition get() = text("启用自动过渡", "Enable Auto-Transition")
    val autoTransitionDescription get() = text("按歌曲的调性、BPM、小节和能量自动选择接歌点与过渡方式；需要关闭 Apple Music 自带的交叉渐入渐出。启用 AM++ 宿主内置的 AutoMix 后，本插件的自动过渡会自动停用，避免重复处理音频。",
        "Chooses transition points from key, BPM, bars, and energy. Apple Music\'s own Crossfade must be off. When AM++\'s built-in AutoMix is enabled, this plugin\'s Auto-Transition is disabled automatically to avoid duplicate audio processing.")
    val autoTransitionDuration get() = text("过渡时长", "Transition duration")
    val autoTransitionDurationDescription get() = text("自动模式会根据尾奏响度在 0～30 秒间选择；不适合过渡时自动跳过。", "Auto mode picks 0–30 s from the outro loudness and skips unsuitable transitions.")
    fun autoTransitionDurationLabel(seconds: Int): String = if (seconds <= 0) {
        text("自动（0～30 秒）", "Auto (0–30 s)")
    } else {
        text("${seconds} 秒", "${seconds} s")
    }
    val autoTransitionSpeedMatch get() = text("速度匹配（Beat Match）", "Speed match (Beat Match)")
    val autoTransitionSpeedMatchDescription get() = text("对即将进入的歌曲做实时时间拉伸；部分机型可能出现音频瑕疵，默认关闭。", "Time-stretches the incoming track in real time. Some devices may produce artifacts; off by default.")
    val autoTransitionAnimate get() = text("封面过渡动画", "Cover transition animation")
    val autoTransitionAnimateDescription get() = text("过渡期间为封面添加溶解动画。", "Add a dissolve animation to the artwork during transitions.")
    val systemLyricDelivery get() = text("系统歌词投递", "System lyric delivery")
    val meizuTicker get() = text("状态栏歌词（魅族 Ticker）", "Status-bar lyrics (Meizu Ticker)")
    val meizuTickerDescription get() = text(
        "通过 Flyme Ticker 通知在魅族状态栏显示当前歌词；不依赖词幕。默认关闭。",
        "Show the current lyric in the Flyme status bar via ticker notifications. Independent of Lyricon. Off by default.")
    val superLyric get() = text("SuperLyric 投递", "SuperLyric delivery")
    val superLyricDescription get() = text(
        "向 SuperLyric 模块发送当前歌词（含逐字，若可用）。未安装模块时自动跳过。默认关闭。",
        "Publish the current lyric to the SuperLyric module (with word timings when available). Skipped if the module is absent. Off by default.")
    val lyricGetter get() = text("Lyric Getter 投递", "Lyric Getter delivery")
    val lyricGetterDescription get() = text(
        "向 Lyric Getter 发送当前歌词。未安装模块时自动跳过。默认关闭。",
        "Publish the current lyric to Lyric Getter. Skipped if the module is absent. Off by default.")
    val monetCoverColor get() = text("莫奈动态取色（Monet）", "Monet dynamic theme")
    val monetCoverColorDescription get() = text(
        "支持歌曲封面仅控件取色，或系统动态取色全局应用（深浅色双兼容，严格保留播放页与歌词页原色）。保存后重开 Apple Music 生效。",
        "Tint controls from the playing song's cover, or apply Android 12+ system dynamic colours across the app (Light & Dark, keeping Player and Lyrics untouched). Reopen Apple Music after saving.")
    val monetOff get() = text("关闭（默认，保持原样）", "Off (default, untouched)")
    val monetCover get() = text("歌曲封面取色（仅控件）", "Song cover (controls only)")
    val monetSystem get() = text("系统动态取色（全局）", "System dynamic color (whole app)")

    companion object {
        fun forLanguage(language: String) = MediaSettingsText(language.equals("zh", ignoreCase = true))
    }
}
