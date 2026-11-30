# 注音方案用了什么

`zheguang_zhuyin.schema.yaml` 的拼写运算（拼音音节改写成注音、再落到大千键位）参照
**rime/rime-bopomofo** 的 `zhuyin.yaml`，许可证 LGPL-3.0，全文见 `zheguang_zhuyin.LICENSE.txt`。

- 没有新码表：`dictionary: zheguang_pinyin_26` 沿用随包的拼音词库，只另起一个 `prism: zheguang_zhuyin`，
  由 librime 部署时按本方案的 algebra 现建。
- 声调按 rime-bopomofo 的做法派生，但只派 2、3、4、5 声（键码 6、3、4、7）；第一声不打，
  因为词库本身不分声调，声调键在这里只用来分隔音节。
- rime-bopomofo 的声调过滤 lua 与台湾词表（小麦注音，MIT）都没有随包：我们的 librime 没编 lua 插件。
