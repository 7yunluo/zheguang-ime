// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 桌面端输入方案分类与共享表后缀：全拼 / 双拼 / 纯五笔 86 / 五笔 86 拼音混输。
#ifndef ZG_CORE_SCHEMA_KIND_H_
#define ZG_CORE_SCHEMA_KIND_H_

#include <string>

namespace zg {

enum class SchemaKind {
  FullPinyin,
  DoublePinyin,
  WubiPure,
  WubiPinyin,
};

inline SchemaKind schemaKindOf(const std::string &schemaId) {
  if (schemaId == "zheguang_wubi86") {
    return SchemaKind::WubiPure;
  }
  if (schemaId == "zheguang_wubi86_pinyin") {
    return SchemaKind::WubiPinyin;
  }
  if (schemaId == "zheguang_flypy" || schemaId == "zheguang_ziranma" ||
      schemaId == "zheguang_microsoft") {
    return SchemaKind::DoublePinyin;
  }
  return SchemaKind::FullPinyin;
}

inline bool isDoublePinyinSchema(const std::string &schemaId) {
  return schemaKindOf(schemaId) == SchemaKind::DoublePinyin;
}

inline bool isWubiSchema(const std::string &schemaId) {
  const SchemaKind kind = schemaKindOf(schemaId);
  return kind == SchemaKind::WubiPure || kind == SchemaKind::WubiPinyin;
}

inline bool isPureWubiSchema(const std::string &schemaId) {
  return schemaKindOf(schemaId) == SchemaKind::WubiPure;
}

inline bool isWubiPinyinSchema(const std::string &schemaId) {
  return schemaKindOf(schemaId) == SchemaKind::WubiPinyin;
}

inline bool isKnownDesktopSchema(const std::string &schemaId) {
  return schemaId == "zheguang_pinyin" || schemaId == "zheguang_flypy" ||
         schemaId == "zheguang_ziranma" || schemaId == "zheguang_microsoft" ||
         schemaId == "zheguang_wubi86" || schemaId == "zheguang_wubi86_pinyin";
}

inline std::string schemaTableSuffix(const std::string &schemaId) {
  if (schemaId == "zheguang_flypy") {
    return "flypy";
  }
  if (schemaId == "zheguang_ziranma") {
    return "ziranma";
  }
  if (schemaId == "zheguang_microsoft") {
    return "microsoft";
  }
  if (isWubiSchema(schemaId)) {
    return "wubi86";
  }
  return "pinyin";
}

}  // namespace zg

#endif  // ZG_CORE_SCHEMA_KIND_H_
