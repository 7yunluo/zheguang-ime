// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

#include <cstdio>
#include <string>
#include <vector>

#include "session_topic_cache.h"

namespace {

int checks = 0;
int failures = 0;

void check(const std::string &name, bool ok) {
  ++checks;
  if (!ok) {
    ++failures;
    std::printf("FAIL: %s\n", name.c_str());
  }
}

}  // namespace

int main() {
  zg::SessionTopicCache cache;
  const int64_t t0 = 1000000;

  // 1) 记录实体词并在句末标点后不清空（仅温和衰减 ×0.85）
  cache.recordCommitted("晢珖", t0);
  cache.recordCommitted("Kubernetes", t0 + 100);
  const float bBefore = cache.boostFor("晢珖", t0 + 200);
  const float bEnBefore = cache.boostFor("kubernetes", t0 + 200);
  check("记录专名产生正向增益", bBefore > 0.5f);
  check("记录英文技术词产生正向增益", bEnBefore > 0.5f);

  // 停用词不产生增益
  cache.recordCommitted("我们", t0 + 300);
  cache.recordCommitted("the", t0 + 300);
  check("中文停用词 IDF 门控归零", cache.boostFor("我们", t0 + 400) == 0.0f);
  check("英文停用词 IDF 门控归零", cache.boostFor("the", t0 + 400) == 0.0f);

  // 句末标点不清空缓存，只做温和衰减
  cache.recordCommitted("。", t0 + 500);
  cache.onSentenceBoundary(t0 + 600);
  const float bAfterStop = cache.boostFor("晢珖", t0 + 700);
  check("句末标点后仍保留跨句主题记忆", bAfterStop > 0.3f && bAfterStop < bBefore);

  // 2) 时间半衰期（15 分钟后约减半）
  const float bAfter15m = cache.boostFor("晢珖", t0 + 15LL * 60 * 1000 + 700);
  check("15 分钟时间衰减生效", bAfter15m > 0.1f && bAfter15m < bAfterStop);

  // 3) 编辑器前文与剪贴板实体注入；私密输入严格拒绝
  cache.reset();
  cache.seedFromEditor("讨论量子计算", "算法架构", /*privateInput=*/true, t0);
  cache.seedFromClipboard("PyTorch 推理优化", /*privateInput=*/true, t0);
  check("私密模式下编辑器与剪贴板均不入缓存", cache.size() == 0);

  cache.seedFromEditor("正在部署 DeepSeek 模型", "", false, t0);
  cache.seedFromClipboard("Triton 内核", false, t0);
  check("编辑器技术词成功冷启动", cache.boostFor("DeepSeek", t0 + 10) > 0.4f);
  check("剪贴板实体成功注入且强加权", cache.boostFor("Triton", t0 + 10) > 0.8f);

  // 4) boostMap 与 topEntities
  const auto bmap = cache.boostMap({"DeepSeek", "Triton", "我们"}, t0 + 20);
  check("boostMap 过滤零分停用词",
        bmap.count("DeepSeek") == 1 && bmap.count("Triton") == 1 &&
            bmap.count("我们") == 0);
  const auto tops = cache.topEntities(5, t0 + 20);
  check("topEntities 返回活跃实体", !tops.empty() && tops.front() == "Triton");

  // 5) 超过 1024 字节的纯汉字剪贴板截断不撕裂 UTF-8 码点，且 4 字机构/地点复合专名完整保留
  cache.reset();
  std::string longCjk;
  for (int i = 0; i < 400; ++i) {
    longCjk += "测";  // 1200 bytes (3 bytes/char)
  }
  cache.seedFromClipboard("瑞金医院 " + longCjk, false, t0);
  check("长 CJK 剪贴板安全截断并保留头部实体", cache.boostFor("瑞金医院", t0 + 10) > 0.8f);

  cache.reset();
  cache.seedFromEditor("帮我预约一下瑞金医院的号。", "", false, t0);
  check("4 字机构复合专名（瑞金医院）从长句中完整提取",
        cache.boostFor("瑞金医院", t0 + 10) > 0.4f);

  // 6) 验证码剪贴板不污染打字话题缓存（允许复制与云同步，但不应把短信/字母数字验证码注入会话记忆）
  cache.reset();
  cache.seedFromClipboard("【招商银行】您的验证码是482916，5分钟内有效", false, t0);
  cache.seedFromClipboard("Your GitHub verification code is A8B9C2", false, t0);
  check("验证码剪贴板不注入会话话题缓存",
        cache.size() == 0 && cache.boostFor("A8B9C2", t0 + 10) == 0.0f);

  std::printf("test_session_topic_cache: %d checks, %d failures\n", checks,
              failures);
  return failures == 0 ? 0 : 1;
}
