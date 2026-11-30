# 语法模型 gram 裁剪工具

`librime-octagram` 的 `.gram` 是 MappedFile 头 + Darts-clone 双数组。这里的三个小工具把
它枚举成 `hexkey<TAB>value` 文本、按键长裁剪、再重新打包。历史上随包的
`wanxiang-lts-2char.gram` 就是这条流水线的产物（当前随包已换成白霜自带的
`engine-rime/src/main/assets/rime/zh-moqi.gram`，本工具保留供后续按需裁剪多字万象模型使用）。

## 文件

| 文件 | 用途 |
|---|---|
| `gramtool.cc` | `info` 打印元数据；`dump` 枚举全部键值，输出 `hexkey<TAB>value` |
| `prune.cc` | 按 `--max-bytes` / `--min-value` / `--ctx-bytes` 等策略过滤键表 |
| `mkggram.cc` | 把 `hexkey<TAB>value` 重新打包成 `.gram`（44 字节头 + Darts 双数组） |
| `main.cc` | 多工具入口，按第一个参数分派到上面三个程序 |
| `darts.h` | Darts-clone 0.32，`mkggram` 建树用；从 librime 的 `include/darts.h` 复制 |
| `darts-clone.LICENSE` | Darts-clone 的 BSD-3-Clause 许可证 |
| `build.sh` | 把「枚举 → 裁剪 → 打包」串成一步 |

工具只依赖 C++17 和 POSIX（`gramtool` 用 `mmap` 读文件），不需要链接 librime 或 boost。`mkggram.cc` 是独立实现，输出格式与
librime 的 `GramDb::BuildRaw` 一致；用同一份键表重建的 `.gram` 与调研时的产物逐字节相同。

## 编译

在仓库根目录：

```bash
g++ -O2 -o /tmp/zggram dict/gram/*.cc
```

`darts.h` 就在 `dict/gram/`，引号 include 会先找源文件同目录，不用额外加 `-I`。

## 三步

### 1. 枚举键（gramtool dump）

```bash
# 全部键：约 6370 万行，约几分钟
/tmp/zggram dump wanxiang-lts-zh-hans.gram 12 > /tmp/wanxiang-all.tsv

# 只枚举到 4 字节：2 字键，约 2 秒
/tmp/zggram dump wanxiang-lts-zh-hans.gram 5 > /tmp/wanxiang-4byte.tsv
```

`dump` 的第二个参数是**遍历层数**，不是严格的键长上限：`5` 会输出 1–4 字节的键
（含 `---` 这类 3 字节 ASCII 杂键），要枚举到 N 字节就传 N+1。

librime-octagram 的 `grammar::encode` 把汉字编成 2 字节、ASCII 保持 1 字节，所以
**2 字键 = 4 字节**；`--max-bytes 4` 对应的就是「1+1 字窗口」。

### 2. 裁剪（prune）

```bash
/tmp/zggram prune --max-bytes 4 < /tmp/wanxiang-4byte.tsv > /tmp/wanxiang-2char.tsv
```

`--max-bytes` 按编码后的字节数过滤，不是 UTF-8 字节数。其他可选参数（`--min-value`、
`--ctx-bytes`、`--top-n`、`--sample` 等）见 `prune.cc` 文件头注释；生成随包文件只需要
`--max-bytes 4`。

### 3. 重新打包（mkggram）

```bash
/tmp/zggram mkg /tmp/wanxiang-lts-2char.gram < /tmp/wanxiang-2char.tsv
```

产物应为 74,288 键 / 508,972 字节。`mkg` 直接写回原值（`int(log(freq)*10000)`），不会
重新取对数。

## 一键生成

```bash
bash dict/gram/build.sh /path/to/wanxiang-lts-zh-hans.gram
```

默认输出到 `engine-rime/src/main/assets/rime/wanxiang-lts-2char.gram`，也可以传第二个参数
指定输出路径。脚本会在临时目录编译工具，不往仓库里留二进制。

## 产物与接入

若要切换随包 `.gram`，把生成物放到 `engine-rime/src/main/assets/rime/`，另外三处必须同步：

1. 七个中文 schema 的 `grammar.language` 与 penalty 参数同步更新；
2. `engine-rime/src/main/kotlin/dev/yunluo/zheguang/rimengine/RimeEngine.kt` 的
   `RimeAssets.CRITICAL_FILES`、`prefetchSchema` 指向新文件名，且 `RimeAssets.VERSION` 抬一号，
   否则已安装的旧副本不会重拷；
3. `linux/tools/build_assets.py` 的 `KEEP` 与 `linux/PKGBUILD` 的 NOTICE 文件名同步更新。

## 说明

- 调研阶段的 `/tmp/zg-r2/w/lm/...` 只是当时的临时目录；这些工具没有写死绝对路径，
  输入、输出、临时文件都走参数或 `mktemp`。
- `prune` 的 `--max-bytes` 默认 64、`gramtool dump` 默认 16 层，都是给通用裁剪用的；
  随包只需要 4 字节，按上面的命令传即可。
