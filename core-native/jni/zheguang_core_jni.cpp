// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// ZheGuang 共享 C++20 核心的 JNI 桥接层（同时支持 Android NDK 与宿主 JVM 单测）。
#include <jni.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <memory>
#include <set>
#include <string>
#include <string_view>
#include <unordered_map>
#include <unordered_set>
#include <vector>

#include "core/app_scene.h"
#include "core/backspace_demote.h"
#include "core/candidate_gate.h"
#include "core/contextual_regret.h"
#include "core/han_variant.h"
#include "core/shape.h"
#include "core/wordset.h"

namespace {

// JNI 默认的 GetStringUTFChars 使用 Modified UTF-8（把代理对编成 6 字节 CESU-8），
// 会破坏表情与扩展区汉字的 4 字节 UTF-8 码点，因此这里按 UTF-16 <-> 标准 UTF-8 无损转换。
std::string fromJString(JNIEnv *env, jstring str) {
  if (str == nullptr) return {};
  const jsize len = env->GetStringLength(str);
  if (len <= 0) return {};
  const jchar *chars = env->GetStringChars(str, nullptr);
  if (chars == nullptr) return {};
  std::string out;
  out.reserve(static_cast<size_t>(len) * 3);
  for (jsize i = 0; i < len; ++i) {
    uint32_t cp = static_cast<uint32_t>(chars[i]);
    if (cp >= 0xD800u && cp <= 0xDBFFu && i + 1 < len) {
      const uint32_t low = static_cast<uint32_t>(chars[i + 1]);
      if (low >= 0xDC00u && low <= 0xDFFFu) {
        cp = 0x10000u + (((cp - 0xD800u) << 10) | (low - 0xDC00u));
        ++i;
      }
    }
    if (cp <= 0x7Fu) {
      out.push_back(static_cast<char>(cp));
    } else if (cp <= 0x7FFu) {
      out.push_back(static_cast<char>(0xC0u | (cp >> 6)));
      out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    } else if (cp <= 0xFFFFu) {
      out.push_back(static_cast<char>(0xE0u | (cp >> 12)));
      out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
      out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    } else if (cp <= 0x10FFFFu) {
      out.push_back(static_cast<char>(0xF0u | (cp >> 18)));
      out.push_back(static_cast<char>(0x80u | ((cp >> 12) & 0x3Fu)));
      out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
      out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    } else {
      out.push_back('?');
    }
  }
  env->ReleaseStringChars(str, chars);
  return out;
}

jstring toJString(JNIEnv *env, std::string_view utf8) {
  if (utf8.empty()) {
    return env->NewStringUTF("");
  }
  std::vector<jchar> utf16;
  utf16.reserve(utf8.size());
  size_t i = 0;
  const size_t n = utf8.size();
  while (i < n) {
    const uint8_t b0 = static_cast<uint8_t>(utf8[i]);
    uint32_t cp = 0;
    if ((b0 & 0x80u) == 0) {
      cp = b0;
      i += 1;
    } else if ((b0 & 0xE0u) == 0xC0u && i + 1 < n) {
      cp = ((b0 & 0x1Fu) << 6) | (static_cast<uint8_t>(utf8[i + 1]) & 0x3Fu);
      i += 2;
    } else if ((b0 & 0xF0u) == 0xE0u && i + 2 < n) {
      cp = ((b0 & 0x0Fu) << 12) |
           ((static_cast<uint8_t>(utf8[i + 1]) & 0x3Fu) << 6) |
           (static_cast<uint8_t>(utf8[i + 2]) & 0x3Fu);
      i += 3;
    } else if ((b0 & 0xF8u) == 0xF0u && i + 3 < n) {
      cp = ((b0 & 0x07u) << 18) |
           ((static_cast<uint8_t>(utf8[i + 1]) & 0x3Fu) << 12) |
           ((static_cast<uint8_t>(utf8[i + 2]) & 0x3Fu) << 6) |
           (static_cast<uint8_t>(utf8[i + 3]) & 0x3Fu);
      i += 4;
    } else {
      cp = 0xFFFDu;
      i += 1;
    }
    if (cp <= 0xFFFFu) {
      utf16.push_back(static_cast<jchar>(cp));
    } else {
      const uint32_t v = cp - 0x10000u;
      utf16.push_back(static_cast<jchar>(0xD800u + (v >> 10)));
      utf16.push_back(static_cast<jchar>(0xDC00u + (v & 0x3FFu)));
    }
  }
  return env->NewString(utf16.data(), static_cast<jsize>(utf16.size()));
}

std::vector<std::string> fromJStringArray(JNIEnv *env, jobjectArray arr) {
  std::vector<std::string> out;
  if (arr == nullptr) return out;
  const jsize len = env->GetArrayLength(arr);
  out.reserve(static_cast<size_t>(len));
  for (jsize i = 0; i < len; ++i) {
    auto elem = static_cast<jstring>(env->GetObjectArrayElement(arr, i));
    out.push_back(fromJString(env, elem));
    if (elem != nullptr) env->DeleteLocalRef(elem);
  }
  return out;
}

jobjectArray toJStringArray(JNIEnv *env, const std::vector<std::string> &items) {
  jclass strCls = env->FindClass("java/lang/String");
  if (strCls == nullptr) return nullptr;
  jobjectArray out =
      env->NewObjectArray(static_cast<jsize>(items.size()), strCls, nullptr);
  if (out == nullptr) {
    env->DeleteLocalRef(strCls);
    return nullptr;
  }
  for (size_t i = 0; i < items.size(); ++i) {
    jstring js = toJString(env, items[i]);
    env->SetObjectArrayElement(out, static_cast<jsize>(i), js);
    env->DeleteLocalRef(js);
  }
  env->DeleteLocalRef(strCls);
  return out;
}

std::vector<bool> fromJBooleanArray(JNIEnv *env, jbooleanArray arr) {
  std::vector<bool> out;
  if (arr == nullptr) return out;
  const jsize len = env->GetArrayLength(arr);
  jboolean *elems = env->GetBooleanArrayElements(arr, nullptr);
  if (elems == nullptr) return out;
  out.reserve(static_cast<size_t>(len));
  for (jsize i = 0; i < len; ++i) {
    out.push_back(elems[i] != JNI_FALSE);
  }
  env->ReleaseBooleanArrayElements(arr, elems, JNI_ABORT);
  return out;
}

std::vector<int32_t> fromJIntArray(JNIEnv *env, jintArray arr) {
  std::vector<int32_t> out;
  if (arr == nullptr) return out;
  const jsize len = env->GetArrayLength(arr);
  jint *elems = env->GetIntArrayElements(arr, nullptr);
  if (elems == nullptr) return out;
  out.assign(elems, elems + len);
  env->ReleaseIntArrayElements(arr, elems, JNI_ABORT);
  return out;
}

std::vector<int64_t> fromJLongArray(JNIEnv *env, jlongArray arr) {
  std::vector<int64_t> out;
  if (arr == nullptr) return out;
  const jsize len = env->GetArrayLength(arr);
  jlong *elems = env->GetLongArrayElements(arr, nullptr);
  if (elems == nullptr) return out;
  out.assign(elems, elems + len);
  env->ReleaseLongArrayElements(arr, elems, JNI_ABORT);
  return out;
}

std::vector<float> fromJFloatArray(JNIEnv *env, jfloatArray arr) {
  std::vector<float> out;
  if (arr == nullptr) return out;
  const jsize len = env->GetArrayLength(arr);
  jfloat *elems = env->GetFloatArrayElements(arr, nullptr);
  if (elems == nullptr) return out;
  out.assign(elems, elems + len);
  env->ReleaseFloatArrayElements(arr, elems, JNI_ABORT);
  return out;
}

std::vector<double> fromJDoubleArray(JNIEnv *env, jdoubleArray arr) {
  std::vector<double> out;
  if (arr == nullptr) return out;
  const jsize len = env->GetArrayLength(arr);
  jdouble *elems = env->GetDoubleArrayElements(arr, nullptr);
  if (elems == nullptr) return out;
  out.assign(elems, elems + len);
  env->ReleaseDoubleArrayElements(arr, elems, JNI_ABORT);
  return out;
}

zg::GateInputKind toGateInputKind(jint ordinal) {
  switch (ordinal) {
    case 0:
      return zg::GateInputKind::FullPinyin;
    case 1:
      return zg::GateInputKind::DoublePinyin;
    case 2:
      return zg::GateInputKind::NineKey;
    default:
      return zg::GateInputKind::Other;
  }
}

zg::CandidateSource toCandidateSource(jint ordinal) {
  switch (ordinal) {
    case 0:
      return zg::CandidateSource::RimeDictionary;
    case 1:
      return zg::CandidateSource::RimeLattice;
    case 2:
      return zg::CandidateSource::RimeCorrected;
    case 3:
      return zg::CandidateSource::UserPinned;
    case 4:
      return zg::CandidateSource::UserLearned;
    case 5:
      return zg::CandidateSource::QuickPhrase;
    case 6:
      return zg::CandidateSource::AssociationCompletion;
    case 7:
      return zg::CandidateSource::PredictionPersonal;
    case 8:
      return zg::CandidateSource::MacBert;
    case 9:
      return zg::CandidateSource::KeyboardLattice;
    case 10:
      return zg::CandidateSource::HomophoneLexicon;
    default:
      return zg::CandidateSource::RimeLattice;
  }
}

jint fromCandidateSource(zg::CandidateSource source) {
  switch (source) {
    case zg::CandidateSource::RimeDictionary:
      return 0;
    case zg::CandidateSource::RimeLattice:
      return 1;
    case zg::CandidateSource::RimeCorrected:
      return 2;
    case zg::CandidateSource::UserPinned:
      return 3;
    case zg::CandidateSource::UserLearned:
      return 4;
    case zg::CandidateSource::QuickPhrase:
      return 5;
    case zg::CandidateSource::AssociationCompletion:
      return 6;
    case zg::CandidateSource::PredictionPersonal:
      return 7;
    case zg::CandidateSource::MacBert:
      return 8;
    case zg::CandidateSource::KeyboardLattice:
      return 9;
    case zg::CandidateSource::HomophoneLexicon:
      return 10;
  }
  return 1;
}

zg::RerankMode toRerankMode(jint ordinal) {
  switch (ordinal) {
    case 0:
      return zg::RerankMode::BaselineRime;
    case 1:
      return zg::RerankMode::CurrentMsime;
    case 2:
      return zg::RerankMode::CoordinatedV1;
    case 3:
      return zg::RerankMode::CoordinatedV2;
    case 4:
      return zg::RerankMode::MsimeOff;
    default:
      return zg::RerankMode::CoordinatedV2;
  }
}

zg::CandidateEvidenceList buildEvidenceList(
    JNIEnv *env,
    jobjectArray textsArr,
    jobjectArray spellingsArr,
    jintArray origIndicesArr,
    jintArray sourceOrdinalsArr,
    jintArray flagsArr,
    jlongArray dictWeightsArr,
    jintArray learnedCountsArr,
    jfloatArray editCostsArr,
    jlongArray readingWeightsArr,
    jlongArray maxWordWeightsArr) {
  const auto texts = fromJStringArray(env, textsArr);
  const auto spellings = fromJStringArray(env, spellingsArr);
  const auto origIndices = fromJIntArray(env, origIndicesArr);
  const auto sources = fromJIntArray(env, sourceOrdinalsArr);
  const auto flags = fromJIntArray(env, flagsArr);
  const auto dictWeights = fromJLongArray(env, dictWeightsArr);
  const auto learnedCounts = fromJIntArray(env, learnedCountsArr);
  const auto editCosts = fromJFloatArray(env, editCostsArr);
  const auto readingWeights = fromJLongArray(env, readingWeightsArr);
  const auto maxWordWeights = fromJLongArray(env, maxWordWeightsArr);

  const size_t n = texts.size();
  zg::CandidateEvidenceList out;
  out.reserve(n);
  for (size_t i = 0; i < n; ++i) {
    zg::CandidateEvidence ev;
    ev.text = texts[i];
    if (i < spellings.size()) ev.spelling = spellings[i];
    ev.originalIndex =
        (i < origIndices.size()) ? origIndices[i] : static_cast<int>(i);
    if (i < sources.size()) ev.source = toCandidateSource(sources[i]);
    const int32_t f = (i < flags.size()) ? flags[i] : 0;
    ev.coversWholeInput = (f & (1 << 0)) != 0;
    ev.corrected = (f & (1 << 1)) != 0;
    ev.trustedDictionaryHit = (f & (1 << 2)) != 0;
    ev.userPinned = (f & (1 << 3)) != 0;
    ev.userLearned = (f & (1 << 4)) != 0;
    ev.completion = (f & (1 << 5)) != 0;
    ev.fuzzyMatched = (f & (1 << 6)) != 0;
    ev.ctxCompoundReadingMatch = (f & (1 << 7)) != 0;
    if (i < dictWeights.size() && dictWeights[i] > 0) {
      ev.dictionaryWeight = static_cast<uint64_t>(dictWeights[i]);
    }
    if (i < learnedCounts.size()) ev.userLearnedCount = learnedCounts[i];
    if (i < editCosts.size()) ev.editCost = editCosts[i];
    if (i < readingWeights.size() && readingWeights[i] > 0) {
      ev.readingWeight = static_cast<uint64_t>(readingWeights[i]);
    }
    if (i < maxWordWeights.size() && maxWordWeights[i] > 0) {
      ev.maxWordWeight = static_cast<uint64_t>(maxWordWeights[i]);
    }
    out.push_back(std::move(ev));
  }
  return out;
}

std::unordered_map<std::string, float> buildFloatMap(JNIEnv *env,
                                                     jobjectArray keysArr,
                                                     jfloatArray valsArr) {
  std::unordered_map<std::string, float> out;
  if (keysArr == nullptr || valsArr == nullptr) return out;
  const auto keys = fromJStringArray(env, keysArr);
  const auto vals = fromJFloatArray(env, valsArr);
  const size_t n = std::min(keys.size(), vals.size());
  out.reserve(n);
  for (size_t i = 0; i < n; ++i) {
    out[keys[i]] = vals[i];
  }
  return out;
}

std::unordered_set<std::string> buildUnorderedSet(JNIEnv *env,
                                                  jobjectArray arr) {
  std::unordered_set<std::string> out;
  if (arr == nullptr) return out;
  auto items = fromJStringArray(env, arr);
  out.reserve(items.size());
  for (auto &s : items) out.insert(std::move(s));
  return out;
}

std::set<std::string> buildOrderedSet(JNIEnv *env, jobjectArray arr) {
  std::set<std::string> out;
  if (arr == nullptr) return out;
  auto items = fromJStringArray(env, arr);
  for (auto &s : items) out.insert(std::move(s));
  return out;
}

}  // namespace

extern "C" {

// ---------- HanVariant 初始化 ----------

JNIEXPORT jboolean JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeInitHanVariant(
    JNIEnv *env, jclass, jbyteArray t2sBytes, jbyteArray s2tBytes) {
  const jsize t2sLen =
      (t2sBytes != nullptr) ? env->GetArrayLength(t2sBytes) : 0;
  const jsize s2tLen =
      (s2tBytes != nullptr) ? env->GetArrayLength(s2tBytes) : 0;
  if (t2sLen <= 0 && s2tLen <= 0) return JNI_FALSE;
  jbyte *t2sPtr =
      (t2sLen > 0) ? env->GetByteArrayElements(t2sBytes, nullptr) : nullptr;
  jbyte *s2tPtr =
      (s2tLen > 0) ? env->GetByteArrayElements(s2tBytes, nullptr) : nullptr;
  const std::string_view t2sView =
      (t2sPtr != nullptr && t2sLen > 0)
          ? std::string_view(reinterpret_cast<const char *>(t2sPtr),
                             static_cast<size_t>(t2sLen))
          : std::string_view{};
  const std::string_view s2tView =
      (s2tPtr != nullptr && s2tLen > 0)
          ? std::string_view(reinterpret_cast<const char *>(s2tPtr),
                             static_cast<size_t>(s2tLen))
          : std::string_view{};
  const bool ok = zg::HanVariant::instance().loadFromBuffers(t2sView, s2tView);
  if (t2sPtr != nullptr) {
    env->ReleaseByteArrayElements(t2sBytes, t2sPtr, JNI_ABORT);
  }
  if (s2tPtr != nullptr) {
    env->ReleaseByteArrayElements(s2tBytes, s2tPtr, JNI_ABORT);
  }
  return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeInitRegretCharReadings(
    JNIEnv *env, jclass, jbyteArray tsvBytes) {
  if (tsvBytes == nullptr) return JNI_FALSE;
  const jsize len = env->GetArrayLength(tsvBytes);
  if (len <= 0) return JNI_FALSE;
  jbyte *ptr = env->GetByteArrayElements(tsvBytes, nullptr);
  if (ptr == nullptr) return JNI_FALSE;
  const bool ok = zg::ContextualRegret::loadFallbackCharReadings(
      std::string_view(reinterpret_cast<const char *>(ptr),
                       static_cast<size_t>(len)));
  env->ReleaseByteArrayElements(tsvBytes, ptr, JNI_ABORT);
  return ok ? JNI_TRUE : JNI_FALSE;
}

// ---------- UserPriorityOrder / shape 数学函数 ----------

JNIEXPORT jboolean JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeCanClaimTopSlot(
    JNIEnv *, jclass, jint count, jlong recentAt, jdouble score,
    jboolean inSystemCandidates, jboolean incompletePrefix) {
  return zg::canClaimTopSlot(count, recentAt, score,
                             inSystemCandidates != JNI_FALSE,
                             incompletePrefix != JNI_FALSE)
             ? JNI_TRUE
             : JNI_FALSE;
}

JNIEXPORT jdouble JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeSystemPriorScore(
    JNIEnv *, jclass, jlong systemWeight, jint systemRank) {
  return zg::systemPriorScore(systemWeight, systemRank);
}

JNIEXPORT jboolean JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeCanDominateIncompletePrefixTopSlot(
    JNIEnv *, jclass, jlong candSystemWeight, jint candSystemRank,
    jint candCount, jlong topSystemWeight, jint topCount) {
  return zg::canDominateIncompletePrefixTopSlot(
             candSystemWeight, candSystemRank, candCount, topSystemWeight,
             topCount)
             ? JNI_TRUE
             : JNI_FALSE;
}

JNIEXPORT jdouble JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeCombinedPersonalUtility(
    JNIEnv *, jclass, jlong systemWeight, jint systemRank, jint personalCount,
    jlong recentAt, jdouble personalScore, jboolean incompletePrefix) {
  return zg::combinedPersonalUtility(systemWeight, systemRank, personalCount,
                                     recentAt, personalScore,
                                     incompletePrefix != JNI_FALSE);
}

JNIEXPORT jdouble JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativePermanentLearnedBoost(
    JNIEnv *, jclass, jint count) {
  return zg::permanentLearnedBoost(count);
}

JNIEXPORT jdouble JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeWarmBonusScore(
    JNIEnv *, jclass, jlong lastUsedSec, jlong nowSec) {
  return zg::warmBonusScore(lastUsedSec, nowSec);
}

JNIEXPORT jdouble JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativePersonalPriorityScore(
    JNIEnv *, jclass, jint count, jlong lastUsedSec, jlong nowSec) {
  return zg::personalPriorityScore(count, lastUsedSec, nowSec);
}

// ---------- CandidateOrder (shape.cpp) ----------

JNIEXPORT jobjectArray JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativePromoteToSecondSlot(
    JNIEnv *env, jclass, jobjectArray candidatesArr,
    jobjectArray softPriorityArr) {
  const auto words = fromJStringArray(env, candidatesArr);
  const auto soft = fromJStringArray(env, softPriorityArr);
  zg::Candidates items;
  items.reserve(words.size());
  for (size_t i = 0; i < words.size(); ++i) {
    zg::Candidate c;
    c.text = words[i];
    c.index = static_cast<int>(i);
    items.push_back(std::move(c));
  }
  const auto res = zg::promoteToSecondSlot(std::move(items), soft);
  std::vector<std::string> out;
  out.reserve(res.size());
  for (const auto &c : res) out.push_back(c.text);
  return toJStringArray(env, out);
}

JNIEXPORT jobjectArray JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeRankWithLearnedBoost(
    JNIEnv *env, jclass, jobjectArray candidatesArr,
    jlongArray candidateWeightsArr, jobjectArray learnedWordsArr,
    jintArray learnedCountsArr, jlongArray learnedRecentAtsArr,
    jdoubleArray learnedScoresArr, jboolean incompletePrefix) {
  const auto words = fromJStringArray(env, candidatesArr);
  const auto learnedWords = fromJStringArray(env, learnedWordsArr);
  const auto learnedCounts = fromJIntArray(env, learnedCountsArr);
  const auto learnedRecentAts = fromJLongArray(env, learnedRecentAtsArr);
  const auto learnedScores = fromJDoubleArray(env, learnedScoresArr);

  zg::Candidates items;
  items.reserve(words.size());
  for (size_t i = 0; i < words.size(); ++i) {
    zg::Candidate c;
    c.text = words[i];
    c.index = static_cast<int>(i);
    items.push_back(std::move(c));
  }

  std::vector<zg::LearnedCandidate> learned;
  const size_t ln = learnedWords.size();
  learned.reserve(ln);
  for (size_t i = 0; i < ln; ++i) {
    zg::LearnedCandidate lc;
    lc.word = learnedWords[i];
    if (i < learnedCounts.size()) lc.count = learnedCounts[i];
    if (i < learnedRecentAts.size()) lc.recentAt = learnedRecentAts[i];
    if (i < learnedScores.size()) lc.score = learnedScores[i];
    lc.exactMatch = (incompletePrefix == JNI_FALSE);
    learned.push_back(std::move(lc));
  }

  zg::LearnedRankOptions opts;
  opts.incompletePrefix = (incompletePrefix != JNI_FALSE);
  std::unordered_map<std::string, int64_t> weightMap;
  if (candidateWeightsArr != nullptr) {
    const auto weights = fromJLongArray(env, candidateWeightsArr);
    weightMap.reserve(words.size());
    for (size_t i = 0; i < words.size() && i < weights.size(); ++i) {
      weightMap.emplace(words[i], weights[i]);
    }
    opts.systemWeightOf = [&weightMap](const std::string &w) -> int64_t {
      const auto it = weightMap.find(w);
      return (it != weightMap.end()) ? it->second : 0;
    };
  }

  const auto res = zg::rankWithLearnedBoost(std::move(items), learned, opts);
  std::vector<std::string> out;
  out.reserve(res.size());
  for (const auto &c : res) out.push_back(c.text);
  return toJStringArray(env, out);
}

// ---------- BackspaceDemote & BackspaceDemoteTracker ----------

JNIEXPORT jintArray JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeDemoteCandidates(
    JNIEnv *env, jclass, jobjectArray candidatesArr, jobjectArray demotedArr,
    jbooleanArray attachedFlagsArr, jstring pinnedSecondStr) {
  const auto words = fromJStringArray(env, candidatesArr);
  const auto demoted = fromJStringArray(env, demotedArr);
  const auto attachedFlags = fromJBooleanArray(env, attachedFlagsArr);
  const std::string pinnedSecond = fromJString(env, pinnedSecondStr);

  zg::Candidates items;
  items.reserve(words.size());
  for (size_t i = 0; i < words.size(); ++i) {
    zg::Candidate c;
    c.text = words[i];
    c.index = static_cast<int>(i);
    items.push_back(std::move(c));
  }
  bool applied = false;
  const auto reordered = zg::demoteCandidates(
      std::move(items), demoted, &applied, pinnedSecond, attachedFlags);
  if (!applied) return nullptr;
  jintArray out = env->NewIntArray(static_cast<jsize>(reordered.size()));
  if (out == nullptr) return nullptr;
  std::vector<jint> idxs;
  idxs.reserve(reordered.size());
  for (const auto &c : reordered) idxs.push_back(static_cast<jint>(c.index));
  env->SetIntArrayRegion(out, 0, static_cast<jsize>(idxs.size()), idxs.data());
  return out;
}

JNIEXPORT jlong JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeTrackerCreate(JNIEnv *, jclass) {
  return reinterpret_cast<jlong>(new zg::BackspaceDemoteTracker());
}

JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeTrackerDestroy(JNIEnv *, jclass,
                                                              jlong handle) {
  delete reinterpret_cast<zg::BackspaceDemoteTracker *>(handle);
}

JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeTrackerOnTopCommit(
    JNIEnv *env, jclass, jlong handle, jstring word, jstring trailing) {
  auto *t = reinterpret_cast<zg::BackspaceDemoteTracker *>(handle);
  if (t == nullptr) return;
  t->onTopCommit(fromJString(env, word), fromJString(env, trailing));
}

JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeTrackerOnCommitWithRollback(
    JNIEnv *env, jclass, jlong handle, jstring word, jstring code,
    jstring context, jboolean wasTopCandidate, jstring trailing, jlong nowMs) {
  auto *t = reinterpret_cast<zg::BackspaceDemoteTracker *>(handle);
  if (t == nullptr) return;
  t->onCommitWithRollback(fromJString(env, word), fromJString(env, code),
                          fromJString(env, context),
                          wasTopCandidate != JNI_FALSE,
                          fromJString(env, trailing), nowMs);
}

JNIEXPORT jobjectArray JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeTrackerConsumeReplaceEvent(
    JNIEnv *env, jclass, jlong handle, jstring chosenWord, jstring code,
    jstring context, jlong nowMs) {
  auto *t = reinterpret_cast<zg::BackspaceDemoteTracker *>(handle);
  if (t == nullptr) return nullptr;
  const auto ev = t->consumeReplaceEvent(fromJString(env, chosenWord),
                                         fromJString(env, code),
                                         fromJString(env, context), nowMs);
  if (!ev.has_value()) return nullptr;
  return toJStringArray(env, {ev->context, ev->code, ev->wrongWord, ev->rightWord});
}

JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeTrackerAppendTrailing(
    JNIEnv *env, jclass, jlong handle, jstring text) {
  auto *t = reinterpret_cast<zg::BackspaceDemoteTracker *>(handle);
  if (t == nullptr) return;
  t->appendTrailing(fromJString(env, text));
}

JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeTrackerOnNonTopCommit(
    JNIEnv *, jclass, jlong handle) {
  auto *t = reinterpret_cast<zg::BackspaceDemoteTracker *>(handle);
  if (t != nullptr) t->onNonTopCommit();
}

JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeTrackerOnComposingInput(
    JNIEnv *, jclass, jlong handle) {
  auto *t = reinterpret_cast<zg::BackspaceDemoteTracker *>(handle);
  if (t != nullptr) t->onComposingInput();
}

JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeTrackerClearPending(
    JNIEnv *, jclass, jlong handle) {
  auto *t = reinterpret_cast<zg::BackspaceDemoteTracker *>(handle);
  if (t != nullptr) t->clearPending();
}

JNIEXPORT jint JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeTrackerOnBackspaceDeleted(
    JNIEnv *env, jclass, jlong handle, jstring deletedText, jlong nowMs) {
  auto *t = reinterpret_cast<zg::BackspaceDemoteTracker *>(handle);
  if (t == nullptr) return 0;
  const auto res = t->onBackspaceDeletedEx(fromJString(env, deletedText), nowMs);
  return (res.matchedDemote ? 1 : 0) | (res.triggeredRollback ? 2 : 0);
}

JNIEXPORT jint JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeTrackerOnBackspaceChars(
    JNIEnv *, jclass, jlong handle, jint count, jlong nowMs) {
  auto *t = reinterpret_cast<zg::BackspaceDemoteTracker *>(handle);
  if (t == nullptr || count <= 0) return 0;
  const auto res =
      t->onBackspaceCharsEx(static_cast<size_t>(count), nowMs);
  return (res.matchedDemote ? 1 : 0) | (res.triggeredRollback ? 2 : 0);
}

JNIEXPORT jint JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeTrackerOnBackspaceWholeWord(
    JNIEnv *, jclass, jlong handle, jlong nowMs) {
  auto *t = reinterpret_cast<zg::BackspaceDemoteTracker *>(handle);
  if (t == nullptr) return 0;
  const auto res = t->onBackspaceWholeWordEx(nowMs);
  return (res.matchedDemote ? 1 : 0) | (res.triggeredRollback ? 2 : 0);
}

JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeTrackerSetApplied(
    JNIEnv *, jclass, jlong handle, jboolean applied) {
  auto *t = reinterpret_cast<zg::BackspaceDemoteTracker *>(handle);
  if (t != nullptr) t->setApplied(applied != JNI_FALSE);
}

JNIEXPORT jobjectArray JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeTrackerActiveDemoted(
    JNIEnv *env, jclass, jlong handle) {
  auto *t = reinterpret_cast<zg::BackspaceDemoteTracker *>(handle);
  if (t == nullptr) return toJStringArray(env, {});
  return toJStringArray(env, t->activeDemoted());
}

JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeTrackerReset(JNIEnv *, jclass,
                                                            jlong handle) {
  auto *t = reinterpret_cast<zg::BackspaceDemoteTracker *>(handle);
  if (t != nullptr) t->reset();
}

// ---------- ContextualRegret ----------

JNIEXPORT jlong JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeRegretCreate(JNIEnv *, jclass) {
  return reinterpret_cast<jlong>(new zg::ContextualRegret());
}

JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeRegretDestroy(JNIEnv *, jclass,
                                                             jlong handle) {
  delete reinterpret_cast<zg::ContextualRegret *>(handle);
}

JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeRegretParseFromText(
    JNIEnv *env, jclass, jlong handle, jstring text, jlong nowSec) {
  auto *r = reinterpret_cast<zg::ContextualRegret *>(handle);
  if (r == nullptr) return;
  r->parseFromText(fromJString(env, text), nowSec);
}

JNIEXPORT jstring JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeRegretToText(JNIEnv *env, jclass,
                                                            jlong handle,
                                                            jlong nowSec) {
  auto *r = reinterpret_cast<zg::ContextualRegret *>(handle);
  if (r == nullptr) return toJString(env, "");
  return toJString(env, r->toText(nowSec));
}

JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeRegretClear(JNIEnv *, jclass,
                                                           jlong handle) {
  auto *r = reinterpret_cast<zg::ContextualRegret *>(handle);
  if (r != nullptr) r->clear();
}

JNIEXPORT jint JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeRegretSize(JNIEnv *, jclass,
                                                          jlong handle) {
  auto *r = reinterpret_cast<zg::ContextualRegret *>(handle);
  return r != nullptr ? static_cast<jint>(r->size()) : 0;
}

JNIEXPORT jboolean JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeRegretRemoveWord(
    JNIEnv *env, jclass, jlong handle, jstring word) {
  auto *r = reinterpret_cast<zg::ContextualRegret *>(handle);
  if (r == nullptr) return JNI_FALSE;
  return r->removeWord(fromJString(env, word)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeRegretRecordBackspaceReplace(
    JNIEnv *env, jclass, jlong handle, jstring context, jstring code,
    jstring wrongWord, jstring rightWord, jlong nowSec) {
  auto *r = reinterpret_cast<zg::ContextualRegret *>(handle);
  if (r == nullptr) return;
  r->recordBackspaceReplace(fromJString(env, context), fromJString(env, code),
                            fromJString(env, wrongWord),
                            fromJString(env, rightWord), nowSec);
}

JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeRegretRecordSkipTop1(
    JNIEnv *env, jclass, jlong handle, jstring context, jstring code,
    jstring skippedTop1, jstring chosenWord, jlong nowSec) {
  auto *r = reinterpret_cast<zg::ContextualRegret *>(handle);
  if (r == nullptr) return;
  r->recordSkipTop1(fromJString(env, context), fromJString(env, code),
                    fromJString(env, skippedTop1),
                    fromJString(env, chosenWord), nowSec);
}

JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeRegretRecordIntentionalPick(
    JNIEnv *env, jclass, jlong handle, jstring context, jstring code,
    jstring word, jlong nowSec) {
  auto *r = reinterpret_cast<zg::ContextualRegret *>(handle);
  if (r == nullptr) return;
  r->recordIntentionalPick(fromJString(env, context), fromJString(env, code),
                           fromJString(env, word), nowSec);
}

JNIEXPORT jfloat JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeRegretNetDelta(
    JNIEnv *env, jclass, jlong handle, jstring context, jstring code,
    jstring word, jlong nowSec) {
  auto *r = reinterpret_cast<zg::ContextualRegret *>(handle);
  if (r == nullptr) return 0.0f;
  return r->netDelta(fromJString(env, context), fromJString(env, code),
                     fromJString(env, word), nowSec);
}

JNIEXPORT jfloatArray JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeRegretBuildExtraBoosts(
    JNIEnv *env, jclass, jlong handle, jstring context, jstring code,
    jobjectArray candidatesArr, jlong nowSec) {
  auto *r = reinterpret_cast<zg::ContextualRegret *>(handle);
  const auto cands = fromJStringArray(env, candidatesArr);
  jfloatArray out = env->NewFloatArray(static_cast<jsize>(cands.size()));
  if (out == nullptr || r == nullptr || cands.empty()) return out;
  const auto boosts = r->buildExtraBoosts(fromJString(env, context),
                                          fromJString(env, code), cands, nowSec);
  std::vector<jfloat> vals(cands.size(), 0.0f);
  for (size_t i = 0; i < cands.size(); ++i) {
    const auto it = boosts.find(cands[i]);
    if (it != boosts.end()) vals[i] = it->second;
  }
  env->SetFloatArrayRegion(out, 0, static_cast<jsize>(vals.size()), vals.data());
  return out;
}

JNIEXPORT jobjectArray JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeRegretRerank(
    JNIEnv *env, jclass, jlong handle, jstring context, jstring code,
    jobjectArray candidatesArr, jlong nowSec, jbooleanArray eligibleFlagsArr,
    jobject swapCallbackObj) {
  auto *r = reinterpret_cast<zg::ContextualRegret *>(handle);
  const auto cands = fromJStringArray(env, candidatesArr);
  if (r == nullptr || cands.size() < 2) return toJStringArray(env, cands);

  std::unordered_map<std::string, bool> eligibleMap;
  std::function<bool(const std::string &)> eligibleFn;
  if (eligibleFlagsArr != nullptr) {
    const auto flags = fromJBooleanArray(env, eligibleFlagsArr);
    for (size_t i = 0; i < cands.size() && i < flags.size(); ++i) {
      eligibleMap.emplace(cands[i], flags[i]);
    }
    eligibleFn = [&eligibleMap](const std::string &w) -> bool {
      const auto it = eligibleMap.find(w);
      return it != eligibleMap.end() && it->second;
    };
  }

  std::function<bool(const std::string &, const std::string &, double)> swapFn;
  jmethodID swapMid = nullptr;
  if (swapCallbackObj != nullptr) {
    jclass cbCls =
        env->FindClass("dev/yunluo/zheguang/core/CoreNative$RegretSwapCallback");
    if (cbCls == nullptr) {
      env->ExceptionClear();
      cbCls = env->GetObjectClass(swapCallbackObj);
    }
    if (cbCls != nullptr) {
      swapMid = env->GetMethodID(cbCls, "canSwapTop1",
                                 "(Ljava/lang/String;Ljava/lang/String;D)Z");
      env->DeleteLocalRef(cbCls);
    }
    if (swapMid != nullptr) {
      swapFn = [env, swapCallbackObj, swapMid](const std::string &top,
                                               const std::string &challenger,
                                               double spread) -> bool {
        jstring jTop = toJString(env, top);
        jstring jChal = toJString(env, challenger);
        const jboolean ok =
            env->CallBooleanMethod(swapCallbackObj, swapMid, jTop, jChal,
                                   static_cast<jdouble>(spread));
        env->DeleteLocalRef(jTop);
        env->DeleteLocalRef(jChal);
        if (env->ExceptionCheck()) {
          env->ExceptionClear();
          return false;
        }
        return ok != JNI_FALSE;
      };
    }
  }

  const auto res = r->rerank(fromJString(env, context), fromJString(env, code),
                             cands, nowSec, eligibleFn, swapFn);
  return toJStringArray(env, res);
}

// ---------- AppWords ----------

JNIEXPORT jlong JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeAppWordsCreate(
    JNIEnv *, jclass, jboolean preserveRawAppId) {
  const auto policy = (preserveRawAppId != JNI_FALSE)
                          ? zg::AppIdPolicy::PreserveRaw
                          : zg::AppIdPolicy::NormalizeDesktop;
  return reinterpret_cast<jlong>(new zg::AppWords(policy));
}

JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeAppWordsDestroy(JNIEnv *, jclass,
                                                               jlong handle) {
  delete reinterpret_cast<zg::AppWords *>(handle);
}

JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeAppWordsParseFromText(
    JNIEnv *env, jclass, jlong handle, jstring text, jlong nowSec) {
  auto *aw = reinterpret_cast<zg::AppWords *>(handle);
  if (aw == nullptr) return;
  aw->parseFromText(fromJString(env, text), nowSec);
}

JNIEXPORT jstring JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeAppWordsToText(JNIEnv *env,
                                                              jclass,
                                                              jlong handle,
                                                              jlong nowSec) {
  auto *aw = reinterpret_cast<zg::AppWords *>(handle);
  if (aw == nullptr) return toJString(env, "");
  return toJString(env, aw->toText(nowSec));
}

JNIEXPORT void JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeAppWordsRecord(
    JNIEnv *env, jclass, jlong handle, jstring appId, jstring word,
    jstring code, jlong nowSec, jstring initialsCode) {
  auto *aw = reinterpret_cast<zg::AppWords *>(handle);
  if (aw == nullptr) return;
  aw->record(fromJString(env, appId), fromJString(env, word),
             fromJString(env, code), nowSec, fromJString(env, initialsCode));
}

JNIEXPORT jboolean JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeAppWordsDecrement(
    JNIEnv *env, jclass, jlong handle, jstring appId, jstring word,
    jdouble amount, jlong nowSec) {
  auto *aw = reinterpret_cast<zg::AppWords *>(handle);
  if (aw == nullptr) return JNI_FALSE;
  return aw->decrement(fromJString(env, appId), fromJString(env, word), amount,
                       nowSec)
             ? JNI_TRUE
             : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeAppWordsRemoveWord(
    JNIEnv *env, jclass, jlong handle, jstring word) {
  auto *aw = reinterpret_cast<zg::AppWords *>(handle);
  if (aw == nullptr) return JNI_FALSE;
  return aw->removeWord(fromJString(env, word)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jobjectArray JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeAppWordsTop(
    JNIEnv *env, jclass, jlong handle, jstring appId, jint limit, jint minCount,
    jlong nowSec) {
  auto *aw = reinterpret_cast<zg::AppWords *>(handle);
  if (aw == nullptr || limit <= 0) return toJStringArray(env, {});
  const auto items = aw->top(fromJString(env, appId),
                             static_cast<size_t>(limit), minCount, nowSec);
  return toJStringArray(env, items);
}

JNIEXPORT jobjectArray JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeAppWordsLookupByCode(
    JNIEnv *env, jclass, jlong handle, jstring appId, jstring code, jint limit,
    jdouble minCount, jdouble minLift, jlong nowSec, jdoubleArray outCounts,
    jdoubleArray outLifts, jfloatArray outBoosts) {
  auto *aw = reinterpret_cast<zg::AppWords *>(handle);
  if (aw == nullptr || limit <= 0) return toJStringArray(env, {});
  const auto hits = aw->lookupByCode(
      fromJString(env, appId), fromJString(env, code),
      static_cast<size_t>(limit), minCount, minLift, nowSec);
  std::vector<std::string> words;
  words.reserve(hits.size());
  std::vector<jdouble> counts;
  std::vector<jdouble> lifts;
  std::vector<jfloat> boosts;
  counts.reserve(hits.size());
  lifts.reserve(hits.size());
  boosts.reserve(hits.size());
  for (const auto &h : hits) {
    words.push_back(h.word);
    counts.push_back(h.effectiveCount);
    lifts.push_back(h.lift);
    boosts.push_back(h.boost);
  }
  const jsize n = static_cast<jsize>(hits.size());
  if (n > 0) {
    if (outCounts != nullptr) {
      const jsize cap = std::min(n, env->GetArrayLength(outCounts));
      if (cap > 0) env->SetDoubleArrayRegion(outCounts, 0, cap, counts.data());
    }
    if (outLifts != nullptr) {
      const jsize cap = std::min(n, env->GetArrayLength(outLifts));
      if (cap > 0) env->SetDoubleArrayRegion(outLifts, 0, cap, lifts.data());
    }
    if (outBoosts != nullptr) {
      const jsize cap = std::min(n, env->GetArrayLength(outBoosts));
      if (cap > 0) env->SetFloatArrayRegion(outBoosts, 0, cap, boosts.data());
    }
  }
  return toJStringArray(env, words);
}

JNIEXPORT jfloat JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeAppWordsBoostFor(
    JNIEnv *env, jclass, jlong handle, jstring appId, jstring word,
    jlong nowSec, jdouble minCount, jdouble minLift) {
  auto *aw = reinterpret_cast<zg::AppWords *>(handle);
  if (aw == nullptr) return 0.0f;
  return aw->boostFor(fromJString(env, appId), fromJString(env, word), nowSec,
                      minCount, minLift);
}

// ---------- CandidateGate & CandidateReranker ----------

JNIEXPORT jstring JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeNormalizeSpelling(
    JNIEnv *env, jclass, jstring spelling) {
  return toJString(env,
                   zg::normalizeCandidateSpelling(fromJString(env, spelling)));
}

JNIEXPORT jstring JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeCleanRawCode(
    JNIEnv *env, jclass, jstring rawInput, jint inputKindOrdinal,
    jstring schemaId) {
  return toJString(env, zg::cleanRawCodeForGateKind(
                            fromJString(env, rawInput),
                            toGateInputKind(inputKindOrdinal),
                            fromJString(env, schemaId)));
}

JNIEXPORT jboolean JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeCoversWholeInput(
    JNIEnv *env, jclass, jstring candidateText, jstring spelling,
    jstring rawInput, jint inputKindOrdinal, jstring schemaId,
    jboolean corrected, jint correctedConsumedKeys,
    jstring correctedSourceCode, jobjectArray fuzzyIdsArr,
    jboolean allowAbbreviation) {
  const auto fuzzy = buildOrderedSet(env, fuzzyIdsArr);
  const bool ok = zg::candidateCoversWholeInputEx(
      fromJString(env, candidateText), fromJString(env, spelling),
      fromJString(env, rawInput), toGateInputKind(inputKindOrdinal),
      fromJString(env, schemaId), corrected != JNI_FALSE,
      correctedConsumedKeys, fromJString(env, correctedSourceCode), fuzzy,
      allowAbbreviation != JNI_FALSE);
  return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeIsTrustedDictionaryHit(
    JNIEnv *env, jclass, jstring text, jboolean coversWholeInput,
    jboolean corrected, jboolean completion, jboolean dictExists,
    jlong dictWeight) {
  return zg::isTrustedDictionaryHit(
             fromJString(env, text), coversWholeInput != JNI_FALSE,
             corrected != JNI_FALSE, completion != JNI_FALSE,
             dictExists != JNI_FALSE,
             dictWeight > 0 ? static_cast<uint64_t>(dictWeight) : 0ull)
             ? JNI_TRUE
             : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeIsEligibleText(
    JNIEnv *env, jclass, jstring text, jobjectArray protectedWordsArr) {
  const auto prot = buildUnorderedSet(env, protectedWordsArr);
  return zg::isEligibleCandidateText(fromJString(env, text), prot) ? JNI_TRUE
                                                                   : JNI_FALSE;
}

JNIEXPORT jobject JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeEvaluateCandidateGate(
    JNIEnv *env, jclass,
    jobjectArray textsArr, jobjectArray spellingsArr, jintArray origIndicesArr,
    jintArray sourceOrdinalsArr, jintArray flagsArr, jlongArray dictWeightsArr,
    jintArray learnedCountsArr, jfloatArray editCostsArr,
    jlongArray readingWeightsArr, jlongArray maxWordWeightsArr,
    jstring contextStr, jstring expectedReadingStr,
    jobjectArray protectedWordsArr, jbooleanArray inVocabCandidateFlagsArr,
    jint maxPool, jboolean tieredMode, jstring rawInputStr,
    jint inputKindOrdinal, jstring schemaIdStr, jobjectArray fuzzyIdsArr,
    jboolean allowCrossReading, jboolean allowZeroContextNBest,
    jboolean allowLatticeOverTrusted, jboolean allowAbbreviation) {
  const auto evidences = buildEvidenceList(
      env, textsArr, spellingsArr, origIndicesArr, sourceOrdinalsArr, flagsArr,
      dictWeightsArr, learnedCountsArr, editCostsArr, readingWeightsArr,
      maxWordWeightsArr);
  zg::CandidateGateOptions opts;
  opts.protectedWords = buildUnorderedSet(env, protectedWordsArr);
  // 若 Kotlin 侧传入 inVocab 词表判定结果，按候选过滤不合规文本
  std::unordered_set<std::string> ineligibleByVocab;
  if (inVocabCandidateFlagsArr != nullptr) {
    const auto flags = fromJBooleanArray(env, inVocabCandidateFlagsArr);
    for (size_t i = 0; i < evidences.size() && i < flags.size(); ++i) {
      if (!flags[i]) {
        ineligibleByVocab.insert(evidences[i].text);
        if (zg::HanVariant::instance().loaded()) {
          ineligibleByVocab.insert(
              zg::HanVariant::instance().toSimplified(evidences[i].text));
        }
      }
    }
    if (!ineligibleByVocab.empty()) {
      for (const auto &bad : ineligibleByVocab) {
        opts.protectedWords.insert(bad);
      }
    }
  }
  opts.maxPool = static_cast<size_t>(std::max<jint>(2, maxPool));
  opts.tieredMode = (tieredMode != JNI_FALSE);
  opts.rawInput = fromJString(env, rawInputStr);
  opts.inputKind = toGateInputKind(inputKindOrdinal);
  opts.doublePinyinSchema = fromJString(env, schemaIdStr);
  opts.fuzzyIds = buildOrderedSet(env, fuzzyIdsArr);
  opts.allowCrossReading = (allowCrossReading != JNI_FALSE);
  opts.allowZeroContextNBest = (allowZeroContextNBest != JNI_FALSE);
  opts.allowLatticeOverTrusted = (allowLatticeOverTrusted != JNI_FALSE);
  opts.allowAbbreviation = (allowAbbreviation != JNI_FALSE);

  const auto dec = zg::evaluateCandidateGateEx(
      evidences, fromJString(env, contextStr),
      fromJString(env, expectedReadingStr), opts);

  jclass cls = env->FindClass("dev/yunluo/zheguang/core/CoreNative$NativeGateDecision");
  if (cls == nullptr) return nullptr;
  jmethodID ctor = env->GetMethodID(cls, "<init>", "(ZZZ[IZZZLjava/lang/String;ZZZZ)V");
  if (ctor == nullptr) {
    env->DeleteLocalRef(cls);
    return nullptr;
  }
  jintArray eligArr = env->NewIntArray(static_cast<jsize>(dec.eligibleIndices.size()));
  if (eligArr != nullptr && !dec.eligibleIndices.empty()) {
    std::vector<jint> idxs;
    idxs.reserve(dec.eligibleIndices.size());
    for (size_t idx : dec.eligibleIndices) idxs.push_back(static_cast<jint>(idx));
    env->SetIntArrayRegion(eligArr, 0, static_cast<jsize>(idxs.size()), idxs.data());
  }
  jstring jReason = toJString(env, dec.reason);
  jobject obj = env->NewObject(
      cls, ctor,
      dec.shouldCallModel ? JNI_TRUE : JNI_FALSE,
      dec.lockTopSlot ? JNI_TRUE : JNI_FALSE,
      dec.allowCompletions ? JNI_TRUE : JNI_FALSE,
      eligArr,
      dec.trustedTop ? JNI_TRUE : JNI_FALSE,
      dec.pinnedTop ? JNI_TRUE : JNI_FALSE,
      dec.hasTrustedExactHit ? JNI_TRUE : JNI_FALSE,
      jReason,
      dec.hardLockTop ? JNI_TRUE : JNI_FALSE,
      dec.collocationOnlyCompletions ? JNI_TRUE : JNI_FALSE,
      dec.allowLatticeChallenge ? JNI_TRUE : JNI_FALSE,
      dec.crossReadingEnabled ? JNI_TRUE : JNI_FALSE);
  env->DeleteLocalRef(eligArr);
  env->DeleteLocalRef(jReason);
  env->DeleteLocalRef(cls);
  return obj;
}

JNIEXPORT jfloatArray JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeFilterAmbientBoosts(
    JNIEnv *env, jclass,
    jobjectArray textsArr, jobjectArray spellingsArr, jintArray origIndicesArr,
    jintArray sourceOrdinalsArr, jintArray flagsArr, jlongArray dictWeightsArr,
    jintArray learnedCountsArr, jfloatArray editCostsArr,
    jlongArray readingWeightsArr, jlongArray maxWordWeightsArr,
    jobjectArray rawKeysArr, jfloatArray rawValsArr,
    jstring contextStr, jboolean completeInput, jboolean topIsStopWord) {
  const auto evidences = buildEvidenceList(
      env, textsArr, spellingsArr, origIndicesArr, sourceOrdinalsArr, flagsArr,
      dictWeightsArr, learnedCountsArr, editCostsArr, readingWeightsArr,
      maxWordWeightsArr);
  const auto rawKeys = fromJStringArray(env, rawKeysArr);
  const auto rawBoosts = buildFloatMap(env, rawKeysArr, rawValsArr);
  const auto filtered = zg::filterAmbientBoosts(
      evidences, rawBoosts, fromJString(env, contextStr),
      completeInput != JNI_FALSE, topIsStopWord != JNI_FALSE);
  jfloatArray out = env->NewFloatArray(static_cast<jsize>(rawKeys.size()));
  if (out == nullptr || rawKeys.empty()) return out;
  std::vector<jfloat> vals(rawKeys.size(), 0.0f);
  for (size_t i = 0; i < rawKeys.size(); ++i) {
    const auto it = filtered.find(rawKeys[i]);
    if (it != filtered.end()) vals[i] = it->second;
  }
  env->SetFloatArrayRegion(out, 0, static_cast<jsize>(vals.size()), vals.data());
  return out;
}

JNIEXPORT jintArray JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeRerankWithRegret(
    JNIEnv *env, jclass, jlong regretHandle,
    jobjectArray textsArr, jobjectArray spellingsArr, jintArray origIndicesArr,
    jintArray sourceOrdinalsArr, jintArray flagsArr, jlongArray dictWeightsArr,
    jintArray learnedCountsArr, jfloatArray editCostsArr,
    jlongArray readingWeightsArr, jlongArray maxWordWeightsArr,
    jstring contextStr, jstring codeStr, jboolean completeInput, jlong nowSec) {
  auto *r = reinterpret_cast<zg::ContextualRegret *>(regretHandle);
  auto evidences = buildEvidenceList(
      env, textsArr, spellingsArr, origIndicesArr, sourceOrdinalsArr, flagsArr,
      dictWeightsArr, learnedCountsArr, editCostsArr, readingWeightsArr,
      maxWordWeightsArr);
  if (r == nullptr || evidences.size() < 2) return nullptr;

  // 在 originalIndex 中临时埋入输入数组下标以便无损还原排序后的索引序列
  for (size_t i = 0; i < evidences.size(); ++i) {
    evidences[i].originalIndex = static_cast<int>(i);
  }
  const auto reordered = zg::rerankWithRegret(
      *r, evidences, fromJString(env, contextStr), fromJString(env, codeStr),
      completeInput != JNI_FALSE, nowSec);
  bool changed = false;
  for (size_t i = 0; i < reordered.size(); ++i) {
    if (reordered[i].originalIndex != static_cast<int>(i)) {
      changed = true;
      break;
    }
  }
  if (!changed) return nullptr;
  jintArray out = env->NewIntArray(static_cast<jsize>(reordered.size()));
  if (out == nullptr) return nullptr;
  std::vector<jint> idxs;
  idxs.reserve(reordered.size());
  for (const auto &ev : reordered) idxs.push_back(static_cast<jint>(ev.originalIndex));
  env->SetIntArrayRegion(out, 0, static_cast<jsize>(idxs.size()), idxs.data());
  return out;
}

JNIEXPORT jobject JNICALL
Java_dev_yunluo_zheguang_core_CoreNative_nativeRerankCandidatesWithGate(
    JNIEnv *env, jclass,
    jobjectArray textsArr, jobjectArray spellingsArr, jintArray origIndicesArr,
    jintArray sourceOrdinalsArr, jintArray flagsArr, jlongArray dictWeightsArr,
    jintArray learnedCountsArr, jfloatArray editCostsArr,
    jlongArray readingWeightsArr, jlongArray maxWordWeightsArr,
    jstring contextStr, jstring expectedReadingStr, jint modeOrdinal,
    jobjectArray protectedWordsArr, jbooleanArray inVocabCandidateFlagsArr,
    jstring dictSnippetStr, jstring rawInputStr, jint inputKindOrdinal,
    jstring schemaIdStr, jobjectArray fuzzyIdsArr, jboolean allowCrossReading,
    jboolean allowZeroContextNBest, jboolean allowLatticeOverTrusted,
    jboolean allowAbbreviation, jboolean allowCompletions,
    jobjectArray extraBoostKeysArr, jfloatArray extraBoostValsArr,
    jobjectArray regretBoostKeysArr, jfloatArray regretBoostValsArr,
    jobject scoreCallbackObj, jobject completionCallbackObj) {
  auto evidences = buildEvidenceList(
      env, textsArr, spellingsArr, origIndicesArr, sourceOrdinalsArr, flagsArr,
      dictWeightsArr, learnedCountsArr, editCostsArr, readingWeightsArr,
      maxWordWeightsArr);
  const size_t n = evidences.size();

  // 用 Candidate.index 携带输入位置，方便重排后把原 Kotlin CandidateEvidence 精确对齐
  zg::Candidates candidates;
  candidates.reserve(n);
  for (size_t i = 0; i < n; ++i) {
    zg::Candidate c;
    c.text = evidences[i].text;
    c.comment = evidences[i].spelling;
    c.index = static_cast<int>(i);
    c.source = evidences[i].source;
    c.coversWholeInput = evidences[i].coversWholeInput;
    c.corrected = evidences[i].corrected;
    c.trustedDictionaryHit = evidences[i].trustedDictionaryHit;
    c.dictionaryWeight = evidences[i].dictionaryWeight;
    c.userPinned = evidences[i].userPinned;
    c.userLearned = evidences[i].userLearned;
    c.completion = evidences[i].completion;
    c.userLearnedCount = evidences[i].userLearnedCount;
    candidates.push_back(std::move(c));
  }

  zg::WordSet localWordSet;
  const std::string dictSnippet = fromJString(env, dictSnippetStr);
  if (!dictSnippet.empty()) {
    localWordSet.loadFromBuffer(dictSnippet);
  }

  zg::CandidateRerankOptions opts;
  opts.mode = toRerankMode(modeOrdinal);
  opts.protectedWords = buildUnorderedSet(env, protectedWordsArr);
  if (inVocabCandidateFlagsArr != nullptr) {
    const auto flags = fromJBooleanArray(env, inVocabCandidateFlagsArr);
    for (size_t i = 0; i < n && i < flags.size(); ++i) {
      if (!flags[i]) {
        opts.protectedWords.insert(evidences[i].text);
        if (zg::HanVariant::instance().loaded()) {
          opts.protectedWords.insert(
              zg::HanVariant::instance().toSimplified(evidences[i].text));
        }
      }
    }
  }
  opts.rawInput = fromJString(env, rawInputStr);
  opts.inputKind = toGateInputKind(inputKindOrdinal);
  opts.doublePinyinSchema = fromJString(env, schemaIdStr);
  opts.fuzzyIds = buildOrderedSet(env, fuzzyIdsArr);
  opts.allowCrossReading = (allowCrossReading != JNI_FALSE);
  opts.allowZeroContextNBest = (allowZeroContextNBest != JNI_FALSE);
  opts.allowLatticeOverTrusted = (allowLatticeOverTrusted != JNI_FALSE);
  opts.allowAbbreviation = (allowAbbreviation != JNI_FALSE);
  opts.allowCompletions = (allowCompletions != JNI_FALSE);
  opts.extraBoosts = buildFloatMap(env, extraBoostKeysArr, extraBoostValsArr);
  opts.explicitRegretBoosts =
      buildFloatMap(env, regretBoostKeysArr, regretBoostValsArr);
  if (localWordSet.loaded()) {
    opts.wordSet = &localWordSet;
  }

  if (completionCallbackObj != nullptr) {
    jclass compCls =
        env->FindClass("dev/yunluo/zheguang/core/CoreNative$CompletionCallback");
    if (compCls == nullptr) {
      env->ExceptionClear();
      compCls = env->GetObjectClass(completionCallbackObj);
    }
    jmethodID compMid = nullptr;
    if (compCls != nullptr) {
      compMid =
          env->GetMethodID(compCls, "complete", "(IZ)[Ljava/lang/String;");
      env->DeleteLocalRef(compCls);
    }
    if (compMid != nullptr) {
      opts.completionFn = [env, completionCallbackObj, compMid](
                              size_t maxCompletions,
                              bool collocationOnly) -> std::vector<std::string> {
        auto arr = static_cast<jobjectArray>(env->CallObjectMethod(
            completionCallbackObj, compMid, static_cast<jint>(maxCompletions),
            collocationOnly ? JNI_TRUE : JNI_FALSE));
        if (env->ExceptionCheck()) {
          env->ExceptionClear();
          return {};
        }
        auto res = fromJStringArray(env, arr);
        if (arr != nullptr) env->DeleteLocalRef(arr);
        return res;
      };
    }
  }

  zg::CandidateScoreFn scoreFn;
  if (scoreCallbackObj != nullptr) {
    jclass scoreCls =
        env->FindClass("dev/yunluo/zheguang/core/CoreNative$ScoreCallback");
    if (scoreCls == nullptr) {
      env->ExceptionClear();
      scoreCls = env->GetObjectClass(scoreCallbackObj);
    }
    jmethodID scoreMid = nullptr;
    if (scoreCls != nullptr) {
      scoreMid = env->GetMethodID(
          scoreCls, "score", "(Ljava/lang/String;[Ljava/lang/String;)[F");
      env->DeleteLocalRef(scoreCls);
    }
    if (scoreMid != nullptr) {
      scoreFn = [env, scoreCallbackObj, scoreMid](
                    const std::string &ctx,
                    const std::vector<std::string> &texts)
          -> std::vector<float> {
        jstring jCtx = toJString(env, ctx);
        jobjectArray jTexts = toJStringArray(env, texts);
        auto arr = static_cast<jfloatArray>(
            env->CallObjectMethod(scoreCallbackObj, scoreMid, jCtx, jTexts));
        env->DeleteLocalRef(jCtx);
        env->DeleteLocalRef(jTexts);
        if (env->ExceptionCheck()) {
          env->ExceptionClear();
          return {};
        }
        if (arr == nullptr) return {};
        auto res = fromJFloatArray(env, arr);
        env->DeleteLocalRef(arr);
        return res;
      };
    }
  }

  const zg::RerankTrace trace = zg::rerankCandidatesWithGateEx(
      candidates, evidences, fromJString(env, contextStr),
      fromJString(env, expectedReadingStr), scoreFn, opts);

  std::vector<std::string> outTexts;
  std::vector<jint> outOrigIdxs;
  outTexts.reserve(candidates.size());
  outOrigIdxs.reserve(candidates.size());
  for (const auto &c : candidates) {
    outTexts.push_back(c.text);
    outOrigIdxs.push_back(static_cast<jint>(c.index));
  }

  jclass resCls = env->FindClass(
      "dev/yunluo/zheguang/core/CoreNative$NativeRerankResult");
  if (resCls == nullptr) return nullptr;
  jmethodID resCtor = env->GetMethodID(
      resCls, "<init>",
      "([Ljava/lang/String;[IIZZZLjava/lang/String;IZIJJZZZZ)V");
  if (resCtor == nullptr) {
    env->DeleteLocalRef(resCls);
    return nullptr;
  }
  jobjectArray jOutTexts = toJStringArray(env, outTexts);
  jintArray jOutIdxs = env->NewIntArray(static_cast<jsize>(outOrigIdxs.size()));
  if (jOutIdxs != nullptr && !outOrigIdxs.empty()) {
    env->SetIntArrayRegion(jOutIdxs, 0, static_cast<jsize>(outOrigIdxs.size()),
                           outOrigIdxs.data());
  }
  jstring jModelResult = toJString(env, trace.modelResult);
  jobject obj = env->NewObject(
      resCls, resCtor, jOutTexts, jOutIdxs,
      static_cast<jint>(trace.eligibleCount),
      trace.trustedTop ? JNI_TRUE : JNI_FALSE,
      trace.pinnedTop ? JNI_TRUE : JNI_FALSE,
      trace.modelCalled ? JNI_TRUE : JNI_FALSE,
      jModelResult,
      fromCandidateSource(trace.winnerSource),
      trace.hasWinnerSource ? JNI_TRUE : JNI_FALSE,
      static_cast<jint>(trace.winnerOriginalRank),
      static_cast<jlong>(trace.modelUs),
      static_cast<jlong>(trace.totalUs),
      trace.trustedTopChanged ? JNI_TRUE : JNI_FALSE,
      trace.untrustedOverTrusted ? JNI_TRUE : JNI_FALSE,
      trace.pinnedChanged ? JNI_TRUE : JNI_FALSE,
      trace.correctedPromoted ? JNI_TRUE : JNI_FALSE);
  env->DeleteLocalRef(jOutTexts);
  env->DeleteLocalRef(jOutIdxs);
  env->DeleteLocalRef(jModelResult);
  env->DeleteLocalRef(resCls);
  return obj;
}

}  // extern "C"
