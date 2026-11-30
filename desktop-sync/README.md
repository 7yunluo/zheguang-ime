# `:desktop-sync` — 桌面端词库同步与 rime 表生成

`zheguang-sync` 是 Linux 桌面端的命令行工具：维护用户词库、把它变成 rime 能吃的文本表、和
Android 端起同一个云端 / WebDAV 上的 `auto.zgsync` 做三路合并同步。纯 Kotlin/JVM，复用 `:core`，
不需要 Android 运行时。

## 构建与安装

```bash
./gradlew :desktop-sync:installDist
# 产物：desktop-sync/build/install/zheguang-sync/bin/zheguang-sync
```

需要 JDK 21。也可以 `./gradlew :desktop-sync:distZip` 打个分发包。

## 目录约定（与 `linux/src/core/paths.h` 一致）

| 目录 | 取值 | 用途 |
|---|---|---|
| `home` | `$ZHEGUANG_HOME` > `$XDG_DATA_HOME/zheguang` > `~/.local/share/zheguang` | 数据根 |
| `shared/` | `<home>/shared` | rime 随包资源（只读，由 `linux/tools/build_assets.py` 铺） |
| `user/` | `<home>/user` | rime 用户目录：部署产物、`*.custom.yaml` 补丁、下面这几张表 |
| `data/` | `<home>/data` | 应用数据；本工具的用户词库在 `data/userdict/`，同步基线在 `data/sync/` |
| 配置 | `$XDG_CONFIG_HOME/zheguang/sync.conf` > `~/.config/zheguang/sync.conf` | 同步配置，0600 |

写到 `user/` 的文件：

| 文件 | db 名（表头里写的） | 格式 | 被谁读 |
|---|---|---|---|
| `custom_phrase.txt` | `custom_phrase` | `词<TAB>全拼码<TAB>权重` | `table_translator@custom_phrase`（`db_class: stabledb`） |
| `zheguang_synced.txt` | `zheguang_synced` | 同上 | `user_dict: zheguang_synced` + `db_class: stabledb` 的 translator |
| `quick_phrase.txt` | `quick_phrase` | 同上，权重 100 | 可选；这些行同时会并进 `custom_phrase.txt` |
| `<方案>.custom.yaml` | — | `patch: speller/algebra: [...]` | rime 部署时的方案补丁（模糊音） |

表头三行固定（键与值之间是**制表符**，用空格会被 rime 的 `TsvReader` 当 invalid metadata 整行丢掉）：

```
# Rime table
#@db_name<TAB><db 名，不带 .txt>
#@db_type<TAB>tabledb
```

表头里的 db 名对应 `<用户目录>/<db 名>.txt`，与文件名一致、但不带后缀。桌面端学到的词落在
`user/zheguang_user.userdb/`（方案里 `translator/user_dict: zheguang_user` 那个 userdb 槽），
**这个名字已被 userdb 占用**，同名放一份 stabledb 文本表会一条都匹配不到且不报错，所以同步出来的
用户词表叫 `zheguang_synced.txt`。

行只有整码与首字母简拼两种：带 `'` 的分隔码在 stabledb 表里匹配不到，不再写。

## 命令

| 命令 | 作用 |
|---|---|
| `init` | 建 `home/shared/user/data/data/userdict/data/sync`，写默认 `sync.conf`（已存在则保留原样） |
| `import <文件...>` | 用 `DictionarySniffer` 识别格式并入库；认不出时按「无拼音词表」兜底（第一列当词，拼音查 `:core` 的拼音表） |
| `export [文件]` | 导出用户词库层（手动词 + 学习词 + 导入的用户词库）为 `词<TAB>拼音<TAB>次数`，不给文件时打 stdout |
| `rime-import` | 读 `<home>/user/*.userdb/`（主要是 `zheguang_user.userdb`；`RimeUserDb` 直接解 leveldb 的 `.ldb` / `.log`），把 rime 自己学的词并入学习词层 |
| `rime-export` | 生成 `custom_phrase.txt` 与 `zheguang_synced.txt`（并带上 `quick_phrase.txt` 的行） |
| `fuzzy <组id...\|off>` | 用 `:core` 的 `FuzzySchema` 生成四个拼音方案的模糊音补丁；`off` 删掉它们 |
| `quick-phrase [文件]` | 把 `:core` 的 `QuickPhrases` 存储（`名称<TAB>内容`，`\n`/`\t`/`\\` 转义）转成 rime 表，不给文件时读 stdin |
| `sync [--no-deploy]` | 三路合并同步（详见下）；`--no-deploy` 只写词表，部署交给调用方（输入法插件自动同步用） |
| `status` | 打印目录、各层词条数、同步模式、上次同步、基线指纹与三张表的行数 |
| `help` | 用法 |

模糊音组 id：`zh_z` `ch_c` `sh_s` `n_l` `f_h` `r_l` `ang_an` `eng_en` `ing_in` `iang_ian` `uang_uan`。

退出码：`0` 成功；`1` 有文件没导进去、命令参数不合法、同步没配好或网络出错、另一个同步正在跑；
`2` 命令不认识。`sync` 末尾的 `zheguang-cli deploy` 跑不起来只打印提示，不影响退出码。

`sync` 会先抢 `data/sync/lock` 的排他锁：插件自动同步、设置界面与命令行可能撞在一起，抢不到的那一个直接退出（退出码 1），不会两边一起改基线与分片。

## 配置文件（`sync.conf`，`key=value`，0600）

| 键 | 默认 | 说明 |
|---|---|---|
| `mode` | `none` | `none` / `webdav` / `cloud` |
| `auto` | `true` | 空闲时自动同步，输入法插件读它决定要不要自己跑 |
| `webdav_url` | 空 | WebDAV 根地址；公网必须 HTTPS，局域网（127/10/172.16-31/192.168）允许 HTTP |
| `webdav_user` | 空 | WebDAV 账号 |
| `webdav_path` | `zheguang` | 在根地址下的子目录，不存在会自动 MKCOL |
| `webdav_password` | 空 | WebDAV 密码 |
| `cloud_url` | 空 | 云端同步服务地址（自部署 `sync-server` 地址） |
| `cloud_user` | 空 | 云端账号名，不存在会自动注册 |
| `cloud_password` | 空 | 云端密码（会被 PBKDF2 派生，明文只存在本机） |
| `timeout_seconds` | `60` | 单次 HTTP 超时 |
| `cli_path` | `zheguang-cli` | 同步完拿它跑 `deploy` |

密码也可以用环境变量 `ZHEGUANG_SYNC_PASSWORD` 传，环境变量优先，配置里就不用写明文。

## `sync` 做的事

1. 目标（模式 + 地址 + 目录 + 账号）变了就清掉旧基线，避免拿旧基线合并新远端。
2. 先自动跑一次 `rime-import`（收 rime 自己学的词）。
3. 本机分片清单 = `UserDictRepository.syncManifest()`（手动词 `auto-base` + 学习词 `auto-learned` + 导入的用户词库 `auto-dict-<hash>`；**下载/导入的整份词表不进同步**，与 Android 一致）。
4. 取远端 `auto.zgsync` / 云端 `auto` 分片清单（同时兼容旧版 v1 完整包）：
   - `webdav`：`MKCOL` 建目录 → `PROPFIND`（`Depth: 1`）确认目录可读 → `GET auto.zgsync`（404 当没有），按需 `GET/PUT auto-*.zgshard`。
   - `cloud`：`GET /api/v1/salt` 取盐 → `PBKDF2` 派生 → `POST /api/v1/login`；账号不存在就用自己的新盐 `POST /api/v1/register`。清单固定 `id=auto`（AAD = `auto`），各分片 `id=auto-base` / `auto-learned` / `auto-dict-<hash>`（AAD = 分片 id）。
5. `SyncShards.reconcile` 按分片哈希对账：未变化的分片不拉取、不合并、不上传、不写盘；只有单侧改动的分片直接采用改动侧；仅双端同时改动同一分片时做三路合并。
6. 基线清单写 `data/sync/base.zgsync`、基线分片写 `data/sync/shards/*.zgshard`，状态写 `data/sync/state.properties`。
7. 打印 `分片：下载 / 上传 / 未变跳过` 份数，本机词库有变化（或 rime 表尚未生成）时执行 `rime-export` + `zheguang-cli deploy`（`--no-deploy` 时只 `rime-export`）。

## 自动同步（谁在什么时候调它）

插件自己跑 `zheguang-sync sync --no-deploy`，只在闲的时候：打字停下 90 秒、且本机词库变过；开机后第一次空闲；每小时兜底一次；设置页改完词库之后。两次之间至少隔 5 分钟，还在组字就不动。`auto=false` 或 `mode=none` 时不跑。判据在 `linux/src/core/auto_sync.{h,cpp}`（有单测 `linux/tests/test_auto_sync.cpp`），跑完由插件自己部署，不再调 `zheguang-cli deploy`。

## 与 Android 侧的对齐口径

- **加密与账号**：`SyncCrypto`（PBKDF2-HMAC-SHA256 310k 迭代 → HKDF 两把钥匙，AES-GCM 包身）与
  `SyncBundle`（zip：`manifest.properties` + `user_words.txt` + `learned.txt` + `dicts.tsv` + `dicts/*.txt`）
  直接复用 `:core`，同步包两边互通。
- **云端接口**：字段、路径、`X-ZG-Slot` / `X-ZG-Name` 头、`auto` 备份 id 都照
  `settings/src/main/kotlin/.../sync/CloudClient.kt` 重写，只把 OkHttp 换成 `java.net.http.HttpClient`。
- **合并规则**：`SyncMerge`（一侧改取一侧、两侧都改按增量相加、删词在另一侧没动时生效）原样复用。
- **表格式**：行是 `词<TAB>码<TAB>权重`，码只有整码与首字母简拼两种，权重写次数；与 Android 的
  `RimePhraseTable` 同一种写法（Android 那份另有一批带 `'` 的分隔码行，桌面端不用，理由见下）。
  表头用 `#@db_name<TAB>名` / `#@db_type<TAB>tabledb`。
- **码的算法**：全拼 = 音节拼接；九键数字码本工具不用（只写四个 26 键方案）；双拼韵母表与
  `engine/DoublePinyin.kt` 逐条相同。**`:core` 没有 `UserWordCode` / `PinyinSegmenter`（它们在 `:engine`）**，
  所以 `RimeCodes` 在模块内复刻了一份，`:engine` 改了那里要跟着改。

## 已知限制与和 Android 不一样的几处

1. **列顺序是 `词<TAB>码<TAB>权重`，不是 `码<TAB>词<TAB>权重`。**
   librime 的 `TableDb` 只认 `phrase <Tab> code [ <Tab> weight ]`（`src/rime/dict/table_db.cc` 顶部注释与
   `rime_table_entry_parser`），第一列是词。写成码在前时整张表静默不生效。
2. **表名不能叫 `zheguang_user`**：桌面方案里 `translator/user_dict: zheguang_user` 已经是一个 userdb，
   同名的 stabledb 文本表一条都匹配不到、也不报错（这也是本工具把同步词表命名成
   `zheguang_synced.txt` 的原因）。要读这张表，方案里得有一个
   `table_translator@xxx` 挂在 `user_dict: zheguang_synced` + `db_class: stabledb`；只写文件不会自动生效。
   验证过：把桌面方案的 `user_words` 槽指到 `zheguang_synced` + `db_class: stabledb` 后，
   表里的词就是候选首选。
3. **不带 `'` 的分隔码行没写**：stabledb 表里那种码匹配不到（Android 写它是为了自己那条查表路径）。
4. **密码是明文存 0600 文件**（Android 用 Keystore 加密）；建议改用 `ZHEGUANG_SYNC_PASSWORD`。
5. **没有 Android 的增量 userdb 通道**：Android 把一条词直接写进 librime 用户词典，这里每次整份重写
   文本表，靠 `deploy` 生效；被屏蔽词（`blocked_words`）、生僻字、Emoji、简繁、中英混输这些应用层开关
   不参与本工具（它们不在词库里）。
6. **只有自动同步那一份**：手动备份（`backups.tsv` / `backups/<id>.zgsync`、云端手动备份）没有做，
   `sync` 只读写 `auto.zgsync` / 云端 `auto`。
7. **`:core` 的导入不补拼音**：只有词没有拼音的词表（THUOCL 那种 CSV）`DictionarySniffer` 认不出，
   本模块用 `PinyinLexicon` 兜底推拼音，推不出的逐条报数跳过。
8. **学习词写入位置**：`rime-import` 把 rime 学的词并进**学习词层**（`learned.txt`），同词取较大次数，
   所以反复导入不会涨次数。

## 本地联调

云端（`sync-server`，只用标准库）：

```bash
ZG_SYNC_HOST=127.0.0.1 ZG_SYNC_PORT=18787 ZG_SYNC_DATA=/tmp/zgsync-server python3 sync-server/server.py
curl -fsS http://127.0.0.1:18787/health
```

然后把 `sync.conf` 配成 `mode=cloud`、`cloud_url=http://127.0.0.1:18787`、`cloud_user=…`、
`cloud_password=…`（本机地址允许明文 HTTP），跑 `zheguang-sync sync`。服务端数据落在
`$ZG_SYNC_DATA`，删掉目录就是干净环境。

WebDAV 联调可以用任意 WebDAV 服务（本工具只用到 `MKCOL` / `PROPFIND` / `GET` / `PUT`）：
`mode=webdav`、`webdav_url=http://127.0.0.1:19090`、`webdav_path=zheguang`。
