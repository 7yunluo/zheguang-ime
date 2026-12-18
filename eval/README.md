# 九键候选质量评测

改词库、改 schema、改候选排序之前先跑这里，改完再跑一次比较。所有指标都是名次分，不靠感觉。

## 文件

| 文件 | 作用 |
|---|---|
| `fixtures/t9_cases.tsv` | 评测夹具：`id / text / pinyin / keys / split`，每字一个无声调音节，`keys` 是九键数字码，`split` 是 `tune` 或 `final` |
| `check_fixtures.py` | 校验夹具：音节数 = 字数、每个音节是该字的合法读音（查随包词库）、数字码与音节一致、分组与文本哈希一致 |
| `score.py` | 把回放事件打成分组名次分，输出 `score.json`，退出码给门禁用 |
| `compare.py` | 配对比较两份事件，给每组 delta ± 置信区间、fixed/broke、名次迁移 |
| `run.sh` | 串起「夹具校验 → 单测 → 真机回放（九键 + 26 键两个测试类）→ 打分 → 与基线比较」 |
| `runs/<标签>/` | 每次跑的输出（`replay.tsv` / `score.json` / `compare.json`），不进版本库 |

## 事件格式

回放测试往 stdout 打一行一个事件：

```
EVAL<TAB>id<TAB>stage<TAB>rank<TAB>候选|候选|...
```

- `stage` 六种：
  - `immediate_chars`（边打边看的单字）、`immediate_clauses`（边打边看的词句）：候选栏第一档 32 条里，目标的名次。
  - `wide_chars` / `wide_clauses`：同样两处，但读 300 条——**实际被 schema 的 `page_size`（120）封顶**，也就是候选面板的上限。命中却没进第一档 = 排序问题；宽窗口里也没有 = 召回问题，这两件事的修法完全不同。
  - `segmented_clauses`：夹具有完整音节边界，这一组按边界插 `'` 再查一次。它和 `immediate_clauses` 的差就是「自动切分损失了多少」——实测只差 2 条，所以切分不是整句缺口的主因。
  - `settled_chars` / `settled_clauses`（停顿后重排）：当前 rime 停顿后不会重排，这两组与 `immediate_*` 恒等，只做记录，不进 `overall`。
  - 26 键四方案各三组：`pinyin_*`（全拼）、`flypy_*`（小鹤）、`ziranma_*`（自然码）、`microsoft_*`（微软），后缀 `_chars`（首音节单字）/ `_clauses`（整句）/ `_abbrev`（只打首键的简拼）。同一个夹具、同一批目标，编码按方案换算，由 `EvalReplayPinyinTest` 打出。`overall` 取本次跑的那一对主分组。
    注意装配参数要跟服务层一致：`BarCandidates.assemble` 的 `fullPinyin` 只对全拼/九键为 true，**双拼必须传 false**（`CandidateLength.doublePinyin` 按两键一音节数），传错会让 `CandidateLength.filter` 提前裁掉正确长度的候选，量到的就不是用户看到的那一列。
- `rank`：目标文本在候选里的名次，从 1 起，不在候选里记 `-1`。
- 只在完整音节边界上评分，半截输入不出事件。
- `overall` 只取 `immediate_chars,immediate_clauses`（`--overall-stages` 可改），避免重复数据稀释单组的退步。

`FUZZY=1 bash eval/run.sh <标签>` 让 26 键回放带全套模糊音（写满方案补丁，跟服务层生产口径一致）；九键的近音只从读音选择器进入，`zheguang_t9` 不写补丁。开关状态不同，基线不可比。
`run.sh` 用 `grep -h 'EVAL' engine-rime/build/outputs/androidTest-results/connected/*/*.xml` 收集，所以回放测试必须把事件打到 stdout（`RimeCandidateDiagTest` 那套就是这么做的）。

## 指标

名次分 `ratio**(rank-1)`，默认 `ratio=0.5`、`cutoff=4`，即 1 / 0.5 / 0.25 / 0.125，第 4 名之后 0 分。同时给出 `top1`、`miss`（不在候选中）、以及 `1.96·σ/√n` 的置信区间。`--ratio 0.6667` 跑一遍做敏感性检查。

## 命令

```bash
python3 eval/check_fixtures.py                                   # 只校验夹具
./gradlew :engine-rime:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=\
dev.yunluo.zheguang.rimengine.EvalReplayTest,dev.yunluo.zheguang.rimengine.EvalReplayPinyinTest
bash eval/run.sh <标签> [基线目录]                                # 全流程
```

## 语法模型（octagram）试过的一次

2026-11-15 试过把字级搭配表的窗口从 2 字扩到 4 字（`dict/build_gram.py --context 4`，7.6MB / 103 万窗口 替掉随包的万象 2 字模型 498KB），`pinyin/flypy/ziranma/microsoft_clauses` 全线 −1.7～−1.8%，调淡惩罚后 `immediate_clauses` −14.7%，**已回退**（细节与教训见 `AGENTS.md`「4 字窗口的语法模型试过」那条）。要再动这块先跑门禁，别凭直觉。

## 退出码

`0` 通过 / `1` 有分组退步 / `2` 证据无效（用例不同、事件格式错） / `3` 门禁没跑完（回放缺失或失败）。优先级 `2 > 1 > 3 > 0`，**`3` 不算通过**。

## 防过拟合

- 夹具按 `sha256(text) % 2` 固定切成 `tune` / `final`：调参只看 `--split tune`，`final` 只在定稿时跑一次。
- 夹具只用来打分，不参与任何训练与调参输入。
- 加用例会让旧基线不可比（`compare.py` 报「证据无效」），**加完必须重跑一次基线**。加用例前先想清楚是为了覆盖哪一类退化，别按新用例回头改算法。
- 夹具现在是 203 条（tune 107 / final 96），以 2-8 字口语短句为主，`check_fixtures.py` 负责拦住音节、数字码、分组上的错；读音用 pypinyin 交叉校验过，其中 10 条多音字曾标错，已修正。

## 基线

`eval/baseline/current/` 是上一次验收的 `replay.tsv` + `score.json`（不进版本库）。加了新的 stage 之后旧基线缺那几组，`compare.py` 会按「门禁没跑完」退出，**重新跑一次存成基线**即可：

```bash
bash eval/run.sh <标签> && rm -rf eval/baseline/current && cp -r eval/runs/<标签> eval/baseline/current
```

## 回放的环境要求

- 冷启动：`run.sh` 会先 `run-as … rm -rf files/rime/user`。**不要用 `RimeAssets.reset()`**，那会把 shared 一起删掉、触发全量重拷。
- 回放不提交、不开学习，只能测冷启动的候选质量。
- 26 键回放要临时关掉纠错，否则 `Correction.merge` 生成的变体不在回放里，量到的不是真实链路。模糊音已经是方案补丁（`FuzzySchemaPatch`）：回放前要按用户开关先写 `<方案>.custom.yaml` 再部署，才有近音候选。
- 事件同时落 `additionalTestOutputDir/replay.tsv`（AGP 收进 `connected/<设备>/`），`run.sh` 优先读它，取不到再退回 grep logcat。
- **「零事件」先怀疑测试 APK 没装上**：AGP 在 MIUI/HyperOS 上装包失败时只写 `tests="0"` 并 exit 0，不报错。看 `engine-rime/build/outputs/androidTest-results/connected/*/TEST-*.xml` 与设备目录下有没有 logcat 文件；确实没装上，`run.sh` 会按退出码 3（门禁没跑完）处理，**不算通过**。

## 旧版 TSV 连续表的离线对照

`eval_continuation.py` 读取旧版 `assoc_cont.tsv.gz`，用于复现下面的历史对照。随包二进制表的评测见下一节。

```bash
python3 dict/eval_continuation.py --start 6100000 --end 6200000 --old-tables
```

它给 top1 / top3 / miss / covered，并且能分「全部探针」与「上屏整词子集」两组——`wholeWordOnly`
（上屏整词后跳过 1 字回退）只对后者生效，改这条路径时两组都要看。

**已量过的三件事（2026-11，980,101 条探针）**：

| 改动 | 结果 |
|---|---|
| 连续表替掉旧的两张静态表 | top1 14.5%→19.2%、top3 25.6%→30.9%，覆盖面持平（**采用**） |
| 1 字回退行加首选概率门槛（CyIME 的 `MIN_NEXT_WORD_SHARE`） | top3 −0.2～−0.5 个点（**不采用**） |
| 「补词 / 接词」掩码（CyIME 的 completions 掩码） | top3 −1.0～−1.6 个点（**不采用**，见 `dict/tag_word_completions.py` 的说明） |
| 现在 `wholeWordOnly` 跳过 1 字回退的代价 | top3 −0.9 个点，影响 5.9% 的查询（**待定**） |

这一组指标只覆盖「表」这一路；rime 预测段与本机自学习怎么进评测，见下一节。

## 联想整链路

随包的 `core/src/main/resources/next_words.bin.gz` 由 `python3 dict/build_next_words.py --corpus <LCCC.jsonl.gz>` 生成，依赖 NumPy。
联想评测走服务层同一份 `core/PredictionFusion`，合并上文、rime 预测段、连续表、个人词对和静态搭配。
`full` 记录同步展示的候选。服务层还会用 MSIME 异步重排联想，下面的 `reorder_after` 衡量输入拼音后的候选调序。

| 文件 | 作用 |
|---|---|
| `fixtures/prediction_cases.tsv` | 探针：`id / context / last_word / pinyin / target / split`，来自 LCCC **留出段**（第 610 万轮往后，连续表的训练上限是前 600 万轮），2400 条按 `sha256` 切成 tune / final |
| `../dict/build_prediction_eval.py` | 生成探针，默认读取 `/tmp/zheguang-predict/lccc_base_train.jsonl.gz`，也可用 `--corpus` 指定语料 |
| `fixtures/personal_pairs.tsv.gz` | 本机自学习的**代理**词对（`上文<TAB>词<TAB>次数`，20 万条），统计自 LCCC **训练段**（前 600 万轮），所以和探针不交叉；`../dict/build_personal_pairs.py` 生成 |
| `../engine-rime/src/androidTest/.../EvalPredictTest.kt` | 真机一场跑两件事：① 把每条探针的上一条上屏词真的提交一次，取 predictor 的预测段（`PRED` 事件）；② 打目标词的码取候选，量内置重排模型调序前后目标词的名次（`EVAL` 事件，config 为 `reorder_before` / `reorder_after`） |
| `../core/src/test/.../PredictionEval.kt` | 离线跑融合与消融，打 `EVAL` 事件（`./gradlew :core:predictionEval`） |
| `score_predict.py` | 打分 + 与基线配对比较（`--require` 指定必须有的 config，第一个当 overall），退出码给门禁用 |
| `predict.sh` | 串起「探针校验 → 真机录制 → 离线融合 → 打分 → 比较」 |
| `baseline/predict/` | 上一次验收的 `events.tsv` + `predict-rime.tsv` + `score.json` |

事件两段：

```
PRED<TAB>id<TAB>ok|miss<TAB>候选|候选…        # rime 侧录制，miss 表示这个码出不了上文词
EVAL<TAB>id<TAB>config<TAB>rank<TAB>候选|候选… # 融合结果，rank 从 1 起、不在行里记 -1
```

`config` 这几组一起报，`overall` 只认 `full`：

- `full` 服务层当前参数（连续表用包含首路上文的最长上下文，各路归一后加权相加）；
- `all_contexts` 几路上文并进同一路；`ctx_decay50` 多路各算一路、逐路降权（两个对照）；
- `old_max` 2026-11 之前的融法（各路取最大值、只看第一个上文）；
- `no_personal`（关掉本机自学习那一路）、`cont_only`（关 rime 与静态表）、`rime_only`（只留预测段）、`no_wholeword`（不做整词跳过 1 字回退）；
- 调序那一段是 `reorder_before` / `reorder_after` 两组，`--require reorder_after,reorder_before` 单独打分，基线文件叫 `candidates-score.json`。

指标包括 `top1`、`top3`、`top5`、`hit8`、`miss` 与名次分 `0.5**(rank-1)`（cutoff 8），带 1.96·σ/√n 置信区间。`multi@3` 单独统计目标词至少两字的前三命中率，JSON 同时记录分母 `multi_n`。

```bash
python3 dict/build_prediction_eval.py                 # 重新生成探针（改了取样段才需要）
python3 dict/build_personal_pairs.py                  # 重新生成自学习代理词对
bash eval/predict.sh <标签>                            # 全流程，需要连着真机
python3 eval/score_predict.py eval/runs/<标签>/events.tsv --baseline eval/baseline/predict
```

退出码同九键那套：`0` 通过 / `1` `full` 显著退步 / `2` 夹具变了旧基线不可比 / `3` 门禁没跑完。

**旧夹具历史读数（2026-11-15，2400 条探针，rime 预测段覆盖 2209/2400）**

旧夹具逐句计数，误入连续表的训练范围。新夹具与 `build_next_words.py` 统一按 JSONL 行号计数，一行是一段对话。更换夹具后要重录 rime、重跑基线。该留出范围只针对连续表和代理词对，随包 `predict.db` 和预训练模型的语料可能与留出段重叠。

| config | top1 | top3 | hit8 | score |
|---|---|---|---|---|
| `full`（线上参数） | 20.3% | 30.7% | 42.0% | **0.2523** |
| `cont_only` | 20.4% | 31.3% | 39.1% | 0.2548 |
| `no_personal` | 20.5% | 30.7% | 41.5% | 0.2535 |
| `no_wholeword` | 20.5% | 30.8% | 42.2% | 0.2537 |
| `old_max`（2026-11 之前的融法） | 17.5% | 28.5% | 40.9% | 0.2278 |
| `rime_only` | 12.2% | 20.7% | 29.7% | 0.1627 |

读法：

- **融合口径 + 上文取法**：取最大值 → 归一相加、多路并一路 → 按次序取第一个有结果的，合计比 `old_max` **+0.0245**。
- **连续表覆盖面是最大的杠杆**：上下文从 12 万扩到 25 万（`--contexts 250000 --min-total 10`，4.7MB → 8.6MB），`cont_only` tune +0.0114 / final +0.0169；再扩到 40 万（15MB）还能到 tune 0.2518 / final 0.2767，但堆占用接近三倍、桌面加载 91→239ms（真机 662ms 起），先取 25 万这一档。
- **多给后继（`--top 8`）没有收益**：上下文数与权重都不动、只把每个上下文的后继从 6 条加到 8 条，tune/final 都回到基线水平——涨的点全来自「更多上下文」，不是「每个上下文更多候选」。
- **`rime_only` 0.16，但 `full − cont_only` 是 −0.0026**：rime 预测段现在对总分没有正贡献，要它有用得换 `predict.db` 或上 octagram。
- **上文调序（`reorder_before` → `reorder_after`，同一批探针）**：顶住目标词的码取候选，旧版评测使用词对重排，按代理词对把有证据的候选在同读音组里提前——**top1 83.5%→88.2%（+4.7 个点）、名次分 +0.0301 ± 0.0062**；只看上文词在代理词对里有记录的那 2226 条，top1 84.0%→89.1%、+0.0325 ± 0.0067，**升 138 条 / 降 24 条**。降的那些是同一读音组里被别的词挤下去的，动不了的跨读音候选一律没动，所以上限可控。
- **权重已经到平台**：`CONTINUATION_WEIGHT` 1.2/2.0/3.0、`RIME_WEIGHT` 0.4/0.8/1.2、`PERSONAL_WEIGHT` 0.6/1.2 全是噪声级差异（配对 CI 覆盖 0）。唯一动过的是 `PERSONAL_WEIGHT` 1.2 → 0.6：代理词对下 1.2 比「不带自学习」**显著**更低（tune −0.0059 ± 0.0049）。

**已知盲区二**：`PredictionFeedback`（本机曝光/点击）这类**要靠用户行为才长出数据**的机制，回放里 `adjust` 为空、是 no-op，工装永远显示「无变化」。它值多少只能靠真机用几天看，别指望门禁。

探针按原文下一个词精确匹配，其他合理的接续也会计为未命中。调整虚词权重时同时查看总体与多字词指标。

调序那一段要连着真机跑（候选来自 rime），`predict.sh` 会一次录完两段；`--require reorder_after,reorder_before` 单独打调序的分，基线是 `baseline/predict-candidates/candidates-score.json`。

注意事项：

- **探针与连续表同源但不同段**，调整 `build_next_words.py` 的 `--corpus-limit` 后，重新生成夹具时应把 `--start` 设在训练上限之后。
- rime 那段必须真机：`predict.db` 是 librime 的 MappedFile，Python 侧没有等价实现。
- 录制事件的测试包跑完会被卸载，文件留不住，`predict.sh` 从 AGP 收的 logcat 里抠 `PRED` 行；**「零事件」先怀疑 APK 没装上**（MIUI/HyperOS 上 AGP 会静默 exit 0），此时按 3 处理。
- 录之前不删 `files/rime/user`：预测段只读 `predict.db`，但删掉会把用户学过的词一起清掉，代价比收益大。
- 基线不进版本库（`eval/.gitignore` 里的 `baseline/predict/`），第一次要自己存一份：
  `bash eval/predict.sh <标签> && mkdir -p eval/baseline/predict && cp eval/runs/<标签>/{events.tsv,predict-rime.tsv,score.json} eval/baseline/predict/`

