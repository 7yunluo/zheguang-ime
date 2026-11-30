# librime 补丁

`build.sh` 会在 `fetch_sources` 之后把这里的 `*.patch` 依次 `git apply` 到
`build/src/librime`，已经打过的会被跳过。

当前启用两处补丁：

- `01-script-user-dict-mode.patch`：为 `script_translator` / `Memory` 增加两个向后兼容的可选配置（默认值保持上游行为不变）：
  - `memorize_user_dict`（默认 `true`）：设为 `false` 时加载并查询 `user_dict`，但跳过 `OnCommit` / `OnUnhandledKey` 自动写库，由 `RimeUserWords` 统一把 `UserDictRepository` 的词条（含学习到的单字与词组）同步进 `user_words_script.userdb`。
  - `user_phrase_blocks_sentence`（默认 `true`）：设为 `false` 时，`script_translator` 不再把整码命中的 `user_phrase_` 当作「已可靠匹配」来拦截 `MakeSentences`，也不单独在顶层重放整码 `user_phrase_`（由 `table_translator@user_words` 负责），只在 `PrepareForMakingSentence` 里给系统词典与 `user_dict` 各自按 `max_homophones` 配额进 `WordGraph`，避免复发 `ling'dun'lu` 整句消失事故、同时避免学习词挤占系统同音词名额。

- `02-smart-correction.patch`：基于实测键盘几何的音节图内智能纠错，零 `.custom.yaml` 写入与零重部署开销，由三个会话属性动态控制：
  - `zg_neighbors`（`|` 分隔的 `键:邻键` 映射，前缀 `~|` 表示仅对拼不通的位置纠错，空串表示完全关闭纠错；`script_translator` 需配置 `zg_smart_correction: true`，双拼额外配 `zg_double_pinyin: true`）。
  - `zg_typo_flags`（由 `n`/`t`/`e`/`o` 组成，分别对应邻键、局部对调、多键、叠键漏打与词尾漏 `g`）。
  - `zg_typo_lead`（`never` / `careful` / `standard` / `eager`，对应不抢第一 / 保守 / 标准 / 积极的词频倍率门槛）。
  - 在 `Syllabifier` 中加入受控的多键删字（不删末尾新声母、不覆盖合法音节、`dianhuaa` 等句尾元音及邻键多按仅出整词不参与组句）、`MarkStrayInitials` 散落声母识别（保护全拼+简拼混打如 `nihaobzd`）、双拼仅纠拼不通的邻键；在 `ScriptTranslation` 中加入单音节保护、词频倍率门槛与 `\x02<consumed>` 纠错消费键数注释后缀。
