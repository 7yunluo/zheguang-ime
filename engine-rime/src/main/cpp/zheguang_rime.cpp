// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include <jni.h>

#include <rime_api.h>

#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <cerrno>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <mutex>
#include <string>
#include <vector>

#include "user_dict_abi.h"

// librime 静态库不会自动链接插件模块，显式引用一次把语法模型带进最终产物
void rime_require_module_grammar();
// 同上，联想（predict）插件
void rime_require_module_predict();

namespace {

RimeApi* g_api = nullptr;
std::mutex g_mutex;
// setup（含 glog 初始化）每进程只做一次；initialize/finalize 可在切换或删除大型语法模型时成对重来
bool g_setup_done = false;
bool g_initialized = false;
bool g_deploy_ok = false;
// 本进程是否至少成功部署过一次，重复初始化时用来判定「无事可做」算成功
bool g_ever_deployed = false;

// 超过该体积的 .gram 视作大型外置语法模型：跳过顺序预读，启用 MADV_RANDOM 与按需 PSS 裁剪
constexpr size_t kLargeGramMinBytes = 32ULL * 1024 * 1024;
#ifndef MADV_PAGEOUT
constexpr int kMadvPageout = 21;
#else
constexpr int kMadvPageout = MADV_PAGEOUT;
#endif

/** 扫描当前进程内存映射，对大型只读 .gram 施加 MADV_RANDOM，避免随机双数组访问触发 128–512KB 顺序预读放大。 */
int advise_large_gram_random() {
  std::ifstream maps("/proc/self/maps");
  if (!maps.is_open()) {
    return 0;
  }
  std::string line;
  int count = 0;
  while (std::getline(maps, line)) {
    if (line.find(".gram") == std::string::npos) {
      continue;
    }
    unsigned long start = 0;
    unsigned long end = 0;
    char perms[8] = {};
    if (std::sscanf(line.c_str(), "%lx-%lx %7s", &start, &end, perms) != 3) {
      continue;
    }
    if (perms[0] != 'r' || perms[1] == 'w' || end <= start) {
      continue;
    }
    const size_t len = static_cast<size_t>(end - start);
    if (len < kLargeGramMinBytes) {
      continue;
    }
    if (madvise(reinterpret_cast<void*>(start), len, MADV_RANDOM) == 0) {
      ++count;
    }
  }
  return count;
}

/**
 * 裁剪大型只读 .gram 的进程页表映射（MADV_DONTNEED），必要时一并提示内核回收页缓存（MADV_PAGEOUT）。
 *
 * min_rss_mb > 0 时先查 /proc/self/smaps，仅当该 .gram 当前 RSS 超过阈值才裁剪，避免正常短句打字时白白清页表。
 * 返回本次裁剪掉的估算 RSS（KB）。
 */
long trim_large_gram_memory(bool evict_cache, int min_rss_mb) {
  const long min_rss_kb = min_rss_mb > 0 ? static_cast<long>(min_rss_mb) * 1024L : 0L;
  long trimmed_kb = 0;
  auto apply_trim = [&](unsigned long start, unsigned long end, long rss_kb) {
    const size_t len = static_cast<size_t>(end - start);
    if (len < kLargeGramMinBytes) {
      return;
    }
    if (min_rss_kb > 0 && rss_kb < min_rss_kb) {
      return;
    }
    void* addr = reinterpret_cast<void*>(start);
    if (madvise(addr, len, MADV_DONTNEED) == 0) {
      trimmed_kb += rss_kb > 0 ? rss_kb : static_cast<long>(len / 1024);
    }
    if (evict_cache) {
      // MADV_PAGEOUT 在 Linux 5.4+ / Android 11+ 生效；旧内核返回 EINVAL 时安全忽略
      (void)madvise(addr, len, kMadvPageout);
    }
  };

  std::ifstream smaps("/proc/self/smaps");
  if (smaps.is_open()) {
    std::string line;
    bool in_gram = false;
    unsigned long start = 0;
    unsigned long end = 0;
    long rss_kb = 0;
    while (std::getline(smaps, line)) {
      const bool is_header = !line.empty() &&
          ((line[0] >= '0' && line[0] <= '9') || (line[0] >= 'a' && line[0] <= 'f'));
      if (is_header) {
        if (in_gram) {
          apply_trim(start, end, rss_kb);
        }
        in_gram = false;
        start = 0;
        end = 0;
        rss_kb = 0;
        if (line.find(".gram") != std::string::npos) {
          char perms[8] = {};
          if (std::sscanf(line.c_str(), "%lx-%lx %7s", &start, &end, perms) == 3 &&
              perms[0] == 'r' && perms[1] != 'w' && end > start) {
            in_gram = true;
          }
        }
      } else if (in_gram && line.rfind("Rss:", 0) == 0) {
        long val = 0;
        if (std::sscanf(line.c_str() + 4, "%ld", &val) == 1 && val > 0) {
          rss_kb = val;
        }
      }
    }
    if (in_gram) {
      apply_trim(start, end, rss_kb);
    }
    return trimmed_kb;
  }

  // smaps 不可读时退回 /proc/self/maps（只在无阈值强制裁剪时执行）
  if (min_rss_kb > 0) {
    return 0;
  }
  std::ifstream maps("/proc/self/maps");
  if (!maps.is_open()) {
    return 0;
  }
  std::string line;
  while (std::getline(maps, line)) {
    if (line.find(".gram") == std::string::npos) {
      continue;
    }
    unsigned long start = 0;
    unsigned long end = 0;
    char perms[8] = {};
    if (std::sscanf(line.c_str(), "%lx-%lx %7s", &start, &end, perms) == 3 &&
        perms[0] == 'r' && perms[1] != 'w' && end > start) {
      apply_trim(start, end, 0);
    }
  }
  return trimmed_kb;
}

void link_plugin_modules() {
  rime_require_module_grammar();
  rime_require_module_predict();
}

RimeApi* api() {
  if (g_api == nullptr) {
    g_api = rime_get_api();
  }
  return g_api;
}

std::string from_java(JNIEnv* env, jstring value) {
  if (value == nullptr) {
    return {};
  }
  const char* chars = env->GetStringUTFChars(value, nullptr);
  if (chars == nullptr) {
    return {};
  }
  std::string result(chars);
  env->ReleaseStringUTFChars(value, chars);
  return result;
}

/** 把一段 UTF-8 解码成 UTF-16 码元追加到 units。 */
void append_utf8(std::vector<jchar>& units, const char* utf8) {
  if (utf8 == nullptr) {
    return;
  }
  const auto* bytes = reinterpret_cast<const unsigned char*>(utf8);
  while (*bytes != 0) {
    unsigned int code = 0;
    int extra = 0;
    if (*bytes < 0x80) {
      code = *bytes;
    } else if ((*bytes & 0xe0) == 0xc0) {
      code = *bytes & 0x1f;
      extra = 1;
    } else if ((*bytes & 0xf0) == 0xe0) {
      code = *bytes & 0x0f;
      extra = 2;
    } else if ((*bytes & 0xf8) == 0xf0) {
      code = *bytes & 0x07;
      extra = 3;
    } else {
      ++bytes;
      continue;
    }
    ++bytes;
    for (int i = 0; i < extra && (*bytes & 0xc0) == 0x80; ++i) {
      code = (code << 6) | (*bytes & 0x3f);
      ++bytes;
    }
    if (code <= 0xffff) {
      units.push_back(static_cast<jchar>(code));
    } else {
      code -= 0x10000;
      units.push_back(static_cast<jchar>(0xd800 + (code >> 10)));
      units.push_back(static_cast<jchar>(0xdc00 + (code & 0x3ff)));
    }
  }
}

jstring to_java(JNIEnv* env, const char* utf8) {
  if (utf8 == nullptr) {
    return nullptr;
  }
  std::vector<jchar> units;
  units.reserve(std::strlen(utf8));
  append_utf8(units, utf8);
  return env->NewString(units.data(), static_cast<jsize>(units.size()));
}

void notification(void* /*context*/, RimeSessionId /*session_id*/,
                  const char* message_type, const char* message_value) {
  if (message_type != nullptr && std::strcmp(message_type, "deploy") == 0) {
    if (message_value != nullptr && std::strcmp(message_value, "success") == 0) {
      g_deploy_ok = true;
      g_ever_deployed = true;
    } else if (message_value != nullptr && std::strcmp(message_value, "failure") == 0) {
      g_deploy_ok = false;
    }
  }
}

/** 取字符串数组的一项，顺便清掉局部引用。 */
std::string array_item(JNIEnv* env, jobjectArray array, jsize index) {
  auto item = static_cast<jstring>(env->GetObjectArrayElement(array, index));
  const std::string value = from_java(env, item);
  if (item != nullptr) {
    env->DeleteLocalRef(item);
  }
  return value;
}

/** 用户词典键里的音节码必须以一个空格结尾（table_db / user_db 的键格式）。 */
void ensure_trailing_space(std::string* code) {
  if (!code->empty() && code->back() != ' ') {
    code->push_back(' ');
  }
}

/**
 * 打开（没有就创建）指定名字的 userdb 用户词典；返回 nullptr 表示这条通道不可用，
 * 调用方要回落到静态短语表。
 */
rime::UserDictionary* open_user_dict(const std::string& name, bool* readonly) {
  auto* base = rime::Registry::instance().Find("user_dictionary");
  if (base == nullptr) {
    return nullptr;
  }
  auto* component = dynamic_cast<rime::UserDictionaryComponent*>(base);
  if (component == nullptr) {
    return nullptr;
  }
  rime::UserDictionary* dict = component->Create(name, "userdb");
  if (dict == nullptr) {
    return nullptr;
  }
  if (!dict->Load() || !dict->loaded()) {
    delete dict;
    return nullptr;
  }
  if (readonly != nullptr) {
    *readonly = dict->readonly();
  }
  return dict;
}

/**
 * 往用户词典写一条（commits > 0 计数，< 0 记删除标记）。
 * 键是「码 + 一个空格 + \t + 词」，码要与静态短语表的写法一致才查得到。
 */
bool write_user_word(rime::UserDictionary* dict,
                     const std::string& code,
                     const std::string& word,
                     int commits) {
  if (dict == nullptr || code.empty() || word.empty()) {
    return false;
  }
  std::string key(code);
  ensure_trailing_space(&key);
  rime::DictEntry entry;
  entry.text = word;
  entry.custom_code = key;
  return dict->UpdateEntry(entry, commits);
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeSetup(
    JNIEnv* env, jobject /*thiz*/, jstring user_data_dir, jstring shared_data_dir) {
  std::lock_guard<std::mutex> lock(g_mutex);
  if (g_initialized) {
    return JNI_TRUE;
  }
  RimeApi* rime = api();
  if (rime == nullptr) {
    return JNI_FALSE;
  }
  const std::string user = from_java(env, user_data_dir);
  const std::string shared = from_java(env, shared_data_dir);
  // 日志目录，与 user 目录分开
  const size_t slash = user.find_last_of('/');
  const std::string logs = (slash == std::string::npos ? user : user.substr(0, slash)) + "/logs";
  ::mkdir(logs.c_str(), 0700);
  RIME_STRUCT(RimeTraits, traits);
  traits.shared_data_dir = shared.c_str();
  traits.user_data_dir = user.c_str();
  traits.distribution_name = "ZheGuang";
  traits.distribution_code_name = "zheguang";
  traits.distribution_version = "0.1.0";
  traits.app_name = "rime.zheguang";
  traits.log_dir = logs.c_str();
  if (!g_setup_done) {
    link_plugin_modules();
    rime->setup(&traits);
    g_setup_done = true;
  }
  rime->set_notification_handler(notification, nullptr);
  rime->initialize(&traits);
  g_initialized = true;
  return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeFinalize(
    JNIEnv* /*env*/, jobject /*thiz*/) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi* rime = api();
  if (rime == nullptr || !g_initialized) {
    return;
  }
  rime->finalize();
  g_initialized = false;
  g_deploy_ok = false;
  g_ever_deployed = false;
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeOptimizeGrammarMapping(
    JNIEnv* /*env*/, jobject /*thiz*/) {
  return static_cast<jint>(advise_large_gram_random());
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeTrimGrammarMemory(
    JNIEnv* /*env*/, jobject /*thiz*/, jboolean evict_cache, jint min_rss_mb) {
  return static_cast<jlong>(trim_large_gram_memory(evict_cache == JNI_TRUE, min_rss_mb));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeDeploy(
    JNIEnv* /*env*/, jobject /*thiz*/, jboolean full_check) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi* rime = api();
  if (rime == nullptr || !g_initialized) {
    return JNI_FALSE;
  }
  g_deploy_ok = false;
  const Bool started = rime->start_maintenance(full_check == JNI_TRUE ? True : False);
  if (!started && !rime->is_maintenance_mode()) {
    // 已经部署过、这次没有要更新的东西时 start_maintenance 直接返回 false
    return g_ever_deployed ? JNI_TRUE : JNI_FALSE;
  }
  rime->join_maintenance_thread();
  return g_deploy_ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeCreateSession(
    JNIEnv* /*env*/, jobject /*thiz*/) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi* rime = api();
  if (rime == nullptr || !g_initialized) {
    return 0;
  }
  return static_cast<jlong>(rime->create_session());
}

extern "C" JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeDestroySession(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong session_id) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi* rime = api();
  if (rime != nullptr && session_id != 0) {
    rime->destroy_session(static_cast<RimeSessionId>(session_id));
  }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeSelectSchema(
    JNIEnv* env, jobject /*thiz*/, jlong session_id, jstring schema_id) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi* rime = api();
  if (rime == nullptr || session_id == 0) {
    return JNI_FALSE;
  }
  const std::string id = from_java(env, schema_id);
  return rime->select_schema(static_cast<RimeSessionId>(session_id), id.c_str())
             ? JNI_TRUE
             : JNI_FALSE;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeSchemaList(
    JNIEnv* env, jobject /*thiz*/) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi* rime = api();
  if (rime == nullptr || !g_initialized) {
    return nullptr;
  }
  RimeSchemaList list{};
  if (!rime->get_schema_list(&list)) {
    return nullptr;
  }
  jobjectArray result = env->NewObjectArray(static_cast<jsize>(list.size),
                                            env->FindClass("java/lang/String"), nullptr);
  for (size_t i = 0; i < list.size; ++i) {
    const std::string item =
        std::string(list.list[i].schema_id == nullptr ? "" : list.list[i].schema_id) + "\t" +
        (list.list[i].name == nullptr ? "" : list.list[i].name);
    env->SetObjectArrayElement(result, static_cast<jsize>(i), to_java(env, item.c_str()));
  }
  rime->free_schema_list(&list);
  return result;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeProcessKey(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong session_id, jint keycode, jint mask) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi* rime = api();
  if (rime == nullptr || session_id == 0) {
    return JNI_FALSE;
  }
  return rime->process_key(static_cast<RimeSessionId>(session_id), keycode, mask)
             ? JNI_TRUE
             : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeProcessKeys(
    JNIEnv* env, jobject /*thiz*/, jlong session_id, jintArray keys, jint mask) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi* rime = api();
  if (rime == nullptr || session_id == 0 || keys == nullptr) {
    return JNI_FALSE;
  }
  const jsize count = env->GetArrayLength(keys);
  if (count <= 0) {
    return JNI_TRUE;
  }
  std::vector<jint> buffer(static_cast<size_t>(count));
  env->GetIntArrayRegion(keys, 0, count, buffer.data());
  jboolean all_handled = JNI_TRUE;
  for (jsize i = 0; i < count; ++i) {
    const Bool handled = rime->process_key(
        static_cast<RimeSessionId>(session_id), buffer[static_cast<size_t>(i)], mask);
    if (!handled) {
      all_handled = JNI_FALSE;
    }
  }
  return all_handled;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeGetContext(
    JNIEnv* env, jobject /*thiz*/, jlong session_id, jint limit) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi* rime = api();
  if (rime == nullptr || session_id == 0) {
    return nullptr;
  }
  RIME_STRUCT(RimeContext, context);
  if (!rime->get_context(static_cast<RimeSessionId>(session_id), &context)) {
    return nullptr;
  }
  // menu.candidates 只填充当前页，按页大小与总数取较小值，避免越界读取。
  const int total_count = context.menu.num_candidates;
  const int page_size = context.menu.page_size > 0 ? context.menu.page_size : total_count;
  int candidate_count = total_count < page_size ? total_count : page_size;
  // limit <= 0 表示全量，正数表示只要前几条
  if (limit > 0 && limit < candidate_count) {
    candidate_count = limit;
  }
  jobjectArray result = env->NewObjectArray(candidate_count,
                                            env->FindClass("java/lang/String"), nullptr);
  if (result == nullptr) {
    rime->free_context(&context);
    return nullptr;
  }
  std::vector<jchar> units;
  units.reserve(256);
  for (int i = 0; i < candidate_count; ++i) {
    const char* text = context.menu.candidates[i].text;
    const char* comment = context.menu.candidates[i].comment;
    units.clear();
    append_utf8(units, text);
    // 候选文本与注释（拼写提示）用 \x01 分隔，供上层取回该候选消耗的编码
    units.push_back(static_cast<jchar>(0x01));
    append_utf8(units, comment);
    env->SetObjectArrayElement(result, i,
                               env->NewString(units.data(), static_cast<jsize>(units.size())));
  }
  rime->free_context(&context);
  return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeGetCommit(
    JNIEnv* env, jobject /*thiz*/, jlong session_id) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi* rime = api();
  if (rime == nullptr || session_id == 0) {
    return nullptr;
  }
  RIME_STRUCT(RimeCommit, commit);
  if (!rime->get_commit(static_cast<RimeSessionId>(session_id), &commit)) {
    return nullptr;
  }
  jstring result = to_java(env, commit.text);
  rime->free_commit(&commit);
  return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeGetInput(
    JNIEnv* env, jobject /*thiz*/, jlong session_id) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi* rime = api();
  if (rime == nullptr || session_id == 0 || rime->get_input == nullptr) {
    return nullptr;
  }
  const char* input = rime->get_input(static_cast<RimeSessionId>(session_id));
  return input == nullptr ? nullptr : to_java(env, input);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeSetOption(
    JNIEnv* env, jobject /*thiz*/, jlong session_id, jstring name, jboolean value) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi* rime = api();
  if (rime == nullptr || session_id == 0) {
    return;
  }
  const std::string option = from_java(env, name);
  rime->set_option(static_cast<RimeSessionId>(session_id), option.c_str(),
                   value == JNI_TRUE ? True : False);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeSetProperty(
    JNIEnv* env, jobject /*thiz*/, jlong session_id, jstring name, jstring value) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi* rime = api();
  if (rime == nullptr || session_id == 0 || rime->set_property == nullptr) {
    return;
  }
  const std::string prop = from_java(env, name);
  const std::string val = from_java(env, value);
  rime->set_property(static_cast<RimeSessionId>(session_id), prop.c_str(), val.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeSelectCandidate(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong session_id, jint index) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi* rime = api();
  if (rime == nullptr || session_id == 0) {
    return JNI_FALSE;
  }
  return rime->select_candidate(static_cast<RimeSessionId>(session_id),
                                static_cast<size_t>(index))
             ? JNI_TRUE
             : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeDeleteCandidate(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong session_id, jint index) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi* rime = api();
  if (rime == nullptr || session_id == 0 || rime->delete_candidate == nullptr) {
    return JNI_FALSE;
  }
  return rime->delete_candidate(static_cast<RimeSessionId>(session_id),
                                static_cast<size_t>(index))
             ? JNI_TRUE
             : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeCommitComposition(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong session_id) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi* rime = api();
  if (rime == nullptr || session_id == 0) {
    return JNI_FALSE;
  }
  return rime->commit_composition(static_cast<RimeSessionId>(session_id)) ? JNI_TRUE
                                                                         : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeClearComposition(
    JNIEnv* /*env*/, jobject /*thiz*/, jlong session_id) {
  std::lock_guard<std::mutex> lock(g_mutex);
  RimeApi* rime = api();
  if (rime != nullptr && session_id != 0) {
    rime->clear_composition(static_cast<RimeSessionId>(session_id));
  }
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativePrefetchFile(
    JNIEnv* env, jobject /*thiz*/, jstring path) {
  const std::string file = from_java(env, path);
  if (file.empty()) {
    return -1;
  }
  const int fd = open(file.c_str(), O_RDONLY);
  if (fd < 0) {
    return -1;
  }
  struct stat info {};
  if (fstat(fd, &info) != 0) {
    close(fd);
    return -1;
  }
  if (info.st_size <= 0) {
    close(fd);
    return 0;
  }
  constexpr size_t kChunkBytes = 64 * 1024;
  constexpr size_t kMaxPrefetchBytes = 32 * 1024 * 1024;
  // 超过 32MB 的大文件（如外置大型语法模型）跳过顺序预读，交给 mmap + MADV_RANDOM 按需缺页
  if (static_cast<size_t>(info.st_size) > kMaxPrefetchBytes) {
    close(fd);
    return 0;
  }
  // 先给内核顺序预读提示，再在后台线程真实顺序读入页缓存：
  // Android 上不少内核/F2FS 会把 posix_fadvise(WILLNEED) 截断到 read_ahead_kb（128~512KB），
  // 待机页缓存被回收后如果不真正触页，第一键仍会在主线程触发大量同步缺页卡顿。
  posix_fadvise(fd, 0, 0, POSIX_FADV_SEQUENTIAL);
  posix_fadvise(fd, 0, 0, POSIX_FADV_WILLNEED);
  std::vector<char> buffer(kChunkBytes);
  size_t total_read = 0;
  while (total_read < kMaxPrefetchBytes) {
    const size_t remaining = kMaxPrefetchBytes - total_read;
    const size_t want = remaining < kChunkBytes ? remaining : kChunkBytes;
    const ssize_t n = read(fd, buffer.data(), want);
    if (n > 0) {
      total_read += static_cast<size_t>(n);
      continue;
    }
    if (n < 0 && errno == EINTR) {
      continue;
    }
    break;
  }
  close(fd);
  return static_cast<jlong>(total_read / 1024);
}

// 用户词典（userdb）通道：打开/创建词典。返回 1 可用、0 只读、-1 通道不可用、-2 参数错。
extern "C" JNIEXPORT jint JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativePrepareUserWords(
    JNIEnv* env, jobject /*thiz*/, jstring dict_name) {
  std::lock_guard<std::mutex> lock(g_mutex);
  if (!g_initialized) {
    return -1;
  }
  const std::string name = from_java(env, dict_name);
  if (name.empty()) {
    return -2;
  }
  bool readonly = false;
  rime::UserDictionary* dict = open_user_dict(name, &readonly);
  if (dict == nullptr) {
    return -1;
  }
  delete dict;
  return readonly ? 0 : 1;
}

// 批量写入用户词典：codes 与 words 等长，commits 为正表示计数增量、为负表示删除。
// 返回写入条数，-1 通道不可用，-2 参数错。
extern "C" JNIEXPORT jint JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeUpdateUserWords(
    JNIEnv* env, jobject /*thiz*/, jstring dict_name, jobjectArray codes,
    jobjectArray words, jintArray commits) {
  std::lock_guard<std::mutex> lock(g_mutex);
  if (!g_initialized || codes == nullptr || words == nullptr || commits == nullptr) {
    return -2;
  }
  const std::string name = from_java(env, dict_name);
  if (name.empty()) {
    return -2;
  }
  const jsize count = env->GetArrayLength(codes);
  if (count != env->GetArrayLength(words) || count != env->GetArrayLength(commits)) {
    return -2;
  }
  if (count <= 0) {
    return 0;
  }
  std::vector<jint> counts(static_cast<size_t>(count));
  env->GetIntArrayRegion(commits, 0, count, counts.data());
  rime::UserDictionary* dict = open_user_dict(name, nullptr);
  if (dict == nullptr) {
    return -1;
  }
  // 整批一个事务；UpdateEntry 只是往 WriteBatch 里塞，真正的写盘失败要到提交时才暴露
  dict->NewTransaction();
  int written = 0;
  for (jsize i = 0; i < count; ++i) {
    const std::string code = array_item(env, codes, i);
    const std::string word = array_item(env, words, i);
    if (write_user_word(dict, code, word, counts[static_cast<size_t>(i)])) {
      ++written;
    }
  }
  const bool committed = dict->CommitPendingTransaction();
  delete dict;
  return committed ? written : -1;
}

// 批量直接定权写入用户词典：不逐条推进 tick，适合全量/大批量同步而不会把前面的词衰减归零。
extern "C" JNIEXPORT jint JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeSeedUserWords(
    JNIEnv* env, jobject /*thiz*/, jstring dict_name, jobjectArray codes,
    jobjectArray words, jintArray commits, jdoubleArray dees) {
  std::lock_guard<std::mutex> lock(g_mutex);
  if (!g_initialized || codes == nullptr || words == nullptr ||
      commits == nullptr || dees == nullptr) {
    return -2;
  }
  const std::string name = from_java(env, dict_name);
  if (name.empty()) {
    return -2;
  }
  const jsize count = env->GetArrayLength(codes);
  if (count != env->GetArrayLength(words) ||
      count != env->GetArrayLength(commits) ||
      count != env->GetArrayLength(dees)) {
    return -2;
  }
  if (count <= 0) {
    return 0;
  }
  std::vector<jint> counts(static_cast<size_t>(count));
  std::vector<jdouble> weights(static_cast<size_t>(count));
  env->GetIntArrayRegion(commits, 0, count, counts.data());
  env->GetDoubleArrayRegion(dees, 0, count, weights.data());
  rime::UserDictionary* dict = open_user_dict(name, nullptr);
  if (dict == nullptr) {
    return -1;
  }
  dict->NewTransaction();
  int written = 0;
  for (jsize i = 0; i < count; ++i) {
    const std::string code = array_item(env, codes, i);
    const std::string word = array_item(env, words, i);
    if (code.empty() || word.empty()) {
      continue;
    }
    std::string key(code);
    ensure_trailing_space(&key);
    rime::DictEntry entry;
    entry.text = word;
    entry.custom_code = key;
    const size_t idx = static_cast<size_t>(i);
    if (dict->SetEntry(entry, counts[idx], weights[idx])) {
      ++written;
    }
  }
  const bool committed = dict->CommitPendingTransaction();
  delete dict;
  return committed ? written : -1;
}

// 删一条用户词：写 -1 删除标记。返回 1 成功、0 失败、-1 通道不可用、-2 参数错。
extern "C" JNIEXPORT jint JNICALL
Java_dev_yunluo_zheguang_rimengine_RimeNative_nativeDeleteUserWord(
    JNIEnv* env, jobject /*thiz*/, jstring dict_name, jstring code, jstring word) {
  std::lock_guard<std::mutex> lock(g_mutex);
  if (!g_initialized) {
    return -1;
  }
  const std::string name = from_java(env, dict_name);
  const std::string key = from_java(env, code);
  const std::string text = from_java(env, word);
  if (name.empty() || key.empty() || text.empty()) {
    return -2;
  }
  rime::UserDictionary* dict = open_user_dict(name, nullptr);
  if (dict == nullptr) {
    return -1;
  }
  dict->NewTransaction();
  const bool removed = write_user_word(dict, key, text, -1);
  const bool committed = dict->CommitPendingTransaction();
  delete dict;
  // 提交失败等于没删成，别让上层以为词已经没了
  if (!committed) {
    return 0;
  }
  return removed ? 1 : 0;
}

