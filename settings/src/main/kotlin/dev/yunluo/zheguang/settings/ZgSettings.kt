// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.content.res.Configuration
import dev.yunluo.zheguang.core.AppearanceCopyPart
import dev.yunluo.zheguang.core.AppearanceScope
import dev.yunluo.zheguang.core.BackspaceSpeed
import dev.yunluo.zheguang.core.BoardColorEffect
import dev.yunluo.zheguang.core.CorrectionStrength
import dev.yunluo.zheguang.core.CursorMoveMode
import dev.yunluo.zheguang.core.builtInApiKey
import dev.yunluo.zheguang.core.EffectColorMode
import dev.yunluo.zheguang.core.EffectColorPresets
import dev.yunluo.zheguang.core.EditRow
import dev.yunluo.zheguang.core.EditRowLayout
import dev.yunluo.zheguang.core.EditRowPreset
import dev.yunluo.zheguang.core.EffectStickerPresets
import dev.yunluo.zheguang.core.EnglishFluency
import dev.yunluo.zheguang.core.FuzzyPinyinRules
import dev.yunluo.zheguang.core.FuzzySchema
import dev.yunluo.zheguang.core.GrammarModelId
import dev.yunluo.zheguang.core.KeyAppearance
import dev.yunluo.zheguang.core.KeyAppearanceCodec
import dev.yunluo.zheguang.core.KeyColorEffect
import dev.yunluo.zheguang.core.KeyMotionEffect
import dev.yunluo.zheguang.core.KeyboardBackgroundImage
import dev.yunluo.zheguang.core.KeyboardBackgrounds
import dev.yunluo.zheguang.core.KeyboardEffectConfig
import dev.yunluo.zheguang.core.KeyboardFonts
import dev.yunluo.zheguang.core.KeyboardLayoutKind
import dev.yunluo.zheguang.core.KeyboardLook
import dev.yunluo.zheguang.core.KeyboardMetricsCalculator
import dev.yunluo.zheguang.core.KeyboardOrientation
import dev.yunluo.zheguang.core.KeyboardProfile
import dev.yunluo.zheguang.core.KeyboardThemeMode
import dev.yunluo.zheguang.core.OneHandedLayout
import android.content.SharedPreferences
import dev.yunluo.zheguang.core.PaletteSeeds
import dev.yunluo.zheguang.core.QuickPhrase
import dev.yunluo.zheguang.core.QuickPhrases
import dev.yunluo.zheguang.core.QuickPunctuation
import dev.yunluo.zheguang.core.SymbolCatalog
import dev.yunluo.zheguang.core.ToolBarShortcuts
import dev.yunluo.zheguang.core.ToolbarIconCodec
import java.io.File

/** 设置项键名。 */
object ZgSettingsKeys {
    const val THEME_MODE = "theme_mode"
    const val KEYBOARD_ALPHA = "keyboard_alpha"
    const val KEY_CORNER_RADIUS = "key_corner_radius"
    const val KEYBOARD_CORNER_RADIUS = "keyboard_corner_radius"
    const val KEY_GAP_DP = "key_gap_dp"

    /** 按下按键时是否弹出字符指示气泡。 */
    const val KEY_PREVIEW_ENABLED = "key_preview_enabled"

    /** 是否绘制按键底部的阴影，对全部按键生效。 */
    const val KEY_SHADOW_ENABLED = "key_shadow_enabled"

    /** 键盘配色来源：跟随系统主题色 / 自选颜色。 */
    const val KEYBOARD_COLOR_SOURCE = "keyboard_color_source"

    /** 自选配色的种子色。 */
    const val KEYBOARD_SEED_COLOR = "keyboard_seed_color"
    const val SOUND_ENABLED = "sound_enabled"
    const val HAPTIC_ENABLED = "haptic_enabled"
    const val HAPTIC_FOLLOW_SYSTEM = "haptic_follow_system"
    const val HAPTIC_STRENGTH = "haptic_strength"
    const val KEY_HEIGHT_DP = "key_height_dp"
    const val KEYBOARD_WIDTH_SCALE = "keyboard_width_scale"
    const val KEYBOARD_OFFSET_X_DP = "keyboard_offset_x_dp"
    const val KEYBOARD_OFFSET_Y_DP = "keyboard_offset_y_dp"

    /** 悬浮键盘开关。 */
    const val FLOATING_ENABLED = "floating_keyboard_enabled"

    /** 悬浮键盘宽度占屏幕宽度的比例。 */
    const val FLOATING_WIDTH_SCALE = "floating_width_scale"

    /** 悬浮键盘的键高。 */
    const val FLOATING_KEY_HEIGHT_DP = "floating_key_height_dp"

    /** 悬浮键盘相对屏幕中线的水平位移。 */
    const val FLOATING_OFFSET_X_DP = "floating_offset_x_dp"

    /** 悬浮键盘离屏幕底边的上移距离。 */
    const val FLOATING_OFFSET_Y_DP = "floating_offset_y_dp"

    /** 单手模式开关。 */
    const val ONE_HANDED_ENABLED = "one_handed_enabled"

    /** 单手模式是否靠右摆放（true 靠右，false 靠左）。 */
    const val ONE_HANDED_RIGHT = "one_handed_right"

    /** 单手模式键盘宽度占可用屏幕宽度的比例。 */
    const val ONE_HANDED_WIDTH_SCALE = "one_handed_width_scale"
    const val SPLIT_ENABLED = "split_enabled"
    const val SPLIT_GAP_DP = "split_gap_dp"
    const val SPLIT_SCALE = "split_scale"
    const val SPLIT_MARGIN_DP = "split_margin_dp"

    /** 旧版左右分开的宽度比例，只用于迁移。 */
    const val SPLIT_LEFT_SCALE_LEGACY = "split_left_scale"
    const val SPLIT_RIGHT_SCALE_LEGACY = "split_right_scale"
    const val INPUT_LAYOUT = "input_layout"

    /** `input_layout` 的取值：26 键、9 键、笔画、仓颉、注音。 */
    const val LAYOUT_QWERTY = "qwerty"
    const val LAYOUT_NINE = "nine"
    const val LAYOUT_STROKE = "stroke"
    const val LAYOUT_CANGJIE = "cangjie"
    const val LAYOUT_ZHUYIN = "zhuyin"

    /** 手写：独立的手写键盘，识别结果直接上屏。 */
    const val LAYOUT_HANDWRITING = "handwriting"

    /** 语音：精简两行语音键盘。 */
    const val LAYOUT_VOICE = "voice"

    /** 任意键盘长按空格进入语音输入（与长按空格移光标互斥）。 */
    const val VOICE_SPACE_LONG_PRESS = "voice_space_long_press"

    /** 离线语音识别模型模式（xasr_streaming / xasr / sensevoice / two_pass）。 */
    const val VOICE_ENGINE_MODE = "voice_engine_mode"

    /** 最近一次选择的离线识别模式，在「在线 / 离线」切换时保留离线模型选择。 */
    const val VOICE_OFFLINE_ENGINE_MODE = "voice_offline_engine_mode"

    /** 送入离线语音引擎与 VAD 前先做实时降噪增强（GTCRN / DPDFNet）。 */
    const val VOICE_DENOISE_ENABLED = "voice_denoise_enabled"

    /** 语音标点处理模式（auto / omit_trailing / omit_all / space）。 */
    const val VOICE_PUNCTUATION_MODE = "voice_punctuation_mode"

    /** 旧版布尔标点键，用于读取兼容与回写同步。 */
    const val VOICE_KEEP_PUNCTUATION = "voice_keep_punctuation"

    /** 用户自定义语音纠错词表（每行 `错词 -> 正词`）。 */
    const val VOICE_CORRECTION_RULES = "voice_correction_rules"

    /** 在线语音识别：服务商预设 id（openai / groq / siliconflow / dashscope / qwen_token_plan / custom）。 */
    const val VOICE_ONLINE_PROVIDER = "voice_online_provider"
    const val VOICE_ONLINE_API_KEY = "voice_online_api_key"
    const val VOICE_ONLINE_URL = "voice_online_url"
    const val VOICE_ONLINE_MODEL = "voice_online_model"
    const val VOICE_ONLINE_FORMAT = "voice_online_format"
    const val VOICE_ONLINE_JSON_BODY = "voice_online_json_body"
    const val VOICE_ONLINE_RESPONSE_PATH = "voice_online_response_path"
    const val VOICE_ONLINE_PROMPT = "voice_online_prompt"
    const val VOICE_ONLINE_VERIFIED_SIG = "voice_online_verified_sig"

    /** AI 语音润色配置（支持内置服务商与各类 OpenAI 兼容大模型接口）。 */
    const val VOICE_POLISH_ENABLED = "voice_polish_enabled"
    const val VOICE_POLISH_PROVIDER = "voice_polish_provider"
    const val VOICE_POLISH_API_KEY = "voice_polish_api_key"
    const val VOICE_POLISH_URL = "voice_polish_url"
    const val VOICE_POLISH_MODEL = "voice_polish_model"
    const val VOICE_POLISH_PRESET = "voice_polish_preset"
    const val VOICE_POLISH_CUSTOM_PROMPT = "voice_polish_custom_prompt"

    /** AI 语音润色密钥按服务商分开存，键名是「前缀 + 服务商 id」。 */
    fun voicePolishApiKeyOf(providerId: String): String = "${VOICE_POLISH_API_KEY}_$providerId"

    /** 即时翻译：引擎模式（offline 默认 / online）。 */
    const val TRANSLATE_ENGINE_MODE = "translate_engine_mode"

    /** 即时翻译：在线翻译连不上接口时是否自动回退本地离线模型。 */
    const val TRANSLATE_FALLBACK_OFFLINE = "translate_fallback_offline"

    /** 即时翻译：源语言（auto 默认 / zh / en / ja / ko）。 */
    const val TRANSLATE_SOURCE_LANG = "translate_source_lang"

    /** 即时翻译：目标语言（en 默认 / zh / ja / ko）。 */
    const val TRANSLATE_TARGET_LANG = "translate_target_lang"

    /** 识屏翻译：默认目标语言（zh 默认，与打字互译分开记）。 */
    const val SCREEN_TRANSLATE_TARGET_LANG = "screen_translate_target_lang"

    /** 识屏悬浮按键：停靠在右侧还是左侧，及纵向比例。 */
    const val SCREEN_FLOATING_RIGHT = "screen_floating_right"
    const val SCREEN_FLOATING_Y_RATIO = "screen_floating_y_ratio"

    /** 识屏 OCR：是否优先走云端高精度识图接口，及服务预设/自定义根地址。 */
    const val SCREEN_OCR_USE_CLOUD = "screen_ocr_use_cloud"
    const val SCREEN_OCR_PROVIDER = "screen_ocr_provider"
    const val SCREEN_OCR_CLOUD_URL = "screen_ocr_cloud_url"

    /** 即时翻译在线接口配置。 */
    const val TRANSLATE_ONLINE_PROVIDER = "translate_online_provider"
    const val TRANSLATE_ONLINE_API_KEY = "translate_online_api_key"
    const val TRANSLATE_ONLINE_URL = "translate_online_url"
    const val TRANSLATE_ONLINE_MODEL = "translate_online_model"
    const val TRANSLATE_ITS_APP_ID = "translate_its_app_id"
    const val TRANSLATE_ITS_SECRET = "translate_its_secret"

    /** 在线翻译密钥按服务商分开存，键名是「前缀 + 服务商 id」。 */
    fun translateOnlineApiKeyOf(providerId: String): String = "${TRANSLATE_ONLINE_API_KEY}_$providerId"

    /** 手写：停笔多久开始识别，毫秒。 */
    const val HANDWRITING_PAUSE_MS = "handwriting_pause_ms"

    /** 手写：候选上标出拼音读音。 */
    const val HANDWRITING_READINGS = "handwriting_readings"

    /** 手写：抬笔就刷新候选与输入框预览。 */
    const val HANDWRITING_LIVE_PREVIEW = "handwriting_live_preview"

    /** 手写：整个键盘都是书写区，按一下仍是那颗键。 */
    const val HANDWRITING_FULL_KEYBOARD = "handwriting_full_keyboard"

    /** 手写：在同一位置连续叠写多个字，写新字时前一个字自动淡出并上屏。 */
    const val HANDWRITING_OVERLAP_WRITE = "handwriting_overlap_write"

    /** 手写：识别引擎模式（fusion / ppocrv5 / ochwpro）。 */
    const val HANDWRITING_ENGINE_MODE = "handwriting_engine_mode"

    /** 键盘手写：在普通键盘上直接滑动手写，与所有滑动触发的功能互斥。 */
    const val KEYBOARD_HANDWRITING = "keyboard_handwriting_enabled"

    /** 开启键盘手写前记住的滑动手势设置，关闭键盘手写时自动恢复。 */
    const val KEYBOARD_HANDWRITING_SAVED_SWIPES = "keyboard_handwriting_saved_swipes"

    /** 滑行输入：在键盘上滑动经过字母/数字键拼词，与键盘手写及按键滑动手势互斥（保留退格手势）。 */
    const val GLIDE_TYPING = "glide_typing_enabled"

    /** 开启滑行输入前记住的滑动功能设置，关闭滑行输入时自动恢复。 */
    const val GLIDE_TYPING_SAVED_SWIPES = "glide_typing_saved_swipes"

    /** 九格式键盘分体时数字键盘那一半在左（否则在右），中缝里的切换键改它。 */
    const val NINE_SPLIT_NUMBERS_LEFT = "nine_split_numbers_left"
    const val DOUBLE_PINYIN = "double_pinyin"

    /** 上次用过的双拼方案，双拼关掉再打开时恢复到它。 */
    const val LAST_DOUBLE_PINYIN = "last_double_pinyin"
    const val CORRECTION_ENABLED = "correction_enabled"
    const val CORRECTION_STRENGTH = "correction_strength"

    /** 智能纠错的种类：按偏到旁边的键、相邻两个字母打反、多按一下、漏打一个字母。 */
    const val CORRECTION_NEIGHBOR_ENABLED = "correction_neighbor_enabled"
    const val CORRECTION_TRANSPOSITION_ENABLED = "correction_transposition_enabled"
    const val CORRECTION_EXTRA_ENABLED = "correction_extra_enabled"
    const val CORRECTION_OMISSION_ENABLED = "correction_omission_enabled"
    const val FUZZY_PINYIN_ENABLED = "fuzzy_pinyin_enabled"

    /** 模糊音规则：单独开启的那几条，逗号分隔存规则 id。 */
    const val FUZZY_PINYIN_RULES = "fuzzy_pinyin_rules"

    /** 全拼简拼开关：允许只输入声母匹配词组，默认开启。 */
    const val FULL_PINYIN_ABBREV = FuzzySchema.KEY_FULL_PINYIN_ABBREV

    /** 双拼简拼开关：允许双拼模式下只输入首键匹配词组，默认关闭。 */
    const val DOUBLE_PINYIN_ABBREV = FuzzySchema.KEY_DOUBLE_PINYIN_ABBREV

    /** 中文语法模型选择（builtin / wanxiang_lts）。 */
    const val GRAMMAR_MODEL = "grammar_model"

    /** 语法模型文件变更版本号（下载完成或删除时递增，用于通知 IME 立即重建或释放 mmap）。 */
    const val GRAMMAR_MODEL_REVISION = "grammar_model_revision"

    /** 「猜你想打」独立开关：输入停顿时用端侧 ONNX 模型猜测可能想打的整句。 */
    const val SENTENCE_GUESS_ENABLED = "sentence_guess_enabled"

    /** 「猜你想打」模型文件变更版本号（下载完成或删除时递增，用于通知推理进程重载/释放）。 */
    const val SENTENCE_GUESS_MODEL_REVISION = "sentence_guess_model_revision"

    /** 拼音拼写整串对上 emoji 关键词时是否把 emoji 放进候选。 */
    const val EMOJI_SPELL_ENABLED = "emoji_spell_enabled"

    /** 简繁切换：中文候选是否转成繁体。 */
    const val TRADITIONAL_ENABLED = "traditional_enabled"

    /** 中英混输：中文候选里是否也出英文单词与含字母的词。 */
    const val MIXED_INPUT_ENABLED = "mixed_input_enabled"

    /** 中英数字自动空格（盘古之白）：中文模式下在中英文或数字之间自动插入半角空格，默认关闭。 */
    const val PANGU_AUTO_SPACE = "pangu_auto_space"

    /** 生僻字候选：候选末尾是否接上该音节的生僻字。 */
    const val RARE_CHARS_ENABLED = "rare_chars_enabled"

    /** 分词键：26 键组字时把行首的 Shift 键换成「分词」。 */
    const val SHIFT_SEPARATOR_ENABLED = "shift_separator_enabled"

    /** 算式计算：输入框里打着算式时按「=」直接把结果接在后面上屏。 */
    const val FORMULA_CALC_ENABLED = "formula_calc_enabled"

    /** 邮箱后缀补全：检测到「@」时在候选栏给出常用邮箱后缀。 */
    const val EMAIL_SUFFIX_ENABLED = "email_suffix_enabled"

    /** 上一次跑完资源预热的版本号；换版本会在下次点图标时再预热一次。 */
    const val LAST_WARMED_VERSION = "last_warmed_version"

    /** 中文联想：上屏后按词对猜下一个词。 */
    const val CHINESE_PREDICTION_ENABLED = "chinese_prediction_enabled"

    /** 英文联想：按本机打过的词对猜下一个词。 */
    const val ENGLISH_PREDICTION_ENABLED = "english_prediction_enabled"

    /** 联想候选显示时，空格上屏第一条。 */
    const val PREDICTION_SPACE_ENABLED = "prediction_space_enabled"

    /** 接入实体键盘时收起屏幕键盘，只显示候选栏。 */
    const val HARDWARE_KEYBOARD_BAR_ENABLED = "hardware_keyboard_bar_enabled"

    /** 实体键盘候选栏浮在光标旁边，而不是贴在屏幕底部。 */
    const val HARDWARE_KEYBOARD_BAR_FLOATING = "hardware_keyboard_bar_floating"

    /** 学习用户输入：把打过的新词记进用户词库。 */
    const val LEARN_USER_INPUT = "learn_user_input"

    /** 输入词可视化：统计页是否画词云，以及是否记录词频。 */
    const val TYPING_WORDS_ENABLED = "typing_words_enabled"

    /** 今日输入：是否记录字数、速度、按键数与退格数。 */
    const val TYPING_TODAY_ENABLED = "typing_today_enabled"

    /** 设置页是否使用液态玻璃（底栏、返回键、开关）。 */
    const val LIQUID_GLASS_ENABLED = "liquid_glass_enabled"

    /** 工具条最左边那颗用应用封面图标。 */
    const val TOOLBAR_APP_ICON = "toolbar_app_icon"

    /** 剪贴板历史最多保留的条数。 */
    const val CLIPBOARD_HISTORY_LIMIT = "clipboard_history_limit"

    /** 输入分析：是否记录按键次数、落点与改错。 */
    const val TYPING_ANALYSIS_ENABLED = "typing_analysis_enabled"

    /** 引导页是否已经走完一遍，之后只在输入法未启用时再进。 */
    const val ONBOARDING_DONE = "onboarding_done"

    /** 26 键字母键上滑快捷标点的自定义值。 */
    const val QUICK_PUNCTUATION = "quick_punctuation"
    const val QUICK_PUNCTUATION_SWIPE = "quick_punctuation_swipe"

    /** 上滑 / 下滑触发快捷标点要滑过的距离，单位是一个键高。 */
    const val QUICK_PUNCTUATION_FLICK_RATIO = "quick_punctuation_flick_ratio"

    /** 标点自动补全：输入左半边标点时自动补上右半边。 */
    const val AUTO_PAIR_PUNCTUATION = "auto_pair_punctuation"

    /** 九键左侧快捷标点条的自定义列表。 */
    const val NINE_PUNCTUATION = "nine_punctuation"

    /** 数字页左侧符号条的自定义列表。 */
    const val NUMPAD_SYMBOLS = "numpad_symbols"

    /** 快捷短语，一条存名称与内容两列。 */
    const val QUICK_PHRASES = "quick_phrases"

    /** 打快捷短语的名字就出它的内容。 */
    const val QUICK_PHRASE_TYPING = "quick_phrase_typing"

    /** 候选区工具栏中间摆的入口，逗号分隔的入口 id。 */
    const val TOOLBAR_TOOLS = "toolbar_tools"

    /** 编辑区底行用的是哪套预设。 */
    const val EDIT_ROW_PRESET = "edit_row_preset"

    /** 编辑区底行的顺序与宽度，每套预设各一份，键名带预设后缀。 */
    const val EDIT_ROW_PREFIX = "edit_row"

    /** 移动光标的方式：长按空格 / 键盘滑动 / 双指滑动 / 关闭。 */
    const val CURSOR_MOVE_MODE = "cursor_move_mode"

    /** 长按退格连删的间隔，毫秒。 */
    const val BACKSPACE_REPEAT_INTERVAL = "backspace_repeat_interval_ms"

    /** 长按退格连删一路删到输入框；关掉后长按只删组字。 */
    const val BACKSPACE_CONTINUOUS_DELETE = "backspace_continuous_delete"

    /** 退格键左滑清空组字。 */
    const val BACKSPACE_CLEAR_PREEDIT = "backspace_clear_preedit_enabled"

    /** 退格键左滑快速删除：按滑动距离连续删。 */
    const val BACKSPACE_FAST_DELETE = "backspace_fast_delete_enabled"

    /** 旧版三选一的左滑功能，只在读新开关时回落。 */
    const val LEGACY_BACKSPACE_SWIPE_MODE = "backspace_swipe_mode"

    /** 快速清空输入框：按住退格上滑清空整个输入框，下滑撤销。 */
    const val QUICK_CLEAR_INPUT_ENABLED = "quick_clear_input_enabled"

    /** 退格重出候选：刚上屏的词换回它的拼音重新取候选。 */
    const val BACKSPACE_RECALL_CANDIDATES = "backspace_recall_candidates"

    /** 最近用过的表情，最新的在前。 */
    const val RECENT_EMOJI = "recent_emoji"

    /** 符页「常用」里最近用过的符号，最新的在前。 */
    const val RECENT_SYMBOL = "recent_symbol"

    /** 长按删掉、不再出现在候选栏的词，一行一个。 */
    const val BLOCKED_WORDS = "blocked_words"

    /** 键盘当前语言，zh 中文 / en 英文 / ja 日语。 */
    const val INPUT_LANGUAGE = "input_language"

    /** 已启用的键盘语言，逗号分隔。 */
    const val ENABLED_LANGUAGES = "enabled_languages"

    /** 语言键的切换方式：all 全部语言循环 / pair 双语言循环。 */
    const val LANGUAGE_SWITCH_MODE = "language_switch_mode"

    /** 双语言循环时使用的两种语言，逗号分隔。 */
    const val LANGUAGE_PAIR = "language_pair"

    /** 英文键盘是否使用单词补全模式。 */
    const val ENGLISH_WORD_MODE = "english_word_mode"

    /** 英文键盘切换或句首时是否自动开启首字母大写。 */
    const val ENGLISH_AUTO_CAPITALIZE = EnglishFluency.KEY_ENGLISH_AUTO_CAPITALIZE

    /** 特效总开关。 */
    const val EFFECTS_ENABLED = "effects_enabled"

    /** 键盘颜色效果（背景特效）。 */
    const val BOARD_COLOR_EFFECT = "board_color_effect"

    /** 键盘颜色效果的配色来源：theme / preset / custom。 */
    const val BOARD_EFFECT_COLOR_MODE = "board_effect_color_mode"

    /** 键盘颜色效果的预设多色方案 ID。 */
    const val BOARD_EFFECT_COLOR_PRESET = "board_effect_color_preset"

    /** 键盘颜色效果的自定义颜色（旧版只存一种，没有新键时读它）。 */
    const val BOARD_EFFECT_CUSTOM_COLOR = "board_effect_custom_color"

    /** 键盘颜色效果的自选颜色，最多四种，逗号隔开。 */
    const val BOARD_EFFECT_CUSTOM_COLORS = "board_effect_custom_colors"

    /** 按键颜色效果（键面特效）。 */
    const val KEY_COLOR_EFFECT = "key_color_effect"

    /** 按键颜色效果的配色来源：theme / preset / custom。 */
    const val KEY_EFFECT_COLOR_MODE = "key_effect_color_mode"

    /** 按键颜色效果的预设多色方案 ID。 */
    const val KEY_EFFECT_COLOR_PRESET = "key_effect_color_preset"

    /** 按键颜色效果的自定义颜色（旧版只存一种，没有新键时读它）。 */
    const val KEY_EFFECT_CUSTOM_COLOR = "key_effect_custom_color"

    /** 按键颜色效果的自选颜色，最多四种，逗号隔开。 */
    const val KEY_EFFECT_CUSTOM_COLORS = "key_effect_custom_colors"

    /** 按键动作效果（按压物理动画）。 */
    const val KEY_MOTION_EFFECT = "key_motion_effect"

    /** 按键动作效果的运动程度，1f 为基准。 */
    const val KEY_MOTION_INTENSITY = "key_motion_intensity"

    /** 键盘颜色效果的大小范围，1f 为基准。 */
    const val BOARD_EFFECT_SCALE = "board_effect_scale"

    /** 贴图效果选中的预设 emoji，一行一个。 */
    const val KEY_STICKER_EMOJIS = "key_sticker_emojis"

    /** 贴图效果自选图片的文件名，一行一个。 */
    const val KEY_STICKER_IMAGES = "key_sticker_images"

    /** 贴图大小，1f 为基准。 */
    const val KEY_STICKER_SCALE = "key_sticker_scale"

    /** 全局按键底色，0 表示跟随皮肤配色。 */
    const val KEY_FILL_COLOR = "key_fill_color"

    /** 全局按键底色的不透明度。 */
    const val KEY_FILL_ALPHA = "key_fill_alpha"

    /** 全局按键边框颜色，0 表示跟随皮肤配色。 */
    const val KEY_BORDER_COLOR = "key_border_color"

    /** 全局按键边框的不透明度。 */
    const val KEY_BORDER_ALPHA = "key_border_alpha"

    /** 全局按键边框的粗细。 */
    const val KEY_BORDER_WIDTH_DP = "key_border_width_dp"

    /** 逐键外观覆盖表，一行一个键。 */
    const val KEY_APPEARANCES = "key_appearances"

    /** 键盘背景图的文件名，空串表示没有背景图。 */
    const val KEY_BACKGROUND_IMAGE = "keyboard_background_image"

    /** 键盘背景图的缩放比例。 */
    const val KEY_BACKGROUND_IMAGE_SCALE = "keyboard_background_image_scale"

    /** 键盘背景图的水平位移，按键盘宽度取比例。 */
    const val KEY_BACKGROUND_IMAGE_OFFSET_X = "keyboard_background_image_offset_x"

    /** 键盘背景图的垂直位移，按键盘高度取比例。 */
    const val KEY_BACKGROUND_IMAGE_OFFSET_Y = "keyboard_background_image_offset_y"

    /** 键盘背景图的不透明度。 */
    const val KEY_BACKGROUND_IMAGE_ALPHA = "keyboard_background_image_alpha"

    /** 键盘背景图的压暗程度（深色模式）。 */
    const val KEY_BACKGROUND_IMAGE_DARKEN = "keyboard_background_image_darken"

    /** 键盘背景图的压暗程度（浅色模式）。 */
    const val KEY_BACKGROUND_IMAGE_DARKEN_LIGHT = "keyboard_background_image_darken_light"

    /** 键盘背景图的高斯模糊程度，0 为不模糊。 */
    const val KEY_BACKGROUND_IMAGE_BLUR = "keyboard_background_image_blur"

    /** 某个朝向上的背景设置键，带朝向后缀。 */
    fun backgroundKey(key: String, orientation: KeyboardOrientation): String =
        "$key@${orientation.name.lowercase()}"

    /** 背景图那一组设置键。 */
    val BACKGROUND_KEYS: List<String> = listOf(
        KEY_BACKGROUND_IMAGE,
        KEY_BACKGROUND_IMAGE_SCALE,
        KEY_BACKGROUND_IMAGE_OFFSET_X,
        KEY_BACKGROUND_IMAGE_OFFSET_Y,
        KEY_BACKGROUND_IMAGE_ALPHA,
        KEY_BACKGROUND_IMAGE_DARKEN,
        KEY_BACKGROUND_IMAGE_DARKEN_LIGHT,
        KEY_BACKGROUND_IMAGE_BLUR,
    )

    /** 某个朝向的全部背景设置键。 */
    fun backgroundKeys(orientation: KeyboardOrientation): List<String> =
        BACKGROUND_KEYS.map { backgroundKey(it, orientation) }

    /** 键盘字体族名。 */
    const val KEYBOARD_FONT_FAMILY = "keyboard_font_family"

    /** 从文件导入的字体文件名。 */
    const val KEYBOARD_FONT_FILE = "keyboard_font_file"

    /** 键盘字号缩放，1f 为基准。 */
    const val KEYBOARD_FONT_SCALE = "keyboard_font_scale"

    /** 候选气泡的不透明度。 */
    const val CANDIDATE_PILL_ALPHA = "candidate_pill_alpha"

    /** 候选气泡的颜色，0 表示自动。 */
    const val CANDIDATE_PILL_COLOR = "candidate_pill_color"

    /** 候选字的字号缩放，在键盘字号之外再乘一次。 */
    const val CANDIDATE_TEXT_SCALE = "candidate_text_scale"

    /** 键盘文字颜色，0 表示按背景明暗自动取黑或白。 */
    const val KEYBOARD_FONT_COLOR = "keyboard_font_color"

    /** 工具栏背景颜色，0 表示跟随皮肤配色。 */
    const val TOOLBAR_BG_COLOR = "toolbar_bg_color"

    /** 工具栏背景颜色的不透明度。 */
    const val TOOLBAR_BG_ALPHA = "toolbar_bg_alpha"

    /** 工具栏背景图片文件名，空串表示没有背景图。 */
    const val TOOLBAR_BG_IMAGE = "toolbar_bg_image"

    /** 工具栏背景图片的不透明度。 */
    const val TOOLBAR_BG_IMAGE_ALPHA = "toolbar_bg_image_alpha"

    /** 工具栏背景图片的缩放，1f 为恰好盖满工具栏。 */
    const val TOOLBAR_BG_IMAGE_SCALE = "toolbar_bg_image_scale"

    /** 工具栏背景图片的水平偏移，相对工具栏宽度的比例。 */
    const val TOOLBAR_BG_IMAGE_OFFSET_X = "toolbar_bg_image_offset_x"

    /** 工具栏背景图片的垂直偏移，相对工具栏高度的比例。 */
    const val TOOLBAR_BG_IMAGE_OFFSET_Y = "toolbar_bg_image_offset_y"

    /** 工具栏图标圆角比例：1f 为圆形，0f 为方形。 */
    const val TOOLBAR_ICON_CORNER_RATIO = "toolbar_icon_corner_ratio"

    /** 工具栏图标大小缩放，1f 为基准。 */
    const val TOOLBAR_ICON_SCALE = "toolbar_icon_scale"

    /** 工具栏图标边框颜色，0 表示跟随皮肤配色。 */
    const val TOOLBAR_ICON_BORDER_COLOR = "toolbar_icon_border_color"

    /** 工具栏图标边框粗细（dp）。 */
    const val TOOLBAR_ICON_BORDER_WIDTH_DP = "toolbar_icon_border_width_dp"

    /** 工具栏各图标的自选图片文件名表，一行一项。 */
    const val TOOLBAR_ICONS = "toolbar_icons"

    /** 工具栏那一组外观键。 */
    val TOOLBAR_KEYS: List<String> = listOf(
        TOOLBAR_BG_COLOR,
        TOOLBAR_BG_ALPHA,
        TOOLBAR_BG_IMAGE,
        TOOLBAR_BG_IMAGE_ALPHA,
        TOOLBAR_BG_IMAGE_SCALE,
        TOOLBAR_BG_IMAGE_OFFSET_X,
        TOOLBAR_BG_IMAGE_OFFSET_Y,
        TOOLBAR_ICON_CORNER_RATIO,
        TOOLBAR_ICON_SCALE,
        TOOLBAR_ICON_BORDER_COLOR,
        TOOLBAR_ICON_BORDER_WIDTH_DP,
        TOOLBAR_ICONS,
    )

    /** 主主题所在的配置，没设过时所有人继承旧版的无后缀键。 */
    const val APPEARANCE_MAIN_SCOPE = "appearance_main_scope"

    /** 某套外观配置自己的键，带 `qwerty-portrait-light` 这类后缀。 */
    fun scopedKey(key: String, scope: AppearanceScope): String = "$key@${scope.code}"

    /** 旧版某个布局与朝向的键，带 `qwerty-portrait` 这类后缀。 */
    fun legacyScopedKey(key: String, scope: AppearanceScope): String = "$key@${scope.legacyCode}"

    /** 编辑区某套预设存顺序的键。 */
    fun editRowOrderKey(preset: EditRowPreset): String = "${EDIT_ROW_PREFIX}_order_${preset.code}"

    /** 编辑区某套预设存宽度的键。 */
    fun editRowWeightsKey(preset: EditRowPreset): String = "${EDIT_ROW_PREFIX}_weights_${preset.code}"

    /** 特效那一组键，和外观一样每套配置各存一份。 */
    val EFFECT_KEYS: List<String> = listOf(
        EFFECTS_ENABLED,
        BOARD_COLOR_EFFECT,
        BOARD_EFFECT_COLOR_MODE,
        BOARD_EFFECT_COLOR_PRESET,
        BOARD_EFFECT_CUSTOM_COLOR,
        BOARD_EFFECT_CUSTOM_COLORS,
        BOARD_EFFECT_SCALE,
        KEY_COLOR_EFFECT,
        KEY_EFFECT_COLOR_MODE,
        KEY_EFFECT_COLOR_PRESET,
        KEY_EFFECT_CUSTOM_COLOR,
        KEY_EFFECT_CUSTOM_COLORS,
        KEY_MOTION_EFFECT,
        KEY_MOTION_INTENSITY,
        KEY_STICKER_EMOJIS,
        KEY_STICKER_IMAGES,
        KEY_STICKER_SCALE,
    )

    /** 每套外观配置各存一份的键，主题配色是全局的所以不在里面。 */
    val SCOPED_APPEARANCE_KEYS: List<String> = listOf(
        KEY_PREVIEW_ENABLED,
        KEYBOARD_ALPHA,
        KEYBOARD_CORNER_RADIUS,
        KEY_CORNER_RADIUS,
        KEY_GAP_DP,
        KEY_FILL_COLOR,
        KEY_FILL_ALPHA,
        KEY_BORDER_COLOR,
        KEY_BORDER_ALPHA,
        KEY_BORDER_WIDTH_DP,
        KEY_SHADOW_ENABLED,
        KEY_APPEARANCES,
        KEYBOARD_FONT_FAMILY,
        KEYBOARD_FONT_FILE,
        KEYBOARD_FONT_SCALE,
        KEYBOARD_FONT_COLOR,
        CANDIDATE_PILL_ALPHA,
        CANDIDATE_PILL_COLOR,
        CANDIDATE_TEXT_SCALE,
    ) + TOOLBAR_KEYS + EFFECT_KEYS + BACKGROUND_KEYS

    /** 除特效以外的外观键：判「这套配置改过外观」时只看这些，特效单独跟着主主题走。 */
    val LOOK_KEYS: List<String> = SCOPED_APPEARANCE_KEYS - EFFECT_KEYS.toSet()

    /** 某一套配置的全部外观键。 */
    fun appearanceKeys(scope: AppearanceScope): List<String> = SCOPED_APPEARANCE_KEYS.map { scopedKey(it, scope) }

    /** 八套配置的全部外观键。 */
    val ALL_SCOPED_APPEARANCE_KEYS: List<String> = AppearanceScope.all.flatMap { appearanceKeys(it) }

    /** 旧版四套配置、每个朝向与无后缀全局键，换主题时一起清掉。 */
    val ALL_LEGACY_APPEARANCE_KEYS: List<String> =
        SCOPED_APPEARANCE_KEYS +
            AppearanceScope.legacyAll.flatMap { scope -> SCOPED_APPEARANCE_KEYS.map { legacyScopedKey(it, scope) } } +
            KeyboardOrientation.entries.flatMap { backgroundKeys(it) }

    /** 应用内更新的通道：`stable` 正式版 / `build` 构建版。 */
    const val UPDATE_CHANNEL = "update_channel"
    const val UPDATE_CHANNEL_STABLE = "stable"
    const val UPDATE_CHANNEL_BUILD = "build"

    /** 上次检查更新的时刻，自动检查按它节流。 */
    const val UPDATE_LAST_CHECK_MS = "update_last_check_ms"

    /** 点过「忽略」的交付序号，自动检查不再为这一版弹窗。 */
    const val IGNORED_UPDATE_CODE = "ignored_update_code"

    /** 更新提示开关：键盘工具栏图标显示红点，键盘弹出时快速检查更新。 */
    const val UPDATE_NOTICE_ENABLED = "update_notice_enabled"

    /** 最近一次检查到的可用版本号，0 表示没有。 */
    const val UPDATE_NOTICE_CODE = "update_notice_code"

    /** 词库同步方式：不同步 / 本地 WebDAV / 云端。 */
    const val SYNC_MODE = "sync_mode"
    const val SYNC_MODE_OFF = "off"
    const val SYNC_MODE_WEBDAV = "webdav"
    const val SYNC_MODE_CLOUD = "cloud"

    /** WebDAV 服务器、账号与目录。密码单独经 Keystore 加密存到 noBackupFilesDir。 */
    const val SYNC_WEBDAV_URL = "sync_webdav_url"
    const val SYNC_WEBDAV_USER = "sync_webdav_user"
    const val SYNC_WEBDAV_PATH = "sync_webdav_path"

    /** 云端服务器、账号与账号派生盐；密码同样单独加密存。 */
    const val SYNC_CLOUD_URL = "sync_cloud_url"
    const val SYNC_CLOUD_USER = "sync_cloud_user"
    const val SYNC_CLOUD_SALT = "sync_cloud_salt"

    /** 上次自动同步的结果与指纹，用来判断要不要再传。 */
    const val SYNC_LAST_AT = "sync_last_at"
    const val SYNC_LAST_RESULT = "sync_last_result"
    const val SYNC_LAST_LOCAL_HASH = "sync_last_local_hash"
    const val SYNC_LAST_REMOTE_HASH = "sync_last_remote_hash"
    const val SYNC_LAST_REMOTE_AT = "sync_last_remote_at"

    /** 本机的同步设备号，首次用时生成。 */
    const val SYNC_DEVICE_ID = "sync_device_id"

    /** 恢复后强制把本机快照推成远端自动副本的标记。 */
    const val SYNC_FORCE_PUSH = "sync_force_push"

    /** 当前合并基线属于哪个同步目标（模式 + 服务器 + 路径 + 账号）。 */
    const val SYNC_BASE_TARGET = "sync_base_target"

    /** 上次自动同步尝试的时刻，失败也记录，避免每次收键盘都重试。 */
    const val SYNC_LAST_ATTEMPT = "sync_last_attempt"

    /** 是否跨设备同步剪贴板（走同一套 WebDAV 或云端配置）。 */
    const val SYNC_CLIPBOARD_ENABLED = "sync_clipboard_enabled"

    /** 用户为本机自定义的设备名称，空串表示使用系统型号名。 */
    const val DEVICE_NAME = "device_name"

    /** 用户自定义头像文件的最近更新时间戳（毫秒），0 表示未设置。 */
    const val USER_AVATAR_UPDATED_AT = "user_avatar_updated_at"

    /** 上次云端/WebDAV 同步来源的设备名称。 */
    const val SYNC_LAST_DEVICE = "sync_last_device"

    /** 上次收到跨设备剪贴板的来源设备名称与时刻。 */
    const val SYNC_CLIPBOARD_LAST_DEVICE = "sync_clipboard_last_device"
    const val SYNC_CLIPBOARD_LAST_AT = "sync_clipboard_last_at"

}

/**
 * 设置读写门面。
 *
 * 只暴露 String / Boolean / Float，调用方不需要了解底层存储。
 */
object ZgSettings {

    const val LANGUAGE_CHINESE = "zh"
    const val LANGUAGE_ENGLISH = "en"
    const val LANGUAGE_JAPANESE = "ja"
    const val LANGUAGE_CANTONESE = "yue"

    /** 语言键在全部已启用语言间循环。 */
    const val LANGUAGE_SWITCH_ALL = "all"

    /** 语言键只在选定的两种语言间循环。 */
    const val LANGUAGE_SWITCH_PAIR = "pair"

    /** 设置页固定展示的语言顺序。 */
    val SUPPORTED_LANGUAGES = listOf(
        LANGUAGE_CHINESE,
        LANGUAGE_ENGLISH,
        LANGUAGE_JAPANESE,
        LANGUAGE_CANTONESE,
    )

    /** 双拼方案取值，[DOUBLE_PINYIN_NONE] 表示全拼。 */
    const val DOUBLE_PINYIN_NONE = "none"
    const val DOUBLE_PINYIN_XIAOHE = "xiaohe"
    const val DOUBLE_PINYIN_ZIRANMA = "ziranma"
    const val DOUBLE_PINYIN_MICROSOFT = "microsoft"
    val DOUBLE_PINYIN_SCHEMES =
        listOf(DOUBLE_PINYIN_XIAOHE, DOUBLE_PINYIN_ZIRANMA, DOUBLE_PINYIN_MICROSOFT)

    const val THEME_SYSTEM = "system"
    const val THEME_LIGHT = "light"
    const val THEME_DARK = "dark"

    /** 配色跟随系统取色（壁纸主题色）。 */
    const val COLOR_SOURCE_SYSTEM = "system"

    /** 配色由自选的种子色生成。 */
    const val COLOR_SOURCE_CUSTOM = "custom"

    const val DEFAULT_COLOR_SOURCE = COLOR_SOURCE_SYSTEM

    const val DEFAULT_KEYBOARD_ALPHA = 0.85f

    /** 深色模式下背景图自动压暗的默认值。 */
    const val DARK_BACKGROUND_DARKEN = 0.35f
    const val DEFAULT_KEY_CORNER_RADIUS = 12f
    const val DEFAULT_KEY_PREVIEW_ENABLED = true
    const val DEFAULT_KEY_SHADOW_ENABLED = true
    const val DEFAULT_SOUND_ENABLED = true
    const val DEFAULT_HAPTIC_ENABLED = true
    const val DEFAULT_HAPTIC_FOLLOW_SYSTEM = true
    const val DEFAULT_HAPTIC_STRENGTH = 0.7f
    const val DEFAULT_QUICK_PUNCTUATION_FLICK_RATIO = QuickPunctuation.FLICK_RATIO_DEFAULT
    const val DEFAULT_AUTO_PAIR_PUNCTUATION = true
    const val DEFAULT_BACKSPACE_REPEAT_INTERVAL = BackspaceSpeed.DEFAULT_INTERVAL_MS
    const val DEFAULT_BACKSPACE_CONTINUOUS_DELETE = false
    val DEFAULT_CURSOR_MOVE_MODE = CursorMoveMode.DEFAULT
    const val DEFAULT_VOICE_SPACE_LONG_PRESS = false
    const val DEFAULT_VOICE_ENGINE_MODE = "xasr_streaming"
    const val DEFAULT_VOICE_DENOISE_ENABLED = true
    val DEFAULT_VOICE_PUNCTUATION_MODE = dev.yunluo.zheguang.core.SpeechPunctuationMode.DEFAULT.key
    const val DEFAULT_VOICE_CORRECTION_RULES = ""
    val DEFAULT_VOICE_ONLINE_PROVIDER = dev.yunluo.zheguang.core.OnlineAsrPreset.DEFAULT.id
    val DEFAULT_VOICE_ONLINE_URL = dev.yunluo.zheguang.core.OnlineAsrPreset.DEFAULT.defaultUrl
    val DEFAULT_VOICE_ONLINE_MODEL = dev.yunluo.zheguang.core.OnlineAsrPreset.DEFAULT.defaultModel
    val DEFAULT_VOICE_ONLINE_FORMAT = dev.yunluo.zheguang.core.OnlineAsrPreset.DEFAULT.defaultFormat.code
    val DEFAULT_VOICE_ONLINE_JSON_BODY = dev.yunluo.zheguang.core.OnlineAsrPreset.DEFAULT.defaultJsonBody
    val DEFAULT_VOICE_ONLINE_RESPONSE_PATH = dev.yunluo.zheguang.core.OnlineAsrPreset.DEFAULT.defaultResponsePath
    const val DEFAULT_VOICE_POLISH_ENABLED = false
    val DEFAULT_VOICE_POLISH_PROVIDER = dev.yunluo.zheguang.core.VoicePolishProvider.DEFAULT.id
    val DEFAULT_VOICE_POLISH_URL = dev.yunluo.zheguang.core.VoicePolishProvider.DEFAULT.defaultUrl
    val DEFAULT_VOICE_POLISH_MODEL = dev.yunluo.zheguang.core.VoicePolishProvider.DEFAULT.defaultModel
    val DEFAULT_VOICE_POLISH_PRESET = dev.yunluo.zheguang.core.VoicePolishPreset.DEFAULT.id
    const val DEFAULT_VOICE_POLISH_CUSTOM_PROMPT = ""
    val DEFAULT_TRANSLATE_ENGINE_MODE = dev.yunluo.zheguang.core.TranslateEngineMode.DEFAULT.code
    const val DEFAULT_TRANSLATE_FALLBACK_OFFLINE = true
    val DEFAULT_TRANSLATE_SOURCE_LANG = dev.yunluo.zheguang.core.TranslateLanguage.AUTO.code
    val DEFAULT_TRANSLATE_TARGET_LANG = dev.yunluo.zheguang.core.TranslateLanguage.EN.code
    val DEFAULT_TRANSLATE_ONLINE_PROVIDER = dev.yunluo.zheguang.core.OnlineTranslateProvider.DEFAULT.id
    val DEFAULT_TRANSLATE_ONLINE_URL = dev.yunluo.zheguang.core.OnlineTranslateProvider.DEFAULT.defaultUrl
    val DEFAULT_TRANSLATE_ONLINE_MODEL = dev.yunluo.zheguang.core.OnlineTranslateProvider.DEFAULT.defaultModel
    const val DEFAULT_BACKSPACE_CLEAR_PREEDIT = true
    const val DEFAULT_BACKSPACE_FAST_DELETE = true
    const val DEFAULT_QUICK_CLEAR_INPUT_ENABLED = false
    const val DEFAULT_BACKSPACE_RECALL_CANDIDATES = true
    const val DEFAULT_QUICK_PHRASE_TYPING = true
    const val DEFAULT_KEY_HEIGHT_DP = 42f
    const val DEFAULT_KEYBOARD_WIDTH_SCALE = 1f
    const val DEFAULT_KEYBOARD_OFFSET_X_DP = 0f
    const val DEFAULT_KEYBOARD_OFFSET_Y_DP = 0f
    const val MIN_KEYBOARD_WIDTH_SCALE = 0.55f
    const val MAX_KEYBOARD_OFFSET_Y_DP = 168f
    const val DEFAULT_SPLIT_GAP_DP = -1f
    const val MAX_SPLIT_GAP_DP = 200f
    const val MIN_SPLIT_SCALE = 0.5f
    const val DEFAULT_SPLIT_SCALE = 1f
    const val DEFAULT_SPLIT_MARGIN_DP = 0f
    const val MAX_SPLIT_MARGIN_DP = 40f
    const val DEFAULT_FLOATING_ENABLED = false
    const val DEFAULT_FLOATING_WIDTH_SCALE = 0.86f
    const val DEFAULT_FLOATING_KEY_HEIGHT_DP = 38f
    const val DEFAULT_FLOATING_OFFSET_X_DP = 0f
    const val DEFAULT_FLOATING_OFFSET_Y_DP = 0f
    const val MIN_FLOATING_WIDTH_SCALE = 0.5f
    const val MIN_FLOATING_KEY_HEIGHT_DP = 28f
    const val MAX_FLOATING_KEY_HEIGHT_DP = 64f
    const val DEFAULT_ONE_HANDED_ENABLED = false
    const val DEFAULT_ONE_HANDED_RIGHT = true
    const val DEFAULT_ONE_HANDED_WIDTH_SCALE = OneHandedLayout.DEFAULT_WIDTH_SCALE
    const val MIN_ONE_HANDED_WIDTH_SCALE = OneHandedLayout.MIN_WIDTH_SCALE
    const val MAX_ONE_HANDED_WIDTH_SCALE = OneHandedLayout.MAX_WIDTH_SCALE
    const val DEFAULT_SPLIT_ENABLED = false
    const val DEFAULT_CORRECTION_ENABLED = true
    val DEFAULT_CORRECTION_STRENGTH: String = CorrectionStrength.DEFAULT.id
    const val DEFAULT_CORRECTION_NEIGHBOR_ENABLED = true
    const val DEFAULT_CORRECTION_TRANSPOSITION_ENABLED = true
    const val DEFAULT_CORRECTION_EXTRA_ENABLED = true
    const val DEFAULT_CORRECTION_OMISSION_ENABLED = true
    const val DEFAULT_FUZZY_PINYIN_ENABLED = false
    const val DEFAULT_FULL_PINYIN_ABBREV = FuzzySchema.DEFAULT_FULL_PINYIN_ABBREV
    const val DEFAULT_DOUBLE_PINYIN_ABBREV = FuzzySchema.DEFAULT_DOUBLE_PINYIN_ABBREV
    val DEFAULT_GRAMMAR_MODEL: String = GrammarModelId.DEFAULT.code
    const val DEFAULT_SENTENCE_GUESS_ENABLED = false
    const val DEFAULT_EMOJI_SPELL_ENABLED = true
    const val DEFAULT_TRADITIONAL_ENABLED = false
    const val DEFAULT_MIXED_INPUT_ENABLED = true
    const val DEFAULT_PANGU_AUTO_SPACE = false
    const val DEFAULT_RARE_CHARS_ENABLED = false
    const val DEFAULT_SHIFT_SEPARATOR_ENABLED = true
    const val DEFAULT_FORMULA_CALC_ENABLED = true
    const val DEFAULT_EMAIL_SUFFIX_ENABLED = true
    const val DEFAULT_CHINESE_PREDICTION_ENABLED = true

    /** 手写停笔时长：默认 0.5 秒，可调 0.2–2.0 秒。 */
    const val DEFAULT_HANDWRITING_PAUSE_MS = 500
    const val MIN_HANDWRITING_PAUSE_MS = 200
    const val MAX_HANDWRITING_PAUSE_MS = 2000

    /** 手写候选标拼音读音，默认关。 */
    const val DEFAULT_HANDWRITING_READINGS = false

    /** 边写边显示：抬笔就出候选与输入框预览，默认开。 */
    const val DEFAULT_HANDWRITING_LIVE_PREVIEW = true

    /** 全键盘书写：工具栏与编辑区上滑也是写字，默认开。 */
    const val DEFAULT_HANDWRITING_FULL_KEYBOARD = true
    const val DEFAULT_HANDWRITING_OVERLAP_WRITE = true
    const val DEFAULT_HANDWRITING_ENGINE_MODE = "fusion"
    const val DEFAULT_KEYBOARD_HANDWRITING = false
    const val DEFAULT_GLIDE_TYPING = false
    const val DEFAULT_ENGLISH_PREDICTION_ENABLED = true
    const val DEFAULT_PREDICTION_SPACE_ENABLED = false
    const val DEFAULT_HARDWARE_KEYBOARD_BAR_ENABLED = true
    const val DEFAULT_HARDWARE_KEYBOARD_BAR_FLOATING = false
    const val DEFAULT_LEARN_USER_INPUT = true
    const val DEFAULT_TYPING_WORDS_ENABLED = true
    const val DEFAULT_TYPING_TODAY_ENABLED = true
    const val DEFAULT_LIQUID_GLASS_ENABLED = false

    const val DEFAULT_TOOLBAR_APP_ICON = true
    const val DEFAULT_CLIPBOARD_HISTORY_LIMIT = 100
    val CLIPBOARD_HISTORY_LIMIT_OPTIONS = listOf(20, 50, 100, 200, 500)
    const val DEFAULT_TYPING_ANALYSIS_ENABLED = true
    const val DEFAULT_ONBOARDING_DONE = false
    const val DEFAULT_ENGLISH_WORD_MODE = false
    const val DEFAULT_ENGLISH_AUTO_CAPITALIZE = EnglishFluency.DEFAULT_ENGLISH_AUTO_CAPITALIZE

    private const val PREFS_NAME = "zheguang_settings"

    fun themeMode(context: Context): String {
        val value = getString(context, ZgSettingsKeys.THEME_MODE, THEME_SYSTEM)
        return if (value == THEME_LIGHT || value == THEME_DARK) value else THEME_SYSTEM
    }

    fun setThemeMode(context: Context, value: String) {
        val normalized = if (value == THEME_LIGHT || value == THEME_DARK) value else THEME_SYSTEM
        putString(context, ZgSettingsKeys.THEME_MODE, normalized)
    }

    /** 键盘整块背景底色的不透明度。 */
    fun keyboardAlpha(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        scopedFloat(context, ZgSettingsKeys.KEYBOARD_ALPHA, scope, DEFAULT_KEYBOARD_ALPHA).coerceIn(0.2f, 1f)

    fun setKeyboardAlpha(context: Context, value: Float, scope: AppearanceScope = appearanceScope(context)) =
        putFloat(
            context,
            writeKey(context, ZgSettingsKeys.KEYBOARD_ALPHA, scope),
            value.coerceIn(0.2f, 1f),
        )

    fun keyCornerRadius(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        scopedFloat(context, ZgSettingsKeys.KEY_CORNER_RADIUS, scope, DEFAULT_KEY_CORNER_RADIUS)
            .coerceIn(0f, 32f)

    fun setKeyCornerRadius(context: Context, value: Float, scope: AppearanceScope = appearanceScope(context)) =
        putFloat(
            context,
            writeKey(context, ZgSettingsKeys.KEY_CORNER_RADIUS, scope),
            value.coerceIn(0f, 32f),
        )

    /** 键盘整块背景与面板的圆角，没单独设过时跟按键圆角一样。 */
    fun keyboardCornerRadius(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        scopedFloat(context, ZgSettingsKeys.KEYBOARD_CORNER_RADIUS, scope, keyCornerRadius(context, scope))
            .coerceIn(0f, 32f)

    fun setKeyboardCornerRadius(
        context: Context,
        value: Float,
        scope: AppearanceScope = appearanceScope(context),
    ) = putFloat(
        context,
        writeKey(context, ZgSettingsKeys.KEYBOARD_CORNER_RADIUS, scope),
        value.coerceIn(0f, 32f),
    )

    /** 同一行相邻按键的左右间距。 */
    fun keyGapDp(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        scopedFloat(context, ZgSettingsKeys.KEY_GAP_DP, scope, KeyboardMetricsCalculator.DEFAULT_KEY_GAP_DP)
            .coerceIn(MIN_KEY_GAP_DP, MAX_KEY_GAP_DP)

    fun setKeyGapDp(context: Context, value: Float, scope: AppearanceScope = appearanceScope(context)) =
        putFloat(
            context,
            writeKey(context, ZgSettingsKeys.KEY_GAP_DP, scope),
            value.coerceIn(MIN_KEY_GAP_DP, MAX_KEY_GAP_DP),
        )

    /** 按下按键时是否在键上方弹出字符气泡。 */
    fun keyPreviewEnabled(context: Context, scope: AppearanceScope = appearanceScope(context)): Boolean =
        scopedBoolean(context, ZgSettingsKeys.KEY_PREVIEW_ENABLED, scope, DEFAULT_KEY_PREVIEW_ENABLED)

    fun setKeyPreviewEnabled(
        context: Context,
        value: Boolean,
        scope: AppearanceScope = appearanceScope(context),
    ) = putBoolean(context, writeKey(context, ZgSettingsKeys.KEY_PREVIEW_ENABLED, scope), value)

    /** 是否绘制按键底部的阴影，全部按键共用。 */
    fun keyShadowEnabled(context: Context, scope: AppearanceScope = appearanceScope(context)): Boolean =
        scopedBoolean(context, ZgSettingsKeys.KEY_SHADOW_ENABLED, scope, DEFAULT_KEY_SHADOW_ENABLED)

    fun setKeyShadowEnabled(
        context: Context,
        value: Boolean,
        scope: AppearanceScope = appearanceScope(context),
    ) = putBoolean(context, writeKey(context, ZgSettingsKeys.KEY_SHADOW_ENABLED, scope), value)

    /** 键盘配色来源，无法识别的值按跟随系统处理。 */
    fun keyboardColorSource(context: Context): String {
        val value = getString(context, ZgSettingsKeys.KEYBOARD_COLOR_SOURCE, DEFAULT_COLOR_SOURCE)
        return if (value == COLOR_SOURCE_CUSTOM) value else COLOR_SOURCE_SYSTEM
    }

    fun setKeyboardColorSource(context: Context, value: String) {
        val normalized = if (value == COLOR_SOURCE_CUSTOM) value else COLOR_SOURCE_SYSTEM
        putString(context, ZgSettingsKeys.KEYBOARD_COLOR_SOURCE, normalized)
    }

    fun keyboardSeedColor(context: Context): Int =
        getInt(context, ZgSettingsKeys.KEYBOARD_SEED_COLOR, PaletteSeeds.DEFAULT)

    fun setKeyboardSeedColor(context: Context, value: Int) =
        putInt(context, ZgSettingsKeys.KEYBOARD_SEED_COLOR, value)

    fun soundEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.SOUND_ENABLED, DEFAULT_SOUND_ENABLED)

    fun setSoundEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.SOUND_ENABLED, value)

    fun hapticEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.HAPTIC_ENABLED, DEFAULT_HAPTIC_ENABLED)

    fun setHapticEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.HAPTIC_ENABLED, value)

    fun hapticFollowSystem(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.HAPTIC_FOLLOW_SYSTEM, DEFAULT_HAPTIC_FOLLOW_SYSTEM)

    fun setHapticFollowSystem(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.HAPTIC_FOLLOW_SYSTEM, value)

    fun hapticStrength(context: Context): Float =
        getFloat(context, ZgSettingsKeys.HAPTIC_STRENGTH, DEFAULT_HAPTIC_STRENGTH).coerceIn(0f, 1f)

    fun setHapticStrength(context: Context, value: Float) =
        putFloat(context, ZgSettingsKeys.HAPTIC_STRENGTH, value.coerceIn(0f, 1f))

    /** 当前形态：横竖屏 × 宽窄屏（折叠屏靠宽度分内屏与外屏）。 */
    fun keyboardProfile(context: Context): String {
        val config = context.resources.configuration
        return KeyboardProfile.key(
            widthDp = config.screenWidthDp.toFloat(),
            landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE,
        )
    }

    fun keyHeightDp(context: Context): Float =
        formFloat(context, ZgSettingsKeys.KEY_HEIGHT_DP, DEFAULT_KEY_HEIGHT_DP).coerceIn(36f, 80f)

    /** 指定形态的键高，没单独设过时取不带形态的值。 */
    fun keyHeightDp(context: Context, profile: String): Float {
        val prefs = prefs(context)
        val key = "${ZgSettingsKeys.KEY_HEIGHT_DP}@$profile"
        val value = if (prefs.contains(key)) {
            prefs.getFloat(key, DEFAULT_KEY_HEIGHT_DP)
        } else {
            prefs.getFloat(ZgSettingsKeys.KEY_HEIGHT_DP, DEFAULT_KEY_HEIGHT_DP)
        }
        return value.coerceIn(36f, 80f)
    }

    fun setKeyHeightDp(context: Context, value: Float) =
        putFormFloat(context, ZgSettingsKeys.KEY_HEIGHT_DP, value.coerceIn(36f, 80f))

    /** 键盘宽度占屏幕宽度的比例。 */
    fun keyboardWidthScale(context: Context): Float =
        formFloat(context, ZgSettingsKeys.KEYBOARD_WIDTH_SCALE, DEFAULT_KEYBOARD_WIDTH_SCALE)
            .coerceIn(MIN_KEYBOARD_WIDTH_SCALE, 1f)

    fun setKeyboardWidthScale(context: Context, value: Float) =
        putFormFloat(
            context,
            ZgSettingsKeys.KEYBOARD_WIDTH_SCALE,
            value.coerceIn(MIN_KEYBOARD_WIDTH_SCALE, 1f),
        )

    /** 键盘水平位移。 */
    fun keyboardOffsetXDp(context: Context): Float =
        formFloat(context, ZgSettingsKeys.KEYBOARD_OFFSET_X_DP, DEFAULT_KEYBOARD_OFFSET_X_DP)

    fun setKeyboardOffsetXDp(context: Context, value: Float) =
        putFormFloat(context, ZgSettingsKeys.KEYBOARD_OFFSET_X_DP, value)

    /** 键盘上移距离。 */
    fun keyboardOffsetYDp(context: Context): Float =
        formFloat(context, ZgSettingsKeys.KEYBOARD_OFFSET_Y_DP, DEFAULT_KEYBOARD_OFFSET_Y_DP)
            .coerceIn(0f, MAX_KEYBOARD_OFFSET_Y_DP)

    fun setKeyboardOffsetYDp(context: Context, value: Float) =
        putFormFloat(
            context,
            ZgSettingsKeys.KEYBOARD_OFFSET_Y_DP,
            value.coerceIn(0f, MAX_KEYBOARD_OFFSET_Y_DP),
        )

    /** 悬浮键盘开关。 */
    fun floatingKeyboardEnabled(context: Context): Boolean =
        formBoolean(context, ZgSettingsKeys.FLOATING_ENABLED, DEFAULT_FLOATING_ENABLED)

    fun setFloatingKeyboardEnabled(context: Context, value: Boolean) =
        putFormBoolean(context, ZgSettingsKeys.FLOATING_ENABLED, value)

    /** 悬浮键盘占屏幕宽度的比例。 */
    fun floatingWidthScale(context: Context): Float =
        formFloat(context, ZgSettingsKeys.FLOATING_WIDTH_SCALE, DEFAULT_FLOATING_WIDTH_SCALE)
            .coerceIn(MIN_FLOATING_WIDTH_SCALE, 1f)

    fun setFloatingWidthScale(context: Context, value: Float) =
        putFormFloat(
            context,
            ZgSettingsKeys.FLOATING_WIDTH_SCALE,
            value.coerceIn(MIN_FLOATING_WIDTH_SCALE, 1f),
        )

    /** 悬浮键盘的键高。 */
    fun floatingKeyHeightDp(context: Context): Float =
        formFloat(context, ZgSettingsKeys.FLOATING_KEY_HEIGHT_DP, DEFAULT_FLOATING_KEY_HEIGHT_DP)
            .coerceIn(MIN_FLOATING_KEY_HEIGHT_DP, MAX_FLOATING_KEY_HEIGHT_DP)

    fun setFloatingKeyHeightDp(context: Context, value: Float) =
        putFormFloat(
            context,
            ZgSettingsKeys.FLOATING_KEY_HEIGHT_DP,
            value.coerceIn(MIN_FLOATING_KEY_HEIGHT_DP, MAX_FLOATING_KEY_HEIGHT_DP),
        )

    /** 悬浮键盘中线相对屏幕中线的水平位移。 */
    fun floatingOffsetXDp(context: Context): Float =
        formFloat(context, ZgSettingsKeys.FLOATING_OFFSET_X_DP, DEFAULT_FLOATING_OFFSET_X_DP)

    fun setFloatingOffsetXDp(context: Context, value: Float) =
        putFormFloat(context, ZgSettingsKeys.FLOATING_OFFSET_X_DP, value)

    /** 悬浮键盘离屏幕底边的上移距离。 */
    fun floatingOffsetYDp(context: Context): Float =
        formFloat(context, ZgSettingsKeys.FLOATING_OFFSET_Y_DP, DEFAULT_FLOATING_OFFSET_Y_DP)
            .coerceAtLeast(0f)

    fun setFloatingOffsetYDp(context: Context, value: Float) =
        putFormFloat(context, ZgSettingsKeys.FLOATING_OFFSET_Y_DP, value.coerceAtLeast(0f))

    /** 单手模式开关。 */
    fun oneHandedEnabled(context: Context): Boolean =
        formBoolean(context, ZgSettingsKeys.ONE_HANDED_ENABLED, DEFAULT_ONE_HANDED_ENABLED)

    fun setOneHandedEnabled(context: Context, value: Boolean) =
        putFormBoolean(context, ZgSettingsKeys.ONE_HANDED_ENABLED, value)

    /** 单手模式是否靠右摆放（true 靠右，false 靠左）。 */
    fun oneHandedRight(context: Context): Boolean =
        formBoolean(context, ZgSettingsKeys.ONE_HANDED_RIGHT, DEFAULT_ONE_HANDED_RIGHT)

    fun setOneHandedRight(context: Context, value: Boolean) =
        putFormBoolean(context, ZgSettingsKeys.ONE_HANDED_RIGHT, value)

    /** 单手模式键盘宽度占可用屏幕宽度的比例。 */
    fun oneHandedWidthScale(context: Context): Float =
        formFloat(context, ZgSettingsKeys.ONE_HANDED_WIDTH_SCALE, DEFAULT_ONE_HANDED_WIDTH_SCALE)
            .coerceIn(MIN_ONE_HANDED_WIDTH_SCALE, MAX_ONE_HANDED_WIDTH_SCALE)

    fun setOneHandedWidthScale(context: Context, value: Float) =
        putFormFloat(
            context,
            ZgSettingsKeys.ONE_HANDED_WIDTH_SCALE,
            value.coerceIn(MIN_ONE_HANDED_WIDTH_SCALE, MAX_ONE_HANDED_WIDTH_SCALE),
        )

    fun splitEnabled(context: Context): Boolean =
        formBoolean(context, ZgSettingsKeys.SPLIT_ENABLED, DEFAULT_SPLIT_ENABLED)

    fun setSplitEnabled(context: Context, value: Boolean) =
        putFormBoolean(context, ZgSettingsKeys.SPLIT_ENABLED, value)

    /** 分体中缝宽度，负值表示按设备推算。 */
    fun splitGapDp(context: Context): Float =
        formFloat(context, ZgSettingsKeys.SPLIT_GAP_DP, DEFAULT_SPLIT_GAP_DP)
            .coerceIn(-1f, MAX_SPLIT_GAP_DP)

    fun setSplitGapDp(context: Context, value: Float) =
        putFormFloat(context, ZgSettingsKeys.SPLIT_GAP_DP, value.coerceIn(-1f, MAX_SPLIT_GAP_DP))

    /** 分体左右两半共用的宽度比例。 */
    fun splitScale(context: Context): Float {
        val prefs = prefs(context)
        val formKey = formKey(context, ZgSettingsKeys.SPLIT_SCALE)
        if (prefs.contains(formKey)) {
            return prefs.getFloat(formKey, DEFAULT_SPLIT_SCALE).coerceIn(MIN_SPLIT_SCALE, 1f)
        }
        if (prefs.contains(ZgSettingsKeys.SPLIT_SCALE)) {
            return formFloat(context, ZgSettingsKeys.SPLIT_SCALE, DEFAULT_SPLIT_SCALE)
                .coerceIn(MIN_SPLIT_SCALE, 1f)
        }
        // 旧版左右两个比例取平均，写到新键上作为初值。
        val left = prefs.getFloat(ZgSettingsKeys.SPLIT_LEFT_SCALE_LEGACY, DEFAULT_SPLIT_SCALE)
        val right = prefs.getFloat(ZgSettingsKeys.SPLIT_RIGHT_SCALE_LEGACY, DEFAULT_SPLIT_SCALE)
        val migrated = ((left + right) / 2f).coerceIn(MIN_SPLIT_SCALE, 1f)
        putFormFloat(context, ZgSettingsKeys.SPLIT_SCALE, migrated)
        return migrated
    }

    fun setSplitScale(context: Context, value: Float) =
        putFormFloat(context, ZgSettingsKeys.SPLIT_SCALE, value.coerceIn(MIN_SPLIT_SCALE, 1f))

    /** 分体两半外侧到屏幕边缘的留白，左右共用。 */
    fun splitMarginDp(context: Context): Float =
        formFloat(context, ZgSettingsKeys.SPLIT_MARGIN_DP, DEFAULT_SPLIT_MARGIN_DP)
            .coerceIn(0f, MAX_SPLIT_MARGIN_DP)

    fun setSplitMarginDp(context: Context, value: Float) =
        putFormFloat(
            context,
            ZgSettingsKeys.SPLIT_MARGIN_DP,
            value.coerceIn(0f, MAX_SPLIT_MARGIN_DP),
        )

    fun inputLayout(context: Context): String =
        getString(context, ZgSettingsKeys.INPUT_LAYOUT, "qwerty")

    fun setInputLayout(context: Context, value: String) =
        putString(context, ZgSettingsKeys.INPUT_LAYOUT, value)

    /** 九格式键盘分体时数字键盘那一半在左，中缝里的切换键换边后记在这里。 */
    fun nineSplitNumbersLeft(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.NINE_SPLIT_NUMBERS_LEFT, true)

    fun setNineSplitNumbersLeft(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.NINE_SPLIT_NUMBERS_LEFT, value)

    fun doublePinyin(context: Context): String =
        getString(context, ZgSettingsKeys.DOUBLE_PINYIN, "none")

    fun setDoublePinyin(context: Context, value: String) =
        putString(context, ZgSettingsKeys.DOUBLE_PINYIN, value)

    /** 上次用过的双拼方案，只认三个双拼方案，没记录过按小鹤算。 */
    fun lastDoublePinyin(context: Context): String {
        val value = getString(context, ZgSettingsKeys.LAST_DOUBLE_PINYIN, DOUBLE_PINYIN_XIAOHE)
        return if (value in DOUBLE_PINYIN_SCHEMES) value else DOUBLE_PINYIN_XIAOHE
    }

    fun setLastDoublePinyin(context: Context, value: String) =
        putString(
            context,
            ZgSettingsKeys.LAST_DOUBLE_PINYIN,
            if (value in DOUBLE_PINYIN_SCHEMES) value else DOUBLE_PINYIN_XIAOHE,
        )

    /** 键盘当前语言。 */
    fun inputLanguage(context: Context): String {
        val value = getString(context, ZgSettingsKeys.INPUT_LANGUAGE, LANGUAGE_CHINESE)
        return if (value in SUPPORTED_LANGUAGES) value else LANGUAGE_CHINESE
    }

    fun setInputLanguage(context: Context, value: String) =
        putString(
            context,
            ZgSettingsKeys.INPUT_LANGUAGE,
            if (value in SUPPORTED_LANGUAGES) value else LANGUAGE_CHINESE,
        )

    /** 键盘已启用的语言。 */
    fun enabledLanguages(context: Context): Set<String> {
        val raw = getString(
            context,
            ZgSettingsKeys.ENABLED_LANGUAGES,
            "$LANGUAGE_CHINESE,$LANGUAGE_ENGLISH",
        )
        val parsed = raw.split(',').map { it.trim() }.filter { it in SUPPORTED_LANGUAGES }.toSet()
        return if (parsed.isEmpty()) setOf(LANGUAGE_CHINESE) else parsed
    }

    fun setEnabledLanguages(context: Context, values: Set<String>) {
        val ordered = SUPPORTED_LANGUAGES.filter { it in values }
        putString(
            context,
            ZgSettingsKeys.ENABLED_LANGUAGES,
            ordered.ifEmpty { listOf(LANGUAGE_CHINESE) }.joinToString(","),
        )
    }

    /** 语言键的切换方式。 */
    fun languageSwitchMode(context: Context): String {
        val value = getString(context, ZgSettingsKeys.LANGUAGE_SWITCH_MODE, LANGUAGE_SWITCH_ALL)
        return if (value == LANGUAGE_SWITCH_PAIR) LANGUAGE_SWITCH_PAIR else LANGUAGE_SWITCH_ALL
    }

    fun setLanguageSwitchMode(context: Context, value: String) =
        putString(
            context,
            ZgSettingsKeys.LANGUAGE_SWITCH_MODE,
            if (value == LANGUAGE_SWITCH_PAIR) LANGUAGE_SWITCH_PAIR else LANGUAGE_SWITCH_ALL,
        )

    /** 双语言循环使用的两种语言，按用户选定的顺序返回。 */
    fun languagePair(context: Context): List<String> {
        val enabled = SUPPORTED_LANGUAGES.filter { it in enabledLanguages(context) }
        val raw = getString(context, ZgSettingsKeys.LANGUAGE_PAIR, "")
        val picked = raw.split(',').map { it.trim() }.filter { it in enabled }.distinct()
        return (picked + enabled).distinct().take(2)
    }

    fun setLanguagePair(context: Context, values: List<String>) {
        val enabled = SUPPORTED_LANGUAGES.filter { it in enabledLanguages(context) }
        val picked = values.filter { it in enabled }.distinct().take(2)
        putString(
            context,
            ZgSettingsKeys.LANGUAGE_PAIR,
            (picked + enabled).distinct().take(2).joinToString(","),
        )
    }

    /** 英文键盘是否处于单词补全模式。 */
    fun englishWordMode(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.ENGLISH_WORD_MODE, DEFAULT_ENGLISH_WORD_MODE)

    fun setEnglishWordMode(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.ENGLISH_WORD_MODE, value)

    /** 英文键盘切换或句首时是否自动开启首字母大写，默认关闭。 */
    fun englishAutoCapitalize(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.ENGLISH_AUTO_CAPITALIZE, DEFAULT_ENGLISH_AUTO_CAPITALIZE)

    fun setEnglishAutoCapitalize(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.ENGLISH_AUTO_CAPITALIZE, value)

    fun correctionEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.CORRECTION_ENABLED, DEFAULT_CORRECTION_ENABLED)

    fun setCorrectionEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.CORRECTION_ENABLED, value)

    fun correctionStrength(context: Context): CorrectionStrength =
        CorrectionStrength.of(getString(context, ZgSettingsKeys.CORRECTION_STRENGTH, DEFAULT_CORRECTION_STRENGTH))

    fun setCorrectionStrength(context: Context, value: CorrectionStrength) =
        putString(context, ZgSettingsKeys.CORRECTION_STRENGTH, value.id)

    fun correctionNeighborEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.CORRECTION_NEIGHBOR_ENABLED, DEFAULT_CORRECTION_NEIGHBOR_ENABLED)

    fun setCorrectionNeighborEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.CORRECTION_NEIGHBOR_ENABLED, value)

    fun correctionTranspositionEnabled(context: Context): Boolean =
        getBoolean(
            context,
            ZgSettingsKeys.CORRECTION_TRANSPOSITION_ENABLED,
            DEFAULT_CORRECTION_TRANSPOSITION_ENABLED,
        )

    fun setCorrectionTranspositionEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.CORRECTION_TRANSPOSITION_ENABLED, value)

    fun correctionExtraEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.CORRECTION_EXTRA_ENABLED, DEFAULT_CORRECTION_EXTRA_ENABLED)

    fun setCorrectionExtraEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.CORRECTION_EXTRA_ENABLED, value)

    fun correctionOmissionEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.CORRECTION_OMISSION_ENABLED, DEFAULT_CORRECTION_OMISSION_ENABLED)

    fun setCorrectionOmissionEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.CORRECTION_OMISSION_ENABLED, value)

    fun fuzzyPinyinEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.FUZZY_PINYIN_ENABLED, DEFAULT_FUZZY_PINYIN_ENABLED)

    fun setFuzzyPinyinEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.FUZZY_PINYIN_ENABLED, value)

    /** 单独开启的模糊音规则 id；没存过时一组都不勾。 */
    fun fuzzyPinyinRules(context: Context): Set<String> {
        val prefs = prefs(context)
        if (!prefs.contains(ZgSettingsKeys.FUZZY_PINYIN_RULES)) return FuzzyPinyinRules.DEFAULT_IDS
        val raw = prefs.getString(ZgSettingsKeys.FUZZY_PINYIN_RULES, "").orEmpty()
        return FuzzyPinyinRules.normalize(raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet())
    }

    fun setFuzzyPinyinRules(context: Context, values: Set<String>) =
        putString(
            context,
            ZgSettingsKeys.FUZZY_PINYIN_RULES,
            FuzzyPinyinRules.normalize(values).joinToString(","),
        )

    /** 全拼简拼开关，默认开启。 */
    fun fullPinyinAbbrevEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.FULL_PINYIN_ABBREV, DEFAULT_FULL_PINYIN_ABBREV)

    fun setFullPinyinAbbrevEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.FULL_PINYIN_ABBREV, value)

    /** 双拼简拼开关，默认关闭。 */
    fun doublePinyinAbbrevEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.DOUBLE_PINYIN_ABBREV, DEFAULT_DOUBLE_PINYIN_ABBREV)

    fun setDoublePinyinAbbrevEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.DOUBLE_PINYIN_ABBREV, value)

    /** 按当前是否为双拼方案读取对应的简拼开关状态。 */
    fun pinyinAbbrevEnabledFor(context: Context, doublePinyin: Boolean): Boolean =
        if (doublePinyin) doublePinyinAbbrevEnabled(context) else fullPinyinAbbrevEnabled(context)

    /** 按当前是否为双拼方案写入对应的简拼开关状态。 */
    fun setPinyinAbbrevEnabledFor(context: Context, doublePinyin: Boolean, value: Boolean) {
        if (doublePinyin) {
            setDoublePinyinAbbrevEnabled(context, value)
        } else {
            setFullPinyinAbbrevEnabled(context, value)
        }
    }

    /** 当前选中的中文语法模型 id（builtin / wanxiang_lts）。 */
    fun grammarModel(context: Context): String =
        GrammarModelId.of(getString(context, ZgSettingsKeys.GRAMMAR_MODEL, DEFAULT_GRAMMAR_MODEL)).code

    fun setGrammarModel(context: Context, value: String) =
        putString(context, ZgSettingsKeys.GRAMMAR_MODEL, GrammarModelId.of(value).code)

    /** 外置语法模型文件变更序号，下载或删除后递增。 */
    fun grammarModelRevision(context: Context): Long =
        prefs(context).getLong(ZgSettingsKeys.GRAMMAR_MODEL_REVISION, 0L)

    fun bumpGrammarModelRevision(context: Context) {
        val next = grammarModelRevision(context) + 1L
        prefs(context).edit().putLong(ZgSettingsKeys.GRAMMAR_MODEL_REVISION, next).apply()
    }

    /** 「猜你想打」独立开关。 */
    fun sentenceGuessEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.SENTENCE_GUESS_ENABLED, DEFAULT_SENTENCE_GUESS_ENABLED)

    fun setSentenceGuessEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.SENTENCE_GUESS_ENABLED, value)

    /** 「猜你想打」模型文件变更序号，下载或删除后递增。 */
    fun sentenceGuessModelRevision(context: Context): Long =
        prefs(context).getLong(ZgSettingsKeys.SENTENCE_GUESS_MODEL_REVISION, 0L)

    fun bumpSentenceGuessModelRevision(context: Context) {
        val next = sentenceGuessModelRevision(context) + 1L
        prefs(context).edit().putLong(ZgSettingsKeys.SENTENCE_GUESS_MODEL_REVISION, next).apply()
    }

    /** emoji 拼写候选开关。 */
    fun emojiSpellEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.EMOJI_SPELL_ENABLED, DEFAULT_EMOJI_SPELL_ENABLED)

    fun setEmojiSpellEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.EMOJI_SPELL_ENABLED, value)

    /** 简繁切换开关。 */
    fun traditionalEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.TRADITIONAL_ENABLED, DEFAULT_TRADITIONAL_ENABLED)

    fun setTraditionalEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.TRADITIONAL_ENABLED, value)

    /** 中英混输开关。 */
    fun mixedInputEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.MIXED_INPUT_ENABLED, DEFAULT_MIXED_INPUT_ENABLED)

    fun setMixedInputEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.MIXED_INPUT_ENABLED, value)

    /** 中英数字自动空格（盘古之白）开关，默认关闭。 */
    fun panguAutoSpaceEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.PANGU_AUTO_SPACE, DEFAULT_PANGU_AUTO_SPACE)

    fun setPanguAutoSpaceEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.PANGU_AUTO_SPACE, value)

    /** 生僻字候选开关。 */
    fun rareCharsEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.RARE_CHARS_ENABLED, DEFAULT_RARE_CHARS_ENABLED)

    fun setRareCharsEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.RARE_CHARS_ENABLED, value)

    /** 分词键开关。 */
    fun shiftSeparatorEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.SHIFT_SEPARATOR_ENABLED, DEFAULT_SHIFT_SEPARATOR_ENABLED)

    fun setShiftSeparatorEnabled(context: Context, value: Boolean) {
        // 关掉分词键等于「在 Shift 上滑动分词」，与键盘手写、滑行输入互斥
        if (!value && keyboardHandwriting(context)) {
            setKeyboardHandwriting(context, false)
        }
        if (!value && glideTyping(context)) {
            disableGlideTyping(context, restoreHandwriting = false)
        }
        putBoolean(context, ZgSettingsKeys.SHIFT_SEPARATOR_ENABLED, value)
    }

    /** 算式计算开关。 */
    fun formulaCalcEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.FORMULA_CALC_ENABLED, DEFAULT_FORMULA_CALC_ENABLED)

    fun setFormulaCalcEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.FORMULA_CALC_ENABLED, value)

    /** 邮箱后缀补全开关。 */
    fun emailSuffixEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.EMAIL_SUFFIX_ENABLED, DEFAULT_EMAIL_SUFFIX_ENABLED)

    fun setEmailSuffixEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.EMAIL_SUFFIX_ENABLED, value)

    /** 上一次预热完成的版本号，0 表示还没跑过。 */
    fun lastWarmedVersion(context: Context): Int = getInt(context, ZgSettingsKeys.LAST_WARMED_VERSION, 0)

    fun setLastWarmedVersion(context: Context, value: Int) =
        putInt(context, ZgSettingsKeys.LAST_WARMED_VERSION, value)

    /** 手写停笔时长，按 100ms 取整。 */
    fun handwritingPauseMs(context: Context): Int {
        val value = getInt(context, ZgSettingsKeys.HANDWRITING_PAUSE_MS, DEFAULT_HANDWRITING_PAUSE_MS)
        return normalizeHandwritingPause(value)
    }

    fun setHandwritingPauseMs(context: Context, value: Int) =
        putInt(context, ZgSettingsKeys.HANDWRITING_PAUSE_MS, normalizeHandwritingPause(value))

    private fun normalizeHandwritingPause(value: Int): Int {
        val clamped = value.coerceIn(MIN_HANDWRITING_PAUSE_MS, MAX_HANDWRITING_PAUSE_MS)
        return (clamped / 100) * 100
    }

    /** 手写候选标拼音读音开关。 */
    fun handwritingReadings(context: Context): Boolean =
        getBoolean(
            context,
            ZgSettingsKeys.HANDWRITING_READINGS,
            DEFAULT_HANDWRITING_READINGS,
        )

    fun setHandwritingReadings(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.HANDWRITING_READINGS, value)

    /** 手写边写边显示开关。 */
    fun handwritingLivePreview(context: Context): Boolean =
        getBoolean(
            context,
            ZgSettingsKeys.HANDWRITING_LIVE_PREVIEW,
            DEFAULT_HANDWRITING_LIVE_PREVIEW,
        )

    fun setHandwritingLivePreview(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.HANDWRITING_LIVE_PREVIEW, value)

    /** 全键盘书写开关。 */
    fun handwritingFullKeyboard(context: Context): Boolean =
        getBoolean(
            context,
            ZgSettingsKeys.HANDWRITING_FULL_KEYBOARD,
            DEFAULT_HANDWRITING_FULL_KEYBOARD,
        )

    fun setHandwritingFullKeyboard(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.HANDWRITING_FULL_KEYBOARD, value)

    /** 叠字连写开关。 */
    fun handwritingOverlapWrite(context: Context): Boolean =
        getBoolean(
            context,
            ZgSettingsKeys.HANDWRITING_OVERLAP_WRITE,
            DEFAULT_HANDWRITING_OVERLAP_WRITE,
        )

    fun setHandwritingOverlapWrite(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.HANDWRITING_OVERLAP_WRITE, value)

    /** 手写识别引擎模式（fusion / ppocrv5 / ochwpro）。 */
    fun handwritingEngineMode(context: Context): String =
        getString(context, ZgSettingsKeys.HANDWRITING_ENGINE_MODE, DEFAULT_HANDWRITING_ENGINE_MODE)

    fun setHandwritingEngineMode(context: Context, value: String) =
        putString(context, ZgSettingsKeys.HANDWRITING_ENGINE_MODE, value)

    /** 键盘手写开关：开启后在普通键盘上直接滑动即可手写，与滑动触发的功能互斥。 */
    fun keyboardHandwriting(context: Context): Boolean =
        getBoolean(
            context,
            ZgSettingsKeys.KEYBOARD_HANDWRITING,
            DEFAULT_KEYBOARD_HANDWRITING,
        )

    fun setKeyboardHandwriting(context: Context, value: Boolean) {
        val current = keyboardHandwriting(context)
        if (value) {
            if (glideTyping(context)) {
                disableGlideTyping(context, restoreHandwriting = false)
            }
            if (!current) {
                val snapshot = listOf(
                    quickPunctuationSwipe(context).code,
                    cursorMoveMode(context).code,
                    backspaceClearPreedit(context).toString(),
                    backspaceFastDelete(context).toString(),
                    quickClearInputEnabled(context).toString(),
                    shiftSeparatorEnabled(context).toString(),
                ).joinToString(",")
                putString(context, ZgSettingsKeys.KEYBOARD_HANDWRITING_SAVED_SWIPES, snapshot)
            }
            putBoolean(context, ZgSettingsKeys.KEYBOARD_HANDWRITING, true)
            // 键盘手写与所有需要通过滑动触发的功能互斥
            putString(context, ZgSettingsKeys.QUICK_PUNCTUATION_SWIPE, QuickPunctuation.Swipe.OFF.code)
            if (cursorMoveMode(context) == CursorMoveMode.SWIPE) {
                val fallback = if (getBoolean(context, ZgSettingsKeys.VOICE_SPACE_LONG_PRESS, DEFAULT_VOICE_SPACE_LONG_PRESS)) {
                    CursorMoveMode.TWO_FINGER
                } else {
                    CursorMoveMode.SPACE
                }
                putString(context, ZgSettingsKeys.CURSOR_MOVE_MODE, fallback.code)
            }
            putBoolean(context, ZgSettingsKeys.BACKSPACE_CLEAR_PREEDIT, false)
            putBoolean(context, ZgSettingsKeys.BACKSPACE_FAST_DELETE, false)
            putBoolean(context, ZgSettingsKeys.QUICK_CLEAR_INPUT_ENABLED, false)
            putBoolean(context, ZgSettingsKeys.SHIFT_SEPARATOR_ENABLED, true)
        } else {
            putBoolean(context, ZgSettingsKeys.KEYBOARD_HANDWRITING, false)
            val saved = getString(context, ZgSettingsKeys.KEYBOARD_HANDWRITING_SAVED_SWIPES, "")
            if (saved.isNotEmpty()) {
                putString(context, ZgSettingsKeys.KEYBOARD_HANDWRITING_SAVED_SWIPES, "")
                val parts = saved.split(",")
                if (parts.size >= 6) {
                    val swipe = QuickPunctuation.Swipe.of(parts[0])
                    var cursor = CursorMoveMode.of(parts[1])
                    if (cursor == CursorMoveMode.SPACE &&
                        getBoolean(context, ZgSettingsKeys.VOICE_SPACE_LONG_PRESS, DEFAULT_VOICE_SPACE_LONG_PRESS)
                    ) {
                        cursor = CursorMoveMode.SWIPE
                    }
                    putString(context, ZgSettingsKeys.QUICK_PUNCTUATION_SWIPE, swipe.code)
                    putString(context, ZgSettingsKeys.CURSOR_MOVE_MODE, cursor.code)
                    putBoolean(context, ZgSettingsKeys.BACKSPACE_CLEAR_PREEDIT, parts[2].toBoolean())
                    putBoolean(context, ZgSettingsKeys.BACKSPACE_FAST_DELETE, parts[3].toBoolean())
                    putBoolean(context, ZgSettingsKeys.QUICK_CLEAR_INPUT_ENABLED, parts[4].toBoolean())
                    putBoolean(context, ZgSettingsKeys.SHIFT_SEPARATOR_ENABLED, parts[5].toBoolean())
                }
            }
        }
    }

    /** 滑行输入开关：开启后在键盘上滑动经过按键自动拼词，禁用其他键盘滑动功能但保留退格手势。 */
    fun glideTyping(context: Context): Boolean =
        getBoolean(
            context,
            ZgSettingsKeys.GLIDE_TYPING,
            DEFAULT_GLIDE_TYPING,
        )

    fun setGlideTyping(context: Context, value: Boolean) {
        if (value) {
            val current = glideTyping(context)
            val hadHandwriting = keyboardHandwriting(context)
            if (hadHandwriting) {
                setKeyboardHandwriting(context, false)
            }
            if (!current) {
                val snapshot = listOf(
                    quickPunctuationSwipe(context).code,
                    cursorMoveMode(context).code,
                    shiftSeparatorEnabled(context).toString(),
                    hadHandwriting.toString(),
                ).joinToString(",")
                putString(context, ZgSettingsKeys.GLIDE_TYPING_SAVED_SWIPES, snapshot)
            }
            putBoolean(context, ZgSettingsKeys.GLIDE_TYPING, true)
            putString(context, ZgSettingsKeys.QUICK_PUNCTUATION_SWIPE, QuickPunctuation.Swipe.OFF.code)
            if (cursorMoveMode(context) == CursorMoveMode.SWIPE) {
                val fallback = if (getBoolean(context, ZgSettingsKeys.VOICE_SPACE_LONG_PRESS, DEFAULT_VOICE_SPACE_LONG_PRESS)) {
                    CursorMoveMode.TWO_FINGER
                } else {
                    CursorMoveMode.SPACE
                }
                putString(context, ZgSettingsKeys.CURSOR_MOVE_MODE, fallback.code)
            }
            putBoolean(context, ZgSettingsKeys.SHIFT_SEPARATOR_ENABLED, true)
        } else {
            disableGlideTyping(context, restoreHandwriting = true)
        }
    }

    private fun disableGlideTyping(context: Context, restoreHandwriting: Boolean) {
        putBoolean(context, ZgSettingsKeys.GLIDE_TYPING, false)
        val saved = getString(context, ZgSettingsKeys.GLIDE_TYPING_SAVED_SWIPES, "")
        if (saved.isNotEmpty()) {
            putString(context, ZgSettingsKeys.GLIDE_TYPING_SAVED_SWIPES, "")
            val parts = saved.split(",")
            if (parts.size >= 3) {
                val swipe = QuickPunctuation.Swipe.of(parts[0])
                var cursor = CursorMoveMode.of(parts[1])
                if (cursor == CursorMoveMode.SPACE &&
                    getBoolean(context, ZgSettingsKeys.VOICE_SPACE_LONG_PRESS, DEFAULT_VOICE_SPACE_LONG_PRESS)
                ) {
                    cursor = CursorMoveMode.SWIPE
                }
                putString(context, ZgSettingsKeys.QUICK_PUNCTUATION_SWIPE, swipe.code)
                putString(context, ZgSettingsKeys.CURSOR_MOVE_MODE, cursor.code)
                putBoolean(context, ZgSettingsKeys.SHIFT_SEPARATOR_ENABLED, parts[2].toBoolean())
                if (restoreHandwriting && parts.size >= 4 && parts[3].toBoolean()) {
                    setKeyboardHandwriting(context, true)
                }
            }
        }
    }

    /** 中文联想开关。 */
    fun chinesePredictionEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.CHINESE_PREDICTION_ENABLED, DEFAULT_CHINESE_PREDICTION_ENABLED)

    fun setChinesePredictionEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.CHINESE_PREDICTION_ENABLED, value)

    /** 英文联想开关。 */
    fun englishPredictionEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.ENGLISH_PREDICTION_ENABLED, DEFAULT_ENGLISH_PREDICTION_ENABLED)

    fun setEnglishPredictionEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.ENGLISH_PREDICTION_ENABLED, value)

    /** 空格上屏第一条联想候选的开关。 */
    fun predictionSpaceEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.PREDICTION_SPACE_ENABLED, DEFAULT_PREDICTION_SPACE_ENABLED)

    fun setPredictionSpaceEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.PREDICTION_SPACE_ENABLED, value)

    /** 实体键盘候选栏开关。 */
    fun hardwareKeyboardBarEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.HARDWARE_KEYBOARD_BAR_ENABLED, DEFAULT_HARDWARE_KEYBOARD_BAR_ENABLED)

    fun setHardwareKeyboardBarEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.HARDWARE_KEYBOARD_BAR_ENABLED, value)

    /** 实体键盘候选栏跟随光标悬浮。 */
    fun hardwareKeyboardBarFloating(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.HARDWARE_KEYBOARD_BAR_FLOATING, DEFAULT_HARDWARE_KEYBOARD_BAR_FLOATING)

    fun setHardwareKeyboardBarFloating(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.HARDWARE_KEYBOARD_BAR_FLOATING, value)

    /** 学习用户输入开关。 */
    fun learnUserInput(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.LEARN_USER_INPUT, DEFAULT_LEARN_USER_INPUT)

    fun setLearnUserInput(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.LEARN_USER_INPUT, value)

    /** 输入词可视化开关，关掉后不记词频也不画词云。 */
    fun typingWordsEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.TYPING_WORDS_ENABLED, DEFAULT_TYPING_WORDS_ENABLED)

    fun setTypingWordsEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.TYPING_WORDS_ENABLED, value)

    /** 剪贴板历史条数上限，只认可选档位，其余值回落默认。 */
    fun clipboardHistoryLimit(context: Context): Int =
        getInt(context, ZgSettingsKeys.CLIPBOARD_HISTORY_LIMIT, DEFAULT_CLIPBOARD_HISTORY_LIMIT)
            .takeIf { it in CLIPBOARD_HISTORY_LIMIT_OPTIONS } ?: DEFAULT_CLIPBOARD_HISTORY_LIMIT

    fun setClipboardHistoryLimit(context: Context, value: Int) =
        putInt(context, ZgSettingsKeys.CLIPBOARD_HISTORY_LIMIT, value)

    /** 工具条最左边那颗默认画应用封面图标（七七头像），可在外观页工具栏分段自定义替换。 */
    @Suppress("UNUSED_PARAMETER")
    fun toolbarAppIcon(context: Context): Boolean = true

    /** 设置页液态玻璃开关，默认关。 */
    fun liquidGlassEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.LIQUID_GLASS_ENABLED, DEFAULT_LIQUID_GLASS_ENABLED)

    fun setLiquidGlassEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.LIQUID_GLASS_ENABLED, value)

    /** 今日输入记录开关，关掉后不再记字数、速度、按键数与退格数。 */
    fun typingTodayEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.TYPING_TODAY_ENABLED, DEFAULT_TYPING_TODAY_ENABLED)

    fun setTypingTodayEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.TYPING_TODAY_ENABLED, value)

    /** 输入分析记录开关，关掉后不再记按键次数、落点与改错。 */
    fun typingAnalysisEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.TYPING_ANALYSIS_ENABLED, DEFAULT_TYPING_ANALYSIS_ENABLED)

    fun setTypingAnalysisEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.TYPING_ANALYSIS_ENABLED, value)

    /** 引导页是否已经走完一遍。 */
    fun onboardingDone(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.ONBOARDING_DONE, DEFAULT_ONBOARDING_DONE)

    fun setOnboardingDone(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.ONBOARDING_DONE, value)

    /** 上滑快捷标点的自定义文本，空串表示全部用默认值。 */
    fun quickPunctuation(context: Context): String =
        getString(context, ZgSettingsKeys.QUICK_PUNCTUATION, "")

    fun setQuickPunctuation(context: Context, value: String) =
        putString(context, ZgSettingsKeys.QUICK_PUNCTUATION, value)

    /** 26 键快捷标点是上滑、下滑还是关闭。 */
    fun quickPunctuationSwipe(context: Context): QuickPunctuation.Swipe =
        QuickPunctuation.Swipe.of(getString(context, ZgSettingsKeys.QUICK_PUNCTUATION_SWIPE, ""))

    fun setQuickPunctuationSwipe(context: Context, value: QuickPunctuation.Swipe) {
        if (value != QuickPunctuation.Swipe.OFF && keyboardHandwriting(context)) {
            setKeyboardHandwriting(context, false)
        }
        if (value != QuickPunctuation.Swipe.OFF && glideTyping(context)) {
            disableGlideTyping(context, restoreHandwriting = false)
        }
        putString(context, ZgSettingsKeys.QUICK_PUNCTUATION_SWIPE, value.code)
    }

    /** 26 键快捷标点的触发距离，单位是一个键高。 */
    fun quickPunctuationFlickRatio(context: Context): Float =
        QuickPunctuation.flickRatio(
            getFloat(
                context,
                ZgSettingsKeys.QUICK_PUNCTUATION_FLICK_RATIO,
                DEFAULT_QUICK_PUNCTUATION_FLICK_RATIO,
            ),
        )

    fun setQuickPunctuationFlickRatio(context: Context, value: Float) =
        putFloat(context, ZgSettingsKeys.QUICK_PUNCTUATION_FLICK_RATIO, QuickPunctuation.flickRatio(value))

    /** 标点自动补全开关。 */
    fun autoPairPunctuation(context: Context): Boolean =
        getBoolean(
            context,
            ZgSettingsKeys.AUTO_PAIR_PUNCTUATION,
            DEFAULT_AUTO_PAIR_PUNCTUATION,
        )

    fun setAutoPairPunctuation(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.AUTO_PAIR_PUNCTUATION, value)

    /** 编辑区底行用哪套预设，九键不适用时回落经典。 */
    fun editRowPreset(context: Context): EditRowPreset =
        EditRowPreset.of(getString(context, ZgSettingsKeys.EDIT_ROW_PRESET, "")) ?: EditRowPreset.CLASSIC

    fun setEditRowPreset(context: Context, value: EditRowPreset) =
        putString(context, ZgSettingsKeys.EDIT_ROW_PRESET, value.code)

    /** 编辑区某套预设的排布，没存过时是出厂值。 */
    fun editRowLayout(context: Context, preset: EditRowPreset): EditRowLayout =
        EditRow.read(
            preset,
            getString(context, ZgSettingsKeys.editRowOrderKey(preset), ""),
            getString(context, ZgSettingsKeys.editRowWeightsKey(preset), ""),
        )

    /** 写回编辑区某套预设的排布。 */
    fun setEditRowLayout(context: Context, layout: EditRowLayout) = with(prefs(context).edit()) {
        putString(ZgSettingsKeys.editRowOrderKey(layout.preset), EditRow.encodeOrder(layout.order))
        putString(ZgSettingsKeys.editRowWeightsKey(layout.preset), EditRow.encodeWeights(layout.weights))
        apply()
    }

    /** 九键标点条的自定义文本，一行一个标点，空串表示用默认列表。 */
    fun ninePunctuation(context: Context): String =
        getString(context, ZgSettingsKeys.NINE_PUNCTUATION, "")

    fun setNinePunctuation(context: Context, value: String) =
        putString(context, ZgSettingsKeys.NINE_PUNCTUATION, value)

    /** 数字页左侧符号条的自定义文本，一行一个符号，空串表示用数学常用符号。 */
    fun numpadSymbols(context: Context): String =
        getString(context, ZgSettingsKeys.NUMPAD_SYMBOLS, "")

    fun setNumpadSymbols(context: Context, value: String) =
        putString(context, ZgSettingsKeys.NUMPAD_SYMBOLS, value)

    /** 快捷短语，一条存名称与内容两列，输入法面板与设置页共用。 */
    fun quickPhrases(context: Context): List<QuickPhrase> =
        QuickPhrases.decode(getString(context, ZgSettingsKeys.QUICK_PHRASES, ""))

    fun setQuickPhrases(context: Context, items: List<QuickPhrase>) =
        putString(context, ZgSettingsKeys.QUICK_PHRASES, QuickPhrases.encode(items))

    /** 打短语的名字就出内容。 */
    fun quickPhraseTypingEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.QUICK_PHRASE_TYPING, DEFAULT_QUICK_PHRASE_TYPING)

    fun setQuickPhraseTypingEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.QUICK_PHRASE_TYPING, value)

    /** 候选区工具栏中间摆的入口，没设过时是出厂那四个。 */
    fun toolBarTools(context: Context): List<String> =
        ToolBarShortcuts.decode(getString(context, ZgSettingsKeys.TOOLBAR_TOOLS, ""))

    fun setToolBarTools(context: Context, ids: List<String>) =
        putString(context, ZgSettingsKeys.TOOLBAR_TOOLS, ToolBarShortcuts.encode(ids))

    /** 移动光标的方式，键盘手势与设置页共用。 */
    fun cursorMoveMode(context: Context): CursorMoveMode =
        CursorMoveMode.of(getString(context, ZgSettingsKeys.CURSOR_MOVE_MODE, DEFAULT_CURSOR_MOVE_MODE.code))

    fun setCursorMoveMode(context: Context, value: CursorMoveMode) {
        if (value == CursorMoveMode.SWIPE && keyboardHandwriting(context)) {
            setKeyboardHandwriting(context, false)
        }
        if (value == CursorMoveMode.SWIPE && glideTyping(context)) {
            disableGlideTyping(context, restoreHandwriting = false)
        }
        putString(context, ZgSettingsKeys.CURSOR_MOVE_MODE, value.code)
        // 长按空格移光标与长按空格语音互斥
        if (value == CursorMoveMode.SPACE) {
            putBoolean(context, ZgSettingsKeys.VOICE_SPACE_LONG_PRESS, false)
        }
    }

    /** 任意键盘长按空格进入语音输入（与长按空格移动光标互斥）。 */
    fun voiceSpaceLongPress(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.VOICE_SPACE_LONG_PRESS, DEFAULT_VOICE_SPACE_LONG_PRESS) &&
            cursorMoveMode(context) != CursorMoveMode.SPACE

    fun setVoiceSpaceLongPress(context: Context, value: Boolean) {
        putBoolean(context, ZgSettingsKeys.VOICE_SPACE_LONG_PRESS, value)
        if (value && cursorMoveMode(context) == CursorMoveMode.SPACE) {
            val nextCursor = if (keyboardHandwriting(context) || glideTyping(context)) {
                CursorMoveMode.TWO_FINGER
            } else {
                CursorMoveMode.SWIPE
            }
            putString(context, ZgSettingsKeys.CURSOR_MOVE_MODE, nextCursor.code)
        }
    }

    /** 语音识别模式（含 online_api）。 */
    fun voiceEngineMode(context: Context): String =
        getString(context, ZgSettingsKeys.VOICE_ENGINE_MODE, DEFAULT_VOICE_ENGINE_MODE)

    fun setVoiceEngineMode(context: Context, value: String) {
        putString(context, ZgSettingsKeys.VOICE_ENGINE_MODE, value)
        if (value != dev.yunluo.zheguang.speech.SpeechEngineMode.ONLINE_API.code) {
            putString(context, ZgSettingsKeys.VOICE_OFFLINE_ENGINE_MODE, value)
        }
    }

    fun voiceOfflineEngineMode(context: Context): String {
        val saved = getString(context, ZgSettingsKeys.VOICE_OFFLINE_ENGINE_MODE, "")
        if (saved.isNotEmpty() && saved != dev.yunluo.zheguang.speech.SpeechEngineMode.ONLINE_API.code) {
            return saved
        }
        val current = voiceEngineMode(context)
        return if (current != dev.yunluo.zheguang.speech.SpeechEngineMode.ONLINE_API.code) {
            current
        } else {
            DEFAULT_VOICE_ENGINE_MODE
        }
    }

    fun voiceDenoiseEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.VOICE_DENOISE_ENABLED, DEFAULT_VOICE_DENOISE_ENABLED)

    fun setVoiceDenoiseEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.VOICE_DENOISE_ENABLED, value)

    fun voicePunctuationMode(context: Context): String {
        val raw = getString(context, ZgSettingsKeys.VOICE_PUNCTUATION_MODE, "")
        if (raw.isNotBlank()) {
            return dev.yunluo.zheguang.core.SpeechPunctuationMode.fromKey(raw).key
        }
        val sp = prefs(context)
        if (sp.contains(ZgSettingsKeys.VOICE_KEEP_PUNCTUATION)) {
            val keep = sp.getBoolean(ZgSettingsKeys.VOICE_KEEP_PUNCTUATION, true)
            return dev.yunluo.zheguang.core.SpeechPunctuationMode.fromLegacyKeepPunctuation(keep).key
        }
        return DEFAULT_VOICE_PUNCTUATION_MODE
    }

    fun setVoicePunctuationMode(context: Context, value: String) {
        val mode = dev.yunluo.zheguang.core.SpeechPunctuationMode.fromKey(value)
        putString(context, ZgSettingsKeys.VOICE_PUNCTUATION_MODE, mode.key)
        putBoolean(context, ZgSettingsKeys.VOICE_KEEP_PUNCTUATION, mode.legacyKeepPunctuation)
    }

    fun voiceCorrectionRules(context: Context): String =
        getString(context, ZgSettingsKeys.VOICE_CORRECTION_RULES, DEFAULT_VOICE_CORRECTION_RULES)

    fun setVoiceCorrectionRules(context: Context, value: String) =
        putString(context, ZgSettingsKeys.VOICE_CORRECTION_RULES, value)

    fun voiceOnlineProvider(context: Context): String =
        getString(context, ZgSettingsKeys.VOICE_ONLINE_PROVIDER, DEFAULT_VOICE_ONLINE_PROVIDER)

    fun setVoiceOnlineProvider(context: Context, value: String) =
        putString(context, ZgSettingsKeys.VOICE_ONLINE_PROVIDER, value)

    fun voiceOnlineApiKey(context: Context): String =
        getString(context, ZgSettingsKeys.VOICE_ONLINE_API_KEY, "")

    fun setVoiceOnlineApiKey(context: Context, value: String) =
        putString(context, ZgSettingsKeys.VOICE_ONLINE_API_KEY, value)

    fun voiceOnlineUrl(context: Context): String =
        getString(context, ZgSettingsKeys.VOICE_ONLINE_URL, DEFAULT_VOICE_ONLINE_URL)

    fun setVoiceOnlineUrl(context: Context, value: String) =
        putString(context, ZgSettingsKeys.VOICE_ONLINE_URL, value)

    fun voiceOnlineModel(context: Context): String =
        getString(context, ZgSettingsKeys.VOICE_ONLINE_MODEL, DEFAULT_VOICE_ONLINE_MODEL)

    fun setVoiceOnlineModel(context: Context, value: String) =
        putString(context, ZgSettingsKeys.VOICE_ONLINE_MODEL, value)

    fun voiceOnlineFormat(context: Context): String =
        getString(context, ZgSettingsKeys.VOICE_ONLINE_FORMAT, DEFAULT_VOICE_ONLINE_FORMAT)

    fun setVoiceOnlineFormat(context: Context, value: String) =
        putString(context, ZgSettingsKeys.VOICE_ONLINE_FORMAT, value)

    fun voiceOnlineJsonBody(context: Context): String =
        getString(context, ZgSettingsKeys.VOICE_ONLINE_JSON_BODY, DEFAULT_VOICE_ONLINE_JSON_BODY)

    fun setVoiceOnlineJsonBody(context: Context, value: String) =
        putString(context, ZgSettingsKeys.VOICE_ONLINE_JSON_BODY, value)

    fun voiceOnlineResponsePath(context: Context): String =
        getString(context, ZgSettingsKeys.VOICE_ONLINE_RESPONSE_PATH, DEFAULT_VOICE_ONLINE_RESPONSE_PATH)

    fun setVoiceOnlineResponsePath(context: Context, value: String) =
        putString(context, ZgSettingsKeys.VOICE_ONLINE_RESPONSE_PATH, value)

    fun voiceOnlinePrompt(context: Context): String =
        getString(context, ZgSettingsKeys.VOICE_ONLINE_PROMPT, "")

    fun setVoiceOnlinePrompt(context: Context, value: String) =
        putString(context, ZgSettingsKeys.VOICE_ONLINE_PROMPT, value)

    fun voiceOnlineVerifiedSig(context: Context): String =
        getString(context, ZgSettingsKeys.VOICE_ONLINE_VERIFIED_SIG, "")

    fun setVoiceOnlineVerifiedSig(context: Context, value: String) =
        putString(context, ZgSettingsKeys.VOICE_ONLINE_VERIFIED_SIG, value)

    fun voiceOnlineAsrConfig(context: Context): dev.yunluo.zheguang.speech.OnlineAsrConfig =
        dev.yunluo.zheguang.speech.OnlineAsrConfig(
            providerId = voiceOnlineProvider(context),
            url = voiceOnlineUrl(context),
            apiKey = voiceOnlineApiKey(context),
            model = voiceOnlineModel(context),
            format = dev.yunluo.zheguang.core.OnlineAsrRequestFormat.of(voiceOnlineFormat(context)),
            jsonBodyTemplate = voiceOnlineJsonBody(context),
            responsePath = voiceOnlineResponsePath(context),
            prompt = voiceOnlinePrompt(context),
        )

    fun voicePolishEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.VOICE_POLISH_ENABLED, DEFAULT_VOICE_POLISH_ENABLED)

    fun setVoicePolishEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.VOICE_POLISH_ENABLED, value)

    fun voicePolishProvider(context: Context): String {
        val raw = getString(context, ZgSettingsKeys.VOICE_POLISH_PROVIDER, DEFAULT_VOICE_POLISH_PROVIDER)
        return dev.yunluo.zheguang.core.VoicePolishProvider.of(raw).id
    }

    fun setVoicePolishProvider(context: Context, value: String) =
        putString(context, ZgSettingsKeys.VOICE_POLISH_PROVIDER, dev.yunluo.zheguang.core.VoicePolishProvider.of(value).id)

    fun voicePolishApiKey(
        context: Context,
        providerId: String = voicePolishProvider(context),
    ): String {
        val scoped = getString(context, ZgSettingsKeys.voicePolishApiKeyOf(providerId), "")
        if (scoped.isNotBlank()) return scoped
        val legacy = getString(context, ZgSettingsKeys.VOICE_POLISH_API_KEY, "")
        if (legacy.isBlank() || providerId != voicePolishProvider(context)) return ""
        return legacy
    }

    fun setVoicePolishApiKey(context: Context, providerId: String, value: String) =
        putString(context, ZgSettingsKeys.voicePolishApiKeyOf(providerId), value)

    fun voicePolishUrl(context: Context): String =
        getString(context, ZgSettingsKeys.VOICE_POLISH_URL, "")

    fun setVoicePolishUrl(context: Context, value: String) =
        putString(context, ZgSettingsKeys.VOICE_POLISH_URL, value)

    fun voicePolishModel(context: Context): String =
        getString(context, ZgSettingsKeys.VOICE_POLISH_MODEL, "")

    fun setVoicePolishModel(context: Context, value: String) =
        putString(context, ZgSettingsKeys.VOICE_POLISH_MODEL, value)

    fun voicePolishPreset(context: Context): String {
        val raw = getString(context, ZgSettingsKeys.VOICE_POLISH_PRESET, DEFAULT_VOICE_POLISH_PRESET)
        return dev.yunluo.zheguang.core.VoicePolishPreset.of(raw).id
    }

    fun setVoicePolishPreset(context: Context, value: String) =
        putString(context, ZgSettingsKeys.VOICE_POLISH_PRESET, dev.yunluo.zheguang.core.VoicePolishPreset.of(value).id)

    fun voicePolishCustomPrompt(context: Context): String =
        getString(context, ZgSettingsKeys.VOICE_POLISH_CUSTOM_PROMPT, DEFAULT_VOICE_POLISH_CUSTOM_PROMPT)

    fun setVoicePolishCustomPrompt(context: Context, value: String) =
        putString(context, ZgSettingsKeys.VOICE_POLISH_CUSTOM_PROMPT, value)

    fun voicePolishConfig(context: Context): dev.yunluo.zheguang.speech.VoicePolishConfig {
        val provider = dev.yunluo.zheguang.core.VoicePolishProvider.of(voicePolishProvider(context))
        return dev.yunluo.zheguang.speech.VoicePolishConfig(
            enabled = voicePolishEnabled(context),
            provider = provider,
            apiKey = voicePolishApiKey(context, provider.id),
            baseUrl = voicePolishUrl(context),
            model = voicePolishModel(context),
            preset = dev.yunluo.zheguang.core.VoicePolishPreset.of(voicePolishPreset(context)),
            customPrompt = voicePolishCustomPrompt(context),
        )
    }

    fun translateEngineMode(context: Context): String =
        getString(context, ZgSettingsKeys.TRANSLATE_ENGINE_MODE, DEFAULT_TRANSLATE_ENGINE_MODE)

    fun setTranslateEngineMode(context: Context, value: String) =
        putString(context, ZgSettingsKeys.TRANSLATE_ENGINE_MODE, value)

    fun translateFallbackOffline(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.TRANSLATE_FALLBACK_OFFLINE, DEFAULT_TRANSLATE_FALLBACK_OFFLINE)

    fun setTranslateFallbackOffline(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.TRANSLATE_FALLBACK_OFFLINE, value)

    fun translateSourceLang(context: Context): String =
        getString(context, ZgSettingsKeys.TRANSLATE_SOURCE_LANG, DEFAULT_TRANSLATE_SOURCE_LANG)

    fun setTranslateSourceLang(context: Context, value: String) =
        putString(context, ZgSettingsKeys.TRANSLATE_SOURCE_LANG, value)

    fun translateTargetLang(context: Context): String =
        getString(context, ZgSettingsKeys.TRANSLATE_TARGET_LANG, DEFAULT_TRANSLATE_TARGET_LANG)

    fun setTranslateTargetLang(context: Context, value: String) =
        putString(context, ZgSettingsKeys.TRANSLATE_TARGET_LANG, value)

    fun screenTranslateTargetLang(context: Context): String =
        getString(context, ZgSettingsKeys.SCREEN_TRANSLATE_TARGET_LANG, dev.yunluo.zheguang.core.TranslateLanguage.ZH.code)

    fun setScreenTranslateTargetLang(context: Context, value: String) =
        putString(context, ZgSettingsKeys.SCREEN_TRANSLATE_TARGET_LANG, value)

    const val DEFAULT_SCREEN_OCR_CLOUD_URL = ""

    fun screenOcrUseCloud(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.SCREEN_OCR_USE_CLOUD, false)

    fun setScreenOcrUseCloud(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.SCREEN_OCR_USE_CLOUD, value)

    fun screenOcrProvider(context: Context): String {
        val stored = getString(context, ZgSettingsKeys.SCREEN_OCR_PROVIDER, "")
        if (stored.isNotBlank()) return dev.yunluo.zheguang.core.CloudOcrProvider.of(stored).id
        val rawUrl = getString(context, ZgSettingsKeys.SCREEN_OCR_CLOUD_URL, "").trim()
        return if (rawUrl.isNotEmpty()) {
            dev.yunluo.zheguang.core.CloudOcrProvider.CUSTOM.id
        } else {
            dev.yunluo.zheguang.core.CloudOcrProvider.DEFAULT.id
        }
    }

    fun setScreenOcrProvider(context: Context, value: String) =
        putString(context, ZgSettingsKeys.SCREEN_OCR_PROVIDER, dev.yunluo.zheguang.core.CloudOcrProvider.of(value).id)

    fun screenOcrCloudUrl(context: Context): String =
        getString(context, ZgSettingsKeys.SCREEN_OCR_CLOUD_URL, DEFAULT_SCREEN_OCR_CLOUD_URL)

    fun setScreenOcrCloudUrl(context: Context, value: String) =
        putString(context, ZgSettingsKeys.SCREEN_OCR_CLOUD_URL, value)

    /** 当前实际生效的云端 OCR 接口地址；内置预设走编译期注入配置，未启用或未填写时返回 null 走本机 OCR。 */
    fun activeScreenOcrCloudUrl(context: Context): String? {
        if (!screenOcrUseCloud(context)) return null
        val provider = dev.yunluo.zheguang.core.CloudOcrProvider.of(screenOcrProvider(context))
        return if (provider.isBuiltIn) {
            provider.builtInUrl().trim().ifBlank { null }
        } else {
            screenOcrCloudUrl(context).trim().ifBlank { null }
        }
    }

    fun screenFloatingRight(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.SCREEN_FLOATING_RIGHT, true)

    fun setScreenFloatingRight(context: Context, right: Boolean) =
        putBoolean(context, ZgSettingsKeys.SCREEN_FLOATING_RIGHT, right)

    fun screenFloatingYRatio(context: Context): Float =
        getFloat(context, ZgSettingsKeys.SCREEN_FLOATING_Y_RATIO, 0.42f).coerceIn(0.08f, 0.88f)

    fun setScreenFloatingYRatio(context: Context, ratio: Float) =
        putFloat(context, ZgSettingsKeys.SCREEN_FLOATING_Y_RATIO, ratio.coerceIn(0.08f, 0.88f))

    fun translateOnlineProvider(context: Context): String =
        getString(context, ZgSettingsKeys.TRANSLATE_ONLINE_PROVIDER, DEFAULT_TRANSLATE_ONLINE_PROVIDER)

    fun setTranslateOnlineProvider(context: Context, value: String) =
        putString(context, ZgSettingsKeys.TRANSLATE_ONLINE_PROVIDER, value)

    /** 读取某个服务商自己的密钥；老版本那把全局密钥归给升级后第一次读到的服务商。 */
    fun translateOnlineApiKey(
        context: Context,
        providerId: String = translateOnlineProvider(context),
    ): String {
        val scoped = getString(context, ZgSettingsKeys.translateOnlineApiKeyOf(providerId), "")
        if (scoped.isNotBlank()) return scoped
        val legacy = getString(context, ZgSettingsKeys.TRANSLATE_ONLINE_API_KEY, "")
        if (legacy.isBlank() || providerId != translateOnlineProvider(context)) return ""
        // 带内置密钥的服务商用不上这把老密钥，留给真正需要它的那个服务商
        if (dev.yunluo.zheguang.core.OnlineTranslateProvider.of(providerId).builtInApiKey().isNotBlank()) return ""
        putString(context, ZgSettingsKeys.translateOnlineApiKeyOf(providerId), legacy)
        putString(context, ZgSettingsKeys.TRANSLATE_ONLINE_API_KEY, "")
        return legacy
    }

    fun setTranslateOnlineApiKey(context: Context, providerId: String, value: String) =
        putString(context, ZgSettingsKeys.translateOnlineApiKeyOf(providerId), value)

    fun translateOnlineUrl(context: Context): String =
        getString(context, ZgSettingsKeys.TRANSLATE_ONLINE_URL, DEFAULT_TRANSLATE_ONLINE_URL)

    fun setTranslateOnlineUrl(context: Context, value: String) =
        putString(context, ZgSettingsKeys.TRANSLATE_ONLINE_URL, value)

    fun translateOnlineModel(context: Context): String =
        getString(context, ZgSettingsKeys.TRANSLATE_ONLINE_MODEL, DEFAULT_TRANSLATE_ONLINE_MODEL)

    fun setTranslateOnlineModel(context: Context, value: String) =
        putString(context, ZgSettingsKeys.TRANSLATE_ONLINE_MODEL, value)

    fun translateItsAppId(context: Context): String =
        getString(context, ZgSettingsKeys.TRANSLATE_ITS_APP_ID, "")

    fun setTranslateItsAppId(context: Context, value: String) =
        putString(context, ZgSettingsKeys.TRANSLATE_ITS_APP_ID, value)

    fun translateItsSecret(context: Context): String =
        getString(context, ZgSettingsKeys.TRANSLATE_ITS_SECRET, "")

    fun setTranslateItsSecret(context: Context, value: String) =
        putString(context, ZgSettingsKeys.TRANSLATE_ITS_SECRET, value)

    fun translateSessionConfig(context: Context): dev.yunluo.zheguang.translate.TranslateSessionConfig {
        val provider = dev.yunluo.zheguang.core.OnlineTranslateProvider.of(translateOnlineProvider(context))
        return dev.yunluo.zheguang.translate.TranslateSessionConfig(
            mode = dev.yunluo.zheguang.core.TranslateEngineMode.of(translateEngineMode(context)),
            source = dev.yunluo.zheguang.core.TranslateLanguage.sourceOf(translateSourceLang(context)),
            target = dev.yunluo.zheguang.core.TranslateLanguage.targetOf(translateTargetLang(context)),
            nativeLanguage = dev.yunluo.zheguang.core.TranslateLanguage.ZH,
            onlineFallbackToOffline = translateFallbackOffline(context),
            onlineProvider = provider,
            onlineApiKey = translateOnlineApiKey(context, provider.id),
            onlineBaseUrl = translateOnlineUrl(context),
            onlineModel = translateOnlineModel(context),
            itsAppId = translateItsAppId(context),
            itsSecret = translateItsSecret(context),
        )
    }

    fun isVoiceOnlineConfigured(context: Context): Boolean =
        voiceOnlineAsrConfig(context).isConfigured()

    fun isVoiceOnlineVerified(context: Context): Boolean {
        val cfg = voiceOnlineAsrConfig(context)
        return cfg.isConfigured() && voiceOnlineVerifiedSig(context) == cfg.signature()
    }

    /** 长按退格连删的间隔，毫秒，越小删得越快。 */
    fun backspaceRepeatIntervalMs(context: Context): Int = BackspaceSpeed.clamp(
        getInt(context, ZgSettingsKeys.BACKSPACE_REPEAT_INTERVAL, DEFAULT_BACKSPACE_REPEAT_INTERVAL),
    )

    fun setBackspaceRepeatIntervalMs(context: Context, value: Int) =
        putInt(context, ZgSettingsKeys.BACKSPACE_REPEAT_INTERVAL, BackspaceSpeed.clamp(value))

    /** 长按退格连删一路删到输入框开关。 */
    fun backspaceContinuousDelete(context: Context): Boolean =
        getBoolean(
            context,
            ZgSettingsKeys.BACKSPACE_CONTINUOUS_DELETE,
            DEFAULT_BACKSPACE_CONTINUOUS_DELETE,
        )

    fun setBackspaceContinuousDelete(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.BACKSPACE_CONTINUOUS_DELETE, value)

    /** 退格键左滑清空组字开关。 */
    fun backspaceClearPreedit(context: Context): Boolean {
        val prefs = prefs(context)
        if (prefs.contains(ZgSettingsKeys.BACKSPACE_CLEAR_PREEDIT)) {
            return prefs.getBoolean(ZgSettingsKeys.BACKSPACE_CLEAR_PREEDIT, DEFAULT_BACKSPACE_CLEAR_PREEDIT)
        }
        // 旧版三选一：off 与 fast_delete 都不清组字
        return when (prefs.getString(ZgSettingsKeys.LEGACY_BACKSPACE_SWIPE_MODE, null)) {
            "off", "fast_delete" -> false
            else -> DEFAULT_BACKSPACE_CLEAR_PREEDIT
        }
    }

    fun setBackspaceClearPreedit(context: Context, value: Boolean) {
        if (value && keyboardHandwriting(context)) {
            setKeyboardHandwriting(context, false)
        }
        putBoolean(context, ZgSettingsKeys.BACKSPACE_CLEAR_PREEDIT, value)
    }

    /** 退格键左滑快速删除开关。 */
    fun backspaceFastDelete(context: Context): Boolean {
        val prefs = prefs(context)
        if (prefs.contains(ZgSettingsKeys.BACKSPACE_FAST_DELETE)) {
            return prefs.getBoolean(ZgSettingsKeys.BACKSPACE_FAST_DELETE, DEFAULT_BACKSPACE_FAST_DELETE)
        }
        // 旧版三选一：off 与 clear_preedit 都不连删
        return when (prefs.getString(ZgSettingsKeys.LEGACY_BACKSPACE_SWIPE_MODE, null)) {
            "off", "clear_preedit" -> false
            else -> DEFAULT_BACKSPACE_FAST_DELETE
        }
    }

    fun setBackspaceFastDelete(context: Context, value: Boolean) {
        if (value && keyboardHandwriting(context)) {
            setKeyboardHandwriting(context, false)
        }
        putBoolean(context, ZgSettingsKeys.BACKSPACE_FAST_DELETE, value)
    }

    /** 快速清空输入框开关：上滑清空、下滑撤销。 */
    fun quickClearInputEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.QUICK_CLEAR_INPUT_ENABLED, DEFAULT_QUICK_CLEAR_INPUT_ENABLED)

    fun setQuickClearInputEnabled(context: Context, value: Boolean) {
        if (value && keyboardHandwriting(context)) {
            setKeyboardHandwriting(context, false)
        }
        putBoolean(context, ZgSettingsKeys.QUICK_CLEAR_INPUT_ENABLED, value)
    }

    /** 退格重出候选开关：上屏后按退格把刚上屏的词换回拼音重挑。 */
    fun backspaceRecallCandidates(context: Context): Boolean =
        getBoolean(
            context,
            ZgSettingsKeys.BACKSPACE_RECALL_CANDIDATES,
            DEFAULT_BACKSPACE_RECALL_CANDIDATES,
        )

    fun setBackspaceRecallCandidates(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.BACKSPACE_RECALL_CANDIDATES, value)

    /** 最近用过的表情，一行一个，最新的在前。 */
    fun recentEmoji(context: Context): List<String> =
        getString(context, ZgSettingsKeys.RECENT_EMOJI, "")
            .split("\n")
            .filter { it.isNotEmpty() }
            .take(MAX_RECENT_EMOJI)

    fun addRecentEmoji(context: Context, value: String) {
        if (value.isEmpty() || value.contains('\n')) return
        val updated = (listOf(value) + recentEmoji(context).filter { it != value }).take(MAX_RECENT_EMOJI)
        putString(context, ZgSettingsKeys.RECENT_EMOJI, updated.joinToString("\n"))
    }

    /** 最近表情最多留几条。 */
    const val MAX_RECENT_EMOJI = 48

    /** 符页「常用」里最近用过的符号，一行一个，最新的在前。 */
    fun recentSymbols(context: Context): List<String> =
        getString(context, ZgSettingsKeys.RECENT_SYMBOL, "")
            .split("\n")
            .filter { it.isNotEmpty() }
            .take(SymbolCatalog.MAX_RECENT)

    /** 记下一个刚用过的符号，「常用」里排到最前。 */
    fun addRecentSymbol(context: Context, value: String) {
        if (value.isEmpty() || value.contains('\n')) return
        val updated = SymbolCatalog.rememberRecent(recentSymbols(context), value)
        putString(context, ZgSettingsKeys.RECENT_SYMBOL, updated.joinToString("\n"))
    }

    /** 长按删掉、不再出现在候选栏的词，一行一个。 */
    fun blockedWords(context: Context): Set<String> =
        getString(context, ZgSettingsKeys.BLOCKED_WORDS, "")
            .split("\n")
            .filterTo(LinkedHashSet()) { it.isNotEmpty() }

    /** 屏蔽一条词，返回改动后的整份名单。 */
    fun addBlockedWord(context: Context, word: String): Set<String> {
        val words = LinkedHashSet(blockedWords(context))
        if (word.isEmpty() || word.contains('\n') || !words.add(word)) return words
        putString(context, ZgSettingsKeys.BLOCKED_WORDS, words.joinToString("\n"))
        return words
    }

    /** 恢复一条被屏蔽的词，返回改动后的整份名单。 */
    fun removeBlockedWord(context: Context, word: String): Set<String> {
        val words = LinkedHashSet(blockedWords(context))
        if (!words.remove(word)) return words
        putString(context, ZgSettingsKeys.BLOCKED_WORDS, words.joinToString("\n"))
        return words
    }

    /** 清空整份屏蔽名单。 */
    fun clearBlockedWords(context: Context) {
        putString(context, ZgSettingsKeys.BLOCKED_WORDS, "")
    }

    const val DEFAULT_KEY_FILL_ALPHA = 1f
    const val DEFAULT_KEY_BORDER_ALPHA = 1f
    const val DEFAULT_KEY_BORDER_WIDTH_DP = 1f
    const val MAX_KEY_BORDER_WIDTH_DP = 6f

    /** 按键左右间距的可调范围。 */
    const val MIN_KEY_GAP_DP = 1f
    const val MAX_KEY_GAP_DP = 6f
    const val DEFAULT_BACKGROUND_IMAGE_SCALE = 1f
    const val MIN_BACKGROUND_IMAGE_SCALE = 1f
    const val MAX_BACKGROUND_IMAGE_SCALE = 3f
    const val MAX_BACKGROUND_IMAGE_OFFSET = 1f
    const val DEFAULT_BACKGROUND_IMAGE_ALPHA = 1f
    const val DEFAULT_KEYBOARD_FONT_SCALE = 1f
    const val MIN_KEYBOARD_FONT_SCALE = 0.7f
    const val MAX_KEYBOARD_FONT_SCALE = 1.5f

    /** 候选气泡不透明度与候选字缩放的默认值和可调范围。 */
    const val DEFAULT_CANDIDATE_PILL_ALPHA = 0.08f
    const val DEFAULT_CANDIDATE_TEXT_SCALE = 1f
    const val MIN_CANDIDATE_TEXT_SCALE = 0.6f
    const val MAX_CANDIDATE_TEXT_SCALE = 1.6f

    /** 外观相关文件（背景图、按键贴图、导入字体）的存放目录名。 */
    const val APPEARANCE_DIR_NAME = "appearance"

    /** 按键贴图子目录名。 */
    const val KEY_STICKER_SUB_DIR = "keys"

    /** 背景图子目录名。 */
    const val BACKGROUND_SUB_DIR = "background"

    /** 导入字体的目录名。 */
    const val FONT_DIR_NAME = "fonts"

    const val DEFAULT_EFFECTS_ENABLED = true
    const val DEFAULT_BOARD_CUSTOM_COLOR = EffectColorPresets.DEFAULT_BOARD_CUSTOM_COLOR
    const val DEFAULT_KEY_CUSTOM_COLOR = EffectColorPresets.DEFAULT_KEY_CUSTOM_COLOR

    /** 自选贴图存放目录名，位于 filesDir 下。 */
    const val STICKER_DIR_NAME = "effect_stickers"

    fun effectsEnabled(context: Context, scope: AppearanceScope = appearanceScope(context)): Boolean =
        effectBoolean(context, ZgSettingsKeys.EFFECTS_ENABLED, scope, DEFAULT_EFFECTS_ENABLED)

    fun setEffectsEnabled(context: Context, value: Boolean) =
        putBoolean(context, effectsWriteKey(context, ZgSettingsKeys.EFFECTS_ENABLED), value)

    fun boardColorEffect(context: Context, scope: AppearanceScope = appearanceScope(context)): String =
        BoardColorEffect.fromId(
            effectString(context, ZgSettingsKeys.BOARD_COLOR_EFFECT, scope, BoardColorEffect.NONE.id),
        ).id

    fun setBoardColorEffect(context: Context, value: String) =
        putString(
            context,
            effectsWriteKey(context, ZgSettingsKeys.BOARD_COLOR_EFFECT),
            BoardColorEffect.fromId(value).id,
        )

    fun boardEffectColorMode(context: Context, scope: AppearanceScope = appearanceScope(context)): String =
        normalizeEffectColorMode(
            effectString(context, ZgSettingsKeys.BOARD_EFFECT_COLOR_MODE, scope, EffectColorMode.PRESET),
        )

    fun setBoardEffectColorMode(context: Context, value: String) =
        putString(
            context,
            effectsWriteKey(context, ZgSettingsKeys.BOARD_EFFECT_COLOR_MODE),
            normalizeEffectColorMode(value),
        )

    fun boardEffectColorPreset(context: Context, scope: AppearanceScope = appearanceScope(context)): String =
        EffectColorPresets.byId(
            effectString(
                context,
                ZgSettingsKeys.BOARD_EFFECT_COLOR_PRESET,
                scope,
                EffectColorPresets.defaultBoardPresetId,
            ),
        ).id

    fun setBoardEffectColorPreset(context: Context, value: String) =
        putString(
            context,
            effectsWriteKey(context, ZgSettingsKeys.BOARD_EFFECT_COLOR_PRESET),
            EffectColorPresets.byId(value).id,
        )

    fun boardEffectCustomColors(context: Context, scope: AppearanceScope = appearanceScope(context)): List<Int> =
        customColors(
            context,
            ZgSettingsKeys.BOARD_EFFECT_CUSTOM_COLORS,
            ZgSettingsKeys.BOARD_EFFECT_CUSTOM_COLOR,
            DEFAULT_BOARD_CUSTOM_COLOR,
            scope,
        )

    fun setBoardEffectCustomColors(context: Context, value: List<Int>) =
        putString(
            context,
            effectsWriteKey(context, ZgSettingsKeys.BOARD_EFFECT_CUSTOM_COLORS),
            EffectColorPresets.encodeCustomColors(value),
        )

    fun keyColorEffect(context: Context, scope: AppearanceScope = appearanceScope(context)): String =
        KeyColorEffect.fromId(
            effectString(context, ZgSettingsKeys.KEY_COLOR_EFFECT, scope, KeyColorEffect.NONE.id),
        ).id

    fun setKeyColorEffect(context: Context, value: String) =
        putString(
            context,
            effectsWriteKey(context, ZgSettingsKeys.KEY_COLOR_EFFECT),
            KeyColorEffect.fromId(value).id,
        )

    fun keyEffectColorMode(context: Context, scope: AppearanceScope = appearanceScope(context)): String =
        normalizeEffectColorMode(
            effectString(context, ZgSettingsKeys.KEY_EFFECT_COLOR_MODE, scope, EffectColorMode.PRESET),
        )

    fun setKeyEffectColorMode(context: Context, value: String) =
        putString(
            context,
            effectsWriteKey(context, ZgSettingsKeys.KEY_EFFECT_COLOR_MODE),
            normalizeEffectColorMode(value),
        )

    fun keyEffectColorPreset(context: Context, scope: AppearanceScope = appearanceScope(context)): String =
        EffectColorPresets.byId(
            effectString(
                context,
                ZgSettingsKeys.KEY_EFFECT_COLOR_PRESET,
                scope,
                EffectColorPresets.defaultKeyPresetId,
            ),
        ).id

    fun setKeyEffectColorPreset(context: Context, value: String) =
        putString(
            context,
            effectsWriteKey(context, ZgSettingsKeys.KEY_EFFECT_COLOR_PRESET),
            EffectColorPresets.byId(value).id,
        )

    fun keyEffectCustomColors(context: Context, scope: AppearanceScope = appearanceScope(context)): List<Int> =
        customColors(
            context,
            ZgSettingsKeys.KEY_EFFECT_CUSTOM_COLORS,
            ZgSettingsKeys.KEY_EFFECT_CUSTOM_COLOR,
            DEFAULT_KEY_CUSTOM_COLOR,
            scope,
        )

    fun setKeyEffectCustomColors(context: Context, value: List<Int>) =
        putString(
            context,
            effectsWriteKey(context, ZgSettingsKeys.KEY_EFFECT_CUSTOM_COLORS),
            EffectColorPresets.encodeCustomColors(value),
        )

    /** 特效配色来源只认 theme 与 custom，别的都按预设处理。 */
    private fun normalizeEffectColorMode(value: String): String =
        if (value == EffectColorMode.THEME || value == EffectColorMode.CUSTOM) value else EffectColorMode.PRESET

    /** 自选颜色：先读新键，没有就用旧版那一种颜色。 */
    private fun customColors(
        context: Context,
        listKey: String,
        legacyKey: String,
        defaultColor: Int,
        scope: AppearanceScope,
    ): List<Int> {
        val parsed = EffectColorPresets.parseCustomColors(effectString(context, listKey, scope, ""))
        if (parsed.isNotEmpty()) return parsed
        return listOf(effectInt(context, legacyKey, scope, defaultColor) or (0xFF shl 24))
    }

    fun keyMotionEffect(context: Context, scope: AppearanceScope = appearanceScope(context)): String =
        KeyMotionEffect.fromId(
            effectString(context, ZgSettingsKeys.KEY_MOTION_EFFECT, scope, KeyMotionEffect.NONE.id),
        ).id

    fun setKeyMotionEffect(context: Context, value: String) =
        putString(
            context,
            effectsWriteKey(context, ZgSettingsKeys.KEY_MOTION_EFFECT),
            KeyMotionEffect.fromId(value).id,
        )

    /** 按键动作效果的运动程度，1f 为当前基准。 */
    fun keyMotionIntensity(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        effectFloat(context, ZgSettingsKeys.KEY_MOTION_INTENSITY, scope, 1f).coerceIn(
            KeyboardEffectConfig.MIN_MOTION_INTENSITY,
            KeyboardEffectConfig.MAX_MOTION_INTENSITY,
        )

    fun setKeyMotionIntensity(context: Context, value: Float) =
        putFloat(
            context,
            effectsWriteKey(context, ZgSettingsKeys.KEY_MOTION_INTENSITY),
            value.coerceIn(KeyboardEffectConfig.MIN_MOTION_INTENSITY, KeyboardEffectConfig.MAX_MOTION_INTENSITY),
        )

    /** 键盘颜色效果的大小范围，1f 为当前基准。 */
    fun boardEffectScale(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        effectFloat(context, ZgSettingsKeys.BOARD_EFFECT_SCALE, scope, 1f).coerceIn(
            KeyboardEffectConfig.MIN_BOARD_EFFECT_SCALE,
            KeyboardEffectConfig.MAX_BOARD_EFFECT_SCALE,
        )

    fun setBoardEffectScale(context: Context, value: Float) =
        putFloat(
            context,
            effectsWriteKey(context, ZgSettingsKeys.BOARD_EFFECT_SCALE),
            value.coerceIn(KeyboardEffectConfig.MIN_BOARD_EFFECT_SCALE, KeyboardEffectConfig.MAX_BOARD_EFFECT_SCALE),
        )

    /** 贴图效果里选中的预设 emoji，列表顺序就是轮流出现的顺序。 */
    fun keyStickerEmojis(context: Context, scope: AppearanceScope = appearanceScope(context)): List<String> =
        effectString(
            context,
            ZgSettingsKeys.KEY_STICKER_EMOJIS,
            scope,
            EffectStickerPresets.defaultSelection.joinToString("\n"),
        ).split("\n").filter { it.isNotEmpty() }

    fun setKeyStickerEmojis(context: Context, value: List<String>) =
        putString(
            context,
            effectsWriteKey(context, ZgSettingsKeys.KEY_STICKER_EMOJIS),
            value.filter { it.isNotEmpty() }.joinToString("\n"),
        )

    /** 自选贴图存放目录。 */
    fun stickerDir(context: Context): File = File(context.filesDir, STICKER_DIR_NAME)

    /** 贴图效果里自选图片的文件名。 */
    fun keyStickerImageNames(context: Context, scope: AppearanceScope = appearanceScope(context)): List<String> =
        effectString(context, ZgSettingsKeys.KEY_STICKER_IMAGES, scope, "")
            .split("\n")
            .filter { it.isNotEmpty() }

    fun setKeyStickerImageNames(context: Context, value: List<String>) =
        putString(
            context,
            effectsWriteKey(context, ZgSettingsKeys.KEY_STICKER_IMAGES),
            value.filter { it.isNotEmpty() }.joinToString("\n"),
        )

    /** 贴图效果里自选图片的绝对路径，文件已经不在的自动跳过。 */
    fun keyStickerImagePaths(context: Context, scope: AppearanceScope = appearanceScope(context)): List<String> =
        stickerImagePaths(context, keyStickerImageNames(context, scope))

    /** 把贴图文件名列表解析成绝对路径，已经不在的文件跳过。 */
    fun stickerImagePaths(context: Context, names: List<String>): List<String> {
        val dir = stickerDir(context)
        return names.map { File(dir, it) }.filter { it.isFile }.map { it.absolutePath }
    }

    /** 贴图大小，1f 为当前基准。 */
    fun keyStickerScale(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        effectFloat(context, ZgSettingsKeys.KEY_STICKER_SCALE, scope, 1f).coerceIn(
            KeyboardEffectConfig.MIN_STICKER_SCALE,
            KeyboardEffectConfig.MAX_STICKER_SCALE,
        )

    fun setKeyStickerScale(context: Context, value: Float) =
        putFloat(
            context,
            effectsWriteKey(context, ZgSettingsKeys.KEY_STICKER_SCALE),
            value.coerceIn(KeyboardEffectConfig.MIN_STICKER_SCALE, KeyboardEffectConfig.MAX_STICKER_SCALE),
        )

    /**
     * 一套配置实际生效的特效设置。
     *
     * 没单独设过特效的配置跟着主主题那一套走，输入法与设置页预览都从这里取。
     */
    fun effectConfig(context: Context, scope: AppearanceScope = appearanceScope(context)): KeyboardEffectConfig =
        KeyboardEffectConfig(
            enabled = effectsEnabled(context, scope),
            boardEffect = BoardColorEffect.fromId(boardColorEffect(context, scope)),
            boardColorMode = boardEffectColorMode(context, scope),
            boardColorPreset = boardEffectColorPreset(context, scope),
            boardCustomColors = boardEffectCustomColors(context, scope),
            boardEffectScale = boardEffectScale(context, scope),
            keyEffect = KeyColorEffect.fromId(keyColorEffect(context, scope)),
            keyColorMode = keyEffectColorMode(context, scope),
            keyColorPreset = keyEffectColorPreset(context, scope),
            keyCustomColors = keyEffectCustomColors(context, scope),
            motionIntensity = keyMotionIntensity(context, scope),
            motionEffect = KeyMotionEffect.fromId(keyMotionEffect(context, scope)),
            stickerEmojis = keyStickerEmojis(context, scope),
            stickerImages = keyStickerImagePaths(context, scope),
            stickerScale = keyStickerScale(context, scope),
        )

    /** 特效编辑与保存指向的那一套配置：主主题，没设过时是当前这套。 */
    fun effectsEditScope(context: Context): AppearanceScope =
        appearanceMainScope(context) ?: appearanceScope(context)

    /** 特效写到主主题那一套的键上，其余没单独设过特效的配置都继承它。 */
    private fun effectsWriteKey(context: Context, key: String): String =
        ZgSettingsKeys.scopedKey(key, writableScope(context, effectsEditScope(context)))

    /** 特效值实际所在的键名：本配置 → 主主题 → 旧布局+朝向 → 无后缀旧键。 */
    private fun effectsKeyName(context: Context, key: String, scope: AppearanceScope): String {
        val prefs = prefs(context)
        val own = ZgSettingsKeys.scopedKey(key, scope)
        if (prefs.contains(own)) return own
        val main = appearanceMainScope(context)
        if (main != null && main != scope) {
            val inherited = ZgSettingsKeys.scopedKey(key, main)
            if (prefs.contains(inherited)) return inherited
        }
        val legacy = ZgSettingsKeys.legacyScopedKey(key, scope)
        if (prefs.contains(legacy)) return legacy
        return key
    }

    private fun effectString(context: Context, key: String, scope: AppearanceScope, defaultValue: String): String =
        prefs(context).getString(effectsKeyName(context, key, scope), defaultValue) ?: defaultValue

    private fun effectFloat(context: Context, key: String, scope: AppearanceScope, defaultValue: Float): Float =
        prefs(context).getFloat(effectsKeyName(context, key, scope), defaultValue)

    private fun effectInt(context: Context, key: String, scope: AppearanceScope, defaultValue: Int): Int =
        prefs(context).getInt(effectsKeyName(context, key, scope), defaultValue)

    private fun effectBoolean(context: Context, key: String, scope: AppearanceScope, defaultValue: Boolean): Boolean =
        prefs(context).getBoolean(effectsKeyName(context, key, scope), defaultValue)

    /** 全局按键底色。 */
    fun keyFillColor(context: Context, scope: AppearanceScope = appearanceScope(context)): Int =
        scopedInt(context, ZgSettingsKeys.KEY_FILL_COLOR, scope, 0)

    fun setKeyFillColor(context: Context, value: Int, scope: AppearanceScope = appearanceScope(context)) =
        putInt(context, writeKey(context, ZgSettingsKeys.KEY_FILL_COLOR, scope), value)

    fun keyFillAlpha(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        scopedFloat(context, ZgSettingsKeys.KEY_FILL_ALPHA, scope, DEFAULT_KEY_FILL_ALPHA).coerceIn(0f, 1f)

    fun setKeyFillAlpha(context: Context, value: Float, scope: AppearanceScope = appearanceScope(context)) =
        putFloat(
            context,
            writeKey(context, ZgSettingsKeys.KEY_FILL_ALPHA, scope),
            value.coerceIn(0f, 1f),
        )

    /** 全局按键边框颜色。 */
    fun keyBorderColor(context: Context, scope: AppearanceScope = appearanceScope(context)): Int =
        scopedInt(context, ZgSettingsKeys.KEY_BORDER_COLOR, scope, 0)

    fun setKeyBorderColor(context: Context, value: Int, scope: AppearanceScope = appearanceScope(context)) =
        putInt(context, writeKey(context, ZgSettingsKeys.KEY_BORDER_COLOR, scope), value)

    fun keyBorderAlpha(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        scopedFloat(context, ZgSettingsKeys.KEY_BORDER_ALPHA, scope, DEFAULT_KEY_BORDER_ALPHA).coerceIn(0f, 1f)

    fun setKeyBorderAlpha(context: Context, value: Float, scope: AppearanceScope = appearanceScope(context)) =
        putFloat(
            context,
            writeKey(context, ZgSettingsKeys.KEY_BORDER_ALPHA, scope),
            value.coerceIn(0f, 1f),
        )

    /** 全局按键边框粗细。 */
    fun keyBorderWidthDp(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        scopedFloat(context, ZgSettingsKeys.KEY_BORDER_WIDTH_DP, scope, DEFAULT_KEY_BORDER_WIDTH_DP)
            .coerceIn(0f, MAX_KEY_BORDER_WIDTH_DP)

    fun setKeyBorderWidthDp(context: Context, value: Float, scope: AppearanceScope = appearanceScope(context)) =
        putFloat(
            context,
            writeKey(context, ZgSettingsKeys.KEY_BORDER_WIDTH_DP, scope),
            value.coerceIn(0f, MAX_KEY_BORDER_WIDTH_DP),
        )

    /** 逐键外观覆盖表。 */
    fun keyAppearances(context: Context, scope: AppearanceScope = appearanceScope(context)): Map<String, KeyAppearance> =
        KeyAppearanceCodec.decode(scopedString(context, ZgSettingsKeys.KEY_APPEARANCES, scope, ""))

    fun setKeyAppearances(
        context: Context,
        value: Map<String, KeyAppearance>,
        scope: AppearanceScope = appearanceScope(context),
    ) = putString(
        context,
        writeKey(context, ZgSettingsKeys.KEY_APPEARANCES, scope),
        KeyAppearanceCodec.encode(value),
    )

    /** 当前屏幕的朝向。 */
    fun backgroundOrientation(context: Context): KeyboardOrientation =
        KeyboardOrientation.of(context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)

    /**
     * 当前键盘实际显示的布局。
     *
     * 九键偏好只在中文下生效；英文/日语会临时用 26 键打字，不能拿 input_layout 的 nine 当外观布局。
     * 笔画 / 仓颉 / 注音 / 手写没有自己的外观配置，沿用 26 键那套。
     */
    fun appearanceLayout(context: Context): KeyboardLayoutKind = when {
        // 九键只在中文下用，其余语言临时走 26 键
        inputLayout(context) == ZgSettingsKeys.LAYOUT_NINE &&
            inputLanguage(context) == LANGUAGE_CHINESE -> KeyboardLayoutKind.NINE
        else -> KeyboardLayoutKind.QWERTY
    }

    /** 当前该用哪一套外观配置：实际布局 × 屏幕朝向 × 当前深浅色。 */
    fun appearanceScope(context: Context): AppearanceScope = AppearanceScope(
        layout = appearanceLayout(context),
        orientation = backgroundOrientation(context),
        mode = KeyboardThemeMode.ofDark(KeyboardPalettes.isDark(context)),
    )

    /** 主主题所在的配置，没设过返回 null。 */
    fun appearanceMainScope(context: Context): AppearanceScope? =
        getString(context, ZgSettingsKeys.APPEARANCE_MAIN_SCOPE, "")
            .takeIf { it.isNotEmpty() }
            ?.let(AppearanceScope::fromCode)

    /** 第一次写外观时把当前配置定成主主题，之后别的配置改了只影响自己。 */
    private fun writableScope(context: Context, scope: AppearanceScope): AppearanceScope {
        val main = appearanceMainScope(context)
        if (main == null) {
            putString(context, ZgSettingsKeys.APPEARANCE_MAIN_SCOPE, scope.code)
            return scope
        }
        if (main != scope && !scopeModified(context, scope)) {
            materializeScope(context, scope, main)
        }
        return scope
    }

    /** 这一套配置有没有自己的外观改动。 */
    private fun scopeModified(context: Context, scope: AppearanceScope): Boolean =
        ZgSettingsKeys.LOOK_KEYS.any { key -> hasOwnKey(context, scope, key) }

    /** 这一套配置是不是已经单独改过，不再跟随主主题。 */
    fun isAppearanceScopeCustomized(context: Context, scope: AppearanceScope): Boolean =
        scopeModified(context, scope)

    /** 把这套配置自己的外观与特效键清掉，回到跟随主主题。 */
    fun resetAppearanceScope(context: Context, scope: AppearanceScope) {
        val editor = prefs(context).edit()
        ZgSettingsKeys.SCOPED_APPEARANCE_KEYS.forEach { key ->
            editor.remove(ZgSettingsKeys.scopedKey(key, scope))
            editor.remove(ZgSettingsKeys.legacyScopedKey(key, scope))
        }
        ZgSettingsKeys.BACKGROUND_KEYS.forEach { key ->
            editor.remove(ZgSettingsKeys.backgroundKey(key, scope.orientation))
        }
        // 主主题那套的键清掉后标记也一起清，别的配置别再继承一份空值
        if (appearanceMainScope(context) == scope) editor.remove(ZgSettingsKeys.APPEARANCE_MAIN_SCOPE)
        editor.apply()
        KeyboardLookSkins.clearBackgroundImage()
    }

    /**
     * 把这套配置现在实际生效的外观钉成它自己那份。
     *
     * 导入主题只挑了几套配置时用它保住没挑中的那些：之后改主主题不会再把它们带动。
     */
    fun freezeAppearanceScope(context: Context, scope: AppearanceScope) {
        val main = appearanceMainScope(context) ?: return
        if (main == scope) return
        if (!isAppearanceScopeCustomized(context, scope)) materializeScope(context, scope, main)
        // 特效单独跟主主题走，这里也钉住，不然改主主题的特效还会把这一套带跑
        if (ZgSettingsKeys.EFFECT_KEYS.none { prefs(context).contains(ZgSettingsKeys.scopedKey(it, scope)) }) {
            copyEffects(context, from = scope, to = scope)
        }
    }

    /**
     * 第一次改某套配置时，把主主题当前的值整份抄过来，之后这套就独立了。
     *
     * 特效不抄：它默认跟着主主题走，只有被主题单独设过的配置才留自己那份。
     */
    private fun materializeScope(context: Context, scope: AppearanceScope, main: AppearanceScope) {
        val prefs = prefs(context)
        val all = prefs.all
        val editor = prefs.edit()
        ZgSettingsKeys.SCOPED_APPEARANCE_KEYS.forEach { key ->
            if (key in ZgSettingsKeys.EFFECT_KEYS) return@forEach
            val sourceScope = if (key in ZgSettingsKeys.BACKGROUND_KEYS) {
                backgroundSource(context, main, scope, key)
            } else {
                main
            }
            val source = valueName(
                context = context,
                scope = sourceScope,
                key = key,
                allowOrientation = key in ZgSettingsKeys.BACKGROUND_KEYS,
                orientation = scope.orientation,
            )
            val value = all[source] ?: return@forEach
            val target = ZgSettingsKeys.scopedKey(key, scope)
            when (value) {
                is String -> editor.putString(target, value)
                is Boolean -> editor.putBoolean(target, value)
                is Int -> editor.putInt(target, value)
                is Float -> editor.putFloat(target, value)
                is Long -> editor.putLong(target, value)
                is Set<*> -> editor.putStringSet(target, value.filterIsInstance<String>().toSet())
            }
        }
        editor.apply()
    }

    /** 某个外观键该写到的键名。 */
    private fun writeKey(context: Context, key: String, scope: AppearanceScope): String =
        ZgSettingsKeys.scopedKey(key, writableScope(context, scope))

    /** 某套配置的键盘背景图与它的位置、大小、透明度。 */
    fun keyboardBackgroundImage(context: Context, scope: AppearanceScope): KeyboardBackgroundImage {
        val name = backgroundString(context, scope, ZgSettingsKeys.KEY_BACKGROUND_IMAGE, "")
        val file = if (name.isEmpty()) null else File(keyBackgroundImageDir(context), name)
        val exists = file != null && file.isFile
        return KeyboardBackgroundImage(
            fileName = if (exists) name else "",
            scale = backgroundFloat(
                context,
                scope,
                ZgSettingsKeys.KEY_BACKGROUND_IMAGE_SCALE,
                DEFAULT_BACKGROUND_IMAGE_SCALE,
            ).coerceIn(MIN_BACKGROUND_IMAGE_SCALE, MAX_BACKGROUND_IMAGE_SCALE),
            offsetX = backgroundFloat(
                context,
                scope,
                ZgSettingsKeys.KEY_BACKGROUND_IMAGE_OFFSET_X,
                0f,
            ).coerceIn(-MAX_BACKGROUND_IMAGE_OFFSET, MAX_BACKGROUND_IMAGE_OFFSET),
            offsetY = backgroundFloat(
                context,
                scope,
                ZgSettingsKeys.KEY_BACKGROUND_IMAGE_OFFSET_Y,
                0f,
            ).coerceIn(-MAX_BACKGROUND_IMAGE_OFFSET, MAX_BACKGROUND_IMAGE_OFFSET),
            alpha = backgroundFloat(
                context,
                scope,
                ZgSettingsKeys.KEY_BACKGROUND_IMAGE_ALPHA,
                DEFAULT_BACKGROUND_IMAGE_ALPHA,
            ).coerceIn(0f, 1f),
            darken = backgroundFloat(
                context,
                scope,
                darkenKey(scope),
                defaultBackgroundDarken(context, scope),
            ).coerceIn(0f, 1f),
            blur = backgroundFloat(
                context,
                scope,
                ZgSettingsKeys.KEY_BACKGROUND_IMAGE_BLUR,
                0f,
            ).coerceIn(0f, 1f),
        )
    }

    /** 这套配置用的是哪个压暗键：深色一套、浅色一套。 */
    private fun darkenKey(scope: AppearanceScope): String =
        if (scope.mode == KeyboardThemeMode.DARK) {
            ZgSettingsKeys.KEY_BACKGROUND_IMAGE_DARKEN
        } else {
            ZgSettingsKeys.KEY_BACKGROUND_IMAGE_DARKEN_LIGHT
        }

    /** 深色模式下背景图自动压暗的默认程度，浅色模式不压暗。 */
    fun defaultBackgroundDarken(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        if (scope.mode == KeyboardThemeMode.DARK) DARK_BACKGROUND_DARKEN else 0f

    /** 当前配置的键盘背景图。 */
    fun keyboardBackgroundImage(context: Context): KeyboardBackgroundImage =
        keyboardBackgroundImage(context, appearanceScope(context))

    /** 同一布局下横竖屏各自的背景图，设置页两个朝向都看得到。 */
    fun keyboardBackgrounds(context: Context, scope: AppearanceScope = appearanceScope(context)): KeyboardBackgrounds =
        KeyboardBackgrounds(
            portrait = keyboardBackgroundImage(context, scope.copy(orientation = KeyboardOrientation.PORTRAIT)),
            landscape = keyboardBackgroundImage(context, scope.copy(orientation = KeyboardOrientation.LANDSCAPE)),
        )

    /** 写某套配置的背景图设置。 */
    fun setKeyboardBackgroundImage(
        context: Context,
        scope: AppearanceScope,
        value: KeyboardBackgroundImage,
    ) {
        val darken = value.darken.coerceIn(0f, 1f)
        val target = writableScope(context, scope)
        // 深浅色各存一份压暗值，这套配置只写自己那一份
        val darkenName = ZgSettingsKeys.scopedKey(darkenKey(scope), target)
        val editor = prefs(context).edit()
            .putString(
                ZgSettingsKeys.scopedKey(ZgSettingsKeys.KEY_BACKGROUND_IMAGE, target),
                value.fileName,
            )
            .putFloat(
                ZgSettingsKeys.scopedKey(ZgSettingsKeys.KEY_BACKGROUND_IMAGE_SCALE, target),
                value.scale.coerceIn(MIN_BACKGROUND_IMAGE_SCALE, MAX_BACKGROUND_IMAGE_SCALE),
            )
            .putFloat(
                ZgSettingsKeys.scopedKey(ZgSettingsKeys.KEY_BACKGROUND_IMAGE_OFFSET_X, target),
                value.offsetX.coerceIn(-MAX_BACKGROUND_IMAGE_OFFSET, MAX_BACKGROUND_IMAGE_OFFSET),
            )
            .putFloat(
                ZgSettingsKeys.scopedKey(ZgSettingsKeys.KEY_BACKGROUND_IMAGE_OFFSET_Y, target),
                value.offsetY.coerceIn(-MAX_BACKGROUND_IMAGE_OFFSET, MAX_BACKGROUND_IMAGE_OFFSET),
            )
            .putFloat(
                ZgSettingsKeys.scopedKey(ZgSettingsKeys.KEY_BACKGROUND_IMAGE_ALPHA, target),
                value.alpha.coerceIn(0f, 1f),
            )
            .putFloat(
                ZgSettingsKeys.scopedKey(ZgSettingsKeys.KEY_BACKGROUND_IMAGE_BLUR, target),
                value.blur.coerceIn(0f, 1f),
            )
        // 跟这个模式的默认值一样时不落盘，之后换深浅主题仍能自动调整
        if (darken == defaultBackgroundDarken(context, scope)) {
            editor.remove(darkenName)
        } else {
            editor.putFloat(darkenName, darken)
        }
        editor.apply()
    }

    /** 写当前配置的背景图设置。 */
    fun setKeyboardBackgroundImage(context: Context, value: KeyboardBackgroundImage) =
        setKeyboardBackgroundImage(context, appearanceScope(context), value)

    /** 键盘字体族。 */
    fun keyboardFontFamily(context: Context, scope: AppearanceScope = appearanceScope(context)): String =
        KeyboardFonts.normalize(
            scopedString(context, ZgSettingsKeys.KEYBOARD_FONT_FAMILY, scope, KeyboardFonts.DEFAULT),
        )

    fun setKeyboardFontFamily(
        context: Context,
        value: String,
        scope: AppearanceScope = appearanceScope(context),
    ) = putString(
        context,
        writeKey(context, ZgSettingsKeys.KEYBOARD_FONT_FAMILY, scope),
        KeyboardFonts.normalize(value),
    )

    /** 导入的字体文件名，空串表示不用自选字体。 */
    fun keyboardFontFile(context: Context, scope: AppearanceScope = appearanceScope(context)): String {
        val name = scopedString(context, ZgSettingsKeys.KEYBOARD_FONT_FILE, scope, "")
        if (name.isEmpty()) return ""
        return if (File(fontDir(context), name).isFile) name else ""
    }

    fun setKeyboardFontFile(context: Context, value: String, scope: AppearanceScope = appearanceScope(context)) =
        putString(context, writeKey(context, ZgSettingsKeys.KEYBOARD_FONT_FILE, scope), value)

    /** 键盘字号缩放。 */
    fun keyboardFontScale(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        scopedFloat(context, ZgSettingsKeys.KEYBOARD_FONT_SCALE, scope, DEFAULT_KEYBOARD_FONT_SCALE)
            .coerceIn(MIN_KEYBOARD_FONT_SCALE, MAX_KEYBOARD_FONT_SCALE)

    fun setKeyboardFontScale(
        context: Context,
        value: Float,
        scope: AppearanceScope = appearanceScope(context),
    ) = putFloat(
        context,
        writeKey(context, ZgSettingsKeys.KEYBOARD_FONT_SCALE, scope),
        value.coerceIn(MIN_KEYBOARD_FONT_SCALE, MAX_KEYBOARD_FONT_SCALE),
    )

    /** 候选气泡的不透明度，1f 为实心，选中那颗比普通候选更实一档。 */
    fun candidatePillAlpha(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        scopedFloat(context, ZgSettingsKeys.CANDIDATE_PILL_ALPHA, scope, DEFAULT_CANDIDATE_PILL_ALPHA)
            .coerceIn(0f, 1f)

    fun setCandidatePillAlpha(
        context: Context,
        value: Float,
        scope: AppearanceScope = appearanceScope(context),
    ) = putFloat(
        context,
        writeKey(context, ZgSettingsKeys.CANDIDATE_PILL_ALPHA, scope),
        value.coerceIn(0f, 1f),
    )

    /** 候选气泡的颜色，0 表示按主题强调色与候选文字色自动取。 */
    fun candidatePillColor(context: Context, scope: AppearanceScope = appearanceScope(context)): Int =
        scopedInt(context, ZgSettingsKeys.CANDIDATE_PILL_COLOR, scope, 0)

    fun setCandidatePillColor(
        context: Context,
        value: Int,
        scope: AppearanceScope = appearanceScope(context),
    ) = putInt(context, writeKey(context, ZgSettingsKeys.CANDIDATE_PILL_COLOR, scope), value)

    /** 候选字自己的字号缩放，在键盘字号之外再乘一次。 */
    fun candidateTextScale(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        scopedFloat(context, ZgSettingsKeys.CANDIDATE_TEXT_SCALE, scope, DEFAULT_CANDIDATE_TEXT_SCALE)
            .coerceIn(MIN_CANDIDATE_TEXT_SCALE, MAX_CANDIDATE_TEXT_SCALE)

    fun setCandidateTextScale(
        context: Context,
        value: Float,
        scope: AppearanceScope = appearanceScope(context),
    ) = putFloat(
        context,
        writeKey(context, ZgSettingsKeys.CANDIDATE_TEXT_SCALE, scope),
        value.coerceIn(MIN_CANDIDATE_TEXT_SCALE, MAX_CANDIDATE_TEXT_SCALE),
    )

    /** 键盘文字颜色，0 表示按背景明暗自动取黑或白。 */
    fun keyboardFontColor(context: Context, scope: AppearanceScope = appearanceScope(context)): Int =
        scopedInt(context, ZgSettingsKeys.KEYBOARD_FONT_COLOR, scope, 0)

    fun setKeyboardFontColor(
        context: Context,
        value: Int,
        scope: AppearanceScope = appearanceScope(context),
    ) = putInt(context, writeKey(context, ZgSettingsKeys.KEYBOARD_FONT_COLOR, scope), value)

    const val DEFAULT_TOOLBAR_BG_ALPHA = 1f
    const val DEFAULT_TOOLBAR_BG_IMAGE_ALPHA = 1f
    const val DEFAULT_TOOLBAR_BG_IMAGE_SCALE = 1f
    const val MAX_TOOLBAR_BG_IMAGE_OFFSET = 64f
    const val DEFAULT_TOOLBAR_ICON_CORNER_RATIO = 1f
    const val DEFAULT_TOOLBAR_ICON_SCALE = 1f
    const val MIN_TOOLBAR_ICON_SCALE = 0.6f
    const val MAX_TOOLBAR_ICON_SCALE = 1.4f
    const val DEFAULT_TOOLBAR_ICON_BORDER_WIDTH_DP = 1f
    const val MAX_TOOLBAR_ICON_BORDER_WIDTH_DP = 4f

    /** 工具栏背景颜色，0 表示跟随皮肤配色。 */
    fun toolbarBgColor(context: Context, scope: AppearanceScope = appearanceScope(context)): Int =
        scopedInt(context, ZgSettingsKeys.TOOLBAR_BG_COLOR, scope, 0)

    fun setToolbarBgColor(
        context: Context,
        value: Int,
        scope: AppearanceScope = appearanceScope(context),
    ) = putInt(context, writeKey(context, ZgSettingsKeys.TOOLBAR_BG_COLOR, scope), value)

    /** 工具栏背景颜色的不透明度。 */
    fun toolbarBgAlpha(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        scopedFloat(context, ZgSettingsKeys.TOOLBAR_BG_ALPHA, scope, DEFAULT_TOOLBAR_BG_ALPHA).coerceIn(0f, 1f)

    fun setToolbarBgAlpha(
        context: Context,
        value: Float,
        scope: AppearanceScope = appearanceScope(context),
    ) = putFloat(context, writeKey(context, ZgSettingsKeys.TOOLBAR_BG_ALPHA, scope), value.coerceIn(0f, 1f))

    /** 工具栏背景图片文件名，文件不在时返回空串。 */
    fun toolbarBgImage(context: Context, scope: AppearanceScope = appearanceScope(context)): String {
        val name = scopedString(context, ZgSettingsKeys.TOOLBAR_BG_IMAGE, scope, "")
        if (name.isEmpty()) return ""
        return if (File(keyBackgroundImageDir(context), name).isFile) name else ""
    }

    fun setToolbarBgImage(
        context: Context,
        value: String,
        scope: AppearanceScope = appearanceScope(context),
    ) = putString(context, writeKey(context, ZgSettingsKeys.TOOLBAR_BG_IMAGE, scope), value)

    /** 工具栏背景图片的不透明度。 */
    fun toolbarBgImageAlpha(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        scopedFloat(context, ZgSettingsKeys.TOOLBAR_BG_IMAGE_ALPHA, scope, DEFAULT_TOOLBAR_BG_IMAGE_ALPHA)
            .coerceIn(0f, 1f)

    fun setToolbarBgImageAlpha(
        context: Context,
        value: Float,
        scope: AppearanceScope = appearanceScope(context),
    ) = putFloat(context, writeKey(context, ZgSettingsKeys.TOOLBAR_BG_IMAGE_ALPHA, scope), value.coerceIn(0f, 1f))

    /** 工具栏背景图片的缩放。 */
    fun toolbarBgImageScale(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        scopedFloat(context, ZgSettingsKeys.TOOLBAR_BG_IMAGE_SCALE, scope, DEFAULT_TOOLBAR_BG_IMAGE_SCALE)
            .coerceIn(MIN_BACKGROUND_IMAGE_SCALE, MAX_BACKGROUND_IMAGE_SCALE)

    fun setToolbarBgImageScale(
        context: Context,
        value: Float,
        scope: AppearanceScope = appearanceScope(context),
    ) = putFloat(
        context,
        writeKey(context, ZgSettingsKeys.TOOLBAR_BG_IMAGE_SCALE, scope),
        value.coerceIn(MIN_BACKGROUND_IMAGE_SCALE, MAX_BACKGROUND_IMAGE_SCALE),
    )

    /** 工具栏背景图片的水平偏移。 */
    fun toolbarBgImageOffsetX(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        scopedFloat(context, ZgSettingsKeys.TOOLBAR_BG_IMAGE_OFFSET_X, scope, 0f)
            .coerceIn(-MAX_TOOLBAR_BG_IMAGE_OFFSET, MAX_TOOLBAR_BG_IMAGE_OFFSET)

    fun setToolbarBgImageOffsetX(
        context: Context,
        value: Float,
        scope: AppearanceScope = appearanceScope(context),
    ) = putFloat(
        context,
        writeKey(context, ZgSettingsKeys.TOOLBAR_BG_IMAGE_OFFSET_X, scope),
        value.coerceIn(-MAX_TOOLBAR_BG_IMAGE_OFFSET, MAX_TOOLBAR_BG_IMAGE_OFFSET),
    )

    /** 工具栏背景图片的垂直偏移。 */
    fun toolbarBgImageOffsetY(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        scopedFloat(context, ZgSettingsKeys.TOOLBAR_BG_IMAGE_OFFSET_Y, scope, 0f)
            .coerceIn(-MAX_TOOLBAR_BG_IMAGE_OFFSET, MAX_TOOLBAR_BG_IMAGE_OFFSET)

    fun setToolbarBgImageOffsetY(
        context: Context,
        value: Float,
        scope: AppearanceScope = appearanceScope(context),
    ) = putFloat(
        context,
        writeKey(context, ZgSettingsKeys.TOOLBAR_BG_IMAGE_OFFSET_Y, scope),
        value.coerceIn(-MAX_TOOLBAR_BG_IMAGE_OFFSET, MAX_TOOLBAR_BG_IMAGE_OFFSET),
    )

    /** 工具栏图标圆角比例：1f 为圆形，0f 为方形。 */
    fun toolbarIconCornerRatio(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        scopedFloat(context, ZgSettingsKeys.TOOLBAR_ICON_CORNER_RATIO, scope, DEFAULT_TOOLBAR_ICON_CORNER_RATIO)
            .coerceIn(0f, 1f)

    fun setToolbarIconCornerRatio(
        context: Context,
        value: Float,
        scope: AppearanceScope = appearanceScope(context),
    ) = putFloat(context, writeKey(context, ZgSettingsKeys.TOOLBAR_ICON_CORNER_RATIO, scope), value.coerceIn(0f, 1f))

    /** 工具栏图标大小缩放。 */
    fun toolbarIconScale(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        scopedFloat(context, ZgSettingsKeys.TOOLBAR_ICON_SCALE, scope, DEFAULT_TOOLBAR_ICON_SCALE)
            .coerceIn(MIN_TOOLBAR_ICON_SCALE, MAX_TOOLBAR_ICON_SCALE)

    fun setToolbarIconScale(
        context: Context,
        value: Float,
        scope: AppearanceScope = appearanceScope(context),
    ) = putFloat(
        context,
        writeKey(context, ZgSettingsKeys.TOOLBAR_ICON_SCALE, scope),
        value.coerceIn(MIN_TOOLBAR_ICON_SCALE, MAX_TOOLBAR_ICON_SCALE),
    )

    /** 工具栏图标边框颜色，0 表示跟随皮肤配色。 */
    fun toolbarIconBorderColor(context: Context, scope: AppearanceScope = appearanceScope(context)): Int =
        scopedInt(context, ZgSettingsKeys.TOOLBAR_ICON_BORDER_COLOR, scope, 0)

    fun setToolbarIconBorderColor(
        context: Context,
        value: Int,
        scope: AppearanceScope = appearanceScope(context),
    ) = putInt(context, writeKey(context, ZgSettingsKeys.TOOLBAR_ICON_BORDER_COLOR, scope), value)

    /** 工具栏图标边框粗细（dp）。 */
    fun toolbarIconBorderWidthDp(context: Context, scope: AppearanceScope = appearanceScope(context)): Float =
        scopedFloat(context, ZgSettingsKeys.TOOLBAR_ICON_BORDER_WIDTH_DP, scope, DEFAULT_TOOLBAR_ICON_BORDER_WIDTH_DP)
            .coerceIn(0f, MAX_TOOLBAR_ICON_BORDER_WIDTH_DP)

    fun setToolbarIconBorderWidthDp(
        context: Context,
        value: Float,
        scope: AppearanceScope = appearanceScope(context),
    ) = putFloat(
        context,
        writeKey(context, ZgSettingsKeys.TOOLBAR_ICON_BORDER_WIDTH_DP, scope),
        value.coerceIn(0f, MAX_TOOLBAR_ICON_BORDER_WIDTH_DP),
    )

    /** 工具栏各图标的自选图片表。 */
    fun toolbarIcons(context: Context, scope: AppearanceScope = appearanceScope(context)): Map<String, String> =
        ToolbarIconCodec.decode(scopedString(context, ZgSettingsKeys.TOOLBAR_ICONS, scope, ""))

    fun setToolbarIcons(
        context: Context,
        value: Map<String, String>,
        scope: AppearanceScope = appearanceScope(context),
    ) = putString(
        context,
        writeKey(context, ZgSettingsKeys.TOOLBAR_ICONS, scope),
        ToolbarIconCodec.encode(value),
    )

    /** 外观相关文件的根目录。 */
    fun appearanceDir(context: Context): File =
        File(context.filesDir, APPEARANCE_DIR_NAME).apply { if (!exists()) mkdirs() }

    /** 键盘背景图目录。 */
    fun keyBackgroundImageDir(context: Context): File =
        File(appearanceDir(context), BACKGROUND_SUB_DIR).apply { if (!exists()) mkdirs() }

    /** 按键贴图目录。 */
    fun keyStickerImageDir(context: Context): File =
        File(appearanceDir(context), KEY_STICKER_SUB_DIR).apply { if (!exists()) mkdirs() }

    /** 导入字体目录。 */
    fun fontDir(context: Context): File =
        File(context.filesDir, FONT_DIR_NAME).apply { if (!exists()) mkdirs() }

    /** 按键贴图的绝对路径，文件不在时返回 null。 */
    fun keyStickerImageFile(context: Context, name: String): File? {
        if (name.isEmpty()) return null
        val file = File(keyStickerImageDir(context), name)
        return if (file.isFile) file else null
    }

    /** 当前配置的键盘背景图文件，文件不在时返回 null。 */
    fun keyBackgroundImageFile(context: Context): File? =
        keyBackgroundImageFile(context, appearanceScope(context))

    /** 某套配置的键盘背景图文件，文件不在时返回 null。 */
    fun keyBackgroundImageFile(context: Context, scope: AppearanceScope): File? {
        val name = keyboardBackgroundImage(context, scope).fileName
        if (name.isEmpty()) return null
        val file = File(keyBackgroundImageDir(context), name)
        return if (file.isFile) file else null
    }

    /** 删掉不再被任何一套配置引用的背景图文件。 */
    fun deleteBackgroundImageIfUnused(context: Context, name: String) {
        if (name.isEmpty()) return
        val used = AppearanceScope.all.any { scope ->
            keyboardBackgroundImage(context, scope).fileName == name ||
                toolbarBgImage(context, scope) == name
        }
        if (!used) File(keyBackgroundImageDir(context), name).delete()
    }

    /** 删掉不再被任何一套配置引用的工具栏图标或按键贴图文件。 */
    fun deleteToolbarIconImageIfUnused(context: Context, name: String) {
        if (name.isEmpty() || name == ToolBarShortcuts.BUILTIN_GRID) return
        val used = AppearanceScope.all.any { scope ->
            keyAppearances(context, scope).values.any { it.stickerFile == name } ||
                toolbarIcons(context, scope).values.any { it == name }
        }
        if (!used) File(keyStickerImageDir(context), name).delete()
    }

    /** 导入字体的绝对路径，没设或文件不在时返回 null。 */
    fun keyboardFontFileOrNull(context: Context): File? {
        val name = keyboardFontFile(context)
        if (name.isEmpty()) return null
        return File(fontDir(context), name)
    }

    /**
     * 把一套配置里选中的分段复制到另一套配置。
     *
     * 贴图只搬贴图相关的字段，目标那套自己的键底与边框保留。
     */
    fun copyAppearance(
        context: Context,
        from: AppearanceScope,
        to: AppearanceScope,
        parts: Set<AppearanceCopyPart>,
    ) {
        if (from == to || parts.isEmpty()) return
        if (AppearanceCopyPart.GENERAL in parts) setKeyPreviewEnabled(context, keyPreviewEnabled(context, from), to)
        if (AppearanceCopyPart.BACKGROUND in parts) {
            setKeyboardAlpha(context, keyboardAlpha(context, from), to)
            setKeyboardCornerRadius(context, keyboardCornerRadius(context, from), to)
            setKeyboardBackgroundImage(context, to, keyboardBackgroundImage(context, from))
        }
        if (AppearanceCopyPart.KEYS in parts) {
            setKeyCornerRadius(context, keyCornerRadius(context, from), to)
            setKeyGapDp(context, keyGapDp(context, from), to)
            setKeyFillColor(context, keyFillColor(context, from), to)
            setKeyFillAlpha(context, keyFillAlpha(context, from), to)
            setKeyBorderColor(context, keyBorderColor(context, from), to)
            setKeyBorderAlpha(context, keyBorderAlpha(context, from), to)
            setKeyBorderWidthDp(context, keyBorderWidthDp(context, from), to)
            setKeyShadowEnabled(context, keyShadowEnabled(context, from), to)
            setCandidatePillAlpha(context, candidatePillAlpha(context, from), to)
            setCandidatePillColor(context, candidatePillColor(context, from), to)
            // 逐键只搬边框与键底，贴图那一份单独复制
            val merged = LinkedHashMap(keyAppearances(context, to))
            keyAppearances(context, from).forEach { (id, source) ->
                val current = merged[id] ?: KeyAppearance()
                val next = current
                    .withBorder(source.borderColor, source.borderAlpha, source.borderWidthDp)
                    .withFill(source.fillColor, source.fillAlpha)
                if (next.isEmpty) merged.remove(id) else merged[id] = next
            }
            setKeyAppearances(context, merged, to)
        }
        if (AppearanceCopyPart.TOOLBAR in parts) {
            setToolbarBgColor(context, toolbarBgColor(context, from), to)
            setToolbarBgAlpha(context, toolbarBgAlpha(context, from), to)
            setToolbarBgImage(context, toolbarBgImage(context, from), to)
            setToolbarBgImageAlpha(context, toolbarBgImageAlpha(context, from), to)
            setToolbarBgImageScale(context, toolbarBgImageScale(context, from), to)
            setToolbarBgImageOffsetX(context, toolbarBgImageOffsetX(context, from), to)
            setToolbarBgImageOffsetY(context, toolbarBgImageOffsetY(context, from), to)
            setToolbarIconCornerRatio(context, toolbarIconCornerRatio(context, from), to)
            setToolbarIconScale(context, toolbarIconScale(context, from), to)
            setToolbarIconBorderColor(context, toolbarIconBorderColor(context, from), to)
            setToolbarIconBorderWidthDp(context, toolbarIconBorderWidthDp(context, from), to)
            setToolbarIcons(context, toolbarIcons(context, from), to)
        }
        if (AppearanceCopyPart.STICKER in parts) {
            // 贴图按 id 合并进目标表，其它字段保持目标那套的样子
            val merged = LinkedHashMap(keyAppearances(context, to))
            keyAppearances(context, from).forEach { (id, source) ->
                if (!source.hasSticker) return@forEach
                val current = merged[id] ?: KeyAppearance()
                val next = current.withSticker(
                    file = source.stickerFile,
                    scale = source.stickerScale,
                    rotation = source.stickerRotation,
                    alpha = source.stickerAlpha,
                    centerX = source.stickerCenterX,
                    centerY = source.stickerCenterY,
                )
                if (next.isEmpty) merged.remove(id) else merged[id] = next
            }
            setKeyAppearances(context, merged, to)
        }
        if (AppearanceCopyPart.FONT in parts) {
            setKeyboardFontFamily(context, keyboardFontFamily(context, from), to)
            setKeyboardFontFile(context, keyboardFontFile(context, from), to)
            setKeyboardFontScale(context, keyboardFontScale(context, from), to)
            setCandidateTextScale(context, candidateTextScale(context, from), to)
            setKeyboardFontColor(context, keyboardFontColor(context, from), to)
        }
        if (AppearanceCopyPart.EFFECTS in parts) copyEffects(context, from, to)
    }

    /** 把一套配置的特效整份写到另一套自己的键上，那套从此不再跟随主主题的特效。 */
    private fun copyEffects(context: Context, from: AppearanceScope, to: AppearanceScope) {
        val config = effectConfig(context, from)
        val stickerNames = keyStickerImageNames(context, from)
        val target = writableScope(context, to)
        fun key(name: String): String = ZgSettingsKeys.scopedKey(name, target)
        prefs(context).edit()
            .putBoolean(key(ZgSettingsKeys.EFFECTS_ENABLED), config.enabled)
            .putString(key(ZgSettingsKeys.BOARD_COLOR_EFFECT), config.boardEffect.id)
            .putString(key(ZgSettingsKeys.BOARD_EFFECT_COLOR_MODE), config.boardColorMode)
            .putString(key(ZgSettingsKeys.BOARD_EFFECT_COLOR_PRESET), config.boardColorPreset)
            .putString(
                key(ZgSettingsKeys.BOARD_EFFECT_CUSTOM_COLORS),
                EffectColorPresets.encodeCustomColors(config.boardCustomColors),
            )
            .putInt(key(ZgSettingsKeys.BOARD_EFFECT_CUSTOM_COLOR), config.boardCustomColors.firstOrNull() ?: 0)
            .putFloat(key(ZgSettingsKeys.BOARD_EFFECT_SCALE), config.boardEffectScale)
            .putString(key(ZgSettingsKeys.KEY_COLOR_EFFECT), config.keyEffect.id)
            .putString(key(ZgSettingsKeys.KEY_EFFECT_COLOR_MODE), config.keyColorMode)
            .putString(key(ZgSettingsKeys.KEY_EFFECT_COLOR_PRESET), config.keyColorPreset)
            .putString(
                key(ZgSettingsKeys.KEY_EFFECT_CUSTOM_COLORS),
                EffectColorPresets.encodeCustomColors(config.keyCustomColors),
            )
            .putInt(key(ZgSettingsKeys.KEY_EFFECT_CUSTOM_COLOR), config.keyCustomColors.firstOrNull() ?: 0)
            .putString(key(ZgSettingsKeys.KEY_MOTION_EFFECT), config.motionEffect.id)
            .putFloat(key(ZgSettingsKeys.KEY_MOTION_INTENSITY), config.motionIntensity)
            .putString(key(ZgSettingsKeys.KEY_STICKER_EMOJIS), config.stickerEmojis.joinToString("\n"))
            .putString(key(ZgSettingsKeys.KEY_STICKER_IMAGES), stickerNames.joinToString("\n"))
            .putFloat(key(ZgSettingsKeys.KEY_STICKER_SCALE), config.stickerScale)
            .apply()
    }

    /**
     * 把一套配置提升为主主题：先把它当前看到的外观整份写到自己的键上，再让其他配置来继承。
     */
    fun promoteToMainScope(context: Context, scope: AppearanceScope) {
        if (appearanceMainScope(context) == scope) return
        val look = keyboardLook(context, scope)
        val effects = effectConfig(context, scope)
        val stickerNames = keyStickerImageNames(context, scope)
        val preview = keyPreviewEnabled(context, scope)
        val boardAlpha = keyboardAlpha(context, scope)
        val keyCorner = keyCornerRadius(context, scope)
        val boardCorner = keyboardCornerRadius(context, scope)
        val gap = keyGapDp(context, scope)
        putString(context, ZgSettingsKeys.APPEARANCE_MAIN_SCOPE, scope.code)
        setKeyPreviewEnabled(context, preview, scope)
        setKeyboardAlpha(context, boardAlpha, scope)
        setKeyCornerRadius(context, keyCorner, scope)
        setKeyboardCornerRadius(context, boardCorner, scope)
        setKeyGapDp(context, gap, scope)
        setKeyFillColor(context, look.keyFillColor, scope)
        setKeyFillAlpha(context, look.keyFillAlpha, scope)
        setKeyBorderColor(context, look.keyBorderColor, scope)
        setKeyBorderAlpha(context, look.keyBorderAlpha, scope)
        setKeyBorderWidthDp(context, look.keyBorderWidthDp, scope)
        setKeyShadowEnabled(context, look.keyShadowEnabled, scope)
        setKeyAppearances(context, look.keyAppearances, scope)
        setKeyboardFontFamily(context, look.fontFamily, scope)
        setKeyboardFontFile(context, look.fontFile, scope)
        setKeyboardFontScale(context, look.fontScale, scope)
        setCandidatePillAlpha(context, look.candidatePillAlpha, scope)
        setCandidatePillColor(context, look.candidatePillColor, scope)
        setCandidateTextScale(context, look.candidateTextScale, scope)
        setKeyboardFontColor(context, look.fontColor, scope)
        setToolbarBgColor(context, look.toolbarBgColor, scope)
        setToolbarBgAlpha(context, look.toolbarBgAlpha, scope)
        setToolbarBgImage(context, look.toolbarBgImage, scope)
        setToolbarBgImageAlpha(context, look.toolbarBgImageAlpha, scope)
        setToolbarBgImageScale(context, look.toolbarBgImageScale, scope)
        setToolbarBgImageOffsetX(context, look.toolbarBgImageOffsetX, scope)
        setToolbarBgImageOffsetY(context, look.toolbarBgImageOffsetY, scope)
        setToolbarIconCornerRatio(context, look.toolbarIconCornerRatio, scope)
        setToolbarIconScale(context, look.toolbarIconScale, scope)
        setToolbarIconBorderColor(context, look.toolbarIconBorderColor, scope)
        setToolbarIconBorderWidthDp(context, look.toolbarIconBorderWidthDp, scope)
        setToolbarIcons(context, look.toolbarIcons, scope)
        setKeyboardBackgroundImage(
            context,
            scope.copy(orientation = KeyboardOrientation.PORTRAIT),
            look.backgrounds.portrait,
        )
        setKeyboardBackgroundImage(
            context,
            scope.copy(orientation = KeyboardOrientation.LANDSCAPE),
            look.backgrounds.landscape,
        )
        setEffectsEnabled(context, effects.enabled)
        setBoardColorEffect(context, effects.boardEffect.id)
        setBoardEffectColorMode(context, effects.boardColorMode)
        setBoardEffectColorPreset(context, effects.boardColorPreset)
        setBoardEffectCustomColors(context, effects.boardCustomColors)
        setBoardEffectScale(context, effects.boardEffectScale)
        setKeyColorEffect(context, effects.keyEffect.id)
        setKeyEffectColorMode(context, effects.keyColorMode)
        setKeyEffectColorPreset(context, effects.keyColorPreset)
        setKeyEffectCustomColors(context, effects.keyCustomColors)
        setKeyMotionEffect(context, effects.motionEffect.id)
        setKeyMotionIntensity(context, effects.motionIntensity)
        setKeyStickerEmojis(context, effects.stickerEmojis)
        setKeyStickerImageNames(context, stickerNames)
        setKeyStickerScale(context, effects.stickerScale)
    }

    /** 某套配置的整套外观设置，输入法读皮肤时一次取完。 */
    fun keyboardLook(context: Context, scope: AppearanceScope = appearanceScope(context)): KeyboardLook = KeyboardLook(
        backgrounds = keyboardBackgrounds(context, scope),
        keyFillColor = keyFillColor(context, scope),
        keyFillAlpha = keyFillAlpha(context, scope),
        keyBorderColor = keyBorderColor(context, scope),
        keyBorderAlpha = keyBorderAlpha(context, scope),
        keyBorderWidthDp = keyBorderWidthDp(context, scope),
        keyShadowEnabled = keyShadowEnabled(context, scope),
        keyAppearances = keyAppearances(context, scope),
        fontFamily = keyboardFontFamily(context, scope),
        fontFile = keyboardFontFile(context, scope),
        fontScale = keyboardFontScale(context, scope),
        candidatePillAlpha = candidatePillAlpha(context, scope),
        candidatePillColor = candidatePillColor(context, scope),
        candidateTextScale = candidateTextScale(context, scope),
        fontColor = keyboardFontColor(context, scope),
        toolbarBgColor = toolbarBgColor(context, scope),
        toolbarBgAlpha = toolbarBgAlpha(context, scope),
        toolbarBgImage = toolbarBgImage(context, scope),
        toolbarBgImageAlpha = toolbarBgImageAlpha(context, scope),
        toolbarBgImageScale = toolbarBgImageScale(context, scope),
        toolbarBgImageOffsetX = toolbarBgImageOffsetX(context, scope),
        toolbarBgImageOffsetY = toolbarBgImageOffsetY(context, scope),
        toolbarIconCornerRatio = toolbarIconCornerRatio(context, scope),
        toolbarIconScale = toolbarIconScale(context, scope),
        toolbarIconBorderColor = toolbarIconBorderColor(context, scope),
        toolbarIconBorderWidthDp = toolbarIconBorderWidthDp(context, scope),
        toolbarIcons = toolbarIcons(context, scope),
    )

    /** 先读本配置的背景值，没有依次回落到朝向后缀与不带后缀的旧键。 */
    private fun backgroundString(
        context: Context,
        scope: AppearanceScope,
        key: String,
        defaultValue: String,
    ): String {
        val name = backgroundName(context, scope, key)
        return prefs(context).getString(name, defaultValue) ?: defaultValue
    }

    /** 先读本配置的背景数值，没有依次回落到朝向后缀与不带后缀的旧键。 */
    private fun backgroundFloat(
        context: Context,
        scope: AppearanceScope,
        key: String,
        defaultValue: Float,
    ): Float = prefs(context).getFloat(backgroundName(context, scope, key), defaultValue)

    /** 背景值实际所在的键名：本配置 → 主主题 → 旧布局+朝向 → 旧朝向 → 无后缀。 */
    private fun backgroundName(context: Context, scope: AppearanceScope, key: String): String =
        inheritedName(context, key, scope, allowOrientation = true)

    /** 先读本配置的值，没有就依次回落到主主题与旧版全局那一份。 */
    private fun scopedName(context: Context, key: String, scope: AppearanceScope): String =
        inheritedName(context, key, scope, allowOrientation = false)

    /** 外观值实际所在的键名。 */
    private fun inheritedName(
        context: Context,
        key: String,
        scope: AppearanceScope,
        allowOrientation: Boolean,
    ): String {
        val main = appearanceMainScope(context)
        val source = if (main == null || main == scope || scopeModified(context, scope)) {
            scope
        } else if (allowOrientation && main.orientation != scope.orientation) {
            backgroundSource(context, main, scope, key)
        } else {
            main
        }
        return valueName(context, source, key, allowOrientation, orientation = scope.orientation)
    }

    /** 背景图按朝向分开存，主主题的另一个朝向有这个键时优先用它。 */
    private fun backgroundSource(
        context: Context,
        main: AppearanceScope,
        scope: AppearanceScope,
        key: String,
    ): AppearanceScope {
        if (main.orientation == scope.orientation) return main
        val oriented = main.copy(orientation = scope.orientation)
        return if (hasOwnKey(context, oriented, key)) oriented else main
    }

    /** 某套配置的某个外观键有没有自己的值。 */
    private fun hasOwnKey(context: Context, scope: AppearanceScope, key: String): Boolean {
        val prefs = prefs(context)
        return prefs.contains(ZgSettingsKeys.scopedKey(key, scope)) ||
            prefs.contains(ZgSettingsKeys.legacyScopedKey(key, scope)) ||
            (key in ZgSettingsKeys.BACKGROUND_KEYS &&
                prefs.contains(ZgSettingsKeys.backgroundKey(key, scope.orientation)))
    }

    /** 一套配置自己的键名：新键 → 旧布局+朝向 → 旧朝向 → 无后缀。 */
    private fun valueName(
        context: Context,
        scope: AppearanceScope,
        key: String,
        allowOrientation: Boolean,
        orientation: KeyboardOrientation = scope.orientation,
    ): String {
        val prefs = prefs(context)
        val own = ZgSettingsKeys.scopedKey(key, scope)
        if (prefs.contains(own)) return own
        val legacy = ZgSettingsKeys.legacyScopedKey(key, scope)
        if (prefs.contains(legacy)) return legacy
        if (allowOrientation) {
            val byOrientation = ZgSettingsKeys.backgroundKey(key, orientation)
            if (prefs.contains(byOrientation)) return byOrientation
        }
        return key
    }

    private fun scopedString(context: Context, key: String, scope: AppearanceScope, defaultValue: String): String =
        prefs(context).getString(scopedName(context, key, scope), defaultValue) ?: defaultValue

    private fun scopedFloat(context: Context, key: String, scope: AppearanceScope, defaultValue: Float): Float =
        prefs(context).getFloat(scopedName(context, key, scope), defaultValue)

    private fun scopedInt(context: Context, key: String, scope: AppearanceScope, defaultValue: Int): Int =
        prefs(context).getInt(scopedName(context, key, scope), defaultValue)

    private fun scopedBoolean(context: Context, key: String, scope: AppearanceScope, defaultValue: Boolean): Boolean =
        prefs(context).getBoolean(scopedName(context, key, scope), defaultValue)

    /** 同一份几何设置按形态分开放。 */
    private fun formKey(context: Context, key: String): String = "$key@${keyboardProfile(context)}"

    /** 先读本形态的值，没有就回落到不带形态的旧值。 */
    private fun formFloat(context: Context, key: String, defaultValue: Float): Float {
        val prefs = prefs(context)
        val form = formKey(context, key)
        return if (prefs.contains(form)) prefs.getFloat(form, defaultValue) else prefs.getFloat(key, defaultValue)
    }

    /** 同时写本形态与不带形态的键，没用过的形态就有一个起点。 */
    private fun putFormFloat(context: Context, key: String, value: Float) {
        prefs(context).edit()
            .putFloat(formKey(context, key), value)
            .putFloat(key, value)
            .apply()
    }

    private fun formBoolean(context: Context, key: String, defaultValue: Boolean): Boolean {
        val prefs = prefs(context)
        val form = formKey(context, key)
        return if (prefs.contains(form)) prefs.getBoolean(form, defaultValue) else prefs.getBoolean(key, defaultValue)
    }

    private fun putFormBoolean(context: Context, key: String, value: Boolean) {
        prefs(context).edit()
            .putBoolean(formKey(context, key), value)
            .putBoolean(key, value)
            .apply()
    }

    /** 应用内更新的通道。 */
    fun updateChannel(context: Context): String =
        getString(context, ZgSettingsKeys.UPDATE_CHANNEL, ZgSettingsKeys.UPDATE_CHANNEL_STABLE)

    fun setUpdateChannel(context: Context, value: String) =
        putString(context, ZgSettingsKeys.UPDATE_CHANNEL, value)

    /** 上次检查更新的时刻（毫秒），没查过时是 0。 */
    fun updateLastCheckMs(context: Context): Long =
        getLong(context, ZgSettingsKeys.UPDATE_LAST_CHECK_MS, 0L)

    fun setUpdateLastCheckMs(context: Context, value: Long) =
        putLong(context, ZgSettingsKeys.UPDATE_LAST_CHECK_MS, value)

    /** 用户忽略过的版本，没忽略过时是 0。 */
    fun ignoredUpdateCode(context: Context): Int =
        getInt(context, ZgSettingsKeys.IGNORED_UPDATE_CODE, 0)

    fun setIgnoredUpdateCode(context: Context, value: Int) =
        putInt(context, ZgSettingsKeys.IGNORED_UPDATE_CODE, value)

    /** 更新提示开关，默认开。 */
    fun updateNoticeEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.UPDATE_NOTICE_ENABLED, true)

    fun setUpdateNoticeEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.UPDATE_NOTICE_ENABLED, value)

    /** 最近一次检查到的可用版本号。 */
    fun updateNoticeCode(context: Context): Int =
        getInt(context, ZgSettingsKeys.UPDATE_NOTICE_CODE, 0)

    fun setUpdateNoticeCode(context: Context, value: Int) =
        putInt(context, ZgSettingsKeys.UPDATE_NOTICE_CODE, value)

    /** 词库同步方式。 */
    fun syncMode(context: Context): String =
        getString(context, ZgSettingsKeys.SYNC_MODE, ZgSettingsKeys.SYNC_MODE_OFF)

    fun setSyncMode(context: Context, value: String) =
        putString(context, ZgSettingsKeys.SYNC_MODE, value)

    fun syncWebDavUrl(context: Context): String =
        getString(context, ZgSettingsKeys.SYNC_WEBDAV_URL, "")

    fun setSyncWebDavUrl(context: Context, value: String) =
        putString(context, ZgSettingsKeys.SYNC_WEBDAV_URL, value)

    fun syncWebDavUser(context: Context): String =
        getString(context, ZgSettingsKeys.SYNC_WEBDAV_USER, "")

    fun setSyncWebDavUser(context: Context, value: String) =
        putString(context, ZgSettingsKeys.SYNC_WEBDAV_USER, value)

    fun syncWebDavPath(context: Context): String =
        getString(context, ZgSettingsKeys.SYNC_WEBDAV_PATH, "")

    fun setSyncWebDavPath(context: Context, value: String) =
        putString(context, ZgSettingsKeys.SYNC_WEBDAV_PATH, value)

    fun syncCloudUrl(context: Context): String =
        getString(context, ZgSettingsKeys.SYNC_CLOUD_URL, "")

    fun setSyncCloudUrl(context: Context, value: String) =
        putString(context, ZgSettingsKeys.SYNC_CLOUD_URL, value)

    fun syncCloudUser(context: Context): String =
        getString(context, ZgSettingsKeys.SYNC_CLOUD_USER, "")

    fun setSyncCloudUser(context: Context, value: String) =
        putString(context, ZgSettingsKeys.SYNC_CLOUD_USER, value)

    /** 云端账号的 PBKDF2 派生盐（Base64），换设备登录时从服务器重新取。 */
    fun syncCloudSalt(context: Context): String =
        getString(context, ZgSettingsKeys.SYNC_CLOUD_SALT, "")

    fun setSyncCloudSalt(context: Context, value: String) =
        putString(context, ZgSettingsKeys.SYNC_CLOUD_SALT, value)

    fun syncLastAt(context: Context): Long =
        getLong(context, ZgSettingsKeys.SYNC_LAST_AT, 0L)

    fun setSyncLastAt(context: Context, value: Long) =
        putLong(context, ZgSettingsKeys.SYNC_LAST_AT, value)

    fun syncLastResult(context: Context): String =
        getString(context, ZgSettingsKeys.SYNC_LAST_RESULT, "")

    fun setSyncLastResult(context: Context, value: String) =
        putString(context, ZgSettingsKeys.SYNC_LAST_RESULT, value)

    fun syncLastLocalHash(context: Context): String =
        getString(context, ZgSettingsKeys.SYNC_LAST_LOCAL_HASH, "")

    fun setSyncLastLocalHash(context: Context, value: String) =
        putString(context, ZgSettingsKeys.SYNC_LAST_LOCAL_HASH, value)

    fun syncLastRemoteHash(context: Context): String =
        getString(context, ZgSettingsKeys.SYNC_LAST_REMOTE_HASH, "")

    fun setSyncLastRemoteHash(context: Context, value: String) =
        putString(context, ZgSettingsKeys.SYNC_LAST_REMOTE_HASH, value)

    fun syncLastRemoteAt(context: Context): Long =
        getLong(context, ZgSettingsKeys.SYNC_LAST_REMOTE_AT, 0L)

    fun setSyncLastRemoteAt(context: Context, value: Long) =
        putLong(context, ZgSettingsKeys.SYNC_LAST_REMOTE_AT, value)

    fun syncDeviceId(context: Context): String =
        getString(context, ZgSettingsKeys.SYNC_DEVICE_ID, "")

    fun setSyncDeviceId(context: Context, value: String) =
        putString(context, ZgSettingsKeys.SYNC_DEVICE_ID, value)

    fun syncForcePush(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.SYNC_FORCE_PUSH, false)

    fun setSyncForcePush(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.SYNC_FORCE_PUSH, value)

    fun syncBaseTarget(context: Context): String =
        getString(context, ZgSettingsKeys.SYNC_BASE_TARGET, "")

    fun setSyncBaseTarget(context: Context, value: String) =
        putString(context, ZgSettingsKeys.SYNC_BASE_TARGET, value)

    fun syncLastAttempt(context: Context): Long =
        getLong(context, ZgSettingsKeys.SYNC_LAST_ATTEMPT, 0L)

    fun setSyncLastAttempt(context: Context, value: Long) =
        putLong(context, ZgSettingsKeys.SYNC_LAST_ATTEMPT, value)

    fun syncClipboardEnabled(context: Context): Boolean =
        getBoolean(context, ZgSettingsKeys.SYNC_CLIPBOARD_ENABLED, false)

    fun setSyncClipboardEnabled(context: Context, value: Boolean) =
        putBoolean(context, ZgSettingsKeys.SYNC_CLIPBOARD_ENABLED, value)

    fun syncLastDevice(context: Context): String =
        getString(context, ZgSettingsKeys.SYNC_LAST_DEVICE, "").trim()

    fun setSyncLastDevice(context: Context, value: String) =
        putString(context, ZgSettingsKeys.SYNC_LAST_DEVICE, value.trim())

    fun syncClipboardLastDevice(context: Context): String =
        getString(context, ZgSettingsKeys.SYNC_CLIPBOARD_LAST_DEVICE, "").trim()

    fun setSyncClipboardLastDevice(context: Context, value: String) =
        putString(context, ZgSettingsKeys.SYNC_CLIPBOARD_LAST_DEVICE, value.trim())

    fun syncClipboardLastAt(context: Context): Long =
        getLong(context, ZgSettingsKeys.SYNC_CLIPBOARD_LAST_AT, 0L)

    fun setSyncClipboardLastAt(context: Context, value: Long) =
        putLong(context, ZgSettingsKeys.SYNC_CLIPBOARD_LAST_AT, value)

    /** 读取系统默认的手机/平板型号名字（如 Xiaomi 18 Fold）。 */
    fun defaultDeviceName(context: Context): String {
        val market = listOf(
            "ro.product.marketname",
            "ro.product.vendor.marketname",
            "ro.config.marketing_name",
            "ro.vendor.oplus.market.name",
            "ro.vivo.market.name",
            "ro.oppo.market.name",
        ).firstNotNullOfOrNull { key ->
            readSystemProperty(key).takeIf { it.isNotBlank() }
        }
        if (!market.isNullOrBlank()) return sanitizeDeviceNameValue(market)

        val globalName = runCatching {
            android.provider.Settings.Global.getString(
                context.contentResolver,
                android.provider.Settings.Global.DEVICE_NAME,
            )
        }.getOrNull()?.let(::sanitizeDeviceNameValue)
        if (!globalName.isNullOrBlank()) return globalName

        val manufacturer = android.os.Build.MANUFACTURER.orEmpty().trim()
        val model = android.os.Build.MODEL.orEmpty().trim()
        val raw = when {
            model.isEmpty() && manufacturer.isEmpty() -> "Android 设备"
            manufacturer.isEmpty() || model.startsWith(manufacturer, ignoreCase = true) -> model
            else -> "${manufacturer.replaceFirstChar { it.uppercase() }} $model"
        }
        return sanitizeDeviceNameValue(raw).ifEmpty { "Android 设备" }
    }

    private fun sanitizeDeviceNameValue(raw: String): String =
        raw.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim().take(48).trim()

    private fun readSystemProperty(key: String): String = runCatching {
        val clazz = Class.forName("android.os.SystemProperties")
        val get = clazz.getMethod("get", String::class.java, String::class.java)
        (get.invoke(null, key, "") as? String).orEmpty().trim()
    }.getOrDefault("")

    /** 用户显式填写的设备名（未填或已恢复默认时为空串）。 */
    fun rawCustomDeviceName(context: Context): String =
        getString(context, ZgSettingsKeys.DEVICE_NAME, "").trim()

    /** 当前生效的本机设备名（用户自定义名优先，回落系统型号名）。 */
    fun deviceName(context: Context): String =
        rawCustomDeviceName(context).ifEmpty { defaultDeviceName(context) }

    /** 当前本机的稳定设备 ID（跨改名不变，与同步客户端 ID 共用）。 */
    fun deviceId(context: Context): String {
        val current = syncDeviceId(context).trim()
        if (current.isNotEmpty()) return current
        val generated = "android-" + java.util.UUID.randomUUID().toString().take(8)
        setSyncDeviceId(context, generated)
        return generated
    }

    fun setDeviceName(context: Context, value: String) {
        val clean = value.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim().take(48)
        val def = defaultDeviceName(context)
        putString(context, ZgSettingsKeys.DEVICE_NAME, if (clean == def) "" else clean)
    }

    /** 用户自定义头像的本地存储文件。 */
    fun userAvatarFile(context: Context): File = File(context.applicationContext.filesDir, "user_avatar.png")

    fun userAvatarUpdatedAt(context: Context): Long =
        getLong(context, ZgSettingsKeys.USER_AVATAR_UPDATED_AT, 0L)

    fun setUserAvatarUpdatedAt(context: Context, value: Long) =
        putLong(context, ZgSettingsKeys.USER_AVATAR_UPDATED_AT, value)

    fun getString(context: Context, key: String, defaultValue: String): String =
        prefs(context).getString(key, defaultValue) ?: defaultValue

    fun getLong(context: Context, key: String, defaultValue: Long): Long =
        prefs(context).getLong(key, defaultValue)

    fun putLong(context: Context, key: String, value: Long) {
        prefs(context).edit().putLong(key, value).apply()
    }

    fun getBoolean(context: Context, key: String, defaultValue: Boolean): Boolean =
        prefs(context).getBoolean(key, defaultValue)

    fun getFloat(context: Context, key: String, defaultValue: Float): Float =
        prefs(context).getFloat(key, defaultValue)

    fun getInt(context: Context, key: String, defaultValue: Int): Int =
        prefs(context).getInt(key, defaultValue)

    fun putString(context: Context, key: String, value: String) {
        prefs(context).edit().putString(key, value).apply()
    }

    fun putInt(context: Context, key: String, value: Int) {
        prefs(context).edit().putInt(key, value).apply()
    }

    fun putBoolean(context: Context, key: String, value: Boolean) {
        prefs(context).edit().putBoolean(key, value).apply()
    }

    fun putFloat(context: Context, key: String, value: Float) {
        prefs(context).edit().putFloat(key, value).apply()
    }

    /** 监听设置变化，回调在写设置那一侧的主线程。 */
    fun addChangeListener(context: Context, listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs(context).registerOnSharedPreferenceChangeListener(listener)
    }

    fun removeChangeListener(context: Context, listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs(context).unregisterOnSharedPreferenceChangeListener(listener)
    }

    /** 设置文件本身，主题打包与套用时整批读写。 */
    internal fun sharedPreferences(context: Context): SharedPreferences = prefs(context)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
