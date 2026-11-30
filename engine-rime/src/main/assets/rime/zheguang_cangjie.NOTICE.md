# 仓颉方案用了什么

`zheguang_cangjie.schema.yaml` 的写法参照 **rime/rime-cangjie**（LGPL-3.0，全文见
`zheguang_cangjie.LICENSE.txt`）的 `cangjie5.schema.yaml`。

- 码表 `zheguang_cangjie.dict.yaml` 由 `dict/build_shape_dicts.py` 从 **Jackchows/Cangjie5** 固定版本
  `c9b64e77951cba48bdfa5de8eaedd1a908666b9b` 的 `Cangjie5.txt` 生成，码表许可证 MIT，
  全文见 `zheguang_cangjie.LICENSE.txt`（Copyright © 2025 朱邦復 / 倉頡之友·馬來西亞 / 倉頡五代補完計劃）。
- 原表不带字频，按雾凇 8105 字频排序；只留 8105 与扩展 A 的字，部首、笔画符号、兼容汉字与
  增补平面丢掉。编码本身没改。
- 码表是繁体字面，生成时统一转成简体（与项目其它词库一致）；繁体输出走方案里的
  `simplifier@traditional`，方向与 CyIME 的「繁体转简体」相反。
- 没有照搬 rime-cangjie 的拼音反查与「常用 / 增广」开关。

来源：https://github.com/Jackchows/Cangjie5/tree/c9b64e77951cba48bdfa5de8eaedd1a908666b9b
