package dev.kifranei.ampp.media

/** Plugin ZIPs have no Android resource table; keep settings copy in both supported languages. */
internal class MediaSettingsText private constructor(private val chinese: Boolean) {
    private fun text(zh: String, en: String) = if (chinese) zh else en
    val name get() = text("AM 媒体增强", "AM Media Integrations")
    val introduction get() = text("各功能可在下方启用。保存后完全停止并重开 Apple Music。",
        "Enable features below. After saving, fully stop and reopen Apple Music.")
    val lyricon get() = text("词幕集成", "Lyricon integration")
    val iosControls get() = text("使用 iOS 媒体控制按钮", "Use the iOS media control button")
    val iosControlsDescription get() = text("调用系统音频输出面板，设备名显示在输出图标下方。",
        "Open the system audio output panel and show the device name under the output icon.")
    val sharing get() = text("解除分享白名单限制", "Remove sharing whitelist restrictions")
    val sharingDescription get() = text("为歌曲卡片和歌词卡片增加系统图片分享和保存到相册入口。",
        "Add system image sharing and Save to Photos to song and lyrics cards.")
    val playerGlass get() = text("播放页界面启用液态玻璃", "Enable Liquid Glass on the player screen")
    val playerGlassDescription get() = text("为睡眠定时、删除确认弹窗、更多菜单和音质弹窗启用液态玻璃效果。",
        "Apply Liquid Glass to the sleep timer, deletion confirmation dialog, More menu, and audio quality dialog.")
    val popupGlassStyle get() = text("弹窗液态玻璃样式", "Popup Liquid Glass style")
    val popupGlassStyleDescription get() = text("作用于睡眠定时、删除确认和音质弹窗；更多菜单保持自身效果。保存后重开 Apple Music 生效。",
        "Applies to the sleep timer, deletion confirmation and audio quality popups; the More menu keeps its own look. Reopen Apple Music after saving.")
    val popupStyleBottomBar get() = text("同底栏", "Same as bottom bar")
    val popupStyleMoreMenu get() = text("同更多菜单", "Same as More menu")
    val popupStyleNoFrost get() = text("无磨砂（早期效果）", "No frost (early look)")
    val qualityGlass get() = text("液态玻璃音质弹窗", "Liquid Glass audio quality dialog")
    val moreGlass get() = text("液态玻璃更多菜单", "Liquid Glass More menu")
    val confirmationGlass get() = text("液态玻璃删除确认弹窗", "Liquid Glass deletion confirmation dialog")
    val sleepGlass get() = text("液态玻璃睡眠定时", "Liquid Glass sleep timer")
    val playerHandle get() = text("播放页顶部把手", "Player screen handle")
    val systemCorners get() = text("播放页系统圆角", "Use system corner radius on the player screen")
    val volumeBar get() = text("播放页音量条", "Player screen volume slider")
    val volumeBarOplusUnsupported get() = text("欧加真（ColorOS / realme UI / OxygenOS）系统暂不支持，已自动禁用",
        "Not supported on ColorOS / realme UI / OxygenOS (OPPO, realme, OnePlus) yet; disabled automatically.")
    val contentDownloads get() = text("下载封面、歌词和介绍", "Download artwork, lyrics and descriptions")
    val contentDownloadsDescription get() = text("在艺术家和专辑详情页下载图片、MP4 动态封面及介绍；播放页更多菜单或长按歌词按钮下载原始 TTML。保存到 Download/AM++。",
        "Download artwork (including the full-resolution still album cover), MP4 motion artwork and descriptions from artist and album pages. Export original TTML from the player More menu or by holding the lyrics button. Save to Download/AM++.")
    val playerAppearance get() = text("播放页外观", "Player screen appearance")
    val disabled get() = text("已关闭", "Disabled")
    val startupFailed get() = text("启动失败", "Startup failed")
    val save get() = text("保存设置", "Save settings")
    val saved get() = text("已保存，重开 Apple Music 后生效", "Saved. Reopen Apple Music to apply.")
    val saveFailed get() = text("保存失败，点击保存设置重试", "Could not save. Tap Save settings to retry.")
    val features get() = text("功能", "Features")
    val lyricsAndMedia get() = text("歌词功能", "Lyrics")
    val playbackAppearance get() = text("播放页与外观", "Player screen & appearance")
    val shareAndDownload get() = text("分享与下载", "Sharing & downloads")
    val currentRun get() = text("本次运行", "Current session")
    val autoTransition get() = text("自动过渡（AI DJ）", "Auto-Transition (AI DJ)")
    val autoTransitionDescription get() = text("按歌曲调性/BPM/小节/能量自动选择接歌点与过渡方式；变速只作用于 incoming renderer。开启自动过渡需关闭 Apple Music 交叉渐入渐出功能，否则无法生效。",
        "Intelligent crossfade with tempo/key matching and beat-matched speed adjustment. Experimental; requires Apple Music 7.0.0-beta. Turn off Apple Music's Crossfade setting, or Auto-Transition will not take effect.")
    val autoTransitionDuration get() = text("淡化时长", "Transition duration")
    val autoTransitionDurationDescription get() = text("自动模式会根据尾奏响度在 0～30 秒间选择；不适合过渡时自动跳过。", "Auto mode picks 0–30 s from the outro loudness and skips unsuitable transitions.")
    fun autoTransitionDurationLabel(seconds: Int): String = if (seconds <= 0) {
        text("自动（0～30 秒）", "Auto (0–30 s)")
    } else {
        text("${seconds} 秒", "${seconds} s")
    }
    val autoTransitionSpeedMatch get() = text("变速匹配（Beat Match）", "Speed match (Beat Match)")
    val autoTransitionSpeedMatchDescription get() = text("实时时间拉伸，部分设备可能有杂音；默认关闭。", "Real-time time-stretch; may add artifacts on some devices. Off by default.")
    val autoTransitionAnimate get() = text("切歌封面过渡动画", "Cover transition animation")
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
    val monetCoverColor get() = text("莫奈取色", "Monet cover color")
    val monetCoverColorDescription get() = text(
        "从当前播放的专辑封面提取主题色；后台取色、按封面缓存、切歌渐变并保证文字对比度。保存后重开 Apple Music 生效。",
        "Derives a theme colour from the playing album cover. Extraction runs in the background, is cached per cover, fades on track changes and keeps text readable. Reopen Apple Music after saving.")
    val monetOff get() = text("关闭（默认，保持原样）", "Off (default, untouched)")
    val monetPlayer get() = text("仅播放页", "Player page only")
    val monetApp get() = text("整个应用", "Whole app")

    companion object {
        fun forLanguage(language: String) = MediaSettingsText(language.equals("zh", ignoreCase = true))
    }
}
