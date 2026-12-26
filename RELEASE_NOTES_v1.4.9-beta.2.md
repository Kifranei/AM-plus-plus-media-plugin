# AM 媒体增强插件 v1.4.9-beta.2 / 31

修复 1.4.8-beta.1 合并时遗漏的上游改进，继续兼容 **AM++ v1.7.6-beta.4**。

## 本版修正

- 合入上游 main 在 v1.4.2 之后的改进：
  - **SuperLyric / LyricGetter 客户端 SDK 打包进 `code.jar`**，修复系统歌词桥接依赖外部 SDK 的问题；
  - **异形封面恢复修复**（`PlayerArtworkRecovery` / `ArtworkAspectDiag`）；
  - **设置页下拉框回退**：当 Compose `ComputedStateKt` 缺失或 Android < 13 时使用 `OverlayDropdownPreference`，避免 `NoClassDefFoundError`。
- 保留本 fork 在 1.4.6–1.4.8 的删除与适配：
  - 删除液态玻璃界面、玻璃弹窗样式；
  - 删除自动过渡及队列 ∞ 按钮；
  - 删除播放页把手、系统屏幕圆角、音量条；
  - AM++ 1.7.6 独立播放器下仅保留下载、分享、诊断与状态。

## 说明

- 版本：`1.4.9 / 31`
- 目标宿主：AM++ `v1.7.6-beta.4`（Apple Music `7.1.0 / 1635`）
- 预览版尚未在 beta 真机上逐项验证。
