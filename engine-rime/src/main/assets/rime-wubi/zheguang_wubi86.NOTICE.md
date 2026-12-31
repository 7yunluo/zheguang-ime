# 五笔 86 方案用了什么

`zheguang_wubi86.schema.yaml`（纯五笔 86）与 `zheguang_wubi86_pinyin.schema.yaml`（五笔 86 拼音混输）
的写法参照 **rime/rime-wubi**（LGPL-3.0）与 **KyleBing/rime-wubi86-jidian**（MIT），全部采用
librime 原生组件实现，不依赖任何 Lua 插件；上游许可证全文见 `zheguang_wubi86.LICENSE.txt`。

## 码表来源与加工方式

码表 `zheguang_wubi86.dict.yaml` 与单字全码映射 `wubi86_chars.tsv` 均由 `dict/build_wubi_dicts.py`
从以下固定提交自动生成（仅用于桌面端，Android APK 构建时排除 `rime-wubi/**`）：

1. **主干单字与核心词库**：**rime/rime-wubi** 固定版本
   `3c3ae84262477f41dadb20aff6bc2b39fa3b38de` 的 `wubi86.dict.yaml`
   （SHA-256 `f833d86b…75fe514888b5a`，许可证 LGPL-3.0，原表源自 ibus-table / 王永民 86 五笔标准）。
   - 完整保留标准王码 86 的 25 个一级简码（含全部 25 个 2 码造词 `stem`）、标准二级/三级简码与四码全码。
   - 覆盖本仓 `zheguang_pinyin_26` 的 8,191 / 8,201 现代简体规范单字（含 8105 通用规范汉字与 BMP 常用简体字）；
     剔除仅繁体单字以消除 1,300+ 组无意义的简繁重码，繁体输出统一交由 OpenCC `simplifier@traditional` 完成。
2. **现代词条补充**：**KyleBing/rime-wubi86-jidian** 固定版本
   `4d08110b8080f6577dad733ada7e5ae5c5e878fd` 的 `wubi86_jidian.dict.yaml`
   （SHA-256 `89df3685…77b21c989c5b`）与 `wubi86_jidian_extra.dict.yaml`
   （SHA-256 `3cf5f611…08c5e67fc97a6e9c`，许可证 MIT）。
   - 吸收其纯汉字现代简体四码词条与补充字（如 `𰻝`），过滤掉英文品牌词、标点与私用区字符。
3. **现代高频词校验与补全**：结合本仓 `zheguang_pinyin_26.dict.yaml` 词频补充现代高频实词（如
   `人工智能`、`智能手机`、`深度学习`、`二维码`、`大数据`、`云计算` 等），严格排除口语碎片、绝不污染
   1/2/3 级简码、绝不压过既有四码单字首位。

## 共享词库设计

- `zheguang_wubi86` 与 `zheguang_wubi86_pinyin` 共享同一份 `zheguang_wubi86.dict.yaml`、同一份
  `zheguang_wubi86_user` 用户词典与同一组同步短语表（`custom_phrase_wubi86`、`quick_phrase_wubi86`、
  `zheguang_synced_wubi86`）。
- 拼音反查与五笔拼音混输直接复用现有已编译的 `zheguang_pinyin_26` 与 `zheguang_pinyin.prism.bin`，
  零重复拷贝拼音主词库。

上游来源：
- https://github.com/rime/rime-wubi/tree/3c3ae84262477f41dadb20aff6bc2b39fa3b38de
- https://github.com/KyleBing/rime-wubi86-jidian/tree/4d08110b8080f6577dad733ada7e5ae5c5e878fd
