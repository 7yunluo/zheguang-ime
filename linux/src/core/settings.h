// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 桌面端的开关与偏好：一个 key=value 文本文件，插件与命令行共用。
#ifndef ZG_CORE_SETTINGS_H_
#define ZG_CORE_SETTINGS_H_

#include <cstdint>
#include <map>
#include <set>
#include <string>
#include <utility>
#include <vector>

namespace zg {

struct Settings {
  std::string schema = "zheguang_pinyin";  // 当前方案
  std::string lastDoubleSchema = "zheguang_flypy";  // 最近一次选过的双拼方案
  std::string lastWubiSchema = "zheguang_wubi86";   // 最近一次选过的五笔方案
  bool wubiAutoSelect = true;                       // 五笔：四码唯一自动上屏（仅纯五笔）
  std::string wubiAutoClear = "max_length";         // 五笔：空码清屏策略（max_length / auto / manual）
  bool wubiCodeHint = true;                         // 五笔：候选后显示编码与反查提示
  bool wubiUserDict = false;                        // 五笔：动态调频（默认关闭，保持固定词序）
  bool wubiAutoEncode = true;                       // 五笔：连续打字自动造词（需动态调频）
  bool wubiSingleCharFirst = false;                 // 五笔：重码时单字优先
  bool wubiSemicolonSelect = false;                 // 五笔：组字时 ; 选第 2 候选、' 选第 3 候选
  bool correction = true;                  // 智能纠错（总开关）
  bool neighbor = true;                    // 纠错：邻键
  bool transposition = true;               // 纠错：顺序
  bool extra = true;                       // 纠错：多键
  bool omission = true;                    // 纠错：漏键
  std::string correctionStrength = "careful";  // 纠错强度：never / careful / standard / eager
  bool rareChars = false;                  // 生僻字候选
  bool mixedInput = true;                  // 中英混输
  bool quickPhraseTyping = true;           // 快捷短语：打名称拼音直接出内容（对齐安卓端 quick_phrase_typing）
  bool panguAutoSpace = false;             // 中英数字自动空格（盘古之白，默认关闭）
  bool fullPinyinAbbrev = true;            // 全拼简拼输入（默认开启）
  bool doublePinyinAbbrev = false;         // 双拼简拼输入（默认关闭）
  bool capitalEnglishCompose = true;       // 中文模式下按 Shift 输入大写字母进入英文单词模式
  bool chinesePunct = true;                // 中文标点
#if defined(_WIN32) || defined(__APPLE__)
  bool autoPair = true;                    // 成对标点自动补全（Windows / macOS 可移入光标，默认开）
#else
  bool autoPair = false;                   // 成对标点自动补全
#endif
  bool showPinyin = false;                 // 候选后面是否显示拼音
  bool embedPreedit = false;               // 预编辑文本显示在文本框里（关：显示在输入法候选框里）
  std::string switchBehavior = "clear";    // 切换输入法时的行为：clear / commit_raw / commit_composing / commit_preview
  bool traditional = false;                // 默认输出繁体
  bool emoji = true;                       // 是否出现 Emoji 候选
  bool fullShape = false;                  // 全角模式（默认半角）
  std::vector<std::string> blockedWords;    // 屏蔽掉、不再出现在候选里的词
  std::string deleteCandidateShortcut = "Ctrl+Delete";  // 删除候选词快捷键：Ctrl+Delete / 自定义组合键 / ctrl_digits / both / none
  std::string traditionalShortcut = "none";  // 简繁切换快捷键：默认关闭（none），或如 Ctrl+Alt+T
  std::string asciiModeShortcut = "Shift";   // 中英切换快捷键：Shift / Shift_L / Shift_R / Ctrl / Ctrl_L / Ctrl_R / 自定义组合键 / none
  std::string fullShapeShortcut = "none";    // 半/全角切换快捷键：默认关闭（none），或如 Shift+Space / Ctrl+Alt+F
  std::string chinesePunctShortcut = "Ctrl+Period";  // 中/英文标点切换快捷键：默认 Ctrl+.（Ctrl+Period）
  std::string clipboardShortcut = "Ctrl+Alt+V";      // 全局唤起剪贴板历史搜索快捷键（Windows 全局热键，默认 Ctrl+Alt+V，可设为 none 关闭）
  std::string pagePrevShortcuts = "Minus";   // 候选上一页快捷键（逗号分隔支持多个，默认 Minus，可加 PageUp/Comma/BracketLeft/Up/Shift+Tab 等）
  std::string pageNextShortcuts = "Equal";   // 候选下一页快捷键（逗号分隔支持多个，默认 Equal，可加 PageDown/Period/BracketRight/Down/Tab 等）
  bool fuzzyEnabled = false;               // 模糊音总开关
  std::set<std::string> fuzzyRules;         // 勾选的模糊音组（总开关关掉时不生效）
  std::string grammarModel = "builtin";    // 语言模型：builtin（内置墨奇） / wanxiang_lts（可选万象 LTS 大模型）
  int64_t grammarModelRevision = 0;        // 递增版本号，用于触发模型切换/重下/删除后的热重载与句柄释放
  bool sentenceGuess = false;              // 「猜你想打」独立开关：输入停顿时由端侧 ONNX 模型在二号位给出整句猜测
  int64_t sentenceGuessModelRevision = 0;  // 「猜你想打」模型文件变更版本号（下载或删除后递增，触发后台卸载/重载）
  std::string guessProvider = "cpu";       // 「猜你想打」推理加速后端（cpu/auto/npu/vitisai/openvino/qnn/directml/cuda/coreml）
  int pageSize = 9;                        // 候选每页条数
  int candidateLimit = 40;                 // 一次向后读多少条候选
  bool clipboardHistoryEnabled = true;     // 是否自动记录本地剪贴板历史
  int clipboardHistoryLimit = 100;         // 本地剪贴板历史保留条数（20..1000）
  bool typingTodayEnabled = true;          // 记录今日输入（字数、速度、按键、退格）
  bool typingAnalysisEnabled = true;       // 记录输入分析（按键次数、热力图、改错）
  bool typingWordsEnabled = true;          // 记录输入词（词频与词云）
  std::string deviceName;                  // 用户自定义设备名（空串表示使用默认主板/OEM 型号名）
  // 语音识别设置（桌面跨平台共用）
  bool voiceEnabled = true;                                     // 语音输入总开关
  std::string voiceEngineMode = "xasr_streaming";               // 引擎模式：xasr_streaming / qwen3_asr / two_pass / xasr / sensevoice / online_api
  std::string voiceOfflineEngineMode;                           // 双模型精校首选离线模型（空=自动：qwen3_asr > xasr > sensevoice）
  std::string voiceProvider = "cpu";                            // 推理后端（cpu/auto/npu/vitisai/openvino/qnn/directml/cuda/coreml）
  std::string voiceHoldKey = "Alt_R";                           // 长按语音按键（默认右 Alt，支持自定义改键或 none）
  int voiceHoldThresholdMs = 300;                               // 长按判定阈值（200..600 ms）
  std::string voiceModeShortcut = "none";                       // 切换语音模式（显示/隐藏光标悬浮球）快捷键
  bool voiceShowStatusBarMic = true;                            // 桌面悬浮状态栏是否显示麦克风入口
  std::string voiceMicDevice;                                   // 麦克风设备名（空=系统默认）
  bool voiceDenoiseEnabled = false;                             // 启用前端语音降噪（GTCRN / DPDFNet2，默认关闭，嘈杂环境下可按需开启）
  bool voiceHotwordsEnabled = true;                             // 启用用户词库/学习词/快捷短语热词加权
  bool voiceKeepModelResident = true;                           // 语音模型常驻内存（启动后台预热、空闲不卸载）
  std::string voicePunctuationMode = "auto";                    // 语音标点模式：auto / omit_trailing / omit_all / space
  bool voiceKeepPunctuation = true;                             // 兼容旧版：保留语音识别标点（同步自 voicePunctuationMode）
  int64_t voiceModelRevision = 0;                               // 语音模型/规则变更版本号（增删模型后递增，触发卸载与重载）
  std::string voiceOnlineProvider = "openai";                   // 在线 API 预设 ID
  std::string voiceOnlineApiKey;                                // 在线 API Key
  std::string voiceOnlineUrl = "https://api.openai.com/v1/audio/transcriptions";
  std::string voiceOnlineModel = "gpt-4o-mini-transcribe";
  std::string voiceOnlineFormat = "multipart";                  // multipart / json
  std::string voiceOnlineJsonBody;                              // 自定义 JSON Body 模板
  std::string voiceOnlineResponsePath = "text";                 // 响应 JSON 文本路径
  std::string voiceOnlinePrompt;                                // 在线转写提示词
  std::string voiceOnlineVerifiedSig;                           // 最近测试通过的在线配置签名
  // AI 语音润色设置（桌面跨平台共用）
  bool voicePolishEnabled = false;                              // 启用 AI 语音润色
  std::string voicePolishProvider;                              // AI 润色服务商 ID（空=自动选内置或 openai）
  std::string voicePolishApiKey;                                // AI 润色 API Key
  std::string voicePolishUrl;                                   // AI 润色接口地址（空=用服务商默认）
  std::string voicePolishModel;                                 // AI 润色模型名称（空=用服务商默认）
  std::string voicePolishPreset = "cleanup";                    // 润色风格预设：cleanup / faithful / zh2en / casual / custom
  std::string voicePolishCustomPrompt;                          // 自定义润色系统提示词
  std::vector<std::pair<std::string, std::string>> extraEntries;  // 未知扩展键（如外观 skin_* / show_tray_icon）

  std::string extraValue(const std::string &key) const;
  bool abbrevEnabledFor(bool doublePinyin) const {
    return doublePinyin ? doublePinyinAbbrev : fullPinyinAbbrev;
  }

  /** 从 $XDG_CONFIG_HOME/zheguang/settings.conf 读取；不存在时用默认值。 */
  static Settings load();
  bool save() const;
};

/** 切换输入法时的行为取值是否合法。 */
bool isValidSwitchBehavior(const std::string &value);

/** 规范化五笔空码清屏策略（max_length / auto / manual，其余回落 max_length）。 */
std::string normalizeWubiAutoClear(const std::string &value);

/** 规范化纠错强度（never / careful / standard / eager，其余回落 careful）。 */
std::string normalizeCorrectionStrength(const std::string &value);

/** 规范化推理加速后端（cpu / auto / npu / vitisai / openvino / qnn / directml / cuda / coreml，其余回落 cpu）。 */
std::string normalizeAcceleratorProvider(const std::string &value);

/** 规范化语音标点模式（auto / omit_trailing / omit_all / space，其余回落 auto）。 */
std::string normalizeVoicePunctuationMode(const std::string &value);

/** 规范化 AI 语音润色风格预设（cleanup / faithful / zh2en / casual / custom，其余回落 cleanup）。 */
std::string normalizeVoicePolishPreset(const std::string &value);

/** 读取当前电脑的默认主板型号或 OEM 设备型号名。 */
std::string defaultHardwareDeviceName();

/** 当前生效的设备名称（用户自定义名优先，回落到主板/OEM 型号名）。 */
std::string effectiveDeviceName(const Settings &settings);

/** 本机持久化的稳定设备 ID（跨改名不变，与桌面设置及同步器共用 <home>/data/device_id.txt）。 */
std::string persistentDeviceId();

}  // namespace zg

#endif  // ZG_CORE_SETTINGS_H_
