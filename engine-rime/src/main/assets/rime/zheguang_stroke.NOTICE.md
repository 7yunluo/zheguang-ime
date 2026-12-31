# 笔画方案用了什么

`zheguang_stroke.schema.yaml` 的写法参照 **rime/rime-stroke**（四季的風、雪齋、Kunki Chou、宋天）的
`stroke.schema.yaml`，许可证 LGPL-3.0，全文见 `zheguang_stroke.LICENSE.txt`。

- 码表 `zheguang_stroke.dict.yaml` 与原生引擎资源 `engine/src/main/resources/stroke_dict.tsv.gz` 均由
  `dict/build_stroke_dict.py`（亦可经 `dict/build_shape_dicts.py --stroke` 触发）从 rime-stroke 固定版本
  `1e8fff9b9494ddec23b0cbc526bcfd8171a6fd48` 的 `stroke.dict.yaml`（SHA-256 `b3e93dce…a665791`）生成。
- 权重采用本仓 `zheguang_pinyin_26.dict.yaml` 聚合的现代融合真字频（单字成词 45% + 词内出现 55%）；
  保留每字原生规范笔顺（不再对繁体字码强行繁转简合并，消除繁体错码污染与 `乾/於/徵/夥` 漏字），
  并补充常见倒插笔与偏旁容错码（含走之底先写 `辶` 变体）。
- Rime 随包码表 `zheguang_stroke.dict.yaml` 保留现代通用 BMP 汉字与高频粤语/港澳台日常单字（含大陆/港台双笔顺，剔除 Ext-A 垃圾）；
  原生引擎 `stroke_dict.tsv.gz` 实现 **100% BMP 汉字零漏删覆盖（20,992 / 20,992）**，冷门 BMP、Ext-B~G 与 Ext-A 分级落在 Tier-2 兜底层并预排序。
- 显示符号采用规范五笔画 `一丨丿丶㇜`（U+31DC，废弃康熙部首 U+2F04 与 U+31D5）。繁体输出走方案里的 `simplifier@traditional`。
- 上游依赖的 lua 插件我们没编进 librime，Android 端由 `:engine` 原生 `StrokeEngine` 承接全前缀词频排序、
  通配符与部首联动。

来源：https://github.com/rime/rime-stroke/tree/1e8fff9b9494ddec23b0cbc526bcfd8171a6fd48
