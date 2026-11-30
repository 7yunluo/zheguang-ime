// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef ZHEGUANG_RIME_USER_DICT_ABI_H_
#define ZHEGUANG_RIME_USER_DICT_ABI_H_

#include <stddef.h>
#include <stdint.h>

#include <string>
#include <vector>

// 自声明 librime 1.17.0 的用户词典内部 ABI。
// 预编译产物只带 C API 头，这里按 src/rime/{component,registry}.h 与
// src/rime/dict/{vocabulary,user_dictionary}.h 抄一份最小声明，只够 JNI 壳
// 取到 user_dictionary 组件并调用 UserDictionary::UpdateEntry；符号由
// librime.a 定义，本文件不定义任何东西。
namespace rime {

class ComponentBase {
 public:
  ComponentBase() = default;
  virtual ~ComponentBase() = default;
};

// 对应 component.h 的 Class<T, Arg>
template <class T, class Arg>
struct Class {
  class Component : virtual public ComponentBase {
   public:
    virtual T* Create(Arg arg) = 0;
  };
};

class Registry {
 public:
  ComponentBase* Find(const std::string& name);
  static Registry& instance();
};

class Ticket;  // 仅作模板参数
class UserDictionary;

// 对应 vocabulary.h 的 Code / DictEntry
using Code = std::vector<int32_t>;

struct DictEntry {
  std::string text;
  std::string comment;
  std::string preedit;
  Code code;
  std::string custom_code;  // 用户词典键的音节码，末尾带一个空格
  double weight = 0.0;
  double quality_len = 0.0;
  int commit_count = 0;
  int remaining_code_length = 0;
  int matching_code_size = 0;
};

class UserDictionary : public Class<UserDictionary, const Ticket&> {
 public:
  virtual ~UserDictionary();

  bool Load();
  bool loaded() const;
  bool readonly() const;
  bool UpdateEntry(const DictEntry& entry, int commits);
  bool SetEntry(const DictEntry& entry, int commits, double dee);
  bool NewTransaction();
  bool CommitPendingTransaction();
};

class UserDictionaryComponent
    : public Class<UserDictionary, const Ticket&>::Component {
 public:
  UserDictionary* Create(const Ticket& ticket);
  UserDictionary* Create(const std::string& dict_name,
                         const std::string& db_class);
};

// 字段错位会把数据写进 rime 词典的别的字段，布局对不上就编不过
static_assert(sizeof(DictEntry) == 152,
              "DictEntry 布局与 librime 1.17.0 不一致");
static_assert(offsetof(DictEntry, custom_code) == 96,
              "DictEntry::custom_code 偏移与 librime 1.17.0 不一致");

}  // namespace rime

#endif  // ZHEGUANG_RIME_USER_DICT_ABI_H_
