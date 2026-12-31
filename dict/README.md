# 拼音词库

`dict/zheguang_pinyin.dict.yaml` 是构建源词库，格式为：

```
词<TAB>音节 音节<TAB>词频
```

音节之间用空格分隔，不带声调，`ü` 统一写成 `v`。

## 繁简互转表

`dict/build_han_variants.py` 生成 `core/src/main/resources/han_t2s.tsv.gz` 与 `han_s2t.tsv.gz`：

```bash
# 下载 OpenCC 1.1.9 的四份词典到 /tmp/opencc-han 再生成
python3 dict/build_han_variants.py

# 用本地已下载的 TSCharacters / TSPhrases / STCharacters / STPhrases 四份 txt
python3 dict/build_han_variants.py --source-dir /path/to/opencc/data/dictionary
```

每行 `源<TAB>目标`，一对多取 OpenCC 排在第一位的写法（单字转成自己的条目丢掉，多字的
「转成自己」是保护词条，要留着，否则 `乾隆`、`皇后` 会被按字转错）。词库统一存简体
（`han_t2s`），繁体模式下显示候选时再转回繁体（`han_s2t`）。来源 OpenCC 1.1.9，Apache-2.0，
见 `core/src/main/resources/han_variants.LICENSE.txt`。

## 来源

- 主词表：`iDvel/rime-ice`（雾凇拼音）的三张表
  - `cn_dicts/8105.dict.yaml`：《通用规范汉字表》8105 字字表，给字音
  - `cn_dicts/base.dict.yaml`：基础词库（词量大头）
  - `cn_dicts/others.dict.yaml`：杂项，主要是异读与容错读音（大多不带词频）
  - 地址：https://github.com/iDvel/rime-ice
  - 许可证：GNU GPL-3.0，见同目录 `pinyin_dict.LICENSE`
  - 上游数据来源（摘自上游 `Credits.md`）：《通用规范汉字表》（教育部）、Unihan 字库
    （UNICODE LICENSE V3）、《现代汉语常用词表》（国家语委）、华宇野风词库（Public Domain）、
    简化字八股文（LGPL-3.0）、清华大学开源词库 THUOCL（MIT）、腾讯词向量（CC BY 3.0）
- 补充词表：`extra_words.tsv`，收录项目名与常用输入法术语
- 随包厚表的权重：`gaboolic/rime-frost`（白霜）的 `8105` / `base` / `ext` / `others` 四张表，GPL-3.0（见 `dict/frost.LICENSE`）
- 随包厚表的校核词表：`fxsjy/jieba` 的 `jieba/dict.txt`（34.9 万词），MIT（见 `dict/jieba.LICENSE`）

未被采用的表：源词库 `build_dict.py` 默认不采用 `ext`（33.9 万条扩展词），`build_thick_dict.py` 会把它补进随包厚表；另有 `tencent`（98.2 万条腾讯词向量，且没有拼音列，
拼不出读音）与 `41448`（4.6 万生僻字，不带词频）。理由见「裁剪」一节。

## 生成

```bash
# 默认：8105 + base + others，词频 ≥ 100，最多 8 音节
python3 dict/build_dict.py

# 用本地 rime-ice 仓库副本（读 <dir>/cn_dicts/*.dict.yaml）
python3 dict/build_dict.py --source /path/to/rime-ice

# 不裁剪（54.7 万条）
python3 dict/build_dict.py --min-weight 0
```

不传 `--source` 时把选中的词库下载到 `/tmp/rime-ice/cn_dicts/`。产物先写到 `dict/zheguang_pinyin.dict.yaml`，再由 `build_thick_dict.py` 生成随包的厚表：

- `dict/zheguang_pinyin.dict.yaml`：`词<TAB>音节 音节<TAB>词频`，
  保留音节空格与上游原始词频，供厚表构建使用，不进 APK

合并时按 `(拼音, 词)` 去重保留最大词频；`extra_words.tsv` 里切不出音节的外文词（`kotlin`
这类）会被丢弃并计入「拼音切不成音节」。参数：`--tables` 选表、`--char-tables` 声明不受
词频裁剪的字表（默认 `8105`）、`--max-syllables` 音节上限（默认 8，与 rime 表头
`max_phrase_length` 一致）、`--min-weight` 词频下限。

### 裁剪

`--min-weight` 默认 100：rime-ice 的 `base` 里低权重条目大多是句片段（`也宣布`、`据初步`、
`太烫了`）与低权重专名，但门槛压到 5000 会连带裁掉常用词。按 wordfreq 前 2 万常用词量：
词库原先缺 1036 条，其中 586 条在 `base` 里的权重 ≥100，降到 100 就能补回（泰国、高校、
酒吧、氛围、太原、含义…）；再降到 10 只能多召回 41 条，整句与常用词的名次分不动，词库却
多 6.5 万条。`8105` 字表整表保留，`others` 不带词频的容错读音也不裁。

| `--min-weight` | 条数 | rime dict.yaml |
|---|---|---|
| 0 | 547,559 | 15.9 MB |
| 10 | 435,290 | 12.2 MB |
| 100（默认） | 370,342 | 10.2 MB |
| 1000 | 249,147 | 6.7 MB |
| 2000 | 200,468 | 5.4 MB |
| 5000 | 135,001 | 3.5 MB |
| 10000 | 86,104 | 2.2 MB |

表里是纯裁剪（不带 `--chat-counts` / `--add-le`）的条数；随包产物还含口语重加权与 `X了` 补词，
条数见下一节。

### 按口语重加权与补词

词库原始词频是书面语口径（「把」远多于「吧」），而九键与简拼打的多是口语。拿 LCCC 的词频
做几何混合可以把这个偏差压回去：

```bash
# 先统计语料词频（同一个 LCCC 缓存，和 predict.db 共用）
uv run --with jieba python3 dict/corpus_counts.py --limit 300000 --output /tmp/counts.tsv

# 按口语重加权，并补「X了」这类库里缺的常用词
python3 dict/build_dict.py --chat-counts /tmp/counts.tsv --beta 0.3 --add-le
python3 dict/gen_essay.py                    # 权重变了必须重跑，否则 essay 词表停在旧量级
```

- `--beta 0.3` 是几何混合的比重：`w' = exp((1-β)·ln w + β·ln(语料次数重标))`。语料里没出现的
  词保持原词频（只上调不下调）。β 要在 `eval/` 的 tune 一半上标定，别照抄。
- `--add-le` 补 `w(X了) = w(X) · count(X了) / count(X)`，`--le-floor 0.02` 是比例下限、
  `--le-min-stem 20` 要求 X 在语料里至少出现这么多次。库里 `X了` 只有 1,849 条，而二字词有
  58,255 条，`生活的`/`嫌弃了`/`回复了` 这类全缺。
- 改完词库要抬 `RimeAssets.VERSION`，并跑 `bash eval/run.sh <标签>` 与基线比较。

### 随包厚词库

`dict/build_thick_dict.py` 以 `dict/zheguang_pinyin.dict.yaml` 为底（白霜词库的许可见 `dict/frost.LICENSE`），把 rime-ice `base` 里被 `min-weight` 裁掉的余量
与 `ext`（33.9 万条）补进去，再用白霜（`rime-frost`，GPL-3.0）的权重覆盖，最后过一遍词表校核。生成
`engine-rime/src/main/assets/rime/zheguang_pinyin_26.dict.yaml`（45 万条）。九键、26 键与三个双拼共用这一份厚表；实测九键换厚表 Tatoeba 43.4→49.4、fixfixed 74.4→74.9、逐键耗时不变；26 键换薄表反而 Tatoeba 66.8→64.0、fixfixed 91.1→88.7，所以共用的是厚表。

```bash
python3 dict/build_thick_dict.py --source /path/to/rime-ice --frost /path/to/rime-frost
```

#### 词表校核

两张上游 `ext` 表是把语料 n-gram 当词条写的（`这次是`、`没啥问题`、`发了一条`），白霜还把语料
频次直接当词频，整张并进来会让碎片顶到候选前面。所以合并完要拿 jieba 的 `dict.txt` 过一遍：

| 词条 | 处置 |
|---|---|
| 一至二字 | 全部留下 |
| 三至四字 | 词表里有、或在薄词库里，才留 |
| 五字以上 | 词表里有且（在薄词库或权重 ≥300），或（在薄词库且权重 ≥300） |
| 音节数 >8 / 字数 >8 | 丢 |
| 整词由数词与计量单位组成（`八百八十八`、`六七四九年`） | 词表里没有就丢 |
| 八字以上、结尾是条例 / 办法 / 规定 / 细则 / 通知 / 公约 | 丢 |
| `姓` + 单姓（`姓韩`、`姓卢`） | 丢 |

校核把合并后的 94 万条砍到 45 万条：词表外 46.3 万、数字 2.0 万、超长 0.6 万、姓氏 277、法规 168。
常用词覆盖基本不动（wordfreq 前 2 万条 99.97%→99.94%，前 5 万 98.69%→98.48%），掉的 12 条是
`瞭解`/`藉由`/`反覆` 这类繁体写法。`--no-check` 跳过校核，`--min-weight-short N` 给三到四字
词条放开一条权重下限（默认 0，只认词表与薄词库）。

代价：五字以上词条从 18.6 万条降到 3,021 条，`液化天然气`、`紫外线照射`、`分布式缓存` 这类不在
词表里的长术语要靠造句拼出来。要补就写进 `extra_words.tsv`。

阈值消融（`eval/run.sh` 在模拟器上跑，基线是 94 万条那一版）：

| 配置 | 条数 | overall | 简拼 | 九键整句 |
|---|---|---|---|---|
| 94 万条（旧基线） | 940,124 | 72.5% | 43.7% | 80.0% |
| 默认（三到四字只认词表/薄词库） | 450,813 | 71.0% | 32.6% | 77.1% |
| `--min-weight-short 500` | 454,444 | 71.2% | 31.0% | 77.5% |
| `--min-weight-short 500 --min-weight-long 20` | 461,894 | 71.2% | 31.4% | 77.5% |
| `--min-weight-short 20 --min-weight-long 20` | 516,438 | 72.2% | 34.6% | 79.4% |

单字五组在所有配置下都是 +0.0%。简拼的缺口集中在口语整句（`谢谢啦`、`多喝热水`、`钥匙在哪`），
它们在语料里的频次是个位数，阈值放不下来——这块要补得走联想层，不是词库。

### 常用词保底表

`dict/rescue_words.tsv` 收录 wordfreq 前 5 万常用词里、rime-ice 表里有、但随包词库缺的 2,478 条
（泰国、高校、酒吧、氛围、太原、含义…，权重按 zipf 拟合）。`build_dict.py` 会把它与
`extra_words.tsv` 一起并入；前 2 万常用词的 miss32 从 1.6% 降到 0.2%，表体积与部署时间不变。

## 当前产物

- `dict/zheguang_pinyin.dict.yaml`：380,436 条（含 2,478 条常用词保底），约 10.5 MB，构建中间层，不进 APK
- `engine-rime/src/main/assets/rime/zheguang_pinyin_26.dict.yaml`：269,861 条，约 6.8 MB，九键 / 26 键 / 双拼共用（薄词库 + rime-ice + 白霜 + `extra_words.tsv` 日常热词；单字按总权重对齐白霜量级，多字词用 0.20 系数温和融合 `wordfreq`，做词表校核与同音尾部裁剪）

音节数分布：单音节 8,759、双音节 87,218、三音节 97,863、四音节 73,853、五音节 1,693、
六音节 343、七音节 97、八音节 35；超过 4 音节的有 2,168 条。带间隔号的名字
（`阿尔伯特·爱因斯坦`）字数会超过 8，音节数仍按 8 封顶。

上一版（`--min-weight 5000`）是 135,012 条 / 3,530,275 字节；更早的 `rime/rime-pinyin-simp`
是 65,133 条 / 1,197,410 字节。

## 词库导入拼音表

`core/src/main/resources/pinyin_lexicon.tsv.gz` 给导入的外部词库补读音：讯飞等输入法导出的
用户词库只有词面，没有拼音。资源是 gzip 文本，每行 `字/词<TAB>音节 音节`；单字段行是常用字
的默认读音，多字段行是整词读音与单字默认读音不同的多音字词。只存这两类，不是完整词表，
所以体积很小（当前 8,183 个单字 + 7,901 个词级读音，105 KB）。

生成：

```bash
python3 dict/build_pinyin_lexicon.py   # 读当前 zheguang_pinyin_26.dict.yaml
```

`dict/build_dict.py` 重建词库时也会顺带生成它；改了字表或 `DEFAULT_READING_OVERRIDES`
（`build_pinyin_lexicon.py` 里的人工默认读音修正）之后重跑一次。

## 音节 bigram

`dict/build_syllable_bigram.py` 从 LCCC 语料统计相邻音节的转移次数，生成
`engine/src/main/resources/syllable_bigram.bin`（422×422、178KB，每格是 `ln(次数+1)` 的定点值）。
九键音节选择器用它给「下一个音节读法」排序；不要拿它重排整条候选（实测全线掉分）。
重建：

```bash
uv run --with jieba --with pypinyin python3 dict/build_syllable_bigram.py --limit 300000
```

音节顺序取自 `engine/.../Syllables.kt` 的 BASE + EXTRA，改音节表后要重新生成。

## 英文词表

`engine/src/main/resources/english_words.txt` 是英文单词模式的词表，格式为：

```
单词<TAB>词频
```

来源：Hermit Dave FrequencyWords 的 2018 `en_50k.txt`（MIT，见同目录 `english_words.LICENSE`）。脚本过滤成 1–24 位纯小写字母（单字母只保留 `a`/`i`），同词保留最高词频。

生成：

```bash
python3 dict/build_english_words.py
```

当前产物：46,693 条，581,144 字节。

## 中英混输表（mixed/）

`engine-rime/src/main/assets/rime/mixed/` 下两份源数据，供 rime 的混合表（`RimeMixedTable`
按方案编成 `mixed_*.txt` 的 stabledb）使用：

- `en.txt`：`词<TAB>权重`。词面来自雾凇拼音的 `en_dicts/en.dict.yaml` 与
  `en_ext.dict.yaml`，保留原大小写（`iPhone`、`WiFi`）；权重按 `english_words.txt`
  的词频取对数刻度（1–1000），词频表里没有的给最低档。编码 = 词面转小写后只留 a-z。
  词面只收「纯字母」或「带撇号的缩写」（`don't`），其余符号、空格、点整条丢掉；含数字、
  编码短于两位、两字母非缩写的也丢掉；撇号词抹掉撇号后与真词同码时让位给真词
  （`he'll` → `hell` 被丢），同一编码的大小写两种写法只留一条（优先全小写）。
- `cn_en.txt`：`词<TAB>块 块 …<TAB>块类型`。词面与编码来自 `en_dicts/cn_en.txt`，每词只留
  全小写那条编码；词面切成「每个汉字 / 每个数字 / 每段连续拉丁字母」的块，块类型串逐块给
  `p`（拼音音节）或 `l`（拉丁字母段），切不齐编码的词会打印出来并跳过。

```bash
python3 dict/build_mixed.py --source /path/to/rime-ice   # 缺省下载到 /tmp/rime-ice-mixed
```

数据是 rime-ice（GPL-3.0，见 `mixed/LICENSE`），英文词表上游为 `first20hours/google-10000-english`
与 `tumuyan/rime-melt`（Apache-2.0）；权重词频来自 Hermit Dave FrequencyWords（MIT）。

当前产物：`en.txt` 22,392 条 / 266,376 字节，`cn_en.txt` 512 条 / 10,997 字节。

## 联想的词对（predict.db）

`engine-rime/src/main/assets/rime/predict.db` 是 `librime-predict` 用的词对表，格式是
librime 的 MappedFile（不只是文本），生成步骤：

```bash
pip install jieba opencc                    # 语料那一路要 jieba，繁体键要 opencc
python3 dict/build_predict.py               # 词库切分 + LCCC 语料，合并成一张表
python3 dict/build_predict.py --corpus none # 只用词库切分

# 出对比用中间件
python3 dict/build_predict.py --emit-tsv /tmp/new.tsv --emit-word-counts /tmp/words.tsv
python3 dict/build_predict.py --score probability --no-manifest --output /tmp/p.db --emit-tsv /tmp/p.tsv

# 在留出语料上评命中率（留出轮次必须晚于 --corpus-limit）
uv run --with jieba python3 dict/eval_predict.py --table /tmp/new.tsv \
    --compare /tmp/old.tsv --start 300000 --end 305000
```

脚本会把 librime + librime-predict 的源码和 LCCC 语料下到 `/tmp/zheguang-predict`，
现编 librime-predict 自带的 `build_predict`（需要主机上有 `g++`、`libglog-dev`、
`libmarisa-dev`），再把 `predict.db` 写到 assets。每条前缀会额外写一份 OpenCC s2t
转换出的繁体键，保证繁体模式下上屏繁体词后还能查到联想。

两路词对合并，各自负责不同领域：

- **词库切分**：`dict/zheguang_pinyin.dict.yaml` 里除了单词还收了很多词组（`中国政府`、
  `我们今天`），把词组按词切开就是一条「上一个词 → 下一个词」的共现，权重取词组词频。
  书面词的搭配靠这一路：`中国 → 政府 / 企业 / 人民`、`政府 → 采购 / 部门 / 机构`。
- **对话语料（LCCC）**：`thu-coai/CDial-GPT` 的 LCCC 语料（MIT，见同目录 `lccc.LICENSE`），
  文件是**按字切好**的（空格分隔单字），脚本先拼回原句、用 jieba 切词，再统计真实句子里
  相邻的词对。口语衔接靠这一路：`在 → 哪 / 哪里 / 一起`、`谢谢 → 你 / 啦`。

两路权重差着数量级，默认合并方式（`--score per-key-max`）是每一路除以「该前缀在本路的最大值」
再乘源权重相加（语料 1.0、词库切分 0.5），最后取前 `--max-per-key` 个。
`--score probability` 把分母换成「该前缀在本路的出现总数」，分数变成概率尺度、跨前缀可比、
也保留「这条词对有多可信」——但实测更差：在 LCCC 留出 5,000 轮 / 99,131 条探测上，
per-key-max 的 top1 11.6%、命中后条件 top1 34.7%，probability 是 10.9% / 31.5%
（覆盖率高 1.2 个百分点，排序精度低 3.2 个百分点）。所以默认仍是 per-key-max；
probability 留着等「置信度低就不显示」这类功能真要用时再上。

`--min-total` 丢掉一路上出现总数太少的前缀，`--max-contexts` 按前缀总数截断控制体积。

每次生成同时写一份 `predict.manifest.json`（源、license、全部参数、前缀/条数/字节、
`sha256`、算分公式），`predict.db` 因此可追溯、可复现。

命中率用 `dict/eval_predict.py` 量：取 LCCC 的一段留出轮次（轮次要晚于训练用的
`--corpus-limit`），按上屏词后 1-4 字最长命中后缀查表，报 top1/top3/miss，`--compare`
可以拿新旧两张表在同一批探测上配对比较。

语料统计里 `--corpus-min-count 5` 以下的对子会被丢掉，过程中每 50 万句清理一次计数低于 3 的
对子控制内存。`--emit-word-counts` 顺手写出语料里每个词的出现次数（词库重加权要用）。

LCCC 是微博聊天语料，正式语域的词几乎不出现（抽样 8 万轮对话里「中国」一次没有），
所以两路都要，不能只用语料。全量语料 2 亿多字，jieba 切词约 7 分钟。

## 语法模型的 gram（`*.gram`）

`engine-rime/src/main/assets/rime/zh-moqi.gram` 是 `librime-octagram` 的搭配表
（七个中文方案的 `grammar: language:` 都指向它），格式是 MappedFile + Darts 双数组。
它取自白霜拼音（`gaboolic/rime-frost`，GPL-3.0）仓库自带的 `zh-moqi.gram`
（7,339,052 字节 / 7.0 MB / 1,106,402 条键，覆盖 2–7 字跨词搭配与 33,700 条 `$` 句尾键），
来源与校验和见 `engine-rime/src/main/assets/rime/zh-moqi.NOTICE.txt`。

七个方案配合它使用 `collocation_max_length: 5`、`collocation_min_length: 3`、
`collocation_penalty: -9`、`non_collocation_penalty: -4`、`weak_collocation_penalty: -24`、
`rear_penalty: -14`：`zh-moqi.gram` 的值分布中位数在 6.79（`$ ` 尾键在 10.6–11.6），
若沿用 `-12/-4` 与 `rear_penalty: -18` 会让 86% 的搭配键与全部 `$` 句尾键低于阈值静默失效；
压到 `-9/-4` 与 `-14` 并用 `collocation_min_length: 3` 拦住跨词 1+1 字噪声后，既能给跨词短语
和句尾词加分，又不伤害单字/短词排序。

此外，Android 端提供**可选下载的万象 LTS 大模型**（`wanxiang-lts-zh-hans.gram`，约 373 MB / CC BY 4.0，
来自 `amzxyz/rime-wanxiang-data`）：入口在「设置 → 输入 → 语言模型」（亦可从「词库下载 → 更多」进入）。
文件持久化在 `files/grammar/models/`，启用时通过符号链接挂到 `user/` 并经 `<schema>.custom.yaml`
统一补丁覆盖七个中文方案的 `grammar:` 参数（`max_length=5, min_length=2, -14/-6/-100/-18`），
配合 `MADV_RANDOM`、禁止顺序预读、空闲/周期/低内存 `MADV_DONTNEED` 裁剪与卸载时 `rime_finalize` 解除 mmap。

历史：之前随包的是 `wanxiang-lts-2char.gram`（0.49 MB / 74,288 条 2 字键，裁剪自万象 LTS
`wanxiang-lts-zh-hans.gram`，418 MB，CC BY 4.0，工具仍留在 `dict/gram/`）；更早还用过
`zh-hans-t-essay-bgc.gram`（10.4 MB）和自建的 `zh-hans-t-word.gram`。`wanxiang-lts-2char`
只有 1+1 单字窗口、没有多字搭配也没有 2 字以上的 `$` 尾键，连打四五个字时看不到词间关联。
自家生成脚本（工具已编通，**尚未验收**）：

```bash
python3 dict/build_gram.py --pairs /tmp/predict-new.tsv --output /tmp/zh-hans-word.gram
python3 dict/build_gram.py --pairs /tmp/predict-new.tsv --context 2 --word-prefix 2   # 长窗口
```

数据来自三处（词对表请用 `build_predict.py --score probability --emit-tsv` 产出：gram 的值取 `词频(词1) × P(词2|词1)`，`score` 列必须是真实条件概率，用 `per-key-max` 归一会把跨前缀的量级压平）：`build_predict.py --emit-tsv` 的词对（每条 `词1 → 词2` 按「上下文尾 k 字 +
后继前 m 字」展开，值为 `词频(词1) × P(词2|词1)`）、词库每个词内部的相邻两字（按词频加权）、
jieba 词表里词库没有的词（词频按 `gen_essay.py` 同一条拟合换算）。另外给每个词写一条 `词$`
词尾键，键长上限 8（与 `kMaxEncodedUnicode` 一致）。

**覆盖率是自建 gram 的短板**：旧的 `zh-hans-t-essay-bgc.gram` 是 1,491,401 个 2 字键 / 10.4 MB，
源自我们拿不到的大语料（名字里的 `bgc`）；用词对 + 词库 + jieba 词表只能做到 31 万键 / 2.5 MB。
所以自建表只作评测对照，线上用白霜自带的 `zh-moqi.gram`——**要不要换必须用 `eval/` 量**，不要因为
语法上更「高级」就换。换的方法是改 schema 的 `grammar: language:` 指向新文件名、同步
`RimeEngine.CRITICAL_FILES` / `prefetchSchema` 与 `linux/tools/build_assets.py` 并抬
`RimeAssets.VERSION`，跑 `bash eval/run.sh <标签>` 与基线配对比较。

## 联想 top-3 表

`dict/build_assoc.py --tsv /tmp/predict-new.tsv` 把 `build_predict.py --emit-tsv` 的词对裁成每个前缀
top-3（前缀统一取最后 4 个字），写到 `core/src/main/resources/assoc_zh.tsv.gz`（87,283 个前缀 /
644KB）。查询端 `core/AssociationTable` 按 4→1 字后缀回退，补 rime predictor 只做整词精确匹配的缺口。

```bash
python3 dict/build_predict.py --emit-tsv /tmp/predict-new.tsv --output /tmp/predict.db --no-manifest --score probability
python3 dict/build_assoc.py --tsv /tmp/predict-new.tsv
```

`dict/build_char_assoc.py` 另生成字符上下文表 `core/src/main/resources/assoc_char.tsv.gz`：上下文取每个词之前的
1–3 个汉字（跨词），按总次数取前 4 万个、每个上下文最多 10 个后继、最少出现 3 次。LCCC 留出 11.7 万条探测上
词表 top1 10.6% / top3 19.7%，字符表 13.2% / 24.0%，合并 13.5% / 24.6%。

```bash
uv run --with jieba python3 dict/build_char_assoc.py --limit 300000
```

## 生僻字读音表

`dict/build_rare_chars.py` 生成 `engine/src/main/resources/rare_chars.tsv.gz`：随包主词库
（`engine-rime/src/main/assets/rime/zheguang_pinyin_26.dict.yaml`）未收录的单字读音 `(音节, 汉字)`，
按音节分桶。每行 `音节<TAB>汉字汉字…`，桶内按 Unihan 的 `kTotalStrokes` 从少到多排。
当前产物 37,938 字 / 44,270 条读音 / 416 个音节，未压缩 150 KB、gzip 后 111 KB，最大的桶是 `yi`（792 字）。

```bash
python3 dict/build_rare_chars.py                    # 下载数据到 /tmp/pinyin-data 再生成
python3 dict/build_rare_chars.py --source-dir DIR    # 用本地已下好的 pinyin.txt 与 Unihan.zip
```

开关打开时这些字接在候选末尾（`engine/RareChars` + `BarCandidates.assemble(rareChars = ...)`），
不进 rime 词库，机理与实测见 `AGENTS.md`「生僻字候选」那条。

来源：读音取 [mozillazg/pinyin-data](https://github.com/mozillazg/pinyin-data) 的 `pinyin.txt`
（MIT，44,440 字，合并 Unihan `kMandarin` / `kHanyuPinyin` / 汉典 / CC-CEDICT；含 Ext-A 5,788、
Ext-B 14,623、Ext-C 以上 2,933，本身只有 BMP 的字进不了常用字表以外这批），笔画取
[Unicode Unihan](https://www.unicode.org/Public/UCD/latest/ucd/Unihan.zip) 的 `kTotalStrokes`。
许可证文本落在 `engine/src/main/resources/rare_chars.LICENSE.txt`，改完直接重新构建即可
（不是 rime assets，不用抬 `RimeAssets.VERSION`）。

## 日语词表

日语不再在这里生成词表：`japanese_dict.txt` 与 `build_japanese_dict.py` 已随纯 Kotlin
回落引擎一起删掉，日语由 rime 的 `jaroomaji` 方案（`engine-rime/src/main/assets/rime/jaroomaji*`，
词表是 JMdict 全量）出候选。

`build_ja_inflection.py` 补的是**用言活用形与常用短语**（JMdict 只收辞书形，`食べました`、
`高かった`、`食べてください` 一条都没有）：

```bash
curl -O http://ftp.edrdg.org/pub/Nihongo/JMdict_e.gz && gunzip JMdict_e.gz
# ① 用 mozc 词典的词代价重排辞书形权重，并算出派生形用的加分表
python3 dict/build_ja_frequency.py --mozc-dir <mozc>/src/data/dictionary_oss \
    --bonus /tmp/ja_bonus.tsv --reweight
# ② 生成活用形与常用短语
python3 dict/build_ja_inflection.py --jmdict JMdict_e --bonus /tmp/ja_bonus.tsv \
    --out engine-rime/src/main/assets/rime-ja/jaroomaji.inflection.dict.yaml
```

词代价来自 mozc 的 `dictionary_oss`（mecab-ipadic 与 mozc 自己的统计），只用来排权重：
`(6000 - 代价) / 100`，封顶 60，辞书形的权重变成 40000 + 加分 + 原档位。**没重排就等于
`読む`/`詠む`、`書く`/`描く` 这些同档次的词靠行号撞运气。**

- 只展开有 `ke_pri`（常用写法）的动词，异体字不进；权重按 `ichi1`/`news1`/`nfNN` 算，
  同权重跟着辞书形在 `jaroomaji.jmdict.dict.yaml` 里的行号排。
- 覆盖：动词 ます・ました・ません・ませんでした・て・た・ない・なかった・たい・たかった・
  ている・ていません・れば・意向・可能・受身・使役（一段 / 五段含音便 / サ変含汉语名词的
  「名词 + します」/ カ変）；イ形容词 く・かった・くない・くなかった・ければ・くて・
  かったら・くても・くなる・すぎる・そう；ナ形容词 だ・です・だった・でした・ではない・
  じゃない・なら・で・に・な；常用动词的て形短语（ください・しまう・しまった・おく・おいた・
  みる・みた・もいい・から 等）与イ形容词的叮咛形（です・かったです・くないです）。
- 只留带 `ke_pri` 的常用写法与带 `re_pri` 的常用读音：JMdict 里挂着 `喰べる`、`たかーい`、
  `えい` 这类异体和口语形，放进来就是垃圾码。
- 生成物（249,022 行、11.8MB）跟其它词表一样提交在仓库里，不进 APK 之外的构建流程；
  改完要抬 `RimeAssets.VERSION`。派生物按 JMdict 的 CC BY-SA 4.0 授权，文件头写了出处。

## 粤拼词库

粤拼不用这里生成：词库直接取自 [rime-cantonese](https://github.com/rime/rime-cantonese)
（词条 CC-BY-4.0，`jyut6ping3.maps` 部分 ODbL-1.0），只做合并与音节表抽取。

```bash
# 合并五份子表成一份随包词库（默认从 GitHub 拉，--source-dir 指向本地副本）
python3 dict/build_yue_dict.py
# 从词库的码列抽出 729 个无调音节
python3 dict/build_yue_syllables.py
```

产物是 `engine-rime/src/main/assets/rime-yue/zheguang_jyutping.dict.yaml`（约 47 万条）、
`essay-cantonese.txt`（给词条加权的语料，缺了它全部权重归零）、`core/src/main/resources/yue_syllables.txt`。
合并时不重算权重、不过滤词条，行序与权重列照原样保留。

联想（下一词预测）用同一个 `build_predict.py`，只跑词库切分那一路——粤语没有对话语料，
`essay-cantonese.txt` 是词频表不是句子，喂不进语料路：

```bash
python3 dict/build_predict.py \
    --dict engine-rime/src/main/assets/rime-yue/zheguang_jyutping.dict.yaml \
    --by-order --corpus none --min-weight 900000 \
    --output engine-rime/src/main/assets/rime-yue/predict_yue.db --no-manifest
```

`--by-order` 是因为粤拼词库 `sort: by_weight` 却没有权重列，按行序给权重。
产物必须叫 `predict_yue.db`（不能叫 `predict.db`，会盖掉普通话那份）。

## Emoji 词表

emoji 候选**不在这里生成**了：直接用雾凇拼音（rime-ice）那套，数据在
`engine-rime/src/main/assets/rime/opencc/`：

```
emoji.json     OpenCC 转换配置（mmseg 分词 + emoji.txt/others.txt）
emoji.txt      词<TAB>词 emoji…    候选词对上就补这个表情
others.txt     同一格式的补充表（符号、序号这些）
LICENSE        rime-ice 的 GPL-3.0 全文
```

五个拼音方案（含 T9）的 `engine.filters` 里挂了 `simplifier@emoji`，开关名是 `emoji`，
`RimeEngine.setEmojiEnabled()` 就是推这个开关。emoji 由 librime 在出候选时补在对应词后面
（`书` → 📖 📚、`树` → 🌳），服务只负责**只留一条**。

想改/删某个词的表情就直接改 `emoji.txt`（一行一个词，删掉那行就是不出），改完抬
`RimeAssets.VERSION`（`RimeEngine.kt`）再重新构建。

来源：https://github.com/iDvel/rime-ice （GPL-3.0），取自其 `opencc/emoji.txt` /
`others.txt` / `emoji.json`。

## 字形码表（笔画 / 仓颉）

`dict/build_stroke_dict.py` 与 `dict/build_shape_dicts.py` 生成笔画与仓颉码表：

```
engine/src/main/resources/stroke_dict.tsv.gz             字<TAB>码<TAB>真字频<TAB>层级<TAB>标记  43,865 条 / 269 KB
engine-rime/src/main/assets/rime/zheguang_stroke.dict.yaml  字<TAB>hspnz 编码<TAB>权重          15,655 条 / 305 KB
engine-rime/src/main/assets/rime/zheguang_cangjie.dict.yaml 字<TAB>仓颉码<TAB>权重              17,928 条 / 224 KB
```

```bash
python3 dict/build_stroke_dict.py            # 生成原生笔画主资源 + Rime 笔画码表
python3 dict/build_shape_dicts.py            # 两张都生成（笔画委托给 build_stroke_dict.py）
python3 dict/build_shape_dicts.py --cangjie  # 只生成仓颉
```

- 笔画码表来自 **rime/rime-stroke**（LGPL-3.0）固定 rev
  `1e8fff9b9494ddec23b0cbc526bcfd8171a6fd48` 的 `stroke.dict.yaml`；仓颉码表来自
  **Jackchows/Cangjie5**（MIT）固定 rev `c9b64e77951cba48bdfa5de8eaedd1a908666b9b` 的 `Cangjie5.txt`。
- 笔画权重直接从本仓 `zheguang_pinyin_26.dict.yaml` 聚合计算**现代融合真字频**（单字成词 45% + 词内出现 55%），
  保留每字原生笔顺（不再对繁体字码做繁转简合并串码），并系统补充高频倒插笔、偏旁与先写 `辶` 容错码；
  `stroke_dict.tsv.gz` 实现 **100% BMP 汉字零漏删覆盖（20,992 / 20,992）** 并严格分三层：
  `0`=Top-3500、`1`=其余现代通用 BMP（含 16 个高频粤语/港澳台日常单字及大陆/港台双笔顺，如 `嘅` 12/14 画）+ `〇`、
  `2`=全量剩余 BMP 兜底（常用繁体=10 > 有拼音读音 BMP=3 > 其余 BMP=2）+ Ext-B~G + Ext-A(=1)；
  文件已按 `StrokeEngine` 索引序预排序以命中零排序快路径。
  Rime 侧 `zheguang_stroke.dict.yaml` 保留 Tier-0/1 现代 BMP 汉字（含高频粤语日常单字，剔除 Ext-A 与冷门 Tier-2）。
- 仓颉按雾凇 8105 字频重排，字面过一遍 `han_t2s.tsv.gz` 转成简体；繁体输出由方案里的
  `simplifier@traditional` 负责。
- 注音**没有码表**：直接复用 `zheguang_pinyin_26`，靠 `speller/algebra` 把拼音音节改写成
  注音再落到大千键位。

来源与改动记录见 `engine-rime/src/main/assets/rime/zheguang_stroke.NOTICE.md` /
`zheguang_cangjie.NOTICE.md` / `zheguang_zhuyin.NOTICE.md`，许可证全文是同目录的
`*.LICENSE.txt`。
