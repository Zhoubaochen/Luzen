# Luzen · 离线听写

[English](README_EN.md) · **中文**

一款**完全离线**的安卓语音转文字 App。借了 Hex（本地听写、开口即出字、可换模型）和腾讯 Chatterfly（边说边出字、自动断句、过滤口水词、深色玻璃质感 UI）的产品思路，但只做一件事：**把说的话变成可编辑的文字**。没有 AI 改写、没有云端接口、没有账号。

- 包名：`com.luzen`
- 语言/技术：Kotlin + Android Views，minSdk 26，targetSdk 34
- 识别引擎：[sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)（C++ / ONNX Runtime，本机 CPU 推理）
- 版本：`6.13`（versionCode 64）

## 功能

| 能力 | 实现 |
| --- | --- |
| 实时听写 | 流式 Zipformer（中文，INT8），边说边出字 |
| 停止后精转 | 离线 Paraformer / SenseVoice，按静音切句后逐句重算 |
| 长段听写 | 前台服务录音，静音自动断句，连续多句自动累积成一整段 |
| 场景预设 | 速记 / 讨论 / 会议三档，决定停顿阈值、最长片段与识别策略 |
| 标点与断句 | 实时：端点检测 + 补标点；精转：按停顿位置补全角标点 |
| 口水词过滤 | 规则剔除停顿处的「嗯、呃、诶、哎、唔、额」 |
| 术语与同音纠正 | 内置 98 条开发热词、74 条同音纠正表，均支持自定义 |
| 文本编辑 | 结果直接可改，复制、分享、保存 |
| 历史记录 | 本地 JSON；标题可改、标签可加、关键字搜索、按标签/引擎筛选、按时间/时长/标题排序 |
| 逐字听审 | 详情页把每段音频与文字对齐成「歌词」，播放时高亮跟随；带进度条，可点击或拖动跳转 |
| 导出 | 单条复制/分享、整份导出 txt |
| 模型管理 | 应用内一次性下载、本地 `.tar.bz2` 导入、占用统计、删除 |
| 严格离线 | 打开后隐藏一切下载入口，只能导入本地模型 |
| 中英双语 | 全界面即时切换（首页、历史、设置、详情），无需重启 |

## 隐私

- 录音分段写入应用私有目录（`filesDir/segments`），仅用于本地回放与精转；不上传、不联网识别。
- 权限只服务于录音与模型下载：`RECORD_AUDIO`、`INTERNET`、`ACCESS_NETWORK_STATE`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_MICROPHONE`、`POST_NOTIFICATIONS`、`WAKE_LOCK`。网络仅用于「下载模型」，严格离线模式下入口直接隐藏。
- 没有账号、没有统计 SDK、没有广告、没有崩溃上报。

## 界面

深色玻璃质感，单一青绿强调色。首页 = 品牌 + 引擎状态 + 最近一次记录 + 三档场景 chips + 70dp 胶囊录音键；历史页 = 卡片列表 + 底部筛选抽屉；详情页 = 整页阅读（可编辑标题 / 正文 / 标签 / 进度条 / 四格动作 / 通栏「全部复制」）；设置页 = 引擎、模型、场景、热词、纠错、隐私、关于分组。

## 目录结构

```
app/src/main/java/com/luzen/
├── App.kt              应用入口，初始化 Prefs / 模型
├── Prefs.kt            本地偏好（含界面语言）
├── I18n.kt             中英字典 + 布局静态文案替换（L.s / L.t / L.applyActivity）
├── MainActivity.kt     首页：录音、实时上屏、停止后精转、复制/分享、语言自检
├── RecordingService.kt 前台服务录音（锁屏与后台不断流）
├── Recorder.kt         16 kHz 单声道 PCM 采集
├── AsrEngine.kt        sherpa-onnx 封装（流式 / 离线）
├── AudioSplit.kt       按静音切句
├── SegmentStore.kt     分段音频与分段文字（wav + JSON）
├── SegmentPlayer.kt    多段顺序播放、seek、tick 回调
├── Lyrics.kt           文字到时间轴的对齐（按分段真实时长）
├── TextPost.kt         口水词、断句、标点、英文首字母、术语统一
├── Hotwords.kt         内置开发热词
├── Corrections.kt      内置同音纠正表
├── Models.kt           模型清单 + 下载 + 解包 + 本地导入
├── HistoryStore.kt     本地历史存储
├── TagStore.kt         标签存储
├── HistoryActivity.kt  历史列表、筛选抽屉、详情页、逐字听审播放
├── SettingsActivity.kt 设置、模型仓库、热词与纠错编辑、语言切换
├── WaveformView.kt     声浪视图
└── SimpleSwitch.kt     自绘开关
```

## 模型

首次使用需要在「设置 → 离线模型」里安装至少一个**实时引擎**；精转引擎可选（装了更准）。

| 模型 | 大小 | 说明 |
| --- | --- | --- |
| `sherpa-onnx-streaming-zipformer-zh-int8-2025-06-30` | ~127 MB | 实时听写，必需 |
| `sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17` | ~155 MB | 精转·中文增强，自带标点与数字规范化 |
| `sherpa-onnx-paraformer-zh-int8-2025-10-07` | ~217 MB | 精转·中文标准（无标点，按停顿补） |

下载地址均为 k2-fsa/sherpa-onnx 官方 Release：

```
https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/<name>.tar.bz2
```

模型文件不随仓库分发。不想联网就把 `.tar.bz2` 拷进手机，用「从本地导入模型文件」安装（严格离线模式下同样可用）。

## 编译

环境：JDK 17、Android SDK（platform 34 / build-tools 34.0.0）。

```bash
echo "sdk.dir=/path/to/Android/sdk" > local.properties
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

只装自己手机时可以裁掉多余 ABI，产物从 ~150 MB 降到 ~36 MB：

```bash
./gradlew assembleDebug -Pabi=arm64-v8a
```

识别运行时来自 Maven Central 的 `com.bihe0832.android:lib-sherpa-onnx:6.25.21`（官方 sherpa-onnx 安卓封装，含 arm64-v8a / armeabi-v7a / x86 / x86_64 JNI）。想自己编译引擎，把它换成自编的 `sherpa-onnx.aar` 即可，Kotlin 侧 `com.k2fsa.sherpa.onnx.*` API 不用改。

## 测试

```bash
./gradlew testDebugUnitTest
```

21 条 JVM 单测（Robolectric 离线模式）：`TextPostTest`（断句/标点/口水词/术语）、`CorrectionsTest`（同音纠正）、`LayoutInflateTest`（布局可膨胀）、`UiSmokeTest`（关键控件存在与文案）。

## 国际化

- `L.s(zh)` 以中文原文为 key 查英文表；含 `${}` 的模板用 `L.t(zh, en)` 内联双语。
- `L.applyActivity()` 在 `setContentView` 后遍历 TextView，替换布局里写死的中文。
- 每个页面记住自己渲染时用的语言，`onResume` 与当前语言不一致就 `recreate()`，所以切换后返回上一页**立即生效**。
- 识别数据（热词表、同音纠正表）属用户内容，不做翻译。

## 已知限制

- 精转只保留前 6 分钟音频，按静音切句（每句 ≤20 秒）逐句转写，避免 CPU 长时间满载发热。
- 标点是**规则 + 停顿**方案，不是标点模型；结果可编辑，长文建议通读一遍。
- 只做中文识别（可夹读英文单词），不做多语种。
- 逐字听审的对齐精度受分段切点影响，跨段边界的字可能偏一格。
- 未接系统输入法或全局听写浮窗（后续可加 `AccessibilityService` 或输入法壳）。
- 说话人分离（A/B 标号）尚未实现。

## 许可

代码 MIT（见 [LICENSE](LICENSE)）。模型与 sherpa-onnx 运行时为 Apache-2.0，版权归各自作者。
