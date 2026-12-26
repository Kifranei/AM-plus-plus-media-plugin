# AM 媒体增强插件

用于 [AM++](https://github.com/Zennmn/AM-plus-plus) 插件系统的媒体增强插件。一个插件统一提供歌词、分享、下载、播放页外观、自动过渡和**莫奈封面取色**功能；设置界面支持中英文。自动过渡支持“宿主 AutoMix / 插件自动过渡”总开关联动。

更新日志见 [CHANGELOG.md](CHANGELOG.md)。下载见 [Releases](https://github.com/Kifranei/AM-plus-plus-media-plugin/releases/latest)。

## 宿主适配状态

插件按 `包名 + versionName + versionCode` 精确选择 profile，不做“最近版本”猜测。

| Apple Music | 状态 |
| --- | --- |
| 7.0.0-beta / 1606、1607、1609、1611、1613 | 完整媒体功能 profile；含显式 Monet 颜色 profile |
| 7.0.0 / 1614 | 完整媒体功能 profile；含显式 Monet 颜色 profile |
| 7.0.1 / 1622、7.0.3 / 1626 | 完整媒体功能 profile；Monet 使用资源名自校验契约（缺少资源时 fail-open） |
| 7.1.0-beta / 1629 | 全部功能已适配：1629 是一次大规模重新混淆，全部方法/字段契约已按 1629 APKM 的 DEX 逐项重映射并静态验证（106 项方法 + 43 项字段契约全部命中；profile 内验证证据 191/191 通过）。分享流程与 TTML 加载捕获在 1629 被重构，插件捕获逻辑已相应重写；静态证据齐全但仍需真机运行确认 |
| 7.1.0-beta / 1631 | 全部媒体功能已适配并在真机验证：队列 AutoMix 总开关、宿主/插件自动过渡互斥接管、异形封面比例、手动切歌封面溶解、专辑下载按钮取色均正常 |
| 7.1.0 / 1635 | 全部媒体功能已适配，上游在 Pixel 8 Pro / Android 17 真机验证（PR #16）：播放页、动态封面视频、音量条、词幕、共享/下载、液态玻璃、莫奈取色与自动过渡。本 fork 的队列 ∞ 总开关与宿主/插件互斥接管仍需在 1635 真机复测 |

## 功能

| 功能 | 说明 |
| --- | --- |
| 莫奈取色 | 从当前播放专辑封面提取 Material You 风格主题色。可选关闭、仅播放页或整个应用；后台取色、按封面缓存、切歌渐变并保持对比度。包含原独立 Monet 插件 1.0.1 的非液态玻璃底栏状态色修复（`ColorStateList` 逐状态替换）。 |
| 词幕集成 | 传递原生及替换歌词、逐词时间轴和播放进度；副行跟随 AM 翻译/注音开关。 |
| 系统歌词投递 | 独立开关：状态栏歌词（魅族 Ticker）、SuperLyric、Lyric Getter；默认关闭。 |
| iOS 媒体控制按钮 | 调用系统音频输出面板，图标和设备名跟随当前输出路由；长名称省略，保留 SharePlay。 |
| 解除分享白名单限制 | 歌曲/歌词卡片增加系统图片分享与保存入口，保留原生选行和字符限制。 |
| 播放页液态玻璃 | 睡眠定时、删除确认、更多菜单、音质弹窗；弹窗材质可选同底栏、同更多菜单或无磨砂。 |
| 播放页顶部把手 / 系统圆角 | 普通封面显示非交互把手；按系统圆角裁剪原生背景与动画层。 |
| 播放页音量条 | iOS 风格音量条，适应手机、平板、横竖屏和不同 DPI；OPlus ROM 自动禁用。 |
| 下载封面、歌词和介绍 | 艺术家/专辑静态与动态封面、艺术家字标、传记、专辑介绍、原始 TTML；保存到 `Download/AM++`。 |
| 自动过渡（AI DJ / AutoMix） | 按调性、BPM、能量和乐句选择接歌点；支持变速匹配与封面过渡动画。需关闭 Apple Music 自带 Crossfade。 |

## 使用

需要包含插件系统 SDK v1 的 AM++。最低 Android 9；歌词分享/保存需要 Android 10+，玻璃音质弹窗需要 Android 13+。

1. 安装并启用支持插件系统的 AM++，完全停止并重开 Apple Music。
2. 从 Releases 下载最新的 `ampp-media-integrations-*.zip`。
3. 在 AM++ 设置的「插件」中导入 ZIP，开启「下次启动启用」，重开 Apple Music。
4. 打开「AM 媒体增强」插件设置，按需开启功能；修改后重开 Apple Music 生效。

插件和各功能默认关闭。设置保存在插件独立目录，升级保留配置。未适配当前宿主的功能不会显示或安装。

## 独立构建与验证

需要 JDK 17+、Android SDK Platform 37.0 和 Build Tools 37.0.0。配置 `ANDROID_HOME` 或 `local.properties` 的 `sdk.dir`：

```powershell
.\gradlew.bat :media-plugin:testDebugUnitTest :media-plugin:lintDebug :media-plugin:pluginZip
python -B scripts/verify-sdk.py
python -B scripts/verify-media-plugin.py media-plugin/build/dist/ampp-media-integrations-1.4.2.zip
```

Linux/macOS 使用 `./gradlew`。产物位于 `media-plugin/build/dist/`。

用自己的 Apple Music 包验证宿主 profile：

```powershell
python -B scripts/verify-host-profile.py apple-music.apkm --glass
python -B scripts/verify-all-profiles.py --apk-dir <包含安装包的目录>
```

仓库携带固定版本的编译用 SDK 与玻璃公共接口 JAR，来源及校验和见 [lib/README.md](lib/README.md)。验收记录见 [VALIDATION.md](VALIDATION.md) 与 [LAYOUT_VALIDATION.md](LAYOUT_VALIDATION.md)。

## 许可证

[GPL-3.0](LICENSE)。第三方来源和许可证见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)，相关声明随插件 ZIP 分发。
