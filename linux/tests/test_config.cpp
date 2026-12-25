// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// fcitx5 配置页：输入设置已搬到独立的设置应用，配置页只留「打开设置」一个入口。
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <string>

#include "app/zheguang_config.h"
#include "core/settings.h"

namespace {

int failures = 0;

void check(const std::string &name, bool ok) {
  if (!ok) {
    std::printf("FAIL %s\n", name.c_str());
    ++failures;
  }
}

}  // namespace

int main() {
  zg::ZheGuangConfig config;
  // dumpDescription 才是给设置界面看的元信息（描述、默认值、枚举、数值范围）
  fcitx::RawConfig raw;
  config.dumpDescription(raw);

  // dumpDescription 把每个 Option 挂在配置类名下面，路径是 "ZheGuangConfig/<键>/<字段>"
  const auto at = [&raw](const std::string &path) {
    const std::string *value = raw.valueByPath("ZheGuangConfig/" + path);
    return value == nullptr ? std::string() : *value;
  };
  const auto has = [&raw](const std::string &path) {
    return raw.get("ZheGuangConfig/" + path) != nullptr;
  };

  // 只剩打开设置应用的入口，默认不勾
  check("有打开设置的入口", has("LaunchGui"));
  check("入口是布尔开关", at("LaunchGui/Type") == "Boolean");
  check("入口默认不勾", !config.launchGui.value());
  check("入口文案指向设置应用",
        at("LaunchGui/Description").find("晢珖设置") != std::string::npos);

  // 输入开关不许再出现在 fcitx 配置页里，只能留在设置应用
  for (const char *key :
       {"Schema", "Correction", "CorrectionNeighbor", "CorrectionTransposition",
        "CorrectionExtra", "CorrectionOmission", "RareChars", "MixedInput",
        "ChinesePunct", "AutoPair", "ShowPinyin", "EmbedPreedit",
        "SwitchBehavior", "FuzzyEnabled", "FuzzyZhZ",
        "PageSize", "CandidateLimit", "DeleteCandidateShortcut",
        "TypingTodayEnabled", "TypingAnalysisEnabled", "TypingWordsEnabled"}) {
    check(std::string("配置页不再有 ") + key, !has(key));
  }

  // settings.conf 里的 embed_preedit 默认关，开关都能正常存取
  {
    const char *prevXdg = std::getenv("XDG_CONFIG_HOME");
    const std::string savedXdg = prevXdg ? std::string(prevXdg) : std::string();
    const bool hadXdg = prevXdg != nullptr;
    const auto tmpDir =
        std::filesystem::temp_directory_path() / "zg_test_config_embed_preedit";
    std::error_code ec;
    std::filesystem::remove_all(tmpDir, ec);
    std::filesystem::create_directories(tmpDir, ec);
    setenv("XDG_CONFIG_HOME", tmpDir.c_str(), 1);

    const zg::Settings defaults = zg::Settings::load();
    check("embed_preedit 默认为 false（显示在输入法框里）", !defaults.embedPreedit);
    check("pangu_auto_space 默认为 false（默认关闭）", !defaults.panguAutoSpace);
    check("full_pinyin_abbrev 默认为 true（全拼默认开启）",
          defaults.fullPinyinAbbrev && defaults.abbrevEnabledFor(false));
    check("double_pinyin_abbrev 默认为 false（双拼默认关闭）",
          !defaults.doublePinyinAbbrev && !defaults.abbrevEnabledFor(true));
    {
      zg::Settings s = defaults;
      s.fullPinyinAbbrev = false;
      s.doublePinyinAbbrev = true;
      check("保存简拼开关翻转值成功", s.save());
      const zg::Settings reloaded = zg::Settings::load();
      check("读取 full_pinyin_abbrev=false 生效", !reloaded.fullPinyinAbbrev);
      check("读取 double_pinyin_abbrev=true 生效", reloaded.doublePinyinAbbrev);
      check("abbrevEnabledFor 反映翻转值",
            !reloaded.abbrevEnabledFor(false) && reloaded.abbrevEnabledFor(true));
    }
    {
      zg::Settings s = defaults;
      s.panguAutoSpace = true;
      check("保存 pangu_auto_space=true 成功", s.save());
      const zg::Settings reloadedOn = zg::Settings::load();
      check("读取 pangu_auto_space=true 生效", reloadedOn.panguAutoSpace);
      zg::Settings sOff = reloadedOn;
      sOff.panguAutoSpace = false;
      check("保存 pangu_auto_space=false 成功", sOff.save());
      const zg::Settings reloadedOff = zg::Settings::load();
      check("读取 pangu_auto_space=false 生效", !reloadedOff.panguAutoSpace);
    }

    zg::Settings enabled = defaults;
    enabled.embedPreedit = true;
    check("保存 embed_preedit=true 成功", enabled.save());
    const zg::Settings reloadedOn = zg::Settings::load();
    check("读取 embed_preedit=true 生效", reloadedOn.embedPreedit);

    zg::Settings disabled = reloadedOn;
    disabled.embedPreedit = false;
    check("保存 embed_preedit=false 成功", disabled.save());
    const zg::Settings reloadedOff = zg::Settings::load();
    check("读取 embed_preedit=false 生效", !reloadedOff.embedPreedit);

    // switch_behavior 默认 clear，四个合法值可存取，非法值回落默认
    check("switch_behavior 默认为 clear", defaults.switchBehavior == "clear");
    for (const char *behavior :
         {"clear", "commit_raw", "commit_composing", "commit_preview"}) {
      zg::Settings s = defaults;
      s.switchBehavior = behavior;
      check(std::string("保存 switch_behavior=") + behavior + " 成功", s.save());
      const zg::Settings reloaded = zg::Settings::load();
      check(std::string("读取 switch_behavior=") + behavior + " 生效",
            reloaded.switchBehavior == behavior);
    }
    check("isValidSwitchBehavior 识别合法与非法值",
          zg::isValidSwitchBehavior("commit_raw") &&
              !zg::isValidSwitchBehavior("unknown_mode"));
    {
      zg::Settings bad = defaults;
      bad.switchBehavior = "unknown_mode";
      check("保存非法 switch_behavior 时写入兜底值", bad.save());
      const zg::Settings reloaded = zg::Settings::load();
      check("读取兜底 switch_behavior 为 clear",
            reloaded.switchBehavior == "clear");
    }

    // grammar_model 与 grammar_model_revision 存取与非法值兜底
    check("grammar_model 默认为 builtin", defaults.grammarModel == "builtin");
    check("grammar_model_revision 默认为 0", defaults.grammarModelRevision == 0);
    {
      zg::Settings s = defaults;
      s.grammarModel = "wanxiang_lts";
      s.grammarModelRevision = 42;
      check("保存 wanxiang_lts 成功", s.save());
      const zg::Settings reloaded = zg::Settings::load();
      check("读取 wanxiang_lts 生效",
            reloaded.grammarModel == "wanxiang_lts" &&
                reloaded.grammarModelRevision == 42);
    }
    {
      zg::Settings bad = defaults;
      bad.grammarModel = "bogus_model";
      check("保存非法 grammar_model 时写入 builtin", bad.save());
      const zg::Settings reloaded = zg::Settings::load();
      check("读取兜底 grammar_model 为 builtin",
            reloaded.grammarModel == "builtin");
    }

    // correction_strength 默认 careful，四个合法值可存取，非法值兜底 careful
    check("correction_strength 默认为 careful",
          defaults.correctionStrength == "careful");
    for (const char *strength : {"never", "careful", "standard", "eager"}) {
      zg::Settings s = defaults;
      s.correctionStrength = strength;
      check(std::string("保存 correction_strength=") + strength + " 成功",
            s.save());
      const zg::Settings reloaded = zg::Settings::load();
      check(std::string("读取 correction_strength=") + strength + " 生效",
            reloaded.correctionStrength == strength);
    }
    {
      zg::Settings bad = defaults;
      bad.correctionStrength = "ULTRA";
      check("保存非法 correction_strength 时写入 careful", bad.save());
      const zg::Settings reloaded = zg::Settings::load();
      check("读取兜底 correction_strength 为 careful",
            reloaded.correctionStrength == "careful");
    }

    // 未知扩展键（如外观配置 skin_* / linux_skin_enabled）经过 load -> save -> load 后应完整保留
    {
      const auto confPath = tmpDir / "zheguang" / "settings.conf";
      std::filesystem::create_directories(confPath.parent_path(), ec);
      {
        std::FILE *fp = std::fopen(confPath.c_str(), "wb");
        check("写入含外观键的 settings.conf 成功", fp != nullptr);
        if (fp != nullptr) {
          const char *sample =
              "schema=zheguang_pinyin\n"
              "linux_skin_enabled=true\n"
              "skin_preset=qingci\n"
              "skin_orientation=vertical\n"
              "skin_number_format=dot\n"
              "linux_resolved_number_format=dot\n";
          std::fwrite(sample, 1, std::strlen(sample), fp);
          std::fclose(fp);
        }
      }
      zg::Settings loaded = zg::Settings::load();
      check("extraValue 读取 linux_skin_enabled=true",
            loaded.extraValue("linux_skin_enabled") == "true");
      check("extraValue 读取 skin_preset=qingci",
            loaded.extraValue("skin_preset") == "qingci");
      check("extraValue 读取 skin_orientation=vertical",
            loaded.extraValue("skin_orientation") == "vertical");
      loaded.pageSize = 7;
      check("带扩展键的 Settings::save() 成功", loaded.save());
      const zg::Settings afterSave = zg::Settings::load();
      check("save 后 page_size 更新为 7", afterSave.pageSize == 7);
      check("save 后保留 linux_skin_enabled=true",
            afterSave.extraValue("linux_skin_enabled") == "true");
      check("save 后保留 skin_preset=qingci",
            afterSave.extraValue("skin_preset") == "qingci");
      check("save 后保留 skin_orientation=vertical",
            afterSave.extraValue("skin_orientation") == "vertical");
      check("save 后保留 linux_resolved_number_format=dot",
            afterSave.extraValue("linux_resolved_number_format") == "dot");
    }

    if (hadXdg) {
      setenv("XDG_CONFIG_HOME", savedXdg.c_str(), 1);
    } else {
      unsetenv("XDG_CONFIG_HOME");
    }
    std::filesystem::remove_all(tmpDir, ec);
  }

  if (failures == 0) {
    std::puts("OK: fcitx 配置页与 settings.conf 校验通过");
  }
  return failures == 0 ? 0 : 1;
}
