# 晢珖输入法 ZheGuang IME

面向 **Android、Windows、macOS、Linux (fcitx5)** 的全平台开源输入法，基于 **Rime（librime）** 与端侧离线 AI 构建，主打**多形态设备自适应**与跨端一致的输入、外观与零知识词库同步体验。

## 界面预览

| 大屏 / 折叠屏分体键盘 | 手机九键（带音节选择器） |
|---|---|
| ![大屏分体](.github/assets/android-fold-split.webp) | ![九键](.github/assets/android-phone-ninekey.webp) |

| Android 外观与 8 套独立配置 | 桌面端外观与搜狗皮肤导入 | 桌面端输入等级与统计 |
|---|---|---|
| ![Android 外观](.github/assets/android-phone-appearance.webp) | ![桌面端外观](.github/assets/win-settings-appearance.webp) | ![桌面端统计](.github/assets/win-settings-stats.webp) |

## 核心特性

### 设备多形态兼容 & 独立外观记忆
- **8 套外观独立记忆**：按 **布局（26 键 / 九键）× 朝向（竖屏 / 横屏）× 深浅色（浅色 / 深色）** 独立保存主题配色、背景图、透明度、圆角、字体与贴图；首次配置的主主题可自动延伸到尚未单独微调的配置。
- **多种屏幕与握持形态自适应**：覆盖常规直板机、平板、大屏/折叠屏姿态与实体外接键盘：
  - 支持**单手模式**（左右贴边切换、侧边快捷栏与单边宽度调节）；
  - 支持**分体键盘**（可调中缝宽度、左右缩放与边距，工具条横跨整宽不分体）；
  - 支持**自由悬浮键盘**（不挤压应用界面，可拖拽定位与独立缩放）；
  - 按屏幕形态独立记忆键盘高度、宽度与水平偏移。
- **跨平台协同**：Android 屏幕/实体键盘、Windows (TSF)、macOS (IMK)、Linux (fcitx5) 共用同一套 Rime 词库、方案、智能输入规则与统计口径。

### 输入能力
- **拼音与双拼**：26 键全拼、9 键 T9（左侧独立音节选择器，确认音节后按字母喂给引擎）、小鹤 / 自然码 / 微软双拼，基于 **librime** + `librime-octagram` 语法模型（内置 `zh-moqi` 语法模型，设置页支持按需下载万象 LTS 大模型）。
- **字形与多语言**：笔画、仓颉五代、大千注音、日语全键罗马音（`jaroomaji`）、粤语粤拼（`zheguang_jyutping`，47 万词库按需铺放）、英文单词前缀补全。
- **智能候选与辅助**：
  - 邻键 / 顺序 / 多键 / 漏键智能纠错，候选长度裁剪与用户词置顶；
  - **中英混输**：中文模式下直接出英文单词与中英混词（支持 26 键 / 双拼 / 九键）；
  - **快速打符号**：输入符号英文名或中文名即可在候选第二位直接出符号（如 `sigma` → `σ`、`left` → `←`）；
  - **算式计算**：输入框内输入 `12+34` 或 `200×10%` 实时在候选栏算出结果；
  - **生僻字 & 简繁 & Emoji**：单音节末尾附带 3.7 万生僻字（自动过滤本机缺字字形）、OpenCC 简繁转换、Emoji 候选、下一词预测（`librime-predict` + `en_bigram`）。
- **滑行输入**：支持 26 键全拼 / 双拼 / 九键 / 英文滑行输入。
- **实体键盘**：连接外接键盘时自动切换为桌面式候选栏（支持贴底或跟随光标悬浮），支持中英切换与中文标点智能配对。

### 端侧 AI（默认离线）
- **手写输入**：独立手写键盘与叠字连写，支持 **ochwpro 轨迹识别 + PP-OCRv5 图像识别**双模融合，推理运行在独立进程。
- **离线语音**：长按空格或切到语音键盘说话，基于 **Sherpa-ONNX**（Silero VAD + 降噪 + 流式/非流式模型按需下载），支持联系人与自定义纠错热词。
- **即时翻译 & 识屏翻译**：
  - 默认使用端侧 **Mozilla Firefox Translations (slimt)** 58 语种离线模型；支持配置 OpenAI / DeepSeek / 硅基流动 / 讯飞星火 / 讯飞机器翻译 / 自定义 OpenAI 兼容接口进行在线流式翻译；
  - **识屏翻译**：悬浮球截屏后本地 **PP-OCRv5** 识别并原位贴回译文（支持竖排漫画阅读顺序与手动框选），亦支持填写自定义高精度云端 OCR 接口。

### 零知识同步 & 词库生态
- **端到端零知识加密同步**：同步用户词库、学习词、每日输入统计与实时剪贴板（1-Slot），本地经 PBKDF2-HMAC-SHA256 派生密钥与 AES-256-GCM 加密，支持 **WebDAV** 与自部署 [`sync-server/`](sync-server/README.md)。
- **十余家词库导入导出**：支持搜狗 `.scel`/`.bin`、百度 `.bin`/分类词库、微软拼音、QQ 词库、Gboard、讯飞、紫光、极点、Rime userdb 导出与 `.tar.zst` 备份等，可导出 Rime `dict.yaml` 或文本词表。
- **输入统计与外观定制**：50 级输入等级、今日速度/字数、月历、26 键热力图与落点图、输入词云；Android 支持 Material 3 动态取色与 Miuix 液态玻璃设置页；Windows 桌面端支持直接导入转换搜狗 `.ssf` 皮肤包。

## 下载与安装

前往 **[GitHub Releases](https://github.com/7yunluo/zheguang-ime/releases)** 下载各平台安装包（Android APK、Windows 安装包、macOS 安装包 / Linux 软件包）。

- Android 开源版包名为 **`ime.yunluo7.zheguang`**，支持应用内通过 GitHub Releases 检查更新。
- 桌面端（Windows / macOS）设置应用同样支持通过 GitHub Releases 检查与下载更新。

## 从源码构建

### Android
环境要求：JDK 21、Android SDK（`platforms;android-37`、`build-tools;37.0.0`），并在根目录 `local.properties` 配置 `sdk.dir`。

```bash
./gradlew :core:test :engine:test :desktop-sync:test :app:assembleDebug
```

产物位于 `app/build/outputs/apk/debug/app-debug.apk`（默认 `applicationId` 为 `ime.yunluo7.zheguang`）。若使用 `adb` 安装测试：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell ime enable ime.yunluo7.zheguang/dev.yunluo.zheguang.app.ZheGuangImeService
adb shell ime set    ime.yunluo7.zheguang/dev.yunluo.zheguang.app.ZheGuangImeService
```

### Linux (fcitx5)
依赖示例（Arch Linux）：`fcitx5 librime extra-cmake-modules cmake ninja gcc python3 cargo`

```bash
./linux/install.sh            # 安装到系统目录（需要 sudo）
./linux/install.sh --user     # 仅安装到当前用户目录
zheguang-cli doctor           # 自检
```

详见 [`linux/README.md`](linux/README.md) 与 [`desktop-sync/README.md`](desktop-sync/README.md)。

### Windows / macOS
- **Windows**：需要 Visual Studio / CMake、Rust (`cargo`) 与 Python 3；构建 `windows/CMakeLists.txt` 与 `desktop-settings-rs`、`desktop-sync-rs`，打包脚本见 `windows/installer/pack_setup.py`。
- **macOS**：需要 Xcode Command Line Tools、CMake、Rust (`cargo`) 与 librime；构建与打包脚本见 `macos/tools/package.sh`。

### 自部署云同步服务端
服务端 [`sync-server/`](sync-server/README.md) 仅使用 Python 标准库与 SQLite，支持 Docker Compose 或 systemd 一键部署并配合 Caddy / Nginx 提供 HTTPS 反代。

## 仓库目录结构

| 目录 / 模块 | 说明 |
|---|---|
| `core/` (`:core`) | 纯 Kotlin/JVM 核心库：键盘布局与度量纯函数、姿态模型、配色、翻译与 OCR 纯逻辑、同步分片合并与加密 |
| `engine/` (`:engine`) | 拼音音节与双拼/九键解码、滑行解码、纠错候选、中英混输与英文联想 |
| `engine-rime/` (`:engine-rime`) | Android librime JNI 引擎与随包 Rime 方案/词库资产（全拼/双拼/九键/笔画/仓颉/注音/日语/粤拼） |
| `engine-native/` | Android 侧 librime / leveldb / marisa-trie / opencc 交叉编译脚本与预编译库 |
| `engine-handwriting/` | 离线手写（ochwpro + PP-OCRv5）与识屏 OCR 推理进程 |
| `engine-speech/` | Sherpa-ONNX 离线语音识别与在线语音转写 |
| `engine-translate/` | 离线 slimt 与在线 SSE 流式翻译、识屏批处理翻译 |
| `ime-view/` (`:ime-view`) | Android 自绘键盘视图、候选栏、皮肤与动效 |
| `app/` (`:app`) | Android `InputMethodService`、折叠姿态监听、各类输入面板与音效震动 |
| `settings/` (`:settings`) | Android Miuix 液态玻璃设置页、引导页与应用内更新 |
| `desktop-sync/` (`:desktop-sync`) | 桌面端词库同步参考实现（Kotlin/JVM） |
| `desktop-sync-rs/` | Windows / macOS / Linux 共用词库与剪贴板同步命令行 `zheguang-sync`（Rust） |
| `desktop-settings-rs/` | 桌面端原生图形设置应用 `zheguang-settings`（Rust + Slint） |
| `linux/` | Linux fcitx5 输入法插件与 `zheguang-cli`（C++17 + CMake） |
| `windows/` | Windows TSF 输入法服务、悬浮候选窗与安装器（C++ / Direct2D / CMake） |
| `macos/` | macOS InputMethodKit 输入法客户端与打包脚本（Objective-C++ / CMake） |
| `sync-server/` | 端到端零知识加密云同步服务端（Python 标准库 + SQLite） |
| `dict/` | Rime 词库、混合词表与预测数据库构建脚本 |

## 开源许可与第三方致谢

Copyright (C) 2026 7yunluo (ZheGuang IME, 晢珖输入法)

本项目整体按 **GNU General Public License v3.0** 发布（见 [`LICENSE`](LICENSE)）。随包 Rime 配置包含 GPL-3.0 词库与数据，依据 GPLv3 传染性要求，整份分发包须在同一许可下发布。每个源文件均带有 `SPDX-FileCopyrightText` / `SPDX-License-Identifier` 标识；品牌名称、图标与特定分发包名保留声明见 [`NOTICE`](NOTICE)。

| 组件 / 数据 | 许可 | 位置 |
|---|---|---|
| librime、glog、leveldb、snappy、librime-octagram、librime-predict | BSD-3-Clause | `engine-native/` |
| marisa-trie | BSD-2-Clause / LGPL-2.1 | `engine-native/` |
| opencc、OpenCC 简繁词典 | Apache-2.0 | `engine-rime/.../rime/opencc/`、`core/src/main/resources/han_*.tsv.gz` |
| yaml-cpp / Boost（仅头文件） | MIT / BSL-1.0 | `engine-native/` |
| 白霜拼音词库 / 雾凇拼音 rime-ice / 粤拼词库 | GPL-3.0 | `dict/frost.LICENSE`、`engine-rime/.../rime/` |
| FrequencyWords 英文词频 / pinyin-data | CC BY-SA 4.0 / MIT | `engine/src/main/resources/` |
| LCCC 对话语料（仅随包统计结果） | MIT | `dict/lccc.LICENSE` |
| exp4j（算式求值） | Apache-2.0 | `core/src/main/resources/exp4j.LICENSE.txt` |
| ochwpro 手写模型、PP-OCRv5 模型、ONNX Runtime | MIT / Apache-2.0 | `engine-handwriting/NOTICE.md` |
| sherpa-onnx、Silero VAD、GTCRN 降噪、slimt | 见设置页「开源许可」 | `engine-speech/`、`engine-translate/` |
| AndroidLiquidGlass 动效参考实现 / Miuix | Apache-2.0 | `settings/` |
