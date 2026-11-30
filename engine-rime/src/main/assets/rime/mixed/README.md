# 中英混输数据

- `en.txt`：英文单词，格式 `词<TAB>权重`。词面来自雾凇拼音的 `en_dicts/en.dict.yaml` 与
  `en_ext.dict.yaml`（保留原本的大小写，如 `iPhone`、`WiFi`），权重按 `engine/src/main/resources/english_words.txt`
  的词频取对数刻度。只收纯字母与带撇号的词面，撇号词与真词同码时让位。雾凇拼音（rime-ice）
  是 GPL-3.0（见 `LICENSE`）；英文词表上游是 `first20hours/google-10000-english` 与
  `tumuyan/rime-melt`（Apache-2.0）。
- `cn_en.txt`：中英混词，格式 `词<TAB>块 块 …<TAB>块类型`（`p` 拼音音节，`l` 拉丁字母段）。
  词面与编码来自雾凇拼音的 `en_dicts/cn_en.txt`，GPL-3.0（见 `LICENSE`）。
- 两份数据的权重词频来自 Hermit Dave FrequencyWords（MIT，见 `dict/english_words.LICENSE`）。

生成：

```bash
python3 dict/build_mixed.py --source /path/to/rime-ice
```
