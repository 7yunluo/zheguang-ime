# 晢珖 Linux 端（fcitx5 插件）

晢珖输入法的桌面版：自研 fcitx5 输入法插件 + librime 拼音引擎，与 Android 版共用同一套
rime 方案、词库、语法模型与智能输入规则；词库通过 `zheguang-sync` 与手机端同步。

## 做什么 / 不做什么

| 有 | 说明 |
|---|---|
| 26 键全拼 + 小鹤 / 自然码 / 微软双拼 | 四个方案，与 Android 同一份 `zheguang_pinyin_26` 词库与内置 `zh-moqi` 语法模型，可在设置 → 输入按需下载万象 LTS 大模型 |
| 智能纠错 | 邻键 / 顺序 / 多键 / 漏键四类变体，交给引擎探测后并入候选 |
| 候选长度裁剪 | 候选字数不超过输入音节数，超长的整体后置而不删除 |
| 用户词置顶 | 命中当前编码的用户词（手动词 / 学习词 / 导入的用户词库）整段提到候选最前 |
| 生僻字候选 | 单音节输入时在候选末尾接该音节的生僻字（默认关） |
| 中英混输 | 打字母时英文单词与中英混词跟着中文候选一起出，摆位与 Android 同一套规则（默认开） |
| 快速打符号 | 编码整串是符号的英文名（`sigma` → σ、`left` → ←）或候选前几条是符号的中文名（`左` / `左箭头` → ←）时，符号摆在候选**第二位**（没有任何候选时才排第一）；名字表与手机端同一份 `symbol_names.tsv` |
| 简繁切换 | rime 的 `traditional` 选项，状态栏菜单切换（可在设置中自定义快捷键，默认关闭） |
| 中英切换 | rime 的 `ascii_mode`，单击 `Shift` |
| 中文标点 + 成对标点 | 中文模式下半角标点自动转中文、打左半边自动补右半边；英文模式（Shift）下标点原样上屏，不转换也不补全 |
| 字词学习 | rime 用户词典自己学，词条落 `~/.local/share/zheguang/user/` |
| 图形设置 | 独立的「晢珖设置」应用（应用菜单里找，或 `zheguang-settings`）；与 `zheguang-cli config` 写同一份文件。fcitx5-configtool 里的晢珖配置页只留一个「打开设置」入口 |
| 模糊音 | 设置应用里 11 组开关（`zheguang-cli config fuzzy_enabled=true fuzzy_rules=zh_z,ang_an` 同效），改完自动写补丁并重新部署 |
| 词库同步 | `zheguang-sync`：与手机端分片增量三路合并（WebDAV / 自建云同步），没打字的时候自己跑（见下「自动同步」） |
| 快捷短语 / 用户词库 | 由 `zheguang-sync rime-export` 生成 rime 的 `custom_phrase` 表 |
| 输入统计 | 与手机端同一套口径与磁盘格式（`data/typing_stats/yyyy-MM-dd.txt`）：50 级输入等级、今日速度与字数、月历、五档速度光束动画、近 7 天柱状图、26 键热力图与落点图、改错统计、螺旋词云与高频词排行 |

不做：外观/皮肤/主题包、软键盘布局与手势、九键 T9、手写、下一词联想。

## 结构

```
linux/
  CMakeLists.txt            插件与命令行的构建
  src/core/                 纯 C++17 的候选逻辑（裁剪 / 纠错 / 生僻字 / 中英混输 / 用户词置顶 / 标点 / 繁简）
  src/engine/               librime C API 的薄封装
  src/app/addon.cpp         fcitx5 输入法插件
  src/app/cli_main.cpp      zheguang-cli：部署、取候选、开关
  tools/build_assets.py     从 Android 侧资产生成桌面配置包
  config/                   插件与输入法条目的清单
  install.sh                一键安装
desktop-settings-rs/        Windows / Linux 共用的原生设置界面（Rust + Slint，Linux 安装为 zheguang-settings）
desktop-sync-rs/            Windows / Linux 共用的词库同步命令行（Rust，zheguang-sync）
```

## 构建与安装

```bash
# 依赖（Arch）：fcitx5 librime extra-cmake-modules cmake ninja gcc python3 cargo
./linux/install.sh            # 装到系统目录（需要 sudo）
./linux/install.sh --user     # 只装到用户目录
```

`install.sh` 会：构建插件与命令行 → 生成并铺 rime 配置包到 `~/.local/share/zheguang/shared`
→ 铺数据表到 `data/` → 部署 → 装 `libzheguang.so` 与两个 `.conf`。

装完重启 fcitx5（`fcitx5 -r -d`），在 fcitx5 配置里添加「晢珖」。

## 图形界面：晢珖设置

应用菜单里搜「晢珖设置」，或跑 `zheguang-settings`（装好就有，独立小程序，不占输入法进程）。六页：

| 页 | 内容 |
|---|---|
| 统计 | 与手机端首页对齐：输入等级徽章与进度、今日输入（速度 / 字数 + 二级页月历、五档速度动画、当天数据与常用词、近 7 天柱状图）、输入分析（26 键热力图 + 二级页可点选热力图、落点图、常见改错、按键排行）、输入词可视化（螺旋词云 + 二级页词云点选与高频词排行），以及三个独立记录开关与清空统计 |
| 输入 | 方案（全拼 / 小鹤 / 自然码 / 微软）、语言模型切换与可选下载（内置白霜墨奇 / 万象 LTS 大模型）、智能纠错（总开关 + 邻键 / 顺序 / 多键 / 漏键）、模糊音（总开关 + 11 组）、生僻字、中英混输、中文标点、成对标点、候选显示拼音、每页候选条数、一次读取条数。改完点「保存并应用」，切一下输入法就生效 |
| 词库 | 当前词条数、导入词库、导出词库、从 rime 收词、重建 rime 词表（自动部署） |
| 同步 | 自建云同步 / WebDAV / 不同步，服务器地址、账号、密码，「空闲时自动同步」开关；保存后点「同步」立刻跑一次，过程打到「输出」页 |
| 快捷短语 | 增删改，保存时写成 rime 的短语表并部署 |
| 输出 | 每条命令的完整输出，以及配置与数据目录的位置 |

界面本身不碰任何业务逻辑：改的设置写到 `~/.config/zheguang/settings.conf`（插件每按一个键看一次文件的修改时间，变了就热重读），其余动作一律调 `zheguang-cli` / `zheguang-sync`，所以命令行、fcitx5 附加组件页与图形界面三者永远一致。

## 用

按键：

| 键 | 行为 |
|---|---|
| 字母 | 组字（全拼或双拼，按当前方案） |
| `1`–`9` | 选当前页第 N 条候选 |
| 空格 | 选首选 |
| `-` / `[` / `,` / `PageUp` / `↑` | 上一页（组字中才有候选可翻） |
| `=` / `+` / `]` / `.` / `PageDown` / `↓` | 下一页 |
| `Enter` | 组字原文上屏（去掉分词符） |
| `Esc` | 清空组字 |
| 退格 | 删一个编码键 |
| `Shift` 单击 | 中英切换 |
| 状态栏菜单 / 自定义快捷键 | 简繁切换（默认不绑定快捷键，避免占用 `Ctrl+Shift+F`） |

设置全部在独立的「晢珖设置」应用里（应用菜单搜「晢珖设置」，或终端运行 `zheguang-settings`）。fcitx5-configtool 里的晢珖配置页已清空，只有一个「打开晢珖设置」入口，勾上点确定会拉起这个应用。「输入」页可改的项：

| 项 | 默认 | 说明 |
|---|---|---|
| 输入方案 | 晢珖拼音 | 全拼 / 小鹤 / 自然码 / 微软四选一 |
| 智能纠错 | 开 | 总开关；下面四行分别是邻键 / 顺序 / 多键 / 漏键 |
| 生僻字候选 | 关 | 单音节输入时在候选末尾接该音节的生僻字 |
| 中英混输 | 开 | 打字母时英文单词与中英混词跟着中文候选一起出 |
| 中文标点 | 开 | 半角标点自动转中文 |
| 成对标点自动补全 | 开 | 打左半边自动补右半边，光标停在中间 |
| 候选显示拼音 | 关 | 打开后候选后面带拼音提示 |
| 切换输入法时的行为 | 清空 | 切走晢珖输入法时对未上屏组字的处理：清空 / 提交原始字符串 / 提交编辑中文本 / 提交预览 |
| 模糊音 | 关 | 总开关；下面 11 行是 zh↔z、ch↔c、sh↔s、n↔l、f↔h、r↔l、ang↔an、eng↔en、in↔ing、iang↔ian、uang↔uan。勾了就写 `*.custom.yaml` 补丁并自动重新部署 |
| Emoji 候选 / 全角模式 / 默认输出繁体 | 开 / 关 / 关 | 状态栏里也能随手切 |
| 候选每页条数 | 9 | 1–9 |
| 一次读取的候选条数 | 40 | 10–200，裁剪与纠错在这批里做 |

界面与命令行改的是同一个文件（`~/.config/zheguang/settings.conf`），改完立刻生效（`schema` 这一项下次切到晢珖时生效）。

命令行等价入口：

```bash
zheguang-cli doctor                 # 看目录、方案列表
zheguang-cli deploy [--full]        # 重新部署（改了方案或词库表之后）
zheguang-cli schemas                # 列出已部署方案
zheguang-cli type zheguang_pinyin n i h a o   # 按一串按键打印候选（调试/评测用）
zheguang-cli type zheguang_pinyin n i h a o sel2   # 选第 2 条
zheguang-cli config                 # 查看开关
zheguang-cli config rare_chars=true # 改开关
zheguang-cli stats [日期|clear]     # 查看输入等级与当日输入统计，或清空统计
```

## 目录与配置

| 路径 | 内容 |
|---|---|
| `~/.local/share/zheguang/shared/` | rime 随包资源（方案、词库、语法模型、opencc） |
| `~/.local/share/zheguang/user/` | rime 用户目录：部署产物、学到的词（`zheguang_user.userdb`）、`custom_phrase.txt`（手动词与快捷短语）、`zheguang_synced.txt`（从手机端同步来的词）、`mixed_*.txt`（中英混输表） |
| `~/.local/share/zheguang/data/` | 应用层数据表：繁简、生僻字、常用字 |
| `~/.local/share/zheguang/grammar/models/` | 可选下载的外置语法大模型（如 `wanxiang-lts-zh-hans.gram`，升级与同步不触碰） |
| `~/.config/zheguang/settings.conf` | 插件开关（纠错 / 生僻字 / 中英混输 / 标点 / 候选显示拼音 / 每页条数） |
| `~/.config/zheguang/sync.conf` | 同步配置（见 `desktop-sync/README.md`） |

`ZHEGUANG_HOME` 可以把整个数据根目录挪走（调试与评测用，例如 `ZHEGUANG_HOME=/tmp/zgtest`）。

## 自动同步

配好同步（`sync.conf` 里 `mode` 不是 `none`）以后不用手动点：插件自己在**没打字的时候**跑一次 `zheguang-sync sync --no-deploy`，不占输入线程、不打断组字。

| 什么时候跑 | 说明 |
|---|---|
| 打字停下 90 秒 | 本机词库变过（rime 学到新词、设置页改过词库）才会跑 |
| 启动后闲下来 | 开机第一次空闲时拉一次远端的变化 |
| 每小时 | 本机没变化也定时拉一次 |
| 设置页改完词库 | 导入 / 导出 / 收词之后，等它闲下来就推上去 |

两次之间至少隔 5 分钟；还在组字、或者刚刚按过键就不动。

同步写完词表后由插件自己重新部署（`--no-deploy` 把部署留给插件），下一次按键把新词读进来；设置页或命令行手动重写词表时，插件也会发现并自己部署一次，不用再手动 `zheguang-cli deploy`。

关掉：`晢珖设置` → 同步页 → 关掉「空闲时自动同步」，或 `zheguang-sync config auto=false`。模式是 `none` 时一律不跑。跑没跑看 fcitx5 的日志（`journalctl --user -u fcitx5`，或启动时加 `--verbose='*'`）里带「晢珖」的行。

## 自检

```bash
linux/tools/verify.sh     # 干净构建 + 10 个单测 + 15 条候选断言 + 插件符号
linux/tools/smoke.sh      # 只跑候选冒烟（用临时数据目录，不碰你装好的那份）
```

`smoke.sh` 覆盖：全拼 `nihao` → 你好、小鹤双拼 `nihc` → 你好、`shi` 里出「是」、`zhongguo` → 中国、
多键 `nihaoo` 捞出「你好」、打错 `nihso` 纠错救回「你好」、输入可信时原序不动、生僻字接尾、
中英混输（`hello`、混词 `减CD`、合法拼音里不掺纯英文）、成对标点、选首选上屏。

## 与 Android 侧对齐的口径

- 词库、方案、语法模型直接取自 `engine-rime/src/main/assets/rime`，由 `tools/build_assets.py`
  去掉联想（`predictor` / `predict.db`）、把 `page_size` 压到 9、把方案名换成「晢珖」；混输的两个
  翻译器留着，`mixed_*.txt` 由插件在部署前按方案写进用户目录（`core/mixed_table`）。
- 智能输入的规则从 `:core` / `:engine` 的 Kotlin 逐条翻成 C++，行为判据以源码为准：候选长度裁剪
  （`CandidateLength`）、生僻字后置（`CandidateOrder.partition`）、纠错变体（`Correction`）、
  标点与成对（`Punctuation` / `PunctuationPairs`）、繁简（`HanVariant`）、中英混输摆位
  （`MixedCandidates.place` → `core/mixed`，常量与判据逐条对齐）。
- 词库口径分三条通道：桌面端自己学到的词落 rime 的 `zheguang_user.userdb`（`zheguang-sync rime-import`
  读出来并入用户词库）；手机端同步来的词写 `zheguang_synced.txt`；手动词与快捷短语写 `custom_phrase.txt`。
  三份表都是 rime 的 stabledb 文本表，改完要重新 `zheguang-cli deploy`。
- 有意与 Android 不同的一处：桌面端不做「按常用字表的生僻字后置」——rime 的权重排序已经把它们排在后面，
  再切一遍会把含生僻字的用户词推进末尾。

## 许可

代码 GPL-3.0（与仓库根一致）。rime 资产沿用各自的许可，清单见 `engine-rime/src/main/assets/rime/`
与 `engine-native/licenses/`；`zh-moqi.gram` 来自白霜拼音（GPL-3.0），署名信息在该目录的
`zh-moqi.NOTICE.txt`。
