# 笔画方案用了什么

`zheguang_stroke.schema.yaml` 的写法参照 **rime/rime-stroke**（四季的風、雪齋、Kunki Chou、宋天）的
`stroke.schema.yaml`，许可证 LGPL-3.0，全文见 `zheguang_stroke.LICENSE.txt`。

- 码表 `zheguang_stroke.dict.yaml` 由 `dict/build_shape_dicts.py` 从 rime-stroke 固定版本
  `1e8fff9b9494ddec23b0cbc526bcfd8171a6fd48` 的 `stroke.dict.yaml`（SHA-256 `b3e93dce…a665791`）生成。
  上游只按 essay.txt 排序、我们不带 essay，所以按雾凇 8105 字频重排；只留 8105 与扩展 A 的字，
  部首（2E80–2FDF）、笔画符号（31C0–31EF）、兼容汉字（F900–FAFF）与增补平面一律丢掉。
- 编码本身没改（h/s/p/n/z 五笔画）。字面统一转成简体，繁体输出走方案里的 `simplifier@traditional`。
- 上游依赖的 lua 插件（`*` 通配、候选排序、分词打词）我们没编进 librime，所以没有照搬。

来源：https://github.com/rime/rime-stroke/tree/1e8fff9b9494ddec23b0cbc526bcfd8171a6fd48
