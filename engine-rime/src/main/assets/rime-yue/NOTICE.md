# 粤拼词库来源与许可

本目录的 `zheguang_jyutping.dict.yaml` 由 [rime-cantonese](https://github.com/rime/rime-cantonese) 的五份词库表合并而成。

- 上游仓库：https://github.com/rime/rime-cantonese
- 取用 commit：`259f0e48bba840c3a2e0d117539e96937f3d89bc`（上游tag `latest`，数据版本 `2026.08.10`）
- 许可：词条数据 CC-BY-4.0（`LICENSE-CC-BY`）；`jyut6ping3.maps` 部分含 OpenStreetMap 派生数据，ODbL-1.0（`LICENSE-ODbL`）

## 取用的文件

| 文件 | 内容 | 词条行数 |
|---|---|---|
| `jyut6ping3.chars.dict.yaml` | 单字表 | 34362 |
| `jyut6ping3.words.dict.yaml` | 词组表 | 103077 |
| `jyut6ping3.phrase.dict.yaml` | 短语表 | 330701 |
| `jyut6ping3.lettered.dict.yaml` | 含数字与英文的杂项表 | 1293 |
| `jyut6ping3.maps.dict.yaml` | 街道地名表，OpenStreetMap 派生，ODbL | 4439 |

## 合并口径

- 顺序：jyut6ping3.chars.dict.yaml → jyut6ping3.words.dict.yaml → jyut6ping3.phrase.dict.yaml → jyut6ping3.lettered.dict.yaml → jyut6ping3.maps.dict.yaml
- 每行 `词<TAB>粤拼码<TAB>可选权重` 原样保留，权重不重算、词条不过滤也不去重。
- 各表的 yaml front matter 与注释行不进产物，段与段之间加一行注释标出来源文件。
- `vocabulary: essay-cantonese` 是必须的：上游五张表大多没有权重列，缺了这份语料所有词条权重归零，候选顺序会乱。
- 音节表只取 chars / words 两段的码列：lettered 里是英文借词的粤化转写（`feel` / `iks` / `plen`），不是粤拼音节。

## 重新生成

```bash
python3 dict/build_yue_dict.py                  # 按钉住的 commit 下载
python3 dict/build_yue_dict.py --source-dir /path/to/rime-cantonese
```

音节表 `core/src/main/resources/yue_syllables.txt` 由 `dict/build_yue_syllables.py` 从本目录的 `zheguang_jyutping.dict.yaml` 的码列抽取。

## 联想词对

`predict_yue.db` 由 `dict/build_predict.py --by-order --corpus none` 从 `zheguang_jyutping.dict.yaml`
的词组切分生成（粤语没有对话语料，只跑词库那一路），命令写在 `dict/README.md`。
