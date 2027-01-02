// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.app

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.UnderlineSpan
import android.view.inputmethod.InputConnection
import android.util.Log
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.KeyCharacterMap
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputMethod
import android.view.inputmethod.InlineSuggestion
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.ImageViewStyle
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import androidx.window.layout.WindowLayoutInfo
import dev.yunluo.zheguang.core.AdaptiveEmailSuffixes
import dev.yunluo.zheguang.core.AdaptiveHitContext
import dev.yunluo.zheguang.core.AppLanguageMemory
import dev.yunluo.zheguang.core.AppearanceScope
import dev.yunluo.zheguang.core.AutoCapMode
import dev.yunluo.zheguang.core.AutoSpacing
import dev.yunluo.zheguang.core.BackspaceDeleteCheck
import dev.yunluo.zheguang.core.BackspaceDemoteTracker
import dev.yunluo.zheguang.core.BackspaceRecall
import dev.yunluo.zheguang.core.CandidateBarBounds
import dev.yunluo.zheguang.core.ClipboardIntent
import dev.yunluo.zheguang.core.ClipboardPasteSuggestion
import dev.yunluo.zheguang.core.ContextualRegret
import dev.yunluo.zheguang.core.CorrectionStrength
import dev.yunluo.zheguang.core.DeleteVerifyResult
import dev.yunluo.zheguang.core.DevicePosture
import dev.yunluo.zheguang.core.FoldGeometry
import dev.yunluo.zheguang.core.DeviceSnapshot
import dev.yunluo.zheguang.core.EditRow
import dev.yunluo.zheguang.core.EditRowPreset
import dev.yunluo.zheguang.core.EmailSuffixes
import dev.yunluo.zheguang.core.EnglishFluency
import dev.yunluo.zheguang.core.EnterAction
import dev.yunluo.zheguang.core.FieldInputDecision
import dev.yunluo.zheguang.core.FieldInputPolicy
import dev.yunluo.zheguang.core.FieldPageOverride
import dev.yunluo.zheguang.core.FormulaCalc
import dev.yunluo.zheguang.core.HitPriorMode
import dev.yunluo.zheguang.core.InputScene
import dev.yunluo.zheguang.core.KeyTouchProfile
import dev.yunluo.zheguang.core.PostVoiceEditLearner
import dev.yunluo.zheguang.core.PunctLanguage
import dev.yunluo.zheguang.core.RollbackAction
import dev.yunluo.zheguang.core.RollbackInstruction
import dev.yunluo.zheguang.core.RollbackStack
import dev.yunluo.zheguang.core.SceneClassifier
import dev.yunluo.zheguang.core.SceneProfile
import dev.yunluo.zheguang.core.SessionTopicCache
import dev.yunluo.zheguang.core.SmartConversions
import dev.yunluo.zheguang.core.SmartPunctuation
import dev.yunluo.zheguang.core.TransientLanguage
import dev.yunluo.zheguang.core.VoiceDisfluencyClean
import dev.yunluo.zheguang.core.VoicePolishPreset
import dev.yunluo.zheguang.core.withEnterAction
import dev.yunluo.zheguang.speech.VoicePolishClient
import dev.yunluo.zheguang.core.FuzzyPinyinRules
import dev.yunluo.zheguang.core.FuzzyReadings
import dev.yunluo.zheguang.core.HardwareAction
import dev.yunluo.zheguang.core.HardwareKey
import dev.yunluo.zheguang.core.HardwareKeyState
import dev.yunluo.zheguang.core.HanVariant
import dev.yunluo.zheguang.core.HanziReadings
import dev.yunluo.zheguang.core.HostInputDismissPolicy
import dev.yunluo.zheguang.core.ModelContext
import dev.yunluo.zheguang.core.HardwareKeys
import dev.yunluo.zheguang.core.HardwareLanguage
import dev.yunluo.zheguang.core.InkStroke
import dev.yunluo.zheguang.core.JapaneseLearned
import dev.yunluo.zheguang.core.KeyAction
import dev.yunluo.zheguang.core.KeyBubbleCell
import dev.yunluo.zheguang.core.KeyBubbleKind
import dev.yunluo.zheguang.core.KeyFlick
import dev.yunluo.zheguang.core.KeyKind
import dev.yunluo.zheguang.core.KeyRect
import dev.yunluo.zheguang.core.KeySpec
import dev.yunluo.zheguang.core.KeyboardEffectConfig
import dev.yunluo.zheguang.core.KeyboardLayoutKind
import dev.yunluo.zheguang.core.KeyboardLayouts
import dev.yunluo.zheguang.core.KeyboardMetrics
import dev.yunluo.zheguang.core.KeyboardMetricsCalculator
import dev.yunluo.zheguang.core.KeyboardSpec
import dev.yunluo.zheguang.core.NineSplit
import dev.yunluo.zheguang.core.OneHandedLayout
import dev.yunluo.zheguang.core.Punctuation
import dev.yunluo.zheguang.core.PunctuationPairs
import dev.yunluo.zheguang.core.QuickPhrase
import dev.yunluo.zheguang.core.QuickPunctuation
import dev.yunluo.zheguang.core.ShapeLearned
import dev.yunluo.zheguang.core.SplitTuning
import dev.yunluo.zheguang.core.StrokeKeys
import dev.yunluo.zheguang.core.Syllables
import dev.yunluo.zheguang.core.CangjieRoots
import dev.yunluo.zheguang.core.ZhuyinKeys
import dev.yunluo.zheguang.core.ZhuyinTones
import dev.yunluo.zheguang.core.ThemeTokens
import dev.yunluo.zheguang.core.OnlineTranslateProvider
import dev.yunluo.zheguang.core.TranslateEngineMode
import dev.yunluo.zheguang.core.TranslateLanguage
import dev.yunluo.zheguang.translate.OnlineModelResolver
import dev.yunluo.zheguang.translate.TranslateModelDownloadManager
import dev.yunluo.zheguang.core.CommitSource
import dev.yunluo.zheguang.core.TypingStats
import dev.yunluo.zheguang.core.TypingStatsRepository
import dev.yunluo.zheguang.core.TypingStatsSession
import dev.yunluo.zheguang.core.UserDictRepository
import dev.yunluo.zheguang.core.UserDictSync
import dev.yunluo.zheguang.core.UserPriorityOrder
import dev.yunluo.zheguang.core.UserWordEntry
import dev.yunluo.zheguang.core.UserWords
import dev.yunluo.zheguang.core.VoiceCorrectionRules
import dev.yunluo.zheguang.core.VoiceCorrector
import dev.yunluo.zheguang.core.VoiceDictCorrector
import dev.yunluo.zheguang.core.VoiceHotwords
import dev.yunluo.zheguang.core.SymbolNames
import dev.yunluo.zheguang.core.ToolBarShortcuts
import dev.yunluo.zheguang.core.withActiveTools
import dev.yunluo.zheguang.core.withToolNoticeDot
import dev.yunluo.zheguang.core.withToolState
import dev.yunluo.zheguang.core.AppWords
import dev.yunluo.zheguang.core.AssociationTable
import dev.yunluo.zheguang.core.ContinuationTable
import dev.yunluo.zheguang.core.PinyinLexicon
import dev.yunluo.zheguang.core.PredictionPolicy
import dev.yunluo.zheguang.core.PredictionFeedback
import dev.yunluo.zheguang.core.PredictionFusion
import dev.yunluo.zheguang.core.PredictionSource
import dev.yunluo.zheguang.core.PredictionRanker
import dev.yunluo.zheguang.core.SentenceGuessModels
import dev.yunluo.zheguang.core.SessionContext
import dev.yunluo.zheguang.core.ChineseAssociation
import dev.yunluo.zheguang.core.CantoneseLearned
import dev.yunluo.zheguang.core.EnglishLearned
import dev.yunluo.zheguang.core.GlidePoint
import dev.yunluo.zheguang.core.GlideTrail
import dev.yunluo.zheguang.core.WordPairs
import dev.yunluo.zheguang.core.YueSyllables
import dev.yunluo.zheguang.engine.CompactWordSet
import dev.yunluo.zheguang.engine.Correction
import dev.yunluo.zheguang.engine.CorrectionCoverage
import dev.yunluo.zheguang.engine.CorrectionProbe
import dev.yunluo.zheguang.engine.CorrectionResult
import dev.yunluo.zheguang.engine.DoublePinyin
import dev.yunluo.zheguang.engine.DoublePinyinGlideDecoder
import dev.yunluo.zheguang.engine.DoublePinyinScheme
import dev.yunluo.zheguang.engine.EnglishBigram
import dev.yunluo.zheguang.engine.EnglishDictionary
import dev.yunluo.zheguang.engine.EnglishGlideDecoder
import dev.yunluo.zheguang.engine.UserPriorityIndex
import dev.yunluo.zheguang.engine.EnglishScore
import dev.yunluo.zheguang.engine.Graphemes
import dev.yunluo.zheguang.engine.HandwritingCandidate
import dev.yunluo.zheguang.engine.HandwritingCandidates
import dev.yunluo.zheguang.engine.HandwritingChain
import dev.yunluo.zheguang.engine.HandwritingContext
import dev.yunluo.zheguang.engine.HandwritingPhrases
import dev.yunluo.zheguang.engine.HandwritingSegmenter
import dev.yunluo.zheguang.engine.HandwritingStackSplitter
import dev.yunluo.zheguang.engine.HandwritingVariants
import dev.yunluo.zheguang.engine.InputEngine
import dev.yunluo.zheguang.engine.InputVariant
import dev.yunluo.zheguang.engine.JapaneseRomaji
import dev.yunluo.zheguang.engine.MixedCandidates
import dev.yunluo.zheguang.engine.MixedContext
import dev.yunluo.zheguang.engine.NineKeyGlideDecoder
import dev.yunluo.zheguang.engine.NineKeySyllables
import dev.yunluo.zheguang.engine.PinyinGlideDecoder
import dev.yunluo.zheguang.engine.BarCandidates
import dev.yunluo.zheguang.engine.CandidateEvidence
import dev.yunluo.zheguang.engine.CandidateGate
import dev.yunluo.zheguang.engine.CandidateLength
import dev.yunluo.zheguang.engine.CandidateOrder
import dev.yunluo.zheguang.engine.RerankMode
import dev.yunluo.zheguang.engine.GuessInputKind
import dev.yunluo.zheguang.engine.PreeditText
import dev.yunluo.zheguang.engine.QuickPhraseTyping
import dev.yunluo.zheguang.engine.RareChars
import dev.yunluo.zheguang.engine.SentenceGuessRequest
import dev.yunluo.zheguang.engine.SentenceGuessScorer
import dev.yunluo.zheguang.engine.CandidateReranker
import dev.yunluo.zheguang.engine.SentenceLexicon
import dev.yunluo.zheguang.engine.SentenceRanking
import dev.yunluo.zheguang.engine.StrokeContextBooster
import dev.yunluo.zheguang.engine.StrokeCountFilter
import dev.yunluo.zheguang.engine.StrokeEngine
import dev.yunluo.zheguang.engine.StrokeUserHistory
import dev.yunluo.zheguang.engine.SyllableBigram
import dev.yunluo.zheguang.engine.SyllablePick
import dev.yunluo.zheguang.engine.TypoKind
import dev.yunluo.zheguang.engine.UserWordCode
import dev.yunluo.zheguang.handwriting.HandwritingEngine
import dev.yunluo.zheguang.handwriting.SentenceGuessEngine
import dev.yunluo.zheguang.rimengine.RimeEngine
import dev.yunluo.zheguang.rimengine.RimePhraseTable
import dev.yunluo.zheguang.imeview.CandidateBarView
import dev.yunluo.zheguang.imeview.HardwareCandidateBarView
import dev.yunluo.zheguang.imeview.HandwritingPadView
import dev.yunluo.zheguang.imeview.KeyboardSkin
import dev.yunluo.zheguang.imeview.StrokeGlyphRenderer
import dev.yunluo.zheguang.imeview.KeyboardSurfaceDrawable
import dev.yunluo.zheguang.imeview.KeyboardView
import dev.yunluo.zheguang.imeview.NavigationBarInsets
import dev.yunluo.zheguang.imeview.VoicePadView
import dev.yunluo.zheguang.imeview.VoiceStatusBannerView
import dev.yunluo.zheguang.imeview.adaptedToWallpaper
import dev.yunluo.zheguang.core.SpeechPunctuationMode
import dev.yunluo.zheguang.speech.SpeechEngineClient
import dev.yunluo.zheguang.speech.SpeechEngineMode
import dev.yunluo.zheguang.speech.SpeechModelCatalog
import dev.yunluo.zheguang.speech.VoiceContactsReader
import dev.yunluo.zheguang.settings.KeyboardLookSkins
import dev.yunluo.zheguang.settings.KeyboardPalettes
import dev.yunluo.zheguang.settings.SettingsActivity as ZgSettingsActivity
import dev.yunluo.zheguang.settings.SettingsIntents
import dev.yunluo.zheguang.settings.LanguagePackDownloads
import dev.yunluo.zheguang.settings.ZgSettings
import dev.yunluo.zheguang.settings.ZgSettingsKeys
import dev.yunluo.zheguang.settings.sync.SyncLaunch
import dev.yunluo.zheguang.settings.update.UpdateNotice
import java.io.File
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.hypot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 晢珖输入法主服务。 */
class ZheGuangImeService : InputMethodService(), KeyboardView.KeyListener, KeyboardGestureController.Callback {

    private lateinit var root: FrameLayout
    private lateinit var surface: FrameLayout
    private lateinit var keyboardView: KeyboardView
    private lateinit var candidateBar: CandidateBarView
    private lateinit var gestureController: KeyboardGestureController
    private lateinit var preeditView: PreeditBubbleView
    private lateinit var guessBubbleView: GuessBubbleView

    /** 预编辑与「猜你想打」气泡所在这一行的总可用宽度（px），用来在两者同时显示时协调最大宽度。 */
    private var preeditRowAvailableWidthPx = 0

    /** 「猜你想打」异步防抖任务、代次号与当前命中的猜测整句。 */
    private var sentenceGuessJob: Job? = null
    private var sentenceGuessGen = 0L
    private var sentenceGuessCandidate: String? = null
    private var sentenceGuessInput: String = ""
    private var sentenceGuessBase: String = ""

    /** 预编辑胶囊的圆角，跟按键圆角一起变。 */
    private var preeditCornerRadiusPx = 0f

    /** 键盘背景的顶部圆角，用来把子视图裁进同一个形状。 */
    private var surfaceCornerRadiusPx = 0f

    /** 键盘面尺寸，用来按背景图对应区域取前景色。 */
    private var skinFaceWidthPx = 0f
    private var skinFaceHeightPx = 0f

    /** 键盘背景是否四个角都是圆角（悬浮键盘）。 */
    private var surfaceRoundedBottom = false
    private lateinit var pressOverlay: KeyPressOverlay
    private lateinit var oneHandedBar: OneHandedSideBarView
    private var appliedOneHandedScale: Float = ZgSettings.DEFAULT_ONE_HANDED_WIDTH_SCALE
    private lateinit var panelHost: PanelHost
    private lateinit var pageHost: FrameLayout
    private lateinit var punctStrip: NinePunctStripView
    private lateinit var readingPanel: NineKeyReadingView

    /** 手写画板，盖在手写占位键的并集上。 */
    private lateinit var handwritingPad: HandwritingPadView
    private lateinit var voicePad: VoicePadView
    private lateinit var voiceBanner: VoiceStatusBannerView
    private lateinit var translateBar: TranslateBarView
    private lateinit var translateOptionOverlay: TranslateOptionOverlay
    private lateinit var clipboardSearchBar: ClipboardSearchBarView
    private lateinit var languagePicker: LanguagePickerView

    private val liveTranslate by lazy { LiveTranslateController(this) }
    private var translateBarOpen = false
    private var translateBarFocused = false
    private var translateInternalConnection: Pair<android.widget.EditText, InputConnection>? = null
    private var translateDownloadJob: Job? = null

    private var clipboardSearchOpen = false
    private var clipboardSearchFocused = false
    private var clipboardSearchConnection: Pair<android.widget.EditText, InputConnection>? = null
    private val clipboardSearchRepoListener: () -> Unit = {
        if (clipboardSearchOpen && ::clipboardSearchBar.isInitialized) {
            clipboardSearchBar.renderResults(clipboardRepository.items)
        }
    }

    /** 实体键盘模式下唯一显示的桌面式候选栏。 */
    private lateinit var hardwareBarView: HardwareCandidateBarView

    /** 长按候选弹的删除确认框，盖在整块输入视图上。 */
    private lateinit var deleteDialog: ConfirmDialogView

    /** 实体键盘模式：屏幕键盘收起，只留桌面式候选栏。 */
    private var hardwareBar = false

    /** 接着实体键盘时点了候选栏上的键盘按钮，临时换回屏幕键盘。 */
    private var softKeyboardRequested = false

    /** 实体键盘模式下九键方案临时按 26 键走，存设置时仍记成九键。 */
    private var hardwareFromNine = false

    /** 实体键盘按键唤起了输入法窗口，下一次开始输入时保留已经打进去的组字。 */
    private var hardwareShowPending = false

    /** 按下被输入法吃掉的实体键，抬起也一起吃掉。 */
    private val hardwareConsumedKeys = HashSet<Int>()

    /** 单按 Shift 切中英：按下 Shift 之后还没碰过别的键。 */
    private var hardwareShiftArmed = false

    /** 中文引号下一次该开还是该合。 */
    private var hardwareQuotes = HardwareKeys.QuoteState()

    /** Shift 切到英文前的语言，再按一次切回它。 */
    private var hardwareLastAsian = Language.CHINESE

    /** 上次看到的实体键盘连接状态，变了就撤掉临时屏幕键盘。 */
    private var lastHardwareAttached: Boolean? = null

    /** 实体键盘候选栏浮在光标旁边，不贴屏幕底部。 */
    private var hardwareBarFloating = false

    /** 编辑器报来的光标位置（屏幕坐标），拿不到时为 null。 */
    private var hardwareCursorOnScreen: RectF? = null

    /** 悬浮候选栏有候选时的宽度。 */
    private var hardwareFloatWidth = 0

    /** 语言滑块在根视图里的位置，用来把手指坐标换算成滑块内坐标。 */
    private var languagePickerLeft = 0
    private var languagePickerTop = 0


    /** 撑开输入视图窗口的空白视图，悬浮模式靠它把窗口拉到整屏。 */
    private lateinit var windowSpacer: View
    private var lastCutoutSides = 0 to 0

    /** 悬浮键盘本体占的矩形，未开启悬浮时为 null。 */
    private var floatingRect: RectF? = null

    /** 悬浮键盘的触摸区，比键盘本体多出把手那一条。 */
    private var floatingTouchRect: RectF? = null

    /** 上报触摸区时量输入视图在窗口里的位置。 */
    private val insetLocation = IntArray(2)
    private val insetPill = Rect()
    private var tuneOverlay: KeyboardTuneOverlay? = null
    private var punctuationLocked = false

    private lateinit var settingsStore: PostureSettings
    private lateinit var feedback: FeedbackController
    private lateinit var clipboardRepository: ClipboardRepository
    private var cachedClipboardPanel: ClipboardPanelView? = null

    private var pasteSuggestion: ClipboardPasteSuggestion? = null
    private var pendingCloudPaste: ClipboardPasteSuggestion? = null
    private var pendingSensitivePaste: ClipboardPasteSuggestion? = null

    /** 已经摆过的敏感剪贴板建议的复制时间；只在内存里，不落 prefs。 */
    private var sensitivePasteShown = 0L

    /** 当前输入框是密码等隐私输入框，不学习造词、不记统计。 */
    private var privateInput = false

    /** 当前输入框禁止一切个性化学习与统计（密码隐私框、FieldInputPolicy 禁学习或 IME_FLAG_NO_PERSONALIZED_LEARNING）。 */
    private val learningDisabled: Boolean
        get() = privateInput || activeFieldDecision.disableLearning ||
            ((currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0

    /** 当前是否暂停输入字数与速度统计（隐私/无痕输入框，或在剪贴板内置搜索框内检索剪贴板时）。 */
    private val statsSuppressed: Boolean
        get() = learningDisabled || (clipboardSearchOpen && clipboardSearchFocused)

    /**
     * 系统密码管理器交来的内联填充气泡，摆在候选栏那一行。
     *
     * 走的是 Autofill 的内联建议：内容由密码管理器渲染，服务这边只看得到视图。
     */
    private var inlineChips: List<View> = emptyList()

    /** 正在等回调的内联气泡槽位，填满或超时后统一挂上。 */
    private var inlineInflight: Array<View?>? = null

    private var inlineInflightReceived = 0

    /** inflate 的代次：迟到的回调按它丢掉，免得和下一批混在一起。 */
    private var inlineGeneration = 0

    /** 上一批气泡所属的输入框（应用 + 字段 id + inputType），换了才丢弃。 */
    private var inlineFieldKey = ""

    /** 用户点了气泡右边的叉：这一轮不再显示，等系统下次重新协商。 */
    private var inlineDismissed = false

    private val inlineHandler = Handler(Looper.getMainLooper())

    private val inlineCollectTimeout = Runnable { collectInlineChips() }


    /** 英文单词模式的随包词表，英文键盘显示时后台预载。 */
    private val englishDictionary: EnglishDictionary by lazy { EnglishDictionary.shared }

    /** 随包英文联想表；资源缺失时为 null，联想退回只看本机词对。 */
    private val englishBigram: EnglishBigram? by lazy { EnglishBigram.shared }

    /** 英文词表是否已经在后台加载完成。 */
    @Volatile
    private var englishDictionaryReady = false
    private var englishDictionaryJob: Job? = null

    /** 常用字集合，用来把生僻字候选排到后面。 */
    /** librime 引擎。建不起来时保持 null，下次弹键盘继续重试。 */
    @Volatile
    private var rimeEngine: RimeEngine? = null
    private var rimeEngineJob: Job? = null
    private var rimeFailureNotified = false

    /** 当前引擎是否已经铺过日语方案。 */
    @Volatile
    private var rimeJapaneseLoaded = false

    /** 引擎里有没有铺过粤拼资源；勾选状态变了要重造引擎。 */
    private var rimeCantoneseLoaded = false

    /** 建引擎时写进方案补丁的模糊音开关；变了要把引擎重造一次。 */
    @Volatile
    private var rimeFuzzyRules: Set<String>? = null

    /** 建引擎时写进方案补丁的全拼/双拼简拼开关；变了要把引擎重造一次。 */
    @Volatile
    private var rimeAbbrevConfig: Pair<Boolean, Boolean>? = null

    /** 建引擎时生效的语法模型签名；切换模型或删除/重新下载模型后重建并卸载旧 mmap。 */
    @Volatile
    private var rimeGrammarSignature: String? = null

    /** 九键左栏用到的模糊音规则：只在应用层推近音读音，不写进方案补丁。 */
    @Volatile
    private var fuzzyReadingIds: Set<String> = emptySet()

    /** 模糊音变化后正在跑的重建任务。 */
    private var fuzzyReloadJob: Job? = null

    /** 语法模型变化后正在跑的重建任务。 */
    private var grammarReloadJob: Job? = null

    /** 收键盘空闲一段时间后裁剪大型语法模型进程页表（PSS 归零、保留内核页缓存）。 */
    private var grammarIdleTrimJob: Job? = null

    /** 连打期间记录中文上屏次数，周期性检查大型语法模型 RSS 上限。 */
    private var grammarCommitCounter = 0

    /** 方案切换任务；切换期间 rimeModeReady 为假，按键先走空候选，完成后再刷新。 */
    @Volatile
    private var rimeSchemaJob: Job? = null
    private var pendingSchemaId: String? = null
    private val rimeSchemaMutex = Mutex()

    /** 当前引擎已经切到的方案；同一方案重复弹键盘不再走 switchSchema。 */
    @Volatile
    private var appliedSchemaId: String? = null

    /** 上次给 rime 页缓存做预读的时间，避免每次弹键盘都读一遍大文件。 */
    private var lastRimePrefetchAt = 0L

    /** 上次因异常空候选触发 Rime 自愈的时间，防止循环重建。 */
    private var lastRimeRecoveryAt = 0L

    /** 设置里一改模糊音或语言模型就后台重建引擎，不等下次弹键盘；回调在写设置那一侧的主线程。 */
    private val fuzzyPrefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null) {
            fuzzyReadingIds = RimeBoot.fuzzyIds(this)
            quickPhrasesCache = null
            syncFuzzySchema()
            syncGrammarModel()
            return@OnSharedPreferenceChangeListener
        }
        if (key == ZgSettingsKeys.FUZZY_PINYIN_ENABLED ||
            key == ZgSettingsKeys.FUZZY_PINYIN_RULES ||
            key == ZgSettingsKeys.FULL_PINYIN_ABBREV ||
            key == ZgSettingsKeys.DOUBLE_PINYIN_ABBREV
        ) {
            fuzzyReadingIds = RimeBoot.fuzzyIds(this)
            syncFuzzySchema()
        }
        if (key == ZgSettingsKeys.GRAMMAR_MODEL || key == ZgSettingsKeys.GRAMMAR_MODEL_REVISION) {
            syncGrammarModel()
        }
        if (key == ZgSettingsKeys.SENTENCE_GUESS_ENABLED || key == ZgSettingsKeys.SENTENCE_GUESS_MODEL_REVISION) {
            SentenceGuessEngine.invalidateModelCache()
            if (!ZgSettings.sentenceGuessEnabled(this)) {
                clearSentenceGuess()
            } else {
                SentenceGuessEngine.warmup(this)
            }
        }
        if (key == ZgSettingsKeys.QUICK_PHRASES || key == ZgSettingsKeys.QUICK_PHRASE_TYPING) {
            quickPhrasesCache = null
        }
    }

    /** 服务已销毁：后台建引擎的结果不再装回来。 */
    @Volatile
    private var serviceDestroyed = false

    /** 退格时往前看多少个字符来判字素簇边界。 */
    private val BACKSPACE_LOOKBEHIND = 32

    /** 编辑器里图片、引用回复这类整块内容占的那个字符。 */
    private val OBJECT_REPLACEMENT = '￼'

    /** 左滑连删时往前读多少字符，够算「英文按词、中文按字」要删多少。 */
    private val FAST_DELETE_LOOKBEHIND = 4096

    /** 清空输入框时一次最多读多少个字符。 */
    private val CLEAR_INPUT_LIMIT = 8000

    /** 退格最近删掉的一段文字：`before` 是光标前的、`after` 是光标后的，都在原位置。 */
    private class DeleteUndo(val before: String, val after: String)

    private var deleteUndo: DeleteUndo? = null

    /** 上一次上屏留给「退格重出候选」的逐字记录，最后一个字在最前面。 */
    private var recallSteps: List<BackspaceRecall.Step> = emptyList()

    /** 退格换回拼音的那串编码；这段组字按拼音绝对正确处理，不展开智能纠错。 */
    private var noCorrectionCode: String? = null

    /** 重出候选的挑拣态：组字只用来取候选，气泡不露出来。 */
    private var recallPicking = false

    /** 退格后临时把上次选过的首位候选词往后挪 1 位的会话状态机（延迟初始化，避免服务构造期同步加载 JNI）。 */
    private val backspaceDemote by lazy { BackspaceDemoteTracker() }

    /** 重出候选的挑拣态里刚刚退掉的那个字，只在挑拣态内顺带让它退后 1 位。 */
    private var recallDemoteWord: String? = null

    private val userDictRepository by lazy { UserDictRepository.shared(File(filesDir, "userdict")) }
    private val userDictWriteMutex = Mutex()

    /** 生效中的全部词；底层为紧凑 WordList，避免 30 万词常驻几十 MB 的 HashSet。 */
    @Volatile
    private var userWordSet: MutableSet<String> = CompactWordSet()

    /** 刚删掉的自造词：rime 短语表重建前先把它们从候选里滤掉。 */
    private val deletedUserWords: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** 长按删掉的词（存简体）：候选栏里不再出现，其他候选一条都不动。 */
    @Volatile
    private var blockedWords: Set<String> = emptySet()
    @Volatile
    private var appliedUserDictVersion: String? = null

    /** 上一次把用户词权重补进 rime 的时间。 */
    @Volatile
    private var lastUserWordsSyncAt = 0L

    /** 输入视图当前是否处于显示中；键盘开着时禁止启动全库 leveldb 保鲜扫描。 */
    @Volatile
    private var inputViewShown = false

    /** 定时用户词保鲜任务，防止短时间内重复派发。 */
    private var refreshUserWordsJob: Job? = null

    /** 次级底表预热是否已启动（引擎就绪后错峰跑一次）。 */
    private val secondaryWarmupStarted = AtomicBoolean(false)

    /** 用户词库（手动词、学习词与导入的用户词库）的词条，候选置顶最优先的那一层。 */
    private var userPriorityEntries: List<UserWordEntry> = emptyList()

    /** 上一次合并用的源词条；同一个实例就不用再比几万条。 */
    private var prioritySource: List<UserWordEntry>? = null

    /** 按当前输入方案算好的紧凑编码索引，[userPriorityDirty] 为真时在后台重建。 */
    @Volatile
    private var userPriorityIndex: UserPriorityIndex = UserPriorityIndex.EMPTY
    private var userPriorityDirty = true

    /** 建索引时的模式与方案；换了就按新编码重建。 */
    private var indexMode: InputMode? = null
    private var indexScheme: DoublePinyinScheme? = null

    /** 整张置顶索引的后台重建任务；建一次两百多毫秒，不能压在主线程。 */
    private var priorityIndexJob: Job? = null
    private val priorityIndexLock = Any()

    /** 本进程里最近学到的词与时间，同一编码下刚学的排最前。 */
    private val recentlyLearnedAt = ConcurrentHashMap<String, Long>()
    private val lastRecentLearnedAt = AtomicLong()

    /** 持久化在 learned_recent.tsv 中的最近使用时间（Unix 秒），跨重启保留 14 天半衰期余温。 */
    private val lastUsedSecMap = ConcurrentHashMap<String, Long>()

    /** 短时间窗口（5 分钟）内连续第 2 次以上主动选中的词与时间，用于渐进门槛临时置顶。 */
    private val recentBurstAt = ConcurrentHashMap<String, Long>()

    /** 仅来源于自动学习（未出现在手动词表或导入用户词库）的键集合（`词\t拼音`）。 */
    @Volatile
    private var autoLearnedOnlyKeys: Set<String> = emptySet()

    /** 仅来源于显式手动词表（`user_words.txt`）的键集合（`词\t拼音`），不含导入用户词库。 */
    @Volatile
    private var manualUserKeys: Set<String> = emptySet()
    private var sentenceUserKeys = CompactWordSet()
    private var sentenceUserWords = CompactWordSet()

    /** 本会话新增且不属于手动词/导入用户词库的自动学习键。 */
    private val sessionAutoLearnedKeys = ConcurrentHashMap.newKeySet<String>()

    /** 还没落盘的学习词，重读词库时别把它们冲掉。 */
    private val pendingLearned = ConcurrentHashMap.newKeySet<String>()

    /** 本会话内刚学到、尚未合并进 [userPriorityEntries] 的词条（键为 `词\t拼音`），避免每次学词线性扫描十万条。 */
    private val sessionLearnedMap = LinkedHashMap<String, UserWordEntry>()

    /** 学习词落盘的写入代次；重读词库时据此判断快照是否已包含某条词。 */
    private val learnedGeneration = AtomicLong()

    /** 每个学习词最近一次落盘时的代次。 */
    private val learnedGenerationOf = ConcurrentHashMap<String, Long>()

    private val statsRepository by lazy { TypingStatsRepository(File(filesDir, "typing_stats")) }
    private val statsSession = TypingStatsSession(::todayStamp)
    private val statsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val statsWriteMutex = Mutex()
    private val pairFlushMutex = Mutex()

    /** 日语选词记忆：罗马音 → 选过的词，同一串罗马音再打时把它们排在最前。 */
    private var japaneseLearned: Map<String, List<JapaneseLearned.Entry>> = emptyMap()
    private var japaneseLearnedLoaded = false
    private val japaneseLearnedWriteMutex = Mutex()

    /** 粤拼选词记忆：输入码 → 选过的词，同一串码再打时把它们排在最前。 */
    private var cantoneseLearned: Map<String, List<JapaneseLearned.Entry>> = emptyMap()
    private var cantoneseLearnedLoaded = false
    private val cantoneseLearnedWriteMutex = Mutex()

    /** 自学习的纯英文词表（保留大小写）：单词模式、滑行与中英混输共用。 */
    private val englishLearnedLock = Any()
    @Volatile
    private var englishLearned: List<EnglishLearned.Entry> = emptyList()
    @Volatile
    private var englishLearnedRevision = 0L
    @Volatile
    private var englishLearnedLoaded = false
    private val englishLearnedWriteMutex = Mutex()

    /** 追踪不经组字直接上屏的 ASCII 字母（英文字母模式、中文下 Shift 首字母）。 */
    private val directEnglishTracker = EnglishLearned.DirectTracker()
    private var statsFlushJob: Job? = null
    private var pageHeightAnimator: ValueAnimator? = null

    /** 整页视图打开期间冻结的输入视图高度，保证输入法高度不变。 */
    private var pageLockHeight = 0

    /** 当前整页视图是从键盘底边往上浮出的（符页），收起时按同一方向缩回去。 */
    private var pageRevealFromBottom = false

    /** 面板/整页视图共用的可见高度：从工具条那行盖到键盘底边。 */
    private var overlayHeight = 0

    /** 面板/整页视图的上边距：组字时要让开胶囊预留区，从工具条那行开始展开。 */
    private var panelTopMargin = 0

    /** pageHost 当前是否承载了整页浮层（含符页、全部候选、手写候选整页）。 */
    private var pageOverlayOpen = false

    /** 最近一次展开面板/下拉菜单/浮层的 uptimeMillis，用来屏蔽伴随的隐式回调抖动。 */
    private var lastOverlayOpenedAt = 0L

    /** 最近一次由输入法主动修改宿主输入框文本或光标的 uptimeMillis。 */
    private var lastHostEditAt = 0L
    private var lastStatsActivityAt = 0L
    private var statsDateStamp = ""
    private var statsDateStampAt = 0L
    private var statsDateStampDay = Long.MIN_VALUE

    /** rime 主会话是否已切到当前输入方案对应的 schema。 */
    @Volatile
    private var rimeModeReady = false
    /** 组字状态：输入串、九键确认音节、已选片段与气泡光标。 */
    private val composition = Composition()

    /** 方案切换中按了空格，等首选就绪。输入目标或编码改变就作废。 */
    private class PendingSpace(val target: InputConnection, val input: String, val mode: InputMode, val language: Language)
    private var pendingSpace: PendingSpace? = null

    private fun waitForFirstCandidate(): Boolean {
        if (!chineseLike || rimeModeReady || composing.isEmpty() || candidates.isNotEmpty()) return false
        if (rimeEngineJob?.isActive != true && rimeSchemaJob?.isActive != true) return false
        val target = targetInputConnection() ?: return false
        pendingSpace = PendingSpace(target, composing.toString(), inputMode, language)
        return true
    }

    private fun finishPendingSpace() {
        val pending = pendingSpace ?: return
        pendingSpace = null
        if (pending.mode != inputMode || pending.language != language ||
            pending.target !== targetInputConnection() || !composing.contentEquals(pending.input)
        ) return
        commitWord(candidates.firstOrNull() ?: rawCompositionText())
    }

    /** 输入串的别名，读与逐键改都走它。 */
    private val composing: StringBuilder get() = composition.text
    private var updateCandidatesRunning = false

    /** 气泡里正在编辑的光标：光标前有几个按键字符，-1 表示没在编辑。 */

    /**
     * 九键已确认的音节，与组字里的分词符一起把切分固定在 rime 里。
     *
     * 存的按键数是用户当时按掉的数字位数：模糊音推出来的近音读音，位数跟自己数字码不一样。
     */

    /** 已选中但还没上屏的一段文字、它对应的音节和吃掉的编码。 */

    /** 已选中但还没上屏的文字；整串编码选完才一起上屏。 */
    private var candidates: List<String> = emptyList()

    /** 联想候选：组字为空时显示在工具条那一行。 */
    private var predictions: List<String> = emptyList()
        set(value) {
            if (predictionRow?.displayed !== value) clearPredictionRow()
            field = value
        }

    private class PredictionRow(
        val context: String,
        val contexts: List<String>,
        val rime: List<String>,
        val traditional: Boolean,
        var displayed: List<String>,
    ) {
        var job: Job? = null
    }

    private var predictionRow: PredictionRow? = null

    private fun clearPredictionRow() {
        predictionRow?.job?.cancel()
        predictionRow = null
    }

    /** 数字页或全键盘上光标前算式的实时结果（如 `=46`），显示在候选栏里。 */
    private var formulaPreview: String? = null

    /** 光标前直接键入的非算式智能转换结果（如 `500rmb`、`100km`、`0xff`）。 */
    private var beforeCursorSmartPreview: String? = null

    /** 当前候选栏中由 `SmartConversions` 注入的转换候选集合（点选时直接上屏不污染词库）。 */
    private var smartConversionCandidates: Set<String> = emptySet()

    /** 光标前检测到「@」时的常用邮箱后缀候选与已输入前缀。 */
    private var emailSuffixMatch: EmailSuffixes.Match? = null

    /** 自适应个人邮箱后缀记忆（60 天半衰期 + 自定义域名学习）。 */
    @Volatile
    private var adaptiveEmailSuffixes: AdaptiveEmailSuffixes? = null

    @Volatile
    private var adaptiveEmailSuffixesDirty = false

    @Volatile
    private var adaptiveEmailSuffixesRevision = 0L

    /** 跨句 IDF 加权话题与实体缓存语言模型。 */
    private val sessionTopicCache = SessionTopicCache()

    /** 持久化 1-Shot 纠错记忆与上下文悔恨表。 */
    @Volatile
    private var contextualRegret: ContextualRegret? = null

    @Volatile
    private var contextualRegretDirty = false

    @Volatile
    private var contextualRegretRevision = 0L

    /** 按宿主应用记住用户手动切过的语言（不覆盖密码/URL/数字框临时覆盖）。 */
    @Volatile
    private var appLanguageMemory: AppLanguageMemory? = null

    @Volatile
    private var appLanguageMemoryDirty = false

    @Volatile
    private var appLanguageMemoryRevision = 0L

    /** 当前输入框解析出的场景先验与交互策略。 */
    private var activeSceneProfile: SceneProfile = SceneClassifier.profileFor(InputScene.GENERAL)
    private var activeFieldDecision: FieldInputDecision = FieldInputDecision()

    /** 当前语言是否处于字段级临时覆盖态（此时不改写用户全局持久化语言偏好）。 */
    private var transientLanguageActive = false

    /** 用户全局保存的语言偏好（切回普通输入框时恢复）。 */
    private var userGlobalLanguage: Language = Language.CHINESE

    /** 光标右侧紧邻简体上下文（最多 4 字），供 MSIME 双向填词重排使用。 */
    private var rightEditorContext: String? = null

    /** 上上次中文词与上上次英文词，分别供中文 skip-gram 与英文 trigram 预测使用。 */
    private var prevChineseWord: String? = null
    private var prevEnglishWord: String? = null

    /** 统一轻量级智能退格撤销栈。 */
    private val rollbackStack = RollbackStack()

    /** 英文智能标点空格收回与双击空格转句号状态。 */
    private var lastAutoEnglishSpace = false
    private var lastEnglishSpaceAtMs = 0L

    /** 最近一次由输入法主动提交/回退文本的 uptimeMillis，防止随后异步到达的 onUpdateSelection 误清撤销栈与英文空格态。 */
    private var lastImeCommitUptimeMs = 0L

    /** 个人拇指落点偏移档案（后台汇总近 7 天 TypingStats，供高斯 MAP 动态热区使用）。 */
    @Volatile
    private var cachedTouchProfile: KeyTouchProfile = KeyTouchProfile.EMPTY

    /** 最近构建的动态语音热词列表（供 OnlineAsrClient 与 VoicePolishClient 复用）。 */
    @Volatile
    private var cachedHotwordsList: List<String> = emptyList()

    /** 语音提交后用户手动改错学习器（3 次同音/近音改写自动晋升为个人语音纠错规则）。 */
    private val postVoiceEditLearner = PostVoiceEditLearner()
    private var lastVoiceCommittedText: String = ""
    private var lastVoiceCommittedAtMs: Long = 0L

    /** 用户手动收起邮箱后缀时的光标前文本签名，避免同一位置再次弹出。 */
    private var emailSuffixDismissedKey: String? = null

    /** 最近一次参与邮箱后缀匹配的光标前文本。 */
    private var emailSuffixBeforeKey: String? = null

    /** 收起过一次联想后，这一轮上屏不再取候选，直到下一次上屏。 */
    private var predictionsSuppressed = false

    /** 英文词对表：自己打过什么词后面接过什么词。 */
    @Volatile
    private var englishPairs: WordPairs? = null

    /** 实体键盘英文的词对同步任务，同一时刻只跑一个。 */
    private var englishSyncJob: Job? = null

    /** 上一次同步过的光标前文本；没变就不重复学词对。 */
    private var englishSyncedBefore: String? = null

    /** 中文联想自学习的词对（含 2-4 字后缀键）。 */
    @Volatile
    private var chinesePairs: ChineseAssociation? = null

    @Volatile
    private var chinesePairsDirty = false

    /** 中文词对每记一次加一，落盘成功时代次没变才清脏。 */
    @Volatile
    private var chinesePairsRevision = 0L

    /** 最近一次上屏的中文词/短语；标点、英文与空组字会清掉。 */
    private var lastChineseText: String? = null

    /** 候选栏与展开面板共用的候选证据列表，与 [candidates] 一一对应。 */
    private var candidateEvidences: List<CandidateEvidence> = emptyList()

    /** 协同重排运行模式：默认启用经全量评测验证的 coordinated_v2，保留其余模式用于回退与对比。 */
    @Volatile
    internal var rerankMode: RerankMode = RerankMode.COORDINATED_V2

    /** 最近连续上屏的中文文本（最多留 [RERANKER_RECENT_CHINESE_CHARS] 字，表查仍只取末 6/16 字）。 */
    private var recentChinese = ""

    /** 输入框里光标前那段汉字（最多 16 字），作为表查询的补充上文。 */
    private var editorContext: String? = null

    /** 输入框里光标前同句原始文本（最多 128 字），专供 MSIME 64 字上下文提取。 */
    private var rerankerEditorContext: String? = null

    /** 上次读输入框上文的时刻。 */
    private var editorContextReadAt = 0L

    /** 本机联想的曝光/点击：摆过多次没人点的词不再占位置。 */
    @Volatile
    private var predictionFeedback: PredictionFeedback? = null

    @Volatile
    private var predictionFeedbackDirty = false
    private var predictionFeedbackRevision = 0L

    /** 上一次真正摆出去的联想行（上文 + 那一行），用来防止每次重排都记一次曝光。 */
    private var lastShownKey: String? = null

    /** 那一行对应的上文，点联想时按它记点击。 */
    private var lastPredictionContext = ""

    /** 最近一次展示出的联想候选集合，用户随后用键盘打出同词时视为隐式命中正反馈。 */
    private var lastShownPredictions: Set<String> = emptySet()

    /** 按应用记的本机词频：同一个应用里常打的词优先出。 */
    @Volatile
    private var appWords: AppWords? = null

    @Volatile
    private var appWordsDirty = false

    /** 应用词频每记一次加一，落盘成功时代次没变才清脏。 */
    @Volatile
    private var appWordsRevision = 0L

    /** 词对/应用词频的延迟落盘；连打时合并成一次。 */
    private var pairFlushJob: Job? = null

    /** 英文词对表有新的记录，下次收起键盘时落盘。 */
    @Volatile
    private var englishPairsDirty = false

    /** 英文词对每记一次加一，落盘成功时代次没变才清脏。 */
    @Volatile
    private var englishPairsRevision = 0L

    /** 最近上屏的英文单词，用来取联想。 */
    private var lastEnglishWord: String? = null

    /** 九键已经确认的音节，按顺序往下选，空表示全按默认解读。 */

    /** 九键当前音节已经选定的字母，空表示还没开始选。 */

    /** 纠错探测结果，[correctedCacheKey] 是它对应的组字串加开关状态；探测还没查完时键为空。 */
    private var correctedCacheKey: String = ""
    private var correctionResult = CorrectionResult()

    /** 纠错用的相邻键表，按当前这版实测键位算，分体、改键宽后跟着变。 */
    private var correctionNeighbors: Map<Char, List<Char>> = emptyMap()

    /** 只保留最近两套键位，覆盖工具栏与组字栏交替、来回切键盘。键面与动作也参与比较。 */
    private data class LayoutInputs(
        val layout: KeyboardSpec,
        val widthPx: Int,
        val heightPx: Int,
        val density: Float,
        val posture: DevicePosture,
        val fold: FoldGeometry?,
        val bottomInsetPx: Int,
        val topBarPx: Int,
        val keyGapDp: Float,
        val splitTuning: SplitTuning?,
        val left: Int,
    )

    private class MeasuredLayout(val inputs: LayoutInputs) {
        val metrics = with(inputs) {
            KeyboardMetricsCalculator.compute(
                layout, widthPx, heightPx, density, posture, fold, bottomInsetPx, topBarPx, splitTuning, keyGapDp,
            ).shifted(left.toFloat())
        }
        val neighbors = Correction.neighborsOf(metrics.keys)
    }

    private val recentLayouts = ArrayDeque<MeasuredLayout>(2)

    private fun measureLayout(inputs: LayoutInputs): MeasuredLayout {
        val index = recentLayouts.indexOfFirst { it.inputs == inputs }
        if (index == 0) return recentLayouts.first()
        val result = if (index >= 0) recentLayouts.removeAt(index) else MeasuredLayout(inputs)
        if (recentLayouts.size == 2) recentLayouts.removeLast()
        recentLayouts.addFirst(result)
        return result
    }

    /** 纠错与模糊音候选 → 它来自的变体编码，只对 [correctionSourcesInput] 这串组字有效。 */
    private var correctionSources: Map<String, String> = emptyMap()
    private var correctionSourcesInput: String = ""

    /** 这串组字合并纠错变体时原候选的罚分，候选面板按同样方式合并；null 表示没合并。 */
    private var correctionBasePenalty: Double? = null

    /** 只由错字纠正得来的候选，候选栏与面板给它们画橡皮角标。 */
    private var correctionMarks: Set<String> = emptySet()

    /** 这一轮候选按哪串输入算长度，空表示用组字串。 */
    private var candidateLengthBasis: String = ""

    /** 纠错变体探测的代次，组字变了就丢弃旧结果。 */
    @Volatile
    private var correctionGeneration = 0
    private var correctionProbeJob: Job? = null
    private var correctionProbeKey: String? = null

    /** 候选栏这一档要读几条候选；滑到末尾时翻倍加读，和「全部候选」面板对齐。 */
    private var barCandidateLimit = CANDIDATE_CHUNK

    /** barCandidateLimit 属于哪一串编码，换了输入就回到第一档。 */
    private var barCandidateInput = ""

    /** 上一档实际读到的候选条数，少于档位说明引擎没有更多了。 */
    private var barCandidateRead = 0

    /** 全部候选面板已经为哪一串编码补过全量查询，避免在面板里切单字模式时重复拉取。 */
    private var fullPanelLoadedInput = ""

    /** 下一次绑定候选要保留滚动位置（候选栏刚加读了一档）。 */
    private var keepCandidateScroll = false

    /** 下一次绑定候选要淡入（后台补完的纠错结果）。 */
    private var fadeCandidates = false

    /** 用户词库有改动，等空闲时再推给 rime。 */
    @Volatile
    private var userDictDirty = false
    private var userDictJob: Job? = null

    /** 删词会改这张快照的有效性；同步拿到旧快照时用它丢弃结果。 */
    @Volatile
    private var userDictEpoch = 0

    /** 最近派发出去的那一批置顶词；挂起回来时用它判断结果是否已经过期。 */
    private var priorityApplyStamp = 0

    /** 词库文件发生变化时，让服务安排一次空闲同步。 */
    private val userDictObserver = object : UserDictSync.Observer {
        override fun onChanged() {
            scope.launch { noteUserDictChanged() }
        }
    }

    /** 每次同步的序号；旧快照完成时用它判断自己是否已经被新同步取代。 */
    private val userDictSyncStamp = AtomicInteger()

    /** 连续延后重试的次数；持续失败时停下来，等下一次外部触发。 */
    private val userDictDeferAttempts = AtomicInteger()

    /** 最近一次按键时间；词库重建避开刚打完字的窗口。 */
    @Volatile
    private var lastKeyAt = 0L

    /** rime 主会话当前是否留有未结束的组字；空串时不用每次进锁清。 */
    private var rimeComposing = false

    /** 最近一次按下的键，工具栏入口要用它的位置当主题切换动画的起点。 */
    private var lastTouchKey: KeyRect? = null

    private var language = Language.CHINESE
    private var languageDownloadJob: Job? = null
    private val chinese: Boolean get() = language == Language.CHINESE
    private val english: Boolean get() = language == Language.ENGLISH
    private val japanese: Boolean get() = language == Language.JAPANESE
    private val cantonese: Boolean get() = language == Language.CANTONESE

    /** 汉字输入（普通话与粤语）：标点、成对补全、用户词这些都按汉字键盘算。 */
    private val chineseLike: Boolean get() = chinese || cantonese
    private var enabledLanguages: Set<String> = setOf(
        ZgSettings.LANGUAGE_CHINESE,
        ZgSettings.LANGUAGE_ENGLISH,
    )
    private var languageSwitchMode = ZgSettings.LANGUAGE_SWITCH_ALL
    private var languagePair: List<String> = emptyList()
    private var englishWordMode = false
    private var shiftState = ShiftState.OFF
    private var lastShiftTapAt = 0L
    private var page = Page.LETTERS

    /** 候选面板的单字模式：只列第一个音节的单字，选一个字当场上屏。 */
    private var singleCharMode = false

    /** 日语空格转换状态：已按下空格后进入候选循环。 */
    private var japaneseConverted = false
    private var japaneseCandidateIndex = 0

    /** 键盘语言。 */
    private enum class Language(
        val code: String,
        val singleLabel: String,
        val pairLabel: String,
        val displayName: String,
    ) {
        CHINESE(ZgSettings.LANGUAGE_CHINESE, "中", "中", "中文"),
        ENGLISH(ZgSettings.LANGUAGE_ENGLISH, "EN", "英", "English"),
        JAPANESE(ZgSettings.LANGUAGE_JAPANESE, "JP", "日", "日本語"),
        CANTONESE(ZgSettings.LANGUAGE_CANTONESE, "粵", "粵", "粵語"),
    }

    /** 大写状态。 */
    private enum class ShiftState { OFF, ONCE, LOCK }

    /** 当前键盘页。 */
    private enum class Page { LETTERS, PUNCTUATION, NUMBER, CANDIDATES }
    private var forceSplit = false

    /** 本次布局用的九格式分体形态；不分体或不是九格式键盘时 null（标点条按它选符号表）。 */
    private var appliedNineSplit: NineSplit? = null

    /** 本次布局里随键高变化的内容行权重和，拖动调节键盘高度时按它把像素换算成键高。 */
    private var appliedContentWeight = CONTENT_ROW_WEIGHT

    /** 是否是从九键切到英文的，用来切回九键。 */
    private var languageFromNine = false
    private var inputMode = InputMode.FULL
    private var lastQwertyMode = InputMode.FULL

    /** 用户选的字形布局（笔画 / 仓颉 / 注音），英文日语与实体键盘下靠它记住。 */
    private var lastShapeLayout: String? = null

    /** 用户选的布局是手写；英文日语与实体键盘期间临时不用它，落盘时仍写它。 */
    private var handwritingLayout = false

    /** 进手写前用的中文方案，手写下 rime 会话留在它上面。 */
    private var handwritingReturnMode = InputMode.FULL

    /** 已经认出来的段（一段一个字），连写几个字就是几段。 */
    private var handwritingSegments: List<List<HandwritingCandidate>> = emptyList()

    /** 各段拼出来的整串候选，整行顶替候选栏；上屏之后这一行改成「改这个字」的候选。 */
    private var handwritingCandidates: List<String> = emptyList()

    /** 刚上屏、还能改的那段文字：修正行点一条就把它换掉，空串表示这一行不是修正行。 */
    private var handwritingFixText = ""

    /** 这一次落定用的笔迹：用户点选了别的候选时拿它去学模板。 */
    private var handwritingLastInk: List<InkStroke> = emptyList()

    /** 已经写进输入框的预览字：组字状态，还没落定。 */
    private var handwritingPreview = ""

    /** 预览刚写进输入框，紧接着那一次选区回调不算「组字被应用结束」。 */
    private var handwritingPreviewFresh = false

    /** 预览用的那份笔迹：落定时笔迹没变就直接拿预览结果上屏，候选不会换一副。 */
    private var handwritingPreviewInk: List<InkStroke> = emptyList()

    /** 预览首选的置信度：太低时落定仍要重新切分，别把一个字当成整串。 */
    private var handwritingPreviewScore = 0f

    /** 正在跑的预览识别任务。 */
    private var handwritingPreviewJob: Job? = null

    /** 叠字切分任务与笔画代次：落新笔不杀它，只有清板/切出前缀/落字才抬代次。 */
    private var handwritingStackJob: Job? = null
    private var handwritingStrokeGeneration = 0

    /** 手写的代次：动笔、清空、上屏都抬一次，回来的旧结果按它丢弃。 */
    private var handwritingRevision = 0

    /** 有笔迹时按下的那个功能键，识别完再执行。 */
    private var handwritingPendingKey: KeySpec? = null

    /** 正在跑的识别任务。 */
    private var handwritingJob: Job? = null

    /** 手写不可用的提示只弹一次。 */
    private var handwritingUnavailableNotified = false

    /** 英文滑行刚直接上屏的那个词（不含前置空格），供候选栏点选替换或单次退格整词撤回。 */
    private var englishGlideFixWord = ""

    /** 英文滑行刚上屏时是否在前面自动补了一个空格。 */
    private var englishGlideLeadingSpace = false
    private var englishGlideTrailingSpace = false

    /** 英文滑行刚上屏后的备选词列表，展示在候选栏里供一键替换。 */
    private var englishGlideCandidates: List<String> = emptyList()

    /** 中文拼音滑行产生当前预编辑时的编码快照与多路候选变体。 */
    private var glideVariantsInput = ""
    private var glideVariants: List<InputVariant> = emptyList()

    /** 当前是否正在进行实时拼音滑行（手指尚未抬起）。 */
    private var glideSessionActive = false

    /** 本次拼音滑行起滑前预编辑区已有的编码前缀与变体。 */
    private var glideBaseComposing = ""
    private var glideBaseVariants: List<InputVariant> = emptyList()

    private enum class VoiceSessionSource { NONE, SPACE_HOLD, VOICE_PAD }

    private var voiceLayout = false
    private var voiceReturnMode: InputMode = InputMode.FULL
    private var voiceSessionSource = VoiceSessionSource.NONE
    private val streamingVoiceText = StreamingVoiceText()

    /** 松手后等引擎收尾的兜底计时器：到点还没结果就把语音界面收掉。 */
    private val voiceUiHandler = Handler(Looper.getMainLooper())
    private var voiceUiWatchdog: Runnable? = null

    @Volatile
    private var cachedVoiceCorrectorKey: String = ""

    @Volatile
    private var cachedVoiceCorrector: VoiceCorrector = VoiceCorrector()

    private var activeVoicePolishEnabled: Boolean = false

    @Volatile
    private var cachedHotwordsVersion: String = ""

    @Volatile
    private var cachedHotwordsPath: String = ""

    /** 输入方案。 */
    private enum class InputMode(val label: String) {
        FULL("26键 · 全拼"),
        XIAOHE("26键 · 小鹤双拼"),
        ZIRANMA("26键 · 自然码"),
        MICROSOFT("26键 · 微软双拼"),
        NINE("9键"),
        STROKE("笔画"),
        CANGJIE("仓颉"),
        ZHUYIN("注音"),
        HANDWRITING("手写"),
        VOICE("语音"),
    }

    /** 笔画 / 仓颉 / 注音：码是字形或注音，不走拼音那套音节切分。 */
    private val shapeModes = setOf(InputMode.STROKE, InputMode.CANGJIE, InputMode.ZHUYIN)

    /** 当前是不是字形输入：候选原样出，不做拼音的裁剪、纠错、混输与部分选字。 */
    private val shapeInput: Boolean get() = chinese && !japanese && inputMode in shapeModes

    /** 当前是否处于五笔画输入模式（走原生高性能 StrokeEngine）。 */
    private val strokeMode: Boolean get() = shapeInput && inputMode == InputMode.STROKE

    /** 笔画全部候选面板当前选中的笔画数筛选下标（0=全部, 1=≤5画, 2=6-9画, 3=10+画）。 */
    private var strokePanelFilterIndex = 0

    /** 原生笔画引擎当前查询是否还有下一页候选。 */
    private var strokeHasMore = false

    /** 原生笔画引擎与上下文索引的异步预热任务。 */
    private var strokeEngineWarmJob: Job? = null

    /** 笔画前缀级个人词频历史（持久化于 word_pairs/stroke_history.tsv）。 */
    @Volatile
    private var strokeHistory: StrokeUserHistory? = null
    private val strokeHistoryLock = Any()
    private var strokeHistorySaveJob: Job? = null

    @Volatile
    private var strokeHistoryDirty = false
    private var strokeHistoryRevision = 0L

    /** 笔画模式最近一次已学上屏快照，供 5 秒内退格删错字精准撤销学习增量。 */
    private data class PendingStrokeLearn(
        val committedWord: String,
        val libraryWord: String,
        val shapeCode: String,
        val recordedStrokeHistory: Boolean,
        val recordedShapeLearned: Boolean,
        val pairContext: String?,
        val pairPrevious: String?,
        val pairCount: Int,
        val feedbackContext: String?,
        val feedbackWord: String?,
        val committedAtMs: Long,
    )

    private var lastStrokeLearn: PendingStrokeLearn? = null

    private fun strokeHistoryFile(): File = File(filesDir, "word_pairs/stroke_history.tsv")

    private fun ensureStrokeHistoryLoaded(): StrokeUserHistory {
        strokeHistory?.let { return it }
        return synchronized(strokeHistoryLock) {
            strokeHistory ?: run {
                val loaded = runCatching {
                    val file = strokeHistoryFile()
                    if (file.isFile) StrokeUserHistory.parse(file.readText(Charsets.UTF_8)) else StrokeUserHistory.empty()
                }.getOrElse {
                    Log.w(TAG, "读取笔画个人词频历史失败", it)
                    StrokeUserHistory.empty()
                }
                strokeHistory = loaded
                loaded
            }
        }
    }

    private fun recordStrokeHistory(word: String): Boolean {
        if (!strokeMode) return false
        if (learningDisabled || !ZgSettings.learnUserInput(this)) return false
        val lib = libraryWord(word)
        val recorded = ensureStrokeHistoryLoaded().record(lib)
        if (recorded) {
            synchronized(strokeHistoryLock) {
                strokeHistoryDirty = true
                strokeHistoryRevision++
            }
            scheduleStrokeHistorySave()
        }
        return recorded
    }

    private fun scheduleStrokeHistorySave() {
        synchronized(strokeHistoryLock) {
            strokeHistoryDirty = true
        }
        strokeHistorySaveJob?.cancel()
        strokeHistorySaveJob = statsScope.launch {
            delay(SHAPE_LEARNED_SAVE_DELAY_MS)
            writeStrokeHistory()
        }
    }

    private fun flushStrokeHistory(blocking: Boolean = false) {
        if (blocking) {
            runBlocking {
                strokeHistorySaveJob?.cancelAndJoin()
                writeStrokeHistory()
            }
        } else {
            strokeHistorySaveJob?.cancel()
            statsScope.launch { writeStrokeHistory() }
        }
    }

    private suspend fun writeStrokeHistory() {
        if (!strokeHistoryDirty) return
        pairFlushMutex.withLock {
            val snapshot = synchronized(strokeHistoryLock) {
                if (!strokeHistoryDirty) return@withLock
                val history = strokeHistory ?: return@withLock
                history.serialize() to strokeHistoryRevision
            }
            withContext(Dispatchers.IO) {
                val (text, revision) = snapshot
                runCatching {
                    val file = strokeHistoryFile()
                    file.parentFile?.mkdirs()
                    writePairsAtomically(file, text)
                }.onSuccess {
                    synchronized(strokeHistoryLock) {
                        if (strokeHistoryRevision == revision) strokeHistoryDirty = false
                    }
                }.onFailure { Log.w(TAG, "写笔画个人词频历史失败", it) }
            }
        }
    }

    /** 5 秒内退格删掉刚上屏的笔画字或误点联想词时，原子回滚刚记入的学习增量。 */
    private fun maybeUndoLastStrokeLearn(deleted: String) {
        val pending = lastStrokeLearn ?: return
        val elapsed = SystemClock.uptimeMillis() - pending.committedAtMs
        if (elapsed !in 0..STROKE_UNDO_LEARN_WINDOW_MS) {
            lastStrokeLearn = null
            return
        }
        if (deleted.isEmpty()) return
        if (pending.committedWord != deleted && !pending.committedWord.endsWith(deleted)) return
        lastStrokeLearn = null
        if (pending.recordedStrokeHistory) {
            if (ensureStrokeHistoryLoaded().decrement(pending.libraryWord)) {
                synchronized(strokeHistoryLock) {
                    strokeHistoryDirty = true
                    strokeHistoryRevision++
                }
                scheduleStrokeHistorySave()
            }
        }
        if (pending.recordedShapeLearned && pending.shapeCode.isNotEmpty()) {
            val changed = synchronized(shapeLearnedLock) {
                ensureShapeLearnedLoaded()
                ShapeLearned.decrement(shapeLearnedTable(), pending.shapeCode, pending.committedWord)
            }
            if (changed) {
                synchronized(shapeLearnedLock) {
                    shapeLearnedDirty = true
                    shapeLearnedRevision++
                }
                scheduleShapeLearnedSave()
            }
        }
        if (pending.pairCount > 0 && (!pending.pairContext.isNullOrEmpty() || !pending.pairPrevious.isNullOrEmpty())) {
            val association = chineseWordPairs()
            repeat(pending.pairCount) {
                association.decrement(pending.pairContext, pending.pairPrevious, pending.committedWord)
            }
            synchronized(this) {
                chinesePairsDirty = true
                chinesePairsRevision++
            }
            schedulePairFlush()
        }
        if (!pending.feedbackContext.isNullOrEmpty() && !pending.feedbackWord.isNullOrEmpty()) {
            if (loadPredictionFeedback().decrementClick(pending.feedbackContext, pending.feedbackWord)) {
                synchronized(this) {
                    predictionFeedbackDirty = true
                    predictionFeedbackRevision++
                }
                schedulePairFlush()
            }
        }
        ZgTrace.on("stroke") { "5秒退格撤销笔画误学 word='${pending.committedWord}' code='${pending.shapeCode}'" }
    }

    /** 后台预热原生笔画引擎、词内上下文索引与全部个人学习表（严禁在主线程首键同步读盘）；加载完成后如仍在组字立即刷新。 */
    private fun warmStrokeEngineAsync() {
        if (StrokeEngine.isLoaded() &&
            StrokeContextBooster.isWarmed &&
            strokeHistory != null &&
            chinesePairs != null &&
            predictionFeedback != null &&
            shapeLearnedLoaded
        ) {
            return
        }
        if (strokeEngineWarmJob?.isActive == true) return
        strokeEngineWarmJob = statsScope.launch {
            val started = SystemClock.elapsedRealtime()
            runCatching {
                StrokeEngine.warm()
                StrokeContextBooster.warm()
                ensureStrokeHistoryLoaded()
                ensureShapeLearnedLoaded()
                chineseWordPairs()
                loadPredictionFeedback()
            }.onFailure { Log.w(TAG, "预热原生笔画引擎失败", it) }
            ZgTrace.on("stroke") { "原生笔画引擎预热 ${SystemClock.elapsedRealtime() - started}ms" }
            withContext(Dispatchers.Main) {
                if (strokeMode && ::candidateBar.isInitialized && composing.isNotEmpty()) {
                    updateCandidates()
                }
            }
        }
    }

    /** 原生笔画检索引擎查询入口；索引尚未就绪或不可用时返回 null，交由 Rime 兜底。 */
    private fun queryNativeStrokeCandidates(
        input: String,
        limit: Int,
        filter: StrokeCountFilter = StrokeCountFilter.ALL,
    ): List<String>? {
        val engine = StrokeEngine.sharedIfLoaded()
        if (engine == null) {
            warmStrokeEngineAsync()
            return null
        }
        if (!engine.isAvailable) return null
        val loadedPairs = chinesePairs
        val loadedFeedback = predictionFeedback
        if (!StrokeContextBooster.isWarmed ||
            strokeHistory == null ||
            loadedPairs == null ||
            loadedFeedback == null ||
            !shapeLearnedLoaded
        ) {
            warmStrokeEngineAsync()
        }
        val noPersonalized = learningDisabled
        val contextBoosts = if (!noPersonalized) {
            val leftCtx = rerankerContext(includePicked = true)
            val topicWords = sessionTopicCache
                .matchingTerms({ it.isNotEmpty() && it[0] in '\u4E00'..'\u9FFF' }, limit = 16)
                .map { it.word }
            val lexicon = rimeEngine?.sentenceLexicon
            val wordWeightFn: ((String) -> Long)? = lexicon?.let { dict ->
                { w -> dict.weightOf(w) }
            }
            StrokeContextBooster.build(
                leftContext = leftCtx,
                personalBigram = loadedPairs?.let { pairs ->
                    { ctx, lim -> pairs.cascadingScores(ctx, lim, prevPrev = prevChineseWord) }
                },
                topicWords = topicWords,
                wordWeightOf = wordWeightFn,
                nonBlocking = true,
                personalObservations = loadedPairs?.let { pairs ->
                    { ctx -> pairs.observations(ctx) }
                },
                clickedPredictions = loadedFeedback?.let { fb ->
                    { ctx, lim -> fb.clickedWords(ctx, lim) }
                },
            )
        } else {
            emptyMap()
        }
        val exactCounts = if (!noPersonalized && ZgSettings.learnUserInput(this) && shapeLearnedLoaded) {
            val rawExact = synchronized(shapeLearnedLock) {
                shapeLearned[inputMode.name]?.get(input)?.toMap().orEmpty()
            }
            if (rawExact.isEmpty()) {
                emptyMap()
            } else {
                val map = HashMap<String, Int>(rawExact.size * 2)
                for ((w, c) in rawExact) {
                    val simp = libraryWord(w)
                    map[simp] = maxOf(map[simp] ?: 0, c)
                }
                map
            }
        } else {
            emptyMap()
        }
        val normalizedBlocked = if (blockedWords.isEmpty()) {
            emptySet()
        } else {
            val set = HashSet<String>(blockedWords.size * 2)
            for (w in blockedWords) {
                set.add(w)
                val simp = libraryWord(w)
                if (simp != w) set.add(simp)
            }
            set
        }
        val result = engine.query(
            code = input,
            limit = limit,
            offset = 0,
            filter = filter,
            contextBoosts = contextBoosts,
            personalHistory = if (noPersonalized) null else strokeHistory,
            exactCodeCounts = exactCounts,
            nowSec = System.currentTimeMillis() / 1000L,
            blocked = normalizedBlocked,
        )
        strokeHasMore = result.hasMore
        barCandidateRead = result.candidates.size
        val out = ArrayList<String>(result.candidates.size)
        val seen = HashSet<String>(result.candidates.size * 2)
        for (cand in result.candidates) {
            val shown = displayWord(cand.text)
            if (shown in blockedWords || cand.text in normalizedBlocked) continue
            if (seen.add(shown)) out.add(shown)
        }
        return out
    }

    /** 字形输入当前收哪些按键字符；不是字形输入时是空串。 */
    private fun shapeAlphabet(): String = when {
        !shapeInput -> ""
        // 笔画多一个通配符 *，注音是整张大千键位表
        inputMode == InputMode.STROKE -> StrokeKeys.INPUT
        inputMode == InputMode.CANGJIE -> CangjieRoots.ALPHABET
        inputMode == InputMode.ZHUYIN -> ZhuyinKeys.ALPHABET
        else -> ""
    }

    /** 字形输入（笔画 / 仓颉）的「这段码选过什么字」次数表，按方案分开存。 */
    private val shapeLearned = HashMap<String, MutableMap<String, MutableMap<String, Int>>>()

    /** 读写字形置顶表的锁。 */
    private val shapeLearnedLock = Any()
    private var shapeLearnedSaveJob: Job? = null

    /** 有改动等着写盘。 */
    @Volatile
    private var shapeLearnedDirty = false
    private var shapeLearnedRevision = 0L

    private fun shapeLearnedFile(): File = File(filesDir, "word_pairs/shape_learned.tsv")

    @Volatile
    private var shapeLearnedLoaded = false

    private fun shapeLearnedTable(): MutableMap<String, MutableMap<String, Int>> =
        synchronized(shapeLearnedLock) {
            ensureShapeLearnedLoaded()
            shapeLearned.getOrPut(inputMode.name) { LinkedHashMap() }
        }

    /** 判断某字是否在笔画个人频次或字形置顶表中有学习记录（含简繁归一），供长按遗忘入口判定。 */
    private fun isStrokeLearnedChar(word: String, target: String): Boolean {
        val inHistory = strokeHistory?.let { history ->
            history.countOf(target) > 0 || (word != target && history.countOf(word) > 0)
        } == true
        if (inHistory) return true
        return synchronized(shapeLearnedLock) {
            ensureShapeLearnedLoaded()
            val table = shapeLearned[inputMode.name] ?: return@synchronized false
            table.values.any { counts -> target in counts || word in counts }
        }
    }

    /** 整份表只在第一次用到时读一次，文件里每行前面带着方案名。 */
    private fun ensureShapeLearnedLoaded() {
        if (shapeLearnedLoaded) return
        synchronized(shapeLearnedLock) {
            if (shapeLearnedLoaded) return
            shapeLearnedLoaded = true
            runCatching {
                val file = shapeLearnedFile()
                if (!file.isFile) return
                for (line in file.readLines()) {
                    val tab = line.indexOf('\t')
                    if (tab <= 0) continue
                    val mode = line.substring(0, tab)
                    val parsed = ShapeLearned.parse(line.substring(tab + 1) + "\n")
                    if (parsed.isEmpty()) continue
                    shapeLearned.getOrPut(mode) { LinkedHashMap() }.putAll(parsed)
                }
            }.onFailure { Log.w(TAG, "读取字形置顶表失败", it) }
        }
    }

    /** 记一次「这个码选中了这个词」，改动攒一会儿再整份落盘。 */
    private fun recordShapeLearned(code: String, word: String): Boolean {
        if (!shapeInput) return false
        // 注音走拼音那套置顶，不读这份表
        if (inputMode == InputMode.ZHUYIN) return false
        // 密码/无痕等禁止个性化学习的输入框不记，用户关掉「学习输入」也不记
        if (learningDisabled || !ZgSettings.learnUserInput(this)) return false
        val changed = synchronized(shapeLearnedLock) {
            ShapeLearned.record(shapeLearnedTable(), code, word).also {
                if (it) {
                    shapeLearnedDirty = true
                    shapeLearnedRevision++
                }
            }
        }
        if (changed) scheduleShapeLearnedSave()
        return changed
    }

    /** 记下有待写盘的改动，一段时间内的连续改动合并成一次写。 */
    private fun scheduleShapeLearnedSave() {
        synchronized(shapeLearnedLock) {
            shapeLearnedDirty = true
        }
        shapeLearnedSaveJob?.cancel()
        shapeLearnedSaveJob = statsScope.launch {
            delay(SHAPE_LEARNED_SAVE_DELAY_MS)
            writeShapeLearned()
        }
    }

    private fun flushShapeLearned(blocking: Boolean = false) {
        if (blocking) {
            runBlocking {
                shapeLearnedSaveJob?.cancelAndJoin()
                writeShapeLearned()
            }
        } else {
            shapeLearnedSaveJob?.cancel()
            statsScope.launch { writeShapeLearned() }
        }
    }

    /** 整份表原子写回文件，防止中途杀进程留下半份文件。 */
    private suspend fun writeShapeLearned() {
        if (!shapeLearnedDirty) return
        pairFlushMutex.withLock {
            val snapshot = synchronized(shapeLearnedLock) {
                if (!shapeLearnedDirty) return@withLock
                val text = shapeLearned.entries.mapNotNull { (mode, table) ->
                    ShapeLearned.serialize(table).lineSequence()
                        .filter { it.isNotBlank() }
                        .joinToString("\n") { "$mode\t$it" }
                        .takeIf { it.isNotEmpty() }
                }.joinToString("\n")
                text to shapeLearnedRevision
            }
            withContext(Dispatchers.IO) {
                val (text, revision) = snapshot
                runCatching {
                    val file = shapeLearnedFile()
                    file.parentFile?.mkdirs()
                    writePairsAtomically(file, text)
                }.onSuccess {
                    synchronized(shapeLearnedLock) {
                        if (shapeLearnedRevision == revision) shapeLearnedDirty = false
                    }
                }.onFailure { Log.w(TAG, "写字形置顶表失败", it) }
            }
        }
    }

    /** 左列是快捷标点条的布局：九键与笔画。 */
    private val sideColumnLayout: Boolean
        get() = inputMode == InputMode.NINE || inputMode == InputMode.STROKE

    /** 右列有标点条 / 符号条的键盘：九键、笔画与手写。 */
    private val punctColumnLayout: Boolean
        get() = sideColumnLayout || inputMode == InputMode.HANDWRITING

    /** 字形输入的码换成屏上显示的字形 / 注音符号。 */
    private fun shapeDisplay(input: CharSequence): String = when (inputMode) {
        InputMode.CANGJIE -> CangjieRoots.display(input)
        InputMode.ZHUYIN -> ZhuyinKeys.display(input)
        else -> StrokeKeys.display(input)
    }

    /**
     * 注音的空格该当「一聲」用：组字非空，且最后一个键不是声调键、也还没标过一聲。
     *
     * 已经标好声调（含一声）的音节再按空格就走普通的上屏，所以连按两下空格即上屏首选。
     */
    private fun zhuyinFirstTone(): Boolean {
        if (!shapeInput || inputMode != InputMode.ZHUYIN || page != Page.LETTERS) return false
        if (composing.isEmpty()) return false
        val last = composing[composing.length - 1]
        return !ZhuyinKeys.isTone(last) && last != ZhuyinKeys.SEPARATOR
    }

    /** 注音空格：给还没定声调的那个音节补上一聲，组字里记成音节分隔符。 */
    private fun markZhuyinFirstTone() {
        composing.append(ZhuyinKeys.SEPARATOR)
        ZgTrace.on("text") { "注音一聲 → composing=$composing" }
        updateCandidates()
    }

    /** 三个双拼方案，双拼快捷开关判当前是否双拼、与设置值互转都按它。 */
    private val doublePinyinModes = setOf(InputMode.XIAOHE, InputMode.ZIRANMA, InputMode.MICROSOFT)

    /** 26 键拼音的四种方案，只有它们代表用户选的 26 键方案（全拼或某个双拼）。 */
    private val qwertyPinyinModes =
        setOf(InputMode.FULL, InputMode.XIAOHE, InputMode.ZIRANMA, InputMode.MICROSOFT)

    /** 字形布局的 `input_layout` 取值；不是字形模式时是 null。 */
    private fun shapeLayoutCode(mode: InputMode): String? = when (mode) {
        InputMode.STROKE -> ZgSettingsKeys.LAYOUT_STROKE
        InputMode.CANGJIE -> ZgSettingsKeys.LAYOUT_CANGJIE
        InputMode.ZHUYIN -> ZgSettingsKeys.LAYOUT_ZHUYIN
        else -> null
    }

    /** `input_layout` 取值对应的字形模式；不是字形布局时是 null。 */
    private fun shapeModeOf(layout: String): InputMode? = when (layout) {
        ZgSettingsKeys.LAYOUT_STROKE -> InputMode.STROKE
        ZgSettingsKeys.LAYOUT_CANGJIE -> InputMode.CANGJIE
        ZgSettingsKeys.LAYOUT_ZHUYIN -> InputMode.ZHUYIN
        else -> null
    }

    /** 开启了键盘手写：在非独立手写/非语音键盘的字母页上直接滑动即可手写。 */
    private val keyboardHandwritingActive: Boolean
        get() = ZgSettings.keyboardHandwriting(this) &&
            inputMode != InputMode.HANDWRITING &&
            inputMode != InputMode.VOICE &&
            !hardwareBar &&
            page == Page.LETTERS

    /** 当前在手写字母页（或开启了键盘手写）：画板与手写候选在这时有效。 */
    private val handwritingMode: Boolean
        get() = (inputMode == InputMode.HANDWRITING || keyboardHandwritingActive) && !hardwareBar && page == Page.LETTERS

    /** 当前在精简两行语音键盘：中间的语音键视图只在这时显示。 */
    private val voiceMode: Boolean
        get() = inputMode == InputMode.VOICE && !hardwareBar && page == Page.LETTERS

    /** 手写候选占着候选栏那一行；重排与候选刷新都按它判断，两处必须是同一个表达式。 */
    private val handwritingBarActive: Boolean
        get() = handwritingMode && handwritingCandidates.isNotEmpty()

    /** 当前布局与语言下是否启用键盘滑行输入（英文 26 键、中文 26 键全拼/双拼、中文九键拼音）。 */
    private val glideTypingActive: Boolean
        get() = ZgSettings.glideTyping(this) &&
            !ZgSettings.keyboardHandwriting(this) &&
            !hardwareBar &&
            page == Page.LETTERS &&
            (english || (chinese && !japanese && !cantonese && !shapeInput &&
                inputMode != InputMode.HANDWRITING && inputMode != InputMode.VOICE))

    /** 英文滑行上屏后的备选修正行正在占用候选栏。 */
    private val englishGlideBarActive: Boolean
        get() = english && composition.isEmpty && englishGlideCandidates.isNotEmpty()

    /** 画板上正有手指在写。 */
    private val handwritingPenDown: Boolean
        get() = handwritingMode && ::handwritingPad.isInitialized && handwritingPad.isWriting

    /**
     * 写字时要屏蔽的按键：手指还在画板上时什么都不响应，怕另一只手或手掌按到；
     * 有墨还没提交时工具栏那一排不响应（功能键照旧走手写那套语义）。
     */
    private fun handwritingBlocksKey(spec: KeySpec): Boolean {
        if (!handwritingMode || !::handwritingPad.isInitialized) return false
        if (handwritingPad.isWriting) return true
        return spec.isTool && handwritingPad.hasInk
    }

    /** 画板上还有没认的墨迹：这期间候选栏那一行让回工具条，不显示上一轮的候选与联想。 */
    private val handwritingWriting: Boolean
        get() = handwritingMode && ::handwritingPad.isInitialized && handwritingPad.hasInk

    /** 画板上正在书写或留有未清理的墨迹。 */
    private val handwritingHasInk: Boolean
        get() = ::handwritingPad.isInitialized && (handwritingPad.hasInk || handwritingPad.isWriting)

    /**
     * 清掉这一轮笔迹、候选与待识别的按键。
     *
     * [refresh] 为假时不再触发重排：`doRebuildLayout()` 里调它清状态时已经在重排中，再排一次会无条件递归。
     */
    private fun resetHandwriting(refresh: Boolean = true) {
        handwritingRevision++
        handwritingStrokeGeneration++
        handwritingJob?.cancel()
        handwritingJob = null
        handwritingPreviewJob?.cancel()
        handwritingPreviewJob = null
        handwritingStackJob?.cancel()
        handwritingStackJob = null
        handwritingPendingKey = null
        clearHandwritingPreview()
        clearHandwritingCandidates()
        handwritingLastInk = emptyList()
        if (::handwritingPad.isInitialized) {
            handwritingPad.cancelPending()
            if (handwritingPad.hasInk || handwritingPad.hasFadingInk) handwritingPad.clearInk()
        }
        // 候选栏那一行要跟着换回工具条，只清状态不重排的话候选会一直挂在屏上
        if (refresh) refreshHandwritingLayout()
    }

    /** 收起候选但留着笔迹，方便接着写。 */
    private fun dismissHandwritingCandidates() {
        handwritingRevision++
        handwritingJob?.cancel()
        handwritingJob = null
        handwritingPreviewJob?.cancel()
        handwritingPreviewJob = null
        handwritingPendingKey = null
        clearHandwritingPreview()
        clearHandwritingCandidates()
        refreshHandwritingLayout()
    }

    /** 撤掉输入框里的预览字：组字状态清空，宿主里的文字不动。 */
    private fun clearHandwritingPreview() {
        handwritingPreviewInk = emptyList()
        if (handwritingPreview.isEmpty()) return
        handwritingPreview = ""
        targetInputConnection()?.setComposingText("", 1)
    }

    /** 清掉段队列与拼出来的候选。 */
    private fun clearHandwritingCandidates() {
        handwritingSegments = emptyList()
        handwritingCandidates = emptyList()
    }

    /** 段队列变了以后重算整串候选（融合左侧上文、个人搭配、用户词库与端侧神经 LM）。 */
    private fun rebuildHandwritingCandidates() {
        val ctx = buildHandwritingContext()
        handwritingCandidates = HandwritingPhrases.assembleScored(handwritingSegments, ctx).map { it.text }
    }

    /** 构造手写上下文重排器：隐私或禁个性化时返回空上下文，退回纯静态排序。 */
    private fun buildHandwritingContext(extraPrefix: String = ""): HandwritingContext {
        val options = currentInputEditorInfo?.imeOptions ?: 0
        val noPersonalized = privateInput || activeFieldDecision.disableLearning ||
            (options and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        if (noPersonalized) return HandwritingContext()
        val baseLeft = rerankerContext(includePicked = false)
        val combinedLeft = (baseLeft + extraPrefix).takeLast(ModelContext.RERANKER_MAX_CHARS)
        val lmFn: ((String, List<String>) -> FloatArray?)? =
            if (chinese && !japanese && !cantonese && SentenceGuessEngine.supportedAbi()) {
                { ctx, cands -> SentenceGuessEngine.scoreBatch(ctx, cands) }
            } else {
                null
            }
        return HandwritingContext(
            leftContext = combinedLeft,
            personalBigram = { prev, next -> chineseWordPairs().pairCount(prev, next) },
            personalWordWeight = { w -> if (libraryWord(w) in userWordSet) 10 else 0 },
            lmScorer = lmFn,
        )
    }

    /** 手写状态变了（撤候选、清墨）以后重排一次，让工具条与候选栏那一行换回去。 */
    private fun refreshHandwritingLayout() {
        if (!::keyboardView.isInitialized) return
        // 重排过程中不再排队重排，否则「清状态 → 重排 → 清状态」会无限递归
        if (layoutPassRunning) return
        rebuildLayout("手写状态变化")
    }

    /**
     * 手写候选的拼音读音注释：开关关着时不画，只标第一条候选。
     *
     * 只有单字才有读音（多音字用逗号隔开），第一条是词或者表里没有这个字时就整行都不标。
     */
    private fun handwritingComments(): List<String> {
        if (!ZgSettings.handwritingReadings(this)) return emptyList()
        val first = handwritingCandidates.firstOrNull()?.let(HanziReadings::commentOf).orEmpty()
        if (first.isEmpty()) return emptyList()
        return listOf(first) + List(handwritingCandidates.size - 1) { "" }
    }

    /** 手写结果上屏：纯文本提交，不经过 rime，也不写学习词；候选留着当修正行。 */
    private fun commitHandwriting(word: String) {
        if (word.isEmpty()) return
        val fixes = handwritingCandidates
        handwritingRevision++
        handwritingStrokeGeneration++
        handwritingJob?.cancel()
        handwritingJob = null
        handwritingPreviewJob?.cancel()
        handwritingPreviewJob = null
        handwritingStackJob?.cancel()
        handwritingStackJob = null
        handwritingPendingKey = null
        handwritingSegments = emptyList()
        handwritingCandidates = fixes
        handwritingFixText = word
        // 组字里的预览字由这次 commitText 一并替换掉，不用再单独收
        handwritingPreview = ""
        handwritingPreviewInk = emptyList()
        if (::handwritingPad.isInitialized) {
            // 清墨前留一份：用户点选了别的候选时要拿这份笔迹去学模板
            handwritingPad.strokes.let { ink -> if (ink.isNotEmpty()) handwritingLastInk = ink }
            handwritingPad.clearInk(keepFading = true)
        }
        lastKeyAt = SystemClock.elapsedRealtime()
        // 上屏的字要进联想上文（自学习词对与静态联想表都靠它），但它没有拼音编码，不进学习词库
        predictionsSuppressed = false
        val committed = insertText(word, learn = true)
        handwritingFixText = committed.trimStart()
    }

    /** 叠字切出前一个字时：直接上屏旧字并让其笔画淡出，画板上保留新字的笔画继续写。 */
    private fun commitHandwritingPrefix(
        word: String,
        prefixInk: List<InkStroke>,
        prefixCount: Int,
        nextCandidates: List<String> = emptyList(),
    ) {
        if (word.isEmpty()) return
        handwritingRevision++
        handwritingStrokeGeneration++
        handwritingPreviewJob?.cancel()
        handwritingPreviewJob = null
        handwritingPreview = ""
        handwritingPreviewInk = emptyList()
        handwritingPreviewScore = 0f
        handwritingFixText = ""
        handwritingSegments = emptyList()
        handwritingCandidates = nextCandidates
        handwritingLastInk = prefixInk
        if (::handwritingPad.isInitialized && prefixCount > 0) {
            val beforeCount = handwritingPad.strokes.size
            handwritingPad.fadeOutPrefix(prefixCount)
            val afterCount = handwritingPad.strokes.size
            ZgTrace.on("handwriting") { "淡出前缀 count=$prefixCount strokes=$beforeCount->$afterCount" }
        }
        lastKeyAt = SystemClock.elapsedRealtime()
        predictionsSuppressed = false
        insertText(word, learn = true)
    }

    /** 学会「这份笔迹写的是这个字」：只在用户主动选了一条候选时调用。 */
    private fun learnHandwritingWord(word: String) {
        if (word.length != 1) return
        if (learningDisabled || !ZgSettings.learnUserInput(this)) return
        val ink = handwritingLastInk
        if (ink.isEmpty()) return
        statsScope.launch { HandwritingEngine.learn(ink, word) }
        ZgTrace.on("handwriting") { "学习手写模板 '$word'（${ink.size} 笔）" }
    }

    /** 修正行点了一条：把刚上屏的那段换成它，然后收起修正行换成联想。 */
    private fun replaceHandwritingFix(word: String) {
        val connection = targetInputConnection() ?: return
        val previous = handwritingFixText
        if (previous.isEmpty()) return
        val trailingSpace = previous.endsWith(' ') && !word.endsWith(' ')
        if (word != previous.trimEnd()) {
            learnHandwritingWord(word)
            connection.deleteSurroundingText(previous.length, 0)
            connection.commitText(if (trailingSpace) "$word " else word, 1)
            // 联想上文按改完之后的字重来，不沿用原来那次
            clearPredictionContext()
            recordChineseText(word)
        }
        // 选完了就把修正行收起来，候选栏那一行交回给联想
        clearHandwritingFix()
    }

    /** 收起修正行与手写候选（上屏的字留在输入框里）。 */
    private fun clearHandwritingFix(refresh: Boolean = true) {
        handwritingFixText = ""
        handwritingCandidates = emptyList()
        clearHandwritingPreview()
        if (refresh) refreshHandwritingLayout()
    }

    /** 右端的叉：剪贴板建议里收起建议，手写行里收起候选，联想行里收起联想，数字页里收起算式结果。 */
    private fun dismissCandidateRow() {
        // 正在写字：另一只手指或手掌按到叉不算数
        if (handwritingPenDown) return
        when {
            pasteSuggestion != null -> dismissPasteSuggestion()
            handwritingFixText.isNotEmpty() -> {
                feedback.pick(candidateBar)
                clearHandwritingFix()
            }

            englishGlideCandidates.isNotEmpty() -> {
                feedback.pick(candidateBar)
                clearEnglishGlideFix()
            }

            formulaPreview != null || beforeCursorSmartPreview != null -> {
                feedback.pick(candidateBar)
                dismissFormulaPreview()
            }

            emailSuffixMatch != null -> {
                feedback.pick(candidateBar)
                dismissEmailSuffixes()
            }

            predictions.isNotEmpty() -> {
                feedback.pick(candidateBar)
                dismissPredictions()
            }
        }
    }

    /** 右端的箭头：手写候选展开成整页网格，联想行与算式行是收起，其余展开全部候选。 */
    private fun expandCandidateRow() {
        if (handwritingPenDown) return
        feedback.pick(candidateBar)
        when {
            // 手写候选展开成整页网格，挑一个字直接上屏
            handwritingCandidates.isNotEmpty() -> showHandwritingPanel()
            // 联想候选没有「全部候选」可展开，箭头在这里是收起
            composing.isEmpty() -> {
                when {
                    emailSuffixMatch != null -> dismissEmailSuffixes()
                    englishGlideCandidates.isNotEmpty() -> clearEnglishGlideFix()
                    else -> dismissPredictions()
                }
            }
            else -> showCandidatePanel()
        }
    }

    /** 点候选栏里的某一条：手写结果、算式结果、联想词与普通候选各走各的路。 */
    private fun pickCandidate(word: String) {
        // 正在写字：另一只手指或手掌按到候选不算数
        if (handwritingPenDown) return
        markHostEdit()
        feedback.pick(candidateBar)
        when {
            // 修正行：换掉刚上屏的那个字
            handwritingFixText.isNotEmpty() -> replaceHandwritingFix(word)
            // 英文滑行备选行：换掉刚滑行上屏的那个英文词
            englishGlideCandidates.isNotEmpty() && composing.isEmpty() -> replaceEnglishGlideFix(word)
            // 手写那一行是识别结果，点一条就直接上屏；选的是别的就顺手学下来
            handwritingCandidates.isNotEmpty() -> {
                if (handwritingCandidates.indexOf(word) > 0) learnHandwritingWord(word)
                commitHandwriting(word)
            }
            // 数字页或全键盘上候选栏里那一条是算式/智能转换结果
            formulaPreview != null || beforeCursorSmartPreview != null -> commitFormulaPreview()
            // 邮箱后缀补全
            emailSuffixMatch != null && composing.isEmpty() -> commitEmailSuffix(word)
            // 组字为空时候选栏里是联想词，上屏要走联想那条路
            composing.isEmpty() -> commitPrediction(word)
            else -> commitWord(rawCandidate(word))
        }
    }

    /** 点候选栏里的第几条手写候选；不是第一条就说明模型首选错了，学下来。 */
    private fun selectHandwriting(index: Int) {
        val word = handwritingCandidates.getOrNull(index) ?: return
        if (index > 0) learnHandwritingWord(word)
        commitHandwriting(word)
    }

    /**
     * 手写模式下的按键分派：有笔迹时功能键先把笔迹算进识别，无笔迹时先吃掉待选候选。
     *
     * 返回 true 表示这个键已经处理完，不再交给组字与 rime。
     */
    private fun handleHandwritingKey(spec: KeySpec): Boolean {
        if (!handwritingMode) return false
        val hasInk = ::handwritingPad.isInitialized && handwritingPad.hasInk
        if (hasInk) {
            return when (spec.action) {
                // 有墨时删除只清画板，不动宿主文字
                KeyAction.BACKSPACE -> {
                    resetHandwriting()
                    true
                }
                // 空格、回车、标点与按键先把笔迹算进识别，认出字来先上屏再补这个键的动作
                KeyAction.SPACE, KeyAction.ENTER, KeyAction.SEND,
                KeyAction.COMMA, KeyAction.PERIOD, KeyAction.SEPARATOR, KeyAction.SEGMENT,
                KeyAction.TEXT, KeyAction.DIGIT, KeyAction.NUMPAD, KeyAction.SYMBOLS, KeyAction.LANGUAGE,
                -> {
                    deferHandwritingKey(spec)
                    true
                }
                else -> false
            }
        }
        // 没墨：修正行还在时，退格删掉刚上屏的那个字，其余键先把这一行收起来
        if (handwritingFixText.isNotEmpty()) {
            when (spec.action) {
                KeyAction.BACKSPACE -> {
                    clearHandwritingFix()
                    return false
                }

                KeyAction.TEXT -> clearHandwritingFix(refresh = false)
                else -> clearHandwritingFix()
            }
        }
        if (handwritingCandidates.isEmpty()) return false
        // 剩下的都是还没上屏的候选（部分字路径），删除撤掉、空格确认
        when (spec.action) {
            KeyAction.BACKSPACE -> {
                clearHandwritingCandidates()
                refreshHandwritingLayout()
                return true
            }

            KeyAction.SPACE -> {
                selectHandwriting(0)
                return true
            }

            else -> dismissHandwritingCandidates()
        }
        return false
    }

    /** 记下这个键，等笔迹认出来先上屏首选再补它的动作。 */
    private fun deferHandwritingKey(spec: KeySpec) {
        handwritingPendingKey = spec
        recognizeHandwriting()
    }

    /** 把画板上的笔迹切成一到几个字送去识别，结果追加到段队列里。 */
    private fun recognizeHandwriting() {
        if (!::handwritingPad.isInitialized) return
        val strokes = handwritingPad.strokes
        if (strokes.isEmpty()) return
        val pauseMs = ZgSettings.handwritingPauseMs(this).toLong()
        val stackEnabled = ZgSettings.handwritingOverlapWrite(this)
        val engineMode = dev.yunluo.zheguang.core.HandwritingEngineMode.of(
            ZgSettings.handwritingEngineMode(this),
        )
        // 单字已在预览阶段高置信度认出且无潜在叠写切点时，停笔直接上屏，省掉重复推理和锁排队
        if (strokes == handwritingPreviewInk &&
            handwritingPreview.isNotEmpty() &&
            handwritingPreviewScore >= HandwritingSegmenter.SINGLE_CHAR_SCORE &&
            (!stackEnabled || !HandwritingStackSplitter().hasCandidateCuts(strokes))
        ) {
            val word = handwritingPreview
            if (handwritingCandidates.isEmpty()) handwritingCandidates = listOf(word)
            val pending = handwritingPendingKey
            commitHandwriting(word)
            if (pending != null && pending.action != KeyAction.SPACE) onKey(pending)
            return
        }
        handwritingRevision++
        val token = handwritingRevision
        handwritingJob?.cancel()
        handwritingPreviewJob?.cancel()
        handwritingPreviewJob = null
        handwritingStackJob?.cancel()
        handwritingStackJob = null
        // 预览算过整段分就拿来当「像不像一个字」的判据，省一次推理
        val mergedScore = handwritingPreviewScore.takeIf { strokes == handwritingPreviewInk && it > 0f }
        handwritingJob = statsScope.launch {
            val stackProbeMode = if (engineMode == dev.yunluo.zheguang.core.HandwritingEngineMode.PPOCRV5) {
                engineMode
            } else {
                dev.yunluo.zheguang.core.HandwritingEngineMode.OCHWPRO
            }
            val stackGroups = if (stackEnabled && strokes.size >= HandwritingStackSplitter.MIN_TOTAL_STROKES) {
                HandwritingStackSplitter().splitChain(
                    strokes = strokes,
                    probe = { batch -> HandwritingEngine.recognize(batch, PROBE_TOP_K, stackProbeMode) },
                )
            } else {
                emptyList()
            }
            if (stackGroups.size >= 2) {
                val groupCandidates = stackGroups.map { batch -> recognizeInk(batch, engineMode) }
                val usablePairs = stackGroups.zip(groupCandidates).filter { (_, cands) -> cands.isNotEmpty() }
                ZgTrace.on("handwriting") {
                    "停笔叠字切分 段=${usablePairs.size} 笔=${stackGroups.map { it.size }} 字=${usablePairs.map { it.second.firstOrNull()?.text.orEmpty() }}"
                }
                HandwritingDebugDump.dump(
                    this@ZheGuangImeService,
                    strokes,
                    usablePairs.map { (_, cands) -> cands.firstOrNull()?.text.orEmpty() },
                )
                withContext(Dispatchers.Main) {
                    if (token != handwritingRevision) return@withContext
                    if (usablePairs.size >= 2) {
                        var runningPrefix = ""
                        for (index in 0 until usablePairs.lastIndex) {
                            val (batch, cands) = usablePairs[index]
                            val ctx = buildHandwritingContext(runningPrefix)
                            val word = HandwritingCandidates.assembleWithContext(cands, ctx).firstOrNull().orEmpty()
                            if (word.isNotEmpty()) {
                                commitHandwritingPrefix(word, batch, 0)
                                runningPrefix += word
                            }
                        }
                        val (lastBatch, lastCands) = usablePairs.last()
                        handwritingLastInk = lastBatch
                        applyHandwritingSegments(listOf(lastCands))
                    } else {
                        applyHandwritingSegments(usablePairs.map { it.second })
                    }
                }
                return@launch
            }
            val wholeDirect = if (
                engineMode == dev.yunluo.zheguang.core.HandwritingEngineMode.PPOCRV5
            ) {
                recognizeInk(strokes, engineMode)
            } else {
                emptyList()
            }
            val hwContext = buildHandwritingContext()
            val segments = if (wholeDirect.firstOrNull()?.text?.length ?: 0 >= 2) {
                listOf(wholeDirect)
            } else {
                HandwritingChain().segment(
                    strokes,
                    pauseMs,
                    mergedScore = mergedScore,
                    predict = { batch -> recognizeInk(batch, engineMode) },
                    // DP 打分只要首选，走便宜的原序单次识别
                    probe = { batch -> HandwritingEngine.recognize(batch, PROBE_TOP_K, engineMode) },
                    context = hwContext,
                ).map { it.candidates }
            }
            HandwritingDebugDump.dump(
                this@ZheGuangImeService,
                strokes,
                segments.map { it.firstOrNull()?.text.orEmpty() },
            )
            withContext(Dispatchers.Main) {
                if (token != handwritingRevision) return@withContext
                applyHandwritingSegments(segments)
            }
        }
    }

    /** 认一段笔迹：按所选引擎模式结合空间笔顺重排与倒笔变体合出候选。 */
    private suspend fun recognizeInk(
        strokes: List<InkStroke>,
        mode: dev.yunluo.zheguang.core.HandwritingEngineMode =
            dev.yunluo.zheguang.core.HandwritingEngineMode.of(ZgSettings.handwritingEngineMode(this)),
    ): List<HandwritingCandidate> {
        // 图像模型（PP-OCRv5）本身不受笔顺倒装影响，跑一次即可
        if (mode == dev.yunluo.zheguang.core.HandwritingEngineMode.PPOCRV5) {
            return HandwritingEngine.recognize(strokes, HandwritingCandidates.MAX_CANDIDATES, mode)
        }
        val variants = HandwritingVariants.of(strokes)
        if (variants.size <= 1) {
            return HandwritingEngine.recognize(strokes, HandwritingCandidates.MAX_CANDIDATES, mode)
        }
        val results = variants.mapIndexed { index, variant ->
            currentCoroutineContext().ensureActive()
            // 双模融合下只有第 0 项（原序）需要跑一次 PP-OCRv5 图像分支，其余笔序变体只跑 OchwPro 轨迹分支
            val variantMode = if (index == 0) {
                mode
            } else {
                dev.yunluo.zheguang.core.HandwritingEngineMode.OCHWPRO
            }
            HandwritingEngine.recognize(variant, HandwritingCandidates.MAX_CANDIDATES, variantMode)
        }
        return HandwritingCandidates.fuse(results)
    }

    /**
     * 叠字在线切分检测：挂在 [handwritingStrokeGeneration] 上，不随新落笔取消。
     *
     * 用单次轻量 `probe` 探测，远快于 6 变体预览，能在连写下一字时及时把前字上屏并淡出。
     */
    private fun checkHandwritingStackSplit(strokes: List<InkStroke>, runPreviewAfter: Boolean = false) {
        if (!handwritingMode || strokes.isEmpty()) return
        if (!ZgSettings.handwritingOverlapWrite(this)) return
        if (!HandwritingEngine.isAvailable()) return
        val splitter = HandwritingStackSplitter()
        if (!splitter.hasCandidateCuts(strokes)) return
        if (handwritingStackJob?.isActive == true) return
        val gen = handwritingStrokeGeneration
        val livePreview = ZgSettings.handwritingLivePreview(this)
        val engineMode = dev.yunluo.zheguang.core.HandwritingEngineMode.of(
            ZgSettings.handwritingEngineMode(this),
        )
        // 叠字切分探测用 OchwPro 笔画时序分支：图像模型在两字叠写时会把混合图认成高分单字而掩盖切分点
        val probeMode = if (engineMode == dev.yunluo.zheguang.core.HandwritingEngineMode.PPOCRV5) {
            engineMode
        } else {
            dev.yunluo.zheguang.core.HandwritingEngineMode.OCHWPRO
        }
        handwritingStackJob = statsScope.launch {
            val wholeProbe = HandwritingEngine.recognize(strokes, PROBE_TOP_K, probeMode)
            val wholeScore = wholeProbe.firstOrNull()?.score ?: 0f
            val wholeText = wholeProbe.firstOrNull()?.text.orEmpty()
            val split = splitter.findSplit(
                strokes = strokes,
                wholeScore = wholeScore,
                wholeText = wholeText,
                probe = { batch -> HandwritingEngine.recognize(batch, PROBE_TOP_K, probeMode) },
            )
            if (split == null) {
                ZgTrace.on("handwriting") {
                    "叠字未切 n=${strokes.size} whole=$wholeText(${"%.2f".format(wholeScore)})"
                }
                withContext(Dispatchers.Main) {
                    handwritingStackJob = null
                    if (gen == handwritingStrokeGeneration && ::handwritingPad.isInitialized && !handwritingPad.isWriting) {
                        val latest = handwritingPad.strokes
                        if (latest.size > strokes.size) {
                            checkHandwritingStackSplit(latest, runPreviewAfter = livePreview)
                        } else if (runPreviewAfter && livePreview && latest.isNotEmpty()) {
                            previewHandwriting(latest)
                        }
                    }
                }
                return@launch
            }
            val prefix = strokes.subList(0, split.splitAt).toList()
            val suffix = strokes.subList(split.splitAt, strokes.size).toList()
            val prefixRaw = if (engineMode != dev.yunluo.zheguang.core.HandwritingEngineMode.OCHWPRO) {
                HandwritingEngine.recognize(prefix, HandwritingCandidates.MAX_CANDIDATES, engineMode)
            } else {
                recognizeInk(prefix, engineMode)
            }
            val prefixContext = buildHandwritingContext()
            val prefixWords = HandwritingCandidates.assembleWithContext(prefixRaw, prefixContext)
            val committedWord = prefixWords.firstOrNull().orEmpty()
            val suffixCandidates = if (livePreview && committedWord.isNotEmpty()) {
                HandwritingEngine.recognize(suffix, HandwritingCandidates.MAX_CANDIDATES, engineMode)
            } else {
                emptyList()
            }
            val suffixPreview = if (livePreview) {
                HandwritingCandidates.assembleWithContext(suffixCandidates, buildHandwritingContext(committedWord))
            } else {
                emptyList()
            }
            val suffixScore = suffixCandidates.firstOrNull()?.score ?: 0f
            ZgTrace.on("handwriting") {
                "叠字切分 cut=${split.splitAt}/${strokes.size} 提交='$committedWord' whole=$wholeText(${"%.2f".format(wholeScore)})"
            }
            withContext(Dispatchers.Main) {
                handwritingStackJob = null
                if (committedWord.isEmpty()) return@withContext
                if (gen != handwritingStrokeGeneration || !handwritingMode || !::handwritingPad.isInitialized) {
                    return@withContext
                }
                if (handwritingPad.strokes.size < strokes.size) return@withContext
                commitHandwritingPrefix(
                    word = committedWord,
                    prefixInk = prefix,
                    prefixCount = split.splitAt,
                    nextCandidates = if (livePreview && suffixPreview.isNotEmpty()) suffixPreview else emptyList(),
                )
                if (!handwritingPad.isWriting) {
                    val remaining = handwritingPad.strokes
                    if (livePreview && remaining.size == suffix.size && suffixPreview.isNotEmpty()) {
                        applyHandwritingPreview(suffixPreview, remaining, suffixScore)
                    } else if (livePreview && remaining.isNotEmpty()) {
                        previewHandwriting(remaining)
                    } else if (handwritingCandidates.isEmpty()) {
                        refreshHandwritingLayout()
                    }
                } else if (handwritingCandidates.isEmpty()) {
                    refreshHandwritingLayout()
                }
            }
        }
    }

    /**
     * 抬笔后的预览：认当前画板上的笔迹，候选摆上候选栏，首选写进输入框当组字。
     *
     * 有明确换字边界（或整行识别出多字）时实时拼出多字预览，写第二个字不会把第一个字冲成乱码。
     */
    private fun previewHandwriting(strokes: List<InkStroke>) {
        if (!handwritingMode || strokes.isEmpty()) return
        if (!ZgSettings.handwritingLivePreview(this)) return
        if (!HandwritingEngine.isAvailable()) return
        val pauseMs = ZgSettings.handwritingPauseMs(this).toLong()
        val stackEnabled = ZgSettings.handwritingOverlapWrite(this)
        val engineMode = dev.yunluo.zheguang.core.HandwritingEngineMode.of(
            ZgSettings.handwritingEngineMode(this),
        )
        val token = handwritingRevision
        handwritingPreviewJob?.cancel()
        handwritingPreviewJob = statsScope.launch {
            val whole = if (stackEnabled && engineMode != dev.yunluo.zheguang.core.HandwritingEngineMode.OCHWPRO) {
                // 叠字连写开启且启用 PP-OCRv5（本身免疫倒笔）时，中间逐笔预览只跑单次，避免多变体占满推理锁导致卡顿
                HandwritingEngine.recognize(strokes, HandwritingCandidates.MAX_CANDIDATES, engineMode)
            } else {
                recognizeInk(strokes, engineMode)
            }
            val wholeScore = whole.firstOrNull()?.score ?: 0f
            val wholeText = whole.firstOrNull()?.text.orEmpty()
            val hwContext = buildHandwritingContext()
            val preview = if (wholeText.length >= 2 || stackEnabled) {
                HandwritingCandidates.assembleWithContext(whole, hwContext)
            } else {
                val segs = HandwritingChain().segment(
                    strokes,
                    pauseMs,
                    mergedScore = wholeScore,
                    predict = { batch ->
                        if (batch == strokes) whole else recognizeInk(batch, engineMode)
                    },
                    probe = { batch ->
                        if (batch == strokes) whole else HandwritingEngine.recognize(batch, PROBE_TOP_K, engineMode)
                    },
                    context = hwContext,
                ).map { it.candidates }
                if (segs.size > 1) {
                    HandwritingPhrases.assembleScored(segs, hwContext).map { it.text }
                } else {
                    HandwritingCandidates.assembleWithContext(whole, hwContext)
                }
            }
            withContext(Dispatchers.Main) {
                if (token != handwritingRevision) return@withContext
                // 叠字开启时，已有高置信度预览字后突然多出一笔导致整段得分暴跌，先保住旧预览一笔防止闪烁
                if (stackEnabled &&
                    handwritingPreview.isNotEmpty() &&
                    handwritingPreviewScore >= STACK_HOLD_PREVIEW_SCORE &&
                    strokes.size == handwritingPreviewInk.size + 1 &&
                    wholeScore < STACK_CRASH_SCORE
                ) {
                    return@withContext
                }
                applyHandwritingPreview(preview, strokes, wholeScore)
            }
        }
    }

    /** 预览结果只摆到候选栏与输入框组字上，不落字。 */
    private fun applyHandwritingPreview(
        preview: List<String>,
        ink: List<InkStroke>,
        score: Float,
    ) {
        val word = preview.firstOrNull().orEmpty()
        if (word.isEmpty()) return
        // 结果与上一笔一样就不重画：逐笔预览最怕整行无谓地刷
        if (word == handwritingPreview && preview == handwritingCandidates) return
        handwritingSegments = emptyList()
        handwritingCandidates = preview
        handwritingPreview = word
        handwritingPreviewInk = ink
        handwritingPreviewScore = score
        handwritingPreviewFresh = true
        targetInputConnection()?.setComposingText(word, 1)
        updateCandidates()
    }

    /** 预览字已被应用落成正文：把那段删掉，这一轮手写作废。 */
    private fun abandonHandwritingPreview() {
        val length = handwritingPreview.length
        handwritingPreview = ""
        handwritingPreviewJob?.cancel()
        handwritingPreviewJob = null
        clearHandwritingCandidates()
        targetInputConnection()?.deleteSurroundingText(length, 0)
        refreshHandwritingLayout()
    }

    /** 切出来的几段结果并入队列；有排队的功能键就一并执行。 */
    private fun applyHandwritingSegments(segments: List<List<HandwritingCandidate>>) {
        val pending = handwritingPendingKey
        handwritingPendingKey = null
        val usable = segments.filter { it.isNotEmpty() }
        if (usable.isEmpty()) {
            // 认不出东西（模型缺失或推理进程没起来）：清掉笔迹并提示一次，避免画板一直留着墨迹阻塞键盘
            notifyHandwritingUnavailable()
            resetHandwriting()
            if (pending != null) onKey(pending)
            return
        }
        handwritingSegments = handwritingSegments + usable
        rebuildHandwritingCandidates()
        ZgTrace.on("handwriting") {
            "段=${handwritingSegments.size} n=${handwritingCandidates.size} ${handwritingCandidates.take(6)}"
        }
        // 认出来就清墨并**直接上屏**，候选栏那一行转成「改这个字」的修正行
        if (::handwritingPad.isInitialized) handwritingPad.clearInk(keepFading = true)
        commitHandwriting(handwritingCandidates.first())
        if (pending != null && pending.action != KeyAction.SPACE) onKey(pending)
    }

    /** 手写识别不可用时提示一次，不让它默默失效。 */
    private fun notifyHandwritingUnavailable() {
        if (handwritingUnavailableNotified) return
        handwritingUnavailableNotified = true
        toast("手写识别不可用")
    }

    /** 手写板上有墨时，删除类手势只清画板，不动宿主文字。 */
    private fun handwritingSwallowsDelete(): Boolean {
        if (!handwritingMode) return false
        if (::handwritingPad.isInitialized && handwritingPad.hasInk) {
            resetHandwriting()
            return true
        }
        return false
    }

    private val scope = MainScope()
    internal val serviceJobScope: CoroutineScope get() = scope
    private var layoutJob: Job? = null
    private var windowInfo: WindowLayoutInfo? = null
    private var snapshot: DeviceSnapshot? = null
    /** 只在窗口显示时消费设置变化。普通按键重排无须重新序列化整套外观与输入设置。 */
    private var settingsChanged = true

    /** 工具条「工具」键上有没有更新提示红点。 */
    private var updateNoticeDot = false

    /** 同一帧内的多次重排请求合并成一次。 */
    private var pendingRebuild = false
    private var pendingRebuildReason = ""

    /** 上次窗口布局回调的几何，完全相同时不重排。 */
    private var lastWindowLayoutState: List<Any?>? = null

    /** 上次排布时窗口报的宽度，窗口报出别的宽度时按它判断要不要重排。 */
    private var lastWindowWidthPx = 0

    /** 当前配色与皮肤的缓存，外观设置变化时清空。 */
    private var tokensCache: ThemeTokens? = null
    private var skinCache: KeyboardSkin? = null
    private var adaptedSkinCache: KeyboardSkin? = null
    private var adaptedSkinBase: KeyboardSkin? = null
    private var adaptedSkinWidth = -1f
    private var adaptedSkinHeight = -1f
    private var embeddedSkinCache: KeyboardSkin? = null
    private var embeddedSkinBase: KeyboardSkin? = null
    private var effectConfigCache: KeyboardEffectConfig? = null
    private var appliedDarkTheme: Boolean? = null
    private var lastStickerCheckedSkin: KeyboardSkin? = null
    private var lastRootSkin: KeyboardSkin? = null
    private var lastRootTokens: ThemeTokens? = null
    private var lastRootRoundedBottom: Boolean? = null
    private var lastRootRadius = -1f
    private var lastPreeditView: PreeditBubbleView? = null
    private var lastPreeditTokens: ThemeTokens? = null
    private var lastPreeditSkin: KeyboardSkin? = null
    private var lastPreeditDensity = -1f

    /** 皮肤是按哪一套外观配置建的，换布局或转向就换了一套。 */
    private var skinScope: AppearanceScope? = null

    /** 上一次套用的贴图表，用来判断要不要清按键视图里的贴图缓存。 */
    private var appliedStickerSignature: String = ""
    private val postureProvider by lazy { PostureProvider(this) }

    /** 系统报的导航栏高度，-1 表示还没读到。 */
    private var reportedNavInsetPx = -1

    /** 键盘底部给导航栏让出的高度：三键导航按系统报的真实高度抬起来。 */
    private val navBarHeight: Int
        get() = NavigationBarInsets.bottomInsetPx(this, reportedNavInsetPx)

    /** 面板与标题栏用的配色，和键盘皮肤同一套。 */
    private val theme: ThemeTokens
        get() = currentTokens()

    /** 面板里文字用的键盘字体与字号。 */
    private fun panelFont(): KeyboardFont = KeyboardFont.of(currentSkin())

    override fun onCreate() {
        super.onCreate()
        ZgTrace.install()
        settingsStore = PostureSettings(this)
        feedback = FeedbackController(this, settingsStore)
        clipboardRepository = ClipboardRepository(this, statsScope).apply {
            onNewText = { text, stamp -> offerClipboardText(text, stamp, fromCloud = false) }
            onNewCloudText = { text, stamp -> offerClipboardText(text, stamp, fromCloud = true) }
            onSensitiveText = { text, stamp -> offerSensitivePaste(text, stamp) }
            start()
        }
        ZgSettings.addChangeListener(this, appearanceListener)
        ZgSettings.addChangeListener(this, fuzzyPrefListener)
        hardwareBar = hardwareBarWanted()
        lastHardwareAttached = hardwareKeyboardAttached()
        applyModeFromSettings()
        UserDictPhraseBuilder.install(this)
        UserDictSync.installObserver(userDictObserver)
        RimeLearnedReset.attach(this)
        blockedWords = ZgSettings.blockedWords(this)
        // 优先把 rime 引擎与当前方案拉起来，避免被联想大表解压与 46k 英文词典抢走冷启动 CPU/IO
        startRimeEngine()
        // 第一阶段：只预热首键路径必需的小表，避免首键在主线程同步读资源或解压 gzip
        statsScope.launch {
            HanVariant.warm()
            SyllableBigram.available
            if (ZgSettings.rareCharsEnabled(this@ZheGuangImeService)) RareChars.warm()
        }
        if (english) warmUpEnglishDictionary()
        if (strokeMode) warmStrokeEngineAsync()
        loadUserPriorityEntries()
        // 兜底：若引擎启动较慢或失败，1.5s 后仍把次级底表预热起来
        statsScope.launch {
            delay(1_500L)
            warmSecondaryTables()
        }
        // 手写推理进程：仅在当前就是手写/全屏手写时按所选模式异步预热，否则只预拉起进程不占大模型内存
        runCatching {
            val hwMode = dev.yunluo.zheguang.core.HandwritingEngineMode.of(
                ZgSettings.handwritingEngineMode(this),
            )
            if (handwritingMode || ZgSettings.handwritingFullKeyboard(this) || ZgSettings.keyboardHandwriting(this)) {
                HandwritingEngine.warmup(this, hwMode)
            } else {
                HandwritingEngine.prebind(this)
            }
        }
    }

    /**
     * 第二阶段预热：首键不依赖的重表（联想底表 2MB gzip、词对、英文词典、繁体表、随包 6.8MB 词频表）
     * 等主引擎方案就绪后再错峰加载，避免进程被系统回收重启后和首键抢 CPU 与闪存 IO。
     */
    private fun warmSecondaryTables() {
        if (!secondaryWarmupStarted.compareAndSet(false, true)) return
        statsScope.launch {
            val tid = android.os.Process.myTid()
            val previousPriority = android.os.Process.getThreadPriority(tid)
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                if (ZgSettings.traditionalEnabled(this@ZheGuangImeService)) HanVariant.warmTraditional()
                englishWordPairs()
                chineseWordPairs()
                loadAppWords()
                loadContextualRegret()
                loadAppLanguageMemory()
                loadAdaptiveEmailSuffixes()
                refreshTouchProfile()
                val startedAt = SystemClock.elapsedRealtime()
                ContinuationTable.warm()
                // 静态表是并行的第四路，不再只是「连续表缺失时的回落」，必须一起预热
                AssociationTable.warm()
                ZgTrace.on("warm") { "联想底表 ${SystemClock.elapsedRealtime() - startedAt}ms" }
            } finally {
                runCatching { android.os.Process.setThreadPriority(previousPriority) }
            }
            warmUpEnglishDictionary()
            rimeEngine?.warmDictionaryWords()
        }
    }

    /** 清空学过的词后让 rime 重新读 userdb。 */
    internal fun reloadRimeSessions() {
        rimeEngine?.reloadSessions()
    }

    /** 清空学过的词时把内存里的英文自学习词表也同步清掉。 */
    internal fun clearEnglishLearnedInMemory() {
        synchronized(englishLearnedLock) {
            englishLearned = emptyList()
            englishLearnedLoaded = true
            englishLearnedRevision++
        }
    }

    /**
     * 清空学过的词时由后台线程调用：先取消待落盘任务并清空内存与会话上下文，
     * 再在 [pairFlushMutex] 互斥锁内删除磁盘文件，彻底杜绝并发写盘复活已删文件。
     */
    internal fun clearLearnedMemoryAndFiles() {
        strokeHistorySaveJob?.cancel()
        shapeLearnedSaveJob?.cancel()
        pairFlushJob?.cancel()
        lastStrokeLearn = null
        sessionTopicCache.clear()
        synchronized(strokeHistoryLock) {
            strokeHistory = StrokeUserHistory.empty()
            strokeHistoryDirty = false
            strokeHistoryRevision++
        }
        synchronized(shapeLearnedLock) {
            shapeLearned.clear()
            shapeLearnedLoaded = true
            shapeLearnedDirty = false
            shapeLearnedRevision++
        }
        synchronized(this) {
            chinesePairs = ChineseAssociation.empty()
            chinesePairsDirty = false
            chinesePairsRevision++
            predictionFeedback = PredictionFeedback.empty()
            predictionFeedbackDirty = false
            predictionFeedbackRevision++
            appWords = AppWords.empty()
            appWordsDirty = false
            appWordsRevision++
        }
        runBlocking {
            pairFlushMutex.withLock {
                strokeHistoryFile().delete()
                shapeLearnedFile().delete()
                chinesePairsFile().delete()
                predictionFeedbackFile().delete()
                appWordsFile().delete()
            }
        }
        scope.launch {
            clearPredictionContext()
            if (::candidateBar.isInitialized && (composing.isNotEmpty() || predictions.isNotEmpty())) {
                updateCandidates()
            }
        }
    }

    /** 重建 rime 侧的学习词镜像：重载会话后把用户词整份重推一遍。 */
    internal fun rebuildRimeUserWords() {
        rimeEngine?.reloadSessions()
        scope.launch { noteUserDictChanged() }
    }

    /** 后台建立引擎；建好后切到当前方案并重排键盘。重复调用只会有一次在跑。 */
    /** 创建和替换共用一个任务，收起再弹出时也要等旧会话退出。所有引用在主线程交接。 */
    private fun startRimeEngine(replacing: RimeEngine? = null, resetRuntime: Boolean = false) {
        if (serviceDestroyed || rimeEngine != null || rimeEngineJob?.isActive == true) return
        rimeEngineJob = scope.launch {
            val wantsJapanese = japaneseEnabled()
            val wantsCantonese = cantoneseEnabled()
            val wantsFuzzy = RimeBoot.fuzzyIds(this@ZheGuangImeService)
            val wantsAbbrev = RimeBoot.abbrevConfig(this@ZheGuangImeService)
            val wantsGrammar = RimeBoot.grammarSignature(this@ZheGuangImeService)
            val created = withContext(Dispatchers.IO) {
                rimeSchemaMutex.withLock {
                    if (replacing != null) RimeBoot.discard(replacing, resetRuntime)
                    RimeBoot.create(
                        this@ZheGuangImeService,
                        wantsJapanese,
                        wantsCantonese,
                        wantsFuzzy,
                        wantsAbbrev.first,
                        wantsAbbrev.second,
                    )
                }
            }
            // 服务销毁会取消协程，进程缓存里的会话可由下一个服务直接接手。
            rimeEngineJob = null
            if (created == null) {
                notifyRimeFailure()
                return@launch
            }
            rimeJapaneseLoaded = wantsJapanese
            rimeCantoneseLoaded = wantsCantonese
            rimeFuzzyRules = wantsFuzzy
            rimeAbbrevConfig = wantsAbbrev
            rimeGrammarSignature = wantsGrammar
            appliedUserDictVersion = null
            deletedUserWords.clear()
            emojiOptionPushed = null
            predictionOptionPushed = null
            traditionalOptionPushed = null
            learningOptionPushed = null
            rimeFailureNotified = false
            rimeEngine = created
            // 部署期间可能已经换了语言、方案或模型，按现在的设置选一次。
            syncOptionalAssets()
            if (rimeEngine !== created) return@launch
            syncFuzzySchema()
            syncGrammarModel()
            applyEngineMode()
            scheduleUserDictSync()
        }
    }

    /** 引擎起不来时把原因露出来，同一个进程只提示一次。 */
    private fun notifyRimeFailure() {
        pendingSpace = null
        val reason = RimeEngine.lastFailure ?: "未知原因"
        ZgTrace.on("rime") { "引擎不可用：$reason" }
        if (rimeFailureNotified) return
        rimeFailureNotified = true
        scope.launch {
            Toast.makeText(
                this@ZheGuangImeService,
                "晢珖：输入引擎启动失败（$reason），请重新切换输入法重试",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    override fun onCreateInputView(): View {
        val density = resources.displayMetrics.density
        val barHeight = (KeyboardMetricsCalculator.CANDIDATE_BAR_DP * density).toInt()
        val skin = currentSkin()
        // 胶囊预留区不画系统底色，键盘只保留自己的圆角背景。
        applyTransparentWindowBackground()

        root = object : FrameLayout(this) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                // 按下后冻结这一行，避免抬手时选中已换位的词。
                if (event.actionMasked == MotionEvent.ACTION_DOWN) predictionRow?.job?.cancel()
                return super.dispatchTouchEvent(event)
            }
        }
        // 悬浮模式靠这个空白视图把输入视图窗口撑到整屏，普通模式高度为 0
        windowSpacer = View(this)
        root.addView(windowSpacer, FrameLayout.LayoutParams(1, 0))
        surface = FrameLayout(this).apply {
            background = GradientDrawable()
            outlineProvider = topCornerOutline
        }
        // 键盘背景从窗口顶部铺起，胶囊预留区落在背景里。
        root.addView(
            surface,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT),
        )

        candidateBar = CandidateBarView(this)
        keyboardView = KeyboardView(this).apply {
            listener = this@ZheGuangImeService
            onPressFeedback = { spec ->
                feedback.keyPress(currentPosture(), this)
                recordKey(spec)
            }
            onKeyTouch = { key, fx, fy ->
                lastTouchKey = key
                recordTouch(key.spec, fx, fy)
            }
            adaptiveHitContextProvider = { buildAdaptiveHitContext() }
            onBubbleChoice = { spec, cell -> commitBubbleChoice(spec, cell) }
            // 退格左滑：组字气泡有内容时先清空组字，空着才连续删
            preeditContentProvider = { !composition.isEmpty }
            // 长按连删到没字了就不再震动
            repeatHasContentProvider = {
                if (!composition.isEmpty || (composition.caret >= 0 && preeditEditable())) {
                    true
                } else {
                    val connection = targetInputConnection()
                    connection == null ||
                        !runCatching { connection.getSelectedText(0) }.getOrNull().isNullOrEmpty() ||
                        hasTextInDirection(connection, -1)
                }
            }
        }
        gestureController = KeyboardGestureController(this, keyboardView, this).apply {
            onCommaLongPress = { toggleEnglishWordMode() }
            onLanguagePickerOpen = { key -> showLanguagePicker(key) }
            onLanguagePickerDrag = { x, y -> dragLanguagePicker(x, y) }
            onLanguagePickerCommit = { commitLanguagePicker() }
            onLanguagePickerCancel = {
                dismissLanguagePicker(animated = false)
                // 选择器收起后自动填充气泡回到候选栏那一行
                if (inlineChips.isNotEmpty()) updateCandidates()
            }
            flickBubbleText = { spec, direction ->
                val text = if (direction == KeyFlick.UP) spec.swipeUp else spec.swipeDown
                if (text.isNotEmpty()) {
                    Punctuation.convert(text, chineseLike, japanese)
                } else {
                    // 动作型 flick 没有文字，气泡里显示这个方向要做的事
                    when (if (direction == KeyFlick.UP) spec.swipeUpAction else spec.swipeDownAction) {
                        KeyAction.SYMBOLS -> "符"
                        KeyAction.SEPARATOR -> "分词"
                        else -> ""
                    }
                }
            }
        }
        keyboardView.setOnTouchListener(gestureController)
        // 视图晚于设置读出来，这里补一次触摸手势用的设置
        applyTouchSettings()
        surface.addView(
            keyboardView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT),
        )
        surface.addView(
            candidateBar,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, barHeight),
        )
        voiceBanner = VoiceStatusBannerView(this).apply { visibility = View.GONE }
        surface.addView(
            voiceBanner,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, barHeight),
        )
        translateBar = TranslateBarView(this).apply {
            visibility = View.GONE
            callback = object : TranslateBarView.Callback {
                override fun onFocusRequested() {
                    dismissInputOverlays(animated = true)
                    setTranslateBarFocus(true)
                }
                override fun onTextChanged(text: String) = liveTranslate.onTextChanged(text)
                override fun onModeClick(anchor: View) = showTranslateModeMenu(anchor)
                override fun onSourceClick(anchor: View) = showTranslateLanguageMenu(anchor, isSource = true)
                override fun onTargetClick(anchor: View) = showTranslateLanguageMenu(anchor, isSource = false)
                override fun onSwapClick() = swapTranslateLanguages()
                override fun onTranslateAllClick() = translateHostInputAll()
                override fun onDownloadClick() {
                    liveTranslate.downloadMissingOfflineModels()
                    refreshTranslateBar()
                }
                override fun onClearClick() = clearTranslateBar()
                override fun onScreenTranslateClick() = startScreenTranslate()
                override fun onCloseClick() = closeTranslateBar(commitWritten = true)
            }
        }
        surface.addView(
            translateBar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                (TranslateBarView.BAR_HEIGHT_DP * density).toInt(),
            ),
        )
        clipboardSearchBar = ClipboardSearchBarView(this).apply {
            visibility = View.GONE
            callback = object : ClipboardSearchBarView.Callback {
                override fun onFocusRequested() {
                    dismissInputOverlays(animated = true)
                    setClipboardSearchFocus(true)
                }
                override fun onQueryChanged(query: String) {
                    renderResults(clipboardRepository.items, query)
                }
                override fun onBackToListClick() {
                    closeClipboardSearch(rebuild = true)
                    openClipboardPanel()
                }
                override fun onClearClick() = clearClipboardSearchQuery()
                override fun onCloseClick() = closeClipboardSearch(rebuild = true)
                override fun onPickEntry(entry: ClipEntry) {
                    feedback.pick(clipboardSearchBar)
                    closeClipboardSearch(rebuild = true)
                    commitClipEntry(entry)
                }
                override fun onLongPressEntry(entry: ClipEntry) {
                    feedback.pick(clipboardSearchBar)
                    closeClipboardSearch(rebuild = true)
                    openClipboardPanel(initialSplitKey = entry.key)
                }
                override fun onDeleteEntry(entry: ClipEntry) {
                    feedback.pick(clipboardSearchBar)
                    clipboardRepository.deleteEntry(entry)
                }
            }
        }
        surface.addView(
            clipboardSearchBar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                (ClipboardSearchBarView.TOTAL_HEIGHT_DP * density).toInt(),
            ),
        )
        liveTranslate.host = object : LiveTranslateController.Host {
            override val isBarOpen: Boolean get() = translateBarOpen
            override val isBarFocused: Boolean get() = translateBarFocused
            override fun hostInputConnection(): InputConnection? = currentInputConnection
            override fun barText(): String = if (::translateBar.isInitialized) translateBar.currentText() else ""
            override fun setBarText(text: String) {
                if (::translateBar.isInitialized) translateBar.setBarText(text)
            }
            override fun clearBarText() {
                if (::translateBar.isInitialized) translateBar.setBarText("")
            }
            override fun onUiStateChanged() = refreshTranslateBar()
            override fun onErrorToast(message: String) = toast(message)
            override fun onOpenTranslateSettings() = openSettings(SettingsIntents.PAGE_TRANSLATE)
        }
        translateDownloadJob?.cancel()
        translateDownloadJob = scope.launch {
            TranslateModelDownloadManager.state.collect {
                if (translateBarOpen) refreshTranslateBar()
            }
        }

        preeditView = PreeditBubbleView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding((10 * density).toInt(), 0, (10 * density).toInt(), 0)
            gravity = Gravity.CENTER
            // 胶囊只有一行高，长代码横向省略，不换行
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, preeditCornerRadiusPx)
                }
            }
            // 点气泡里的拼音：光标放到点的位置，之后字母与退格都改这里
            setOnTouchListener { _, event -> handlePreeditTouch(event) }
        }
        root.addView(
            preeditView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, (PREEDIT_PILL_DP * density).toInt()).apply {
                leftMargin = (10 * density).toInt()
                topMargin = 0
            },
        )

        guessBubbleView = GuessBubbleView(this).apply {
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, preeditCornerRadiusPx)
                }
            }
            setOnClickListener { commitSentenceGuess() }
        }
        root.addView(
            guessBubbleView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, (PREEDIT_PILL_DP * density).toInt()).apply {
                gravity = Gravity.TOP or Gravity.RIGHT
                rightMargin = (10 * density).toInt()
                topMargin = 0
            },
        )

        pressOverlay = KeyPressOverlay(this).apply { color = pressOverlayColor(theme.keyPressed) }
        surface.addView(
            pressOverlay,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 0).apply {
                topMargin = 0
            },
        )
        oneHandedBar = OneHandedSideBarView(
            this,
            onExit = {
                feedback.pick(oneHandedBar)
                if (isOneHandedMode()) toggleOneHandedMode()
            },
            onSwapSide = {
                feedback.pick(oneHandedBar)
                swapOneHandedSide()
            },
            onResize = {
                feedback.pick(oneHandedBar)
                enterKeyboardTuning()
            },
        ).apply { visibility = View.GONE }
        surface.addView(oneHandedBar, FrameLayout.LayoutParams(0, 0))
        // 手写画板：位置由重排时给的矩形定，铺满键盘时盖住包括工具栏与编辑区在内的整个键盘
        handwritingPad = HandwritingPadView(this).apply {
            visibility = View.GONE
            pauseMs = ZgSettings.handwritingPauseMs(this@ZheGuangImeService).toLong()
            strokeFadeEnabled = ZgSettings.handwritingOverlapWrite(this@ZheGuangImeService)
            // 落笔：现读停笔时长、作废还在跑的识别；上一轮的候选与预览留着，别让候选栏来回换
            onStrokeStart = {
                lastKeyAt = SystemClock.elapsedRealtime()
                pauseMs = ZgSettings.handwritingPauseMs(this@ZheGuangImeService).toLong()
                strokeFadeEnabled = ZgSettings.handwritingOverlapWrite(this@ZheGuangImeService)
                if (recallPicking) cancelRecallPicking()
                if (!composition.isEmpty) commitCompositionNow()
                dismissPasteSuggestion()
                handwritingRevision++
                handwritingPendingKey = null
                handwritingJob?.cancel()
                handwritingJob = null
                handwritingPreviewJob?.cancel()
                handwritingPreviewJob = null
                // 修正行只收起，已上屏的字留着，新的一笔算新字；没东西要清就不进候选刷新
                val hadFix = handwritingFixText.isNotEmpty()
                val hadPredictions = predictions.isNotEmpty()
                if (hadFix) handwritingFixText = ""
                if (hadPredictions) predictions = emptyList()
                if (hadFix || hadPredictions) updateCandidates()
            }
            onStrokesIdle = { strokes ->
                lastKeyAt = SystemClock.elapsedRealtime()
                val stackCandidate = ZgSettings.handwritingOverlapWrite(this@ZheGuangImeService) &&
                    HandwritingStackSplitter().hasCandidateCuts(strokes)
                if (stackCandidate) {
                    // 有候选叠字切点时只跑轻量切分，不和 6 变体预览同时抢推理进程锁；没切出再补预览
                    handwritingPreviewJob?.cancel()
                    handwritingPreviewJob = null
                    checkHandwritingStackSplit(strokes, runPreviewAfter = true)
                } else if (handwritingStackJob?.isActive != true) {
                    previewHandwriting(strokes)
                }
            }
            onPaused = { strokes -> if (strokes.isNotEmpty()) recognizeHandwriting() }
            // 键盘那边已经在长按（移光标、连删、拖悬浮键盘）时，后面的滑动归按键，别抢来写字
            holdEngaged = { gestureController.longPressEngaged || keyboardView.repeatDeleting }
        }
        // 标点条属于键区，挂得比面板早，面板/整页/选择器天然盖在它上面
        punctStrip = NinePunctStripView(this).apply {
            visibility = View.GONE
            onPick = { mark ->
                feedback.pick(this)
                commitQuickPunctuation(mark, convert = page != Page.NUMBER)
            }
        }
        root.addView(punctStrip, FrameLayout.LayoutParams(0, 0))
        // 音节选择器跟标点条抢左列，同样挂在面板之前
        readingPanel = NineKeyReadingView(this).apply {
            visibility = View.GONE
            onPick = { reading ->
                feedback.pick(this)
                ZgTrace.on("reading") { "点读音 '${reading.letters}'${if (reading.near) "（近音）" else ""}" }
                confirmNineSyllable(reading)
            }
        }
        root.addView(readingPanel, FrameLayout.LayoutParams(0, 0))
        // 画板挂在标点条之后、面板之前：整块键盘（含标点条）都能起笔，面板与浮层仍盖在它上面
        root.addView(handwritingPad, FrameLayout.LayoutParams(0, 0))
        voicePad = VoicePadView(this).apply {
            visibility = View.GONE
            onHoldStart = { startVoicePadSession() }
            onHoldStop = { stopVoiceSession() }
            onHoldCancel = { cancelVoiceSession() }
            onMissingModelTap = { openSettings(SettingsIntents.PAGE_VOICE) }
        }
        root.addView(voicePad, FrameLayout.LayoutParams(0, 0))
        cachedClipboardPanel = null
        panelHost = PanelHost(this, theme)
        panelHost.onHidden = {
            refreshReadingPanel()
            // 面板收起后自动填充气泡才重新占候选栏那一行
            if (inlineChips.isNotEmpty()) updateCandidates()
        }
        root.addView(
            panelHost,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 0, Gravity.TOP),
        )
        pageHost = FrameLayout(this).apply { visibility = View.GONE }
        root.addView(
            pageHost,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 0, Gravity.TOP),
        )
        languagePicker = LanguagePickerView(this).apply {
            visibility = View.GONE
        }
        languagePicker.onSelectionChanged = { feedback.pick(languagePicker) }
        root.addView(languagePicker, FrameLayout.LayoutParams(0, 0))
        hardwareBarView = HardwareCandidateBarView(this).apply {
            visibility = View.GONE
            onCandidateClick = { index -> pickHardwareCandidate(index) }
            onCandidateLongClick = { index ->
                if (composing.isNotEmpty()) candidates.getOrNull(index)?.let { promptDeleteUserWord(it) }
            }
            onPageClick = { delta -> pageHardwareBar(delta) }
            onLanguageClick = { toggleHardwareLanguage() }
            onKeyboardClick = { showSoftKeyboardOverHardware() }
        }
        root.addView(
            hardwareBarView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT),
        )
        deleteDialog = ConfirmDialogView(this)
        root.addView(
            deleteDialog,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        translateOptionOverlay = TranslateOptionOverlay(this)
        root.addView(
            translateOptionOverlay,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        candidateBar.onCandidateSelected = { word -> pickCandidate(word) }
        candidateBar.onPasteRequested = { if (!handwritingPenDown) pasteClipboardSuggestion(full = false) }
        candidateBar.onFullPasteRequested = { if (!handwritingPenDown) pasteClipboardSuggestion(full = true) }
        // 内联填充气泡右端的叉：用户主动收起这一轮自动填充建议
        candidateBar.onDismissInline = { dismissInlineChips() }
        // 右端的叉：剪贴板建议里收起建议，联想行里收起联想，数字页里收起算式结果
        candidateBar.onDismissSuggestion = { dismissCandidateRow() }
        candidateBar.onExpandRequested = { expandCandidateRow() }
        candidateBar.onLoadMore = { loadMoreCandidates() }
        // 手写那一行是识别结果，长按不该走「删用户词」那套
        candidateBar.onCandidateLongPress = { word ->
            if (!handwritingPenDown && handwritingCandidates.isEmpty()) promptDeleteUserWord(rawCandidate(word))
        }
        applyRootBackground(skin)
        applySkinToViews(skin)
        // 输入法窗口压在导航栏底下，键区得按系统报的导航栏高度自己让出来
        reportedNavInsetPx = NavigationBarInsets.reported(window?.window?.decorView)
        root.setOnApplyWindowInsetsListener { _, insets ->
            traceInsets(insets)
            applyNavigationInset(NavigationBarInsets.reported(insets))
            applyCutoutInset(insets)
            insets
        }
        // 视图是后加进窗口的，主动要一次 inset，别等到下次窗口变化才有值
        root.requestApplyInsets()
        // 旋转后窗口宽度可能晚一两帧才跟上来，比一比排布时窗口报的宽度，不一致就按新宽度重排
        root.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            val width = view.width
            if (width <= 0 || lastWindowWidthPx <= 0) return@addOnLayoutChangeListener
            if (abs(width - lastWindowWidthPx) <= LAYOUT_WIDTH_TOLERANCE_PX) return@addOnLayoutChangeListener
            ZgTrace.on("layout") { "窗口宽度 $lastWindowWidthPx → $width，重排" }
            rebuildLayout("窗口宽度变化", immediate = false)
        }
        // 新视图还没有 handler，先清掉上一个视图留下的待重排标记
        pendingRebuild = false
        observeWindowLayout()
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        pendingSpace = null
        inputViewShown = true
        // 待机久了页缓存可能已被回收：在窗口弹出动画开始前就提前在后台把方案文件预读进页缓存，
        // 抢在用户手指落到第一键之前完成（内部按 RIME_PREFETCH_INTERVAL_MS 节流，onWindowShown 不会重复跑）
        prefetchRimeSchema()
        privateInput = isPrivateInputType(info?.inputType ?: 0)
        activeSceneProfile = SceneClassifier.classify(
            packageOrAppId = info?.packageName,
            inputType = info?.inputType ?: 0,
            imeOptions = info?.imeOptions ?: 0,
        )
        if (privateInput) clearPredictionContext()
        // 实体键盘的第一个字母唤起了窗口时，这一下已经进了组字，不能清掉；
        // 同一个输入框自己重起输入视图（应用侧 restartInput）也不算换框，正在打的编码同样留着
        val keepComposing = !composition.isEmpty &&
            (restarting || (hardwareShowPending && hardwareBar))
        ZgTrace.on("start") {
            "起输入视图 restarting=$restarting keep=$keepComposing 组字=$composing " +
                "已选='${composition.pickedText}' 原文=${composition.literalsText}"
        }
        hardwareShowPending = false
        // 诊断记录开着时盯着帧间隔，滑动卡顿才有得看
        JankWatch.start()
        refreshHardwareMode()
        hardwareQuotes = HardwareKeys.QuoteState()
        hardwareConsumedKeys.clear()
        hardwareCursorOnScreen = null
        // 上一个会话留下的整页视图要收掉，否则键面还是隐藏的
        if (page != Page.LETTERS || pageOverlayOpen) hidePage()
        if (!keepComposing) {
            composition.clearAll()
            candidates = emptyList()
            // 上一个会话挂在输入框里的手写组字也一并收掉
            clearHandwritingPreview()
        }
        predictions = emptyList()
        // 换了输入框就不该接着上一处的词联想，等这里上屏第一个词再开始
        predictionsSuppressed = true
        pasteSuggestion = null
        pendingCloudPaste = null
        pendingSensitivePaste = null
        clearRollbackState()
        lastAutoEnglishSpace = false
        lastEnglishSpaceAtMs = 0L
        formulaPreview = null
        beforeCursorSmartPreview = null
        emailSuffixMatch = null
        emailSuffixDismissedKey = null
        emailSuffixBeforeKey = null
        // 每次弹键盘重新给机会：上一次会话里点过叉不再影响这一轮
        inlineDismissed = false
        // 大写状态跟着会话复位，不然重新弹键盘第一下就是裸大写字母
        shiftState = ShiftState.OFF
        directEnglishTracker.reset()
        dropTuningOverlay()
        dismissLanguagePicker(animated = false)
        cancelVoiceSession()
        clearSentenceGuess()
        if (::panelHost.isInitialized) panelHost.hide(animated = false)
        if (!restarting && translateBarOpen) {
            closeTranslateBar(commitWritten = true, rebuild = false)
        }
        if (!restarting && clipboardSearchOpen) {
            closeClipboardSearch(rebuild = false)
        }
        applyTransparentWindowBackground()
        applyModeFromSettings()
        userGlobalLanguage = language
        val rememberedAppLang = loadAppLanguageMemory().get(info?.packageName)
        val fieldDecision = FieldInputPolicy.resolve(
            inputType = info?.inputType ?: 0,
            imeOptions = info?.imeOptions ?: 0,
            packageName = info?.packageName,
            userLanguage = userGlobalLanguage.code,
            rememberedAppLanguage = rememberedAppLang,
            enableAppLanguageMemory = true,
        )
        activeFieldDecision = fieldDecision
        if (fieldDecision.isPrivate) {
            privateInput = true
            clearPredictionContext()
        }
        val effectiveNoLearn = learningDisabled
        sessionTopicCache.setPrivateMode(effectiveNoLearn, clearOnPrivate = privateInput)
        // 只要当前输入框因临时策略（密码/URL/数字）、代码终端或按应用记忆切离了全局语言，
        // 均置位 transientLanguageActive，确保 persistMode() 永不覆盖用户的全局语言偏好
        transientLanguageActive = fieldDecision.transientLanguage != TransientLanguage.NONE ||
            fieldDecision.isCodeOrTerminal ||
            fieldDecision.effectiveLanguage != userGlobalLanguage.code
        // 即使 restarting == true（Chrome/WebView/Compose 频繁 restartInput），也必须重新施加字段策略，
        // 避免上面的 applyModeFromSettings() 把密码/URL/数字框弹回中文全键盘
        if (!keepComposing && fieldDecision.pageOverride == FieldPageOverride.NUMBER_PAD && !hardwareBar) {
            page = Page.NUMBER
        }
        val targetLang = Language.entries.firstOrNull {
            it.code == fieldDecision.effectiveLanguage &&
                it.code in enabledLanguages &&
                LanguagePackDownloads.available(this, it.code)
        }
        if (targetLang != null && targetLang != language) {
            applyTransientOrFieldLanguage(targetLang)
        }
        settingsChanged = false
        if (voiceMode) warmupSpeechEngine()
        if (chinese && !privateInput) SentenceGuessEngine.warmupRanking(this)
        if (ZgSettings.sentenceGuessEnabled(this)) SentenceGuessEngine.warmup(this)
        // 输入框里可能本来就有字：开键盘时读一次上文并预热话题缓存，光标停在已有内容后面也能接着联想
        refreshEditorContext(force = true, seedTopicCache = !effectiveNoLearn)
        predictionsSuppressed = editorContext.isNullOrEmpty()
        maybeAutoCapitalizeEnglish(rebuild = false)
        // 换到新输入框或空输入框时，同步清空 Rime 会话里上一处残留的 commit_history
        if (!keepComposing && (!restarting || editorContext.isNullOrEmpty())) {
            clearRimeContextHistoryIfReady()
        }
        // 每次开键盘重读一次当前形态的反馈参数
        feedback.refresh(currentPosture())
        // 键盘刚打开时补读一次剪贴板并维持低流量实时同步，收键盘即停
        clipboardRepository.capture()
        clipboardRepository.startLiveSync()
        // 导航栏高度可能在上次会话之后变了（切了导航方式、进出横屏），开键盘时再读一次
        applyNavigationInset(NavigationBarInsets.reported(window?.window?.decorView))
        rebuildLayout("开始输入", immediate = false)
        updateCandidates()
        scheduleEmailSuffixes()
    }

    /**
     * 交给系统一个内联建议请求，尺寸按候选栏那一行算。
     *
     * 只有报了 `supportsInlineSuggestions` 的输入法才会被问到；密码管理器拿这个请求
     * 决定气泡数量的上限与每条建议的宽高区间，样式包里要带上 v1 模板标记，
     * 否则守规矩的密码管理器会认为输入法画不出气泡而什么都不给。
     */
    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        val dm = resources.displayMetrics
        val height = (INLINE_CHIP_HEIGHT_DP * dm.density).toInt()
        val sidePad = (INLINE_CHIP_SIDE_PAD_DP * dm.density).toInt()
        val minWidth = (INLINE_CHIP_MIN_WIDTH_DP * dm.density).toInt()
        // 右边那颗收起叉是普通 View，气泡是远端 surface 会压在上面，宽度要给叉让出来
        val closeRoom = (INLINE_CLOSE_ROOM_DP * dm.density).toInt()
        val maxWidth = (windowWidthPx(dm) - sidePad * 2 - closeRoom).coerceAtLeast(minWidth * 2)
        val spec = InlinePresentationSpec.Builder(Size(minWidth, height), Size(maxWidth, height))
        inlineChipStyle()?.let(spec::setStyle)
        ZgTrace.on("inline") {
            "申请内联填充建议 ${minWidth}..${maxWidth}×$height v1=${UiVersions.getVersions(uiExtras)}"
        }
        return runCatching {
            InlineSuggestionsRequest.Builder(listOf(spec.build()))
                .setMaxSuggestionCount(INLINE_MAX_CHIPS)
                .build()
        }.getOrNull()
    }

    /** 系统把密码管理器的气泡交过来了：inflate 成真视图后摆到候选栏那一行。 */
    @RequiresApi(Build.VERSION_CODES.R)
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        // 用户刚点了叉：这一轮不再打扰，等换框或重开键盘
        if (inlineDismissed) return true
        // 不按「申请时的会话代次」硬校验：框架的请求与响应本来就能横跨 inputStarted，
        // 常见时序是 request → 又一次 onStartInput → response，硬校验会把正常响应全丢掉、
        // 而且系统不会重发。跨框的旧气泡由 onStartInput 里换框时 discardInlineChips() 负责。
        val suggestions = response.inlineSuggestions.take(INLINE_MAX_CHIPS)
        ZgTrace.on("inline") { "收到内联填充建议 ${response.inlineSuggestions.size} 条" }
        if (suggestions.isEmpty()) {
            clearInlineChips()
        } else {
            inflateInlineChips(suggestions)
        }
        return true
    }

    /** 内联气泡的样式包：字号与字色跟着当前皮肤走，取不到就用 v1 的默认样式。 */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun inlineChipStyle(): Bundle? = runCatching {
        val builder = InlineSuggestionUi.newStyleBuilder()
        runCatching {
            // 请求来得比首次量算早，键盘面尺寸还没定，这时按未适配的皮肤取字色
            val skin = if (skinFaceWidthPx > 0f) adaptedSkin() else currentSkin()
            val title = TextViewStyle.Builder()
                .setTextSize(
                    TypedValue.COMPLEX_UNIT_SP,
                    INLINE_CHIP_TEXT_SP * skin.fontScale * skin.candidateTextScale,
                )
                .setTextColor(skin.candidateText)
                .setLayoutMargin(dp(2f), 0, dp(2f), 0)
                .build()
            val icon = ImageViewStyle.Builder().setLayoutMargin(0, 0, 0, 0).build()
            builder.setTitleStyle(title)
            builder.setStartIconStyle(icon)
            builder.setEndIconStyle(icon)
        }
        UiVersions.newStylesBuilder().addStyle(builder.build()).build()
    }.getOrNull()

    /** 逐个 inflate 建议视图；有建议给不出内容时按超时收下已经拿到的。 */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun inflateInlineChips(suggestions: List<InlineSuggestion>) {
        // 换代次：上一批迟到的回调一律丢掉，免得凑出半批气泡
        val generation = ++inlineGeneration
        val slots = arrayOfNulls<View>(suggestions.size)
        inlineInflight = slots
        inlineInflightReceived = 0
        inlineHandler.removeCallbacks(inlineCollectTimeout)
        inlineHandler.postDelayed(inlineCollectTimeout, INLINE_COLLECT_TIMEOUT_MS)
        val executor = ContextCompat.getMainExecutor(this)
        suggestions.forEachIndexed { index, suggestion ->
            val accepted = runCatching {
                suggestion.inflate(
                    this,
                    Size(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    executor,
                ) { view ->
                    if (generation != inlineGeneration) return@inflate
                    slots[index] = view
                    inlineInflightReceived++
                    if (inlineInflightReceived >= slots.size) collectInlineChips()
                }
            }.isSuccess
            if (!accepted) {
                inlineInflightReceived++
                if (inlineInflightReceived >= slots.size) collectInlineChips()
            }
        }
    }

    /** 把收齐的气泡交给候选栏，刷新一次候选。 */
    private fun collectInlineChips() {
        val slots = inlineInflight ?: return
        inlineInflight = null
        inlineInflightReceived = 0
        inlineHandler.removeCallbacks(inlineCollectTimeout)
        val views = slots.filterNotNull()
        if (views.isEmpty()) {
            // 一条都没拿到：别让上一个输入框的气泡继续留着
            clearInlineChips()
            return
        }
        inlineChips = views
        ZgTrace.on("inline") { "自动填充气泡 ${views.size} 个" }
        if (::candidateBar.isInitialized) updateCandidates()
    }

    /** 丢掉手里的内联气泡并刷新候选栏（系统给了空结果时用）。 */
    private fun clearInlineChips() {
        val hadChips = inlineChips.isNotEmpty()
        discardInlineChips()
        if (hadChips && ::candidateBar.isInitialized) updateCandidates()
    }

    /** 直接丢掉内联气泡，不碰候选栏（换输入框、收键盘、进实体键盘时用）。 */
    private fun discardInlineChips() {
        // 抬代次连带作废还在 inflate 的那一批
        inlineGeneration++
        inlineHandler.removeCallbacks(inlineCollectTimeout)
        inlineInflight = null
        inlineInflightReceived = 0
        if (inlineChips.isEmpty()) return
        inlineChips = emptyList()
        if (::candidateBar.isInitialized) candidateBar.releaseInline()
    }

    /** 用户点了气泡右端的叉：丢掉这一批并记住别再摆，等系统下次协商再放行。 */
    private fun dismissInlineChips() {
        inlineDismissed = true
        discardInlineChips()
        if (::candidateBar.isInitialized) updateCandidates()
    }

    /** 内联气泡能不能占候选栏那一行：组字、剪贴板建议、面板、浮层与整页都优先。 */
    private fun inlineRowActive(composingActive: Boolean): Boolean =
        !composingActive &&
            !inlineDismissed &&
            inlineChips.isNotEmpty() &&
            pasteSuggestion == null &&
            !hardwareBar &&
            page == Page.LETTERS &&
            tuneOverlay == null &&
            !(::panelHost.isInitialized && panelHost.isPanelVisible) &&
            !(::languagePicker.isInitialized && languagePicker.visibility == View.VISIBLE)

    /** 输入框标识：应用 + 字段 id + 输入类型，用来判断气泡是不是该跟着换。 */
    private fun inlineFieldKeyOf(info: EditorInfo?): String {
        if (info == null) return ""
        return "${info.packageName}/${info.fieldId}/${info.inputType}"
    }

    /** 按当前密度换算 dp。 */
    private fun dp(value: Float): Int = (value * resources.displayMetrics.density).toInt()

    /** 密码、隐私输入框：不学习造词、不记统计，也不把剪贴板内容摆到键盘上。 */
    private fun isPrivateInputType(inputType: Int): Boolean {
        val variation = inputType and EditorInfo.TYPE_MASK_VARIATION
        return when (inputType and EditorInfo.TYPE_MASK_CLASS) {
            EditorInfo.TYPE_CLASS_TEXT ->
                variation == EditorInfo.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == EditorInfo.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == EditorInfo.TYPE_TEXT_VARIATION_WEB_PASSWORD

            EditorInfo.TYPE_CLASS_NUMBER -> variation == EditorInfo.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    override fun onWindowShown() {
        super.onWindowShown()
        inputViewShown = true
        grammarIdleTrimJob?.cancel()
        grammarIdleTrimJob = null
        syncGrammarModel()
        if (!::keyboardView.isInitialized) return
        applyTransparentWindowBackground()
        // 设置页里恢复过的屏蔽词在这里读回来，这一趟重排就用新名单
        val previousBlocked = blockedWords
        blockedWords = ZgSettings.blockedWords(this)
        if (currentInputConnection != null) {
            PendingScreenTranslateInsert.consume(this)?.let { pending ->
                insertText(pending, learn = false, statsSource = CommitSource.CLIPBOARD_PASTE)
                toast("已填入识屏译文")
            }
        }
        if (refreshHardwareMode()) rebuildLayout("实体键盘", immediate = false)
        if (settingsChanged) {
            settingsChanged = false
            val modeChanged = applyModeFromSettings()
            if (modeChanged) {
                composition.clearAll()
                candidates = emptyList()
                // 方案变了，整页视图与大写状态一起复位
                if (page != Page.LETTERS) hidePage()
                shiftState = ShiftState.OFF
            }
            rebuildLayout("窗口显示时设置变化", immediate = false)
        } else if (skinCache == null || isDarkTheme() != appliedDarkTheme ||
            ZgSettings.appearanceScope(this) != skinScope
        ) {
            applyAppearance()
        } else if (blockedWords != previousBlocked && !composition.isEmpty) {
            updateCandidates()
        }
        if (voiceMode) warmupSpeechEngine()
        else if (ZgSettings.voiceSpaceLongPress(this) &&
            preferredSpeechMode() != SpeechEngineMode.ONLINE_API &&
            isSpeechEngineReady() &&
            VoicePermissionActivity.hasPermission(this)
        ) {
            SpeechEngineClient.prebind(this)
        }
        // 设置页里可能改过开关或忽略过某版，弹出键盘先按缓存把红点对一次
        refreshUpdateNotice()
        // 开启更新提示后，每次弹出键盘都在后台快速检查一遍
        UpdateNotice.checkOnKeyboardShown(this) {
            scope.launch { refreshUpdateNotice() }
        }
        // 短语面板开着时去设置页改了内容，回来按新的列表重画
        if (::panelHost.isInitialized && panelHost.currentKey == PANEL_PHRASE) rebuildThemedContent()
        // 用户词库推到空闲时再同步，不占开键盘这一下；
        // 全量 leveldb 权重保鲜移到 onFinishInputView 收键盘后执行，绝不在开键盘准备打第一字时抢盘抢锁
        scheduleUserDictSync()
        // 设置里改过手动词或学习词时，置顶索引跟着刷新
        loadUserPriorityEntries()
        // 上次没建起来就在这里再试一次；会话若意外失活则切回方案重建会话
        startRimeEngine()
        if (rimeEngine != null && (!rimeModeReady || rimeEngine?.isSessionAlive == false)) {
            applyEngineMode()
        }
        prefetchRimeSchema()
    }

    /** 更新提示红点变化时重排键盘；组字或面板开着就等下一次排布。 */
    private fun refreshUpdateNotice() {
        if (!::keyboardView.isInitialized) return
        if (UpdateNotice.shouldShow(this) == updateNoticeDot) return
        val idle = composing.isEmpty() && page == Page.LETTERS &&
            !(::panelHost.isInitialized && panelHost.isPanelVisible)
        if (idle) rebuildLayout("更新提示", immediate = false)
    }

    /** 空闲时同步用户词库：组字为空、没有面板且停手一段时间后执行。 */
    private fun scheduleUserDictSync() {
        if (userDictJob?.isActive == true) return
        userDictJob = scope.launch {
            while (true) {
                while (composing.isNotEmpty() || handwritingWriting || handwritingHasInk ||
                    page != Page.LETTERS || (::panelHost.isInitialized && panelHost.isPanelVisible)
                ) {
                    delay(USER_DICT_IDLE_MS)
                }
                delay(USER_DICT_IDLE_MS)
                if (composing.isEmpty() && !handwritingWriting && !handwritingHasInk &&
                    page == Page.LETTERS && !(::panelHost.isInitialized && panelHost.isPanelVisible)
                ) {
                    break
                }
            }
            syncUserDictionary()
        }
    }

    /**
     * 隔一段时间把用户词的权重按次数重新算一遍补进 rime。
     *
     * rime 里用户词的权重是「衰减后的提交密度」，上屏次数一多就整体沉下去，
     * 久不打字时补一次，常用词才不会越用越靠后。
     */
    private fun refreshUserWordsIfStale() {
        if (inputViewShown) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastUserWordsSyncAt < USER_WORDS_REFRESH_MS) return
        if (!composition.isEmpty || now - lastKeyAt < USER_DICT_QUIET_MS) return
        if (refreshUserWordsJob?.isActive == true) return
        refreshUserWordsJob = scope.launch {
            // 切换输入框时会立刻再次触发 onStartInputView，稍等片刻确认键盘真的收起后再扫 leveldb
            delay(300L)
            if (inputViewShown || !composition.isEmpty) return@launch
            withContext(Dispatchers.IO) {
                if (inputViewShown || userDictSyncBusy()) return@withContext
                val engine = rimeEngine ?: return@withContext
                val systemLexicon = engine.ensureSentenceLexicon()
                val (promotableEntries, scriptEntries) = userDictWriteMutex.withLock {
                    val autoKeys = userDictRepository.autoLearnedOnlyKeys()
                    val allOwn = userDictRepository.ownEntries()
                    val now = SystemClock.elapsedRealtime()
                    val promotable = allOwn.filter { shouldPromoteWithAutoKeys(it, autoKeys, now) }
                    promotable.mapNotNull { RimePhraseTable.entry(it.word, it.pinyin, it.count) } to
                        compositionEntries(allOwn) { isInSystemDict(it, systemLexicon) }
                }
                runCatching {
                    engine.syncUserWords(
                        entries = promotableEntries,
                        refresh = true,
                        shouldYield = { inputViewShown || !composition.isEmpty || userDictSyncBusy() },
                        scriptEntries = scriptEntries,
                    )
                }
                    .onSuccess { written ->
                        if (written >= 0) lastUserWordsSyncAt = SystemClock.elapsedRealtime()
                    }
                    .onFailure { Log.w(TAG, "refresh user words failed", it) }
            }
        }
    }

    /** 要写进 rime 用户词典的那一份。 */
    private fun rimeUserEntries(): List<UserWordEntry> = userDictRepository.ownEntries()

    private fun isInSystemDict(word: String, lexicon: SentenceLexicon?): Boolean =
        lexicon?.words?.contains(word) ?: PinyinLexicon.hasWord(word)

    /** 批量同步和收键盘刷新必须使用同一门槛。导入词与学习词重名时以手动表为准，并排除系统词典已有词与自动学习单字。 */
    private fun compositionEntries(
        own: List<UserWordEntry>,
        inSystemDict: (String) -> Boolean = { false },
    ): List<RimePhraseTable.Entry> {
        val manual = userDictRepository.baseEntries().mapTo(HashSet()) { it.word to it.pinyin }
        return own.mapNotNull { entry ->
            val isManual = (entry.word to entry.pinyin) in manual
            if (!UserPriorityOrder.canComposeInScriptDict(
                    entry,
                    manual = isManual,
                    inSystemDict = inSystemDict(entry.word),
                )
            ) return@mapNotNull null
            RimePhraseTable.entry(entry.word, entry.pinyin, entry.count)
        }
    }

    /** 词库文件变了：作废旧快照，等空闲重新同步。 */
    private fun noteUserDictChanged() {        userDictSyncStamp.incrementAndGet()
        userDictEpoch++
        userDictDeferAttempts.set(0)
        userDictDirty = true
        if (userDictJob?.isActive == true) deferUserDictSync() else scheduleUserDictSync()
    }

    /** 这轮同步不做了，等下一次空闲再试；只有失败重试受次数上限约束。 */
    private fun deferUserDictSync(failure: Boolean = false) {
        userDictDirty = true
        if (failure && userDictDeferAttempts.incrementAndGet() > 5) {
            userDictDeferAttempts.set(0)
            Log.w(TAG, "sync user dictionary keeps failing; wait for next trigger")
            return
        }
        scope.launch {
            delay(USER_DICT_IDLE_MS)
            scheduleUserDictSync()
        }
    }

    /** 用户词库的一次快照：词表、手动词与学习词、静态层指纹与置顶词条。 */
    private class UserDictSnapshot(
        val words: MutableSet<String>,
        val ownEntries: List<RimePhraseTable.Entry>,
        val scriptEntries: List<RimePhraseTable.Entry>,
        val sentenceKeys: CompactWordSet,
        val sentenceWords: CompactWordSet,
        val autoKeys: Set<String>,
        val manualKeys: Set<String>,
        val lastUsedSec: Map<String, Long>,
        val ownStamp: String,
        val staticVersion: String,
        val entries: List<UserWordEntry>,
        val learnedGeneration: Long,
        val epoch: Int,
    )

    private fun userDictSyncBusy(): Boolean =
        composing.isNotEmpty() || rimeSchemaJob?.isActive == true ||
            handwritingWriting || handwritingHasInk ||
            SystemClock.elapsedRealtime() - lastKeyAt < USER_DICT_QUIET_MS

    /** 把用户词库同步给 rime：手动词走用户词典，词库走静态短语表。 */
    private fun syncUserDictionary() {
        val version = userDictRepository.version()
        if (version == appliedUserDictVersion && !userDictDirty) return
        // 引擎还没建好，等它建好后再同步，别留下已同步的假象
        if (rimeEngine == null) {
            userDictDirty = true
            return
        }
        userDictDirty = false
        val stamp = userDictSyncStamp.incrementAndGet()
        userDictJob = scope.launch {
            // 词库里可能有 16 万条下载词，导出与合并都放到 IO 线程
            val snapshot = withContext(Dispatchers.IO) {
                runCatching {
                    userDictWriteMutex.withLock {
                        val entries = userDictRepository.userEntries()
                        val autoKeys = userDictRepository.autoLearnedOnlyKeys()
                        val manualKeys = userDictRepository.manualKeys()
                        val lastUsedSec = userDictRepository.readLastUsedSec()
                        val allOwn = rimeUserEntries()
                        val now = SystemClock.elapsedRealtime()
                        val promotableOwn = allOwn.filter { shouldPromoteWithAutoKeys(it, autoKeys, now) }
                        val collectedWords = ArrayList<String>(entries.size + 64)
                        for (entry in entries) collectedWords.add(entry.word)
                        userDictRepository.addStaticWordsTo(collectedWords)
                        val words = CompactWordSet.fromMutableList(collectedWords)
                        val systemLexicon = rimeEngine?.ensureSentenceLexicon()
                        val script = compositionEntries(allOwn) { isInSystemDict(it, systemLexicon) }
                        val sentenceKeys = ArrayList<String>()
                        val sentenceWords = ArrayList<String>()
                        for (entry in script) {
                            if (entry.word.length < 2) continue
                            sentenceWords.add(entry.word)
                        }
                        for (entry in allOwn) {
                            if (entry.word.length < 2 || entry.count < UserPriorityOrder.SYSTEM_WORD_PROMOTE_COUNT) continue
                            val phr = RimePhraseTable.entry(entry.word, entry.pinyin, entry.count) ?: continue
                            sentenceKeys.add(phr.word + "\t" + phr.syllables.joinToString(" "))
                        }
                        UserDictSnapshot(
                            words = words,
                            ownEntries = promotableOwn
                                .mapNotNull { RimePhraseTable.entry(it.word, it.pinyin, it.count) },
                            scriptEntries = script,
                            sentenceKeys = CompactWordSet.fromMutableList(sentenceKeys),
                            sentenceWords = CompactWordSet.fromMutableList(sentenceWords),
                            autoKeys = autoKeys,
                            manualKeys = manualKeys,
                            lastUsedSec = lastUsedSec,
                            ownStamp = userDictRepository.ownStamp(),
                            staticVersion = userDictRepository.staticVersion(),
                            entries = entries,
                            learnedGeneration = learnedGeneration.get(),
                            epoch = userDictEpoch,
                        )
                    }
                }
            }.getOrElse {
                Log.w(TAG, "read user dictionary snapshot failed", it)
                deferUserDictSync(failure = true)
                return@launch
            }
            // 已经有更新的同步在跑，旧快照直接丢弃
            if (stamp != userDictSyncStamp.get()) return@launch
            // 快照期间删过词：旧词表不能覆盖刚删掉的结果
            if (snapshot.epoch != userDictEpoch) {
                deferUserDictSync()
                return@launch
            }
            // 刚打完字或正在手写时别重建会话，下一次空闲再说
            if (handwritingWriting || handwritingHasInk ||
                SystemClock.elapsedRealtime() - lastKeyAt < USER_DICT_QUIET_MS
            ) {
                deferUserDictSync()
                return@launch
            }
            if (stamp != userDictSyncStamp.get()) return@launch
            // 新集合在 IO 建好，主线程只换引用；pending 的学习词由 applyUserPriorityEntries 补回
            userWordSet = snapshot.words
            autoLearnedOnlyKeys = snapshot.autoKeys
            manualUserKeys = snapshot.manualKeys
            for ((w, ts) in snapshot.lastUsedSec) {
                lastUsedSecMap.merge(w, ts) { a, b -> maxOf(a, b) }
            }
            sentenceUserKeys = snapshot.sentenceKeys
            sentenceUserWords = snapshot.sentenceWords
            applyUserPriorityEntries(snapshot.entries, snapshot.learnedGeneration)
            withContext(Dispatchers.IO) {
                val engine = rimeEngine
                if (engine == null) {
                    userDictDirty = true
                    return@withContext
                }
                if (userDictSyncBusy()) {
                    deferUserDictSync()
                    return@withContext
                }
                val started = SystemClock.elapsedRealtime()
                // 整码置顶和句内组词分别同步，旧版低频片段通过水位差量移除。
                val pushed = runCatching {
                    engine.syncUserWords(
                        entries = snapshot.ownEntries,
                        shouldYield = { userDictSyncBusy() },
                        scriptEntries = snapshot.scriptEntries,
                    )
                }
                    .getOrElse {
                        Log.w(TAG, "sync user words failed", it)
                        -1
                    }
                if (pushed == RimeEngine.USER_WORDS_YIELDED) {
                    deferUserDictSync()
                    return@withContext
                }
                if (pushed >= 0) lastUserWordsSyncAt = SystemClock.elapsedRealtime()
                // syncUserWords 期间如果用户又开始打字或切布局，延后重载会话，别抢引擎锁
                if (userDictSyncBusy()) {
                    deferUserDictSync()
                    return@withContext
                }
                // 用户词典打不开（-1）时退回整份文本进静态表，行为与升级前一致；
                // -2 表示这个方案本来就没有用户词典（日语），静态表照旧只放词库，不算降级
                val fallback = pushed == -1
                val tableStamp = if (fallback) {
                    "full:${snapshot.ownStamp}${snapshot.staticVersion}"
                } else {
                    snapshot.staticVersion
                }
                runCatching {
                    engine.setCustomPhrasesStreaming(tableStamp) { emit ->
                        if (fallback) userDictRepository.forEachFullEntry(emit)
                        else userDictRepository.forEachStaticEntry(emit)
                    }
                }
                    .onSuccess { changed ->
                        if (snapshot.epoch != userDictEpoch || stamp != userDictSyncStamp.get()) {
                            // 快照期间删过词或已有更新同步：不记版本，等下一次空闲用新词库重来
                            deferUserDictSync()
                        } else {
                            userDictDeferAttempts.set(0)
                            appliedUserDictVersion = version
                            // 用户词典与静态表都推过了，删过的词不再需要单独挡
                            deletedUserWords.clear()
                            ZgTrace.on("userdict") {
                                "同步用户词库 pushed=$pushed changed=$changed fallback=$fallback " +
                                    "${SystemClock.elapsedRealtime() - started}ms 词=${userWordSet.size}"
                            }
                            // 表换了会重建会话，只做无锁页缓存预读，不调 warmUp() 建探针会话抢主锁
                            if (changed) prefetchRimeSchema(force = true)
                        }
                    }
                    .onFailure {
                        appliedUserDictVersion = null
                        Log.w(TAG, "sync user dictionary failed", it)
                        deferUserDictSync(failure = true)
                    }
            }
            if ((!rimeModeReady || rimeEngine?.isSessionAlive == false) && rimeSchemaJob?.isActive != true) {
                applyEngineMode()
            }
        }
    }

    /** 读一次用户词库（含导入的那几份），建候选置顶索引。 */
    private fun loadUserPriorityEntries() {
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                userDictWriteMutex.withLock {
                    arrayOf(
                        userDictRepository.userEntries(),
                        userDictRepository.autoLearnedOnlyKeys(),
                        userDictRepository.manualKeys(),
                        userDictRepository.readLastUsedSec(),
                        learnedGeneration.get(),
                    )
                }
            }
            @Suppress("UNCHECKED_CAST")
            val entries = loaded[0] as List<UserWordEntry>
            @Suppress("UNCHECKED_CAST")
            autoLearnedOnlyKeys = loaded[1] as Set<String>
            @Suppress("UNCHECKED_CAST")
            manualUserKeys = loaded[2] as Set<String>
            @Suppress("UNCHECKED_CAST")
            for ((w, ts) in loaded[3] as Map<String, Long>) {
                lastUsedSecMap.merge(w, ts) { a, b -> maxOf(a, b) }
            }
            applyUserPriorityEntries(entries, loaded[4] as Long)
        }
    }

    /**
     * 换一批用户词，保留快照读取之后才落盘的学习词，避免旧快照把它们冲掉。
     *
     * 索引带导入词库后有几万条：合并在 IO 线程做，建索引交给 [schedulePriorityIndex]。
     * 合并期间删过词、学过词或者又派发了新的一批，这批结果就作废重来。
     */
    private suspend fun applyUserPriorityEntries(
        entries: List<UserWordEntry>,
        generation: Long,
    ) {
        val stamp = ++priorityApplyStamp
        val epoch = userDictEpoch
        val learned = learnedGeneration.get()
        val previous = userPriorityEntries
        val extra = sessionLearnedMap.values.filter {
            it.word in pendingLearned || (learnedGenerationOf[it.word] ?: Long.MIN_VALUE) > generation
        }
        // 同一个缓存实例说明用户词库没动，别拿几万条做逐条比较
        if (extra.isEmpty() && entries === prioritySource) return
        val (merged, unchanged) = withContext(Dispatchers.IO) {
            if (extra.isEmpty()) {
                entries to (entries === previous || entries == previous)
            } else {
                val combined = ArrayList<UserWordEntry>(entries.size + extra.size)
                combined.addAll(entries)
                combined.addAll(extra)
                UserWords.merge(combined) to false
            }
        }
        if (stamp != priorityApplyStamp) return
        if (epoch != userDictEpoch || learned != learnedGeneration.get()) {
            deferUserDictSync()
            return
        }
        prioritySource = entries
        userWordSet.addAll(extra.map { it.word })
        // 已被这次快照吸收进 entries 的会话学习词可以退场
        sessionLearnedMap.entries.removeAll { (_, item) ->
            item.word !in pendingLearned && (learnedGenerationOf[item.word] ?: Long.MIN_VALUE) <= generation
        }
        if (unchanged) return
        userPriorityEntries = merged
        schedulePriorityIndex()
        // 正组着字时按新索引重排一次候选
        if (composing.isNotEmpty()) updateCandidates()
    }

    /** 输入法窗口自身不画底色，键盘背景由 surface 自己负责铺满。 */
    private fun applyTransparentWindowBackground() {
        window?.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window?.window?.decorView?.setBackgroundColor(Color.TRANSPARENT)
        extendWindowIntoCutout()
    }

    /**
     * 直板机横屏时刘海 / 挖孔在左或右侧，输入法窗口默认避开它、整窗被推离屏幕边缘，
     * 空出来的那一条露出应用底色（键盘一侧像缺了一块）。让窗口铺进刘海区，背景铺到屏幕边；
     * 键位自己用 [cutoutSideInsets] 避开刘海。
     */
    private fun extendWindowIntoCutout() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val win = window?.window ?: return
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val attrs = win.attributes
        if (attrs.layoutInDisplayCutoutMode == mode) return
        attrs.layoutInDisplayCutoutMode = mode
        win.attributes = attrs
    }

    /** 刘海的左右宽度变了（旋转、窗口晚一拍才拿到 inset）就按新宽度重排键位。 */
    private fun applyCutoutInset(insets: WindowInsets) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val cutout = insets.displayCutout
        val sides = (cutout?.safeInsetLeft ?: 0) to (cutout?.safeInsetRight ?: 0)
        if (sides == lastCutoutSides) return
        lastCutoutSides = sides
        if (!::keyboardView.isInitialized) return
        rebuildLayout("刘海区宽度", immediate = false)
    }

    /** 刘海在窗口左右两侧占的宽度（左, 右），没有刘海或读不到都是 0。 */
    private fun cutoutSideInsets(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return 0 to 0
        val cutout = window?.window?.decorView?.rootWindowInsets?.displayCutout ?: return 0 to 0
        return cutout.safeInsetLeft.coerceAtLeast(0) to cutout.safeInsetRight.coerceAtLeast(0)
    }

    /** 记下系统报的导航栏高度，变了就按新高度重排一次。 */
    private fun applyNavigationInset(reportedPx: Int) {
        if (reportedPx < 0 || reportedPx == reportedNavInsetPx) return
        val before = navBarHeight
        reportedNavInsetPx = reportedPx
        if (navBarHeight == before || !::keyboardView.isInitialized) return
        rebuildLayout("导航栏高度", immediate = false)
    }

    /** 记一条窗口 inset，排查导航栏高度用。 */
    private fun traceInsets(insets: WindowInsets) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        ZgTrace.on("insets") {
            fun bottom(type: Int) = insets.getInsets(type).bottom
            "nav=${bottom(WindowInsets.Type.navigationBars())} " +
                "tap=${bottom(WindowInsets.Type.tappableElement())} " +
                "gesture=${bottom(WindowInsets.Type.mandatorySystemGestures())} " +
                "system=${bottom(WindowInsets.Type.systemBars())} " +
                "reserved=$navBarHeight window=${root.height}"
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        settingsChanged = true
        super.onConfigurationChanged(newConfig)
        cachedClipboardPanel = null
        dismissLanguagePicker(animated = false)
        // 整页视图的高度锁在旧形态上，形态变了先收起
        if (page != Page.LETTERS) hidePage()
        invalidateThemeCache()
        // 导航栏高度跟着屏幕方向与显示设置走，重新问一次窗口 inset
        reportedNavInsetPx = if (::root.isInitialized) {
            root.requestApplyInsets()
            NavigationBarInsets.reported(window?.window?.decorView)
        } else {
            -1
        }
        // 插拔实体键盘时撤掉临时换出来的屏幕键盘，再按新状态决定显示哪种
        val attached = hardwareKeyboardAttached()
        if (attached != lastHardwareAttached) {
            lastHardwareAttached = attached
            softKeyboardRequested = false
        }
        refreshHardwareMode(commitComposition = true)
        // 形态变了，键盘位置/大小/分体按新形态的记忆重新排
        applyAppearance()
        // 上次窗口布局回调记的是旧形态下的宽度，清掉免得新窗口尺寸被当成「没变化」
        lastWindowLayoutState = null
        rebuildLayout("形态变化", immediate = false)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        languageDownloadJob?.cancel()
        pendingSpace = null
        cachedClipboardPanel = null
        inputViewShown = false
        lastKeyAt = 0L
        JankWatch.stop()
        ZgTrace.on("finish") { "收键盘 finishing=$finishingInput 丢弃组字=$composing 已选='${composition.pickedText}' 候选=${candidates.size}" }
        hardwareShowPending = false
        stopHardwareCursorUpdates()
        composition.clearAll()
        candidates = emptyList()
        predictions = emptyList()
        predictionsSuppressed = false
        pasteSuggestion = null
        pendingCloudPaste = null
        pendingSensitivePaste = null
        clearRollbackState()
        lastAutoEnglishSpace = false
        lastEnglishSpaceAtMs = 0L
        beforeCursorSmartPreview = null
        // 收键盘就把退格重出候选的上下文一起放下，下次开键盘从新输入算起
        recallSteps = emptyList()
        noCorrectionCode = null
        recallPicking = false
        recallDemoteWord = null
        backspaceDemote.reset()
        // 收键盘就把这一轮笔迹与手写候选丢掉
        resetHandwriting()
        cancelVoiceSession()
        clearSentenceGuess()
        // 密码管理器的气泡是远端 surface，窗口收起后不能留在屏幕上
        discardInlineChips()
        clearPredictionContext()
        // 收键盘前把整页视图复位，否则下次弹键盘键面还是隐藏的
        if (page != Page.LETTERS || pageOverlayOpen) hidePage()
        if (::deleteDialog.isInitialized) deleteDialog.dismiss()
        if (::translateOptionOverlay.isInitialized) translateOptionOverlay.dismiss()
        if (translateBarOpen) closeTranslateBar(commitWritten = true, rebuild = false)
        if (clipboardSearchOpen) closeClipboardSearch(rebuild = false)
        // 上一轮的组字与预测段都清掉，下次开键盘不会拿到旧候选
        resetRimeIfReady()
        dropTuningOverlay()
        dismissLanguagePicker(animated = false)
        flushStats()
        refreshTouchProfileAsync()
        flushEnglishPairs()
        flushChinesePairs()
        flushAppWords()
        flushPersonalIntel()
        flushPredictionFeedback()
        flushShapeLearned()
        flushStrokeHistory()
        lastStrokeLearn = null
        // 收键盘是空闲点，把攒下的用户词库一次推给 rime，并按需做一次 leveldb 权重保鲜
        syncUserDictionary()
        refreshUserWordsIfStale()
        // 这一轮输入结束，停掉剪贴板实时监听并投递给进程级同步器
        clipboardRepository.stopLiveSync()
        SyncLaunch.onImeClosed(this)
        scheduleGrammarIdleTrim()
        if (::panelHost.isInitialized) panelHost.hide(animated = false)
        super.onFinishInputView(finishingInput)
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // 系统通知内存收紧或退到后台时，立即释放大型 .gram 的进程页表映射（不阻塞主线程）：
        // 键盘仍在前景打字时只清页表保页缓存，避免 MADV_PAGEOUT 把热页踢回闪存导致首字数秒卡顿；
        // 键盘已收起且内存吃紧或进入后台（RUNNING_LOW/CRITICAL、BACKGROUND 以上）才提示页缓存回收
        val shouldTrim = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE
        if (!shouldTrim) return
        recentLayouts.clear()
        cachedClipboardPanel = null
        val evictCache = !inputViewShown && (
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
            )
        val engine = rimeEngine ?: return
        statsScope.launch {
            if (!inputViewShown) engine.releaseIdleProbe()
            val trimmedKb = engine.trimGrammarMemory(evictCache = evictCache, minRssMb = 0)
            if (trimmedKb > 0L) {
                ZgTrace.on("grammar") { "onTrimMemory(level=$level shown=$inputViewShown evict=$evictCache) 释放 ${trimmedKb / 1024}MB" }
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        recentLayouts.clear()
        cachedClipboardPanel = null
        val engine = rimeEngine ?: return
        statsScope.launch {
            if (!inputViewShown) engine.releaseIdleProbe()
            engine.trimGrammarMemory(evictCache = !inputViewShown, minRssMb = 0)
        }
    }

    /** 短时间切换输入框保留热缓存，长时间收起后释放探针会话和大型语法模型的驻留页。 */
    private fun scheduleGrammarIdleTrim() {
        grammarIdleTrimJob?.cancel()
        val engine = rimeEngine ?: return
        grammarIdleTrimJob = statsScope.launch {
            delay(GRAMMAR_IDLE_TRIM_DELAY_MS)
            if (inputViewShown || serviceDestroyed) return@launch
            if (engine !== rimeEngine) return@launch
            engine.releaseIdleProbe()
            val trimmedKb = engine.trimGrammarMemory(evictCache = false, minRssMb = 0)
            if (trimmedKb > 0L) {
                ZgTrace.on("grammar") { "收键盘空闲裁剪 .gram 映射 ${trimmedKb / 1024}MB" }
            }
        }
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    /** 接着实体键盘时也要显示输入视图，里面只有候选栏。 */
    override fun onEvaluateInputViewShown(): Boolean {
        val shown = super.onEvaluateInputViewShown()
        return shown || hardwareBarAllowed()
    }

    /** 接着实体键盘时应用隐式请求弹输入法也要放行，否则候选栏出不来；键盘已显示时再被点击输入框触发则收起当前菜单/面板。 */
    override fun onShowInputRequested(flags: Int, configChange: Boolean): Boolean {
        val result = if (hardwareBarAllowed()) true else super.onShowInputRequested(flags, configChange)
        @Suppress("DEPRECATION")
        val explicit = (flags and InputMethod.SHOW_EXPLICIT) != 0
        val sinceOpen = if (lastOverlayOpenedAt > 0L) SystemClock.uptimeMillis() - lastOverlayOpenedAt else -1L
        if (HostInputDismissPolicy.shouldDismissOnShowInputRequested(
                accepted = result,
                configChange = configChange,
                inputViewShown = inputViewShown && isInputViewShown,
                explicit = explicit,
                sinceOverlayOpenedMs = sinceOpen,
            )
        ) {
            onHostInputClicked()
        }
        return result
    }

    /** 应用内容一直延伸到胶囊预留区下方；悬浮键盘不占应用底部空间，只把触摸区收进键盘。 */
    override fun onComputeInsets(outInsets: InputMethodService.Insets) {
        super.onComputeInsets(outInsets)
        if (!::root.isInitialized) return
        // 实体键盘候选栏就是整个输入视图，系统默认值正好让出它那一条
        if (hardwareBar) {
            if (hardwareBarFloating) applyFloatingHardwareInsets(outInsets)
            return
        }
        if (isFloatingMode()) {
            // 悬浮键盘不占应用空间：内容区与可见区都报到窗口底部，应用既不缩小也不被往上平移
            val full = maxOf(root.height, floatingWindowHeightPx(resources.displayMetrics))
            outInsets.contentTopInsets = full
            outInsets.visibleTopInsets = full
            // 只有键盘本体收触摸，键盘之外交给应用；翻译选项菜单打开时收整窗触摸以便点击外部关闭
            if (::translateOptionOverlay.isInitialized && translateOptionOverlay.visibility == View.VISIBLE &&
                root.width > 0 && root.height > 0
            ) {
                root.getLocationInWindow(insetLocation)
                outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION
                outInsets.touchableRegion.set(
                    insetLocation[0],
                    insetLocation[1],
                    insetLocation[0] + root.width,
                    insetLocation[1] + root.height,
                )
                return
            }
            outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION
            val touch = floatingTouchRect
            if (touch != null) {
                outInsets.touchableRegion.set(windowTouchRegion(touch))
            } else {
                outInsets.touchableRegion.setEmpty()
            }
            return
        }
        // 胶囊预留区常驻，应用内容一直延伸到胶囊下面，组字与否都不改变应用底部边界。
        val stripPx = (PREEDIT_PILL_DP * resources.displayMetrics.density).toInt()
        outInsets.contentTopInsets = outInsets.visibleTopInsets + stripPx
        // 预留区里只让胶囊收触摸，这一条其余位置还给应用（应用内容就铺在这条带子里）。
        val width = root.width
        val height = root.height
        if (width <= 0 || height <= 0) return
        root.getLocationInWindow(insetLocation)
        val left = insetLocation[0]
        val top = insetLocation[1]
        outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION
        outInsets.touchableRegion.set(left, top + stripPx, left + width, top + height)
        if (::preeditView.isInitialized && preeditView.visibility == View.VISIBLE && preeditView.width > 0) {
            insetPill.set(
                left + preeditView.left,
                top + preeditView.top,
                left + preeditView.right,
                top + preeditView.bottom,
            )
            outInsets.touchableRegion.union(insetPill)
        }
        if (::guessBubbleView.isInitialized && guessBubbleView.visibility == View.VISIBLE && guessBubbleView.width > 0) {
            insetPill.set(
                left + guessBubbleView.left,
                top + guessBubbleView.top,
                left + guessBubbleView.right,
                top + guessBubbleView.bottom,
            )
            outInsets.touchableRegion.union(insetPill)
        }
    }

    /** 触摸区按输入视图坐标上报，系统会自己换算成窗口位置。 */
    private fun windowTouchRegion(rect: RectF): Rect = Rect(
        rect.left.toInt(),
        rect.top.toInt(),
        rect.right.toInt(),
        rect.bottom.toInt(),
    )

    /** 悬浮键盘是否处于开启状态。 */
    private fun isFloatingMode(): Boolean = ZgSettings.floatingKeyboardEnabled(this)

    /** 单手模式是否处于生效状态（悬浮键盘开启时由悬浮态接管，不叠用单手收窄）。 */
    private fun isOneHandedMode(): Boolean = !isFloatingMode() && ZgSettings.oneHandedEnabled(this)

    /** 外观相关的设置一改就立刻重上面板颜色，其余设置等键盘下次显示再读。 */
    private val appearanceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        settingsChanged = true
        if (key == null) {
            invalidateThemeCache()
            applyAppearance()
            if (::keyboardView.isInitialized) rebuildLayout()
            return@OnSharedPreferenceChangeListener
        }
        if (key in APPEARANCE_KEYS) {
            invalidateThemeCache()
            applyAppearance()
        }
        // 按键间距改的是键位，要重排一次
        if (key.startsWith(ZgSettingsKeys.KEY_GAP_DP) && ::keyboardView.isInitialized) {
            rebuildLayout()
        }
        // 编辑区的顺序与宽度同样改的是键位
        if (key.startsWith(ZgSettingsKeys.EDIT_ROW_PREFIX) && ::keyboardView.isInitialized) {
            rebuildLayout()
        }
    }

    override fun onDestroy() {
        RimeLearnedReset.detach(this)
        UserDictSync.installObserver(null)
        ZgSettings.removeChangeListener(this, appearanceListener)
        ZgSettings.removeChangeListener(this, fuzzyPrefListener)
        layoutJob?.cancel()
        translateDownloadJob?.cancel()
        if (translateBarOpen) liveTranslate.close(commitWritten = false)
        if (clipboardSearchOpen) closeClipboardSearch(rebuild = false)
        clipboardRepository.stopLiveSync()
        clipboardRepository.stop()
        feedback.release()
        sentenceGuessJob?.cancel()
        SentenceGuessEngine.release()
        SpeechEngineClient.release()
        // 先停掉排队的延迟落盘，等正在写的退出后再同步补一遍
        runBlocking { pairFlushJob?.cancelAndJoin() }
        flushStats(blocking = true)
        flushEnglishPairs(blocking = true)
        flushChinesePairs(blocking = true)
        flushAppWords(blocking = true)
        flushPersonalIntel(blocking = true)
        // 联想反馈、字形置顶表与笔画个人词频在停掉统计作用域之前同步补写一次
        flushPredictionFeedback(blocking = true)
        flushShapeLearned(blocking = true)
        flushStrokeHistory(blocking = true)
        // 引擎留在 RimeBoot 的进程级缓存里，下一个服务实例直接复用；进程退出时系统回收
        rimeEngineJob?.cancel()
        grammarReloadJob?.cancel()
        grammarIdleTrimJob?.cancel()
        // 锁里只换引用，缓存回收在锁外
        serviceDestroyed = true
        cancelRimeSchemaSwitch()
        val engine = rimeEngine
        rimeEngine = null
        engine?.reset()
        engine?.trimGrammarMemory(evictCache = false, minRssMb = 0)
        // 手写推理进程解绑并释放模型
        runCatching { HandwritingEngine.release() }
        statsScope.cancel()
        scope.cancel()
        // 还挂在主线程上的内联气泡超时回调跟着销毁一起撤掉
        inlineHandler.removeCallbacks(inlineCollectTimeout)
        super.onDestroy()
    }

    private fun observeWindowLayout() {
        layoutJob?.cancel()
        layoutJob = scope.launch {
            runCatching {
                postureProvider.windowLayouts().collect { info ->
                    windowInfo = info
                    if (windowLayoutChanged(info)) rebuildLayout("窗口布局回调", immediate = false)
                }
            }
        }
    }

    /** 窗口几何与上次完全一致时返回 false，省掉一次重排。 */
    private fun windowLayoutChanged(info: WindowLayoutInfo): Boolean {
        val dm = resources.displayMetrics
        val width = window?.window?.decorView?.width?.takeIf { it > 0 } ?: dm.widthPixels
        val height = window?.window?.decorView?.height?.takeIf { it > 0 } ?: dm.heightPixels
        val snap = postureProvider.snapshot(info, width, 0, dm.density)
        val state = listOf<Any?>(
            snap.posture,
            snap.fold?.hingeWidthPx,
            snap.fold?.hingeCenterXPx,
            snap.fold?.isSeparating,
            width,
            height,
        )
        if (state == lastWindowLayoutState) return false
        lastWindowLayoutState = state
        return true
    }

    /**
     * 请求重排键盘。
     *
     * [immediate] 为 true 时当场重排：按键、组字开始/结束、Shift、切方案这些跟手的路径必须在同一个
     * 事件里改完几何与可见性，否则会先画一帧旧布局再画一帧新布局，看起来就是闪一下。
     * 为 false 时合并到下一帧，只用于键盘刚弹出、窗口几何回调这类不急的路径。
     */
    private fun rebuildLayout(reason: String = "", immediate: Boolean = true) {
        if (!::keyboardView.isInitialized) return
        if (immediate) {
            pendingRebuild = false
            doRebuildLayout(reason)
            return
        }
        pendingRebuildReason = reason
        if (pendingRebuild) return
        pendingRebuild = true
        keyboardView.post {
            if (!pendingRebuild) return@post
            pendingRebuild = false
            doRebuildLayout(pendingRebuildReason)
        }
    }

    /** 拖动浮层要立刻拿到新几何，直接重排。 */
    private fun rebuildLayoutNow(reason: String) {
        if (!::keyboardView.isInitialized) return
        pendingRebuild = false
        doRebuildLayout(reason)
    }

    /** 胶囊显隐引起的重排排到下一帧，别和候选绑定挤在同一个帧里。 */
    private var pendingPreeditLayout = false

    /** 胶囊只是个浮层：就地切可见性，不动键盘几何。 */
    private fun applyPreeditVisibility(visible: Boolean) {
        if (!::preeditView.isInitialized) return
        preeditView.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible && ::guessBubbleView.isInitialized) guessBubbleView.hideGuess()
        updatePreeditRowWidths()
        if (isFloatingMode()) updateFloatingTouch()
    }

    /** 胶囊显隐后补排一次几何（触摸区里那一格要跟着变），推到这一拍结束时做。 */
    private fun schedulePreeditLayout() {
        if (pendingPreeditLayout || !::keyboardView.isInitialized) return
        pendingPreeditLayout = true
        keyboardView.post {
            if (!pendingPreeditLayout) return@post
            pendingPreeditLayout = false
            rebuildLayout("胶囊显隐")
        }
    }

    /** 按键按着期间排着的「候选栏可见性」重排，这一拍又被修正掉就不再重排。 */
    private var pendingBarLayout = false

    /** 把候选栏可见性重排推到这一拍结束时做，免得同一拍里先后两次刷新各重排一遍。 */
    private fun scheduleBarLayout() {
        if (pendingBarLayout || !::keyboardView.isInitialized) return
        pendingBarLayout = true
        keyboardView.post {
            if (!pendingBarLayout) return@post
            pendingBarLayout = false
            rebuildLayout("候选栏可见性")
        }
    }

    /** 真正重排键盘，末尾会刷新候选。 */
    /** 正在跑重排：重排过程中再要求重排一律忽略，否则「清状态 → 重排 → 清状态」会无限递归。 */
    private var layoutPassRunning = false

    private fun doRebuildLayout(reason: String) {
        // 只做「现在是不是在重排里」的标记，不拦嵌套重排：原来的候选栏可见性纠偏依赖它
        val outer = layoutPassRunning
        layoutPassRunning = true
        try {
            doRebuildLayoutInner(reason)
        } finally {
            layoutPassRunning = outer
        }
    }

    private fun doRebuildLayoutInner(reason: String) {
        if (!::keyboardView.isInitialized) return
        // 整块重排已经覆盖了胶囊显隐，排着的那次补排就不用再跑
        pendingPreeditLayout = false
        // 窗口 inset 还没回调过时先读一次，免得首帧用兜底高度
        if (reportedNavInsetPx < 0) {
            reportedNavInsetPx = NavigationBarInsets.reported(window?.window?.decorView)
            ZgTrace.on("insets") { "首帧读到的导航栏高度=$reportedNavInsetPx" }
        }
        ZgTrace.on("layout") { "reason=$reason composing=$composing" }
        val layoutStartedAt = SystemClock.elapsedRealtime()
        var specAt = 0L
        var metricsAt = 0L
        if (hardwareBar) {
            resetHandwriting(refresh = false)
            cancelVoiceSession()
            clearSentenceGuess()
            // 实体键盘模式没有键区，画板一起收起
            if (::handwritingPad.isInitialized) handwritingPad.visibility = View.GONE
            if (::voicePad.isInitialized) voicePad.visibility = View.GONE
            if (::oneHandedBar.isInitialized) oneHandedBar.visibility = View.GONE
            layoutHardwareBar()
            return
        }
        // 离开手写字母页就把笔迹与候选一起作废，别让它们挂到别的键盘上
        if (!handwritingMode) resetHandwriting(refresh = false)
        surface.visibility = View.VISIBLE
        hardwareBarView.visibility = View.GONE
        val dm = resources.displayMetrics
        val windowWidth = windowWidthPx(dm)
        lastWindowWidthPx = windowWidth
        val width = layoutWidthPx(windowWidth, dm)
        val floating = isFloatingMode()
        val oneHanded = isOneHandedMode()
        // 刘海在左右侧时窗口铺进了刘海区，键位要让开；悬浮键盘自己有位置，分体按整屏分，都不扣
        val (cutoutLeft, cutoutRight) = if (floating || width != windowWidth) 0 to 0 else cutoutSideInsets()
        val widthScale = ZgSettings.keyboardWidthScale(this)
        val contentWidth = (width - cutoutLeft - cutoutRight).coerceAtLeast(1)
        val freeX = (contentWidth - contentWidth * widthScale).coerceAtLeast(0f)
        val offsetX = (ZgSettings.keyboardOffsetXDp(this) * dm.density).coerceIn(-freeX / 2f, freeX / 2f)
        val offsetY = (ZgSettings.keyboardOffsetYDp(this) * dm.density).toInt()
        val provisional = postureProvider.snapshot(windowInfo, width, 0, dm.density)
        // 已选文字（拼音部分选字、字形输入的分词定字）也算还在组字
        val composingActive = !composition.isEmpty
        // 重出候选的挑拣态只要候选栏，气泡不露出来
        val preeditActive = composingActive && !recallPicking
        // 联想候选顶掉工具条那一行，两者高度一致，键盘总高不变
        val predictionActive = !composingActive && page == Page.LETTERS && predictions.isNotEmpty()
        // 剪贴板建议也占这一行，和 updateCandidates 里的判断保持一致
        val pasteActive = !composingActive && page == Page.LETTERS && pasteSuggestion != null
        // 密码管理器的内联填充气泡同样占这一行，判断与 updateCandidates 逐字对齐
        val inlineActive = inlineRowActive(composingActive)
        // 数字页或全键盘上算式/智能转换的实时结果同样占这一行
        val formulaActive = !composingActive && (formulaPreview != null || beforeCursorSmartPreview != null)
        // 检测到「@」时的常用邮箱后缀同样占这一行
        val emailActive = emailRowActive(composingActive)
        // 手写候选整行顶替，判断与 updateCandidates 用同一个 handwritingBarActive
        val barActive = composingActive || pasteActive || predictionActive || formulaActive ||
            emailActive || inlineActive || handwritingBarActive || englishGlideBarActive
        val languageLabel = languageKeyLabel()
        val languageCode = language.code
        val qwertyEditRow by lazy(LazyThreadSafetyMode.NONE) {
            ZgSettings.editRowLayout(
                this,
                EditRow.resolvePreset(KeyboardLayoutKind.QWERTY, ZgSettings.editRowPreset(this)),
            )
        }
        val nineEditRow by lazy(LazyThreadSafetyMode.NONE) {
            ZgSettings.editRowLayout(this, EditRowPreset.NINE)
        }
        val kbHandwriting = ZgSettings.keyboardHandwriting(this)
        val glideTyping = ZgSettings.glideTyping(this)
        val shiftSeparator = kbHandwriting || glideTyping || ZgSettings.shiftSeparatorEnabled(this)
        val punctuationSwipe = if (kbHandwriting || glideTyping) {
            QuickPunctuation.Swipe.OFF
        } else {
            ZgSettings.quickPunctuationSwipe(this)
        }
        // 候选区工具栏上摆哪几个入口
        val tools = ZgSettings.toolBarTools(this)
        // 工具栏最左边那颗画不画应用封面图标
        val toolbarAppIcon = ZgSettings.toolbarAppIcon(this)
        // 工具条「工具」键上的更新提示红点
        updateNoticeDot = UpdateNotice.shouldShow(this)
        // 九键 / 笔画分体时长成「一半数字键盘、一半九格」
        val nineSplit = nineSplitForm(provisional.posture, width, dm.density, floating, oneHanded)
        appliedNineSplit = nineSplit
        val baseLayout = when {
            page == Page.NUMBER -> KeyboardLayouts.numberPad(
                showToolbar = !barActive,
                tools = tools,
                toolbarAppIcon = toolbarAppIcon,
            )
            inputMode == InputMode.HANDWRITING -> KeyboardLayouts.handwriting(
                showToolbar = !barActive,
                languageLabel = languageLabel,
                languageCode = languageCode,
                editRow = nineEditRow,
                tools = tools,
                toolbarAppIcon = toolbarAppIcon,
            )
            inputMode == InputMode.VOICE -> KeyboardLayouts.voice(
                showToolbar = !barActive,
                tools = tools,
                toolbarAppIcon = toolbarAppIcon,
            )
            japanese -> KeyboardLayouts.qwerty(
                shifted = shiftState != ShiftState.OFF,
                chinese = false,
                caps = shiftState == ShiftState.LOCK,
                showToolbar = !barActive,
                typing = composingActive,
                punctuation = QuickPunctuation.resolve(ZgSettings.quickPunctuation(this)),
                punctuationSwipe = punctuationSwipe,
                japanese = true,
                languageLabel = languageLabel,
                languageCode = languageCode,
                editRow = qwertyEditRow,
                tools = tools,
                toolbarAppIcon = toolbarAppIcon,
            )
            inputMode == InputMode.NINE -> KeyboardLayouts.nineKey(
                chinese,
                showToolbar = !barActive,
                languageLabel = languageLabel,
                languageCode = languageCode,
                editRow = nineEditRow,
                tools = tools,
                toolbarAppIcon = toolbarAppIcon,
                split = nineSplit,
            )
            shapeInput && inputMode == InputMode.STROKE -> KeyboardLayouts.stroke(
                showToolbar = !barActive,
                languageLabel = languageLabel,
                languageCode = languageCode,
                editRow = nineEditRow,
                punctuationSwipe = punctuationSwipe,
                tools = tools,
                toolbarAppIcon = toolbarAppIcon,
                split = nineSplit,
            )
            shapeInput && inputMode == InputMode.ZHUYIN -> KeyboardLayouts.zhuyin(
                showToolbar = !barActive,
                languageLabel = languageLabel,
                languageCode = languageCode,
                // 底行与 26 键同一套编辑区排布，别和上面的注音键错位
                editRow = qwertyEditRow,
                tools = tools,
                toolbarAppIcon = toolbarAppIcon,
            )
            shapeInput && inputMode == InputMode.CANGJIE -> KeyboardLayouts.cangjie(
                showToolbar = !barActive,
                punctuation = QuickPunctuation.resolve(ZgSettings.quickPunctuation(this)),
                punctuationSwipe = punctuationSwipe,
                languageLabel = languageLabel,
                languageCode = languageCode,
                editRow = qwertyEditRow,
                tools = tools,
                toolbarAppIcon = toolbarAppIcon,
            )
            else -> KeyboardLayouts.qwerty(
                shiftState != ShiftState.OFF,
                // 粤拼与中文共用一套键面：上滑中文标点、底行中文编辑区
                chineseLike,
                shiftState == ShiftState.LOCK,
                showToolbar = !barActive,
                typing = composingActive,
                punctuation = QuickPunctuation.resolve(ZgSettings.quickPunctuation(this)),
                punctuationSwipe = punctuationSwipe,
                englishWordMode = englishWordMode,
                languageLabel = languageLabel,
                languageCode = languageCode,
                editRow = qwertyEditRow,
                shiftSeparator = shiftSeparator,
                tools = tools,
                toolbarAppIcon = toolbarAppIcon,
            )
        }
        val activeTools = buildSet {
            if (kbHandwriting) add("tool_handwriting")
            if (glideTyping) add("tool_glide")
            if (oneHanded) add("tool_one_handed")
            if (translateBarOpen) add("tool_instant_translate")
            if (clipboardSearchOpen) add("tool_clipboard")
        }
        if (::gestureController.isInitialized) {
            gestureController.glideTypingEnabled = glideTypingActive
            gestureController.glideNineKeyMode = inputMode == InputMode.NINE
        }
        val layout = baseLayout
            .withEnterAction(activeFieldDecision.enterAction)
            .withToolNoticeDot(updateNoticeDot)
            .withToolState(currentToolState())
            .withActiveTools(activeTools)
        appliedContentWeight = KeyboardMetricsCalculator.scalableContentWeight(layout)
        val topBarDp = if (barActive) KeyboardMetricsCalculator.CANDIDATE_BAR_DP else 0f
        val topBarPx = (topBarDp * dm.density).toInt()
        val candidateHeight = (KeyboardMetricsCalculator.CANDIDATE_BAR_DP * dm.density).toInt()
        val preeditStripHeight = (PREEDIT_PILL_DP * dm.density).toInt()
        val keyHeightDp = if (floating) ZgSettings.floatingKeyHeightDp(this) else ZgSettings.keyHeightDp(this)
        val tuning = settingsStore.get(provisional.posture).copy(keyHeightDp = keyHeightDp)
        val baseHeight = KeyboardMetricsCalculator.contentHeightPx(
            layout = layout,
            keyHeightDp = tuning.keyHeightDp,
            density = dm.density,
            topBarDp = topBarDp,
        )
        val device = postureProvider.snapshot(windowInfo, width, baseHeight, dm.density)
        snapshot = device
        // 悬浮键盘按比例收窄后浮起来，不再参与分体；手写画板分体后就没法写字；
        // 九键 / 笔画 / 注音这些布局的 rowSplits 全是 false，本来就不该进分体几何——
        // 按布局自己判，而不是靠切过去时把 split_enabled 写成关（那样会丢用户在 26 键上的选择）
        val splitCapable = layout.rowSplits.isEmpty() || layout.rowSplits.any { it }
        val splitAllowed = !floating && !oneHanded && inputMode != InputMode.HANDWRITING && inputMode != InputMode.VOICE &&
            splitCapable && (ZgSettings.splitEnabled(this) || forceSplit)
        val effectivePosture = if (splitAllowed) device.posture else DevicePosture.COMPACT
        val finalPosture = if (!floating && !oneHanded && forceSplit) DevicePosture.EXPANDED_FLAT else effectivePosture
        // 分离键盘按整屏分左右两半，普通键盘才整体缩放和左右位移；单手模式只水平收窄贴边，不改键盘高度。
        val split = !floating && !oneHanded && KeyboardMetricsCalculator.shouldSplit(finalPosture, width, dm.density)
        val oneHandedBounds = if (oneHanded) {
            OneHandedLayout.compute(
                windowWidthPx = width,
                cutoutLeftPx = cutoutLeft,
                cutoutRightPx = cutoutRight,
                density = dm.density,
                widthScale = ZgSettings.oneHandedWidthScale(this),
                alignRight = ZgSettings.oneHandedRight(this),
            ).also { appliedOneHandedScale = it.effectiveScale }
        } else {
            null
        }
        val keyboardWidth = when {
            floating -> floatingWidthPx(width, dm.density)
            split -> width
            oneHandedBounds != null -> oneHandedBounds.keyboardWidthPx
            else -> contentWidth - freeX.toInt()
        }
        val slack = (width - keyboardWidth).coerceAtLeast(0)
        // 普通键盘的左右可挪空间不含刘海那两条
        val freeSlack = (contentWidth - keyboardWidth).coerceAtLeast(0)
        val keyboardLeft = when {
            split -> 0
            floating -> (slack / 2f + ZgSettings.floatingOffsetXDp(this) * dm.density).toInt().coerceIn(0, slack)
            oneHandedBounds != null -> oneHandedBounds.keyboardLeftPx
            else -> cutoutLeft + (freeSlack / 2f + offsetX).toInt().coerceIn(0, freeSlack)
        }
        val splitMarginFloatPx = if (split) ZgSettings.splitMarginDp(this) * dm.density else 0f
        val splitMarginPx = splitMarginFloatPx.toInt().coerceAtLeast(0)
        val barBounds = CandidateBarBounds.compute(
            totalWidthPx = width,
            keyboardLeftPx = keyboardLeft,
            keyboardWidthPx = keyboardWidth,
            floating = floating,
            split = split,
            splitMarginPx = splitMarginPx,
            safeLeftPx = cutoutLeft,
        )
        specAt = SystemClock.elapsedRealtime()
        val inputs = LayoutInputs(
            layout = layout,
            left = if (split || floating) 0 else keyboardLeft,
            widthPx = keyboardWidth,
            heightPx = baseHeight,
            density = dm.density,
            posture = finalPosture,
            fold = device.fold,
            bottomInsetPx = if (floating) 0 else navBarHeight,
            topBarPx = topBarPx,
            keyGapDp = ZgSettings.keyGapDp(this),
            splitTuning = if (split) {
                SplitTuning(
                    gapPx = ZgSettings.splitGapDp(this).takeIf { it >= 0f }?.times(dm.density),
                    scale = ZgSettings.splitScale(this),
                    marginPx = splitMarginFloatPx,
                )
            } else {
                null
            },
        )
        // 收窄只作用于键区，键盘背景依旧铺满整屏；悬浮键盘的视图本身就只有键盘那么宽，不用平移。
        val measured = measureLayout(inputs)
        val metrics = measured.metrics
        val tokens = currentTokens()
        val skin = currentSkin()
        val translateBarHeight = if (translateBarOpen) (TranslateBarView.BAR_HEIGHT_DP * dm.density).toInt() else 0
        val clipboardSearchHeight = if (clipboardSearchOpen) (ClipboardSearchBarView.TOTAL_HEIGHT_DP * dm.density).toInt() else 0
        val topExtraHeight = translateBarHeight + clipboardSearchHeight
        // 背景图按键盘面裁切，取前景色前先把这块尺寸记下来
        skinFaceWidthPx = if (floating) keyboardWidth.toFloat() else width.toFloat()
        skinFaceHeightPx = topExtraHeight + metrics.totalHeight + if (floating) 0f else offsetY.toFloat()
        metricsAt = SystemClock.elapsedRealtime()
        applySkinToViews(skin)
        keyboardView.setMetrics(metrics, animate = tuneOverlay == null)
        correctionNeighbors = measured.neighbors

        // 悬浮键盘靠空白视图把窗口撑到整屏，键盘本体在窗口里按上移量落位。
        val windowHeight = if (floating) floatingWindowHeightPx(dm) else 0
        (windowSpacer.layoutParams as FrameLayout.LayoutParams).apply {
            this.width = 1
            this.height = windowHeight
        }
        val keyHeightPx = metrics.totalHeight.toInt()
        val floatTop = if (floating) floatingTopPx(metrics, windowHeight, dm, topExtraHeight) else 0
        // 胶囊预留区常驻：输入视图高度不变，组字时系统不会重排输入法窗口。
        val contentTop = if (floating) floatTop else preeditStripHeight
        val keyboardTop = contentTop + topExtraHeight
        if (::translateBar.isInitialized) {
            (translateBar.layoutParams as FrameLayout.LayoutParams).apply {
                topMargin = 0
                height = translateBarHeight
            }
            translateBar.visibility = if (translateBarOpen) View.VISIBLE else View.GONE
            if (translateBarOpen) refreshTranslateBar()
        }
        if (::clipboardSearchBar.isInitialized) {
            (clipboardSearchBar.layoutParams as FrameLayout.LayoutParams).apply {
                topMargin = 0
                height = clipboardSearchHeight
            }
            clipboardSearchBar.visibility = if (clipboardSearchOpen) View.VISIBLE else View.GONE
            if (clipboardSearchOpen) {
                clipboardSearchBar.setFocusedVisual(clipboardSearchFocused)
                clipboardSearchBar.renderResults(clipboardRepository.items)
            }
        }
        (candidateBar.layoutParams as FrameLayout.LayoutParams).apply {
            topMargin = topExtraHeight
            height = candidateHeight
        }
        candidateBar.setHorizontalInsets(
            leftPx = barBounds.barLeftInsetPx,
            rightPx = barBounds.barRightInsetPx,
            startInsetPx = barBounds.candidateStartInsetPx,
        )
        candidateBar.setMinSingleCharWidthDp(if (strokeMode) STROKE_CANDIDATE_MIN_WIDTH_DP else 0f)
        if (::voiceBanner.isInitialized) {
            (voiceBanner.layoutParams as FrameLayout.LayoutParams).apply {
                topMargin = topExtraHeight
                height = candidateHeight
            }
        }
        // 胶囊浮在键盘背景顶部的预留区里，不参与键盘高度计算；普通/分离/悬浮都跟随键盘内容区左右对齐。
        val preeditSideMargin = (10f * dm.density).toInt()
        val preeditTop = if (floating) {
            (floatTop - preeditStripHeight).coerceAtLeast(0)
        } else {
            0
        }
        val preeditLeft = barBounds.contentLeftPx + preeditSideMargin
        val preeditParams = preeditView.layoutParams as FrameLayout.LayoutParams
        if (preeditParams.width != FrameLayout.LayoutParams.WRAP_CONTENT ||
            preeditParams.height != preeditStripHeight ||
            preeditParams.topMargin != preeditTop ||
            preeditParams.leftMargin != preeditLeft
        ) {
            preeditParams.width = FrameLayout.LayoutParams.WRAP_CONTENT
            preeditParams.height = preeditStripHeight
            preeditParams.topMargin = preeditTop
            preeditParams.leftMargin = preeditLeft
            preeditView.layoutParams = preeditParams
        }
        val preeditMaxWidth = (barBounds.contentWidthPx - preeditSideMargin * 2).coerceAtLeast(1)
        preeditRowAvailableWidthPx = preeditMaxWidth
        if (::guessBubbleView.isInitialized) {
            val rightEdge = (width - (barBounds.contentLeftPx + barBounds.contentWidthPx) + preeditSideMargin)
                .coerceAtLeast(preeditSideMargin)
            val guessParams = guessBubbleView.layoutParams as FrameLayout.LayoutParams
            if (guessParams.width != FrameLayout.LayoutParams.WRAP_CONTENT ||
                guessParams.height != preeditStripHeight ||
                guessParams.topMargin != preeditTop ||
                guessParams.rightMargin != rightEdge ||
                guessParams.gravity != (Gravity.TOP or Gravity.RIGHT)
            ) {
                guessParams.width = FrameLayout.LayoutParams.WRAP_CONTENT
                guessParams.height = preeditStripHeight
                guessParams.gravity = Gravity.TOP or Gravity.RIGHT
                guessParams.topMargin = preeditTop
                guessParams.rightMargin = rightEdge
                guessBubbleView.layoutParams = guessParams
            }
            if (!preeditActive) guessBubbleView.hideGuess()
        }
        preeditView.visibility = if (preeditActive) View.VISIBLE else View.GONE
        updatePreeditRowWidths()
        candidateBar.visibility = if (barActive) View.VISIBLE else View.GONE
        ZgTrace.on("layoutCost") {
            "reason=$reason spec=${specAt - layoutStartedAt}ms " +
                "compute=${metricsAt - specAt}ms apply=${SystemClock.elapsedRealtime() - metricsAt}ms " +
                "total=${SystemClock.elapsedRealtime() - layoutStartedAt}ms"
        }
        applyPreeditColors(tokens)
        // 键盘背景只铺键盘本体，胶囊预留区保持透明，气泡浮在应用内容上。
        val keySectionHeight = if (floating) {
            keyHeightPx.coerceAtLeast(1)
        } else {
            (metrics.totalHeight.toInt() + offsetY).coerceAtLeast(1)
        }
        val surfaceHeight = (topExtraHeight + keySectionHeight).coerceAtLeast(1)
        (surface.layoutParams as FrameLayout.LayoutParams).apply {
            topMargin = contentTop
            this.width = if (floating) keyboardWidth else FrameLayout.LayoutParams.MATCH_PARENT
            leftMargin = if (floating) keyboardLeft else 0
            height = surfaceHeight
        }
        // keyboardView 高度与键盘区域对齐（包含底部导航留白与抬高余量），让背景扩散特效覆盖工具栏与底部区域
        (keyboardView.layoutParams as FrameLayout.LayoutParams).apply {
            topMargin = topExtraHeight
            height = keySectionHeight
        }
        (pressOverlay.layoutParams as FrameLayout.LayoutParams).apply {
            topMargin = topExtraHeight
            height = metrics.totalHeight.toInt()
        }
        pressOverlay.requestLayout()

        panelTopMargin = keyboardTop
        // 面板和整页视图的落位：悬浮键盘贴着键盘矩形走，普通/分离键盘铺满整个输入法窗口
        for (host in arrayOf(panelHost, pageHost)) {
            val params = host.layoutParams as? FrameLayout.LayoutParams ?: continue
            val targetWidth = if (floating) keyboardWidth else FrameLayout.LayoutParams.MATCH_PARENT
            val targetLeft = if (floating) keyboardLeft else 0
            if (params.topMargin != keyboardTop || params.width != targetWidth || params.leftMargin != targetLeft) {
                params.topMargin = keyboardTop
                params.width = targetWidth
                params.leftMargin = targetLeft
                host.layoutParams = params
            }
        }
        // 面板和整页视图都要盖到键盘本体的下边框（与键盘调节框同一条边，不含「键盘上下位置」留白）
        overlayHeight = metrics.totalHeight.toInt().coerceAtLeast(1)
        // 底边落在导航栏底下，内容让开这一段，三键导航才不会挡住最后一行
        val overlayBottom = if (floating) 0 else navBarHeight
        if (panelHost.paddingBottom != overlayBottom) panelHost.setPadding(0, 0, 0, overlayBottom)
        if (pageHost.paddingBottom != overlayBottom) pageHost.setPadding(0, 0, 0, overlayBottom)
        panelHost.updateMaxHeight(overlayHeight)
        if (::oneHandedBar.isInitialized) {
            val sideBounds = oneHandedBounds
            val showSideBar = sideBounds != null &&
                sideBounds.sideWidthPx > 0 &&
                (page == Page.LETTERS || page == Page.NUMBER) &&
                pageHost.visibility != View.VISIBLE
            if (showSideBar) {
                val contentKeys = metrics.keys.filter { !it.spec.isTool }
                val keyAreaTop = (contentKeys.minOfOrNull { it.top } ?: candidateHeight.toFloat()).toInt()
                val keyAreaBottom = (contentKeys.maxOfOrNull { it.bottom } ?: (metrics.totalHeight - navBarHeight))
                    .toInt()
                    .coerceAtLeast(keyAreaTop + 1)
                val areaHeight = (keyAreaBottom - keyAreaTop).coerceAtLeast(1)
                (oneHandedBar.layoutParams as FrameLayout.LayoutParams).apply {
                    leftMargin = sideBounds.sideLeftPx
                    topMargin = topExtraHeight + keyAreaTop
                    this.width = sideBounds.sideWidthPx
                    height = areaHeight
                    oneHandedBar.layoutParams = this
                }
                oneHandedBar.updateLayout(sideBounds.alignRight, sideBounds.sideWidthPx, areaHeight)
                oneHandedBar.visibility = View.VISIBLE
            } else {
                oneHandedBar.visibility = View.GONE
            }
        }
        updateLeftColumnBounds(metrics, keyboardTop, if (floating) keyboardLeft else 0, keyboardWidth)
        updateTuningBounds(
            left = keyboardLeft.toFloat(),
            width = keyboardWidth.toFloat(),
            keyTop = keyboardTop.toFloat(),
            keyHeight = metrics.totalHeight,
            backgroundTop = contentTop.toFloat(),
            backgroundHeight = if (floating) {
                topExtraHeight + metrics.totalHeight
            } else {
                (topExtraHeight + metrics.totalHeight + offsetY).toFloat()
            },
        )
        floatingRect = if (floating) {
            RectF(
                keyboardLeft.toFloat(),
                contentTop.toFloat(),
                (keyboardLeft + keyboardWidth).toFloat(),
                contentTop + topExtraHeight + metrics.totalHeight,
            )
        } else {
            null
        }
        updateFloatingTouch()
        updateCandidates()
        if (english) warmUpEnglishDictionary()
    }

    /** 窗口当前报的宽度，用来发现窗口尺寸变了。 */
    private fun windowWidthPx(dm: android.util.DisplayMetrics): Int =
        window?.window?.decorView?.width?.takeIf { it > 0 } ?: dm.widthPixels

    /**
     * 排布用的宽度。
     *
     * 竖屏下窗口宽度只可能是屏幕的窄边；读到比屏幕高度还宽，说明这是旋转前的横屏尺寸
     * （窗口还没跟上旋转），按横屏宽度排出来的键比屏幕还宽、右边会被裁掉，改按当前配置的屏宽算。
     */
    private fun layoutWidthPx(windowWidth: Int, dm: android.util.DisplayMetrics): Int {
        val config = resources.configuration
        if (config.orientation == Configuration.ORIENTATION_LANDSCAPE) return windowWidth
        val screenHeightPx = config.screenHeightDp * dm.density
        val portraitWidthPx = (config.screenWidthDp * dm.density).toInt()
        if (screenHeightPx <= 0f || portraitWidthPx <= 0) return windowWidth
        if (windowWidth < screenHeightPx - LAYOUT_WIDTH_TOLERANCE_PX) return windowWidth
        ZgTrace.on("layout") { "竖屏下窗口宽度 $windowWidth 不小于屏高，按屏宽 $portraitWidthPx 排" }
        return portraitWidthPx
    }

    /** 悬浮键盘宽度：按比例收窄，最窄也要放得下常用键宽。 */
    private fun floatingWidthPx(windowWidth: Int, density: Float): Int {
        val scaled = (windowWidth * ZgSettings.floatingWidthScale(this)).toInt()
        val minWidth = (MIN_FLOATING_WIDTH_DP * density).toInt()
        return scaled.coerceAtLeast(minWidth.coerceAtMost(windowWidth)).coerceAtMost(windowWidth)
    }

    /** 悬浮模式的输入视图窗口高度：窗口顶部在状态栏下方，得把状态栏扣掉。 */
    private fun floatingWindowHeightPx(dm: android.util.DisplayMetrics): Int =
        (dm.heightPixels - statusBarHeightPx).coerceAtLeast(dm.heightPixels / 2)

    /** 状态栏高度，输入法窗口从它下面开始。 */
    private val statusBarHeightPx: Int by lazy {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        if (id > 0) {
            resources.getDimensionPixelSize(id)
        } else {
            (24f * resources.displayMetrics.density).toInt()
        }
    }

    /** 悬浮键盘顶边在窗口里的位置，上移量从窗口底边往上算。 */
    private fun floatingTopPx(
        metrics: KeyboardMetrics,
        windowHeight: Int,
        dm: android.util.DisplayMetrics,
        extraTopPx: Int = 0,
    ): Int {
        val bottom = (windowHeight - navBarHeight).toFloat()
        val raise = ZgSettings.floatingOffsetYDp(this) * dm.density
        val totalHeight = metrics.totalHeight + extraTopPx
        val maxTop = (bottom - totalHeight).coerceAtLeast(0f)
        return (bottom - totalHeight - raise).coerceIn(0f, maxTop).toInt()
    }

    /** 悬浮键盘的触摸区就是键盘本体（组字时加上胶囊那一格），键盘之外的地方还给应用。 */
    private fun updateFloatingTouch() {
        val rect = floatingRect
        if (rect == null) {
            floatingTouchRect = null
            return
        }
        val preeditSpace = if (preeditView.visibility == View.VISIBLE ||
            (::guessBubbleView.isInitialized && guessBubbleView.visibility == View.VISIBLE)
        ) {
            (PREEDIT_PILL_DP * resources.displayMetrics.density).toInt()
        } else {
            0
        }
        floatingTouchRect = RectF(rect.left, rect.top - preeditSpace, rect.right, rect.bottom)
    }

    /** 拖动悬浮键盘：按当前矩形反算新位置，避免存着的旧上移量把键盘拽回去。 */
    private fun moveFloating(dxPx: Float, dyPx: Float) {
        val rect = floatingRect ?: return
        val dm = resources.displayMetrics
        val width = window?.window?.decorView?.width?.takeIf { it > 0 } ?: dm.widthPixels
        val slack = (width - rect.width()).coerceAtLeast(0f)
        val targetLeft = (rect.left + dxPx).coerceIn(0f, slack)
        ZgSettings.setFloatingOffsetXDp(this, (targetLeft - slack / 2f) / dm.density)
        val bottom = floatingWindowHeightPx(dm) - navBarHeight
        val maxTop = (bottom - rect.height()).coerceAtLeast(0f)
        val targetTop = (rect.top + dyPx).coerceIn(0f, maxTop)
        ZgSettings.setFloatingOffsetYDp(this, (bottom - rect.height() - targetTop) / dm.density)
        rebuildLayoutNow("悬浮键盘拖动")
    }

    /** 占位键上盖着的浮层都按占位键的并集摆：左列是标点条 / 音节选择器，手写是整块画板。 */
    private fun updateLeftColumnBounds(
        metrics: KeyboardMetrics,
        contentTop: Int,
        leftBase: Int,
        width: Int,
    ) {
        if (!::punctStrip.isInitialized || !::readingPanel.isInitialized) return
        val onNine = punctColumnLayout && page == Page.LETTERS
        val onNumpad = page == Page.NUMBER
        val rect = if (onNine || onNumpad) {
            placeholderBounds(metrics, KeyAction.QUICK_PUNCT, contentTop, leftBase)
        } else {
            null
        }
        applyColumnBounds(punctStrip, rect)
        applyColumnBounds(readingPanel, rect)
        updateHandwritingBounds(metrics, contentTop, leftBase, width)
        updateVoicePadBounds(metrics, contentTop, leftBase)
    }

    /** 全键盘书写：画板铺满整个键盘本体，工具栏与编辑区也一起算进书写范围。 */
    private val handwritingFullKeyboard: Boolean
        get() = ZgSettings.handwritingFullKeyboard(this)

    /**
     * 画板盖在手写占位区上（全键盘书写时铺满整个键盘本体）；不在手写字母页时连墨迹一起收起。
     *
     * 铺满时触摸先转交给 [root]，由它照 z 序找到该接的那一层（标点条、候选栏或键盘），
     * 按一下仍然是那颗键，滑起来才归画板写字，顺带让键盘改成抬手才提交。
     */
    private fun updateHandwritingBounds(
        metrics: KeyboardMetrics,
        contentTop: Int,
        leftBase: Int,
        width: Int,
    ) {
        if (!::handwritingPad.isInitialized) return
        val dedicated = inputMode == InputMode.HANDWRITING
        val full = handwritingMode && (!dedicated || handwritingFullKeyboard)
        val bottomInset = if (isFloatingMode()) 0 else navBarHeight
        // 铺满时横向量到键位实际占的那一片：非悬浮的 metrics 已经按 keyboardLeft 平移过，悬浮时相对 surface 需加 leftBase
        val keyLeft = leftBase + (metrics.keys.minOfOrNull { it.left } ?: 0f)
        val keyRight = leftBase + (metrics.keys.maxOfOrNull { it.right } ?: width.toFloat())
        val rect = when {
            !handwritingMode -> null
            full -> RectF(
                keyLeft,
                contentTop.toFloat(),
                keyRight,
                (contentTop + metrics.totalHeight - bottomInset).coerceAtLeast((contentTop + 1).toFloat()),
            )
            else -> placeholderBounds(metrics, KeyAction.HANDWRITING, contentTop, leftBase)
        }
        // 转交目标只能是画板的兄弟视图：落指在音节选择器或标点条上就转给它，其余转键盘那一层。
        // 绝不能转给 root（画板的父容器）——往父容器里塞一个 DOWN 会把它的触摸目标抢走，
        // 画板从此收不到 MOVE，笔迹就断了。
        handwritingPad.targetAt = if (full && rect != null) { x, y ->
            val rootX = rect.left + x
            val rootY = rect.top + y
            val reading = readingPanel
            val strip = punctStrip
            if (reading.visibility == View.VISIBLE && reading.width > 0 &&
                rootX >= reading.left && rootX < reading.right &&
                rootY >= reading.top && rootY < reading.bottom
            ) {
                reading
            } else if (strip.visibility == View.VISIBLE && strip.width > 0 &&
                rootX >= strip.left && rootX < strip.right &&
                rootY >= strip.top && rootY < strip.bottom
            ) {
                strip
            } else {
                surface
            }
        } else {
            null
        }
        // 书写区那一块仍然点了就起笔（点出「丶」），它外面才是按那颗键
        handwritingPad.inkRegion = if (full && rect != null) {
            placeholderBounds(metrics, KeyAction.HANDWRITING, contentTop, leftBase)?.let { pad ->
                RectF(
                    pad.left - rect.left,
                    pad.top - rect.top,
                    pad.right - rect.left,
                    pad.bottom - rect.top,
                )
            }
        } else {
            null
        }
        if (full && !dedicated && rect != null) {
            val density = resources.displayMetrics.density
            val keyHeightDp = if (isFloatingMode()) ZgSettings.floatingKeyHeightDp(this) else ZgSettings.keyHeightDp(this)
            val singleKeyPx = minOf((keyRight - keyLeft) / 10f, keyHeightDp * density).coerceAtLeast(24f * density)
            val padOffsetX = rect.left - leftBase
            val padOffsetY = rect.top - contentTop
            handwritingPad.startSlopPx = singleKeyPx * 2f
            handwritingPad.keyAt = { x, y ->
                metrics.hitTest(padOffsetX + x, padOffsetY + y)
            }
            handwritingPad.canStartInk = { downX, downY, x, y ->
                val rootDownX = rect.left + downX
                val rootDownY = rect.top + downY
                when {
                    // 候选栏可见时，落在候选栏上的拖动是横向滚候选，不当作起笔
                    candidateBar.visibility == View.VISIBLE && downY < candidateBar.height -> false
                    // 九键音节选择器可见时，落在左列选择器上的拖动用于滚音节
                    readingPanel.visibility == View.VISIBLE && readingPanel.width > 0 &&
                        rootDownX >= readingPanel.left && rootDownX < readingPanel.right &&
                        rootDownY >= readingPanel.top && rootDownY < readingPanel.bottom -> false
                    // 九键/笔画左侧符号条上的竖向拖动留给滚动，横向滑进键区才算手写
                    punctStrip.visibility == View.VISIBLE && punctStrip.width > 0 &&
                        rootDownX >= punctStrip.left && rootDownX < punctStrip.right &&
                        rootDownY >= punctStrip.top && rootDownY < punctStrip.bottom ->
                        kotlin.math.abs(x - downX) > kotlin.math.abs(y - downY)
                    else -> true
                }
            }
            handwritingPad.directInkWhenActive = { x, y ->
                if (candidateBar.visibility == View.VISIBLE && y < candidateBar.height) {
                    false
                } else {
                    val action = metrics.hitTest(padOffsetX + x, padOffsetY + y)?.spec?.action
                    action != KeyAction.BACKSPACE &&
                        action != KeyAction.SPACE &&
                        action != KeyAction.ENTER &&
                        action != KeyAction.SEND &&
                        action != KeyAction.COMMA &&
                        action != KeyAction.PERIOD &&
                        action != KeyAction.SEPARATOR &&
                        action != KeyAction.SEGMENT
                }
            }
        } else {
            handwritingPad.startSlopPx = 0f
            handwritingPad.keyAt = null
            handwritingPad.canStartInk = if (full && rect != null) { _, downY, _, _ ->
                !(candidateBar.visibility == View.VISIBLE && downY < candidateBar.height)
            } else {
                null
            }
            handwritingPad.directInkWhenActive = null
        }
        keyboardView.deferKeyCommit = full
        applyColumnBounds(handwritingPad, rect)
        handwritingPad.visibility = if (rect != null) View.VISIBLE else View.GONE
        if (rect == null) handwritingPad.cancelPending()
    }

    private fun updateVoicePadBounds(
        metrics: KeyboardMetrics,
        contentTop: Int,
        leftBase: Int,
    ) {
        if (!::voicePad.isInitialized) return
        val rect = if (voiceMode) placeholderBounds(metrics, KeyAction.VOICE_PAD, contentTop, leftBase) else null
        applyColumnBounds(voicePad, rect)
        voicePad.setModelReady(
            ready = isSpeechEngineReady(),
            onlineMode = preferredSpeechMode() == SpeechEngineMode.ONLINE_API,
        )
        voicePad.visibility = if (rect != null) View.VISIBLE else View.GONE
    }

    private fun preferredSpeechMode(): SpeechEngineMode =
        SpeechEngineMode.of(ZgSettings.voiceEngineMode(this))

    private fun isSpeechEngineReady(): Boolean {
        val mode = preferredSpeechMode()
        val onlineReady = mode == SpeechEngineMode.ONLINE_API && ZgSettings.isVoiceOnlineConfigured(this)
        return SpeechModelCatalog.resolveRunnableMode(this, mode, onlineReady = onlineReady) != null
    }

    override fun onSpaceVoicePreStart() = startSpaceVoicePreStart()
    override fun onSpaceVoiceCancelPreStart() = SpeechEngineClient.cancelPreStart()
    override fun onSpaceVoiceStart() = startSpaceVoiceSession()
    override fun onSpaceVoiceCancelState(cancelPending: Boolean) = updateSpaceVoiceCancelState(cancelPending)
    override fun onSpaceVoiceStop() = stopVoiceSession()
    override fun onSpaceVoiceCancel() = cancelVoiceSession()

    private fun startSpaceVoicePreStart() {
        if (!VoicePermissionActivity.hasPermission(this)) return
        if (!isSpeechEngineReady()) return
        SpeechEngineClient.startPreStart(this)
        // 在非语音键盘长按空格进入语音时，按下即刻在后台异步加载语音引擎与热词
        warmupSpeechEngine()
    }

    private fun fastHotwordsPath(): String = cachedHotwordsPath.ifEmpty {
        File(filesDir, "speech/hotwords.txt")
            .takeIf { it.isFile && it.length() > 0L }
            ?.absolutePath
            .orEmpty()
    }

    /** 异步预热语音推理进程与当前所选离线模型（进入语音键盘或长按空格时调用）。 */
    private fun warmupSpeechEngine() {
        if (!VoicePermissionActivity.hasPermission(this)) return
        val mode = preferredSpeechMode()
        if (mode == SpeechEngineMode.ONLINE_API) return
        if (SpeechModelCatalog.resolveRunnableMode(this, mode) == null) return
        val denoiseEnabled = ZgSettings.voiceDenoiseEnabled(this)
        val punctuationMode = SpeechPunctuationMode.fromKey(ZgSettings.voicePunctuationMode(this))
        val existingHotwords = fastHotwordsPath()
        SpeechEngineClient.warmup(this, mode, existingHotwords, denoiseEnabled, punctuationMode)
        scope.launch(Dispatchers.IO) {
            val hotwords = prepareVoiceHotwordsPath()
            if (hotwords.isNotEmpty()) {
                SpeechEngineClient.warmup(this@ZheGuangImeService, mode, hotwords, denoiseEnabled, punctuationMode)
            }
        }
    }

    private fun startSpaceVoiceSession() {
        beginVoiceSession(VoiceSessionSource.SPACE_HOLD)
    }

    private fun startVoicePadSession() {
        beginVoiceSession(VoiceSessionSource.VOICE_PAD)
    }

    private fun beginVoiceSession(source: VoiceSessionSource) {
        if (!VoicePermissionActivity.hasPermission(this)) {
            SpeechEngineClient.cancelPreStart()
            VoicePermissionActivity.launch(this)
            toast("请先允许麦克风权限")
            return
        }
        val mode = preferredSpeechMode()
        if (!isSpeechEngineReady()) {
            SpeechEngineClient.cancelPreStart()
            toast(
                if (mode == SpeechEngineMode.ONLINE_API) {
                    "请先在语音设置中配置在线语音接口"
                } else {
                    "请先下载离线语音模型"
                },
            )
            openSettings(SettingsIntents.PAGE_VOICE)
            return
        }
        // 开始语音前先把未落字的拼音/字形候选定稿，避免语音直接插进编码中间
        if (!composition.isEmpty) commitCompositionNow()
        if (::panelHost.isInitialized) panelHost.hide(animated = false)
        feedback.longPress(currentPosture(), keyboardView)
        voiceSessionSource = source
        streamingVoiceText.reset()
        recordVoiceStart()
        // 异步刷新词库同音纠错表并预热随包语言模型，避免在主线程解析词典
        scope.launch(Dispatchers.IO) { refreshVoiceCorrector() }
        SentenceGuessEngine.warmupRanking(this)
        val hotwordsPath = fastHotwordsPath()

        if (source == VoiceSessionSource.SPACE_HOLD && ::voiceBanner.isInitialized) {
            voiceBanner.reset()
            voiceBanner.visibility = View.VISIBLE
            voiceBanner.bringToFront()
        }

        val langHint = when {
            japanese -> "ja"
            cantonese -> "yue"
            english -> "en"
            else -> "auto"
        }

        val voiceLeftContext = rerankerContext(includePicked = false)
        val voiceStartIc = targetInputConnection()
        val voiceBeforeCursor = if (panguAutoSpaceAllowed() && voiceStartIc != null) {
            runCatching { voiceStartIc.getTextBeforeCursor(16, 0) }.getOrNull()?.toString().orEmpty()
        } else {
            ""
        }
        val voiceAfterCursor = if (panguAutoSpaceAllowed() && voiceStartIc != null) {
            runCatching { voiceStartIc.getTextAfterCursor(4, 0) }.getOrNull()?.toString().orEmpty()
        } else {
            ""
        }

        val onlineConfig = if (mode == SpeechEngineMode.ONLINE_API) {
            val baseOnline = ZgSettings.voiceOnlineAsrConfig(this)
            val prompt = VoiceHotwords.buildOnlineAsrPrompt(
                hotwords = cachedHotwordsList,
                leftContext = voiceLeftContext,
                userPrompt = baseOnline.prompt,
            )
            if (prompt != baseOnline.prompt) baseOnline.copy(prompt = prompt) else baseOnline
        } else {
            null
        }

        val punctuationMode = SpeechPunctuationMode.fromKey(ZgSettings.voicePunctuationMode(this))
        val polishConfig = ZgSettings.voicePolishConfig(this)
        val polishActive = polishConfig.enabled && polishConfig.isConfigured()
        activeVoicePolishEnabled = polishActive
        val skipPostPunctuation = polishActive && polishConfig.preset == VoicePolishPreset.ZH2EN
        val voiceProtectedTerms = (cachedVoiceCorrector.personalProtectedWords.take(24) + cachedHotwordsList.take(24))
            .distinct()
            .take(32)

        SpeechEngineClient.startListening(
            context = this,
            preferredMode = mode,
            languageHint = langHint,
            hotwordsPath = hotwordsPath,
            denoiseEnabled = ZgSettings.voiceDenoiseEnabled(this),
            punctuationMode = punctuationMode,
            onlineConfig = onlineConfig,
            textCorrector = { raw ->
                val normalized = if (!traditionalActive) HanVariant.toSimplified(raw) else raw
                val corrected = cachedVoiceCorrector.apply(normalized, initialContext = voiceLeftContext)
                val out = if (traditionalActive) HanVariant.toTraditional(corrected) else corrected
                if (raw.isNotEmpty() && out != raw) {
                    Log.i("ZgSpeech", "voice corrected: '$raw' -> '$out'")
                }
                out
            },
            finalTextCorrector = { raw ->
                val normalized = if (!traditionalActive) HanVariant.toSimplified(raw) else raw
                val corrected = cachedVoiceCorrector.apply(normalized, initialContext = voiceLeftContext) { afterDict, protWords ->
                    val personalPairs = chineseWordPairs().relevantTwoCharPairsForText(afterDict)
                    SentenceGuessEngine.correctVoiceText(
                        context = this@ZheGuangImeService,
                        text = afterDict,
                        protectedWords = protWords,
                        personalPairs = personalPairs,
                        initialContext = voiceLeftContext,
                    )
                }
                val cleaned = if (!english && !skipPostPunctuation) {
                    VoiceDisfluencyClean.clean(corrected).text
                } else {
                    corrected
                }
                val out = if (traditionalActive) HanVariant.toTraditional(cleaned) else cleaned
                if (raw.isNotEmpty() && out != raw) {
                    Log.i("ZgSpeech", "voice final corrected: '$raw' -> '$out'")
                }
                out
            },
            finalTextPolisher = if (polishActive) {
                { text, cancelFlag, onConn ->
                    val input = if (traditionalActive) HanVariant.toSimplified(text) else text
                    val polished = VoicePolishClient.polish(
                        config = polishConfig,
                        text = input,
                        cancelFlag = cancelFlag,
                        onConnectionOpened = onConn,
                        protectedTerms = voiceProtectedTerms,
                        precedingContext = voiceLeftContext,
                    )
                    if (traditionalActive && polishConfig.preset != VoicePolishPreset.ZH2EN) {
                        HanVariant.toTraditional(polished)
                    } else {
                        polished
                    }
                }
            } else {
                null
            },
            skipPostPunctuation = skipPostPunctuation,
            finishTimeoutMs = if (polishActive) 25_000L else 15_000L,
            listener = object : SpeechEngineClient.Listener {
                override fun onStateChanged(state: SpeechEngineClient.State) {
                    if (voiceSessionSource == VoiceSessionSource.VOICE_PAD && ::voicePad.isInitialized) {
                        val phase = when (state) {
                            SpeechEngineClient.State.IDLE -> VoicePadView.Phase.IDLE
                            SpeechEngineClient.State.PREPARING -> VoicePadView.Phase.PREPARING
                            SpeechEngineClient.State.LISTENING -> VoicePadView.Phase.LISTENING
                            SpeechEngineClient.State.FINISHING -> VoicePadView.Phase.FINISHING
                        }
                        voicePad.setPhase(phase)
                    } else if (voiceSessionSource == VoiceSessionSource.SPACE_HOLD && ::voiceBanner.isInitialized) {
                        when (state) {
                            SpeechEngineClient.State.PREPARING ->
                                voiceBanner.updateState("正在准备语音…")
                            SpeechEngineClient.State.LISTENING ->
                                voiceBanner.updateState("正在聆听 · 上滑取消")
                            SpeechEngineClient.State.FINISHING ->
                                voiceBanner.updateState(if (polishActive) "润色中…" else "识别中…", finishing = true)
                            SpeechEngineClient.State.IDLE ->
                                hideSpaceVoiceBanner()
                        }
                    }
                }

                override fun onAmplitude(level: Float) {
                    if (voiceSessionSource == VoiceSessionSource.VOICE_PAD && ::voicePad.isInitialized) {
                        voicePad.setAmplitude(level)
                    } else if (voiceSessionSource == VoiceSessionSource.SPACE_HOLD && ::voiceBanner.isInitialized) {
                        voiceBanner.setAmplitude(level)
                    }
                }

                override fun onPartial(text: String) {
                    val ic = targetInputConnection()
                    val displayText = if (text.isNotEmpty() && panguAutoSpaceAllowed()) {
                        AutoSpacing.plan(
                            beforeCursor = voiceBeforeCursor,
                            inserting = text,
                            afterCursor = "",
                            enabled = true,
                            sceneDisabled = activeFieldDecision.disableAutoSpace,
                        ).text
                    } else {
                        text
                    }
                    if (ic != null) {
                        streamingVoiceText.update(ic, displayText)
                    }
                    if (voiceSessionSource == VoiceSessionSource.SPACE_HOLD && ::voiceBanner.isInitialized) {
                        voiceBanner.updateState("正在聆听 · 上滑取消", preview = displayText)
                    }
                }

                override fun onFinal(text: String) {
                    val ic = targetInputConnection()
                    val finalPlan = if (text.isNotEmpty() && panguAutoSpaceAllowed()) {
                        AutoSpacing.plan(
                            beforeCursor = voiceBeforeCursor,
                            inserting = text,
                            afterCursor = voiceAfterCursor,
                            enabled = true,
                            sceneDisabled = activeFieldDecision.disableAutoSpace,
                        )
                    } else {
                        dev.yunluo.zheguang.core.AutoSpaceResult(text)
                    }
                    val committedText = finalPlan.text
                    if (ic != null && committedText.isNotEmpty()) {
                        streamingVoiceText.update(ic, committedText)
                    }
                    endVoiceUi()
                    if (committedText.isNotEmpty()) {
                        onVoiceFinalCommitted(committedText, rawText = text, autoSpacePlan = finalPlan)
                    } else {
                        recordVoiceCancel()
                    }
                }

                override fun onError(message: String) {
                    recordVoiceCancel()
                    endVoiceUi()
                    toast(message)
                }

                override fun onModelMissing() {
                    recordVoiceCancel()
                    endVoiceUi()
                    toast(
                        if (mode == SpeechEngineMode.ONLINE_API) {
                            "请先在语音设置中配置在线语音接口"
                        } else {
                            "请先下载离线语音模型"
                        },
                    )
                    openSettings(SettingsIntents.PAGE_VOICE)
                }
            },
        )
    }

    private fun updateSpaceVoiceCancelState(cancelPending: Boolean) {
        if (voiceSessionSource == VoiceSessionSource.SPACE_HOLD && ::voiceBanner.isInitialized) {
            voiceBanner.updateState(
                status = if (cancelPending) "松手取消语音" else "正在聆听 · 上滑取消",
                cancel = cancelPending,
            )
        }
    }

    private fun stopVoiceSession() {
        val source = voiceSessionSource
        if (source == VoiceSessionSource.NONE) return
        recordVoiceStop()
        SpeechEngineClient.stopListening()
        startVoiceUiWatchdog(source)
    }

    /** 引擎迟迟不给结果时把语音界面收掉；识别结果真到了照样上屏。 */
    private fun startVoiceUiWatchdog(source: VoiceSessionSource) {
        cancelVoiceUiWatchdog()
        val runnable = Runnable {
            voiceUiWatchdog = null
            if (voiceSessionSource != source) return@Runnable
            if (source == VoiceSessionSource.SPACE_HOLD) hideSpaceVoiceBanner()
            if (::voicePad.isInitialized) voicePad.setPhase(VoicePadView.Phase.IDLE)
        }
        voiceUiWatchdog = runnable
        val timeoutMs = if (activeVoicePolishEnabled) VOICE_UI_POLISH_TIMEOUT_MS else VOICE_UI_TIMEOUT_MS
        voiceUiHandler.postDelayed(runnable, timeoutMs)
    }

    private fun cancelVoiceUiWatchdog() {
        voiceUiWatchdog?.let { voiceUiHandler.removeCallbacks(it) }
        voiceUiWatchdog = null
    }

    private fun cancelVoiceSession() {
        cancelVoiceUiWatchdog()
        recordVoiceCancel()
        SpeechEngineClient.cancelListening()
        endVoiceUi()
    }

    private fun hideSpaceVoiceBanner() {
        if (::voiceBanner.isInitialized) {
            voiceBanner.reset()
            voiceBanner.visibility = View.GONE
        }
    }

    private fun endVoiceUi() {
        cancelVoiceUiWatchdog()
        voiceSessionSource = VoiceSessionSource.NONE
        streamingVoiceText.reset()
        hideSpaceVoiceBanner()
        if (::voicePad.isInitialized) {
            voicePad.setPhase(VoicePadView.Phase.IDLE)
        }
    }

    /**
     * 闭合「语音 → 打字」实时学习与上下文回流闭环：
     * 1) 喂入 `SessionTopicCache`、`recentChinese`、`ChineseAssociation`、`AppWords`、`EnglishLearned`；
     * 2) 立即刷新下一词联想预测并启动 `PostVoiceEditLearner` 观察窗口。
     */
    private fun onVoiceFinalCommitted(
        text: String,
        rawText: String = text,
        autoSpacePlan: dev.yunluo.zheguang.core.AutoSpaceResult = dev.yunluo.zheguang.core.AutoSpaceResult(text),
    ) {
        val nowUptime = SystemClock.uptimeMillis()
        lastImeCommitUptimeMs = nowUptime
        lastVoiceCommittedText = text
        lastVoiceCommittedAtMs = nowUptime
        clearRollbackState()
        if (autoSpacePlan.anySpaceAdded) {
            rollbackStack.push(
                RollbackAction.AutoSpace(
                    committedWord = rawText,
                    leadingSpaceAdded = autoSpacePlan.leadingSpaceAdded,
                    trailingSpaceAdded = autoSpacePlan.trailingSpaceAdded,
                    internalSpacesAdded = autoSpacePlan.internalSpacesAdded,
                    createdAtMs = nowUptime,
                ),
            )
        }
        recordVoiceCommit(text, nowUptime)

        val options = currentInputEditorInfo?.imeOptions ?: 0
        val noPersonalized = privateInput || activeFieldDecision.disableLearning ||
            (options and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        if (!noPersonalized) {
            val nowMs = System.currentTimeMillis()
            sessionTopicCache.recordCommit(text, nowMs = nowMs, privateInput = false)
            val tailHan = SessionContext.tailOf(text, maxChars = RERANKER_RECENT_CHINESE_CHARS)
            if (tailHan.isNotEmpty()) {
                recentChinese = (recentChinese + tailHan).takeLast(RERANKER_RECENT_CHINESE_CHARS)
                lastChineseText = tailHan.takeLast(minOf(4, tailHan.length))
                editorContext = null
                rerankerEditorContext = null
            }
            if (ZgSettings.learnUserInput(this)) {
                val pkg = currentInputEditorInfo?.packageName
                val assoc = chineseWordPairs()
                val hanRuns = Regex("[\\u4E00-\\u9FFF]{2,}").findAll(text).map { it.value }.toList()
                var prevRun: String? = null
                for (run in hanRuns) {
                    val piece = run.takeLast(minOf(4, run.length))
                    if (prevRun != null) {
                        if (assoc.recordAll(prevRun, prevRun, piece)) {
                            chinesePairsDirty = true
                            chinesePairsRevision++
                        }
                    }
                    if (!pkg.isNullOrBlank() && piece.length in 2..TypingStats.MAX_WORD_LENGTH) {
                        loadAppWords().recordWithCode(pkg, piece)
                        appWordsDirty = true
                        appWordsRevision++
                    }
                    prevRun = piece
                }
                for (match in Regex("[A-Za-z][A-Za-z0-9_+.#-]{1,23}").findAll(text)) {
                    val token = match.value
                    if (EnglishLearned.isPureEnglish(token)) learnEnglishWord(token)
                }
                schedulePairFlush()
            }
            if (chinese && !japanese && !cantonese && SentenceGuessEngine.supportedAbi()) {
                val warmCtx = rerankerContext(includePicked = false)
                if (warmCtx.isNotEmpty()) SentenceGuessEngine.warmContext(warmCtx)
            }
        }
        predictionsSuppressed = false
        updateCandidates()
    }

    /** 根据通讯录、用户词库、近期打字热度、个人上下词搭配与英文历史构建同音纠错器及热词表。 */
    private fun refreshVoiceCorrector() {
        val rulesText = ZgSettings.voiceCorrectionRules(this)
        val dictVersion = "${userDictRepository.version()}|${userDictRepository.ownStamp()}"
        val phrases = ZgSettings.quickPhrases(this)
        val hasContacts = VoiceContactsReader.hasPermission(this)
        val contactNames = if (hasContacts) VoiceContactsReader.readContactNames(this) else emptyList()
        val userFuzzy = if (ZgSettings.fuzzyPinyinEnabled(this)) {
            ZgSettings.fuzzyPinyinRules(this)
        } else {
            emptySet()
        }
        val pairsRev = chinesePairsRevision
        val engRev = englishLearnedRevision
        val recentCount = lastUsedSecMap.size
        val noLearn = learningDisabled
        val clipTexts = if (noLearn) emptyList() else {
            runCatching { clipboardRepository.items.take(5).mapNotNull { it.text } }.getOrDefault(emptyList())
        }
        val clipHotwords = VoiceHotwords.extractClipboardHotwords(clipTexts, maxCount = 12)
        val topicHotwords = if (noLearn) emptyList() else {
            sessionTopicCache.matchingTerms({ it.length in 2..8 }, limit = 12).map { it.word }
        }
        val combinedClipHotwords = (clipHotwords + topicHotwords).distinct().take(16)
        val currentAppWords = if (noLearn) emptyList() else {
            loadAppWords().top(currentInputEditorInfo?.packageName, limit = 20, minCount = 2)
        }
        val dynamicSig = "${combinedClipHotwords.hashCode()}|${currentAppWords.hashCode()}"
        val key = "$dictVersion|$recentCount|$pairsRev|$engRev|$hasContacts|${contactNames.size}|$rulesText|${phrases.size}|${userFuzzy.sorted().joinToString(",")}|$dynamicSig"
        if (key == cachedVoiceCorrectorKey) return

        val nowSec = System.currentTimeMillis() / 1000L
        val persistedRecent = userDictRepository.readLastUsedSec(nowSec)
        val lastUsedSec = HashMap<String, Long>(persistedRecent.size + lastUsedSecMap.size)
        lastUsedSec.putAll(persistedRecent)
        for ((w, ts) in lastUsedSecMap) {
            lastUsedSec.merge(w, ts) { a, b -> maxOf(a, b) }
        }

        val rules = VoiceCorrectionRules.parse(rulesText)
        val base = userDictRepository.baseEntries()
        val learned = userDictRepository.learnedEntries()
        val imported = userDictRepository.importedEntries()
        val englishEntries = loadEnglishLearned()
        val pairs = chineseWordPairs()

        // 优先级：1) 通讯录联系人人名；2) 用户手动词与快捷短语；3) 自学习历史词与导入用户词（同属批量层，按频次+余温竞争）
        val targets = ArrayList<VoiceDictCorrector.Target>(contactNames.size + base.size + phrases.size + 512)
        for (name in contactNames) {
            targets.add(VoiceDictCorrector.Target(name, "", VoiceDictCorrector.PRIORITY_CONTACT, 100))
        }
        for (e in base) {
            val score = VoiceHotwords.personalScore(e.count, lastUsedSec[e.word] ?: 0L, nowSec)
            targets.add(VoiceDictCorrector.Target(e.word, e.pinyin, VoiceDictCorrector.PRIORITY_MANUAL, e.count, score, false))
        }
        for (phrase in phrases) {
            if (phrase.text.length in 2..6) {
                val score = VoiceHotwords.personalScore(1, lastUsedSec[phrase.text] ?: 0L, nowSec)
                targets.add(VoiceDictCorrector.Target(phrase.text, "", VoiceDictCorrector.PRIORITY_IMPORTED, 1, score, false))
            }
        }

        val rankedLearned = learned.asSequence()
            .filter { e ->
                val ts = lastUsedSec[e.word] ?: 0L
                val recent = ts > 0L && (nowSec - ts) in -3600L..VoiceHotwords.RECENT_INCLUDE_WINDOW_SEC
                e.count >= 3 || (recent && e.count >= 1)
            }
            .map { e -> e to VoiceHotwords.personalScore(e.count, lastUsedSec[e.word] ?: 0L, nowSec) }
            .sortedWith(
                Comparator { a, b ->
                    val diff = b.second.compareTo(a.second)
                    if (diff != 0) diff else b.first.count.compareTo(a.first.count)
                },
            )
            .take(MAX_OOV_VOICE_TARGETS)
            .toList()
        for ((e, score) in rankedLearned) {
            targets.add(
                VoiceDictCorrector.Target(
                    word = e.word,
                    pinyin = e.pinyin,
                    priority = VoiceDictCorrector.PRIORITY_LEARNED,
                    count = e.count,
                    personalScore = score,
                    fromLearned = true,
                ),
            )
        }

        val learnedWordSet = rankedLearned.mapTo(HashSet(rankedLearned.size)) { it.first.word }
        val rankedImported = imported.asSequence()
            .filter { e -> e.count >= 1 && e.word !in learnedWordSet }
            .map { e -> e to VoiceHotwords.personalScore(e.count, lastUsedSec[e.word] ?: 0L, nowSec) }
            .sortedWith(
                Comparator { a, b ->
                    val diff = b.second.compareTo(a.second)
                    if (diff != 0) diff else b.first.count.compareTo(a.first.count)
                },
            )
            .take(MAX_OOV_VOICE_TARGETS)
            .toList()
        for ((e, score) in rankedImported) {
            targets.add(
                VoiceDictCorrector.Target(
                    word = e.word,
                    pinyin = e.pinyin,
                    priority = VoiceDictCorrector.PRIORITY_LEARNED,
                    count = e.count,
                    personalScore = score,
                    fromLearned = false,
                ),
            )
        }

        val fuzzyIds = userFuzzy.ifEmpty { DEFAULT_VOICE_FUZZY_IDS }
        val dictCorrector = VoiceDictCorrector.build(
            targets = targets,
            fuzzyIds = fuzzyIds,
            personalBigrams = { prev, next -> pairs.pairCount(prev, next) },
        )
        val englishCaseMap = VoiceCorrector.buildEnglishCaseMap(englishEntries)
        cachedVoiceCorrector = VoiceCorrector(dictCorrector, rules, englishCaseMap)
        cachedVoiceCorrectorKey = key
        val hotwordsVersion = "$dictVersion|$recentCount|$engRev|$hasContacts|${contactNames.size}|${phrases.size}|$dynamicSig"
        prepareVoiceHotwordsPath(
            contactNames = contactNames,
            base = base,
            phrases = phrases,
            learned = learned,
            imported = imported,
            lastUsedSec = lastUsedSec,
            englishEntries = englishEntries,
            clipboardWords = combinedClipHotwords,
            appWords = currentAppWords,
            nowSec = nowSec,
            version = hotwordsVersion,
        )
    }

    /** 确保词库纠错器与 X-ASR 热词清单已构建，并返回热词文件路径。 */
    private fun prepareVoiceHotwordsPath(): String {
        refreshVoiceCorrector()
        return cachedHotwordsPath
    }

    /** 为 X-ASR 写出中英混合热词清单（联系人 > 剪贴板/话题/应用热词 > 手动词 > 快捷短语 > 近期+高频个人词 > 英文专有词）。 */
    private fun prepareVoiceHotwordsPath(
        contactNames: List<String>,
        base: List<UserWordEntry>,
        phrases: List<QuickPhrase>,
        learned: List<UserWordEntry>,
        imported: List<UserWordEntry>,
        lastUsedSec: Map<String, Long>,
        englishEntries: List<EnglishLearned.Entry>,
        clipboardWords: List<String> = emptyList(),
        appWords: List<String> = emptyList(),
        nowSec: Long,
        version: String,
    ): String {
        if (version == cachedHotwordsVersion && cachedHotwordsPath.isNotEmpty()) {
            return cachedHotwordsPath
        }
        val words = VoiceHotwords.buildHotwordsList(
            contactNames = contactNames,
            manualEntries = base,
            quickPhrases = phrases.map { it.text },
            learnedEntries = learned,
            importedEntries = imported,
            lastUsedSec = lastUsedSec,
            englishEntries = englishEntries,
            nowSec = nowSec,
            maxWords = 200,
            clipboardWords = clipboardWords,
            appWords = appWords,
        )
        cachedHotwordsList = words

        val dir = File(filesDir, "speech").apply { mkdirs() }
        val hotwordsFile = File(dir, "hotwords.txt")
        val content = if (words.isEmpty()) "" else words.joinToString("\n") + "\n"
        val existing = if (hotwordsFile.isFile) runCatching { hotwordsFile.readText(Charsets.UTF_8) }.getOrNull() else null
        if (existing != content) {
            hotwordsFile.writeText(content, Charsets.UTF_8)
        }
        cachedHotwordsPath = if (content.isEmpty()) "" else hotwordsFile.absolutePath
        cachedHotwordsVersion = version
        return cachedHotwordsPath
    }

    /** 某个动作的占位键并集换算成输入视图里的矩形，没有这块占位键时为 null。 */
    private fun placeholderBounds(
        metrics: KeyboardMetrics,
        action: KeyAction,
        contentTop: Int,
        leftBase: Int,
    ): RectF? {
        val bounds = metrics.boundsOf(action) ?: return null
        return RectF(
            leftBase + bounds.left,
            contentTop + bounds.top,
            leftBase + bounds.right,
            contentTop + bounds.bottom,
        )
    }

    private fun applyColumnBounds(view: View, rect: RectF?) {
        if (view.visibility == View.GONE && rect == null) return
        (view.layoutParams as FrameLayout.LayoutParams).apply {
            width = rect?.let { (it.width()).toInt().coerceAtLeast(1) } ?: 0
            height = rect?.let { (it.height()).toInt().coerceAtLeast(1) } ?: 0
            leftMargin = rect?.left?.toInt() ?: 0
            topMargin = rect?.top?.toInt() ?: 0
        }
        view.requestLayout()
    }

    /** 九键字母页与数字页显示符号条；九键组字时这块让给音节选择器。 */
    private fun refreshPunctStrip() {
        if (!::punctStrip.isInitialized) return
        val params = punctStrip.layoutParams as FrameLayout.LayoutParams
        val onNumpad = page == Page.NUMBER
        val onNineLetters = punctColumnLayout && page == Page.LETTERS
        val visible = (onNineLetters || onNumpad) &&
            params.width > 0 && params.height > 0 &&
            keyboardView.visibility == View.VISIBLE &&
            !(::readingPanel.isInitialized && readingPanel.visibility == View.VISIBLE)
        if (!visible) {
            if (onNineLetters && (params.width <= 0 || params.height <= 0)) {
                Log.w(TAG, "标点条没有可用尺寸 ${params.width}x${params.height}")
            }
            punctStrip.visibility = View.GONE
            return
        }
        // 数字页与九键一样一屏 4 格，两边的格子大小才一致；
        // 九键分体时数字那半边的左列就是数学符号条，与数字页同一份表
        val numberColumn = onNumpad || appliedNineSplit != null
        punctStrip.bind(
            if (numberColumn) {
                QuickPunctuation.resolveNumpad(ZgSettings.numpadSymbols(this))
            } else {
                QuickPunctuation.resolveNine(ZgSettings.ninePunctuation(this))
            },
            adaptedSkin(),
            // 手写的符号列比九键左列高一截，按高度多摊几格
            if (inputMode == InputMode.HANDWRITING) {
                (params.height / (36 * resources.displayMetrics.density).toInt()).coerceIn(3, 6)
            } else {
                NinePunctStripView.DEFAULT_VISIBLE_CELLS
            },
        )
        punctStrip.visibility = View.VISIBLE
    }

    /** 刷新音节选择器，再让标点条按结果决定是否让出左列。 */
    private fun refreshReadingPanel() {
        refreshReadingPanelInternal()
        refreshPunctStrip()
    }

    /** 九键数字方案下按当前位置列出可选音节，按整体切分匹配度排序；一个音节都切不出来时收起。 */
    private fun refreshReadingPanelInternal() {
        if (!::readingPanel.isInitialized) return
        val params = readingPanel.layoutParams as FrameLayout.LayoutParams
        val fixed = nineFixed()
        val rest = nineRestDigits(composing.toString(), fixed)
        val visible = nineDigitMode() && page == Page.LETTERS &&
            params.width > 0 && params.height > 0 &&
            keyboardView.visibility == View.VISIBLE &&
            // 退格重出候选的挑拣态不给改编码：气泡那时也不露出来
            !recallPicking &&
            !(::panelHost.isInitialized && panelHost.isPanelVisible)
        val readings = if (visible) {
            val topAtSlot = topSpelling.split(PreeditText.SEPARATOR)
                .filter { it.isNotEmpty() }
                .getOrNull(fixed.size)
            NineKeySyllables.readings(
                rest = rest,
                fuzzy = fuzzyReadingIds,
                prevSyllable = fixed.lastOrNull()?.letters,
                bigram = SyllableBigram,
                topReading = topAtSlot,
            )
        } else {
            emptyList()
        }
        val location = IntArray(2)
        readingPanel.getLocationOnScreen(location)
        ZgTrace.on("reading") {
            "fixed=${fixed.map { it.letters }} rest='$rest' 屏幕=${location[0]},${location[1]} " +
                "可选=${readings.map { if (it.near) "≈${it.letters}" else it.letters }}"
        }
        if (readings.isEmpty()) {
            readingPanel.visibility = View.GONE
            return
        }
        readingPanel.bind(readings, adaptedSkin())
        readingPanel.visibility = View.VISIBLE
    }

    /** 已确认的九键音节；组字被清掉或数字删到前面去时，超出的部分在这里作废。 */
    private fun nineFixed(): List<NineKeySyllables.Reading> {        if (composition.fixed.isEmpty()) return composition.fixed
        val digits = composing.count { it != PreeditText.SEPARATOR[0] }
        var used = 0
        var keep = 0
        for (reading in composition.fixed) {
            if (used + reading.digits > digits) break
            used += reading.digits
            keep++
        }
        if (keep < composition.fixed.size) composition.fixed.subList(keep, composition.fixed.size).clear()
        return composition.fixed
    }

    /** 已确认音节之后还没定的编码：按数字位数截断，用户手动插的分词符跟着走。 */
    private fun nineRestDigits(input: String, fixed: List<NineKeySyllables.Reading>): String =
        SyllablePick.dropKeys(input, NineKeySyllables.digitCount(fixed), PreeditText.SEPARATOR[0])

    /** 已确认读音的拼写串（`cu'zhi`）；没有确认过音节时为空。 */
    private fun nineFixedChain(): String =
        composition.fixed.joinToString(PreeditText.SEPARATOR) { it.letters }

    /**
     * 确认一个音节：在它后面插硬边界，rime 的切分就固定下来。
     *
     * 近音读音按它对应的数字位数记，所以挑「lan」也能对上打出来的「nan」那三位数字。
     */
    private fun confirmNineSyllable(reading: NineKeySyllables.Reading) {
        if (reading.letters.isEmpty() || reading.digits <= 0) return
        val rest = nineRestDigits(composing.toString(), nineFixed())
        if (rest.count { it != PreeditText.SEPARATOR[0] } < reading.digits) return
        // 左栏可能是上一次渲染的列表：读音的编码对不上现在打出来的数字就作废（近音读音本来就对不上）
        val code = NineKeySyllables.code(reading.letters)
        if (!reading.near && code.isNotEmpty() && !rest.startsWith(code)) return
        composition.fixed.add(reading)
        updateCandidates()
    }

    /**
     * 符号条上屏：九键按当前语言转换标点，数字页是数学符号、原样提交。
     *
     * @param convert 是否走 [Punctuation.convert] 做中英文转换
     */
    private fun commitQuickPunctuation(mark: String, convert: Boolean = true) {
        // 被清空的项只是留白，点了什么都不做
        if (mark.isEmpty()) return
        dismissPredictions()
        val text = if (convert) Punctuation.convert(mark, chineseLike, japanese) else mark
        // 组字中只有大写字母留在气泡里，其余标点先把当前组字上屏再直接提交
        if (queueLiteral(text)) return
        val hadComposition = !composition.isEmpty
        if (!commitCompositionForText()) return
        // 标点直接提交给编辑器，rime 那边没有提交记录
        rimeEngine?.invalidatePredictions()
        recordCommit(mark)
        recordChineseText(mark)
        if (convert) {
            commitSmartPunctuationText(mark, hadComposition = hadComposition, desktopExtras = false)
        } else {
            commitPunctuationText(text, hadComposition)
        }
        updateCandidates()
        // 符号条插完就重算一次算式结果与英文自动大写
        scheduleFormulaPreview()
        scheduleEmailSuffixes()
        maybeAutoCapitalizeEnglish()
    }

    /** 把键盘背景与键区同步给调节浮层：遮罩铺满键盘背景，边框与手柄只描键区。 */
    private fun updateTuningBounds(
        left: Float,
        width: Float,
        keyTop: Float,
        keyHeight: Float,
        backgroundTop: Float,
        backgroundHeight: Float,
    ) {
        val overlay = tuneOverlay ?: return
        val dm = resources.displayMetrics
        val fullWidth = (window?.window?.decorView?.width?.takeIf { it > 0 } ?: dm.widthPixels).toFloat()
        (overlay.layoutParams as FrameLayout.LayoutParams).apply {
            this.width = fullWidth.toInt()
            this.height = backgroundHeight.toInt()
            leftMargin = 0
            topMargin = backgroundTop.toInt()
        }
        overlay.requestLayout()
        // 悬浮时遮罩只盖键盘本体，键盘周围的应用内容保持原亮度
        val floating = isFloatingMode()
        overlay.setFreeMove(floating)
        overlay.setOneHanded(if (isOneHandedMode()) ZgSettings.oneHandedRight(this) else null)
        val maskLeft = if (floating) left else 0f
        val maskRight = if (floating) left + width else fullWidth
        overlay.setMask(RectF(maskLeft, 0f, maskRight, backgroundHeight))
        val metrics = keyboardView.currentMetrics() ?: return
        val areaTop = keyTop - backgroundTop
        val areaBottom = areaTop + keyHeight
        // 悬浮键盘的键坐标相对键盘视图，浮层用的是屏幕坐标
        val keyOffset = if (floating) left else 0f
        // 调节框贴着实际键区走，工具条行铺满整宽，不能算进来。
        val tunable = metrics.keys.filter { !it.spec.isTool }
        val areas = if (metrics.isSplit) {
            val center = metrics.splitCenterPx
            val leftPart = tunable.filter { it.right <= center }
            val rightPart = tunable.filter { it.left >= center }
            listOf(
                RectF(
                    leftPart.minOfOrNull { it.left } ?: 0f,
                    areaTop,
                    leftPart.maxOfOrNull { it.right } ?: center,
                    areaBottom,
                ),
                RectF(
                    rightPart.minOfOrNull { it.left } ?: center,
                    areaTop,
                    rightPart.maxOfOrNull { it.right } ?: fullWidth,
                    areaBottom,
                ),
            )
        } else {
            listOf(
                RectF(
                    keyOffset + (tunable.minOfOrNull { it.left } ?: 0f),
                    areaTop,
                    keyOffset + (tunable.maxOfOrNull { it.right } ?: width),
                    areaBottom,
                ),
            )
        }
        overlay.setAreas(areas)
    }

    override fun onKey(spec: KeySpec) {
        lastKeyAt = SystemClock.elapsedRealtime()
        // 正在写字：另外的手指或手掌按到任何键都不算数
        if (handwritingBlocksKey(spec)) return
        pendingSpace = null
        // 又打字了，上一次删除就不该再撤销回来；退格自己往后累积
        if (spec.action != KeyAction.BACKSPACE) deleteUndo = null
        // 又打字了，刚上屏那几个字的「退格重出候选」也不再作数
        if (spec.action != KeyAction.BACKSPACE) recallSteps = emptyList()
        // 重出候选的挑拣态：除了空格上屏第一条，按别的键都先把这一行候选收起来
        if (recallPicking && spec.action != KeyAction.SPACE && spec.action != KeyAction.BACKSPACE) {
            cancelRecallPicking()
        }
        // 非退格、非继续组字与非标点提交类动作不再等待退格刚上屏的首位词
        if (spec.action != KeyAction.BACKSPACE &&
            spec.action != KeyAction.TEXT &&
            spec.action != KeyAction.SPACE &&
            spec.action != KeyAction.SHIFT &&
            spec.action != KeyAction.COMMA &&
            spec.action != KeyAction.PERIOD &&
            spec.action != KeyAction.DIGIT &&
            spec.action != KeyAction.ENTER &&
            spec.action != KeyAction.SEND
        ) {
            backspaceDemote.clearPending()
        }
        ZgTrace.on("key") { "${spec.label}/${spec.action} composing=$composing mode=$inputMode" }
        // 手写先过一层：有笔迹时功能键等识别完再执行，别让空格与退格先打到 rime
        if (handleHandwritingKey(spec)) return
        // 英文滑行备选行还在时：按退格整词撤回刚滑出的词，按别的键收起备选行
        if (englishGlideFixWord.isNotEmpty() && composing.isEmpty()) {
            if (spec.action == KeyAction.BACKSPACE) {
                undoEnglishGlideFix()
                return
            }
            val startsComp = spec.action == KeyAction.TEXT && english && englishWordMode &&
                spec.text.length == 1 && (spec.text[0] in 'a'..'z' || spec.text[0] in 'A'..'Z')
            clearEnglishGlideFix(refresh = !startsComp)
        }
        val keepsPanel = spec.action == KeyAction.TOOL_SHORTCUT && spec.toolId in PANEL_TOOL_IDS
        if (::panelHost.isInitialized && panelHost.isPanelVisible && !keepsPanel) {
            panelHost.hide()
        }
        // 联想候选显示时，空格按设置上屏第一条，其余按键先收起联想
        if (predictions.isNotEmpty()) {
            if (spec.action == KeyAction.SPACE && ZgSettings.predictionSpaceEnabled(this)) {
                predictions.firstOrNull()?.let { commitPrediction(it) }
                return
            }
            // TEXT 键接下来会进入组字，handleText 自己会刷新候选；这里再刷一次会重排两遍键盘
            val startsComposition = spec.action == KeyAction.TEXT && when {
                japanese -> spec.text.length == 1 &&
                    (spec.text[0] in 'a'..'z' || spec.text[0] in 'A'..'Z')
                english && englishWordMode -> spec.text.length == 1 &&
                    (spec.text[0] in 'a'..'z' || spec.text[0] in 'A'..'Z')
                chinese && shiftState == ShiftState.OFF -> spec.text.length == 1 &&
                    (spec.text[0].isLetter() ||
                        (inputMode == InputMode.NINE && page != Page.NUMBER && spec.text[0] in '2'..'9') ||
                        // 字形输入的注音键里有数字与标点，笔画是 hspnz
                        (shapeInput && spec.text[0] in shapeAlphabet()))
                else -> false
            }
            dismissPredictions(refresh = !startsComposition)
        }
        // 剪贴板建议碰到任何按键就收起
        dismissPasteSuggestion()
        when (spec.action) {
            KeyAction.TEXT -> handleText(spec.text)

            // 数字键盘半边的数字：先把当前组字上屏再直接提交数字
            KeyAction.DIGIT -> if (!queueLiteral(spec.text)) commitAfterComposition(spec.text)

            KeyAction.SHIFT -> handleShift()

            // 占位键由 NinePunctStripView 负责，键面自己不做任何事
            KeyAction.QUICK_PUNCT -> Unit

            // 手写区 / 语音区由盖在上面的独立视图负责，占位键本身不响应
            KeyAction.HANDWRITING, KeyAction.VOICE_PAD -> Unit

            KeyAction.BACKSPACE -> handleBackspace()

            KeyAction.ENTER, KeyAction.SEND -> handleReturn()

            KeyAction.SPACE -> {
                if (formulaPreview != null || beforeCursorSmartPreview != null) {
                    // 算式或智能转换的实时结果摆在候选栏里，空格跟上屏第一条候选一样把它上屏
                    commitFormulaPreview()
                } else if (japanese && composing.isNotEmpty()) {
                    cycleJapaneseConversion()
                } else if (composing.isEmpty() && !composition.isEmpty) {
                    // 分词定过字、还没打下一段，或者只剩攒下的原文：空格把它们上屏
                    commitCompositionNow()
                } else if (zhuyinFirstTone()) {
                    // 注音的空格是「一聲」：标完声调先不出字，再按一次空格或点候选才上屏
                    markZhuyinFirstTone()
                } else if (composing.isNotEmpty()) {
                    if (waitForFirstCandidate()) return
                    commitWord(candidates.firstOrNull() ?: rawCompositionText())
                    // 英文单词模式空格上屏候选后顺带补一个空格（若盘古自动空格已补尾空格则不重复补）
                    if (english && englishWordMode && composing.isEmpty()) {
                        val alreadyTrailingSpace = (rollbackStack.peek() as? RollbackAction.AutoSpace)?.trailingSpaceAdded == true
                        if (!alreadyTrailingSpace) {
                            // 补的空格只用来断句，不记进词对
                            recordChineseText(" ")
                            targetInputConnection()?.commitText(" ", 1)
                            lastAutoEnglishSpace = true
                            lastEnglishSpaceAtMs = SystemClock.uptimeMillis()
                            lastImeCommitUptimeMs = lastEnglishSpaceAtMs
                            backspaceDemote.appendTrailing(" ")
                        }
                    }
                } else {
                    // 空格直接上屏只用来断句，不记进词对；但之前逐键直出的纯英文词在这里结算学习
                    directEnglishTracker.flush()?.let { learnEnglishWord(it) }
                    val nowMs = SystemClock.uptimeMillis()
                    val conn = targetInputConnection()
                    val doubleSpace = if (english && !privateInput && !activeFieldDecision.disableAutoSpace && conn != null) {
                        val before = runCatching { conn.getTextBeforeCursor(4, 0) }.getOrNull()?.toString().orEmpty()
                        EnglishFluency.tryDoubleSpacePeriod(
                            beforeCursor = before,
                            elapsedSincePrevSpaceMs = if (lastEnglishSpaceAtMs > 0L) nowMs - lastEnglishSpaceAtMs else -1L,
                            nowMs = nowMs,
                            enabled = true,
                        )
                    } else {
                        null
                    }
                    if (doubleSpace != null && conn != null) {
                        markHostEdit()
                        lastImeCommitUptimeMs = nowMs
                        conn.beginBatchEdit()
                        try {
                            if (doubleSpace.deleteBefore > 0) conn.deleteSurroundingText(doubleSpace.deleteBefore, 0)
                            conn.commitText(doubleSpace.insertText, 1)
                        } finally {
                            conn.endBatchEdit()
                        }
                        rollbackStack.push(doubleSpace.rollback)
                        lastEnglishSpaceAtMs = 0L
                        lastAutoEnglishSpace = false
                        recordChineseText(". ")
                        backspaceDemote.onNonTopCommit()
                        maybeAutoCapitalizeEnglish()
                    } else {
                        clearRollbackState()
                        markHostEdit()
                        lastImeCommitUptimeMs = nowMs
                        recordChineseText(" ")
                        backspaceDemote.onNonTopCommit()
                        conn?.commitText(" ", 1)
                        lastAutoEnglishSpace = false
                        lastEnglishSpaceAtMs = if (english) nowMs else 0L
                        maybeAutoCapitalizeEnglish()
                    }
                }
            }

            KeyAction.LANGUAGE -> cycleLanguage()

            // 九键的 1 键「分词」跟 26 键的分词键一样插入音节分隔符
            KeyAction.SEGMENT -> handleSeparator()

            KeyAction.SEPARATOR -> handleSeparator()

            KeyAction.RETRY -> {
                composition.clearAll()
                strokePanelFilterIndex = 0
                candidates = emptyList()
                updateCandidates()
            }

            KeyAction.SYMBOLS -> {
                if (page == Page.PUNCTUATION) hidePage() else showPunctuation()
            }

            KeyAction.COMMA -> commitPunctuation(
                when {
                    japanese -> "、"
                    chinese -> "，"
                    else -> ","
                },
            )

            KeyAction.PERIOD -> commitPunctuation(if (japanese || chinese) "。" else ".")

            KeyAction.TOOL_LAYOUT -> showToolMenu()

            // 工具栏入口与工具菜单走同一套动作
            KeyAction.TOOL_SHORTCUT -> {
                val center = pressedKeyCenter()
                handleToolAction(spec.toolId, center[0], center[1])
            }

            KeyAction.TOOL_SPLIT -> {
                forceSplit = !forceSplit
                rebuildLayout()
            }

            // 九键分体形态中缝里的切换键：数字键盘与九格互换左右
            KeyAction.SPLIT_SWAP -> toggleNineSplitSide()

            KeyAction.NUMPAD -> {
                // 换页要丢掉还没定的编码，但已经挑好的字得先上屏
                commitPickedOnly()
                page = if (page == Page.NUMBER) Page.LETTERS else Page.NUMBER
                composition.clearAll()
                candidates = emptyList()
                rebuildLayout()
                scheduleFormulaPreview()
                scheduleEmailSuffixes()
            }

            KeyAction.HIDE -> requestHideSelf(0)
        }
        // 数字页上算式随每次按键变化，落定后重算候选栏里那条结果
        scheduleFormulaPreview()
        scheduleEmailSuffixes()
    }

    override fun onKeyFlick(spec: KeySpec, direction: KeyFlick) {
        lastKeyAt = SystemClock.elapsedRealtime()
        dismissPasteSuggestion()
        dismissPredictions()
        if (spec.action == KeyAction.BACKSPACE) {
            when (direction) {
                KeyFlick.UP -> quickClearInput()
                KeyFlick.DOWN -> undoDelete()
            }
            return
        }
        val raw = if (direction == KeyFlick.UP) spec.swipeUp else spec.swipeDown
        commitQuickPunctuation(raw)
    }

    /** 快捷标点（上下滑或长按气泡选中）经上下文智能标点解析后上屏。 */
    private fun commitQuickPunctuation(raw: String) {
        lastKeyAt = SystemClock.elapsedRealtime()
        dismissPasteSuggestion()
        dismissPredictions()
        clearEnglishGlideFix(refresh = false)
        if (raw.isEmpty()) return
        val value = Punctuation.convert(raw, chineseLike, japanese)
        if (value.isEmpty()) return
        // 组字中只有大写字母留在气泡里；滑出来的符号先把当前组字上屏再走智能标点提交
        if (queueLiteral(value)) return
        if (recallPicking) cancelRecallPicking()
        val hadComposition = !composition.isEmpty
        if (!commitCompositionForText()) return
        val committedText = commitSmartPunctuationText(raw, hadComposition = hadComposition, desktopExtras = false)
        if (hadComposition) {
            backspaceDemote.appendTrailing(committedText)
        } else {
            backspaceDemote.onNonTopCommit()
            recallDemoteWord = null
        }
        recordCommit(committedText)
        recordChineseText(committedText)
        recordEnglishWord(committedText)
        if (!hadComposition) {
            directEnglishTracker.onText(committedText)?.let { learnEnglishWord(it) }
        } else {
            directEnglishTracker.reset()
        }
        rimeEngine?.invalidatePredictions()
        if (hadComposition) updateCandidates()
        scheduleFormulaPreview()
        scheduleEmailSuffixes()
        maybeAutoCapitalizeEnglish()
    }

    override fun onKeyTap(spec: KeySpec) {
        onKey(spec)
    }

    override fun onGlideTypingStart() {
        if (!glideTypingActive) return
        lastKeyAt = SystemClock.elapsedRealtime()
        deleteUndo = null
        recallSteps = emptyList()
        if (recallPicking) cancelRecallPicking()
        dismissPasteSuggestion()
        if (::panelHost.isInitialized && panelHost.isPanelVisible) panelHost.hide()
        if (chinese && !japanese && !cantonese && !shapeInput) {
            glideSessionActive = true
            glideBaseComposing = composing.toString()
            glideBaseVariants = if (glideVariantsInput == glideBaseComposing) glideVariants else emptyList()
        }
    }

    override fun onGlideTypingMove(points: List<GlidePoint>, metrics: KeyboardMetrics) {
        if (!glideTypingActive) return
        if (chinese && !japanese && !cantonese && !shapeInput) {
            if (!glideSessionActive) {
                glideSessionActive = true
                glideBaseComposing = composing.toString()
                glideBaseVariants = if (glideVariantsInput == glideBaseComposing) glideVariants else emptyList()
            }
            handleChineseGlide(points, metrics, live = true)
        }
    }

    override fun onGlideTyping(points: List<GlidePoint>, metrics: KeyboardMetrics) {
        if (!glideTypingActive) {
            glideSessionActive = false
            return
        }
        lastKeyAt = SystemClock.elapsedRealtime()
        deleteUndo = null
        recallSteps = emptyList()
        if (recallPicking) cancelRecallPicking()
        dismissPasteSuggestion()
        if (::panelHost.isInitialized && panelHost.isPanelVisible) panelHost.hide()

        if (english) {
            glideSessionActive = false
            handleEnglishGlide(points, metrics)
        } else if (chinese && !japanese && !cantonese && !shapeInput) {
            if (!glideSessionActive) {
                glideBaseComposing = composing.toString()
                glideBaseVariants = if (glideVariantsInput == glideBaseComposing) glideVariants else emptyList()
            }
            glideSessionActive = false
            handleChineseGlide(points, metrics, live = false)
        } else {
            glideSessionActive = false
        }
    }

    override fun onGlideTypingCancel() {
        if (!glideSessionActive) return
        glideSessionActive = false
        composing.setLength(0)
        composing.append(glideBaseComposing)
        glideVariants = glideBaseVariants
        glideVariantsInput = glideBaseComposing
        updateCandidates()
    }

    private fun handleEnglishGlide(points: List<GlidePoint>, metrics: KeyboardMetrics) {
        val keys = GlideTrail.letterKeys(metrics)
        val trail = GlideTrail.analyze(points, keys) ?: return
        if (!composition.isEmpty) {
            commitCompositionNow()
        }
        clearEnglishGlideFix(refresh = false)
        dismissPredictions(refresh = false)
        if (!englishDictionaryReady) {
            warmUpEnglishDictionary()
            return
        }
        val learned = lastEnglishWord?.let { englishWordPairs().candidatesWithCounts(it) }.orEmpty()
        val rawWords = EnglishGlideDecoder.decode(
            trail = trail,
            dictionary = englishDictionary,
            bigram = englishBigram,
            previousWord = lastEnglishWord,
            learnedNext = learned,
            learnedWords = englishLearnedWithCounts(),
        )
        if (rawWords.isEmpty()) return
        val formatted = when (shiftState) {
            ShiftState.LOCK -> rawWords.map { it.uppercase(Locale.ROOT) }
            ShiftState.ONCE -> rawWords.map { it.replaceFirstChar { ch -> ch.titlecase(Locale.ROOT) } }
            ShiftState.OFF -> rawWords
        }
        val resetShift = shiftState == ShiftState.ONCE
        if (resetShift) shiftState = ShiftState.OFF

        val connection = targetInputConnection() ?: return
        val before16 = runCatching { connection.getTextBeforeCursor(16, 0) }.getOrNull()?.toString().orEmpty()
        val after4 = if (panguAutoSpaceAllowed()) {
            runCatching { connection.getTextAfterCursor(4, 0) }.getOrNull()?.toString().orEmpty()
        } else {
            ""
        }
        val bestWord = formatted.first()
        val englishNeedsLeading = before16.isNotEmpty() &&
            (before16.last() in 'a'..'z' || before16.last() in 'A'..'Z' ||
                before16.last() in '0'..'9' || before16.last() in "),.!?;:]}")
        val panguPlan = if (panguAutoSpaceAllowed()) {
            AutoSpacing.plan(
                beforeCursor = before16,
                inserting = bestWord,
                afterCursor = after4,
                enabled = true,
                sceneDisabled = activeFieldDecision.disableAutoSpace,
            )
        } else {
            dev.yunluo.zheguang.core.AutoSpaceResult(bestWord)
        }
        val needsLeading = englishNeedsLeading || panguPlan.leadingSpaceAdded
        val needsTrailing = panguPlan.trailingSpaceAdded
        val committedText = buildString(bestWord.length + 2) {
            if (needsLeading) append(' ')
            append(bestWord)
            if (needsTrailing) append(' ')
        }
        if (!connection.commitText(committedText, 1)) return

        englishGlideFixWord = bestWord
        englishGlideLeadingSpace = needsLeading
        englishGlideTrailingSpace = needsTrailing
        englishGlideCandidates = formatted
        val glideCommittedAt = SystemClock.uptimeMillis()
        lastImeCommitUptimeMs = glideCommittedAt
        rollbackStack.push(
            RollbackAction.GlideCommit(
                committedText = bestWord,
                leadingSpace = needsLeading,
                trailingSpace = needsTrailing,
                createdAtMs = glideCommittedAt,
            ),
        )
        backspaceDemote.onNonTopCommit()
        recallDemoteWord = null
        recordCommit(bestWord, asWord = true)
        recordEnglishWord(bestWord)
        learnEnglishWord(bestWord)
        directEnglishTracker.reset()
        updateCandidates()
        if (resetShift) rebuildLayout()
    }

    private fun replaceEnglishGlideFix(word: String) {
        val connection = targetInputConnection() ?: return
        val previous = englishGlideFixWord
        if (previous.isEmpty()) return
        val leading = englishGlideLeadingSpace
        val trailing = englishGlideTrailingSpace
        if (word != previous) {
            val deleteLen = previous.length + (if (leading) 1 else 0) + (if (trailing) 1 else 0)
            val replacement = buildString(word.length + 2) {
                if (leading) append(' ')
                append(word)
                if (trailing) append(' ')
            }
            connection.beginBatchEdit()
            try {
                connection.deleteSurroundingText(deleteLen, 0)
                connection.commitText(replacement, 1)
            } finally {
                connection.endBatchEdit()
            }
            lastEnglishWord = word
            learnEnglishWord(word)
        }
        clearEnglishGlideFix()
    }

    private fun undoEnglishGlideFix() {
        val connection = targetInputConnection()
        val previous = englishGlideFixWord
        val leading = englishGlideLeadingSpace
        val trailing = englishGlideTrailingSpace
        clearEnglishGlideFix(refresh = false)
        if (connection != null && previous.isNotEmpty()) {
            val deleteLen = previous.length + (if (leading) 1 else 0) + (if (trailing) 1 else 0)
            connection.deleteSurroundingText(deleteLen, 0)
            lastEnglishWord = null
        }
        updateCandidates()
    }

    private fun clearEnglishGlideFix(refresh: Boolean = true) {
        if (englishGlideFixWord.isEmpty() && englishGlideCandidates.isEmpty()) return
        englishGlideFixWord = ""
        englishGlideLeadingSpace = false
        englishGlideTrailingSpace = false
        englishGlideCandidates = emptyList()
        if (refresh && ::candidateBar.isInitialized) updateCandidates()
    }

    private fun handleChineseGlide(points: List<GlidePoint>, metrics: KeyboardMetrics, live: Boolean) {
        val engine = activeEngine() as? RimeEngine
        val weightLookup: (String) -> Int = { code -> engine?.codeWeight(code) ?: 0 }
        val decoded = when (inputMode) {
            InputMode.NINE -> {
                val keys = GlideTrail.nineKeys(metrics)
                val trail = GlideTrail.analyze(points, keys) ?: return
                NineKeyGlideDecoder.decode(trail, weightOf = weightLookup)
            }
            InputMode.FULL -> {
                val keys = GlideTrail.letterKeys(metrics)
                val trail = GlideTrail.analyze(points, keys) ?: return
                PinyinGlideDecoder.decode(trail, weightOf = weightLookup)
            }
            else -> {
                val keys = GlideTrail.letterKeys(metrics)
                val trail = GlideTrail.analyze(points, keys) ?: return
                DoublePinyinGlideDecoder.decode(trail, pinyinEngineScheme(), weightOf = weightLookup)
            }
        }
        if (decoded.isEmpty()) return
        val prefix = glideBaseComposing
        val bestCode = decoded.first().input
        val nextInput = prefix + bestCode
        // 实时滑行中若解码出的最佳编码与当前显示一致，跳过重复刷新
        if (live && composing.toString() == nextInput) return

        dismissPredictions(refresh = false)
        if (prefix.isEmpty() && composing.isEmpty() && !(shapeInput && composition.picked.isNotEmpty())) {
            clearPicked()
        }
        backspaceDemote.onComposingInput()
        composing.setLength(0)
        composing.append(nextInput)
        glideVariants = if (prefix.isEmpty()) {
            decoded
        } else if (glideBaseVariants.isNotEmpty()) {
            val combined = ArrayList<InputVariant>(8)
            val seen = HashSet<String>(8)
            for (p in glideBaseVariants.take(3)) {
                for (v in decoded.take(3)) {
                    val code = p.input + v.input
                    if (seen.add(code)) {
                        combined.add(InputVariant(code, p.penalty + v.penalty))
                    }
                }
            }
            combined.sortedBy { it.penalty }.take(6)
        } else {
            decoded.map { InputVariant(prefix + it.input, it.penalty) }
        }
        glideVariantsInput = nextInput
        val resetShift = !live && shiftState == ShiftState.ONCE
        if (resetShift) shiftState = ShiftState.OFF
        updateCandidates()
        if (resetShift) rebuildLayout()
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        languageDownloadJob?.cancel()
        pendingSpace = null
        clearPredictionRow()
        // 换了输入框才作废气泡、抬会话代次：同一个框重起时气泡可能正是刚下发的那批，
        // 这时候清掉会把刚拿到的填充建议一起丢掉，系统也不会再发一次
        val fieldKey = inlineFieldKeyOf(attribute)
        if (fieldKey != inlineFieldKey) {
            inlineFieldKey = fieldKey
            inlineDismissed = false
            discardInlineChips()
        }
        if (!restarting) {
            // 临时换出的屏幕键盘只管当前这个输入框；上一个框没落地的唤起请求也作废
            softKeyboardRequested = false
            hardwareShowPending = false
            // 换了个输入框，上一个框删掉的文字不能撤销到别处去
            deleteUndo = null
            recallDemoteWord = null
            backspaceDemote.reset()
            // 换了输入框，联想不跨框沿用上一个框的上下文
            clearPredictionContext()
            // 上一个框的选区与选择模式同样不作数
            editSelecting = false
            editSelectAnchor = -1
            editorSelectionStart = -1
            editorSelectionEnd = -1
            // 换了输入框，上一个框里的算式不算数
            formulaPreview = null
            beforeCursorSmartPreview = null
            clearRollbackState()
            lastAutoEnglishSpace = false
            lastEnglishSpaceAtMs = 0L
            emailSuffixMatch = null
            emailSuffixDismissedKey = null
            emailSuffixBeforeKey = null
            // 键盘没收起就切到另一个输入框（如表单点下一个）时，收掉旧翻译栏并清掉其状态，别去碰新框连接
            if (translateBarOpen) {
                closeTranslateBar(commitWritten = false, rebuild = true, touchHost = false)
            }
            if (clipboardSearchOpen) {
                closeClipboardSearch(rebuild = true)
            }
            if (inputViewShown) {
                dismissInputOverlays(animated = false)
            }
        }
        // 换了输入框，实体键盘模式按这个框重新判定
        if (refreshHardwareMode()) rebuildLayout("实体键盘", immediate = false)
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (oldSelStart != newSelStart || oldSelEnd != newSelEnd) pendingSpace = null
        if (clipboardSearchOpen && clipboardSearchFocused) {
            return
        }
        if (translateBarOpen && translateBarFocused) {
            if (liveTranslate.userMovedHostCaret(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd) &&
                !(newSelStart == 0 && newSelEnd == 0 && hostFieldEmpty())
            ) {
                setTranslateBarFocus(false)
                dismissInputOverlays(animated = true)
            }
            return
        }
        val now = SystemClock.uptimeMillis()
        if (HostInputDismissPolicy.shouldDismissOnSelectionChange(
                oldSelStart = oldSelStart,
                oldSelEnd = oldSelEnd,
                newSelStart = newSelStart,
                newSelEnd = newSelEnd,
                candidatesStart = candidatesStart,
                candidatesEnd = candidatesEnd,
                hasDismissibleOverlay = hasSelectionDismissibleOverlay(),
                sinceOverlayOpenedMs = if (lastOverlayOpenedAt > 0L) now - lastOverlayOpenedAt else -1L,
                sinceHostEditMs = if (lastHostEditAt > 0L) now - lastHostEditAt else -1L,
            )
        ) {
            dismissInputOverlays(animated = true)
        }
        editorSelectionStart = newSelStart
        editorSelectionEnd = newSelEnd
        val selectionNow = SystemClock.uptimeMillis()
        // 用户主动挪动光标或框选文本时清空撤销栈，防止退格按旧字符数误删别处文字
        if ((oldSelStart != newSelStart || oldSelEnd != newSelEnd) &&
            (newSelStart != newSelEnd || lastImeCommitUptimeMs <= 0L || selectionNow - lastImeCommitUptimeMs > 200L)
        ) {
            clearRollbackState()
            lastAutoEnglishSpace = false
            lastEnglishSpaceAtMs = 0L
        }
        // 手写的组字预览被应用那边结束了（点了别处、输入框重置）：预览字撤掉，别当正文留在框里
        if (handwritingPreviewFresh) {
            handwritingPreviewFresh = false
        } else if (handwritingPreview.isNotEmpty() && candidatesEnd <= candidatesStart) {
            abandonHandwritingPreview()
        }
        // 输入框里的文字变了（含退格、外部粘贴），数字页的算式结果要跟着重算
        scheduleFormulaPreview()
        scheduleEmailSuffixes()
        // 实体键盘的英文看不到上屏动作，靠光标变化把词与词对补学回来
        syncEnglishEditorWords()
        // 输入框里的文字变了，联想的上文跟着补读一次（节流在函数里）
        refreshEditorContext()
        // 面板开着才刷新按钮，打字时不在这条路上多做活
        if (::panelHost.isInitialized && panelHost.currentKey == PANEL_TEXT_EDIT) {
            textEditPanel?.setSelectionActive(newSelStart != newSelEnd)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        pendingSpace = null
        predictionRow?.job?.cancel()
        lastKeyAt = SystemClock.elapsedRealtime()
        if (handleHardwareKeyDown(keyCode, event)) {
            hardwareConsumedKeys.add(keyCode)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (hardwareConsumedKeys.remove(keyCode)) return true
        if (isShiftKey(keyCode)) {
            val tap = hardwareShiftArmed && hardwareBar &&
                event.eventTime - event.downTime < HARDWARE_SHIFT_TAP_MS
            hardwareShiftArmed = false
            // Shift 抬起照样交给应用，它要靠这一下复位自己的修饰键状态
            if (tap) toggleHardwareLanguage()
        }
        return super.onKeyUp(keyCode, event)
    }

    /** 系统报告接着实体全键盘，并且键盘没被合上。 */
    private fun hardwareKeyboardAttached(): Boolean {
        val config = resources.configuration
        return config.keyboard == Configuration.KEYBOARD_QWERTY &&
            config.hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_YES
    }

    /** 当前输入框适合用实体键盘组字：普通文本框，不是密码、数字或终端这类原始按键框。 */
    private fun editorTakesComposition(): Boolean {
        val type = currentInputEditorInfo?.inputType ?: return false
        if (type and EditorInfo.TYPE_MASK_CLASS != EditorInfo.TYPE_CLASS_TEXT) return false
        return !isPrivateInputType(type)
    }

    /** 接着实体键盘、开着候选栏模式、当前输入框也适用。 */
    private fun hardwareBarAllowed(): Boolean =
        hardwareKeyboardAttached() && editorTakesComposition() && ZgSettings.hardwareKeyboardBarEnabled(this)

    /** 现在该显示实体键盘候选栏（没有临时换回屏幕键盘）。 */
    private fun hardwareBarWanted(): Boolean = hardwareBarAllowed() && !softKeyboardRequested

    /**
     * 按当前状态进出实体键盘模式；变了返回 true，由调用方重排。
     *
     * [commitComposition] 为 true 时用户正在打的编码先按原文上屏，不随换模式丢掉。
     */
    private fun refreshHardwareMode(commitComposition: Boolean = false): Boolean {
        val next = hardwareBarWanted()
        if (next == hardwareBar) return false
        if (commitComposition && !composition.isEmpty) commitRawInput()
        hardwareBar = next
        ZgTrace.on("hardware") { "实体键盘候选栏=$next" }
        if (!next) stopHardwareCursorUpdates()
        // 进实体键盘模式就没有候选栏那一行了，气泡连同远端 surface 一起摘掉
        discardInlineChips()
        composition.clearAll()
        composition.fixed.clear()
        candidates = emptyList()
        predictions = emptyList()
        correctedCacheKey = ""
        shiftState = ShiftState.OFF
        hardwareConsumedKeys.clear()
        hardwareShiftArmed = false
        if (::keyboardView.isInitialized) {
            if (page != Page.LETTERS) hidePage()
            panelHost.hide(animated = false)
        }
        dropTuningOverlay()
        dismissLanguagePicker(animated = false)
        resetRimeIfReady()
        // 九键与 26 键之间换方案、引擎跟着切
        applyModeFromSettings()
        return true
    }

    /** 实体键盘模式的布局：收起键盘本体与浮层，输入视图只剩候选栏。 */
    private fun layoutHardwareBar() {
        val dm = resources.displayMetrics
        surface.visibility = View.GONE
        preeditView.visibility = View.GONE
        if (::guessBubbleView.isInitialized) guessBubbleView.hideGuess()
        punctStrip.visibility = View.GONE
        readingPanel.visibility = View.GONE
        floatingRect = null
        updateFloatingTouch()
        hardwareBarFloating = ZgSettings.hardwareKeyboardBarFloating(this)
        val windowWidth = windowWidthPx(dm)
        lastWindowWidthPx = windowWidth
        val width = layoutWidthPx(windowWidth, dm)
        val params = hardwareBarView.layoutParams as FrameLayout.LayoutParams
        if (hardwareBarFloating) {
            // 悬浮时窗口撑满整屏，候选栏按光标位置落位，宽度跟着有没有候选变
            (windowSpacer.layoutParams as FrameLayout.LayoutParams).height = floatingWindowHeightPx(dm)
            hardwareBarView.setBottomInset(0)
            hardwareBarView.setFloating(true)
            val margin = (HARDWARE_FLOAT_MARGIN_DP * dm.density).toInt()
            hardwareFloatWidth = minOf(width - margin * 2, (HARDWARE_FLOAT_MAX_WIDTH_DP * dm.density).toInt())
                .coerceAtLeast(1)
            params.width = hardwareFloatWidth
            params.height = FrameLayout.LayoutParams.WRAP_CONTENT
            hardwareBarView.visibility = View.VISIBLE
            requestHardwareCursorUpdates()
        } else {
            stopHardwareCursorUpdates()
            (windowSpacer.layoutParams as FrameLayout.LayoutParams).height = 0
            hardwareBarView.setBottomInset(navBarHeight)
            hardwareBarView.setFloating(false)
            hardwareBarView.setCompact(false)
            params.width = FrameLayout.LayoutParams.MATCH_PARENT
            params.height = FrameLayout.LayoutParams.WRAP_CONTENT
            params.leftMargin = 0
            params.topMargin = 0
            hardwareBarView.visibility = View.VISIBLE
        }
        hardwareBarView.layoutParams = params
        hardwareBarView.setSkin(currentSkin())
        hardwareBarView.setLanguageLabel(language.pairLabel)
        correctionNeighbors = hardwareCorrectionNeighbors(width, dm.density)
        positionHardwareBar()
        updateCandidates()
    }

    /** 请编辑器持续报告光标位置，悬浮候选栏跟着它走。 */
    private fun requestHardwareCursorUpdates() {
        val connection = currentInputConnection ?: return
        val ok = runCatching {
            connection.requestCursorUpdates(
                InputConnection.CURSOR_UPDATE_IMMEDIATE or InputConnection.CURSOR_UPDATE_MONITOR,
            )
        }.getOrDefault(false)
        if (!ok) hardwareCursorOnScreen = null
    }

    /** 不再跟光标时收回编辑器的光标上报。 */
    private fun stopHardwareCursorUpdates() {
        hardwareCursorOnScreen = null
        runCatching { currentInputConnection?.requestCursorUpdates(0) }
    }

    override fun onUpdateCursorAnchorInfo(info: android.view.inputmethod.CursorAnchorInfo) {
        super.onUpdateCursorAnchorInfo(info)
        if (!hardwareBar || !hardwareBarFloating) return
        val x = info.insertionMarkerHorizontal
        val top = info.insertionMarkerTop
        val bottom = info.insertionMarkerBottom
        hardwareCursorOnScreen = if (x.isNaN() || top.isNaN() || bottom.isNaN()) {
            null
        } else {
            val points = floatArrayOf(x, top, x, bottom)
            info.matrix.mapPoints(points)
            RectF(points[0], points[1], points[2], points[3])
        }
        positionHardwareBar()
    }

    /** 悬浮候选栏落在光标下方，放不下就翻到上方；没有光标位置时贴左下角。 */
    private fun positionHardwareBar() {
        if (!hardwareBar || !hardwareBarFloating || !::hardwareBarView.isInitialized) return
        val dm = resources.displayMetrics
        val params = hardwareBarView.layoutParams as FrameLayout.LayoutParams
        val rootWidth = root.width.takeIf { it > 0 } ?: dm.widthPixels
        val windowHeight = root.height.takeIf { it > 0 } ?: floatingWindowHeightPx(dm)
        val barWidth = params.width.coerceAtLeast(1)
        val barHeight = hardwareBarView.desiredHeightPx()
        val margin = (HARDWARE_FLOAT_MARGIN_DP * dm.density).toInt()
        val gap = (HARDWARE_FLOAT_GAP_DP * dm.density).toInt()
        val bottomLimit = windowHeight - navBarHeight - margin
        val cursor = hardwareCursorOnScreen
        var left: Int
        var top: Int
        if (cursor == null) {
            left = margin
            top = bottomLimit - barHeight
        } else {
            val origin = IntArray(2)
            root.getLocationOnScreen(origin)
            left = cursor.left.toInt() - origin[0]
            val below = cursor.bottom.toInt() - origin[1] + gap
            top = if (below + barHeight <= bottomLimit) below else cursor.top.toInt() - origin[1] - gap - barHeight
        }
        left = left.coerceIn(margin, (rootWidth - barWidth - margin).coerceAtLeast(margin))
        top = top.coerceIn(0, (bottomLimit - barHeight).coerceAtLeast(0))
        if (params.leftMargin == left && params.topMargin == top) return
        params.leftMargin = left
        params.topMargin = top
        hardwareBarView.layoutParams = params
    }

    /** 悬浮候选栏不占应用空间，只有候选栏本身收触摸。 */
    private fun applyFloatingHardwareInsets(outInsets: InputMethodService.Insets) {
        val full = maxOf(root.height, floatingWindowHeightPx(resources.displayMetrics))
        outInsets.contentTopInsets = full
        outInsets.visibleTopInsets = full
        outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION
        val bar = hardwareBarView
        if (bar.visibility == View.VISIBLE && bar.width > 0) {
            outInsets.touchableRegion.set(bar.left, bar.top, bar.right, bar.bottom)
        } else {
            outInsets.touchableRegion.setEmpty()
        }
    }

    /** 实体键盘的纠错邻键按 26 键键位算。 */
    private fun hardwareCorrectionNeighbors(width: Int, density: Float): Map<Char, List<Char>> {
        val layout = KeyboardLayouts.qwerty(showToolbar = false)
        val height = KeyboardMetricsCalculator.contentHeightPx(layout, ZgSettings.keyHeightDp(this), density)
        val metrics = KeyboardMetricsCalculator.compute(layout, width, height, density, DevicePosture.COMPACT)
        return Correction.neighborsOf(metrics.keys)
    }

    /** 把候选或联想交给实体键盘候选栏；组字时才编号。 */
    private fun bindHardwareBar(input: String, items: List<String>, keepPage: Boolean) {
        val composingActive = !composition.isEmpty
        applyHardwareFloatSize(idle = !composingActive && items.isEmpty())
        hardwareBarView.bind(
            preedit = if (composingActive) preeditLabel(input) else "",
            items = items,
            numbered = composingActive,
            hasMore = composingActive && canLoadMoreCandidates(),
            keepPage = keepPage,
            // 联想行只有空格能选它时才高亮第一条
            highlightFirst = composingActive ||
                (!emailRowActive(composingActive) && ZgSettings.predictionSpaceEnabled(this)),
        )
        if (japanese && japaneseConverted) hardwareBarView.setHighlight(japaneseCandidateIndex)
    }

    /** 悬浮候选栏没有候选时收成只有语言与键盘按钮的小条，换回屏幕键盘的入口一直都在。 */
    private fun applyHardwareFloatSize(idle: Boolean) {
        if (!hardwareBarFloating) return
        hardwareBarView.setCompact(idle)
        val params = hardwareBarView.layoutParams as FrameLayout.LayoutParams
        val width = if (idle) hardwareBarView.compactWidthPx() else hardwareFloatWidth
        if (params.width != width) {
            params.width = width
            hardwareBarView.layoutParams = params
        }
        positionHardwareBar()
    }

    /** 引擎还能再读一档候选。 */
    private fun canLoadMoreCandidates(): Boolean {
        if (composing.isEmpty() || !chineseLike || japanese) return false
        if (strokeMode && StrokeEngine.isLoaded()) {
            return strokeHasMore && barCandidateLimit < CANDIDATE_LIMIT
        }
        return barCandidateRead >= barCandidateLimit && barCandidateLimit < CANDIDATE_LIMIT
    }

    /** 实体键盘按下：返回 true 表示输入法吃掉了这个键。 */
    private fun handleHardwareKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (isShiftKey(keyCode)) {
            if (event.repeatCount == 0) hardwareShiftArmed = !hasCommandModifier(event)
            return false
        }
        hardwareShiftArmed = false
        if (KeyEvent.isModifierKey(keyCode) || hasCommandModifier(event)) return false
        val source = event.source
        if (source != android.view.InputDevice.SOURCE_UNKNOWN &&
            !event.isFromSource(android.view.InputDevice.SOURCE_KEYBOARD)
        ) {
            return false
        }
        // 临时换出了屏幕键盘，一敲实体字符键就回到候选栏
        if (softKeyboardRequested && event.isPrintingKey && hardwareBarAllowed()) softKeyboardRequested = false
        if (refreshHardwareMode(commitComposition = true)) rebuildLayout("实体键盘")
        if (!hardwareBar) return false
        val active = !composition.isEmpty
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (!active) return false
            onClearPreedit()
            return true
        }
        if (event.isSystem) return false
        val unicode = event.getUnicodeChar(event.metaState)
        val char = if (unicode >= 0x20 && unicode and KeyCharacterMap.COMBINING_ACCENT == 0 && unicode <= 0xFFFF) {
            unicode.toChar()
        } else {
            '\u0000'
        }
        val key = hardwareKeyOf(keyCode, char)
        val state = HardwareKeyState(
            language = when {
                japanese -> HardwareLanguage.JAPANESE
                english -> HardwareLanguage.ENGLISH
                else -> HardwareLanguage.CHINESE
            },
            composing = active,
            semicolonInCode = chinese && inputMode == InputMode.MICROSOFT,
            // 字形输入的码就是屏上那些键，别被「数字选候选」抢走
            codeAlphabet = shapeAlphabet(),
        )
        val action = HardwareKeys.route(key, char, state, shift = event.isShiftPressed)
        ZgTrace.on("hardware") { "key=$keyCode char='$char' → $action composing=$composing" }
        recordHardwareKey(key, char)
        // 联想显示时空格按设置上屏第一条，其余按键先收起联想，和屏幕键盘一致
        if (predictions.isNotEmpty()) {
            if (key == HardwareKey.SPACE && ZgSettings.predictionSpaceEnabled(this)) {
                predictions.firstOrNull()?.let { commitPrediction(it) }
                return true
            }
            dismissPredictions()
        }
        val handled = if (action == HardwareAction.PassThrough &&
            key == HardwareKey.CHAR &&
            (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9') &&
            panguAutoSpaceAllowed()
        ) {
            val conn = targetInputConnection()
            if (conn != null && planPanguAutoSpace(conn, char.toString()).anySpaceAdded) {
                commitDirectText(char.toString(), hadComposition = false)
                true
            } else {
                false
            }
        } else {
            runHardwareAction(action)
        }
        if (!handled) {
            if (key == HardwareKey.BACKSPACE) {
                val connection = targetInputConnection()
                val before = connection?.let(::readBeforeCursor)
                val deleted = lastClusterOf(before)
                when {
                    deleted.isNotEmpty() -> noteEditorBackspaceDeleted(deleted)
                    before == null -> noteEditorBackspaceChars(1)
                    else -> backspaceDemote.clearPending()
                }
            } else if (!KeyEvent.isModifierKey(keyCode)) {
                backspaceDemote.reset()
                recallDemoteWord = null
            }
        }
        if (handled && composing.isNotEmpty()) ensureHardwareBarShown()
        return handled
    }

    /** 实体键码归到候选栏关心的几类键。 */
    private fun hardwareKeyOf(keyCode: Int, char: Char): HardwareKey = when (keyCode) {
        KeyEvent.KEYCODE_SPACE -> HardwareKey.SPACE
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> HardwareKey.ENTER
        KeyEvent.KEYCODE_DEL -> HardwareKey.BACKSPACE
        KeyEvent.KEYCODE_ESCAPE -> HardwareKey.ESCAPE
        KeyEvent.KEYCODE_TAB -> HardwareKey.TAB
        KeyEvent.KEYCODE_DPAD_LEFT -> HardwareKey.LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> HardwareKey.RIGHT
        KeyEvent.KEYCODE_DPAD_UP -> HardwareKey.UP
        KeyEvent.KEYCODE_DPAD_DOWN -> HardwareKey.DOWN
        KeyEvent.KEYCODE_PAGE_UP -> HardwareKey.PAGE_UP
        KeyEvent.KEYCODE_PAGE_DOWN -> HardwareKey.PAGE_DOWN
        KeyEvent.KEYCODE_LANGUAGE_SWITCH -> HardwareKey.LANGUAGE_SWITCH
        else -> if (char != '\u0000') HardwareKey.CHAR else HardwareKey.OTHER
    }

    /** 执行实体键分派的结果；返回是否吃掉这个键。 */
    private fun runHardwareAction(action: HardwareAction): Boolean = when (action) {
        HardwareAction.PassThrough -> false
        HardwareAction.Consume -> true
        is HardwareAction.Compose -> {
            hardwareCompose(action.char)
            true
        }
        HardwareAction.Separator -> {
            handleSeparator()
            true
        }
        is HardwareAction.Select -> {
            val index = if (::hardwareBarView.isInitialized) hardwareBarView.indexForSlot(action.slot) else action.slot
            if (index >= 0) pickHardwareCandidate(index)
            true
        }
        HardwareAction.CommitHighlighted -> {
            if (!waitForFirstCandidate()) {
                val highlight = if (::hardwareBarView.isInitialized) hardwareBarView.highlightIndex else 0
                val word = candidates.getOrNull(highlight) ?: candidates.firstOrNull() ?: rawCompositionText()
                commitWord(word)
            }
            true
        }
        HardwareAction.JapaneseConvert -> {
            cycleJapaneseConversion()
            true
        }
        HardwareAction.Return -> {
            handleReturn()
            true
        }
        HardwareAction.Backspace -> {
            handleBackspace()
            true
        }
        HardwareAction.Cancel -> {
            onClearPreedit()
            true
        }
        is HardwareAction.MoveHighlight -> {
            moveHardwareHighlight(action.delta)
            true
        }
        is HardwareAction.Page -> {
            pageHardwareBar(action.delta)
            true
        }
        is HardwareAction.CommitThenChar -> commitHardwareChar(action.char, force = true)
        is HardwareAction.Punctuation -> commitHardwareChar(action.char, force = false)
        HardwareAction.CycleLanguage -> {
            cycleLanguage()
            true
        }
    }

    /** 实体键盘的字母进组字；日语的 - 是长音。 */
    private fun hardwareCompose(char: Char) {
        if (recallPicking) cancelRecallPicking()
        if (japanese) {
            handleText(if (char == '-') "ー" else char.toString())
            return
        }
        if (composing.isEmpty()) clearPicked()
        backspaceDemote.onComposingInput()
        composing.append(char)
        updateCandidates()
    }

    /**
     * 上屏一个实体键盘字符：组字中只有大写字母留在气泡里，其余字符先把当前组字上屏再走上下文智能标点提交。
     *
     * [force] 为 false 时字符不需要转换就交还给应用自己输入。
     */
    private fun commitHardwareChar(char: Char, force: Boolean): Boolean {
        if (char.isLetterOrDigit()) {
            val text = char.toString()
            if (!force) return false
            if (queueLiteral(text)) return true
            val hadComposition = !composition.isEmpty
            if (!commitCompositionForText()) return true
            commitDirectText(text, hadComposition)
            updateCandidates()
            return true
        }
        val rawStr = char.toString()
        val before = if (privateInput) "" else runCatching {
            targetInputConnection()?.getTextBeforeCursor(64, 0)
        }.getOrNull()?.toString().orEmpty()
        val after = if (privateInput) "" else runCatching {
            targetInputConnection()?.getTextAfterCursor(1, 0)
        }.getOrNull()?.toString().orEmpty()
        val autoPair = !privateInput && ZgSettings.autoPairPunctuation(this)
        val resolved = SmartPunctuation.resolve(
            raw = rawStr,
            language = currentPunctLanguage(),
            beforeCursor = before,
            afterCursor = after,
            quoteState = hardwareQuotes,
            autoPair = autoPair,
            englishAutoPair = autoPair,
            hasAutoTrailingSpace = lastAutoEnglishSpace,
            desktopExtras = true,
        )
        val needsCustomAction = resolved.text != rawStr || resolved.skipClosing ||
            resolved.deleteBefore > 0 || resolved.cursorOffsetFromEnd > 0
        if (!force && !needsCustomAction) return false
        if (queueLiteral(resolved.text)) return true
        val hadComposition = !composition.isEmpty
        if (!commitCompositionForText()) return true
        val committedText = commitSmartPunctuationText(rawStr, hadComposition = hadComposition, desktopExtras = true)
        if (hadComposition) {
            backspaceDemote.appendTrailing(committedText)
        } else {
            backspaceDemote.onNonTopCommit()
            recallDemoteWord = null
        }
        recordCommit(committedText)
        recordChineseText(committedText)
        recordEnglishWord(committedText)
        rimeEngine?.invalidatePredictions()
        updateCandidates()
        scheduleFormulaPreview()
        scheduleEmailSuffixes()
        return true
    }

    /** 实体键盘标点在中日文下的写法（委托 [SmartPunctuation] 统一处理数字/URL/版本号与平衡引号）。 */
    private fun hardwarePunctuation(char: Char): String {
        val before = if (privateInput) "" else runCatching {
            targetInputConnection()?.getTextBeforeCursor(64, 0)
        }.getOrNull()?.toString().orEmpty()
        val res = SmartPunctuation.resolve(
            raw = char.toString(),
            language = currentPunctLanguage(),
            beforeCursor = before,
            quoteState = hardwareQuotes,
            autoPair = false,
            englishAutoPair = false,
            desktopExtras = true,
        )
        hardwareQuotes = res.nextQuoteState
        return res.text
    }

    /** 点或按数字选中实体键盘候选栏里的一条；组字为空时那一行是联想。 */
    private fun pickHardwareCandidate(index: Int) {
        if (composing.isEmpty()) {
            predictions.getOrNull(index)?.let { commitPrediction(it) }
            return
        }
        candidates.getOrNull(index)?.let { commitWord(it) }
    }

    /** 实体键盘候选栏翻页；翻到已读候选的末尾时再向引擎加读一档。 */
    private fun pageHardwareBar(delta: Int) {
        if (!::hardwareBarView.isInitialized) return
        if (hardwareBarView.pageBy(delta)) return
        if (delta > 0 && canLoadMoreCandidates()) {
            loadMoreCandidates()
            hardwareBarView.pageBy(1)
        }
    }

    /** 移动实体键盘候选栏的高亮，走到已读候选末尾时同样加读一档。 */
    private fun moveHardwareHighlight(delta: Int) {
        if (!::hardwareBarView.isInitialized) return
        if (hardwareBarView.moveHighlight(delta)) return
        if (delta > 0 && canLoadMoreCandidates()) {
            loadMoreCandidates()
            hardwareBarView.moveHighlight(1)
        }
    }

    /** 单按 Shift 或点候选栏的语言标签：中日文与英文互切，组字按原文上屏。 */
    private fun toggleHardwareLanguage() {
        val target = if (english) {
            hardwareLastAsian.takeIf { it != Language.ENGLISH && it.code in enabledLanguages }
                ?: Language.entries.firstOrNull { it != Language.ENGLISH && it.code in enabledLanguages }
        } else {
            Language.ENGLISH.takeIf { it.code in enabledLanguages }
        }
        if (target == null) {
            toast(if (english) "请先在设置里启用中文" else "请先在设置里启用英文")
            return
        }
        if (!composition.isEmpty) commitRawInput()
        if (!english) hardwareLastAsian = language
        switchLanguage(target)
    }

    /** 候选栏上的键盘按钮：接着实体键盘也临时换回屏幕键盘。 */
    private fun showSoftKeyboardOverHardware() {
        softKeyboardRequested = true
        if (refreshHardwareMode(commitComposition = true)) rebuildLayout("换回屏幕键盘")
        toast("敲实体键盘会换回候选栏")
    }

    /** 实体键盘先打了字但输入法窗口还没出来，主动把它叫出来。 */
    private fun ensureHardwareBarShown() {
        if (isInputViewShown) return
        hardwareShowPending = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            requestShowSelf(0)
        } else {
            val token = window?.window?.attributes?.token ?: return
            @Suppress("DEPRECATION")
            getSystemService(InputMethodManager::class.java)?.showSoftInputFromInputMethod(token, 0)
        }
    }

    /** 实体键盘的按键也计入打字统计，交还给应用的键同样算。 */
    private fun recordHardwareKey(key: HardwareKey, char: Char) {
        val spec = when {
            key == HardwareKey.BACKSPACE -> KeySpec(KeyAction.BACKSPACE, "⌫")
            key == HardwareKey.SPACE -> KeySpec(KeyAction.SPACE, "空格")
            key == HardwareKey.ENTER -> KeySpec(KeyAction.ENTER, "回车")
            key == HardwareKey.CHAR && char.isLetterOrDigit() && char.code < 0x80 -> {
                val label = char.lowercaseChar().toString()
                KeySpec(KeyAction.TEXT, label, text = label)
            }
            else -> null
        } ?: return
        recordKey(spec)
    }

    private fun isShiftKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT

    /** 带着 Ctrl / Alt / Meta 的组合键一律交给应用和系统。 */
    private fun hasCommandModifier(event: KeyEvent): Boolean =
        event.isCtrlPressed || event.isAltPressed || event.isMetaPressed

    /**
     * 长按气泡选中的内容。
     *
     * 快捷标点走和上滑同一条路（含中英文标点转换与先上屏当前候选）；
     * 小写就是按这个键，大写直接把大写字母上屏。
     */
    private fun commitBubbleChoice(spec: KeySpec, cell: KeyBubbleCell) {
        when (cell.kind) {
            KeyBubbleKind.PUNCTUATION -> commitQuickPunctuation(cell.text.ifEmpty { spec.hint })
            KeyBubbleKind.LOWER -> if (cell.text == spec.text) onKey(spec) else handleText(cell.text)
            KeyBubbleKind.UPPER -> if (!queueLiteral(cell.text)) insertText(cell.text)
            // 九键的字母、笔画键上的数字：组字中就续进编码，否则直接上屏
            KeyBubbleKind.OPTION -> handleText(cell.text)
        }
    }

    override fun onFlickKey(spec: KeySpec, direction: KeyFlick) {
        onKeyFlick(spec, direction)
    }

    override fun onCursorStart() {
        commitCompositionNow()
        backspaceDemote.reset()
        recallDemoteWord = null
        targetInputConnection()?.finishComposingText()
        // 移光标时整块键盘会被遮罩盖住，候选栏一起收起来
        dismissPredictions()
        feedback.longPress(currentPosture(), keyboardView)
    }

    override fun onCursorStep(direction: Int) {
        val connection = targetInputConnection() ?: return
        if (stepSelection(connection, direction)) return
        // 拿不到选区才退回方向键，且这一侧没有字就不发：应用会把文本边界上的方向键拿去挪焦点，
        // 光标一出输入框就再也打不出字
        if (!hasTextInDirection(connection, direction)) return
        val keyCode = if (direction < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        feedback.step(keyboardView)
    }

    /**
     * 直接挪选区让光标走一格（成一个字的代理对不拆开），到两端就停住。
     *
     * 编辑器给不出文本/选区、或只给了局部文本时返回 false，交给方向键那条路。
     */
    private fun stepSelection(connection: InputConnection, direction: Int): Boolean {
        val extracted = runCatching { connection.getExtractedText(ExtractedTextRequest(), 0) }
            .getOrNull() ?: return false
        // startOffset 非 0 说明拿到的是局部文本，选区偏移的基准说不清，别猜
        if (extracted.startOffset != 0) return false
        val text = extracted.text ?: return false
        val caret = if (direction < 0) extracted.selectionStart else extracted.selectionEnd
        if (caret < 0 || caret > text.length) return false
        val target = when {
            direction < 0 && caret > 0 ->
                caret - Character.charCount(Character.codePointBefore(text, caret))
            direction > 0 && caret < text.length ->
                caret + Character.charCount(Character.codePointAt(text, caret))
            else -> return true
        }
        val moved = runCatching { connection.setSelection(target, target) }.getOrDefault(false)
        // 挪动一格震一下，走到两端没动就不震
        if (moved) feedback.step(keyboardView)
        return moved
    }

    /** 光标这一侧还有字；编辑器不给上下文（密码框等）时按没有处理，宁可不动光标。 */
    private fun hasTextInDirection(connection: InputConnection, direction: Int): Boolean {
        val text = runCatching {
            if (direction < 0) connection.getTextBeforeCursor(1, 0)
            else connection.getTextAfterCursor(1, 0)
        }.getOrNull()
        return !text.isNullOrEmpty()
    }

    override fun onCursorEnd() = Unit

    /** 长按回车：把组字按回车规则处理掉，再上屏换行。 */
    override fun onEnterNewLine() {
        // 只剩已选文字或攒下的原文时先落屏，别让换行插到它们前面
        if (composing.isEmpty() && !composition.isEmpty) {
            commitCompositionNow()
            commitDirectText("\n")
            return
        }
        if (composing.isNotEmpty()) {
            if (japanese && japaneseConverted) {
                commitCompositionNow()
            } else {
                commitRawInput()
            }
            if (!composition.isEmpty) return
        }
        commitDirectText("\n")
        feedback.longPress(currentPosture(), keyboardView)
    }

    /** 只有悬浮键盘才让工具条长按进入拖动。 */
    override fun onFloatingDragStart(): Boolean = isFloatingMode() && floatingRect != null

    override fun onFloatingDrag(dxPx: Float, dyPx: Float) = moveFloating(dxPx, dyPx)

    override fun onHighlight(key: KeyRect?) {
        // 按下高亮与动作/颜色特效已由 KeyboardView 直接绘制，静态浮层不再重复遮盖键面
        if (::pressOverlay.isInitialized) pressOverlay.show(null)
    }

    /** 当前面板的标题与内容构造，配色变了要按新皮肤重建一次。 */
    private var panelTitle: String? = null
    private var panelContent: (() -> View)? = null
    private var panelHeaderAction: (() -> View)? = null

    /** 文字编辑面板本身，按编辑器选区刷新复制、剪切的可用状态。 */
    private var textEditPanel: TextEditPanelView? = null

    /** 「开始选择」是否开着：开着时方向键扩展选区。 */
    private var editSelecting = false

    /** 扩展选区时不动的那一端，-1 表示编辑器没给出光标位置。 */
    private var editSelectAnchor = -1

    /** 编辑器报告的选区端点，用来判断复制、剪切能不能点。 */
    private var editorSelectionStart = -1
    private var editorSelectionEnd = -1

    private fun togglePanel(
        key: String,
        title: String,
        headerAction: (() -> View)? = null,
        content: () -> View,
    ) {
        dismissLanguagePicker(animated = false)
        if (clipboardSearchOpen) closeClipboardSearch(rebuild = true)
        if (panelHost.currentKey == key) {
            panelHost.hide()
            refreshReadingPanel()
            return
        }
        panelTitle = title
        panelContent = content
        panelHeaderAction = headerAction
        // 自动填充气泡是远端 surface，会浮在面板上面，开面板前先摘掉
        if (::candidateBar.isInitialized) candidateBar.hideInline()
        markOverlayOpened()
        panelHost.show(key, title, content(), headerAction?.invoke())
        refreshReadingPanel()
    }

    /** 主题变了就按新配色重建面板与整页内容，它们的颜色是建视图时写死的。 */
    private fun rebuildThemedContent() {
        if (::panelHost.isInitialized && panelHost.isPanelVisible) {
            val key = panelHost.currentKey
            val title = panelTitle
            val build = panelContent
            if (key != null && title != null && build != null) {
                panelHost.show(key, title, build(), panelHeaderAction?.invoke())
            }
        }
        when (page) {
            Page.PUNCTUATION -> showPunctuation()
            Page.CANDIDATES -> showCandidatePanel(rebuild = true)
            Page.LETTERS, Page.NUMBER -> Unit
        }
    }

    /** 回车：日语已转换时上屏当前候选，其余组字按原文上屏。 */
    private fun handleReturn() {
        // 分词定过字、还没打下一段，或者只剩攒下的原文：这些字也要一起上屏
        if (composing.isEmpty() && !composition.isEmpty) {
            commitCompositionNow()
            return
        }
        if (composing.isNotEmpty()) {
            if (strokeMode) {
                // 笔画模式下回车优先上屏首选字，无候选时清空组字，绝不把原始笔画符号串写进宿主输入框
                val top = candidates.firstOrNull()
                if (top != null) {
                    commitWord(top)
                } else {
                    composition.clearAll()
                    strokePanelFilterIndex = 0
                    candidates = emptyList()
                    updateCandidates()
                }
            } else if (japanese && japaneseConverted) {
                commitCompositionNow()
            } else {
                commitRawInput()
            }
            return
        }
        if (translateBarOpen && translateBarFocused) {
            liveTranslate.finish()
            return
        }
        if (clipboardSearchOpen && clipboardSearchFocused) {
            clipboardSearchBar.withFirstResult { first ->
                if (clipboardSearchOpen && clipboardSearchFocused) {
                    closeClipboardSearch(rebuild = true)
                    if (first != null) commitClipEntry(first)
                }
            }
            return
        }
        directEnglishTracker.flush()?.let { learnEnglishWord(it) }
        clearRollbackState()
        lastAutoEnglishSpace = false
        lastEnglishSpaceAtMs = 0L
        if (!sendDefaultEditorAction(true)) {
            commitDirectText("\n")
            maybeAutoCapitalizeEnglish()
        } else {
            backspaceDemote.reset()
            recallDemoteWord = null
        }
    }

    /** 把组字串本身当文字上屏，不走候选。 */
    private fun commitRawInput() {
        val pickedEmpty = composition.picked.isEmpty()
        // 攒下的原文按它当初的位置插进编码，跟着一起落屏
        val text = composition.pickedText + rawWithLiterals(rawCompositionText())
        val connection = targetInputConnection()
        if (connection == null || text.isEmpty()) {
            ZgTrace.on("commit") { "原始编码 '$text' 上屏失败" }
            return
        }
        val autoSpacePlan = planPanguAutoSpace(connection, text)
        markHostEdit()
        val commitUptime = SystemClock.uptimeMillis()
        lastImeCommitUptimeMs = commitUptime
        if (!connection.commitText(autoSpacePlan.text, 1)) {
            ZgTrace.on("commit") { "原始编码 '${autoSpacePlan.text}' 上屏失败" }
            return
        }
        clearRollbackState()
        if (autoSpacePlan.anySpaceAdded) {
            rollbackStack.push(
                RollbackAction.AutoSpace(
                    committedWord = text,
                    leadingSpaceAdded = autoSpacePlan.leadingSpaceAdded,
                    trailingSpaceAdded = autoSpacePlan.trailingSpaceAdded,
                    internalSpacesAdded = autoSpacePlan.internalSpacesAdded,
                    createdAtMs = commitUptime,
                ),
            )
        }
        backspaceDemote.onNonTopCommit()
        recallDemoteWord = null
        recordCommit(text)
        recordChineseText(text)
        if (pickedEmpty) {
            directEnglishTracker.consumeWithRaw(text)?.let { learnEnglishWord(it) }
        } else {
            directEnglishTracker.reset()
        }
        composition.clearAll()
        resetJapaneseConversion()
        // 按原文上屏就是这一轮组字结束了，「重出候选」的挑拣态与纠错豁免一起收掉
        recallPicking = false
        noCorrectionCode = null
        // 方案切换中会话正在重建，别在主线程上等引擎锁
        resetRimeIfReady()
        candidates = emptyList()
        correctedCacheKey = ""
        predictionsSuppressed = false
        recordEnglishWord(text)
        updateCandidates()
    }

    private fun handleShift() {
        val now = android.os.SystemClock.uptimeMillis()
        shiftState = when {
            shiftState == ShiftState.LOCK -> ShiftState.OFF
            shiftState == ShiftState.ONCE -> ShiftState.LOCK
            now - lastShiftTapAt < 400L -> ShiftState.LOCK
            else -> ShiftState.ONCE
        }
        lastShiftTapAt = now
        rebuildLayout()
    }

    private fun handleText(text: String) {
        pendingSpace = null
        clearRollbackState()
        lastAutoEnglishSpace = false
        lastEnglishSpaceAtMs = 0L
        // 不经 onKey 进来的字符（气泡、滑动）也不能接在重出候选的编码后面
        if (recallPicking) cancelRecallPicking()
        val isLetter = text.length == 1 && text[0].isLetter()
        val isAsciiLetter = text.length == 1 && (text[0] in 'a'..'z' || text[0] in 'A'..'Z')
        // 数字页上的数字一律直接上屏，不当作九键拼音
        val isNineKeyDigit = page != Page.NUMBER && inputMode == InputMode.NINE &&
            text.length == 1 && text[0] in '2'..'9'
        // 字形输入：笔画送 hspnz、仓颉送字母、注音送大千键码（含数字与 , . ; / -）
        val isShapeKey = page != Page.NUMBER && text.length == 1 &&
            text[0].lowercaseChar() in shapeAlphabet()
        // 攒下的原文只记位置，接着打的编码仍拼在同一个组字串里：候选照旧按整串出，一个键都不上屏
        // 气泡编辑中：字母（九键是数字）插在光标处继续组字，不追加到末尾
        if (composition.caret >= 0 && (isAsciiLetter || isNineKeyDigit) &&
            shiftState == ShiftState.OFF && preeditEditable()
        ) {
            insertPreeditKey(text.lowercase(Locale.ROOT))
            return
        }
        // 日语全键罗马音：ASCII 字母进入组字，转换成假名后出候选；ー 直接上屏
        if (japanese && page != Page.NUMBER && isAsciiLetter) {
            val hadComposing = composing.isNotEmpty()
            if (!hadComposing) {
                clearPicked()
            }
            if (japaneseConverted) {
                japaneseConverted = false
                japaneseCandidateIndex = 0
            }
            // 起头按着 Shift 就是强制片假名，这一串后面的字母跟着一起大写
            val katakana = if (hadComposing) {
                JapaneseRomaji.forcingKatakana(composing.toString())
            } else {
                text[0] in 'A'..'Z' || shiftState != ShiftState.OFF
            }
            composing.append(if (katakana) text.uppercase(Locale.ROOT) else text.lowercase(Locale.ROOT))
            backspaceDemote.onComposingInput()
            ZgTrace.on("text") { "日语组字 '$text' → composing=$composing" }
            val resetShift = shiftState == ShiftState.ONCE
            if (resetShift) shiftState = ShiftState.OFF
            updateCandidates()
            if (resetShift && hadComposing) rebuildLayout()
            return
        }
        // 英文单词模式：普通字母进入组字，由词表补全候选
        if (english && englishWordMode && page != Page.NUMBER && isLetter) {
            val hadComposing = composing.isNotEmpty()
            if (!hadComposing) {
                clearPicked()
            }
            composing.append(text)
            backspaceDemote.onComposingInput()
            ZgTrace.on("text") { "单词组字 '$text' → composing=$composing" }
            val resetShift = shiftState == ShiftState.ONCE
            if (resetShift) shiftState = ShiftState.OFF
            updateCandidates()
            // 组字从无到有时 updateCandidates 已经重建过布局，这里只补 Shift 状态的刷新
            if (resetShift && hadComposing) rebuildLayout()
            return
        }
        // 按了大写（Shift）时直接上屏字母，不进入组字。粤拼与中文一样按字母组字。
        if (chineseLike && shiftState == ShiftState.OFF && (isLetter || isNineKeyDigit || isShapeKey)) {
            // 新一轮组字，清掉上一轮部分选字留下的显示文字；
            // 字形输入的分词是「一段一个字」，已选的段要留着接着打
            if (composing.isEmpty() && !(shapeInput && composition.picked.isNotEmpty())) {
                clearPicked()
            }
            composing.append(text.lowercase())
            if (strokeMode) strokePanelFilterIndex = 0
            backspaceDemote.onComposingInput()
            ZgTrace.on("text") { "组字 '$text' → composing=$composing" }
            updateCandidates()
            return
        }
        // 日语 ー 键接在组字末尾时按长音处理，让 Rime / 假名转换一起工作
        if (japanese && text == "ー" && composing.isNotEmpty()) {
            composing.append('-')
            resetJapaneseConversion()
            updateCandidates()
            return
        }
        // 组字中只允许大写字母留在气泡里；其余非组字字符先把当前组字上屏再直接提交
        if (!queueLiteral(text)) {
            ZgTrace.on("text") { "直接上屏 '$text' 组字中=${composing.isNotEmpty()} shift=$shiftState" }
            commitAfterComposition(text)
        }
        if (shiftState == ShiftState.ONCE) {
            shiftState = ShiftState.OFF
            rebuildLayout()
        }
    }

    /** 分词键：拼音是在组字串末尾插入音节分隔符，字形输入是把这一段的字定下来。 */
    private fun handleSeparator() {
        if (shapeInput) {
            pickShapeSegment()
            return
        }
        if (composing.isEmpty()) return
        // 手动分词等于自己定切分，已确认的读音跟着作废，否则两套切分会打架
        if (nineDigitMode()) composition.fixed.clear()
        // 气泡编辑中插在光标处，不追加到末尾
        if (composition.caret >= 0 && preeditEditable()) {
            val at = PreeditText.indexAfterKeys(composing, composition.caret)
            if (at > 0 && composing[at - 1] == PreeditText.SEPARATOR[0]) return
            composing.insert(at, PreeditText.SEPARATOR)
            updateCandidates()
            return
        }
        if (composing.last() == PreeditText.SEPARATOR[0]) return
        composing.append(PreeditText.SEPARATOR)
        updateCandidates()
    }

    private fun handleBackspace() {
        markHostEdit()
        pendingSpace = null
        lastAutoEnglishSpace = false
        lastEnglishSpaceAtMs = 0L
        // 正在写字：另一只手指按到退格不删宿主文字
        if (handwritingPenDown) return
        // 手写板上有墨：只清画板
        if (handwritingSwallowsDelete()) return
        // 重出候选的挑拣态：下一个字还能接着重放就直接放，别先收起再重放——
        // 中间那次空组字刷新会让候选栏与工具条那一行互换，整盘重排会把按住连删掐断
        if (recallPicking) {
            if (recallCandidates()) return
            cancelRecallPicking()
        }
        // 气泡编辑中：退格只删光标前那个字母，光标在最前面就什么都不做
        if (composition.caret >= 0 && preeditEditable()) {
            deleteBeforePreeditCaret()
            return
        }
        // 攒下的原文排在它当初打的位置：编码退回到那里才轮到删它
        val lastLiteral = composition.literals.lastOrNull()
        if (lastLiteral != null && keyCount() <= lastLiteral.keys) {
            deleteLastLiteral()
            updateCandidates()
            return
        }
        if ((composing.isEmpty() || !shapeInput) && composition.picked.isNotEmpty()) {
            restoreLastPick()
            updateCandidates()
            return
        }
        if (composing.isNotEmpty()) {
            if (strokeMode) strokePanelFilterIndex = 0
            if (japanese) {
                val before = composing.toString()
                resetJapaneseConversion()
                composing.setLength(0)
                composing.append(JapaneseRomaji.dropLastKana(before))
                updateCandidates()
                return
            }
            // 九键：先退已确认的音节（连同它的分词符），再退手动分词符，最后才删数字
            val separatorTail = composing.last() == PreeditText.SEPARATOR[0] &&
                composition.fixed.isNotEmpty() &&
                NineKeySyllables.digitCount(composition.fixed) >=
                composing.count { it != PreeditText.SEPARATOR[0] }
            if (composition.fixed.isNotEmpty() && separatorTail) {
                // 末位那个看不见的分词符已经被已确认的音节吃光了：一起撤掉，否则这一下没有任何反应
                composition.fixed.removeAt(composition.fixed.lastIndex)
                composing.deleteCharAt(composing.length - 1)
                updateCandidates()
                return
            }
            if (composition.fixed.isNotEmpty() && composing.last() != PreeditText.SEPARATOR[0]) {
                composition.fixed.removeAt(composition.fixed.lastIndex)
                updateCandidates()
                return
            }
            composing.deleteCharAt(composing.length - 1)
            updateCandidates()
            return
        }
        // 刚上屏的词换回拼音重出候选，接管这一下退格
        if (recallCandidates()) return
        val connection = targetInputConnection() ?: return
        val selected = runCatching { connection.getSelectedText(0) }.getOrNull()?.toString().orEmpty()
        if (selected.isEmpty()) {
            // 智能动作单次退格回退（猜你想打恢复组字、盘古自动空格撤回、双击空格句号还原、智能标点回退）
            val popped = rollbackStack.popForBackspace(SystemClock.uptimeMillis())
            if (popped != null) {
                applyRollbackInstruction(connection, popped.first, popped.second)
                return
            }
            // 成对空标点退格一并删掉（如 `（|）`、`“|”`、`(|)`）
            if (!privateInput && ZgSettings.autoPairPunctuation(this)) {
                val before2 = readBeforeCursor(connection, 2).orEmpty()
                val after2 = runCatching { connection.getTextAfterCursor(2, 0) }.getOrNull()?.toString().orEmpty()
                if (SmartPunctuation.shouldDeleteEmptyPair(before2, after2)) {
                    connection.deleteSurroundingText(1, 1)
                    backspaceDemote.clearPending()
                    return
                }
            }
        }
        if (selected.isNotEmpty()) {
            directEnglishTracker.reset()
            connection.commitText("", 1)
            // 选中的富文本块提交空串仍纹丝不动时才改发原生删除键；选区已收拢或缩小时不再补发
            val afterSelected = runCatching { connection.getSelectedText(0) }.getOrNull()?.toString()
            if (!afterSelected.isNullOrEmpty() && afterSelected == selected) {
                sendBackspaceKey(connection)
            }
            noteEditorBackspaceDeleted(selected)
            maybeUndoLastStrokeLearn(selected)
            return
        }
        directEnglishTracker.onBackspace()
        val initial = readBeforeCursor(connection)
        val deleted = lastClusterOf(initial)
        val count = deleted.length.coerceAtLeast(1)
        val before = if (initial != null && initial.length >= BACKSPACE_LOOKBEHIND) {
            readBeforeCursor(connection, BACKSPACE_LOOKBEHIND + count)
        } else {
            initial
        }
        ZgTrace.on("backspace") { "删除光标前 $count 个字符" }
        if (deleteBeforeCursor(connection, count, deleted, before)) {
            rememberDeleted(deleted)
            maybeUndoLastStrokeLearn(deleted)
        }
        when {
            deleted.indexOf(OBJECT_REPLACEMENT) >= 0 -> backspaceDemote.clearPending()
            deleted.isNotEmpty() -> noteEditorBackspaceDeleted(deleted)
            initial == null -> noteEditorBackspaceChars(1)
            else -> backspaceDemote.clearPending()
        }
    }

    /** 光标前一个字素簇的文字；表情是多个码点，按一个字符删会留下半个代理对。 */
    private fun lastClusterOf(before: String?): String {
        if (before.isNullOrEmpty()) return ""
        val count = Graphemes.lastClusterLength(before)
        return before.takeLast(if (count <= 0) 1 else count)
    }

    /**
     * 删掉光标前 [count] 个字符，[cluster] 是读到的这几个字符（读不到是空串），[before] 为删前窗口。
     *
     * 返回 true 表示已执行或无法证明无效（记进撤销），走原生删除键时返回 false。
     */
    private fun deleteBeforeCursor(
        connection: InputConnection,
        count: Int,
        cluster: String,
        before: String?,
    ): Boolean {
        // 引用回复、图片这类块在编辑器里是对象替换符，删它得让应用自己的按键逻辑来处理
        if (cluster.indexOf(OBJECT_REPLACEMENT) >= 0) {
            ZgTrace.on("backspace") { "对象替换符，发原生删除键" }
            sendBackspaceKey(connection)
            return false
        }
        if (before == null) {
            // 编辑器不给周围文本，判不了删除有没有生效，按老办法删一个字符
            connection.deleteSurroundingText(count, 0)
            return false
        }
        if (before.isEmpty()) {
            // 输入框对输入法是空的，引用回复这类附件不在可编辑文本里，只有原生删除键碰得到
            ZgTrace.on("backspace") { "输入框为空，发原生删除键" }
            sendBackspaceKey(connection)
            return false
        }
        val checkCaret = BackspaceDeleteCheck.needsCaretCheck(before, count, BACKSPACE_LOOKBEHIND)
        val caretBefore = if (checkCaret) backspaceCaretOffset(connection) else null
        connection.deleteSurroundingText(count, 0)
        val after = readBeforeCursor(connection, BACKSPACE_LOOKBEHIND)
        val caretAfter = if (caretBefore != null) backspaceCaretOffset(connection) else null
        if (BackspaceDeleteCheck.verify(before, after, count, BACKSPACE_LOOKBEHIND, caretBefore, caretAfter) !=
            DeleteVerifyResult.UNCHANGED
        ) {
            return true
        }
        // 文字一点没动，这个输入框不认范围删除，只能发原生删除键
        ZgTrace.on("backspace") { "范围删除无效，改发原生删除键" }
        sendBackspaceKey(connection)
        return false
    }

    /** 光标前那段文字，用来判断刚才的删除有没有生效；编辑器不给周围文本时返回 null。 */
    private fun readBeforeCursor(connection: InputConnection, length: Int = BACKSPACE_LOOKBEHIND): String? =
        runCatching { connection.getTextBeforeCursor(length, 0) }.getOrNull()?.toString()

    /** 光标在整段文本里的绝对位置；编辑器未给完整位置或处于选区态时返回 null。 */
    private fun backspaceCaretOffset(connection: InputConnection): Int? {
        val extracted = runCatching { connection.getExtractedText(ExtractedTextRequest(), 0) }.getOrNull()
            ?: return null
        if (extracted.startOffset < 0 || extracted.selectionStart < 0 ||
            extracted.selectionStart != extracted.selectionEnd
        ) {
            return null
        }
        return extracted.startOffset + extracted.selectionStart
    }

    /** 发一次退格键事件给编辑器。 */
    private fun sendBackspaceKey(connection: InputConnection) {
        connection.sendKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL, 0, 0))
        connection.sendKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL, 0, 0))
    }

    /**
     * 退格重出候选：删掉刚上屏的最后一个字，把它那个音节的候选重取一遍。
     *
     * 每次只动一个字，同一个词里前面的字留在输入框里，再按退格接着删下一个字、重放它的候选；
     * 只在组字空、光标前正好是这个字时接管这一下退格，其余情况交给普通删除。
     * 换回来的编码记进 [noCorrectionCode]，这一轮不再展开智能纠错。
     */
    private fun recallCandidates(): Boolean {
        val step = recallSteps.firstOrNull() ?: return false
        if (!ZgSettings.backspaceRecallCandidates(this)) {
            recallSteps = emptyList()
            return false
        }
        if (!chinese || japanese || shapeInput || !usesRime()) {
            recallSteps = emptyList()
            return false
        }
        val connection = targetInputConnection() ?: return false
        if (!runCatching { connection.getSelectedText(0) }.getOrNull().isNullOrEmpty()) {
            recallSteps = emptyList()
            return false
        }
        val count = step.text.length
        val before = readBeforeCursor(connection, BACKSPACE_LOOKBEHIND + count) ?: return false
        if (!BackspaceRecall.takesOver(before, step.text)) {
            // 光标前不是刚上屏的那个字（中间打过字、挪过光标），这一串字全作废
            recallSteps = emptyList()
            return false
        }
        // 先把这个字真从输入框删掉；一旦发过 deleteSurroundingText 就绝不落回普通删除再删一字
        val checkCaret = BackspaceDeleteCheck.needsCaretCheck(before, count, BACKSPACE_LOOKBEHIND)
        val caretBefore = if (checkCaret) backspaceCaretOffset(connection) else null
        connection.deleteSurroundingText(count, 0)
        val after = readBeforeCursor(connection, BACKSPACE_LOOKBEHIND)
        val caretAfter = if (caretBefore != null) backspaceCaretOffset(connection) else null
        when (BackspaceDeleteCheck.verify(before, after, count, BACKSPACE_LOOKBEHIND, caretBefore, caretAfter)) {
            DeleteVerifyResult.DELETED -> Unit
            DeleteVerifyResult.UNKNOWN -> {
                recallSteps = emptyList()
                if (recallPicking) cancelRecallPicking()
                ZgTrace.on("backspace") { "退格重出候选回读无法确认，消费本次退格" }
                return true
            }
            DeleteVerifyResult.UNCHANGED -> {
                recallSteps = emptyList()
                if (recallPicking) cancelRecallPicking()
                ZgTrace.on("backspace") { "退格重出候选范围删除无效，改发原生删除键" }
                sendBackspaceKey(connection)
                noteEditorBackspaceChars(1)
                return true
            }
        }
        recallSteps = recallSteps.drop(1)
        val matchedTop = backspaceDemote.onBackspaceDeleted(step.text)
        recallDemoteWord = if (matchedTop) step.text else null
        composition.clearAll()
        // 这个字是真删掉的，撤销要能放回来（左滑连删也是走这条路）
        rememberDeleted(step.text)
        composing.append(step.code)
        candidates = emptyList()
        correctedCacheKey = ""
        topSpelling = ""
        noCorrectionCode = step.code
        // 只把候选摆出来，气泡不再露出来
        recallPicking = true
        ZgTrace.on("backspace") { "退格重出候选 '${step.text}' → '${step.code}'" }
        updateCandidates()
        return true
    }

    /** 收起「重出候选」这一行：字已经删掉了，这里只是放弃重挑。 */
    private fun cancelRecallPicking() {
        recallPicking = false
        recallDemoteWord = null
        composition.clearAll()
        candidates = emptyList()
        correctedCacheKey = ""
        noCorrectionCode = null
        updateCandidates()
    }

    /** 退格删除的词在下一轮候选中临时后移。 */
    private fun noteEditorBackspaceDeleted(deleted: String) {
        backspaceDemote.onBackspaceDeleted(deleted)
    }

    /** 编辑器不给周围文本时按字符数扣减临时后移状态。 */
    private fun noteEditorBackspaceChars(count: Int) {
        backspaceDemote.onBackspaceChars(count)
    }

    /** 给候选表套用「退格后首位词临时后移 1 位」，表情跟原词一起挪、符号仍占第二位。 */
    private fun applyBackspaceDemote(
        list: List<String>,
        pinnedSecond: String? = null,
        mutate: Boolean = true,
    ): List<String> {
        val extra = if (recallPicking) recallDemoteWord else null
        return if (mutate) {
            backspaceDemote.apply(list, isAttached = CandidateOrder::isEmoji, pinnedSecond = pinnedSecond, extraDemoted = extra)
        } else {
            backspaceDemote.preview(list, isAttached = CandidateOrder::isEmoji, pinnedSecond = pinnedSecond, extraDemoted = extra)
        }
    }

    /** 退格键左滑：清空当前正在组字的输入。 */
    override fun onClearPreedit() {
        // 整串清掉不是改错，接下来按的键不能算成「改成」的键
        statsSession.breakCorrection()
        recallPicking = false
        recallDemoteWord = null
        // 用户主动放弃这一次重挑，同一个词里前面那几个字也不再往回重放
        recallSteps = emptyList()
        if (composition.isEmpty) return
        composition.clearAll()
        candidates = emptyList()
        correctedCacheKey = ""
        // 整串清掉了，下次从头打的编码照旧展开智能纠错
        noCorrectionCode = null
        updateCandidates()
    }

    /**
     * 退格键左滑快速删除：[steps] 是这一次新滑出来的字数。
     *
     * 还在组字就先按退格退组字；已经上屏的文字英文按整词、中文按一个字删。
     */
    override fun onBackspaceFastDelete(steps: Int) {
        if (steps <= 0) return
        // 手写板上有墨：连删退化成清画板
        if (handwritingSwallowsDelete()) return
        lastKeyAt = SystemClock.elapsedRealtime()
        if (!composition.isEmpty || (composition.caret >= 0 && preeditEditable())) {
            // 组字退空了就停手，别接着删已经上屏的文字
            feedback.step(keyboardView)
            repeat(steps) {
                if (composition.isEmpty && !(composition.caret >= 0 && preeditEditable())) {
                    return
                }
                handleBackspace()
            }
            return
        }
        val connection = targetInputConnection() ?: return
        if (!connection.getSelectedText(0).isNullOrEmpty()) {
            connection.commitText("", 1)
            feedback.step(keyboardView)
            return
        }
        val window = (steps * Graphemes.MAX_WORD_CHARS + BACKSPACE_LOOKBEHIND).coerceAtMost(FAST_DELETE_LOOKBEHIND)
        val before = readBeforeCursor(connection, window).orEmpty()
        if (before.isEmpty()) {
            deleteBeforeCursor(connection, 1, "", "")
            feedback.step(keyboardView)
            return
        }
        val count = Graphemes.deleteCharsForUnits(before, steps)
        ZgTrace.on("backspace") { "左滑连删 $steps 个单位，共 $count 个字符" }
        if (count > 0) {
            val afterWindow = if (before.length > count) {
                (before.length - count).coerceAtMost(BACKSPACE_LOOKBEHIND)
            } else {
                BACKSPACE_LOOKBEHIND
            }
            val checkCaret = BackspaceDeleteCheck.needsCaretCheck(before, count, afterWindow)
            val caretBefore = if (checkCaret) backspaceCaretOffset(connection) else null
            connection.deleteSurroundingText(count, 0)
            // 删掉了才记撤销；编辑器忽略范围删除时记下来会让撤销重复插字
            val after = readBeforeCursor(connection, afterWindow)
            val caretAfter = if (caretBefore != null) backspaceCaretOffset(connection) else null
            val verdict = BackspaceDeleteCheck.verify(
                before,
                after,
                count,
                afterWindow,
                caretBefore,
                caretAfter,
            )
            if (verdict != DeleteVerifyResult.UNCHANGED) {
                val deleted = before.takeLast(count)
                rememberDeleted(deleted)
                noteEditorBackspaceDeleted(deleted)
                lastImeCommitUptimeMs = SystemClock.uptimeMillis()
                clearRollbackState()
            } else {
                ZgTrace.on("backspace") { "左滑连删没生效（编辑器不支持范围删除）" }
            }
            feedback.step(keyboardView)
        }
    }

    /** 退格上滑：清空整个输入框，删掉的内容留给下滑撤销。 */
    private fun quickClearInput() {
        // 手写板上有墨：上滑也只清画板
        if (handwritingSwallowsDelete()) return
        val connection = targetInputConnection() ?: return
        statsSession.breakCorrection()
        if (!composition.isEmpty) onClearPreedit()
        if (!connection.getSelectedText(0).isNullOrEmpty()) connection.commitText("", 1)
        val before = runCatching { connection.getTextBeforeCursor(CLEAR_INPUT_LIMIT, 0) }
            .getOrNull()?.toString().orEmpty()
        val after = runCatching { connection.getTextAfterCursor(CLEAR_INPUT_LIMIT, 0) }
            .getOrNull()?.toString().orEmpty()
        if (before.isEmpty() && after.isEmpty()) return
        connection.deleteSurroundingText(before.length, after.length)
        // 有的编辑器会忽略范围删除：真清空了才记撤销，否则走下坡撤销会把原文再插一遍
        val cleared = runCatching { connection.getTextBeforeCursor(1, 0) }.getOrNull().isNullOrEmpty() &&
            runCatching { connection.getTextAfterCursor(1, 0) }.getOrNull().isNullOrEmpty()
        if (cleared) {
            rememberDeleted(before, after)
            backspaceDemote.reset()
            recallDemoteWord = null
            lastImeCommitUptimeMs = SystemClock.uptimeMillis()
            clearRollbackState()
            ZgTrace.on("backspace") { "清空输入框：删掉光标前 ${before.length}、后 ${after.length} 个字符" }
        } else {
            ZgTrace.on("backspace") { "清空输入框没删动（编辑器不支持范围删除），不记撤销" }
        }
    }

    /**
     * 把刚删掉的文字并进撤销记录：连着删的、左滑连删的、清空输入框的合成一段，
     * 下滑一次全部放回去。除退格以外的按键、换输入框、上屏候选都会把它清掉。
     */
    private fun rememberDeleted(before: String, after: String = "") {
        if (before.isEmpty() && after.isEmpty()) return
        val prev = deleteUndo
        val merged = if (prev == null) {
            DeleteUndo(before.takeLast(CLEAR_INPUT_LIMIT), after.take(CLEAR_INPUT_LIMIT))
        } else {
            DeleteUndo(
                (before + prev.before).takeLast(CLEAR_INPUT_LIMIT),
                (prev.after + after).take(CLEAR_INPUT_LIMIT),
            )
        }
        deleteUndo = merged
    }

    /** 退格下滑：把最近删掉的那段文字放回原处，光标留在原位。 */
    private fun undoDelete() {
        val snapshot = deleteUndo ?: return
        deleteUndo = null
        backspaceDemote.reset()
        recallDemoteWord = null
        val connection = targetInputConnection() ?: return
        val text = snapshot.before + snapshot.after
        if (text.isEmpty()) return
        val head = runCatching { connection.getTextBeforeCursor(CLEAR_INPUT_LIMIT, 0) }
            .getOrNull()?.length ?: 0
        connection.beginBatchEdit()
        runCatching {
            connection.commitText(text, 1)
            if (snapshot.after.isNotEmpty()) {
                val caret = head + snapshot.before.length
                connection.setSelection(caret, caret)
            }
        }
        connection.endBatchEdit()
        ZgTrace.on("backspace") { "撤销删除：放回 ${text.length} 个字符" }
    }

    /** 插入一段文字：结束当前组字与联想，再把候选栏收回工具条；[learn] 为假时只上屏不学习，[statsSource] 控制是否计入输入统计，返回实际落屏文本。 */
    private fun insertText(
        text: String,
        learn: Boolean = true,
        statsSource: CommitSource = CommitSource.TYPING,
    ): String {
        markHostEdit()
        dismissPredictions()
        // 又插了别的文字，之前删掉或自动插入的那段不再撤销回来
        deleteUndo = null
        clearRollbackState()
        lastAutoEnglishSpace = false
        lastEnglishSpaceAtMs = 0L
        commitCompositionNow()
        // 插入的文字没经过 rime 提交
        rimeEngine?.invalidatePredictions()
        directEnglishTracker.reset()
        val connection = targetInputConnection()
        val autoSpacePlan = if (connection != null && statsSource == CommitSource.TYPING) {
            planPanguAutoSpace(connection, text)
        } else {
            dev.yunluo.zheguang.core.AutoSpaceResult(text)
        }
        val commitUptime = SystemClock.uptimeMillis()
        lastImeCommitUptimeMs = commitUptime
        connection?.commitText(autoSpacePlan.text, 1)
        if (autoSpacePlan.anySpaceAdded) {
            rollbackStack.push(
                RollbackAction.AutoSpace(
                    committedWord = text,
                    leadingSpaceAdded = autoSpacePlan.leadingSpaceAdded,
                    trailingSpaceAdded = autoSpacePlan.trailingSpaceAdded,
                    internalSpacesAdded = autoSpacePlan.internalSpacesAdded,
                    createdAtMs = commitUptime,
                ),
            )
        }
        backspaceDemote.onNonTopCommit()
        recallDemoteWord = null
        recordCommit(text, source = statsSource)
        if (learn) {
            recordEnglishWord(text)
            recordChineseText(text)
            recordAppWord(text)
            if (text.contains('@') && !privateInput && !activeFieldDecision.disableLearning && ZgSettings.learnUserInput(this)) {
                if (loadAdaptiveEmailSuffixes().recordFromEmail(text)) {
                    adaptiveEmailSuffixesDirty = true
                    adaptiveEmailSuffixesRevision++
                    schedulePairFlush()
                }
            }
        } else {
            clearPredictionContext()
        }
        updateCandidates()
        // 数字页左列的符号条插完就重算一次算式结果
        scheduleFormulaPreview()
        scheduleEmailSuffixes()
        return autoSpacePlan.text
    }

    /** 插入符页选中的符号：原样上屏，不做中英文标点转换，按上下文补右半边配对符号。 */
    private fun insertPunctuation(text: String) {
        markHostEdit()
        val before = if (privateInput) "" else runCatching {
            targetInputConnection()?.getTextBeforeCursor(32, 0)
        }.getOrNull()?.toString().orEmpty()
        val close = if (!privateInput && ZgSettings.autoPairPunctuation(this)) {
            PunctuationPairs.closingOf(text, includeSymmetricQuotes = !chineseLike, beforeCursor = before)
        } else {
            null
        }
        if (close == null) {
            insertText(text)
            return
        }
        // 刚提交完组字时编辑器里的选区可能还没更新，别拿旧偏移 setSelection
        val caret = if (composition.isEmpty) targetInputConnection()?.let(::caretOffset) else null
        insertText(text + close)
        val connection = targetInputConnection() ?: return
        setCaretOrKey(connection, caret?.plus(text.length), -1)
    }

    /**
     * 组字中打进来的大写字母：原样留在气泡里，等这次组字一起上屏。
     *
     * 只允许拼音组字中的大写字母进入预编辑区域；其余字符或组字为空时返回 false，交给调用方上屏。
     */
    private fun queueLiteral(text: String): Boolean {
        // 重出候选的挑拣态不收原文：收起这一行，让调用方按普通上屏处理
        if (recallPicking) cancelRecallPicking()
        if (!PreeditText.isAllowedLiteral(text)) return false
        if (!chineseLike || shapeInput || composition.isEmpty) return false
        // 记下它前面打了几键：气泡里与上屏时都插在这个位置
        composition.literals.add(Composition.Literal(keyCount(), text))
        // 气泡编辑改的是编码，攒了原文就把光标收掉
        composition.caret = -1
        ZgTrace.on("text") { "原文留在气泡里 '$text' → 组字=$composing 原文=${composition.literalsText}" }
        updateCandidates()
        return true
    }

    /** 组字串里打了几个编码字符（音节分隔符不算）。 */
    private fun keyCount(): Int = composing.count { it != PreeditText.SEPARATOR[0] }

    /** 编码前面被吃掉或退回一段：攒下的原文位置跟着挪。 */
    private fun shiftLiterals(dropKeys: Int) {
        if (dropKeys == 0 || composition.literals.isEmpty()) return
        for (index in composition.literals.indices) {
            val literal = composition.literals[index]
            composition.literals[index] = literal.copy(keys = (literal.keys - dropKeys).coerceAtLeast(0))
        }
    }

    /**
     * 词面按攒下的原文切开：原文当初插在第几个音节后面，上屏时也落在那里。
     *
     * 一个音节出多个字、读音也推不出来时位置无从判断，原文一律接在最后。
     */
    private fun splitByLiterals(word: String, code: String): String {
        val literals = composition.literals
        if (literals.isEmpty()) return word
        // 一个音节出一个字才对得上位置；表情是代理对、拉丁词不是汉字，一律接在最后
        val chars = word.codePointCount(0, word.length)
        val bounds = literalBounds(code)
        if (bounds == null || bounds.size != chars || chars != word.length) {
            return word + composition.literalsText
        }
        val builder = StringBuilder()
        var from = 0
        for (literal in literals) {
            val cut = bounds.count { it <= literal.keys }.coerceIn(from, word.length)
            builder.append(word, from, cut).append(literal.text)
            from = cut
        }
        return builder.append(word, from, word.length).toString()
    }

    /**
     * 攒下的原文有没有把词面从中间切开。
     *
     * 切开了这两截就不是一个词（「ni，hc」是「你」和「该」），学下来会把标点两侧粘成一个词；
     * 原文只落在整串编码的头尾时照常学。
     */
    private fun literalsSplitWord(): Boolean {
        val total = keyCount()
        return composition.literals.any { it.keys > 0 && it.keys < total }
    }

    /** 编码里每个音节结束在第几键；一个音节不止一个字的方案（字形、九键）给不出，返回 null。 */
    private fun literalBounds(code: String): List<Int>? {
        if (shapeInput || nineDigitMode()) return null
        val syllables = when (inputMode) {
            InputMode.FULL -> SyllablePick.syllables(code, doublePinyin = false, PreeditText.SEPARATOR[0])
            else -> DoublePinyin.decode(code, pinyinEngineScheme()).firstOrNull()?.syllables.orEmpty()
        }
        if (syllables.isEmpty()) return null
        var keys = 0
        return syllables.map { syllable ->
            keys += variantKeys(listOf(syllable))
            keys
        }
    }

    /** 原样上屏的组字串里，原文按它的位置插进去；对不上位置时统统接在最后。 */
    private fun rawWithLiterals(raw: String): String {
        val literals = composition.literals
        if (literals.isEmpty()) return raw
        if (raw.length != keyCount()) return raw + composition.literalsText
        val builder = StringBuilder()
        var from = 0
        for (literal in literals) {
            val at = literal.keys.coerceIn(from, raw.length)
            builder.append(raw, from, at).append(literal.text)
            from = at
        }
        return builder.append(raw, from, raw.length).toString()
    }

    /** 退格退掉最后一段原文的最后一个字；表情这种多码点字符整个退，退空就把这一段去掉。 */
    private fun deleteLastLiteral() {
        val last = composition.literals.lastOrNull() ?: return
        val count = Graphemes.lastClusterLength(last.text).coerceIn(1, last.text.length)
        val text = last.text.dropLast(count)
        if (text.isEmpty()) {
            composition.literals.removeAt(composition.literals.lastIndex)
        } else {
            composition.literals[composition.literals.lastIndex] = last.copy(text = text)
        }
        ZgTrace.on("backspace") { "退掉气泡里的原文，剩 '${composition.literalsText}'" }
    }

    /** 底行逗号句号：组字中先把当前组字上屏，再走上下文智能标点提交（处理 3.14/12:30/https:// 与英文空格收回）。 */
    private fun commitPunctuation(mark: String) {
        if (queueLiteral(mark)) return
        val hadComposition = !composition.isEmpty
        if (!commitCompositionForText()) return
        // 标点是直接提交给编辑器的，rime 那边没有提交记录，联想要重新起
        rimeEngine?.invalidatePredictions()
        val committedText = commitSmartPunctuationText(mark, hadComposition = hadComposition, desktopExtras = false)
        recordCommit(committedText)
        recordEnglishWord(committedText)
        recordChineseText(committedText)
        if (!hadComposition) {
            directEnglishTracker.onText(committedText)?.let { learnEnglishWord(it) }
        } else {
            directEnglishTracker.reset()
        }
        if (hadComposition) {
            backspaceDemote.appendTrailing(committedText)
        } else {
            backspaceDemote.onNonTopCommit()
            recallDemoteWord = null
        }
        if (hadComposition) updateCandidates()
        maybeAutoCapitalizeEnglish()
    }

    /** 不能留在气泡里的字符：先把当前组字上屏，再提交字符并按需刷新候选栏。 */
    private fun commitAfterComposition(text: String) {
        if (recallPicking) cancelRecallPicking()
        val hadComposition = !composition.isEmpty
        if (!commitCompositionForText()) return
        commitDirectText(text, hadComposition)
        if (hadComposition) updateCandidates()
    }

    /** 直接上屏字符前先把当前组字落定；连接不可用导致没落定成功时返回 false。 */
    private fun commitCompositionForText(): Boolean {
        if (composition.isEmpty) return true
        commitCompositionNow()
        return composition.isEmpty
    }

    /** 不经组字的直接上屏：统计与中英联想上下文一起记，rime 没经手时作废它的预测段。 */
    private fun commitDirectText(text: String, hadComposition: Boolean = false) {
        val connection = targetInputConnection()
        clearRollbackState()
        val autoSpacePlan = if (connection != null && text.isNotEmpty() && pairClosingOf(text) == null) {
            planPanguAutoSpace(connection, text)
        } else {
            dev.yunluo.zheguang.core.AutoSpaceResult(text)
        }
        if (connection != null && autoSpacePlan.anySpaceAdded) {
            markHostEdit()
            val commitUptime = SystemClock.uptimeMillis()
            lastImeCommitUptimeMs = commitUptime
            val keepCaretBeforeTrailing = autoSpacePlan.trailingSpaceAdded && text.length == 1
            if (keepCaretBeforeTrailing) {
                val caret = if (hadComposition) null else caretOffset(connection)
                connection.beginBatchEdit()
                try {
                    connection.commitText(autoSpacePlan.text, 1)
                    setCaretOrKey(connection, caret?.plus(autoSpacePlan.text.length - 1), -1)
                } finally {
                    connection.endBatchEdit()
                }
            } else {
                connection.commitText(autoSpacePlan.text, 1)
            }
            rollbackStack.push(
                RollbackAction.AutoSpace(
                    committedWord = text,
                    leadingSpaceAdded = autoSpacePlan.leadingSpaceAdded,
                    trailingSpaceAdded = autoSpacePlan.trailingSpaceAdded,
                    internalSpacesAdded = autoSpacePlan.internalSpacesAdded,
                    trailingSpaceAfterCursor = keepCaretBeforeTrailing,
                    createdAtMs = commitUptime,
                ),
            )
        } else {
            commitPunctuationText(text, hadComposition)
        }
        if (hadComposition) {
            backspaceDemote.appendTrailing(text)
        } else {
            backspaceDemote.onNonTopCommit()
            recallDemoteWord = null
        }
        recordCommit(text)
        recordChineseText(text)
        recordEnglishWord(text)
        if (!hadComposition) {
            directEnglishTracker.onText(text)?.let { learnEnglishWord(it) }
        } else {
            directEnglishTracker.reset()
        }
        rimeEngine?.invalidatePredictions()
    }

    /** 该给这段文字补的右半边标点；只有中文键盘才补，英文与日语、隐私输入框、开关关掉都不补。 */
    private fun pairClosingOf(text: String): Char? {
        if (!chineseLike || privateInput || !ZgSettings.autoPairPunctuation(this)) return null
        return PunctuationPairs.closingOf(text)
    }

    /** 上屏一段文字，整段是一个左标点时把右半边一起补上，光标落在两个标点中间。 */
    private fun commitPunctuationText(text: String, hadComposition: Boolean = false) {
        val connection = targetInputConnection() ?: return
        if (skipPairedClosing(connection, text, hadComposition)) return
        val close = pairClosingOf(text)
        if (close == null) {
            connection.commitText(text, 1)
            return
        }
        // 光标要落的位置在上屏前就算好，上屏后再读编辑器可能还是旧文本；
        // 刚提交过组字时旧选区偏移已过时，改走方向键回退一格
        val caret = if (hadComposition) null else caretOffset(connection)
        connection.beginBatchEdit()
        try {
            connection.commitText(text + close, 1)
            setCaretOrKey(connection, caret?.plus(text.length), -1)
        } finally {
            connection.endBatchEdit()
        }
    }

    /** 光标后正好是同一个右半边标点时只把光标跳过它，不再重复上屏。 */
    private fun skipPairedClosing(connection: InputConnection, text: String, hadComposition: Boolean = false): Boolean {
        if (!chineseLike || privateInput || !ZgSettings.autoPairPunctuation(this)) return false
        if (!PunctuationPairs.isClosing(text)) return false
        val after = runCatching { connection.getTextAfterCursor(1, 0) }.getOrNull()?.toString()
        if (after.isNullOrEmpty() || after[0] != text[0]) return false
        val target = if (hadComposition) null else caretOffset(connection)?.plus(1)
        setCaretOrKey(connection, target, 1)
        return true
    }

    /** 光标在整段文本里的绝对位置；编辑器只给局部文本或有选区时返回 null。 */
    private fun caretOffset(connection: InputConnection): Int? {
        val extracted = runCatching { connection.getExtractedText(ExtractedTextRequest(), 0) }.getOrNull()
            ?: return null
        if (extracted.startOffset != 0) return null
        val start = extracted.selectionStart
        if (start < 0 || start != extracted.selectionEnd) return null
        return start
    }

    /** 把光标放到 [offset]；位置算不出来或编辑器不认，就按 [direction] 发一次方向键。 */
    private fun setCaretOrKey(connection: InputConnection, offset: Int?, direction: Int) {
        if (offset != null && setCaret(connection, offset)) return
        stepCaretByKey(connection, direction)
    }

    /** 直接改选区把光标放到 [offset]，编辑器不认就返回 false。 */
    private fun setCaret(connection: InputConnection, offset: Int): Boolean =
        runCatching { connection.setSelection(offset, offset) }.getOrDefault(false)

    /** 拿不到绝对位置时用方向键挪一格。 */
    private fun stepCaretByKey(connection: InputConnection, direction: Int) {
        val keyCode = if (direction < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    /** 按键落定后重算候选栏里的算式结果；用得着的时候才排一次。 */
    /** 键盘上现在有没有数字键区（数字页，或九键分体的数字半边）；算式实时结果只在有数字键时给。 */
    private val numberKeysVisible: Boolean
        get() = page == Page.NUMBER || (page == Page.LETTERS && appliedNineSplit != null)

    private val formulaPreviewRunnable = Runnable { refreshFormulaPreview() }
    private val emailSuffixRunnable = Runnable { refreshEmailSuffixes() }

    private fun scheduleFormulaPreview() {
        if (privateInput && formulaPreview == null && beforeCursorSmartPreview == null) return
        if (!::root.isInitialized) return
        root.removeCallbacks(formulaPreviewRunnable)
        root.post(formulaPreviewRunnable)
    }

    /** 按光标前的算式或单位/金额/进制转换刷新候选栏里的结果；支持数字页、全键盘与实体键盘。 */
    private fun refreshFormulaPreview() {
        // 隐私输入框里不读光标前文本：密码片段不能出现在候选栏上
        val eligible = !privateInput && composition.isEmpty && (page == Page.LETTERS || page == Page.NUMBER)
        val before = if (eligible) {
            runCatching { targetInputConnection()?.getTextBeforeCursor(FormulaCalc.MAX_SCAN, 0) }
                .getOrNull()?.toString().orEmpty()
        } else {
            ""
        }
        val nextFormula = if (eligible && before.isNotEmpty() && ZgSettings.formulaCalcEnabled(this)) {
            if (numberKeysVisible) {
                FormulaCalc.preview(before, truncated = before.length >= FormulaCalc.MAX_SCAN)
            } else {
                FormulaCalc.previewAnywhere(
                    before = before,
                    truncated = before.length >= FormulaCalc.MAX_SCAN,
                    requireExplicitEquals = false,
                )
            }
        } else {
            null
        }
        val nextSmart = if (eligible && nextFormula == null && before.isNotEmpty()) {
            SmartConversions.forBeforeCursor(before, LocalDateTime.now()).firstOrNull()
        } else {
            null
        }
        if (nextFormula == formulaPreview && nextSmart == beforeCursorSmartPreview) return
        formulaPreview = nextFormula
        beforeCursorSmartPreview = nextSmart
        updateCandidates()
    }

    /** 把候选栏里那条算式或智能转换结果上屏。 */
    private fun commitFormulaPreview() {
        val text = formulaPreview ?: beforeCursorSmartPreview ?: return
        formulaPreview = null
        beforeCursorSmartPreview = null
        deleteUndo = null
        dismissPredictions()
        commitDirectText(text)
        updateCandidates()
    }

    /** 收起候选栏里的算式或智能转换结果，等输入变了再出来。 */
    private fun dismissFormulaPreview() {
        if (formulaPreview == null && beforeCursorSmartPreview == null) return
        formulaPreview = null
        beforeCursorSmartPreview = null
        updateCandidates()
    }

    /** 邮箱后缀补全能不能占候选栏这一行。 */
    private fun emailRowActive(composingActive: Boolean): Boolean =
        !composingActive &&
            (page == Page.LETTERS || page == Page.NUMBER) &&
            !privateInput &&
            emailSuffixMatch != null &&
            !inlineRowActive(composingActive) &&
            !(!hardwareBar && page == Page.LETTERS && pasteSuggestion != null) &&
            !(formulaPreview != null || beforeCursorSmartPreview != null) &&
            !handwritingBarActive

    /** 按键落定或光标变化后重算光标前的邮箱后缀候选。 */
    private fun scheduleEmailSuffixes() {
        if (!::root.isInitialized) return
        root.removeCallbacks(emailSuffixRunnable)
        root.post(emailSuffixRunnable)
    }

    /** 检测光标前是否出现「@」或「@域名前缀」，刷新邮箱后缀候选。 */
    private fun refreshEmailSuffixes() {
        val before = if (
            privateInput || !composition.isEmpty ||
            (page != Page.LETTERS && page != Page.NUMBER) ||
            !ZgSettings.emailSuffixEnabled(this)
        ) {
            null
        } else {
            runCatching { targetInputConnection()?.getTextBeforeCursor(EmailSuffixes.MAX_SCAN, 0) }
                .getOrNull()?.toString()
        }
        val next = if (before.isNullOrEmpty()) {
            emailSuffixDismissedKey = null
            emailSuffixBeforeKey = null
            null
        } else {
            if (emailSuffixDismissedKey != null && emailSuffixDismissedKey != before) {
                emailSuffixDismissedKey = null
            }
            emailSuffixBeforeKey = before
            if (emailSuffixDismissedKey == before) null else loadAdaptiveEmailSuffixes().match(before)
        }
        if (next == emailSuffixMatch) return
        emailSuffixMatch = next
        updateCandidates()
    }

    /** 选中候选栏里的邮箱后缀：补全剩余域名并记住个人偏好域名。 */
    private fun commitEmailSuffix(suffix: String) {
        val match = emailSuffixMatch ?: return
        val completion = EmailSuffixes.completion(match.prefix, suffix)
        emailSuffixMatch = null
        emailSuffixDismissedKey = null
        emailSuffixBeforeKey = null
        deleteUndo = null
        dismissPredictions()
        if (!privateInput && !activeFieldDecision.disableLearning && ZgSettings.learnUserInput(this)) {
            if (loadAdaptiveEmailSuffixes().recordDomain(suffix)) {
                adaptiveEmailSuffixesDirty = true
                adaptiveEmailSuffixesRevision++
                schedulePairFlush()
            }
        }
        val connection = targetInputConnection()
        if (completion.deleteBefore > 0 && connection != null) {
            connection.beginBatchEdit()
            try {
                connection.deleteSurroundingText(completion.deleteBefore, 0)
                commitDirectText(completion.insertText)
            } finally {
                connection.endBatchEdit()
            }
        } else {
            commitDirectText(completion.insertText)
        }
        updateCandidates()
    }

    /** 收起当前邮箱后缀候选，等光标前文本变化后再重新触发。 */
    private fun dismissEmailSuffixes() {
        if (emailSuffixMatch == null) return
        emailSuffixDismissedKey = emailSuffixBeforeKey
        emailSuffixMatch = null
        updateCandidates()
    }

    /** 面板右上角的撤销图标。 */
    private fun undoButton(): View = EditGlyphButton(this, EditGlyph.UNDO, theme.keyText, UNDO_BUTTON_DP).apply {
        contentDescription = "撤销"
        isClickable = true
        setOnClickListener { handleTextEdit(TextEditAction.UNDO) }
    }

    private fun handleTextEdit(action: TextEditAction) {
        val connection = targetInputConnection() ?: return
        markHostEdit()
        commitCompositionNow()
        if (action != TextEditAction.BACKSPACE) {
            backspaceDemote.reset()
            recallDemoteWord = null
        }
        when (action) {
            TextEditAction.CURSOR_UP -> moveEditCaretByKey(connection, KeyEvent.KEYCODE_DPAD_UP, -1)
            TextEditAction.CURSOR_DOWN -> moveEditCaretByKey(connection, KeyEvent.KEYCODE_DPAD_DOWN, 1)
            TextEditAction.CURSOR_LEFT -> moveEditCaret(connection, -1)
            TextEditAction.CURSOR_RIGHT -> moveEditCaret(connection, 1)
            TextEditAction.LINE_START -> moveEditCaretToLineEdge(connection, start = true)
            TextEditAction.LINE_END -> moveEditCaretToLineEdge(connection, start = false)
            TextEditAction.TOGGLE_SELECT -> toggleEditSelection(connection)
            TextEditAction.SELECT_ALL -> if (performEditMenu(connection, android.R.id.selectAll, action)) {
                startEditSelection(connection, collapse = false)
            }

            TextEditAction.COPY -> if (editorHasSelection(connection)) performEditMenu(connection, android.R.id.copy, action)
            TextEditAction.CUT -> if (editorHasSelection(connection)) performEditMenu(connection, android.R.id.cut, action)
            TextEditAction.PASTE -> performEditMenu(connection, android.R.id.paste, action)
            TextEditAction.BACKSPACE -> handleBackspace()
            TextEditAction.UNDO -> undoEdit(connection)
        }
        refreshTextEditPanel()
    }

    /** 按编辑器当前选区刷新面板上的选择状态与复制、剪切是否可用。 */
    private fun refreshTextEditPanel() {
        val panel = textEditPanel ?: return
        if (!::panelHost.isInitialized || panelHost.currentKey != PANEL_TEXT_EDIT) return
        panel.setSelectionActive(editorHasSelection(targetInputConnection()))
        panel.setSelecting(editSelecting)
    }

    /** 编辑器里有选区；先看它报告过的端点，拿不到再问一次。 */
    private fun editorHasSelection(connection: InputConnection?): Boolean {
        if (editorSelectionStart >= 0 && editorSelectionEnd > editorSelectionStart) return true
        if (connection == null) return false
        return !runCatching { connection.getSelectedText(0) }.getOrNull().isNullOrEmpty()
    }

    /** 左右箭头：选择模式下从锚点扩一格，否则把光标挪一格。 */
    private fun moveEditCaret(connection: InputConnection, direction: Int) {
        if (!editSelecting) {
            if (stepSelection(connection, direction)) return
            moveEditCaretByKey(connection, if (direction < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT, direction)
            return
        }
        val extracted = readExtractedText(connection)
        val anchor = selectionAnchor(extracted)
        val text = extracted?.text
        if (extracted == null || text == null || anchor == null) {
            moveEditCaretByKey(connection, if (direction < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT)
            return
        }
        val focus = selectionFocus(extracted, anchor)
        val target = when {
            direction < 0 && focus > 0 -> focus - Character.charCount(Character.codePointBefore(text, focus))
            direction > 0 && focus < text.length -> focus + Character.charCount(Character.codePointAt(text, focus))
            else -> return
        }
        runCatching { connection.setSelection(anchor, target) }
    }

    /** 行首、行尾：按提取到的整段文本算，拿不到就发 MOVE_HOME / MOVE_END。 */
    private fun moveEditCaretToLineEdge(connection: InputConnection, start: Boolean) {
        val extracted = readExtractedText(connection)
        val text = extracted?.text
        val caret = if (start) extracted?.selectionStart else extracted?.selectionEnd
        if (text == null || caret == null || caret < 0 || caret > text.length) {
            moveEditCaretByKey(connection, if (start) KeyEvent.KEYCODE_MOVE_HOME else KeyEvent.KEYCODE_MOVE_END)
            return
        }
        val target = if (start) {
            if (caret == 0) 0 else text.lastIndexOf('\n', caret - 1).let { if (it < 0) 0 else it + 1 }
        } else {
            text.indexOf('\n', caret).let { if (it < 0) text.length else it }
        }
        val anchor = selectionAnchor(extracted) ?: target
        runCatching { connection.setSelection(anchor, target) }
    }

    /** 发方向键给编辑器；选择模式下带 Shift 扩展选区。 */
    private fun moveEditCaretByKey(connection: InputConnection, keyCode: Int, guardDirection: Int = 0) {
        // 文本边界上的方向键会被应用拿去挪焦点，这一侧没字就不发
        if (guardDirection != 0 && !hasTextInDirection(connection, guardDirection)) return
        val meta = if (editSelecting) KeyEvent.META_SHIFT_ON else 0
        connection.sendKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, keyCode, 0, meta))
        connection.sendKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, keyCode, 0, meta))
    }

    /** 「开始选择」：记下当前光标当锚点，再按一次就退出选择模式。 */
    private fun toggleEditSelection(connection: InputConnection) {
        if (editSelecting) {
            editSelecting = false
            editSelectAnchor = -1
            return
        }
        startEditSelection(connection)
    }

    private fun startEditSelection(connection: InputConnection, collapse: Boolean = true) {
        editSelecting = true
        val extracted = readExtractedText(connection)
        // 全选之后再收成光标就把刚选好的范围弄没了，只有从光标起选时才收
        editSelectAnchor = (if (collapse) extracted?.selectionEnd else extracted?.selectionStart) ?: -1
        if (!collapse || editSelectAnchor < 0) return
        runCatching { connection.setSelection(editSelectAnchor, editSelectAnchor) }
    }

    /** 扩展选区时不动的那一端；编辑器没给过光标位置就返回 null，交给方向键那条路。 */
    private fun selectionAnchor(extracted: ExtractedText?): Int? {
        if (!editSelecting) return null
        if (editSelectAnchor >= 0) return editSelectAnchor
        editSelectAnchor = extracted?.selectionEnd ?: -1
        return editSelectAnchor.takeIf { it >= 0 }
    }

    /** 选区按方向该动的那个端点。 */
    private fun selectionFocus(extracted: ExtractedText, anchor: Int): Int = when (anchor) {
        extracted.selectionStart -> extracted.selectionEnd
        extracted.selectionEnd -> extracted.selectionStart
        else -> anchor
    }

    /** 整段文本与选区；编辑器只给了局部文本时返回 null。 */
    private fun readExtractedText(connection: InputConnection): ExtractedText? {
        val extracted = runCatching { connection.getExtractedText(ExtractedTextRequest(), 0) }.getOrNull()
        if (extracted == null || extracted.startOffset != 0) return null
        return extracted
    }

    /** 走编辑器的文本编辑菜单动作，应用不认就提示一下。 */
    private fun performEditMenu(connection: InputConnection, actionId: Int, action: TextEditAction): Boolean {
        val ok = runCatching { connection.performContextMenuAction(actionId) }.getOrDefault(false)
        if (!ok) toast("当前应用不支持${action.label}")
        return ok
    }

    /** 撤销：先试编辑器的撤销菜单动作，不认就发 Ctrl+Z。 */
    private fun undoEdit(connection: InputConnection) {
        if (runCatching { connection.performContextMenuAction(android.R.id.undo) }.getOrDefault(false)) return
        connection.sendKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z, 0, KeyEvent.META_CTRL_ON))
        connection.sendKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_Z, 0, KeyEvent.META_CTRL_ON))
    }

    /** 剪贴板出现新内容：提取意图卡片（验证码/URL/电话/单号）并喂给话题缓存，键盘开着就摆到工具栏上。 */
    private fun offerClipboardText(text: String, stamp: Long, fromCloud: Boolean = false) {
        if (text.isBlank()) return
        val handled = if (fromCloud) {
            clipboardRepository.isCloudHandled(text, stamp)
        } else {
            clipboardRepository.isHandled(text, stamp)
        }
        if (handled) return
        val nowMs = System.currentTimeMillis()
        val intent = ClipboardIntent.extract(
            text = text,
            nowMs = nowMs,
            copyStampMs = stamp,
            isSystemSensitive = false,
        ) ?: return
        val noPersonalized = privateInput || activeFieldDecision.disableLearning ||
            ((currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        // 验证码允许复制与云同步，但不喂入打字话题缓存（避免 6 位验证码污染联想/实体记忆）
        if (!intent.sensitive && !noPersonalized) {
            sessionTopicCache.ingestClipboard(
                text = text,
                copiedAtMs = if (stamp > 0L) stamp else nowMs,
                nowMs = nowMs,
                privateInput = false,
                sensitive = false,
            )
        }
        // 隐私输入框里不把剪贴板内容摆出来
        if (privateInput) return
        if (!::keyboardView.isInitialized || !isInputViewShown) return
        // 实体键盘候选栏只放候选，不摆剪贴板建议
        if (hardwareBar) return
        // 面板已经盖住工具条这一行，粘贴在面板里点就行
        if (::panelHost.isInitialized && panelHost.isPanelVisible) return
        // 普通/云端剪贴板（含短信/聊天验证码）已入历史并支持云同步：
        // 保留智能提取的 `[验证码 482916]` 胶囊与 2 分钟 TTL，并走正常的已读/云端已读标记（仅 EXTRA_IS_SENSITIVE 才标 sensitive=true）
        val candidate = ClipboardPasteSuggestion.fromIntent(
            intent = intent,
            stamp = stamp,
            fromCloud = fromCloud,
            sensitive = false,
            rawText = text,
        )
        val existingSuggestion = pasteSuggestion
        if (fromCloud) {
            if (!composition.isEmpty) {
                val prevPending = pendingCloudPaste
                if (prevPending == null || stamp >= prevPending.stamp) {
                    pendingCloudPaste = candidate
                }
                return
            }
            if (existingSuggestion != null && existingSuggestion.fromCloud && stamp <= existingSuggestion.stamp) {
                return
            }
        }
        // 云端建议顶上来了，挂起的那条就不必再接上
        if (fromCloud) pendingCloudPaste = null
        pasteSuggestion = candidate
        ZgTrace.on("clipboard") {
            val preview = if (intent.sensitive) "len=${intent.primaryText.length}" else "'${intent.primaryText.take(24)}'"
            "${if (fromCloud) "云端剪贴板建议" else "剪贴板建议"} badge='${intent.badge}' $preview 共 ${text.length} 字"
        }
        updateCandidates()
    }

    /** 系统标记 `EXTRA_IS_SENSITIVE` 的敏感剪贴板只摆一次性提示：组字中先挂起等待本轮结束，不静默丢弃；不上云、不入历史。 */
    private fun offerSensitivePaste(text: String, stamp: Long) {
        if (text.isBlank()) return
        if (stamp > 0L && stamp == sensitivePasteShown) return
        // 隐私输入框里不把剪贴板内容摆出来
        if (privateInput) return
        if (!::keyboardView.isInitialized || !isInputViewShown) return
        if (hardwareBar) return
        if (::panelHost.isInitialized && panelHost.isPanelVisible) return
        val nowMs = System.currentTimeMillis()
        val intent = ClipboardIntent.extract(
            text = text,
            nowMs = nowMs,
            copyStampMs = stamp,
            isSystemSensitive = true,
        ) ?: return
        val suggestion = ClipboardPasteSuggestion.fromIntent(
            intent = intent,
            stamp = stamp,
            fromCloud = false,
            sensitive = true,
            rawText = text,
        )
        // 组字中先挂起，组字结束后自动展示（2 分钟 TTL 内有效）
        if (!composition.isEmpty) {
            pendingSensitivePaste = suggestion
            return
        }
        pasteSuggestion = suggestion
        ZgTrace.on("clipboard") { "敏感剪贴板建议 badge='${intent.badge}' '${intent.primaryText.take(4)}…' 共 ${text.length} 字" }
        updateCandidates()
    }

    /** 剪贴板建议画到候选栏上了，记成已提示，同一次复制不再重复摆、重启输入法也不再出现。 */
    private fun markPasteSuggestionShown(suggestion: ClipboardPasteSuggestion) {
        // 敏感内容一个标记都不落盘，只在内存里记这次复制已经摆过
        if (suggestion.sensitive) {
            if (suggestion.stamp > 0L) sensitivePasteShown = suggestion.stamp
            return
        }
        val raw = suggestion.rawText
        val handled = if (suggestion.fromCloud) {
            clipboardRepository.isCloudHandled(raw, suggestion.stamp)
        } else {
            clipboardRepository.isHandled(raw, suggestion.stamp)
        }
        if (handled) return
        if (suggestion.fromCloud) {
            clipboardRepository.markCloudHandled(raw, suggestion.stamp)
        } else {
            clipboardRepository.markHandled(raw, suggestion.stamp)
        }
    }

    /** 收起剪贴板建议，工具条回到键盘顶上。 */
    private fun dismissPasteSuggestion() {
        val suggestion = pasteSuggestion ?: return
        // 用户自己收起也算看过：敏感内容只在内存里记一笔，不落 prefs
        if (suggestion.sensitive && suggestion.stamp > 0L) sensitivePasteShown = suggestion.stamp
        pasteSuggestion = null
        if (::candidateBar.isInitialized) updateCandidates()
    }

    /** 把剪贴板建议的内容上屏，建议随之消失；[full] 为真时提交剪贴板原始全文而非提取后的片段。 */
    private fun pasteClipboardSuggestion(full: Boolean = false) {
        val suggestion = pasteSuggestion ?: return
        pasteSuggestion = null
        // 粘贴之后先别急着出联想，用户可能还要接着粘
        predictionsSuppressed = true
        feedback.pick(candidateBar)
        val commit = suggestion.resolveCommit(full = full)
        // 敏感内容不往 prefs 里记标记，直接上屏
        if (commit.sensitive) {
            insertText(commit.text, learn = false, statsSource = commit.source)
            updateCandidates()
            return
        }
        if (commit.fromCloud) {
            clipboardRepository.markCloudHandled(commit.rawText, commit.stamp)
        } else if (clipboardRepository.currentText() == commit.rawText) {
            clipboardRepository.markHandled(commit.rawText, clipboardRepository.currentStamp())
        }
        insertText(commit.text, learn = false, statsSource = commit.source)
        updateCandidates()
    }

    /** 剪贴板建议的文字：压成单行并截断，图标由候选栏自己画。 */
    private fun pastePreviewOf(text: String): String {
        val flat = text.replace(WHITESPACE, " ").trim()
        return if (flat.length > PASTE_PREVIEW_MAX) flat.take(PASTE_PREVIEW_MAX) + "…" else flat
    }

    /** 面板里点了一条剪贴板记录：文本直接插入，图片走输入连接提交。 */
    private fun commitClipEntry(entry: ClipEntry) {
        val connection = targetInputConnection() ?: return
        markHostEdit()
        val text = entry.text
        // 从剪贴板面板粘过的当前内容，也不再摆到工具栏上
        if (text != null) {
            if (entry.fromCloud) {
                clipboardRepository.markCloudHandled(text, entry.time)
            } else if (clipboardRepository.currentText() == entry.key) {
                clipboardRepository.markHandled(text, clipboardRepository.currentStamp())
            }
        }
        if (text != null) {
            // 剪贴板里的整段文字不进用户词对、应用词频与输入统计
            insertText(text, learn = false, statsSource = CommitSource.CLIPBOARD_PASTE)
            return
        }
        // 图片走 InputConnection 提交，先把组字和已选文字落字
        commitCompositionNow()
        val uri = entry.uri ?: return
        val editorInfo = currentInputEditorInfo ?: return
        val mime = entry.mime.ifEmpty { "image/*" }
        val description = ClipDescription("剪贴板图片", arrayOf(mime))
        val committed = runCatching {
            InputConnectionCompat.commitContent(
                connection,
                editorInfo,
                InputContentInfoCompat(uri, description, null),
                InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION,
                null,
            )
        }.getOrDefault(false)
        if (committed) return
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val copied = runCatching {
            manager.setPrimaryClip(ClipData.newUri(contentResolver, "剪贴板图片", uri))
        }.isSuccess
        val pasted = copied && runCatching {
            connection.performContextMenuAction(android.R.id.paste)
        }.getOrDefault(false)
        if (!pasted) toast("当前应用不支持粘贴图片")
    }

    private fun commitWord(word: String) {
        ZgTrace.on("commit") {
            "word='$word' composing=$composing 已选='${composition.pickedText}' 候选=${candidates.size} rime=${usesRime()}"
        }
        // 没有组字就不上屏：整页视图里残留的旧候选会走到这里
        if (composing.isEmpty()) return
        // 这条候选是快捷短语的名字：编码本身不上屏，只把内容写进输入框
        quickPhraseText[word]?.let { text ->
            commitQuickPhrase(text)
            return
        }
        // 这条候选是智能日期/农历/金额/单位/进制转换：编码本身不上屏，直接插入转换结果不污染词典
        if (word in smartConversionCandidates) {
            commitSmartConversion(word)
            return
        }
        // 这条候选是符号名打出来的符号：编码本身不上屏，只把符号写进输入框
        if (symbolCandidate != null && word == symbolCandidate) {
            commitSymbol(word)
            return
        }
        // 实体键盘二号位选中「猜你想打」整句：直接按猜测整句上屏
        if (hardwareBar && sentenceGuessCandidate != null && word == sentenceGuessCandidate) {
            commitSentenceGuess()
            return
        }
        clearSentenceGuess()
        // 选了候选就是往前走了，之前删掉的那段不再撤销回来
        deleteUndo = null
        clearRollbackState()
        lastAutoEnglishSpace = false
        lastEnglishSpaceAtMs = 0L
        // 多音节里只选了一部分：先留在气泡里，等整串编码都选完再一起上屏
        val rest = when {
            chinese -> remainderAfter(word)
            japanese -> japaneseRemainder(word, composing.toString())
            else -> null
        }
        if (rest != null) {
            pickSyllable(word, rest)
            return
        }
        val connection = targetInputConnection()
        if (connection == null) {
            ZgTrace.on("commit") { "没有输入连接，保留组字 '$word'" }
            return
        }
        val currentInput = composing.toString()
        val pending = composition.pickedText
        // 这一轮选出来的词面；攒下的原文按它当初的位置夹在里面一起上屏
        val composed = pending + word
        val literals = composition.literalsText
        val fullText = pending + splitByLiterals(word, currentInput)
        // 字形输入：这段码选中了这个字，下次同样几笔就排在前面；笔画模式同步写入前缀级个人词频历史
        val recordedShape = recordShapeLearned(currentInput, word)
        val recordedStroke = recordStrokeHistory(word)
        val topCandidateAtCommit = candidates.firstOrNull()
        val wasTopCandidate = topCandidateAtCommit == word
        val commitContext = rerankerContext(includePicked = true)
        val commitCode = priorityInputCode(currentInput).orEmpty()
        val prevChineseAtCommit = lastChineseText
        val prevEnglishAtCommit = lastEnglishWord
        val prevContextAtCommit = recentChinese.takeLast(4)
        val pkgAtCommit = currentInputEditorInfo?.packageName
        val commitNowMs = System.currentTimeMillis()
        val commitNowSec = commitNowMs / 1000L
        val noPersonalized = privateInput || activeFieldDecision.disableLearning ||
            ((currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        // 原文全部落在编码末尾（如 shishi, → 事实，）时，删完尾巴再删词本身也算退格原词
        val totalKeys = keyCount()
        val tailOnlyLiterals = composition.literals.isEmpty() ||
            composition.literals.all { it.keys >= totalKeys }
        // 字形输入没有拼音可选，这段码不参与学习
        val stepSyllables = if (chinese && !shapeInput) resolveChosenSyllables(word, currentInput) else emptyList()
        val nativeStrokeCommit = strokeMode && StrokeEngine.isLoaded() && StrokeEngine.shared.isAvailable
        if (nativeStrokeCommit) {
            // 原生笔画引擎直出候选，不再占用 Rime JNI 锁；联想交由 PredictionFusion 独立驱动
            rimeEngine?.invalidatePredictions()
        } else if ((chineseLike || japanese) && usesRime()) {
            val hasEmojiPiece = CandidateOrder.isEmoji(word) ||
                composition.picked.any { CandidateOrder.isEmoji(it.text) }
            if (chinese && composition.picked.isNotEmpty() && !hasEmojiPiece) {
                // 分段选完的整串交给 rime 按原分段重放，让它把几段合成新词写进用户词典，
                // 下次输入同样的编码立刻能出（自定义短语那条路要等空闲同步）
                // 九键重放要用读音字母而不是数字码，否则 rime 按数字切出的读音与用户选的不一致；
                // 双拼那侧必须保持原来的方案码，所以只对九键转换，推不出读音的片段退回原输入
                val nine = nineDigitMode()
                val pieces = composition.picked.map { picked ->
                    picked.text to if (nine) picked.syllables.joinToString("").ifEmpty { picked.input } else picked.input
                } + (word to if (nine) stepSyllables.joinToString("").ifEmpty { currentInput } else currentInput)
                val learned = rimeEngine?.commitPieces(pieces) ?: false
                ZgTrace.on("userdict") { "rime 造词 '$fullText' pieces=$pieces ok=$learned" }
                if (!learned) rimeEngine?.reset()
            } else {
                // 纠错候选换成它的变体编码再选，rime 按正确读音记词
                val source = if (chinese) correctionSourceOf(word, currentInput) else null
                if (source != null) rimeEngine?.setInput(source)
                rimeEngine?.selectCandidate(word, source ?: currentInput)
            }
            if (japanese) rimeEngine?.reset()
        }
        // 日语没有拼音，只按罗马音记下选过的词：下次同一串编码它直接排第一条
        if (japanese && !literalsSplitWord()) learnJapaneseWord(word, currentInput)
        // 粤拼的词库是粤语用字，只按输入码记下选过的词
        if (cantonese && !literalsSplitWord()) learnCantoneseWord(word, currentInput)
        // 中英/数字混排盘古之白自动空格（默认关闭，仅在用户开启设置且处于安全非代码/非密码场景时启用，并压入撤销栈支持单键退格撤回）
        val autoSpacePlan = planPanguAutoSpace(connection, fullText)
        // 应用没接下这次上屏就保留组字，别把它清掉
        markHostEdit()
        val commitUptime = SystemClock.uptimeMillis()
        lastImeCommitUptimeMs = commitUptime
        if (!connection.commitText(autoSpacePlan.text, 1)) {
            ZgTrace.on("commit") { "commitText('${autoSpacePlan.text}') 返回 false" }
            return
        }
        if (autoSpacePlan.anySpaceAdded) {
            rollbackStack.push(
                RollbackAction.AutoSpace(
                    committedWord = fullText,
                    leadingSpaceAdded = autoSpacePlan.leadingSpaceAdded,
                    trailingSpaceAdded = autoSpacePlan.trailingSpaceAdded,
                    internalSpacesAdded = autoSpacePlan.internalSpacesAdded,
                    createdAtMs = commitUptime,
                ),
            )
        }
        recordCommit(composed, asWord = true)
        val commitComplete = completeCode(currentInput)
        // 联想上文与按应用常用词都是按普通话语料建的，粤拼不参与
        val strokePairRevBefore = if (strokeMode) chinesePairsRevision else 0L
        if (!cantonese) {
            recordChineseText(composed)
            recordAppWord(composed, explicitCode = commitCode.takeIf { it.isNotEmpty() && commitComplete })
        }
        lastStrokeLearn = if (strokeMode && literals.isEmpty() &&
            (recordedStroke || recordedShape || chinesePairsRevision > strokePairRevBefore)
        ) {
            PendingStrokeLearn(
                committedWord = composed,
                libraryWord = libraryWord(word),
                shapeCode = currentInput,
                recordedStrokeHistory = recordedStroke,
                recordedShapeLearned = recordedShape,
                pairContext = prevContextAtCommit.takeIf { it.isNotEmpty() },
                pairPrevious = prevChineseAtCommit,
                pairCount = if (chinesePairsRevision > strokePairRevBefore) 1 else 0,
                feedbackContext = null,
                feedbackWord = null,
                committedAtMs = commitUptime,
            )
        } else {
            null
        }
        // 攒下的原文单独记：它不属于词面，也不会进词频与联想词对
        if (literals.isNotEmpty()) {
            recordCommit(literals)
            recordChineseText(literals)
        }
        // 用户自己又把这个词打出来了：解除屏蔽，删掉的词还能再学会
        reviveBlocked(composed)
        // 英文上屏不经过 rime，别让下一次中文联想锚在更早的中文词上
        if (!chineseLike && !japanese) rimeEngine?.invalidatePredictions()
        directEnglishTracker.reset()
        // 英文单词模式与中文中英混输选中的纯英文词：记进英文自学习词表（保留大小写）
        if (!literalsSplitWord() && EnglishLearned.isPureEnglish(composed)) {
            learnEnglishWord(composed)
        }
        // 字形输入不接 App 层用户词库：字形码按双拼解码会学出伪拼音
        if (chinese && !shapeInput && !literalsSplitWord()) {
            if (pending.isNotEmpty()) {
                val allSyllables = composition.pickedSyllables + stepSyllables
                if (composed.length in 2..TypingStats.MAX_WORD_LENGTH &&
                    allSyllables.size == composed.length &&
                    composed.all { it in '一'..'鿿' }
                ) {
                    learnUserWord(composed, allSyllables.joinToString(" "))
                }
                if (isSingleHanChar(word) &&
                    stepSyllables.size == 1 &&
                    (!wasTopCandidate || libraryWord(word) in userWordSet ||
                        hasCompetingPriorityWord(currentInput, libraryWord(word), stepSyllables))
                ) {
                    learnUserWord(word, stepSyllables[0])
                }
            } else if (word.length in 1..TypingStats.MAX_WORD_LENGTH &&
                stepSyllables.size == word.length &&
                word.all { it in '一'..'鿿' }
            ) {
                val libWord = libraryWord(word)
                // 同码桶（含共享前缀桶如 uih）已有竞争学习词时，确认首选词（含单字）也同步累加真实使用次数，消除「首词倒挂死锁」
                if (!wasTopCandidate || libWord in userWordSet ||
                    hasCompetingPriorityWord(currentInput, libWord, stepSyllables)
                ) {
                    learnUserWord(word, stepSyllables.joinToString(" "))
                }
            }
        }
        // 逐字记下上屏的这几个字各自音节的编码，退格就一个字一个字往回重放候选。
        // 末尾带着原文时第一次退格删的是原文，重放对不上就不记，免得留一批按一次就作废的记录
        recallSteps = if (literals.isEmpty()) recallStepsFor(word, stepSyllables) else emptyList()
        noCorrectionCode = null
        recallPicking = false
        recallDemoteWord = null
        // 连续长时段打字时在句间软封顶大型 .gram 的进程 RSS（超过 64MB 才裁剪页表，热页留在内核页缓存）
        val activeEngine = rimeEngine
        if (activeEngine?.hasExternalGrammar == true && ++grammarCommitCounter >= GRAMMAR_PSS_CHECK_COMMITS) {
            grammarCommitCounter = 0
            statsScope.launch {
                val trimmedKb = activeEngine.trimGrammarMemory(evictCache = false, minRssMb = GRAMMAR_PSS_CAP_MB)
                if (trimmedKb > 0L) {
                    ZgTrace.on("grammar") { "连打周期封顶裁剪 .gram 映射 ${trimmedKb / 1024}MB" }
                }
            }
        }
        // 1-Shot 纠错记忆与 5 秒原子学习回滚
        val trailingForDemote = if (autoSpacePlan.trailingSpaceAdded) "$literals " else literals
        val canLearn = !noPersonalized && ZgSettings.learnUserInput(this)
        if (canLearn && chinese && !shapeInput && commitCode.isNotEmpty()) {
            val regret = loadContextualRegret()
            val replaceEvent = backspaceDemote.consumeReplaceEvent(
                chosenWord = word,
                code = commitCode,
                context = commitContext,
                nowMs = commitNowMs,
            )
            // 不完整前缀（如 uih）严禁写入 recordSkipTop1，避免单次选次选破坏首位肌肉记忆
            val skipRecordAllowed = commitComplete && commitContext.isNotEmpty() && run {
                if (candidateEvidences.isEmpty()) true else {
                    val topEv = candidateEvidences.firstOrNull()
                    val chosenEv = candidateEvidences.firstOrNull { it.text == word }
                    topEv?.coversWholeInput == true && (chosenEv == null || chosenEv.coversWholeInput)
                }
            }
            var regretUpdated = false
            when {
                replaceEvent != null -> {
                    regret.recordBackspaceReplace(
                        context = replaceEvent.context,
                        code = replaceEvent.code,
                        wrongWord = replaceEvent.wrongWord,
                        rightWord = replaceEvent.rightWord,
                        nowSec = commitNowSec,
                    )
                    regretUpdated = true
                }
                !wasTopCandidate && !topCandidateAtCommit.isNullOrEmpty() && topCandidateAtCommit != word -> {
                    if (skipRecordAllowed) {
                        regret.recordSkipTop1(
                            context = commitContext,
                            code = commitCode,
                            skippedTop1 = topCandidateAtCommit,
                            chosenWord = word,
                            nowSec = commitNowSec,
                        )
                        regretUpdated = true
                    }
                }
                else -> {
                    regret.recordIntentionalPick(
                        context = commitContext,
                        code = commitCode,
                        word = word,
                        nowSec = commitNowSec,
                    )
                    regretUpdated = true
                }
            }
            if (regretUpdated) {
                contextualRegretDirty = true
                contextualRegretRevision++
                schedulePairFlush()
            }
        }
        backspaceDemote.onCommitWithRollback(
            word = word,
            code = commitCode,
            context = commitContext,
            wasTopCandidate = wasTopCandidate && tailOnlyLiterals,
            trailing = trailingForDemote,
            nowMs = commitNowMs,
            onRollback = if (canLearn) {
                {
                    // 笔画模式的中文词对回滚已由 lastStrokeLearn / maybeUndoLastStrokeLearn 唯一归口，绝不双重扣减
                    if (!cantonese && !strokeMode) {
                        chineseWordPairs().decrement(prevContextAtCommit, prevChineseAtCommit, composed)
                        chinesePairsDirty = true
                        chinesePairsRevision++
                    }
                    if (!prevEnglishAtCommit.isNullOrBlank() && ENGLISH_WORD.matches(composed.trim())) {
                        englishWordPairs().decrement(prevEnglishAtCommit, composed.trim())
                        englishPairsDirty = true
                        englishPairsRevision++
                    }
                    if (!pkgAtCommit.isNullOrBlank()) {
                        loadAppWords().decrement(pkgAtCommit, composed)
                        appWordsDirty = true
                        appWordsRevision++
                    }
                    schedulePairFlush()
                }
            } else {
                null
            },
        )
        composition.clearAll()
        strokePanelFilterIndex = 0
        resetJapaneseConversion()
        candidates = emptyList()
        // 新上屏的词重新开一轮联想
        predictionsSuppressed = false
        recordEnglishWord(composed)
        maybeLearnPostVoiceEdit()
        // 提交新词后低优先级异步预热端侧 KV-Cache，让下一轮组字首键零重算命中前缀
        if (chinese && !japanese && !cantonese && !noPersonalized && SentenceGuessEngine.supportedAbi()) {
            val warmCtx = rerankerContext(includePicked = false)
            if (warmCtx.isNotEmpty()) SentenceGuessEngine.warmContext(warmCtx)
        }
        updateCandidates()
    }

    /**
     * 快捷短语上屏：这一整段编码就是要打的名字，编码本身不上屏，只把内容插进输入框。
     *
     * 已选片段与攒下的原文一起作废，不走词频与联想的学习。
     */
    private fun commitQuickPhrase(text: String) {
        ZgTrace.on("commit") { "快捷短语 composing=$composing 内容长度=${text.length}" }
        deleteUndo = null
        composition.clearAll()
        candidates = emptyList()
        recallPicking = false
        recallSteps = emptyList()
        noCorrectionCode = null
        quickPhraseText = emptyMap()
        insertText(text, learn = false, statsSource = CommitSource.QUICK_PHRASE)
    }

    /**
     * 符号上屏：这一整段编码就是符号的名字，编码本身不上屏，只把符号插进输入框。
     *
     * 已选片段与攒下的原文一起作废，不走词频与联想的学习。
     */
    private fun commitSymbol(symbol: String) {
        ZgTrace.on("commit") { "符号 composing=$composing 符号='$symbol'" }
        deleteUndo = null
        composition.clearAll()
        candidates = emptyList()
        recallPicking = false
        recallSteps = emptyList()
        noCorrectionCode = null
        symbolCandidate = null
        // 用过的符号进符页「常用」
        ZgSettings.addRecentSymbol(this, symbol)
        insertText(symbol, learn = false)
    }

    /** 协调预编辑胶囊与右侧「猜你想打」悬浮气泡的最大宽度，两者同时展示时互不遮挡。 */
    private fun updatePreeditRowWidths() {
        if (!::preeditView.isInitialized || preeditRowAvailableWidthPx <= 0) return
        val guessShown = ::guessBubbleView.isInitialized && guessBubbleView.visibility == View.VISIBLE
        if (!guessShown) {
            if (preeditView.maxWidth != preeditRowAvailableWidthPx) {
                preeditView.maxWidth = preeditRowAvailableWidthPx
            }
            return
        }
        val gapPx = (8f * resources.displayMetrics.density).toInt()
        val half = ((preeditRowAvailableWidthPx - gapPx) / 2).coerceAtLeast(1)
        if (preeditView.maxWidth != half) preeditView.maxWidth = half
        if (guessBubbleView.maxWidth != half) guessBubbleView.maxWidth = half
    }

    /** 取消挂起的「猜你想打」推理并收起手机端右上角气泡。 */
    private fun clearSentenceGuess() {
        sentenceGuessGen++
        sentenceGuessJob?.cancel()
        sentenceGuessJob = null
        sentenceGuessCandidate = null
        sentenceGuessInput = ""
        sentenceGuessBase = ""
        if (::guessBubbleView.isInitialized && guessBubbleView.visibility == View.VISIBLE) {
            guessBubbleView.hideGuess()
            updatePreeditRowWidths()
            if (isFloatingMode()) updateFloatingTouch()
            schedulePreeditLayout()
        }
    }

    /** 点击手机右上角猜测气泡或实体键盘选中二号位：直接上屏猜测整句，不让误敲拼音污染用户词典。 */
    private fun commitSentenceGuess() {
        val guessed = sentenceGuessCandidate ?: return
        if (composing.isEmpty()) {
            clearSentenceGuess()
            return
        }
        val currentInput = composing.toString()
        val pending = composition.pickedText
        val fullText = pending + splitByLiterals(guessed, currentInput)
        if (::guessBubbleView.isInitialized && guessBubbleView.visibility == View.VISIBLE) {
            feedback.pick(guessBubbleView)
        }
        deleteUndo = null
        composition.clearAll()
        candidates = emptyList()
        recallPicking = false
        recallSteps = emptyList()
        noCorrectionCode = null
        symbolCandidate = null
        clearSentenceGuess()
        rimeEngine?.reset()
        val committedGuess = insertText(fullText, learn = false)
        val guessCommittedAt = SystemClock.uptimeMillis()
        lastImeCommitUptimeMs = guessCommittedAt
        rollbackStack.push(
            RollbackAction.SentenceGuessCommit(
                committedText = committedGuess,
                originalComposing = currentInput,
                createdAtMs = guessCommittedAt,
            ),
        )
        updateCandidates()
    }

    /** 点选智能日期/农历/金额/单位/进制转换候选：直接插入结果，不污染用户拼音词典。 */
    private fun commitSmartConversion(text: String) {
        ZgTrace.on("commit") { "智能转换 composing=$composing 结果='$text'" }
        deleteUndo = null
        clearRollbackState()
        composition.clearAll()
        candidates = emptyList()
        smartConversionCandidates = emptySet()
        recallPicking = false
        recallSteps = emptyList()
        noCorrectionCode = null
        symbolCandidate = null
        clearSentenceGuess()
        rimeEngine?.reset()
        insertText(text, learn = false)
    }

    /** 将 `SmartConversions.forComposing(...)` 注入 2/3 号位（永不抢占第 1 位正常候选）。 */
    private fun injectSmartConversions(input: String, ordered: List<String>): List<String> {
        if (privateInput || !chineseLike || shapeInput || input.isEmpty() || ordered.isEmpty()) {
            smartConversionCandidates = emptySet()
            return ordered
        }
        val conversions = SmartConversions.forComposing(
            input = input,
            topCandidates = ordered.take(6),
            now = LocalDateTime.now(),
        )
        if (conversions.isEmpty()) {
            smartConversionCandidates = emptySet()
            return ordered
        }
        val existing = ordered.toHashSet()
        val toInsert = conversions.filter { it !in existing }.take(2)
        if (toInsert.isEmpty()) {
            smartConversionCandidates = emptySet()
            return ordered
        }
        smartConversionCandidates = toInsert.toHashSet()
        val out = ArrayList<String>(ordered.size + toInsert.size)
        out.add(ordered[0])
        out.addAll(toInsert)
        for (i in 1 until ordered.size) out.add(ordered[i])
        return out
    }

    private fun currentPunctLanguage(): PunctLanguage = when {
        japanese -> PunctLanguage.JAPANESE
        chineseLike -> PunctLanguage.CHINESE
        else -> PunctLanguage.ENGLISH
    }

    /**
     * 统一上下文智能标点上屏：支持数字/URL/版本号半角保持、中文平衡引号、自动配对、
     * 跳过重复右标点与英文自动尾空格收回，并把可回退动作压入 [rollbackStack]。
     */
    private fun commitSmartPunctuationText(
        raw: String,
        hadComposition: Boolean = false,
        desktopExtras: Boolean = false,
    ): String {
        val connection = targetInputConnection() ?: return raw
        val before = if (privateInput) "" else runCatching {
            connection.getTextBeforeCursor(64, 0)
        }.getOrNull()?.toString().orEmpty()
        val after = if (privateInput) "" else runCatching {
            connection.getTextAfterCursor(1, 0)
        }.getOrNull()?.toString().orEmpty()
        val autoPair = !privateInput && ZgSettings.autoPairPunctuation(this)
        val result = SmartPunctuation.resolve(
            raw = raw,
            language = currentPunctLanguage(),
            beforeCursor = before,
            afterCursor = after,
            quoteState = hardwareQuotes,
            autoPair = autoPair,
            englishAutoPair = autoPair,
            hasAutoTrailingSpace = lastAutoEnglishSpace,
            desktopExtras = desktopExtras,
        )
        hardwareQuotes = result.nextQuoteState
        lastAutoEnglishSpace = false
        lastEnglishSpaceAtMs = 0L

        if (result.skipClosing) {
            val targetCaret = if (hadComposition) null else caretOffset(connection)?.plus(1 - result.deleteBefore)
            connection.beginBatchEdit()
            try {
                if (result.deleteBefore > 0) connection.deleteSurroundingText(result.deleteBefore, 0)
                setCaretOrKey(connection, targetCaret, 1)
            } finally {
                connection.endBatchEdit()
            }
            return raw
        }

        val caret = if (hadComposition || result.cursorOffsetFromEnd <= 0) null else caretOffset(connection)
        markHostEdit()
        val punctUptime = SystemClock.uptimeMillis()
        lastImeCommitUptimeMs = punctUptime
        connection.beginBatchEdit()
        try {
            if (result.deleteBefore > 0) connection.deleteSurroundingText(result.deleteBefore, 0)
            if (result.text.isNotEmpty()) connection.commitText(result.text, 1)
            if (result.cursorOffsetFromEnd > 0) {
                val target = caret?.let { it - result.deleteBefore + result.text.length - result.cursorOffsetFromEnd }
                setCaretOrKey(connection, target, -result.cursorOffsetFromEnd)
            }
        } finally {
            connection.endBatchEdit()
        }
        if (result.autoPairedClose != null || result.retractedSpace || result.rollbackOriginal != null) {
            rollbackStack.push(
                RollbackAction.AutoPunct(
                    committedText = result.text,
                    originalText = result.rollbackOriginal ?: raw,
                    autoPairedClose = result.autoPairedClose,
                    retractedSpace = result.retractedSpace,
                    createdAtMs = punctUptime,
                ),
            )
        }
        return result.text.ifEmpty { raw }
    }

    /** 英文句首/词首/全大写自动 Shift（受「首字母大写」开关控制，智能避开 Mr./Dr./e.g. 等缩写，密码/URL/代码框自动禁用）。 */
    private fun maybeAutoCapitalizeEnglish(rebuild: Boolean = true) {
        if (!ZgSettings.englishAutoCapitalize(this)) return
        if (!english || page != Page.LETTERS || shiftState != ShiftState.OFF ||
            privateInput || hardwareBar
        ) {
            return
        }
        if (EnglishFluency.resolveEnglishAutoCapMode(activeFieldDecision) == AutoCapMode.NONE) return
        val before = runCatching {
            targetInputConnection()?.getTextBeforeCursor(32, 0)
        }.getOrNull() ?: return
        if (
            EnglishFluency.shouldAutoCapitalizeEnglish(
                beforeCursor = before,
                fieldDecision = activeFieldDecision,
                enabled = true,
                privateInput = privateInput,
            )
        ) {
            shiftState = ShiftState.ONCE
            if (rebuild && ::keyboardView.isInitialized) rebuildLayout("英文句首大写")
        }
    }

    private fun clearRollbackState() {
        rollbackStack.clear()
    }

    /** 执行统一退格撤销栈输出的单步编辑回退指令。 */
    private fun applyRollbackInstruction(
        connection: InputConnection,
        action: RollbackAction,
        instruction: RollbackInstruction,
    ) {
        markHostEdit()
        lastImeCommitUptimeMs = SystemClock.uptimeMillis()
        feedback.pick(candidateBar)
        connection.beginBatchEdit()
        try {
            if (instruction.deleteBefore > 0 || instruction.deleteAfter > 0) {
                connection.deleteSurroundingText(instruction.deleteBefore, instruction.deleteAfter)
            }
            if (instruction.insertBeforeCursor.isNotEmpty()) {
                connection.commitText(instruction.insertBeforeCursor, 1)
            }
        } finally {
            connection.endBatchEdit()
        }
        if (action is RollbackAction.GlideCommit) {
            clearEnglishGlideFix(refresh = false)
        }
        if (instruction.restoreComposing.isNotEmpty()) {
            composition.clearAll()
            composing.append(instruction.restoreComposing)
            correctedCacheKey = ""
        }
        backspaceDemote.reset()
        recallDemoteWord = null
        updateCandidates()
    }

    /** 监测语音定稿后 20 秒内用户的手动改错，累积 3 次自动晋升为持久化语音纠错规则。 */
    private fun maybeLearnPostVoiceEdit() {
        val original = lastVoiceCommittedText
        if (original.isEmpty() || privateInput || activeFieldDecision.disableLearning) return
        val elapsed = SystemClock.uptimeMillis() - lastVoiceCommittedAtMs
        if (elapsed > 20_000L) {
            lastVoiceCommittedText = ""
            return
        }
        val before = runCatching {
            targetInputConnection()?.getTextBeforeCursor(original.length + 16, 0)
        }.getOrNull()?.toString().orEmpty()
        if (before.length < original.length) return
        val edited = before.takeLast(original.length)
        if (edited == original) return
        val observation = postVoiceEditLearner.recordPostVoiceEdit(original, edited) ?: return
        lastVoiceCommittedText = edited
        lastVoiceCommittedAtMs = SystemClock.uptimeMillis()
        if (observation.shouldPromote) {
            val ruleLine = observation.formatRuleLine()
            val existing = ZgSettings.voiceCorrectionRules(this)
            if (existing.lineSequence().none { it.trim() == ruleLine }) {
                val updated = if (existing.isBlank()) ruleLine else "${existing.trimEnd()}\n$ruleLine"
                ZgSettings.setVoiceCorrectionRules(this, updated)
                scope.launch(Dispatchers.IO) { refreshVoiceCorrector() }
                ZgTrace.on("voice") { "自动晋升语音纠错规则: $ruleLine" }
            }
        }
    }

    /** 输入停顿约 200ms 后在独立 `:inference` 进程中异步执行「猜你想打」。 */
    private fun scheduleSentenceGuess(input: String, topCandidate: String?, reading: String) {
        if (!ZgSettings.sentenceGuessEnabled(this) ||
            !chinese || japanese || cantonese || shapeInput || privateInput ||
            recallPicking || topCandidate.isNullOrEmpty() || input.isEmpty()
        ) {
            clearSentenceGuess()
            return
        }
        val inputKind = when {
            nineDigitMode() -> GuessInputKind.NINE_KEY
            !fullPinyinInput() -> GuessInputKind.DOUBLE_PINYIN
            else -> GuessInputKind.FULL_PINYIN
        }
        val cleanInput = engineInput(input)
        if (!SentenceGuessScorer.shouldTrigger(cleanInput, topCandidate, inputKind)) {
            clearSentenceGuess()
            return
        }
        // 相同编码与首选已经算过且结果仍在，直接复用，不重复触发
        if (sentenceGuessInput == input && sentenceGuessBase == topCandidate && sentenceGuessCandidate != null) return

        sentenceGuessGen++
        val gen = sentenceGuessGen
        sentenceGuessJob?.cancel()
        sentenceGuessCandidate = null
        sentenceGuessInput = ""
        if (::guessBubbleView.isInitialized && guessBubbleView.visibility == View.VISIBLE) {
            guessBubbleView.hideGuess()
            updatePreeditRowWidths()
        }

        val preceding = rerankerContext(includePicked = true)
        val traditionalOn = ZgSettings.traditionalEnabled(this)
        val scheme = pinyinEngineScheme()
        val neighbors = correctionNeighbors
        val protected = protectedSentenceWords(topCandidate)
        val request = SentenceGuessRequest(
            candidate = topCandidate,
            rawInput = cleanInput,
            reading = reading,
            precedingContext = preceding,
            inputKind = inputKind,
            doublePinyinScheme = scheme,
            traditional = traditionalOn,
            protectedWords = protected,
        )
        sentenceGuessJob = scope.launch {
            delay(SentenceGuessModels.DEBOUNCE_MS)
            if (gen != sentenceGuessGen || composing.toString() != input) return@launch
            val guessed = SentenceGuessEngine.guess(this@ZheGuangImeService, request, neighbors)
            ZgTrace.on("guess") { "input=$input top=$topCandidate guessed=${guessed.orEmpty()}" }
            if (gen != sentenceGuessGen || composing.toString() != input) return@launch
            if (candidates.firstOrNull() != topCandidate || guessed.isNullOrEmpty() || guessed == topCandidate ||
                libraryWord(guessed) in blockedWords || guessed in blockedWords
            ) return@launch
            sentenceGuessCandidate = guessed
            sentenceGuessInput = input
            sentenceGuessBase = topCandidate
            if (hardwareBar) {
                val updated = BarCandidates.withGuess(candidates, guessed)
                candidates = updated
                candidateViews = candidateViewsOf(updated, input)
                bindHardwareBar(input, candidateViews, keepPage = false)
            } else if (::guessBubbleView.isInitialized &&
                page != Page.PUNCTUATION && page != Page.CANDIDATES &&
                preeditView.visibility == View.VISIBLE
            ) {
                guessBubbleView.showGuess(guessed)
                updatePreeditRowWidths()
                if (isFloatingMode()) updateFloatingTouch()
                schedulePreeditLayout()
            }
        }
    }

    /**
     * 上屏后留给「退格重出候选」的逐字记录：每个字配它那个音节在当前方案下的编码，最后一个字在最前面。
     *
     * 字形输入、日语、非中文、拉丁候选与密码框不记；字的个数与音节数对不上、或某个音节编不出码时也不记。
     */
    private fun recallStepsFor(word: String, syllables: List<String>): List<BackspaceRecall.Step> {
        if (!chinese || japanese || shapeInput || !usesRime() || privateInput) return emptyList()
        if (word.isEmpty() || MixedCandidates.isLatin(word)) return emptyList()
        if (!word.all { it in '一'..'鿿' }) return emptyList()
        return BackspaceRecall.steps(word, syllables, ::syllableCode)
    }

    /** 一个音节在当前方案下的编码：全拼原样、双拼编成码、九键换成数字码。 */
    private fun syllableCode(syllable: String): String = when (inputMode) {
        InputMode.NINE -> UserWordCode.nineDigits(listOf(syllable))
        InputMode.FULL -> UserWordCode.full(listOf(syllable))
        else -> UserWordCode.double(listOf(syllable), pinyinEngineScheme())
    }

    /**
     * 候选只覆盖部分编码时剩下的编码。
     *
     * 按引擎给出的拼写算出这条候选吃掉几键，剩下的继续组字；整串都吃掉时返回 null。
     */
    private fun remainderAfter(candidate: String): String? {
        // 笔画 / 仓颉的一段码整个是一个字，没有「吃掉一半编码」这回事；注音一个音节一个字，能按音节切
        if (shapeInput && inputMode != InputMode.ZHUYIN) return null
        // 拉丁候选一律吃掉剩下的全部编码，不做部分选字
        if (MixedCandidates.isLatin(candidate)) return null
        val input = composing.toString()
        val total = input.count { it != PreeditText.SEPARATOR[0] }
        val consumed = consumedKeys(candidate, input)
        ZgTrace.on("commit") { "remainder candidate='$candidate' consumed=$consumed total=$total input='$input'" }
        if (consumed <= 0 || consumed >= total) return null
        val rest = SyllablePick.dropKeys(input, consumed, PreeditText.SEPARATOR[0])
        return rest.ifEmpty { null }
    }

    /** 候选吃掉的按键数：优先用引擎拼写，表情按挂靠原词换算，单字候选没有拼写时按候选字数和首条候选的切分推算。 */
    private fun consumedKeys(candidate: String, input: String): Int {
        // 表情候选没有自己的拼写与汉字长度，按挂靠原词换算消耗的输入键数（用户手动加的带拼音表情词仍优先走自身拼写）
        if (CandidateOrder.isEmoji(candidate) &&
            chosenSyllables(candidate).isEmpty() &&
            correctionSourceOf(candidate, input) == null &&
            (rimeEngine?.correctedConsumedKeys(candidate) ?: -1) <= 0
        ) {
            val ignored = buildSet {
                symbolCandidate?.let(::add)
                sentenceGuessCandidate?.let(::add)
            }
            val anchor = CandidateOrder.emojiAnchorOf(candidates, candidate, candidateEmojiByWord, ignored)
            if (anchor != null && anchor != candidate) {
                return consumedKeys(anchor, input)
            }
        }
        // 注音的码是注音符号，按输入自己切出的音节数算
        if (inputMode == InputMode.ZHUYIN) return zhuyinConsumedKeys(candidate, input)
        val remaining = input.count { it != PreeditText.SEPARATOR[0] }
        correctionSourceOf(candidate, input)?.let { source ->
            val syllables = correctionSyllables(candidate, source)
            if (syllables.isEmpty()) return remaining
            return Correction.mapConsumed(input, source, variantKeys(syllables)).coerceAtMost(remaining)
        }
        rimeEngine?.correctedConsumedKeys(candidate)?.takeIf { it > 0 }?.let { consumed ->
            return consumed.coerceAtMost(remaining)
        }
        val engineSyllables = chosenSyllables(candidate)
        // 双拼按编码算出来的键数不能超过输入里还剩的键，否则部分选字会留下多余编码
        if (inputMode == InputMode.FULL) {
            val separator = PreeditText.SEPARATOR[0]
            if (engineSyllables.isNotEmpty()) {
                val fuzzy = if (ZgSettings.fuzzyPinyinEnabled(this)) {
                    ZgSettings.fuzzyPinyinRules(this)
                } else {
                    emptySet()
                }
                val aligned = SyllablePick.consumedFullPinyinKeys(
                    input = input,
                    syllables = engineSyllables,
                    separator = separator,
                    fuzzyIds = fuzzy,
                )
                if (aligned > 0) return aligned.coerceAtMost(remaining)
            }
            val hanCount = pureHanCount(candidate)
            if (hanCount > 0) {
                val typed = SyllablePick.syllables(input, doublePinyin = false, separator)
                if (hanCount <= typed.size) {
                    return typed.take(hanCount).sumOf { it.length }.coerceAtMost(remaining)
                }
            }
            return engineSyllables.sumOf { it.length }.coerceAtMost(remaining)
        }
        val syllables = engineSyllables.ifEmpty { guessedSyllables(candidate, input) }
        if (syllables.isEmpty()) return 0
        return when (inputMode) {
            // 九键已确认的读音可能比按下的数字短（近音读音），按键数按读法自己记的位数算
            InputMode.NINE -> nineConsumedKeys(syllables, remaining)
            else -> DoublePinyin.encode(syllables, pinyinEngineScheme()).length.coerceAtMost(remaining)
        }
    }

    /** 纯汉字候选的字数（含扩展区）；含非汉字时返回 0。 */
    private fun pureHanCount(word: String): Int {
        if (word.isEmpty()) return 0
        var count = 0
        var index = 0
        while (index < word.length) {
            val cp = word.codePointAt(index)
            if (Character.UnicodeScript.of(cp) != Character.UnicodeScript.HAN) return 0
            count++
            index += Character.charCount(cp)
        }
        return count
    }

    /** 九键下候选吃掉的数字位数：对得上的已确认读音按它记的位数算，其余按音节字母数。 */
    private fun nineConsumedKeys(syllables: List<String>, remaining: Int): Int {
        val fixed = composition.fixed
        var used = 0
        var index = 0
        while (index < syllables.size && index < fixed.size && fixed[index].letters == syllables[index]) {
            used += fixed[index].digits
            index++
        }
        for (rest in syllables.drop(index)) used += rest.length
        return used.coerceAtMost(remaining)
    }

    /**
     * 注音下候选吃掉的按键数。
     *
     * 判不出来（输入切不出音节、候选不是汉字）时算整串都吃掉，交给上屏。
     */
    private fun zhuyinConsumedKeys(candidate: String, input: String): Int =
        ZhuyinTones.consumedKeys(candidate, input)
            ?: input.count { it != PreeditText.SEPARATOR[0] }

    /**
     * 部分选字吃掉前 [keys] 位数字后，只摘掉被吃掉的那几个已确认读音。
     *
     * 边界正好落在两个读音之间时后面的读音接着用；切在某个读音中间时位数已经对不上，整份作废。
     */
    private fun dropFixedWithin(keys: Int) {
        var used = 0
        var index = 0
        while (index < composition.fixed.size && used + composition.fixed[index].digits <= keys) {
            used += composition.fixed[index].digits
            index++
        }
        if (used < keys) {
            composition.fixed.clear()
        } else if (index > 0) {
            composition.fixed.subList(0, index).clear()
        }
    }

    /** 引擎没给候选拼写时，按输入编码和首条候选的切分推候选对应的音节。 */
    private fun guessedSyllables(word: String, rawInput: String): List<String> {
        val chars = word.count { it in '一'..'鿿' }
        if (chars <= 0) return emptyList()
        val top = topSpelling.split(PreeditText.SEPARATOR).filter { it.isNotEmpty() }
        if (inputMode == InputMode.NINE) {
            // 数字码本身就能拆出读法：已确认的音节照抄，剩下的数字按音节表切，别去借别的候选的切分
            val fixed = composition.fixed
            val tail = NineKeySyllables.spellDigits(
                digits = nineRestDigits(rawInput, fixed),
                prevSyllable = fixed.lastOrNull()?.letters,
                bigram = SyllableBigram,
            )
                .split(PreeditText.SEPARATOR)
                .filter { part -> part.isNotEmpty() }
            val decoded = fixed.map { it.letters } + tail
            if (decoded.size >= chars) return decoded.take(chars)
            val listed = candidates.asSequence()
                .map { nineSpellingOf(it).split(PreeditText.SEPARATOR).filter { part -> part.isNotEmpty() } }
                .firstOrNull { it.size >= chars }
            if (listed != null) return listed.take(chars)
            return top.take(chars)
        }
        val decoded = when (inputMode) {
            InputMode.FULL -> SyllablePick.syllables(rawInput, doublePinyin = false, PreeditText.SEPARATOR[0])
            else -> rawInput.split(PreeditText.SEPARATOR)
                .filter { it.isNotEmpty() }
                .flatMap { segment ->
                    DoublePinyin.decode(segment, pinyinEngineScheme(), limit = 1)
                        .firstOrNull()?.syllables.orEmpty()
                }
        }
        if (decoded.size >= chars) return decoded.take(chars)
        if (top.size >= chars) return top.take(chars)
        return decoded.take(chars)
    }

    /** 引擎给出的候选拼写切成的音节表，取不到时为空。 */
    private fun chosenSyllables(word: String): List<String> =
        nineSpellingOf(word).split(PreeditText.SEPARATOR).filter { it.isNotEmpty() }

    /** 记住这次选中的词，剩下的编码继续组字；整串选完才一起上屏。 */
    private fun pickSyllable(word: String, rest: String) {
        val input = composing.toString()
        val wasTopCandidate = candidates.firstOrNull() == word
        // 字形输入的码不是拼音，解不出音节，也进不了学习词库
        val stepSyllables = if (chinese && !shapeInput) resolveChosenSyllables(word, input) else emptyList()
        if (chinese && !shapeInput &&
            isSingleHanChar(word) &&
            stepSyllables.size == 1 &&
            (!wasTopCandidate || libraryWord(word) in userWordSet)
        ) {
            learnUserWord(word, stepSyllables[0])
        }
        val consumed = input.substring(0, (input.length - rest.length).coerceIn(0, input.length))
        composition.picked.add(Composition.Picked(word, stepSyllables, consumed))
        // 前面这一段编码被吃掉了，攒下的原文位置跟着往前挪
        shiftLiterals(consumed.count { it != PreeditText.SEPARATOR[0] })
        // 正在气泡里编辑时，光标也跟着前面被吃掉的编码往前挪，不然会停在错的位置
        if (composition.caret >= 0) {
            composition.caret = (composition.caret - consumed.count { it != PreeditText.SEPARATOR[0] }).coerceAtLeast(0)
        }
        // 只丢掉被这一条吃掉的那部分已确认读音，后面钉下的读音接着用
        dropFixedWithin(consumed.count { it != PreeditText.SEPARATOR[0] })
        composing.clear()
        composing.append(rest)
        resetJapaneseConversion()
        ZgTrace.on("commit") { "选中 '$word' 留在气泡里，继续组字 '$rest'" }
        updateCandidates()
    }

    /** 清掉已选中但还没上屏的文字。 */
    private fun clearPicked() {
        composition.picked.clear()
    }

    /**
     * 只把已选的文字上屏，剩下的编码不管。
     *
     * 数字页这种整页切换会把组字丢掉，已经挑好的字不能跟着一起丢。
     */
    private fun commitPickedOnly() {
        // 攒下的原文排在已选文字后面，一起落屏
        val text = composition.pickedText + composition.literalsText
        if (text.isEmpty()) return
        val connection = targetInputConnection() ?: return
        if (!connection.commitText(text, 1)) return
        backspaceDemote.onNonTopCommit()
        recallDemoteWord = null
        recordCommit(text)
        recordChineseText(text)
        clearPicked()
    }

    /** 把当前组字连同已选文字一起上屏，供插入文字或标点前调用。 */
    private fun commitCompositionNow() {
        // 退格重出的候选只能空格或点选上屏：别的东西要插进来时只收起这一行，不连带上屏首选
        if (recallPicking) {
            cancelRecallPicking()
            return
        }
        if (composition.isEmpty) return
        if (composing.isNotEmpty()) {
            commitWord(currentCompositionWord())
        }
        // 候选只覆盖一部分时，剩下的编码按原文补上，避免丢输入
        if (!composition.isEmpty) {
            commitRawInput()
        }
    }

    /**
     * 字形输入的分词：把当前这段的候选定下来放进气泡，接着打下一个字。
     *
     * 一段就是一个字，所以只认单字候选；还没有候选（这几笔凑不出字）时什么也不做。
     */
    private fun pickShapeSegment() {
        if (composing.isEmpty()) return
        val picked = candidates.firstOrNull() ?: return
        if (picked.length != 1) return
        composition.picked.add(Composition.Picked(picked, emptyList(), composing.toString()))
        recordShapeLearned(composing.toString(), picked)
        recordStrokeHistory(picked)
        composing.clear()
        strokePanelFilterIndex = 0
        candidates = emptyList()
        topSpelling = ""
        ZgTrace.on("commit") { "分词定字 '$picked'，已选='${composition.pickedText}'" }
        updateCandidates()
    }

    /** 退回上一段已选的文字和它吃掉的编码。 */
    private fun restoreLastPick() {
        if (composition.picked.isEmpty()) return
        val last = composition.picked.removeAt(composition.picked.lastIndex)
        val restoredKeys = last.input.count { it != PreeditText.SEPARATOR[0] }
        shiftLiterals(-restoredKeys)
        if (composition.caret >= 0) {
            composition.caret += restoredKeys
        }
        composition.fixed.clear()
        composing.insert(0, last.input)
    }

    /** 本次选中文字对应的全拼音节；优先取候选自带的拼写提示与置顶词拼写，没有时按输入解码兜底。 */
    private fun resolveChosenSyllables(word: String, rawInput: String): List<String> {
        correctionSourceOf(word, rawInput)?.let { source ->
            correctionSyllables(word, source).takeIf { it.isNotEmpty() }?.let { return it }
        }
        return chosenSyllables(word).ifEmpty { guessedSyllables(word, rawInput) }
    }

    /**
     * 错字纠正改出来的候选：它在变体里用到的编码越过了改动的位置；
     * 只用到改动之前那段的（如 jintain 里的「进」）不算。
     */
    private fun correctedWords(
        code: String,
        base: List<String>,
        variants: List<Pair<InputVariant, List<String>>>,
    ): Set<String> {
        val engineWords by lazy { base.toHashSet() }
        return buildSet {
            for ((variant, list) in variants) {
                if (variant.input !in correctionResult.typoInputs) continue
                val unchanged = code.commonPrefixWith(variant.input).length
                for (word in list) {
                    val syllables = correctionSyllables(word, variant.input)
                    val corrected = if (syllables.isEmpty()) {
                        word !in engineWords
                    } else {
                        variantKeys(syllables) > unchanged
                    }
                    if (corrected) add(word)
                }
            }
        }
    }

    /** 一串音节在当前方案下占几个键。 */
    private fun variantKeys(syllables: List<String>): Int =
        if (inputMode == InputMode.FULL) {
            syllables.sumOf { it.length }
        } else {
            DoublePinyin.encode(syllables, pinyinEngineScheme()).length
        }

    /** 这串组字下要画纠错角标的候选。 */
    private fun correctionMarksFor(input: String): Set<String> =
        if (correctionSourcesInput == input) correctionMarks else emptySet()

    /** 纠错或模糊音候选来自的变体编码；不是这类候选时为 null。 */
    private fun correctionSourceOf(word: String, input: String): String? =
        if (correctionSourcesInput == input) correctionSources[word] else null

    /** 纠错候选在它那个变体里的拼写音节，取不到时为空。 */
    private fun correctionSyllables(word: String, source: String): List<String> =
        normalizeSpelling(rimeEngine?.probeSpellingOf(source, word).orEmpty())
            .split(PreeditText.SEPARATOR)
            .filter { it.isNotEmpty() }

    /**
     * 把新造的词或用户主动选中的多字词写进用户词库。
     *
     * 同时更新候选置顶索引，下次输入同样编码时它排第一条；不推 rime 短语表，
     * 避免学一个词就重建整张短语表。
     */
    private fun learnUserWord(word: String, pinyin: String) {
        // 用户在设置 > 词库关掉了「学习输入」，或者这里是密码/无痕等禁学习输入框
        if (learningDisabled || !ZgSettings.learnUserInput(this)) return
        val normalized = UserWords.normalizePinyin(pinyin)
        // 词库统一存简体，繁体模式下学会的词也按简体记，切回简体不会再冒出来一份繁体
        val target = libraryWord(word)
        if (target.isEmpty() || normalized.isEmpty()) return
        userWordSet.add(target)
        val sessionKey = "$target\t$normalized"
        val existingInBaseIndex = run {
            val lookupMode = indexMode ?: inputMode
            val lookupScheme = indexScheme ?: pinyinEngineScheme()
            val probeEntry = UserWordEntry(target, normalized, 1)
            val code = priorityCodesOf(probeEntry, lookupMode, lookupScheme).firstOrNull()
            code?.let { c ->
                userPriorityIndex.lookup(c).firstOrNull { it.word == target && it.pinyin == normalized }
            }
        }
        val oldCount = sessionLearnedMap[sessionKey]?.count ?: existingInBaseIndex?.count ?: 0
        if (existingInBaseIndex == null || sessionKey in autoLearnedOnlyKeys) {
            sessionAutoLearnedKeys.add(sessionKey)
        }
        val entry = UserWordEntry(target, normalized, (oldCount + 1).coerceAtMost(UserWords.MAX_COUNT))
        sessionLearnedMap[sessionKey] = entry
        val now = SystemClock.elapsedRealtime()
        val recentStamp = lastRecentLearnedAt.updateAndGet { prev -> if (now > prev) now else prev + 1L }
        val prevLearned = recentlyLearnedAt.put(sessionKey, recentStamp)
        val unixSec = System.currentTimeMillis() / 1000L
        if (unixSec > 0L) lastUsedSecMap[target] = unixSec
        if (prevLearned != null && now - prevLearned in 0..UserPriorityOrder.SHORT_REPEAT_WINDOW_MS) {
            recentBurstAt[target] = now
        }
        // 只更新这个词命中的编码桶，别让下一个键为了一个词或十万条词库重建整张索引
        addToUserPriorityIndex(entry)
        pendingLearned.add(target)
        correctedCacheKey = ""
        val pinToRimeTop = shouldPromoteEntry(entry, now)
        val isManual = sessionKey in manualUserKeys
        ZgTrace.on("userdict") { "造词学习 word='$word' pinyin='$normalized' count=${entry.count} pin=$pinToRimeTop" }
        statsScope.launch {
            // 服务销毁会取消这个 scope，学到的词仍要落盘
            withContext(NonCancellable) {
                runCatching {
                    val learned = userDictWriteMutex.withLock {
                        val saved = userDictRepository.learnAndGetEntry(target, normalized)
                        if (unixSec > 0L) userDictRepository.recordLastUsed(target, unixSec)
                        // 与落盘同一把锁里推进代次，之后读到的快照一定包含这个词
                        learnedGenerationOf[target] = learnedGeneration.incrementAndGet()
                        saved
                    } ?: return@runCatching
                    val inSystemDict = isInSystemDict(target, rimeEngine?.ensureSentenceLexicon())
                    val compose = UserPriorityOrder.canComposeInScriptDict(
                        learned,
                        manual = isManual,
                        inSystemDict = inSystemDict,
                    )
                    RimePhraseTable.entry(target, normalized, learned.count)?.let {
                        rimeEngine?.upsertUserWord(it, pinToTop = pinToRimeTop, compose = compose)
                    }
                    if (target.length >= 2 && (compose || learned.count >= UserPriorityOrder.SYSTEM_WORD_PROMOTE_COUNT)) {
                        withContext(Dispatchers.Main) {
                            if (target in userWordSet) {
                                if (compose) sentenceUserWords.add(target)
                                if (learned.count >= UserPriorityOrder.SYSTEM_WORD_PROMOTE_COUNT) {
                                    sentenceUserKeys.add(sessionKey)
                                }
                            }
                        }
                    }
                }.onSuccess {
                    pendingLearned.remove(target)
                }.onFailure {
                    Log.w(TAG, "learn user word failed: $word ($normalized)", it)
                }
            }
        }
    }

    /** 长按候选：自己的词走真删，词库自带的词记进屏蔽名单。 */
    private fun promptDeleteUserWord(word: String) {
        ZgTrace.on("userdict") { "长按候选 '$word' 组字='$composing' 用户词=${userPriorityEntries.size}" }
        if (composing.isEmpty()) return
        if ((english && englishWordMode || chineseLike) && isEnglishLearned(word)) {
            if (!::deleteDialog.isInitialized) return
            markOverlayOpened()
            deleteDialog.show(
                title = "删除学过的英文词",
                message = "「$word」会从学习词库里移除，以后不再出现在候选栏。再把它打一遍就会回来。",
            ) { forgetEnglishWord(word) }
            return
        }
        // 删不了的词长按直接没反应：联想词、非中文、单字（删了就再也打不出来）与表情候选
        if (!chineseLike) return
        // 词库存简体，繁体候选先归一再去比对与删除
        val target = libraryWord(word)
        val strokeLearned = strokeMode && isStrokeLearnedChar(word, target)
        val userWord = target in userWordSet || userPriorityEntries.any { it.word == target } || strokeLearned
        val blockable = deletableWord(target)
        if (!blockable && !userWord) return
        if (!::deleteDialog.isInitialized) return
        markOverlayOpened()
        if (userWord) {
            // 自己的词走原来那套：rime 用户词典记删除标记，各份词库里的同名条目一起清；单字只忘掉学习权重，不进屏蔽名单
            deleteDialog.show(
                title = if (blockable) "删除自造词" else "忘记学到的字",
                message = if (blockable) {
                    "「$word」会从用户词库里移除，以后不再出现在候选栏。再把它打一遍就会回来。"
                } else {
                    "「$word」会从学习词库里移除，恢复原本候选顺序。"
                },
            ) { deleteUserWord(target, block = blockable, rawWord = word) }
        } else {
            // 词库自带的词只进屏蔽名单，词库文件与 rime 状态一个都不碰
            deleteDialog.show(
                title = "删除候选词",
                message = "「$word」以后不再出现在候选栏，其他候选不受影响。再把它打一遍就会回来。",
            ) { blockWord(target) }
        }
    }

    /** 能不能删：两个字以上的汉字词；单字删了就再也打不出来，表情与拉丁候选也不在屏蔽范围里。 */
    private fun deletableWord(word: String): Boolean =
        word.codePointCount(0, word.length) >= 2 && CandidateOrder.hasHan(word)

    /** 清理指定词在应用词库与上下文悔恨表中的残留，避免删词/屏蔽后仍借道浮出或污染排序。 */
    private fun purgeWordFromLocalMemories(word: String, rawWord: String = word) {
        val libWord = libraryWord(word)
        var changed = false
        val aw = loadAppWords()
        if (aw.removeWord(word)) changed = true
        if (rawWord != word && aw.removeWord(rawWord)) changed = true
        if (libWord != word && libWord != rawWord && aw.removeWord(libWord)) changed = true
        if (changed) {
            appWordsDirty = true
            appWordsRevision++
        }
        var regretChanged = false
        val regret = loadContextualRegret()
        if (regret.removeWord(word)) regretChanged = true
        if (rawWord != word && regret.removeWord(rawWord)) regretChanged = true
        if (libWord != word && libWord != rawWord && regret.removeWord(libWord)) regretChanged = true
        if (regretChanged) {
            contextualRegretDirty = true
            contextualRegretRevision++
        }
        if (changed || regretChanged) {
            schedulePairFlush()
        }
    }

    /** 把一条词加进屏蔽名单：候选栏不再出现它，并同步清除应用词与悔恨残留。 */
    private fun blockWord(word: String) {
        blockedWords = ZgSettings.addBlockedWord(this, word)
        purgeWordFromLocalMemories(word)
        if (composing.isNotEmpty()) updateCandidates()
        ZgTrace.on("userdict") { "屏蔽词 '$word' 共 ${blockedWords.size} 条" }
    }

    /** 用户自己把屏蔽过的词又打出来了，解除屏蔽让它回到候选。 */
    private fun reviveBlocked(text: String) {
        if (blockedWords.isEmpty()) return
        val word = libraryWord(text)
        if (!deletableWord(word) || word !in blockedWords) return
        blockedWords = ZgSettings.removeBlockedWord(this, word)
        ZgTrace.on("userdict") { "解除屏蔽 '$word' 共 ${blockedWords.size} 条" }
    }

    /** 删除一条词：rime 用户词典记删除标记，手动词、学习词、应用词与悔恨记录一并删掉。 */
    private fun deleteUserWord(word: String, block: Boolean = true, rawWord: String = word) {
        // 词库自带的同名条目删不掉，屏蔽名单才是真正把它从候选里摘掉的那一层；单字不屏蔽
        if (block) blockWord(word) else purgeWordFromLocalMemories(word, rawWord)
        val entries = (userPriorityEntries.filter { it.word == word } +
            sessionLearnedMap.values.filter { it.word == word })
            .distinctBy { it.word to it.pinyin }
        val codes = (entries.mapNotNull { priorityCodeOf(it) } +
            listOfNotNull(priorityInputCode(composing.toString()))).distinct()
        // 用户词典里那些码由 rows() 一处生成，删除要按同一份码型逐个记删除标记
        val ownEntries = entries.mapNotNull {
            RimePhraseTable.entry(it.word, it.pinyin, it.count)
        }
        statsScope.launch {
            val started = SystemClock.elapsedRealtime()
            runCatching { rimeEngine?.deleteCandidate(word, codes) }
                .onFailure { Log.w(TAG, "delete rime user word failed: $word", it) }
            val marked = SystemClock.elapsedRealtime()
            runCatching { rimeEngine?.deleteUserWords(word, ownEntries) }
                .onFailure { Log.w(TAG, "delete rime user dict word failed: $word", it) }
            val stamped = SystemClock.elapsedRealtime()
            val result = withContext(NonCancellable + Dispatchers.IO) {
                userDictWriteMutex.withLock {
                    userDictRepository.deleteWordEverywhere(word).also {
                        learnedGenerationOf.remove(word)
                        pendingLearned.remove(word)
                        // 字形置顶表里也删掉（同时清简体与原字形，避免繁体模式下删不掉）
                        val libWord = libraryWord(word)
                        val forgotten = synchronized(shapeLearnedLock) {
                            ensureShapeLearnedLoaded()
                            var changed = false
                            for (table in shapeLearned.values) {
                                if (ShapeLearned.forget(table, word)) changed = true
                                if (rawWord != word && ShapeLearned.forget(table, rawWord)) changed = true
                                if (libWord != word && libWord != rawWord && ShapeLearned.forget(table, libWord)) changed = true
                            }
                            if (changed) {
                                shapeLearnedDirty = true
                                shapeLearnedRevision++
                            }
                            changed
                        }
                        val strokeForgotten = ensureStrokeHistoryLoaded().let { history ->
                            val f1 = history.forget(word)
                            val f2 = if (rawWord != word) history.forget(rawWord) else false
                            val f3 = if (libWord != word && libWord != rawWord) history.forget(libWord) else false
                            f1 || f2 || f3
                        }
                        if (strokeForgotten) {
                            synchronized(strokeHistoryLock) {
                                strokeHistoryDirty = true
                                strokeHistoryRevision++
                            }
                        }
                        if (forgotten) flushShapeLearned()
                        if (strokeForgotten) flushStrokeHistory()
                    }
                }
            }
            val cleared = SystemClock.elapsedRealtime()
            withContext(Dispatchers.Main) {
                userDictEpoch++
                deletedUserWords.add(word)
                sessionLearnedMap.entries.removeAll { it.value.word == word }
                userPriorityEntries = userPriorityEntries.filterNot { it.word == word }
                userWordSet.remove(word)
                sentenceUserWords.remove(word)
                for (entry in entries) sentenceUserKeys.remove(word + "\t" + entry.pinyin)
                recentlyLearnedAt.entries.removeAll { it.key == word || it.key.startsWith("$word\t") }
                lastUsedSecMap.remove(word)
                recentBurstAt.remove(word)
                sessionAutoLearnedKeys.removeAll { it.startsWith("$word\t") }
                correctedCacheKey = ""
                // 紧凑索引走 O(1) 删除集与小覆盖表清理，不扫描几十万条基础数组；之后仍排后台重建
                userPriorityIndex.removeWord(word)
                schedulePriorityIndex()
                // 词库、手动词或学习词变了都要重新推给 rime；先标脏，等空闲再同步
                if (result.dictionaryTitles.isNotEmpty() || result.manual || result.learned) {
                    userDictDirty = true
                    scheduleUserDictSync()
                }
                if (composing.isNotEmpty()) updateCandidates()
                ZgTrace.on("userdict") {
                    "删词 '$word' rime=${marked - started}ms userdb=${stamped - marked}ms " +
                        "清词库=${cleared - stamped}ms 到此=${SystemClock.elapsedRealtime() - started}ms " +
                        "手动词=${result.manual} 学习词=${result.learned} 词库=${result.dictionaryTitles.size}"
                }
            }
        }
    }

    /** 去掉刚删掉、短语表还没重建完的自造词。 */
    private fun List<String>.withoutDeletedWords(): List<String> =
        if (deletedUserWords.isEmpty()) this else filterNot { libraryWord(it) in deletedUserWords }

    /** 一条用户词在当前输入方式下的候选编码。 */
    private fun priorityCodeOf(entry: UserWordEntry): String? {
        val code = when (inputMode) {
            InputMode.FULL -> UserWordCode.full(entry.pinyin)
            InputMode.NINE -> UserWordCode.nineDigits(entry.pinyin)
            else -> UserWordCode.double(entry.pinyin, pinyinEngineScheme())
        }
        return code.ifEmpty { null }
    }

    /** 一条用户词在当前输入方式下参与置顶的全部编码（低频自动学习的系统已有词不抢末音节单声母码）。 */
    private fun priorityCodesOf(entry: UserWordEntry, mode: InputMode, scheme: DoublePinyinScheme): List<String> {
        val allowTrailing = allowTrailingInitialFor(entry, autoLearnedOnlyKeys)
        return when (mode) {
            InputMode.FULL -> UserWordCode.fullCodes(entry.pinyin, allowTrailingInitial = allowTrailing)
            InputMode.NINE -> listOfNotNull(UserWordCode.nineDigits(entry.pinyin).ifEmpty { null })
            else -> UserWordCode.doubleCodes(entry.pinyin, scheme, allowTrailingInitial = allowTrailing)
        }
    }

    /** 当前输入方案对应的 rime schema。九键走数字方案，其余按输入布局选。 */
    private fun rimeSchemaId(mode: InputMode): String = when (mode) {
        InputMode.FULL -> "zheguang_pinyin"
        InputMode.XIAOHE -> "zheguang_flypy"
        InputMode.ZIRANMA -> "zheguang_ziranma"
        InputMode.MICROSOFT -> "zheguang_microsoft"
        InputMode.NINE -> "zheguang_t9"
        InputMode.STROKE -> "zheguang_stroke"
        InputMode.CANGJIE -> "zheguang_cangjie"
        InputMode.ZHUYIN -> "zheguang_zhuyin"
        // 手写 / 语音不走 rime，但会话留在切换前那个中文方案上，联想与拼写反查还要用
        InputMode.HANDWRITING -> rimeSchemaId(
            handwritingReturnMode.takeIf { it != InputMode.HANDWRITING && it != InputMode.VOICE } ?: InputMode.FULL,
        )
        InputMode.VOICE -> rimeSchemaId(
            voiceReturnMode.takeIf { it != InputMode.VOICE && it != InputMode.HANDWRITING } ?: InputMode.FULL,
        )
    }

    /** 当前是否由 rime 出候选。 */
    private fun usesRime(): Boolean = rimeModeReady && rimeEngine?.isSessionAlive == true

    /** 方案切换中会话正在重建，别在主线程上等引擎锁。 */
    private fun resetRimeIfReady() {
        if (rimeModeReady) rimeEngine?.reset()
    }

    /** 换输入框、发送或标点断句时同步清掉 Rime 的 commit_history，避免残留上文影响下一次打字。 */
    private fun clearRimeContextHistoryIfReady() {
        if (rimeModeReady && composing.isEmpty()) rimeEngine?.clearContextHistory()
    }

    /** 候选一律由 rime 出；rime 起不来时没有候选。 */
    private fun activeEngine(): InputEngine? = if (usesRime()) rimeEngine else null

    /** 候选刷新入口：布局重排会回调这里，重入时直接返回，交给外层统一 bind。 */
    private fun updateCandidates() {
        if (updateCandidatesRunning) return
        updateCandidatesRunning = true
        try {
            updateCandidatesInternal()
        } finally {
            updateCandidatesRunning = false
        }
    }

    private fun updateCandidatesInternal() {
        if (!::candidateBar.isInitialized || !::preeditView.isInitialized) return
        val startedAt = SystemClock.elapsedRealtime()
        syncEmojiOption()
        syncPredictionOption()
        syncTraditionalOption()
        syncLearningOption()
        val input = composing.toString()
        latinPreedit = false
        // 只有已选文字、还没打下一段时，候选栏与气泡也要留着
        val composingActive = !composition.isEmpty
        val nowMs = System.currentTimeMillis()
        // 过期剪贴板建议自动退场，不再打扰
        pasteSuggestion?.let { cur ->
            if (ClipboardIntent.isExpired(cur.ttlMs, cur.stamp, nowMs)) {
                pasteSuggestion = null
            }
        }
        if (!composingActive && pendingSensitivePaste != null && !privateInput && !hardwareBar &&
            page == Page.LETTERS && !(::panelHost.isInitialized && panelHost.isPanelVisible)
        ) {
            val pending = pendingSensitivePaste!!
            pendingSensitivePaste = null
            if (!ClipboardIntent.isExpired(pending.ttlMs, pending.stamp, nowMs) &&
                (pending.stamp <= 0L || pending.stamp != sensitivePasteShown)
            ) {
                pasteSuggestion = pending
            }
        }
        if (!composingActive && pendingCloudPaste != null && pasteSuggestion == null && !privateInput && !hardwareBar &&
            page == Page.LETTERS && !(::panelHost.isInitialized && panelHost.isPanelVisible)
        ) {
            val pending = pendingCloudPaste!!
            pendingCloudPaste = null
            if (!ClipboardIntent.isExpired(pending.ttlMs, pending.stamp, nowMs) &&
                !clipboardRepository.isCloudHandled(pending.rawText, pending.stamp)
            ) {
                pasteSuggestion = pending
            }
        }
        // 剪贴板有新内容时占这一行：刚复制的东西多半就是要粘的
        val pasteActive = !hardwareBar && !composingActive && page == Page.LETTERS && pasteSuggestion != null
        // 密码管理器的内联填充气泡也占这一行，组字时让给候选
        val inlineActive = inlineRowActive(composingActive)
        // 手写候选优先级最高：整行顶替，判断与 doRebuildLayout 用同一个 handwritingBarActive
        val handwritingActive = handwritingBarActive
        val englishGlideActive = englishGlideBarActive
        // 检测到「@」时的邮箱后缀补全
        val emailActive = emailRowActive(composingActive)
        // 数字页或全键盘上算式/智能转换的实时结果占候选栏那一行
        val formulaActive = !composingActive && (formulaPreview != null || beforeCursorSmartPreview != null)
        // 组字中不出联想；上屏之后才取，取到的候选显示在工具条那一行。手写还在写的时候也不出
        predictions = if (
            composingActive || page != Page.LETTERS || pasteActive || inlineActive ||
            handwritingActive || handwritingWriting || emailActive || englishGlideActive ||
            formulaActive
        ) {
            emptyList()
        } else {
            fetchPredictions()
        }
        val barActive = composingActive || pasteActive || predictions.isNotEmpty() || formulaActive ||
            emailActive || inlineActive || handwritingActive || englishGlideActive
        val barShown = candidateBar.visibility == View.VISIBLE
        val preeditShown = preeditView.visibility == View.VISIBLE
        // 重出候选的挑拣态只要候选栏，气泡不该跟着出来
        val preeditActive = composingActive && !recallPicking
        // 整页视图开着时候选栏与胶囊的可见性由 showPageView / hidePage 管，这里不跟着组字重排
        val pageCoversBar = page == Page.PUNCTUATION || page == Page.CANDIDATES
        // 实体键盘候选栏常驻，不跟着组字重排
        val barMismatch = !hardwareBar && !pageCoversBar && barActive != barShown
        // 胶囊显隐只是浮层，不改任何几何：先就地切过去，整块重排排到下一帧
        val preeditMismatch = !hardwareBar && !pageCoversBar && preeditActive != preeditShown
        if (barMismatch) {
            ZgTrace.on("candidates") {
                "候选栏可见性不一致，先重排 input=$input active=$composingActive bar=$barActive"
            }
            // 退格按着不放的时候，同一拍里「清空组字 → 又重出候选」会让可见性来回翻：
            // 排到这一拍结束再重排，中途又对上了就撤回，别在连删中间动几何
            if (keyboardView.backspaceHeld()) scheduleBarLayout() else rebuildLayout("候选栏可见性")
            // 布局里对 updateCandidates 的重入已被挡掉，这里继续把候选绑到新布局上
        } else if (pendingBarLayout) {
            pendingBarLayout = false
        }
        if (preeditMismatch) {
            // 上屏那一刻组字清空，以前这里会整块重排（spec 5ms + 应用 5ms，和候选绑定挤同一帧）
            applyPreeditVisibility(preeditActive)
            schedulePreeditLayout()
        }
        if (input.isEmpty()) resetJapaneseConversion()
        fullPanelLoadedInput = ""
        // 快速打符号与智能转换只在中文/英文组字这一路给，空组字一律收掉
        symbolCandidate = null
        smartConversionCandidates = emptySet()
        candidateEmojiByWord = emptyMap()
        candidates = when {
            // 组字清空要同时收掉引擎会话里的组字，否则下一次打字会叠在残留上。
            // 方案切换在跑时 rime 的会话正在重建，这里等锁就是切换那一下的卡顿，交给切换自己清
            input.isEmpty() -> {
                if (rimeComposing && rimeModeReady) {
                    rimeEngine?.endComposition()
                    rimeComposing = false
                }
                strokeHasMore = false
                strokePanelFilterIndex = 0
                quickPhraseText = emptyMap()
                emptyList()
            }
            japanese -> {
                rimeComposing = true
                applyBackspaceDemote(japaneseCandidates(input))
            }
            english && englishWordMode -> {
                // 英文下只认英文名这一路（sigma → σ），摆在第二位
                val words = englishWordCandidates(input)
                val symbol = SymbolNames.forInput(input)
                val list = if (symbol == null) {
                    words
                } else {
                    symbolCandidate = symbol
                    withSymbolAtSecond(words, symbol)
                }
                applyBackspaceDemote(list, pinnedSecond = symbol)
            }
            else -> {
                rimeComposing = true
                // 字形输入与粤拼的码不是拼音，智能纠错不适用，候选直接取引擎原序；
                // 拼音/九键走 correctedCandidates 内部取一次候选，避免外层多打一遍 rime JNI
                val raw = if (strokeMode) {
                    if (input != barCandidateInput) {
                        barCandidateInput = input
                        barCandidateLimit = CANDIDATE_CHUNK
                    }
                    val nativeStroke = queryNativeStrokeCandidates(input, barCandidateLimit)
                    if (nativeStroke != null) {
                        rimeComposing = false
                        nativeStroke
                    } else {
                        val engineRaw = activeEngine()?.candidates(engineInput(input), barCandidateLimit).orEmpty()
                        barCandidateRead = engineRaw.size
                        strokeHasMore = engineRaw.size >= barCandidateLimit && barCandidateLimit < CANDIDATE_LIMIT
                        ShapeLearned.promote(engineRaw, shapeLearnedTable(), engineInput(input))
                    }
                } else if (shapeInput) {
                    val engineRaw = activeEngine()?.candidates(engineInput(input)).orEmpty()
                    // 这段码以前选过哪个字：按记的次数提到最前（注音走拼音那套置顶，不在这里）
                    if (inputMode == InputMode.ZHUYIN) {
                        toneRanked(engineRaw, input)
                    } else {
                        ShapeLearned.promote(engineRaw, shapeLearnedTable(), engineInput(input))
                    }
                } else if (cantonese) {
                    val engineRaw = activeEngine()?.candidates(engineInput(input)).orEmpty()
                    cantoneseLearnedPromote(engineRaw.withoutDeletedWords(), input)
                } else {
                    correctedCandidates(input).withoutDeletedWords()
                }.let { list ->
                    // 已确认的读音排在前面：t9 的 derive 让字母码与数字码并存，
                    // 光靠发字母段 rime 不会把别的读法剔掉（28 上确认 cu，「不知道」照样在最前）
                    val chain = nineFixedChain()
                    if (chain.isEmpty()) list else {
                        CandidateOrder.partitionKeepingEmoji(list) { nineSpellingOf(it).startsWith(chain) }
                    }
                }
                // 学过的用户词也要接着已确认的读音走，否则会把别的读音一起带进个人排序
                val chain = nineFixedChain()
                val priority = priorityWordsFor(input).filter { candidate ->
                    chain.isEmpty() || candidate.pinyin.replace(" ", "")
                        .startsWith(chain.replace(PreeditText.SEPARATOR, ""))
                }
                prioritySpellings = priority.associate {
                    it.word to it.pinyin.replace(" ", PreeditText.SEPARATOR)
                }
                // 中英混输：拉丁候选按概率化中英竞争模型摆位置
                val mixed = mixedContext(input, raw)
                val learnedEnglish = if (mixed != null) learnedEnglishForMixed(input) else emptyList()
                // 粤拼的音节表与普通话不同，音节数自己算
                val yueSyllables = if (cantonese) YueSyllables.syllableCountOf(input) else 0
                // 快速打符号：编码或候选正好是符号名字时补一条符号候选，摆在第二位
                val symbol = symbolFor(input, raw)
                symbolCandidate = symbol
                candidateEmojiByWord = CandidateOrder.splitEmoji(raw).second
                val dpScheme = activeDoublePinyinScheme()
                val lengthBasis = candidateLengthBasis.ifEmpty { input }
                val lexicon = rimeEngine?.sentenceLexicon
                val systemWeightOf: ((String) -> Long)? = lexicon?.let { dict ->
                    { word -> systemWeightForCandidate(dict, word) }
                }
                val incompletePrefix = !nineDigitMode() && !shapeInput && !cantonese && !completeCode(lengthBasis)
                val appSoftBoosts = appBoostWordsFor(input, raw).filter { word ->
                    chain.isEmpty() || nineSpellingOf(word).startsWith(chain)
                }
                val assembled = BarCandidates.assemble(
                    raw = raw,
                    input = lengthBasis,
                    fullPinyin = fullPinyinInput(),
                    // 字形输入没有确定切分，长度交给引擎
                    nineDigits = nineDigitMode() || shapeInput,
                    chinese = chineseLike,
                    userWords = userWordSet,
                    priorityWords = priority.filter { it.manual }.map { it.word },
                    mixed = mixed,
                    // 引擎还没读完所有候选时不提前接生僻字：否则生僻字会插在引擎 #33+ 常规单字（如 xiao 的「咲」）前面，
                    // 并把候选条撑长，导致滑到前面几十个常规字时无法触发 loadMoreCandidates()
                    rareChars = if (canLoadMoreCandidates()) emptyList() else rareCharsFor(input),
                    blocked = blockedWords,
                    phrases = quickPhraseCandidates(input),
                    syllables = yueSyllables,
                    symbol = symbol,
                    learnedEnglish = learnedEnglish,
                    learnedCandidates = priority.filterNot { it.manual }.map {
                        CandidateOrder.LearnedCandidate(it.word, it.count, it.recentAt, it.score)
                    },
                    doublePinyinScheme = dpScheme,
                    allowDoublePinyinAbbrev = activeDoublePinyinAbbrevEnabled(),
                    softPriorityWords = appSoftBoosts,
                    systemWeightOf = systemWeightOf,
                    incompletePrefix = incompletePrefix,
                )
                // 按上文补齐并重排覆盖完整编码的同音候选
                // 再把刚退格掉的上次首位候选临时往后挪 1 位
                val refined = refineSentenceCandidates(assembled, input, priority)
                val builtEvidences = buildCandidateEvidences(refined, input, priority)
                val (reranked, rerankedEvs) = rankCandidatesWithEvidence(refined, input, builtEvidences)
                val demoted = applyBackspaceDemote(reranked, pinnedSecond = symbol)
                val ordered = injectSmartConversions(input, demoted)
                candidateEvidences = if (ordered === reranked) rerankedEvs else buildCandidateEvidences(ordered, input, priority)
                latinPreedit = mixed != null && !mixed.pinyinValid && !nineDigitMode() &&
                    ordered.firstOrNull()?.let { MixedCandidates.isLatin(it) } == true
                // 气泡与部分选字都靠第一条候选的拼音拼写；置顶词不在 rime 候选里也能拿到
                val topCandidate = ordered.firstOrNull()
                val topCandidateSpelling = topCandidate?.let(::nineSpellingOf).orEmpty()
                topSpelling = topCandidateSpelling.ifEmpty {
                    // 拉丁候选没有拼音，不能拿别的候选的拼写顶上
                    if (topCandidate != null && MixedCandidates.isLatin(topCandidate)) {
                        ""
                    } else {
                        // 用过滤后的候选取拼写，别拿已被屏蔽的词去算气泡切分
                        ordered.asSequence()
                            .filterNot { MixedCandidates.isLatin(it) }
                            .map { nineSpellingOf(it) }
                            .firstOrNull { it.isNotEmpty() }
                            .orEmpty()
                    }
                }
                // 字形输入与粤拼没有「部分选字」，候选注释里的字根/粤拼拼写不能当拼音拼写用
                if (shapeInput || cantonese) topSpelling = ""
                if (hardwareBar && input == sentenceGuessInput && topCandidate == sentenceGuessBase) {
                    BarCandidates.withGuess(ordered, sentenceGuessCandidate)
                } else ordered
            }
        }
        candidateViews = candidateViewsOf(candidates, input)
        if (japanese && japaneseConverted) {
            if (candidates.isEmpty()) {
                resetJapaneseConversion()
            } else {
                japaneseCandidateIndex = japaneseCandidateIndex.coerceIn(0, candidates.lastIndex)
            }
        }
        // 组字清空或者不该编辑了就让光标退出，还在编辑就按新长度收回来
        settlePreeditCaret()
        preeditView.text = preeditLabel(input)
        refreshPreeditCaret()
        val shownItems = when {
            handwritingActive -> handwritingCandidates
            englishGlideActive -> englishGlideCandidates
            composingActive -> candidateViews
            formulaActive -> listOfNotNull(formulaPreview ?: beforeCursorSmartPreview)
            emailActive -> emailSuffixMatch?.suffixes.orEmpty()
            else -> predictions
        }
        ZgTrace.on("candidates") {
            "input=$input top='$topSpelling' n=${shownItems.size} " +
                "${SystemClock.elapsedRealtime() - startedAt}ms ${shownItems.take(8)}"
        }
        if (composingActive && candidates.isEmpty()) {
            diagnoseAndRecoverEmptyRimeCandidates(input)
        }
        val keepScroll = keepCandidateScroll
        keepCandidateScroll = false
        val fade = fadeCandidates
        fadeCandidates = false
        if (hardwareBar) {
            bindHardwareBar(input, shownItems, keepScroll)
            scheduleSentenceGuess(input, candidates.firstOrNull(), topSpelling)
            return
        }
        val skin = adaptedSkin()
        if (handwritingActive) {
            // 手写候选整行顶替，第一条默认选中，右端是展开全部候选的下拉箭头
            candidateBar.bind(
                handwritingCandidates,
                skin.candidateText,
                skin.candidateHighlight,
                keepScroll,
                emptySet(),
                fade,
                0,
                dismissButton = false,
                comments = handwritingComments(),
            )
        } else if (pasteActive) {
            // 剪贴板建议居中显示，不要候选药丸和展开箭头
            val suggestion = pasteSuggestion
            candidateBar.bindSuggestion(
                pastePreviewOf(suggestion?.text.orEmpty()),
                skin.candidateText,
                fromCloud = suggestion?.fromCloud == true,
                badge = suggestion?.badge.orEmpty(),
                showFullPaste = suggestion?.hasFullPaste == true,
            )
            // 真的摆到这一行上才算提示过
            suggestion?.let(::markPasteSuggestionShown)
        } else if (inlineActive) {
            // 密码管理器的内联填充气泡，整行居中，点它由它自己完成填充
            candidateBar.bindInline(inlineChips)
        } else {
            val rawMarks = if (composingActive) correctionMarksFor(input) else emptySet()
            val marks = if (rawMarks.isNotEmpty()) {
                rawMarks.mapTo(HashSet(rawMarks.size * 2)) { splitByLiterals(it, input) }
            } else {
                emptySet()
            }
            // 联想行只有空格能选它时才把第一条画成默认选中；算式结果永远是那一条
            val selected = when {
                composingActive || formulaActive || englishGlideActive -> 0
                emailActive -> -1
                ZgSettings.predictionSpaceEnabled(this) -> 0
                else -> -1
            }
            candidateBar.bind(
                shownItems,
                skin.candidateText,
                skin.candidateHighlight,
                keepScroll,
                marks,
                fade,
                selected,
                // 联想行没有可展开的全部候选，右端按钮改成收起用的叉
                dismissButton = !composingActive,
                hasMore = composingActive && canLoadMoreCandidates(),
            )
        }
        if (japanese && japaneseConverted) candidateBar.select(japaneseCandidateIndex)
        refreshReadingPanel()
        scheduleSentenceGuess(input, candidates.firstOrNull(), topSpelling)
    }

    /**
     * 中文拼音/粤拼组字返回空候选时输出诊断快照，并在引擎/会话失活或单键异常空候选时节流自愈。
     */
    private fun diagnoseAndRecoverEmptyRimeCandidates(input: String) {
        if (input.isEmpty() || !chineseLike || shapeInput || japanese) return
        val engine = rimeEngine
        val engineJobActive = rimeEngineJob?.isActive == true
        val schemaJobActive = rimeSchemaJob?.isActive == true
        val sessionAlive = engine?.isSessionAlive == true
        ZgTrace.on("rime") {
            "空候选诊断 input=$input mode=$inputMode ready=$rimeModeReady " +
                "engine=${engine != null} alive=$sessionAlive " +
                "engineJob=$engineJobActive schemaJob=$schemaJobActive " +
                "applied=$appliedSchemaId pending=$pendingSchemaId " +
                "grammar=${engine?.hasExternalGrammar == true} trad=$traditionalActive"
        }
        if (serviceDestroyed || engineJobActive || schemaJobActive) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastRimeRecoveryAt < RIME_RECOVERY_COOLDOWN_MS) return
        when {
            engine == null -> {
                lastRimeRecoveryAt = now
                ZgTrace.on("rime") { "空候选自愈：引擎为空，重新拉起" }
                startRimeEngine()
            }
            !sessionAlive || !rimeModeReady -> {
                lastRimeRecoveryAt = now
                ZgTrace.on("rime") { "空候选自愈：会话失活或未就绪(alive=$sessionAlive ready=$rimeModeReady)，重选方案" }
                applyEngineMode()
            }
            isGuaranteedSingleKey(input) -> {
                lastRimeRecoveryAt = now
                Log.w(TAG, "rime returned empty candidates for '$input' despite ready session, reloading engine")
                ZgTrace.on("rime") { "空候选自愈：单键 '$input' 在就绪态仍为空，重建引擎" }
                reloadRimeEngine(resetRuntime = true)
            }
        }
    }

    /** 必然存在候选的单键输入：用于识别“会话表面存活但实际已坏死”的异常空候选。 */
    private fun isGuaranteedSingleKey(input: String): Boolean {
        if (input.length != 1) return false
        val ch = input[0]
        return if (nineDigitMode()) {
            ch in '2'..'9'
        } else {
            ch in 'a'..'z' && ch != 'i' && ch != 'u' && ch != 'v'
        }
    }

    /**
     * 生僻字候选：开关打开且编码只剩一个完整音节时，取这个音节的生僻字接在候选末尾。
     *
     * 多音节、音节没打完、九键还留着数字时都不给，免得生僻字混进来。
     */
    private fun rareCharsFor(input: String): List<String> {
        // 生僻字按普通话音节取，粤拼的音节表不同
        if (!chinese || japanese || cantonese || shapeInput) return emptyList()
        if (!ZgSettings.rareCharsEnabled(this)) return emptyList()
        val syllable = RareChars.singleSyllable(
            engineInput(input),
            doublePinyin = !fullPinyinInput(),
            scheme = pinyinEngineScheme(),
            separator = PreeditText.SEPARATOR[0],
        ) ?: return emptyList()
        val all = RareChars.charsOfIfLoaded(syllable)
        if (all == null) {
            // 生僻字表还在后台解压：首键绝不在主线程同步解 gzip，等下一次按键自然带上
            statsScope.launch { RareChars.warm() }
            return emptyList()
        }
        if (all.isEmpty()) return emptyList()
        // 本机字体画不出字形的字不列，免得候选栏一串豆腐块
        val shown = all.filter(::canRenderRareChar)
        ZgTrace.on("rare") { "音节=$syllable 生僻=${all.size} 有字形=${shown.size}" }
        // 生僻字表是简体，繁体模式下换回繁体，画不出繁体字形的同样不列
        return shown.map(::displayWord).filter(::canRenderRareChar)
    }

    /** 本机字体有没有这个字的字形；一个字只查一次。 */
    private val rareGlyphs = HashMap<String, Boolean>()

    private val glyphPaint = Paint()

    private fun canRenderRareChar(word: String): Boolean = rareGlyphs.getOrPut(word) {
        runCatching { glyphPaint.hasGlyph(word) }.getOrDefault(true)
    }

    /** 组字为空时取联想候选：中文走 rime 的 predictor，英文走本机词对。 */
    private fun fetchPredictions(): List<String> {
        if (predictionsSuppressed) return emptyList()
        return when {
            english ->
                if (ZgSettings.englishPredictionEnabled(this)) englishPredictions() else emptyList()

            chineseLike && !japanese && (usesRime() || strokeMode) && ZgSettings.chinesePredictionEnabled(this) -> {
                val rimeStartedAt = SystemClock.elapsedRealtime()
                // 原生笔画模式直接由 PredictionFusion（连续表+静/个人搭配+话题缓存+神经重排）驱动联想，不依赖 Rime 会话；
                // 其余中文方案照常合并 Rime predictor 预测段并过滤表情。
                val rime = if (usesRime() && !strokeMode) {
                    rimeEngine?.predictions().orEmpty().filterNot { CandidateOrder.isEmoji(it) }
                } else {
                    emptyList()
                }
                val rimeMs = SystemClock.elapsedRealtime() - rimeStartedAt
                val contexts = predictionContexts()
                // 粤拼的联想只来自自己的 predict.db，不掺普通话音表的融合那几路
                val merged = if (cantonese) rime else mergedPredictions(rime, contexts)
                ZgTrace.on("predict") {
                    "上文=$contexts rime=${rime.size} → $merged " +
                        "rime=${rimeMs}ms merge=${SystemClock.elapsedRealtime() - rimeStartedAt - rimeMs}ms"
                }
                merged
            }

            else -> emptyList()
        }
    }

    /** 上屏一条联想候选。 */
    private fun commitPrediction(word: String) {
        val connection = targetInputConnection() ?: return
        val clickCtx = libraryWord(lastPredictionContext)
        val clickWord = libraryWord(word)
        // 中文联想只存在于 rime 的预测段里，要从引擎里选才会被算进用户的输入历史；
        // 原生笔画模式不依赖 Rime 预测段，直接跳过冗余 JNI 调用。
        val fromEngine = if (chineseLike && !japanese && usesRime() && !strokeMode) {
            rimeEngine?.selectPrediction(word)
        } else {
            null
        }
        // 静态表/自学习词不经 rime 提交，上屏后清掉旧预测段
        if (fromEngine == null && chineseLike && !japanese && usesRime() && !strokeMode) {
            rimeEngine?.clearPredictions()
            rimeEngine?.invalidatePredictions()
        }
        val text = fromEngine ?: word
        val autoSpacePlan = if (!english) {
            planPanguAutoSpace(connection, text)
        } else {
            dev.yunluo.zheguang.core.AutoSpaceResult(text)
        }
        val committed = if (english) spacedEnglish(text, connection) else autoSpacePlan.text
        markHostEdit()
        val commitUptime = SystemClock.uptimeMillis()
        lastImeCommitUptimeMs = commitUptime
        if (!connection.commitText(committed, 1)) {
            ZgTrace.on("commit") { "联想上屏 '$committed' 返回 false" }
            return
        }
        // 上屏成功后再记本机点击反馈并复位曝光/撤销状态，避免提交失败残留虚假点击
        val recordedClick = recordPredictionClick(word)
        lastShownKey = null
        deleteUndo = null
        clearRollbackState()
        if (!english && autoSpacePlan.anySpaceAdded) {
            rollbackStack.push(
                RollbackAction.AutoSpace(
                    committedWord = text,
                    leadingSpaceAdded = autoSpacePlan.leadingSpaceAdded,
                    trailingSpaceAdded = autoSpacePlan.trailingSpaceAdded,
                    internalSpacesAdded = autoSpacePlan.internalSpacesAdded,
                    createdAtMs = commitUptime,
                ),
            )
        }
        recordCommit(text, asWord = true)
        recordEnglishWord(text)
        // 笔画模式下点选单个汉字联想词同步温和记入个人笔画字频
        val recordedStroke = strokeMode &&
            text.codePointCount(0, text.length) == 1 &&
            CandidateOrder.hasHan(text) &&
            recordStrokeHistory(text)
        // 联想上文与按应用常用词按普通话语料建，粤拼不参与
        val pairCtxBefore = recentChinese.takeLast(4).takeIf { it.isNotEmpty() }
        val pairPrevBefore = lastChineseText
        var pairIncrements = 0
        if (!cantonese) {
            val pairRevBefore = chinesePairsRevision
            recordChineseText(text)
            if (chinesePairsRevision > pairRevBefore) pairIncrements++
            // 用户显式点选联想词：对个人词对再补一次确认强化，使其立刻跨越冷启动门槛并在重启后稳居联想前排
            if (chinese && !japanese && !learningDisabled && ZgSettings.learnUserInput(this) &&
                (!pairCtxBefore.isNullOrEmpty() || !pairPrevBefore.isNullOrEmpty()) &&
                text.trim().let { it.isNotEmpty() && it.all { ch -> ch in '一'..'鿿' } }
            ) {
                if (chineseWordPairs().recordAll(pairCtxBefore, pairPrevBefore, text)) {
                    synchronized(this) {
                        chinesePairsDirty = true
                        chinesePairsRevision++
                    }
                    pairIncrements++
                    schedulePairFlush()
                }
            }
            recordAppWord(text)
        }
        lastStrokeLearn = if (strokeMode && (recordedStroke || pairIncrements > 0 || recordedClick)) {
            PendingStrokeLearn(
                committedWord = text,
                libraryWord = libraryWord(text),
                shapeCode = "",
                recordedStrokeHistory = recordedStroke,
                recordedShapeLearned = false,
                pairContext = pairCtxBefore,
                pairPrevious = pairPrevBefore,
                pairCount = pairIncrements,
                feedbackContext = if (recordedClick) clickCtx else null,
                feedbackWord = if (recordedClick) clickWord else null,
                committedAtMs = commitUptime,
            )
        } else {
            null
        }
        predictions = emptyList()
        predictionsSuppressed = false
        // 联想词没有拼音，刚上屏那几个字的重出候选到这里就作废
        recallSteps = emptyList()
        recallDemoteWord = null
        backspaceDemote.onNonTopCommit()
        updateCandidates()
    }

    /**
     * 英文联想词上屏时补空格：光标前不是空白就先补一个，词后再补一个，
     * 免得连着点几条联想词粘成一串。
     */
    private fun spacedEnglish(word: String, connection: InputConnection): String {
        val before = runCatching { connection.getTextBeforeCursor(1, 0) }.getOrNull()
        val needsLeading = !before.isNullOrEmpty() && !before.first().isWhitespace()
        return if (needsLeading) " $word " else "$word "
    }

    /** 收起联想候选，工具条回到键盘顶上；[refresh] 为假时交给调用方统一刷新。 */
    private fun dismissPredictions(refresh: Boolean = true) {
        if (predictions.isEmpty()) return
        predictionsSuppressed = true
        predictions = emptyList()
        if (chinese && !japanese && usesRime()) rimeEngine?.clearPredictions()
        if (refresh && ::candidateBar.isInitialized) updateCandidates()
    }

    /** emoji 候选由方案里的 `simplifier@emoji` 出，开关状态变了才推给 rime。 */
    private var emojiOptionPushed: Boolean? = null

    private fun syncEmojiOption() {
        if (!rimeModeReady) return
        val engine = rimeEngine ?: return
        val enabled = chinese && !japanese && ZgSettings.emojiSpellEnabled(this)
        if (emojiOptionPushed == enabled) return
        emojiOptionPushed = enabled
        engine.setEmojiEnabled(enabled)
    }

    /** 联想由方案里的 predictor 出候选，开关状态变了才推给 rime。 */
    private var predictionOptionPushed: Boolean? = null

    private fun syncPredictionOption() {
        if (!rimeModeReady) return
        val engine = rimeEngine ?: return
        val enabled = chineseLike && !japanese && ZgSettings.chinesePredictionEnabled(this)
        if (predictionOptionPushed == enabled) return
        predictionOptionPushed = enabled
        engine.setPredictionEnabled(enabled)
    }

    /** 简繁转换开关同步。 */
    private var traditionalOptionPushed: Boolean? = null

    /** 当前是不是出繁体候选：词库统一存简体，应用侧注入的词按这个换回字形。 */
    private var traditionalActive = false

    private fun syncTraditionalOption() {
        // 粤拼词库本身是繁体，开关关掉就靠 t2s 转成简体（方案里挂的是 simplify 选项）
        val traditionalOn = chineseLike && !japanese && ZgSettings.traditionalEnabled(this)
        // 注入词的换字形只按简繁表走，粤拼不参与
        val displayOn = chinese && !japanese && ZgSettings.traditionalEnabled(this)
        if (displayOn != traditionalActive) {
            traditionalActive = displayOn
            // 简转繁那张表五万多条，开了才在后台读，不占打字线程
            if (displayOn) statsScope.launch { HanVariant.warmTraditional() }
        }
        if (!rimeModeReady) return
        val engine = rimeEngine ?: return
        if (traditionalOptionPushed == traditionalOn) return
        traditionalOptionPushed = traditionalOn
        engine.setTraditionalEnabled(traditionalOn)
    }

    /** 词库里的词一律是简体，比对上屏文本前先归一。 */
    private fun libraryWord(word: String): String = HanVariant.toSimplified(word)

    /** 词库里的词交给候选栏时按当前模式换回繁体。 */
    private fun displayWord(word: String): String =
        if (traditionalActive) HanVariant.toTraditional(word) else word

    /** 学习开关：关掉后 rime 不再往用户词典写词，服务侧也不再往用户词库加词。 */
    private var learningOptionPushed: Boolean? = null

    private fun syncLearningOption() {
        if (!rimeModeReady) return
        val engine = rimeEngine ?: return
        // 隐私输入框里连带关掉 rime 自己的选词学习
        val enabled = ZgSettings.learnUserInput(this) && !privateInput
        if (learningOptionPushed == enabled) return
        learningOptionPushed = enabled
        engine.setLearningEnabled(enabled)
    }

    /** 日语候选只上屏前几个音节时，按词条读音算出剩余的罗马音。 */
    /**
     * 日语候选只覆盖部分罗马音时剩下的输入。
     *
     * 先读引擎给的罗马字读音（去掉音节间空格），取不到时按假名候选的读音回退。
     */
    private fun japaneseRemainder(word: String, input: String): String? {
        val consumed = if (usesRime()) {
            rimeEngine?.spellingOf(word).orEmpty()
                .replace(" ", "")
                .replace(PreeditText.SEPARATOR, "")
        } else {
            ""
        }
        if (consumed.isNotEmpty() && consumed.length < input.length && input.startsWith(consumed)) {
            return input.substring(consumed.length)
        }
        return JapaneseRomaji.remainingInput(listOf(word), input)
    }

    /** 候选气泡里候选后面还没组成假名的罗马音。 */
    private fun japanesePendingTail(input: String, word: String): String {
        japaneseRemainder(word, input)?.let { return it }
        val consumed = if (usesRime()) {
            rimeEngine?.spellingOf(word).orEmpty()
                .replace(" ", "")
                .replace(PreeditText.SEPARATOR, "")
        } else {
            ""
        }
        // 读音覆盖整串输入时，尾部没有被落下的字母
        if (consumed.length >= input.length) return ""
        return JapaneseRomaji.toKana(input).takeLastWhile { it in 'a'..'z' }
    }

    /** 日语预编辑：末尾单独一个 n 还可能是な行，先原样留着；强制片假名时整串转片假名。 */
    private fun japanesePreedit(input: String): String {
        val lower = input.lowercase(Locale.ROOT)
        val kana = if (lower.endsWith("n") && !lower.endsWith("nn")) {
            JapaneseRomaji.toKana(input.dropLast(1)) + "n"
        } else {
            JapaneseRomaji.toKana(input)
        }
        return if (JapaneseRomaji.forcingKatakana(input)) JapaneseRomaji.toKatakana(kana) else kana
    }

    /** 日语候选：选过的词最前，其次是假名，最后是 Rime 的候选。 */
    private fun japaneseCandidates(input: String): List<String> {
        loadJapaneseLearned()
        val learned = JapaneseLearned.wordsFor(japaneseLearned, input)
        val kana = JapaneseRomaji.candidates(input)
        val engine = activeEngine()?.candidates(input).orEmpty()
        return (learned + kana + engine).distinct().take(JAPANESE_CANDIDATE_LIMIT)
    }

    /** 日语选词表所在文件。 */
    private fun japaneseLearnedFile(): File = File(filesDir, "japanese_learned.tsv")

    /** 第一次打日语时读一次选词表；文件坏了就当没学过。 */
    private fun loadJapaneseLearned() {
        if (japaneseLearnedLoaded) return
        japaneseLearnedLoaded = true
        japaneseLearned = runCatching {
            val file = japaneseLearnedFile()
            if (file.isFile) JapaneseLearned.parse(file.readText()) else emptyMap()
        }.getOrElse {
            Log.w(TAG, "read japanese learned failed", it)
            emptyMap()
        }
    }

    /**
     * 记下这次选中的词，下次同一串罗马音把它排在最前，不用等引擎重新部署。
     *
     * 假名候选本来就摆最前，不记；「学习输入」关掉或隐私输入框里也不记。
     */
    private fun learnJapaneseWord(word: String, code: String) {
        if (learningDisabled || !ZgSettings.learnUserInput(this)) return
        if (code.isEmpty() || word.isEmpty()) return
        if (JapaneseRomaji.candidates(code).contains(word)) return
        loadJapaneseLearned()
        japaneseLearned = JapaneseLearned.add(japaneseLearned, code, word)
        ZgTrace.on("userdict") { "日语选词 '$word' 编码=$code" }
        statsScope.launch {
            withContext(NonCancellable) {
                japaneseLearnedWriteMutex.withLock {
                    runCatching { japaneseLearnedFile().writeText(JapaneseLearned.encode(japaneseLearned)) }
                        .onFailure { Log.w(TAG, "write japanese learned failed: $word ($code)", it) }
                }
            }
        }
    }

    private fun cantoneseLearnedFile(): File = File(filesDir, "cantonese_learned.tsv")

    /** 第一次打粤拼时读一次选词表；文件坏了就当没学过。 */
    private fun loadCantoneseLearned() {
        if (cantoneseLearnedLoaded) return
        cantoneseLearnedLoaded = true
        cantoneseLearned = runCatching {
            val file = cantoneseLearnedFile()
            if (file.isFile) CantoneseLearned.parse(file.readText()) else emptyMap()
        }.getOrElse {
            Log.w(TAG, "read cantonese learned failed", it)
            emptyMap()
        }
    }

    /**
     * 记下这次选中的词，下次同一串码把它排在最前。
     *
     * 「学习输入」关掉或隐私输入框里不记。
     */
    private fun learnCantoneseWord(word: String, code: String) {
        if (learningDisabled || !ZgSettings.learnUserInput(this)) return
        if (code.isEmpty() || word.isEmpty()) return
        loadCantoneseLearned()
        cantoneseLearned = CantoneseLearned.add(cantoneseLearned, code, word)
        ZgTrace.on("userdict") { "粤拼选词 '$word' 编码=$code" }
        statsScope.launch {
            withContext(NonCancellable) {
                cantoneseLearnedWriteMutex.withLock {
                    runCatching { cantoneseLearnedFile().writeText(CantoneseLearned.encode(cantoneseLearned)) }
                        .onFailure { Log.w(TAG, "write cantonese learned failed: $word ($code)", it) }
                }
            }
        }
    }

    /** 粤拼候选按选词记忆置顶：学过的词排最前，引擎候选里的其余照旧。 */
    private fun cantoneseLearnedPromote(raw: List<String>, input: String): List<String> {
        if (input.isEmpty()) return raw
        loadCantoneseLearned()
        val learned = CantoneseLearned.wordsFor(cantoneseLearned, input)
        if (learned.isEmpty()) return raw
        return learned + raw.filterNot { it in learned }
    }

    /** 日语空格：第一次进入候选转换，再次按下循环候选；回车才上屏。 */
    private fun cycleJapaneseConversion() {
        if (candidates.isEmpty()) return
        if (!japaneseConverted) {
            japaneseConverted = true
            japaneseCandidateIndex = 0
        } else {
            japaneseCandidateIndex = (japaneseCandidateIndex + 1) % candidates.size
        }
        updateCandidates()
    }

    private fun resetJapaneseConversion() {
        japaneseConverted = false
        japaneseCandidateIndex = 0
    }

    /** 当前日语转换候选；未进入转换时退回组字原文。 */
    private fun currentCompositionWord(): String = when {
        japanese && japaneseConverted ->
            candidates.getOrNull(japaneseCandidateIndex) ?: rawCompositionText()
        japanese -> rawCompositionText()
        else -> candidates.firstOrNull() ?: rawCompositionText()
    }

    /** 英文单词模式的候选：合并自学习英文词与静态词表，保留大小写；两处都没有时保留原输入。 */
    private fun englishWordCandidates(input: String): List<String> {
        loadEnglishLearned()
        val learned = EnglishLearned.candidates(englishLearned, input, ENGLISH_CANDIDATE_LIMIT)
        val staticMatches = if (englishDictionaryReady) {
            englishDictionary.candidates(input.lowercase(Locale.ROOT), ENGLISH_CANDIDATE_LIMIT)
        } else {
            warmUpEnglishDictionary()
            emptyList()
        }
        val merged = EnglishLearned.mergeWordModeCandidates(
            input = input,
            learned = learned,
            staticMatches = staticMatches,
            limit = ENGLISH_CANDIDATE_LIMIT,
        )
        return EnglishFluency.enhanceCandidates(input, merged)
    }

    /** 自学习英文词表所在文件。 */
    private fun englishLearnedFile(): File = File(filesDir, "english_learned.tsv")

    /** 第一次用到时从盘上读英文自学习词表；文件坏了当空表。 */
    private fun loadEnglishLearned(): List<EnglishLearned.Entry> {
        if (englishLearnedLoaded) return englishLearned
        return synchronized(englishLearnedLock) {
            if (englishLearnedLoaded) return@synchronized englishLearned
            val loaded = runCatching {
                val file = englishLearnedFile()
                if (file.isFile) EnglishLearned.parse(file.readText(Charsets.UTF_8)) else emptyList()
            }.getOrElse {
                Log.w(TAG, "read english learned failed", it)
                emptyList()
            }
            englishLearned = loaded
            englishLearnedLoaded = true
            loaded
        }
    }

    /** 记一次纯英文词（保留大小写）；关掉「学习输入」或密码/无痕输入框里不记。 */
    private fun learnEnglishWord(word: String) {
        if (learningDisabled || !ZgSettings.learnUserInput(this)) return
        val trimmed = word.trim()
        if (!EnglishLearned.isPureEnglish(trimmed)) return
        val updated = synchronized(englishLearnedLock) {
            val current = loadEnglishLearned()
            val next = EnglishLearned.record(current, trimmed)
            englishLearned = next
            englishLearnedRevision++
            next
        }
        ZgTrace.on("userdict") { "学习英文词 '$trimmed' 共=${updated.size}" }
        persistEnglishLearned(updated)
    }

    /** 从英文自学习词表里移除一条词，并刷新当前候选。 */
    private fun forgetEnglishWord(word: String) {
        val updated = synchronized(englishLearnedLock) {
            val current = loadEnglishLearned()
            val next = EnglishLearned.remove(current, word)
            if (next === current) return@synchronized null
            englishLearned = next
            englishLearnedRevision++
            next
        } ?: return
        persistEnglishLearned(updated)
        if (composing.isNotEmpty()) updateCandidates()
    }

    private fun persistEnglishLearned(snapshot: List<EnglishLearned.Entry>) {
        statsScope.launch {
            withContext(NonCancellable) {
                englishLearnedWriteMutex.withLock {
                    runCatching {
                        val file = englishLearnedFile()
                        val temp = File(file.parentFile, "${file.name}.tmp")
                        temp.writeText(EnglishLearned.encode(snapshot), Charsets.UTF_8)
                        if (!temp.renameTo(file)) {
                            temp.copyTo(file, overwrite = true)
                            temp.delete()
                        }
                    }.onFailure { Log.w(TAG, "write english learned failed", it) }
                }
            }
        }
    }

    /** 词是不是本机自学习过的纯英文词。 */
    private fun isEnglishLearned(word: String): Boolean {
        loadEnglishLearned()
        return EnglishLearned.contains(englishLearned, word)
    }

    /** 全部自学习英文词及次数（去重后），供英文滑行解码使用。 */
    private fun englishLearnedWithCounts(): List<Pair<String, Int>> {
        loadEnglishLearned()
        return EnglishLearned.candidatesWithCounts(englishLearned)
    }

    /** 中文模式下命中的自学习英文词与驼峰/首字母缩写匹配：26 键按前缀+缩写查，九键按数字码整码查。 */
    private fun learnedEnglishForMixed(input: String): List<String> {
        loadEnglishLearned()
        if (input.isEmpty()) return emptyList()
        val code = engineInput(input)
        if (code.isEmpty()) return emptyList()
        if (nineDigitMode()) {
            if (englishLearned.isEmpty()) return emptyList()
            val digits = UserWordCode.digitsOfNineInput(code) ?: return emptyList()
            return EnglishLearned.nineKeyCandidates(englishLearned, digits, limit = 8)
        }
        val clean = code.replace(PreeditText.SEPARATOR, "")
        if (clean.isEmpty()) return emptyList()
        val direct = if (englishLearned.isEmpty()) emptyList() else EnglishLearned.candidates(englishLearned, clean, limit = 8)
        if (clean.length < 2) return direct
        val vocab = LinkedHashSet<String>(englishLearned.size + 16)
        for (entry in englishLearned) vocab.add(entry.word)
        if (!learningDisabled) {
            for (term in sessionTopicCache.matchingTerms({ MixedCandidates.isLatin(it) }, limit = 16)) {
                vocab.add(term.word)
            }
        }
        val acronyms = if (vocab.isEmpty()) emptyList() else MixedCandidates.matchCamelOrAcronym(clean, vocab, limit = 4)
        if (acronyms.isEmpty()) return direct
        return (direct + acronyms).distinct().take(8)
    }

    /** 把当前 rime 方案的词库表、prism 与语法/联想文件交给内核预读。 */
    private fun prefetchRimeSchema(force: Boolean = false) {
        if (!rimeModeReady) return
        val engine = rimeEngine ?: return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastRimePrefetchAt < RIME_PREFETCH_INTERVAL_MS) return
        lastRimePrefetchAt = now
        statsScope.launch {
            val kb = engine.prefetchCurrentSchema()
            ZgTrace.on("rime") { "prefetch ${kb}KB" }
        }
    }

    /** 后台加载英文词表，避免首次输入时在主线程解析 46k 条词。 */
    private fun warmUpEnglishDictionary() {
        if (englishDictionaryReady || englishDictionaryJob?.isActive == true) return
        englishDictionaryJob = statsScope.launch {
            val startedAt = SystemClock.uptimeMillis()
            runCatching { englishDictionary }
                .onSuccess {
                    englishDictionaryReady = true
                    ZgTrace.on("engdict") {
                        "loaded in ${SystemClock.uptimeMillis() - startedAt}ms"
                    }
                    scope.launch {
                        if (english && englishWordMode && composing.isNotEmpty()) updateCandidates()
                    }
                }
                .onFailure { Log.w(TAG, "load English dictionary failed", it) }
        }
    }

    /** 英文词对表所在文件。 */
    private fun englishPairsFile(): File = File(File(filesDir, "word_pairs"), "en.tsv")

    /** 英文词对表，第一次用到时读盘（只存几千条，直接读）。 */
    @Synchronized
    private fun englishWordPairs(): WordPairs {
        englishPairs?.let { return it }
        val text = runCatching {
            englishPairsFile().takeIf { it.isFile }?.readText(Charsets.UTF_8).orEmpty()
        }.getOrElse {
            Log.w(TAG, "read English word pairs failed", it)
            ""
        }
        val pairs = WordPairs.parse(text)
        englishPairs = pairs
        return pairs
    }

    /**
     * 英文下一个词联想：随包词对 + 本机学到的词对按 [EnglishScore] 加权合并。
     *
     * 词表还没载入时先用本机词对顶着，别在输入线程上等词表。
     */
    private fun englishPredictions(): List<String> {
        val previous = lastEnglishWord ?: return emptyList()
        val pairs = englishWordPairs()
        val learned = pairs.candidatesWithCounts(previous)
        val learnedTrigram = prevEnglishWord?.let { prev2 ->
            pairs.trigramCandidates(prev2, previous).map { (word, weight) ->
                word to kotlin.math.ceil(weight).toInt().coerceAtLeast(1)
            }
        }.orEmpty()
        if (!englishDictionaryReady) {
            warmUpEnglishDictionary()
            return (learnedTrigram.map { it.first } + learned.map { it.first }).distinct().take(EnglishScore.DEFAULT_LIMIT)
        }
        return EnglishScore.fuse(
            bigram = englishBigram?.nextWords(previous).orEmpty(),
            learned = learned,
            frequency = englishDictionary::frequencyOf,
            topFrequency = englishDictionary.topFrequency,
            learnedTrigram = learnedTrigram,
        )
    }

    /** 记一遍英文词对（含三元组回退）；标点与单字母（字母模式逐键上屏）算断句，下一句重新开始。 */
    @Synchronized
    private fun recordEnglishWord(text: String) {
        // 隐私或无痕输入框里的英文不进词对
        if (learningDisabled || !english) return
        val word = text.trim()
        if (word.length < 2 || !ENGLISH_WORD.matches(word)) {
            prevEnglishWord = null
            lastEnglishWord = null
            return
        }
        val prev2 = prevEnglishWord
        val previous = lastEnglishWord
        prevEnglishWord = previous
        lastEnglishWord = word
        if (previous == null) return
        englishWordPairs().recordTrigram(prev2, previous, word)
        englishPairsDirty = true
        englishPairsRevision++
        schedulePairFlush()
    }

    /**
     * 实体键盘的英文一律交还应用，输入法看不到上屏动作；光标一停就读光标前的文字，
     * 把英文词与词对补学一遍，联想行才有内容可出。
     */
    private fun syncEnglishEditorWords() {
        if (!english || !hardwareBar || learningDisabled) return
        englishSyncJob?.cancel()
        englishSyncJob = statsScope.launch {
            val before = runCatching {
                currentInputConnection?.getTextBeforeCursor(ENGLISH_SYNC_CHARS, 0)?.toString().orEmpty()
            }.getOrNull().orEmpty()
            // 光标还停在词中间：等词尾的空格落下，或换成标点之后再出联想
            val words = if (before.lastOrNull()?.isWhitespace() == true) {
                ENGLISH_SYNC_WORD.findAll(before).map { it.value }.toList()
            } else {
                emptyList()
            }
            // 单字母按断句算，和软键盘那条上屏路径一致
            val word = words.lastOrNull()?.takeIf { it.length >= 2 }
            val previous = words.getOrNull(words.lastIndex - 1)
            withContext(Dispatchers.Main) {
                // 光标没动过就别重复学同一段词对
                if (before == englishSyncedBefore) return@withContext
                englishSyncedBefore = before
                // 这个词已经记过（软键盘上屏，或上一次同步），别把词对记两遍
                if (word == lastEnglishWord) return@withContext
                if (word == null) {
                    if (lastEnglishWord != null || predictions.isNotEmpty()) {
                        lastEnglishWord = null
                        predictionsSuppressed = false
                        updateCandidates()
                    }
                    return@withContext
                }
                if (previous != null && !previous.equals(word, ignoreCase = true)) {
                    englishWordPairs().record(previous, word)
                    englishPairsDirty = true
                    englishPairsRevision++
                    schedulePairFlush()
                }
                learnEnglishWord(word)
                lastEnglishWord = word
                predictionsSuppressed = false
                updateCandidates()
            }
        }
    }

    private fun chinesePairsFile(): File = File(File(filesDir, "word_pairs"), "zh.tsv")

    /** 中文联想词对；第一次用时从盘上读。 */
    @Synchronized
    private fun chineseWordPairs(): ChineseAssociation {
        chinesePairs?.let { return it }
        val text = runCatching {
            val file = chinesePairsFile()
            if (file.isFile) file.readText(Charsets.UTF_8) else ""
        }.onFailure { Log.w(TAG, "read Chinese word pairs failed", it) }.getOrDefault("")
        val pairs = ChineseAssociation.parse(text)
        chinesePairs = pairs
        return pairs
    }

    /**
     * 中文联想：三路上文交给 `core/PredictionFusion`，与评测工装走同一个入口。
     *
     * 自学习、rime 预测段与连续表各路按自己的最高分归一后加权相加，
     * 同一条词在多路里都有支撑时会叠加，所以本机学过的搭配能压过 rime 的名次分。
     */
    private fun mergedPredictions(rime: List<String>, contexts: List<String>): List<String> {
        val primary = contexts.firstOrNull().orEmpty()
        val context = predictionRankContext()
        val current = predictionRow
        // 同一行刷新直接复用结果，避免本次曝光影响本次排序，或重复发起推理。
        if (current != null && current.context == context && current.contexts == contexts &&
            current.rime == rime && current.traditional == traditionalActive
        ) {
            if (current.displayed !== predictions) {
                recordPredictionShown(primary, current.displayed, previous = predictions)
            }
            return current.displayed
        }
        clearPredictionRow()
        val noPersonalized = learningDisabled
        val feedback = if (noPersonalized) null else loadPredictionFeedback()
        val feedbackPrimary = libraryWord(primary)
        val hasClicks = !noPersonalized && feedbackPrimary.isNotEmpty() && feedback?.hasAnyClick(feedbackPrimary) == true
        val fusionConfig = if (strokeMode) STROKE_PREDICTION_CONFIG else PREDICTION_CONFIG
        val fusion = PredictionFusion.mergeDetailed(
            contexts = contexts,
            rime = rime,
            personal = if (noPersonalized) null else personalPredictions,
            wholeWord = lastChineseText?.let(PredictionPolicy::endsWithWholeWord) == true,
            display = ::displayWord,
            // 无痕/密码框绝不泄漏个人点击偏好；用户尚未在该上文点过任何预测词时不惩罚曝光；
            // 已有点选偏好时也保留 0.25 软底限，简繁统一按简体查反馈表。
            adjust = { word ->
                if (noPersonalized || !hasClicks) {
                    1.0
                } else {
                    feedback.multiplier(feedbackPrimary, libraryWord(word)).coerceAtLeast(UNCLICKED_PREDICTION_FLOOR)
                }
            },
            config = fusionConfig,
            topicCache = if (noPersonalized) null else sessionTopicCache,
        )
        val candidates = fusion.candidates
        val sourceCounts = fusion.sourceCounts
        val merged = candidates.map { it.word }
        recordPredictionShown(primary, merged)
        if (rerankMode == RerankMode.MSIME_OFF || context.isEmpty() || merged.size < 3 || !SentenceGuessEngine.supportedAbi()) {
            ZgTrace.on("rerank") {
                "rerank_kind=prediction context_chars=${context.length} candidate_count=${merged.size} " +
                    "eligible_count=0 model_called=false model_result=skipped " +
                    "rime=${sourceCounts[PredictionSource.RIME] ?: 0} " +
                    "cont=${sourceCounts[PredictionSource.CONTINUATION] ?: 0} " +
                    "personal=${sourceCounts[PredictionSource.PERSONAL] ?: 0} " +
                    "static=${sourceCounts[PredictionSource.STATIC] ?: 0}"
            }
            return merged
        }
        val row = PredictionRow(context, contexts, rime, traditionalActive, merged)
        predictionRow = row
        val started = SystemClock.elapsedRealtime()
        val allowNextWordTopSwap = rerankMode == RerankMode.COORDINATED_V2
        row.job = scope.launch {
            val result = withContext(Dispatchers.IO) {
                PredictionRanker.rerankNextWordsDetailed(
                    context = context,
                    candidates = candidates,
                    allowTopSwap = allowNextWordTopSwap,
                    topSwapMinModelDelta = 2.2f,
                    topSwapCombinedDelta = 0.5,
                    score = SentenceGuessEngine::scoreBatch,
                )
            }
            val elapsedMs = SystemClock.elapsedRealtime() - started
            val timedOut = elapsedMs > PREDICTION_UPDATE_MS
            ZgTrace.on("rerank") {
                "rerank_kind=prediction context_chars=${context.length} candidate_count=${candidates.size} " +
                    "eligible_count=${result.eligibleCount} model_called=${result.modelCalled} " +
                    "model_result=${if (timedOut) "timeout" else result.modelResult} " +
                    "top_swapped=${result.topSwapped} latency_ms=$elapsedMs " +
                    "rime=${sourceCounts[PredictionSource.RIME] ?: 0} " +
                    "cont=${sourceCounts[PredictionSource.CONTINUATION] ?: 0} " +
                    "personal=${sourceCounts[PredictionSource.PERSONAL] ?: 0} " +
                    "static=${sourceCounts[PredictionSource.STATIC] ?: 0}"
            }
            val ranked = result.candidates
            if (ranked === candidates || predictionRow !== row || predictions !== merged ||
                !composition.isEmpty || predictionsSuppressed || !inputViewShown ||
                timedOut ||
                predictionRankContext() != context || predictionContexts() != contexts
            ) return@launch
            row.displayed = ranked.map { it.word }
            updateCandidates()
        }
        return merged
    }

    private fun predictionRankContext(): String {
        val options = currentInputEditorInfo?.imeOptions ?: 0
        if (privateInput || !chinese || japanese || cantonese ||
            options and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0
        ) return ""
        return rerankerContext(includePicked = false)
    }

    private fun predictionFeedbackFile(): File = File(File(filesDir, "prediction_feedback"), "zh.tsv")

    /** 本机联想反馈表；第一次用时从盘上读。 */
    @Synchronized
    private fun loadPredictionFeedback(): PredictionFeedback {
        predictionFeedback?.let { return it }
        val text = runCatching {
            val file = predictionFeedbackFile()
            if (file.isFile) file.readText(Charsets.UTF_8) else ""
        }.onFailure { Log.w(TAG, "read prediction feedback failed", it) }.getOrDefault("")
        val feedback = PredictionFeedback.parse(text)
        predictionFeedback = feedback
        return feedback
    }

    /** 联想行摆出去时记一次曝光；只记首屏可见槽位，避免未滚屏看到的后排候选被误判为「摆了没人点」。 */
    private fun recordPredictionShown(context: String, words: List<String>, previous: List<String> = emptyList()) {
        if (learningDisabled || context.isEmpty() || words.isEmpty() || !chinese || japanese) return
        val visible = words.take(VISIBLE_PREDICTION_SLOTS)
        val key = context + '\u0000' + visible.joinToString("|")
        if (key == lastShownKey) return
        lastShownKey = key
        val simpCtx = libraryWord(context)
        lastPredictionContext = simpCtx
        lastShownPredictions = words.mapTo(HashSet()) { libraryWord(it) }
        if (!ZgSettings.learnUserInput(this)) return
        // 同一行异步换位时，已在首屏的词只记一次曝光；简繁统一按简体记，切繁简不丢偏好。
        val prevSet = previous.take(VISIBLE_PREDICTION_SLOTS).mapTo(HashSet()) { libraryWord(it) }
        val added = visible.map { libraryWord(it) }.filter { it.isNotEmpty() && it !in prevSet }.distinct()
        if (added.isEmpty()) return
        loadPredictionFeedback().recordShown(simpCtx, added)
        synchronized(this) {
            predictionFeedbackDirty = true
            predictionFeedbackRevision++
        }
        schedulePairFlush()
    }

    /** 点了联想候选：这个上文里这条词记一次点击；返回是否实际落库记录。 */
    private fun recordPredictionClick(word: String): Boolean {
        val context = libraryWord(lastPredictionContext)
        val simpWord = libraryWord(word)
        if (learningDisabled || context.isEmpty() || simpWord.isEmpty()) return false
        if (!ZgSettings.learnUserInput(this)) return false
        loadPredictionFeedback().recordClick(context, simpWord)
        synchronized(this) {
            predictionFeedbackDirty = true
            predictionFeedbackRevision++
        }
        schedulePairFlush()
        return true
    }

    /** 把联想反馈写到盘上，收起键盘时异步刷，销毁时同步写完。 */
    private fun flushPredictionFeedback(blocking: Boolean = false) {
        if (blocking) {
            runBlocking { writePredictionFeedback() }
        } else {
            statsScope.launch { writePredictionFeedback() }
        }
    }

    /** 把联想反馈写到盘上。 */
    private suspend fun writePredictionFeedback() {
        if (!predictionFeedbackDirty) return
        pairFlushMutex.withLock {
            val snapshot = synchronized(this) {
                if (!predictionFeedbackDirty) return@withLock
                val fb = predictionFeedback ?: return@withLock
                fb to predictionFeedbackRevision
            }
            withContext(Dispatchers.IO) {
                val (fb, revision) = snapshot
                runCatching {
                    val file = predictionFeedbackFile()
                    file.parentFile?.mkdirs()
                    writePairsAtomically(file, fb.toText())
                }.onSuccess {
                    synchronized(this@ZheGuangImeService) {
                        if (predictionFeedbackRevision == revision) predictionFeedbackDirty = false
                    }
                }.onFailure { Log.w(TAG, "write prediction feedback failed", it) }
            }
        }
    }

    /** 自学习词对交给融合层的适配器。 */
    private val personalPredictions = object : PredictionFusion.Personal {
        override fun observations(context: String): Int = chineseWordPairs().observations(context)

        override fun candidateScores(context: String): List<Pair<String, Int>> =
            chineseWordPairs().candidateScores(context)

        override fun cascadingScores(context: String, limit: Int): List<Pair<String, Double>> =
            chineseWordPairs().cascadingScores(context, limit, prevPrev = prevChineseWord)
    }

    /** 能当联想起点的几串文字：本会话刚打的在前，输入框里光标前的在后。 */
    private fun predictionContexts(): List<String> {
        val contexts = LinkedHashSet<String>()
        recentChinese.takeLast(CHINESE_CONTEXT_CHARS).takeIf { it.isNotEmpty() }?.let(contexts::add)
        lastChineseText?.takeIf { it.isNotEmpty() }?.let(contexts::add)
        editorContext?.takeIf { it.isNotEmpty() }?.let(contexts::add)
        return contexts.toList()
    }

    /**
     * 候选证据构建：复用已有的置顶、快捷短语、用户词、纠错元数据与词典快照。
     */
    private fun buildCandidateEvidences(
        words: List<String>,
        input: String,
        priority: List<PriorityCandidate>,
    ): List<CandidateEvidence> {
        if (words.isEmpty() || !chinese || shapeInput || japanese || cantonese || !usesRime()) {
            return emptyList()
        }
        val engine = rimeEngine
        val inputKind = when {
            nineDigitMode() -> GuessInputKind.NINE_KEY
            fullPinyinInput() -> GuessInputKind.FULL_PINYIN
            else -> GuessInputKind.DOUBLE_PINYIN
        }
        val pinnedSet = priority.filter { it.manual }.mapTo(HashSet()) { it.word }
        val learnedCountMap = HashMap<String, Int>(priority.size)
        for (item in priority) {
            if (!item.manual) {
                val prev = learnedCountMap[item.word] ?: 0
                if (item.count > prev) learnedCountMap[item.word] = item.count
            }
        }
        val learnedSet = learnedCountMap.keys
        val correctedSet = correctionMarksFor(input)
        val sourceMap = if (correctionSourcesInput == input) correctionSources else emptyMap()
        val activeFuzzy = if (ZgSettings.fuzzyPinyinEnabled(this)) fuzzyReadingIds else emptySet()
        return CandidateGate.buildEvidences(
            words = words,
            rawInput = priorityInputCode(input).orEmpty(),
            inputKind = inputKind,
            doublePinyinScheme = pinyinEngineScheme(),
            rawRecordOf = { word -> engine?.lastCandidateRecordOf(word) },
            spellingOf = ::nineSpellingOf,
            pinnedWords = pinnedSet,
            learnedWords = learnedSet,
            quickPhrases = quickPhraseText.keys,
            correctedWords = correctedSet,
            correctionSourceOf = { word -> sourceMap[word].orEmpty() },
            dictionary = engine?.sentenceLexicon,
            fuzzyIds = activeFuzzy,
            allowAbbreviation = activePinyinAbbrevEnabled(),
            learnedCountOf = { word -> learnedCountMap[word] ?: 0 },
            context = rerankerContext(includePicked = true),
        )
    }

    /** 查询候选的系统词典权重：单字按当前读音取 `weightOfReading`，防止多音字主读音权重覆盖罕见读音。 */
    private fun systemWeightForCandidate(dict: SentenceLexicon, word: String): Long {
        val libWord = libraryWord(word)
        if (libWord.length == 1) {
            val sp = CandidateGate.normalizeSpelling(nineSpellingOf(word))
            if (sp.isNotEmpty() && PreeditText.SEPARATOR !in sp) {
                return dict.weightOfReading(libWord, sp)
            }
        }
        return dict.weightOf(libWord)
    }

    /** 判断用户词条是否为多音字罕见单字读法，若是则屏蔽 2 列 `learned_recent.tsv` 跨读音余温。 */
    private fun isRareSinglePolyphone(entry: UserWordEntry, lexicon: SentenceLexicon?): Boolean {
        if (lexicon == null || entry.word.length != 1) return false
        val syl = entry.pinyin.trim().lowercase()
        if (syl.isEmpty() || ' ' in syl) return false
        return lexicon.isNonDominantReading(entry.word[0], syl)
    }

    /** 统一为 MSIME 重排器提取最多 64 个简体汉字上下文（隐私或禁个性化时返回空串）。 */
    private fun rerankerContext(includePicked: Boolean): String {
        val options = currentInputEditorInfo?.imeOptions ?: 0
        val noPersonalized = (options and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        return ModelContext.extractForReranker(
            editorContext = rerankerEditorContext ?: editorContext,
            recentChinese = recentChinese,
            pickedText = if (includePicked) composition.pickedText else null,
            privateInput = privateInput,
            noPersonalizedLearning = noPersonalized,
            maxChars = ModelContext.RERANKER_MAX_CHARS,
        )
    }

    private fun rankCandidates(words: List<String>, input: String): List<String> =
        rankCandidatesWithEvidence(words, input, emptyList()).first

    private fun rankCandidatesWithEvidence(
        words: List<String>,
        input: String,
        evidences: List<CandidateEvidence>,
    ): Pair<List<String>, List<CandidateEvidence>> {
        if (words.isEmpty() || !chinese || privateInput || shapeInput || japanese || cantonese ||
            glideSessionActive || !usesRime() || composition.literals.isNotEmpty() ||
            input == noCorrectionCode || input.contains(PreeditText.SEPARATOR)
        ) return words to evidences
        val code = priorityInputCode(input) ?: return words to evidences
        val first = words.first()
        val corrected = correctionMarksFor(input)
        val firstPinned = evidences.firstOrNull()?.userPinned ?: (first in prioritySpellings)
        if (code.length < 2 || firstPinned ||
            first in quickPhraseText || first.length !in 1..SentenceGuessModels.MAX_CANDIDATE_CHARS
        ) return words to evidences
        val reading = nineSpellingOf(first)
        val inputKind = when {
            nineDigitMode() -> GuessInputKind.NINE_KEY
            fullPinyinInput() -> GuessInputKind.FULL_PINYIN
            else -> GuessInputKind.DOUBLE_PINYIN
        }
        val activeFuzzy = if (ZgSettings.fuzzyPinyinEnabled(this)) fuzzyReadingIds else emptySet()
        val activeAbbrev = activePinyinAbbrevEnabled()
        val scheme = pinyinEngineScheme()
        val preceding = rerankerContext(includePicked = true)
        val rightCtx = rightContextForReranker()
        val effectiveEvidences = if (evidences.size == words.size) evidences else {
            val engine = rimeEngine
            val sourceMap = if (correctionSourcesInput == input) correctionSources else emptyMap()
            CandidateGate.buildEvidences(
                words = words,
                rawInput = code,
                inputKind = inputKind,
                doublePinyinScheme = scheme,
                rawRecordOf = { word -> engine?.lastCandidateRecordOf(word) },
                spellingOf = { word ->
                    if (word in quickPhraseText) "" else nineSpellingOf(word)
                },
                pinnedWords = prioritySpellings.keys,
                quickPhrases = quickPhraseText.keys,
                correctedWords = corrected,
                correctionSourceOf = { word -> sourceMap[word].orEmpty() },
                dictionary = engine?.sentenceLexicon,
                fuzzyIds = activeFuzzy,
                allowAbbreviation = activeAbbrev,
                context = preceding,
            )
        }
        val nowMs = System.currentTimeMillis()
        val nowSec = nowMs / 1000L
        val noPersonalized = privateInput || activeFieldDecision.disableLearning ||
            ((currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        val isCompleteInput = completeCode(input)
        val extraBoosts = HashMap<String, Float>()
        val explicitRegretBoosts = HashMap<String, Float>()
        if (!noPersonalized && isCompleteInput) {
            val pool = words.take(24)
            val ambientBoosts = HashMap<String, Float>()
            for ((w, b) in sessionTopicCache.buildExtraBoosts(pool, nowMs, privateInput = false)) {
                ambientBoosts[w] = (ambientBoosts[w] ?: 0f) + b
            }
            val pkg = currentInputEditorInfo?.packageName
            if (!pkg.isNullOrBlank()) {
                val aw = loadAppWords()
                for (w in pool) {
                    val ab = aw.boostFor(pkg, w, nowSec = nowSec)
                    if (ab > 0f) ambientBoosts[w] = (ambientBoosts[w] ?: 0f) + ab
                }
            }
            val filteredAmbient = CandidateGate.filterAmbientBoosts(
                evidences = effectiveEvidences,
                rawBoosts = ambientBoosts,
                context = preceding,
                completeInput = true,
                topIsStopWord = sessionTopicCache.idfWeight(first) <= 0.0,
            )
            for ((w, b) in filteredAmbient) {
                extraBoosts[w] = (extraBoosts[w] ?: 0f) + b
            }
            for ((w, b) in loadContextualRegret().buildExtraBoosts(preceding, code, pool, nowSec)) {
                explicitRegretBoosts[w] = (explicitRegretBoosts[w] ?: 0f) + b
            }
        }
        val dictionary = rimeEngine?.sentenceLexicon
        val allowCompletions = first != sentenceReadingWord && libraryWord(first) !in userWordSet
        val result = CandidateReranker.rankWithEvidence(
            evidences = effectiveEvidences,
            context = preceding,
            reading = reading,
            mode = rerankMode,
            dictionary = dictionary,
            protectedWords = protectedSentenceWords(first),
            allowed = { it !in blockedWords && it !in deletedUserWords && displayWord(it) !in blockedWords },
            display = ::displayWord,
            rawInput = code,
            inputKind = inputKind,
            doublePinyinScheme = scheme,
            fuzzyIds = activeFuzzy,
            allowCrossReading = true,
            allowZeroContextRerank = true,
            allowLatticeOverTrusted = true,
            allowAbbreviation = activeAbbrev,
            allowCompletions = allowCompletions,
            extraBoosts = extraBoosts,
            explicitRegretBoosts = explicitRegretBoosts,
            score = { ctx, batch -> SentenceGuessEngine.rank(ctx, batch, rightCtx) },
        )
        ZgTrace.on("rerank") { result.trace.toTraceString() }
        var ranked = result.words
        var outEvidences = result.evidences
        // 当神经重排跳过/未就绪/超时时，仅在完整编码且满足首位门控（同读音或显式退格悔恨 >= 1.5）下执行 1-Shot 悔恨重排
        val modelActive = result.trace.modelCalled &&
            result.trace.modelResult !in setOf("skipped", "unavailable", "timeout", "invalid")
        if (!modelActive && !noPersonalized && isCompleteInput && outEvidences.size >= 2) {
            val regretEvidences = CandidateGate.rerankWithRegret(
                regret = loadContextualRegret(),
                evidences = outEvidences,
                context = preceding,
                code = code,
                completeInput = true,
                nowSec = nowSec,
            )
            if (regretEvidences !== outEvidences) {
                outEvidences = regretEvidences
                ranked = outEvidences.map { it.text }
            }
        }
        if (ranked.size > words.size) {
            sentenceReadingInput = input
            sentenceReadingWord = ranked.first()
            sentenceReading = reading
        }
        return ranked to outEvidences
    }

    /** 提取光标右侧紧邻的最多 4 个简体常见汉字，供 MSIME 双向填词重排使用。 */
    private fun rightContextForReranker(): String {
        val options = currentInputEditorInfo?.imeOptions ?: 0
        val noPersonalized = privateInput || activeFieldDecision.disableLearning ||
            (options and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        if (noPersonalized) return ""
        val cached = rightEditorContext
        if (cached != null) return cached
        val after = runCatching {
            targetInputConnection()?.getTextAfterCursor(8, 0)
        }.getOrNull()
        return ModelContext.extractRightContext(
            textAfterCursor = after,
            privateInput = privateInput,
            noPersonalizedLearning = noPersonalized,
        )
    }

    /** 清掉联想的上文：换输入框、收键盘与切语言时用。 */
    private fun clearPredictionContext() {
        clearPredictionRow()
        SentenceGuessEngine.clearRanking()
        lastChineseText = null
        prevChineseWord = null
        recentChinese = ""
        editorContext = null
        rerankerEditorContext = null
        rightEditorContext = null
        editorContextReadAt = 0L
        lastShownKey = null
        lastPredictionContext = ""
        lastShownPredictions = emptySet()
        lastStrokeLearn = null
        lastEnglishWord = null
        prevEnglishWord = null
        // 换了输入框 / 断了句，实体键盘那份光标前快照也作废
        englishSyncedBefore = null
        clearRimeContextHistoryIfReady()
    }

    /**
     * 读一次输入框里光标前后的汉字当补充上文，读不到就留空；可选预热跨句话题缓存。
     *
     * 光标每动一下都读一次太贵，[force] 为假时按 [EDITOR_CONTEXT_INTERVAL_MS] 节流；
     * 隐私输入框与明确要求不做个性化的输入框一个字符都不读。
     */
    private fun refreshEditorContext(force: Boolean = false, seedTopicCache: Boolean = false) {
        if (privateInput || !chinese || japanese) {
            editorContext = null
            rerankerEditorContext = null
            rightEditorContext = null
            return
        }
        val options = currentInputEditorInfo?.imeOptions ?: 0
        if (options and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0 || activeFieldDecision.disableLearning) {
            editorContext = null
            rerankerEditorContext = null
            rightEditorContext = null
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (!force && now - editorContextReadAt < EDITOR_CONTEXT_INTERVAL_MS) return
        editorContextReadAt = now
        val beforeLimit = if (seedTopicCache) SessionTopicCache.MAX_EDITOR_BEFORE_CHARS else EDITOR_CONTEXT_LOOKBEHIND
        val afterLimit = if (seedTopicCache) SessionTopicCache.MAX_EDITOR_AFTER_CHARS else 8
        val before = runCatching {
            currentInputConnection?.getTextBeforeCursor(beforeLimit, 0)
        }.getOrNull()
        val after = runCatching {
            currentInputConnection?.getTextAfterCursor(afterLimit, 0)
        }.getOrNull()
        editorContext = SessionContext.tailOf(before).ifEmpty { null }
        rerankerEditorContext = ModelContext.extractRawTail(before, EDITOR_CONTEXT_LOOKBEHIND).ifEmpty { null }
        rightEditorContext = ModelContext.extractRightContext(
            textAfterCursor = after,
            privateInput = false,
            noPersonalizedLearning = false,
        ).ifEmpty { null }
        if (seedTopicCache) {
            sessionTopicCache.seedFromEditor(
                textBeforeCursor = before,
                textAfterCursor = after,
                nowMs = System.currentTimeMillis(),
                privateInput = false,
            )
        }
    }

    /** 记一遍中文词对（含 skip-gram）；含非汉字的内容（标点、英文、表情）算断句但绝不清空跨句话题缓存。 */
    @Synchronized
    private fun recordChineseText(text: String) {
        if (privateInput) {
            clearPredictionContext()
            return
        }
        val noPersonalized = activeFieldDecision.disableLearning ||
            ((currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        if (!noPersonalized && text.isNotBlank()) {
            sessionTopicCache.recordCommit(text, nowMs = System.currentTimeMillis(), privateInput = false)
        }
        if (!chinese || japanese) return
        val word = text.trim()
        if (word.isEmpty() || word.any { it !in '一'..'鿿' }) {
            lastChineseText = null
            prevChineseWord = null
            recentChinese = ""
            editorContext = null
            rerankerEditorContext = null
            clearRimeContextHistoryIfReady()
            return
        }
        val prevPrev = prevChineseWord
        val previous = lastChineseText
        val context = recentChinese.takeLast(4)
        val shownCtx = libraryWord(lastPredictionContext)
        val simpWord = libraryWord(word)
        val matchedShownPrediction = shownCtx.isNotEmpty() && simpWord in lastShownPredictions
        lastShownPredictions = emptySet()
        recentChinese = (recentChinese + word).takeLast(RERANKER_RECENT_CHINESE_CHARS)
        // 在下一次光标回读前避免旧的编辑框快照遮住刚上屏的整句。
        editorContext = null
        rerankerEditorContext = null
        if (word.length > TypingStats.MAX_WORD_LENGTH) {
            prevChineseWord = previous
            lastChineseText = null
            return
        }
        prevChineseWord = previous
        lastChineseText = word
        if (!ZgSettings.learnUserInput(this) || noPersonalized) return
        if (matchedShownPrediction) {
            // 用户虽未伸手点击预测栏，但紧接着用键盘打出了预测栏已猜中的词，记作一次隐式正反馈防止被曝光惩罚误杀
            loadPredictionFeedback().recordClick(shownCtx, simpWord)
            predictionFeedbackDirty = true
            predictionFeedbackRevision++
        }
        val association = chineseWordPairs()
        if (association.recordAll(context, previous, word, prevPrev = prevPrev)) {
            chinesePairsDirty = true
            chinesePairsRevision++
            schedulePairFlush()
        }
    }

    /** 把中文词对写到盘上，收起键盘时调；销毁时当场写完。 */
    private fun flushChinesePairs(blocking: Boolean = false) {
        if (blocking) {
            runBlocking { writeChinesePairs() }
        } else {
            statsScope.launch { writeChinesePairs() }
        }
    }

    /** 词对快照与写盘串行化，写成功时代次没变才清脏。 */
    private suspend fun writeChinesePairs() {
        if (!chinesePairsDirty) return
        pairFlushMutex.withLock {
            val snapshot = synchronized(this) {
                if (!chinesePairsDirty) return@withLock
                val pairs = chinesePairs ?: return@withLock
                pairs to chinesePairsRevision
            }
            withContext(Dispatchers.IO) {
                val (pairs, revision) = snapshot
                val text = pairs.toText()
                runCatching {
                    val file = chinesePairsFile()
                    file.parentFile?.mkdirs()
                    writePairsAtomically(file, text)
                }.onSuccess {
                    synchronized(this@ZheGuangImeService) {
                        if (chinesePairsRevision == revision) chinesePairsDirty = false
                    }
                }.onFailure { Log.w(TAG, "write Chinese word pairs failed", it) }
            }
        }
    }

    private fun appWordsFile(): File = File(File(filesDir, "app_words"), "zh.tsv")

    /** 按应用词频；第一次用时从盘上读。 */
    @Synchronized
    private fun loadAppWords(): AppWords {
        appWords?.let { return it }
        val text = runCatching {
            val file = appWordsFile()
            if (file.isFile) file.readText(Charsets.UTF_8) else ""
        }.onFailure { Log.w(TAG, "read app words failed", it) }.getOrDefault("")
        val words = AppWords.parse(text)
        appWords = words
        return words
    }

    /** 记一条按应用词频（含编码索引，支持汉字与安全英文/技术词）；隐私输入框与关闭学习时不记。 */
    @Synchronized
    private fun recordAppWord(text: String, explicitCode: String? = null) {
        if (privateInput || activeFieldDecision.disableLearning || japanese) return
        if (!ZgSettings.learnUserInput(this)) return
        val word = text.trim()
        if (word.length !in 2..TypingStats.MAX_WORD_LENGTH) return
        val packageName = currentInputEditorInfo?.packageName ?: return
        loadAppWords().recordWithCode(packageName, word, explicitCode = explicitCode)
        appWordsDirty = true
        appWordsRevision++
        schedulePairFlush()
    }

    /** 当前应用里高频打过（至少达到置顶门槛次数）的几个词，交给候选置顶。 */
    private fun appBoostWords(): List<String> {
        val packageName = currentInputEditorInfo?.packageName ?: return emptyList()
        return loadAppWords().top(packageName, AppWords.MAX_CANDIDATES, minCount = AppWords.MIN_PROMOTE_COUNT)
    }

    /** 当前应用里常打、且按 PMI/Lift 编码索引或全码匹配的专属词（仅在完整编码下供第 2 位起软提升，绝不强置顶第 1 位）。 */
    private fun appBoostWordsFor(input: String, raw: List<String>): List<String> {
        if (shapeInput || japanese || cantonese) return emptyList()
        val packageName = currentInputEditorInfo?.packageName ?: return emptyList()
        val complete = completeCode(input)
        val code = priorityInputCode(input).orEmpty()
        val byCode = if (code.length >= 2) {
            loadAppWords().lookupByCode(packageName, code, limit = 6).map { it.word }
        } else {
            emptyList()
        }
        val boosted = (if (complete) byCode + appBoostWords() else byCode).distinct()
        if (boosted.isEmpty()) return emptyList()
        val total = input.count { it != PreeditText.SEPARATOR[0] }
        if (total <= 0) return emptyList()
        val boostSet = boosted.toHashSet()
        // 只把命中的应用常用词收进小表，避免为几百条无关候选新建大表
        val byLibraryWord = HashMap<String, String>(boosted.size * 2)
        for (candidate in raw) {
            val lib = if (traditionalActive) libraryWord(candidate) else candidate
            if (lib in boostSet) byLibraryWord.putIfAbsent(lib, candidate)
        }
        if (byLibraryWord.isEmpty()) return emptyList()
        val byCodeSet = byCode.toHashSet()
        return boosted.mapNotNull { word ->
            val candidate = byLibraryWord[word] ?: return@mapNotNull null
            if (MixedCandidates.isLatin(candidate)) {
                if (word in byCodeSet) candidate else null
            } else if (complete && consumesWholeInput(candidate, input, total)) {
                candidate
            } else {
                null
            }
        }
    }

    /** 候选的拼写是否正好用完整串输入。 */
    private fun consumesWholeInput(word: String, input: String, total: Int): Boolean {
        val syllables = chosenSyllables(word).ifEmpty { guessedSyllables(word, input) }
        if (syllables.isEmpty()) return false
        val consumed = if (fullPinyinInput()) {
            syllables.sumOf { it.length }
        } else {
            DoublePinyin.encode(syllables, pinyinEngineScheme()).length
        }
        return consumed == total
    }

    /** 把按应用词频写到盘上。 */
    private fun flushAppWords(blocking: Boolean = false) {
        if (blocking) {
            runBlocking { writeAppWords() }
        } else {
            statsScope.launch { writeAppWords() }
        }
    }

    private suspend fun writeAppWords() {
        if (!appWordsDirty) return
        pairFlushMutex.withLock {
            val snapshot = synchronized(this) {
                if (!appWordsDirty) return@withLock
                val words = appWords ?: return@withLock
                words to appWordsRevision
            }
            withContext(Dispatchers.IO) {
                val (words, revision) = snapshot
                val text = words.toText()
                runCatching {
                    val file = appWordsFile()
                    file.parentFile?.mkdirs()
                    writePairsAtomically(file, text)
                }.onSuccess {
                    synchronized(this@ZheGuangImeService) {
                        if (appWordsRevision == revision) appWordsDirty = false
                    }
                }.onFailure { Log.w(TAG, "write app words failed", it) }
            }
        }
    }

    /** 连打时合并落盘：停手 30 秒写一次，收键盘/销毁时还会各写一次。 */
    private fun schedulePairFlush() {
        pairFlushJob?.cancel()
        pairFlushJob = statsScope.launch {
            delay(PAIR_FLUSH_DELAY_MS)
            writeChinesePairs()
            writeAppWords()
            writeEnglishPairs()
            writePredictionFeedback()
            writePersonalIntel()
        }
    }

    private fun personalIntelDir(): File = File(filesDir, "personal_intel")
    private fun contextualRegretFile(): File = File(personalIntelDir(), "regret_zh.tsv")
    private fun appLanguageMemoryFile(): File = File(personalIntelDir(), "app_language.tsv")
    private fun adaptiveEmailSuffixesFile(): File = File(personalIntelDir(), "email_suffixes.tsv")

    @Synchronized
    private fun loadContextualRegret(): ContextualRegret {
        contextualRegret?.let { return it }
        val text = runCatching {
            contextualRegretFile().takeIf { it.isFile }?.readText(Charsets.UTF_8).orEmpty()
        }.onFailure { Log.w(TAG, "read contextual regret failed", it) }.getOrDefault("")
        return ContextualRegret.parse(text).also { contextualRegret = it }
    }

    @Synchronized
    private fun loadAppLanguageMemory(): AppLanguageMemory {
        appLanguageMemory?.let { return it }
        val text = runCatching {
            appLanguageMemoryFile().takeIf { it.isFile }?.readText(Charsets.UTF_8).orEmpty()
        }.onFailure { Log.w(TAG, "read app language memory failed", it) }.getOrDefault("")
        return AppLanguageMemory.decode(text).also { appLanguageMemory = it }
    }

    @Synchronized
    private fun loadAdaptiveEmailSuffixes(): AdaptiveEmailSuffixes {
        adaptiveEmailSuffixes?.let { return it }
        val text = runCatching {
            adaptiveEmailSuffixesFile().takeIf { it.isFile }?.readText(Charsets.UTF_8).orEmpty()
        }.onFailure { Log.w(TAG, "read adaptive email suffixes failed", it) }.getOrDefault("")
        return AdaptiveEmailSuffixes.parse(text).also { adaptiveEmailSuffixes = it }
    }

    private fun flushPersonalIntel(blocking: Boolean = false) {
        if (blocking) {
            runBlocking { writePersonalIntel() }
        } else {
            statsScope.launch { writePersonalIntel() }
        }
    }

    private suspend fun writePersonalIntel() {
        val regretSnap = synchronized(this) {
            if (contextualRegretDirty) contextualRegret?.let { it to contextualRegretRevision } else null
        }
        val appLangSnap = synchronized(this) {
            if (appLanguageMemoryDirty) appLanguageMemory?.let { it to appLanguageMemoryRevision } else null
        }
        val emailSnap = synchronized(this) {
            if (adaptiveEmailSuffixesDirty) adaptiveEmailSuffixes?.let { it to adaptiveEmailSuffixesRevision } else null
        }
        if (regretSnap == null && appLangSnap == null && emailSnap == null) return
        pairFlushMutex.withLock {
            withContext(Dispatchers.IO) {
                val dir = personalIntelDir()
                dir.mkdirs()
                if (regretSnap != null) {
                    runCatching {
                        writePairsAtomically(contextualRegretFile(), regretSnap.first.toText())
                    }.onSuccess {
                        synchronized(this@ZheGuangImeService) {
                            if (contextualRegretRevision == regretSnap.second) contextualRegretDirty = false
                        }
                    }.onFailure { Log.w(TAG, "write contextual regret failed", it) }
                }
                if (appLangSnap != null) {
                    runCatching {
                        writePairsAtomically(appLanguageMemoryFile(), appLangSnap.first.encode())
                    }.onSuccess {
                        synchronized(this@ZheGuangImeService) {
                            if (appLanguageMemoryRevision == appLangSnap.second) appLanguageMemoryDirty = false
                        }
                    }.onFailure { Log.w(TAG, "write app language memory failed", it) }
                }
                if (emailSnap != null) {
                    runCatching {
                        writePairsAtomically(adaptiveEmailSuffixesFile(), emailSnap.first.toText())
                    }.onSuccess {
                        synchronized(this@ZheGuangImeService) {
                            if (adaptiveEmailSuffixesRevision == emailSnap.second) adaptiveEmailSuffixesDirty = false
                        }
                    }.onFailure { Log.w(TAG, "write adaptive email suffixes failed", it) }
                }
            }
        }
    }

    /** 汇总近 7 天个人按键落点统计，构建高斯 MAP 自适应热区档案。 */
    private fun refreshTouchProfile() {
        runCatching {
            val recentDates = statsRepository.dates().takeLast(7)
            var merged = TypingStats()
            for (date in recentDates) {
                merged = merged.plus(statsRepository.read(date))
            }
            cachedTouchProfile = KeyTouchProfile.fromStats(merged)
        }.onFailure { Log.w(TAG, "refresh touch profile failed", it) }
    }

    private fun refreshTouchProfileAsync() {
        statsScope.launch { refreshTouchProfile() }
    }

    /** 构造当前落指的动态热区上下文（隐私/URL/邮箱/代码/数字/九键/手写/滑行中一律禁用）。 */
    private fun buildAdaptiveHitContext(): AdaptiveHitContext? {
        if (privateInput || activeFieldDecision.disableAdaptiveHitTest || page != Page.LETTERS ||
            inputMode == InputMode.NINE || inputMode == InputMode.HANDWRITING || inputMode == InputMode.VOICE ||
            shapeInput || japanese || glideSessionActive
        ) {
            return null
        }
        val mode = when {
            english -> HitPriorMode.ENGLISH
            fullPinyinInput() -> HitPriorMode.PINYIN_FULL
            else -> HitPriorMode.DOUBLE_PINYIN
        }
        return AdaptiveHitContext(
            mode = mode,
            composing = composing.toString(),
            touchProfile = cachedTouchProfile,
            disabled = false,
        )
    }

    /** 先写临时文件再改名，进程中途被杀不会留下半份词表。 */
    private fun writePairsAtomically(file: File, text: String) {
        val temp = File.createTempFile(file.name + ".", ".tmp", file.parentFile)
        try {
            temp.writeText(text, Charsets.UTF_8)
            if (!temp.renameTo(file)) {
                file.writeText(text, Charsets.UTF_8)
            }
        } finally {
            temp.delete()
        }
    }

    /** 把英文词对写到盘上，收起键盘时调；销毁时当场写完。 */
    private fun flushEnglishPairs(blocking: Boolean = false) {
        if (blocking) {
            runBlocking { writeEnglishPairs() }
        } else {
            statsScope.launch { writeEnglishPairs() }
        }
    }

    private suspend fun writeEnglishPairs() {
        val snapshot = synchronized(this) {
            if (!englishPairsDirty) return
            val pairs = englishPairs ?: return
            pairs to englishPairsRevision
        }
        pairFlushMutex.withLock {
            withContext(Dispatchers.IO) {
                val (pairs, revision) = snapshot
                val text = pairs.toText()
                runCatching {
                    val file = englishPairsFile()
                    file.parentFile?.mkdirs()
                    writePairsAtomically(file, text)
                }.onSuccess {
                    synchronized(this@ZheGuangImeService) {
                        if (englishPairsRevision == revision) englishPairsDirty = false
                    }
                }.onFailure { Log.w(TAG, "write English word pairs failed", it) }
            }
        }
    }

    /** 气泡里按音节加分隔符显示当前编码，攒下的原文接在编码后面。 */
    private fun preeditLabel(input: String): CharSequence {
        val body = codeWithLiterals(input)
        val picked = composition.pickedText
        return when {
            picked.isEmpty() -> body
            input.isEmpty() -> TextUtils.concat(picked, body)
            // 用 concat 拼接，九键已选音节的下划线才不会丢
            else -> TextUtils.concat(picked, PreeditText.SEPARATOR, body)
        }
    }

    /** 编码在气泡里的写法：攒下的原文按它当初的位置夹在编码中间。 */
    private fun codeWithLiterals(code: String): CharSequence {
        val literals = composition.literals
        if (literals.isEmpty()) return preeditBody(code)
        // 九键的显示是「已确认音节 + 剩余数字的拼写」，不能按编码字符切开，原文接在最后
        if (chinese && inputMode == InputMode.NINE) {
            return TextUtils.concat(preeditBody(code), composition.literalsText)
        }
        val builder = SpannableStringBuilder()
        var from = 0
        for (literal in literals) {
            val at = PreeditText.indexAfterKeys(code, literal.keys)
            builder.append(preeditBody(code.substring(from, at)))
            builder.append(literal.text)
            from = at
        }
        return builder.append(preeditBody(code.substring(from)))
    }

    /** 编码在气泡里的写法：按音节加分隔符，字形输入画字形，日语画假名。 */
    private fun preeditBody(input: String): CharSequence = when {
        japanese && japaneseConverted -> {
            val word = candidates.getOrNull(japaneseCandidateIndex)
            if (word.isNullOrEmpty()) {
                japanesePreedit(input)
            } else {
                word + japanesePendingTail(input, word)
            }
        }
        japanese -> japanesePreedit(input)
        cantonese -> if (latinPreedit) PreeditText.latin(input) else PreeditText.jyutping(input)
        !chinese -> input
        // 打的是英文单词：原样显示字母，不切成 he'l'l'o
        latinPreedit -> PreeditText.latin(input)
        // 笔画模式使用矢量 Span 渲染五画，任意字体下零豆腐块且绝不出「乙」
        strokeMode -> StrokeGlyphRenderer.formatPreedit(StrokeKeys.display(input))
        // 其余字形输入的气泡显示字根 / 注音符号，不是引擎收到的码
        shapeInput -> shapeDisplay(input)
        inputMode == InputMode.FULL -> PreeditText.fullPinyin(input)
        inputMode == InputMode.NINE -> ninePreedit()
        else -> PreeditText.doublePinyin(input)
    }

    /** 气泡里的拼音能不能点开编辑：中文组字、没攒原文、没进整页视图时给；部分选字后剩下的编码照样能改。 */
    private fun preeditEditable(): Boolean = chineseLike && !japanese && !shapeInput &&
        !hardwareBar && page == Page.LETTERS && composition.literals.isEmpty()

    /** 气泡显示串开头「已选文字 + 分隔符」占几个字符，这一段不是编码，换算光标时要跳过。 */
    private fun preeditPrefixLength(): Int =
        if (composition.picked.isEmpty() || composing.isEmpty()) 0 else composition.pickedText.length + 1

    /** 点气泡：把光标放到点的位置，之后的字母与退格都改这里。 */
    private fun handlePreeditTouch(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_DOWN) return true
        if (composing.isEmpty() || !preeditEditable()) return true
        composition.caret = preeditCaretAt(event.x)
        settlePreeditCaret()
        refreshPreeditCaret()
        if (composition.caret >= 0) feedback.pick(preeditView)
        ZgTrace.on("preedit") { "点气泡 x=${event.x} → 光标在第 ${composition.caret} 键" }
        return true
    }

    /** 光标落在最右、组字清空或者不该编辑了就退出编辑。 */
    private fun settlePreeditCaret() {
        if (composition.caret < 0) return
        if (composing.isEmpty() || !preeditEditable() ||
            composition.caret >= PreeditText.keysAt(composing, composing.length)
        ) {
            composition.caret = -1
        }
    }

    /** 触摸点落在显示串的哪个位置，换算成「光标前有几键」。 */
    private fun preeditCaretAt(x: Float): Int {
        val layout = preeditView.layout ?: return composing.length
        val display = preeditView.text ?: return composing.length
        val offset = layout.getOffsetForHorizontal(0, (x - preeditView.totalPaddingLeft).coerceAtLeast(0f))
        // 点在已选文字上就当光标在剩余编码最前面
        val prefix = preeditPrefixLength().coerceAtMost(display.length)
        return PreeditText.keysAt(display.subSequence(prefix, display.length), (offset - prefix).coerceAtLeast(0))
    }

    /** 按当前光标重画气泡里的光标；没在编辑时不画。 */
    private fun refreshPreeditCaret() {
        if (!::preeditView.isInitialized) return
        // 编辑时把字距放宽，光标左右各留一点空隙
        preeditView.letterSpacing = if (composition.caret >= 0) PREEDIT_EDIT_SPACING else 0f
        val display = preeditView.text
        preeditView.caretIndex = if (composition.caret < 0 || display.isNullOrEmpty()) {
            -1
        } else {
            val prefix = preeditPrefixLength().coerceAtMost(display.length)
            prefix + PreeditText.displayIndex(display.subSequence(prefix, display.length), composition.caret)
        }
    }

    /** 气泡编辑中插入按键：插在光标处，光标跟着往后挪，候选照常重取。 */
    private fun insertPreeditKey(text: String) {
        val at = PreeditText.indexAfterKeys(composing, composition.caret.coerceAtLeast(0))
        composing.insert(at, text)
        composition.caret += text.length
        ZgTrace.on("preedit") { "气泡插入 '$text' → composing=$composing 光标在第 ${composition.caret} 键" }
        afterPreeditEdit()
    }

    /** 气泡编辑中退格：光标在剩余编码最前面且有已选片段时先退回上一段选字，否则删掉光标前那个按键。 */
    private fun deleteBeforePreeditCaret() {
        if (composition.caret <= 0) {
            if (composition.picked.isNotEmpty()) {
                restoreLastPick()
                afterPreeditEdit()
            }
            return
        }
        val end = PreeditText.indexAfterKeys(composing, composition.caret)
        val start = PreeditText.indexAfterKeys(composing, composition.caret - 1)
        if (start >= end) return
        composing.delete(start, end)
        composition.caret--
        ZgTrace.on("preedit") { "气泡退格 → composing=$composing 光标在第 ${composition.caret} 键" }
        afterPreeditEdit()
    }

    /** 改完组字：九键的读法跟着作废，光标收一下，候选重取。 */
    private fun afterPreeditEdit() {
        // 九键的气泡显示是按已确认音节拼出来的，动了数字就交回引擎按默认切分
        if (inputMode == InputMode.NINE) composition.fixed.clear()
        settlePreeditCaret()
        updateCandidates()
    }

    /**
     * 九键气泡。
     *
     * 已确认的音节按字母显示并加下划线，后面接剩余数字对应的拼写；没有拼写时只显示已确认部分。
     */
    private fun ninePreedit(): CharSequence {
        val fixed = nineFixed()
        val rest = nineRestSpelling(fixed)
        if (fixed.isEmpty()) return rest
        val text = StringBuilder(fixed.joinToString(PreeditText.SEPARATOR) { it.letters })
        if (rest.isNotEmpty()) text.append(PreeditText.SEPARATOR).append(rest)
        val spanned = SpannableString(text)
        var index = 0
        for (reading in fixed) {
            spanned.setSpan(
                UnderlineSpan(),
                index,
                index + reading.letters.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            index += reading.letters.length + 1
        }
        return spanned
    }

    /** 气泡里剩余数字的拼写：优先用能覆盖整段剩余数字的候选拼写。 */
    private fun nineRestSpelling(fixed: List<NineKeySyllables.Reading>): String {
        val rest = nineRestDigits(composing.toString(), fixed)
        if (rest.isEmpty()) return ""
        val spellings = buildList {
            if (topSpelling.isNotEmpty()) add(topSpelling)
            for (candidate in candidates) {
                val spelling = nineSpellingOf(candidate)
                if (spelling.isNotEmpty() && spelling !in this) add(spelling)
            }
        }
        return NineKeySyllables.restSpelling(
            rest = rest,
            spellings = spellings,
            fixedCount = fixed.size,
            prevSyllable = fixed.lastOrNull()?.letters,
            bigram = SyllableBigram,
        )
    }

    /** 九键与 26 键全拼都按全拼串取候选、算长度、做模糊音。 */
    private fun fullPinyinInput(): Boolean = inputMode == InputMode.FULL || inputMode == InputMode.NINE

    /** 九键是否走数字方案：数字串原样交给 rime，音节切分与选词交给语法模型。 */
    private fun nineDigitMode(): Boolean = chinese && inputMode == InputMode.NINE && usesRime()

    /** 送给引擎的编码：九键把确认过读法的音节发成拼音字母、还没定的发数字；其余原样送。 */
    private fun engineInput(input: String): String {
        if (!nineDigitMode()) return input
        val fixed = nineFixed()
        if (fixed.isEmpty()) return input
        val rest = nineRestDigits(input, fixed)
        val head = fixed.joinToString(PreeditText.SEPARATOR) { it.letters }
        return if (rest.isEmpty()) head else head + PreeditText.SEPARATOR + rest
    }

    /** 当前是否处于双拼方案，若是则返回对应 [DoublePinyinScheme]。 */
    private fun activeDoublePinyinScheme(): DoublePinyinScheme? =
        if (chinese && !fullPinyinInput() && !shapeInput && !cantonese && !japanese) pinyinEngineScheme() else null

    /** 当前是否处于双拼方案且已开启双拼简拼开关。 */
    private fun activeDoublePinyinAbbrevEnabled(): Boolean =
        activeDoublePinyinScheme() != null && ZgSettings.doublePinyinAbbrevEnabled(this)

    /** 当前输入方案是否启用了简拼匹配：全拼读全拼简拼开关，双拼读双拼简拼开关。 */
    private fun activePinyinAbbrevEnabled(): Boolean = when {
        !chinese || shapeInput || japanese || cantonese -> false
        fullPinyinInput() -> ZgSettings.fullPinyinAbbrevEnabled(this)
        else -> ZgSettings.doublePinyinAbbrevEnabled(this)
    }

    /**
     * 中英混输的摆放参数：构建完整概率化中英竞争上下文。
     *
     * 开关关掉或不在中文模式时返回 null，拉丁候选整批不出现。
     */
    private fun mixedContext(input: String, raw: List<String> = emptyList()): MixedContext? {
        // 字形输入与粤拼的码都不是拼音，混输摆位不适用
        if (!chinese || japanese || cantonese || shapeInput || !usesRime() || !ZgSettings.mixedInputEnabled(this)) return null
        val code = engineInput(input)
        val inputKind = when {
            nineDigitMode() -> GuessInputKind.NINE_KEY
            fullPinyinInput() -> GuessInputKind.FULL_PINYIN
            else -> GuessInputKind.DOUBLE_PINYIN
        }
        val scheme = pinyinEngineScheme()
        // 手打的分隔符不算编码本身，判合法性时去掉
        val cleanCode = if (fullPinyinInput()) code.replace(PreeditText.SEPARATOR, "") else code
        val valid = nineDigitMode() || validInput(cleanCode)
        val firstCn = raw.firstOrNull { !MixedCandidates.isLatin(it) && !CandidateOrder.isEmoji(it) }
        val dict = rimeEngine?.sentenceLexicon
        val libCn = firstCn?.let(::libraryWord).orEmpty()
        val cnDictWeight = if (libCn.isNotEmpty() && dict != null) dict.weightOf(libCn) else 0L
        val hasWholeDictHit = if (firstCn == null) {
            false
        } else {
            val sp = nineSpellingOf(firstCn)
            val covers = if (sp.isNotEmpty()) {
                CandidateGate.coversWholeInput(
                    candidateText = firstCn,
                    spelling = sp,
                    rawInput = cleanCode,
                    inputKind = inputKind,
                    doublePinyinScheme = scheme,
                )
            } else {
                false
            }
            covers && (cnDictWeight > 0L || rimeEngine?.isDictionaryWord(libCn) == true)
        }
        val sceneBonus = when (activeSceneProfile.scene) {
            InputScene.CODE_TERMINAL -> 2.0
            InputScene.URL_BROWSER, InputScene.EMAIL -> 1.6
            InputScene.SEARCH -> 0.5
            else -> 0.0
        }
        return MixedContext(
            pinyinValid = valid,
            inputKind = inputKind,
            doublePinyinScheme = scheme,
            hasWholeDictHit = hasWholeDictHit,
            cnDictWeight = cnDictWeight,
            englishSceneBonus = sceneBonus,
            englishWeightOf = if (englishDictionaryReady) englishDictionary::frequencyOf else null,
        )
    }

    /** 候选栏个人排序使用的一条用户词，显式手动词强置顶，学习词与导入词走次选位个人排序。 */
    private data class PriorityCandidate(
        val word: String,
        val pinyin: String,
        val count: Int,
        val manual: Boolean,
        val recentAt: Long = 0L,
        val score: Double = 0.0,
    )

    /** 当前输入命中的用户词，近期选词优先前移至第 2 位，其余按「对数词频 + 14 天余温」降序。 */
    private fun priorityWordsFor(input: String): List<PriorityCandidate> {
        // 用户词的码是拼音，字形输入与粤拼的编码空间不同，命中不了
        if (!chinese || japanese || cantonese || shapeInput || input.isEmpty() || !usesRime()) return emptyList()
        val code = priorityInputCode(input) ?: return emptyList()
        refreshUserPriorityIndex()
        val codes = if (nineDigitMode()) {
            listOf(code)
        } else {
            UserWordCode.fuzzyPriorityCodes(
                code = code,
                fullPinyin = fullPinyinInput(),
                scheme = pinyinEngineScheme(),
                fuzzyIds = fuzzyReadingIds,
            )
        }
        val basis = candidateLengthBasis.ifEmpty { input }
        val expected = when {
            nineDigitMode() -> 0
            fullPinyinInput() -> CandidateLength.fullPinyin(basis)
            else -> CandidateLength.doublePinyin(basis)
        }
        val matched = ArrayList<UserWordEntry>()
        val exactWords = HashSet<String>()
        val manualKeys = manualUserKeys
        for (index in codes.indices) {
            val bucket = userPriorityIndex.lookup(codes[index])
            if (bucket.isEmpty()) continue
            for (entry in bucket) {
                if (!CandidateLength.matches(entry.word, expected)) continue
                val manual = "${entry.word}\t${entry.pinyin}" in manualKeys
                if (!UserPriorityOrder.shouldApplyPersonalBoost(entry, manual)) continue
                matched.add(entry)
                if (index == 0) exactWords.add(entry.word)
            }
        }
        if (matched.isEmpty()) return emptyList()
        val now = maxOf(SystemClock.elapsedRealtime(), lastRecentLearnedAt.get())
        val nowSec = System.currentTimeMillis() / 1000L
        val seen = HashSet<String>()
        val result = ArrayList<PriorityCandidate>()
        val lexicon = rimeEngine?.sentenceLexicon
        val ordered = UserPriorityOrder.order(
            matched,
            exactWords = exactWords,
            learnedAt = recentlyLearnedAt,
            now = now,
            lastUsedSec = lastUsedSecMap,
            nowSec = nowSec,
            allowWarmBoost = { entry -> !isRareSinglePolyphone(entry, lexicon) },
        )
        for (entry in ordered) {
            // 拼音统一成音节分隔的写法，气泡与部分选字按音节取
            if (seen.add(entry.word)) {
                val manual = "${entry.word}\t${entry.pinyin}" in manualKeys
                val recentAt = if (manual) 0L else UserPriorityOrder.activeRecentAt(entry.word, entry.pinyin, recentlyLearnedAt, now)
                val warmSec = if (manual || isRareSinglePolyphone(entry, lexicon)) 0L else (lastUsedSecMap[entry.word] ?: 0L)
                val score = UserPriorityOrder.personalScore(entry.count, warmSec, nowSec)
                result.add(
                    PriorityCandidate(
                        word = displayWord(entry.word),
                        pinyin = UserWordCode.syllables(entry.pinyin).joinToString(" "),
                        count = entry.count,
                        manual = manual,
                        recentAt = recentAt,
                        score = score,
                    ),
                )
            }
        }
        return result
    }

    /** 学到一个词时只更新它命中的编码桶。 */
    private fun addToUserPriorityIndex(entry: UserWordEntry) {
        val startedAt = SystemClock.elapsedRealtime()
        val scheme = pinyinEngineScheme()
        // 索引还没建好、方案变了或后台正在重建：交给整张重建，它会带上这个词
        if (indexMode != inputMode || indexScheme != scheme || userPriorityDirty ||
            priorityIndexJob?.isActive == true
        ) {
            schedulePriorityIndex()
            return
        }
        userPriorityIndex.upsert(entry)
        ZgTrace.on("userdict") {
            "增量更新置顶索引 word=${entry.word} ${SystemClock.elapsedRealtime() - startedAt}ms"
        }
    }

    /** 取候选前确认索引是当前方案的：掉了或脏了就排后台重建，建好前只是不置顶。 */
    private fun refreshUserPriorityIndex() {
        val scheme = pinyinEngineScheme()
        if (indexMode != inputMode || indexScheme != scheme) {
            // 换了模式或双拼方案，索引要按新编码重来，旧索引不能继续参与命中
            userPriorityIndex = UserPriorityIndex.EMPTY
            schedulePriorityIndex()
            return
        }
        if (userPriorityDirty) schedulePriorityIndex()
    }

    /**
     * 后台重建整张置顶索引，建好前只是不置顶，不会卡按键。
     *
     * 建的过程中词库又变了就按最新的再来一轮。
     */
    private fun schedulePriorityIndex() {
        synchronized(priorityIndexLock) {
            userPriorityDirty = true
            if (priorityIndexJob?.isActive == true) return
            priorityIndexJob = scope.launch {
                while (true) {
                    val mode = inputMode
                    val scheme = pinyinEngineScheme()
                    val entries = userPriorityEntries
                    val sessionExtras =
                        if (sessionLearnedMap.isEmpty()) emptyList() else sessionLearnedMap.values.toList()
                    userPriorityDirty = false
                    val startedAt = SystemClock.elapsedRealtime()
                    val built = withContext(Dispatchers.IO) {
                        buildPriorityIndex(entries, sessionExtras, mode, scheme)
                    }
                    userPriorityIndex = built
                    indexMode = mode
                    indexScheme = scheme
                    ZgTrace.on("userdict") {
                        "后台重建置顶索引 词=${entries.size} ${SystemClock.elapsedRealtime() - startedAt}ms"
                    }
                    // 建的过程中词库又变了或换了方案，就按最新的再来一轮
                    if (!userPriorityDirty && mode == inputMode &&
                        scheme == pinyinEngineScheme()
                    ) {
                        break
                    }
                }
                if (composing.isNotEmpty()) updateCandidates()
            }
        }
    }

    /** 当前编码桶及共享前缀桶（如 `uih` / `shih`）中是否已存在其他竞争用户词，避免高频首选词在打全码时漏记次数。 */
    private fun hasCompetingPriorityWord(
        input: String,
        currentWord: String,
        syllables: List<String> = emptyList(),
    ): Boolean {
        val codes = LinkedHashSet<String>(4)
        priorityInputCode(input)?.let(codes::add)
        if (syllables.isNotEmpty()) {
            when (inputMode) {
                InputMode.FULL -> codes.addAll(UserWordCode.fullCodes(syllables, allowTrailingInitial = true))
                InputMode.NINE -> UserWordCode.nineDigits(syllables).takeIf { it.isNotEmpty() }?.let(codes::add)
                else -> codes.addAll(
                    UserWordCode.doubleCodes(syllables, pinyinEngineScheme(), allowTrailingInitial = true),
                )
            }
        }
        if (codes.isEmpty()) return false
        return userPriorityIndex.hasCompetingWord(
            codes = codes.toList(),
            currentWord = currentWord,
            prefixWordLength = currentWord.length,
        )
    }

    private fun isSystemDictionaryMultiWord(word: String): Boolean =
        rimeEngine?.isDictionaryWord(word) == true || PinyinLexicon.hasWord(word)

    private fun isManualUserEntry(entry: UserWordEntry, autoKeys: Set<String>): Boolean {
        val key = "${entry.word}\t${entry.pinyin}"
        return key !in autoKeys && key !in sessionAutoLearnedKeys
    }

    private fun isRecentBurstWord(word: String, now: Long): Boolean {
        val at = recentBurstAt[word] ?: return false
        return now - at in 0..UserPriorityOrder.SHORT_REPEAT_WINDOW_MS
    }

    private fun shouldPromoteWithAutoKeys(entry: UserWordEntry, autoKeys: Set<String>, now: Long): Boolean =
        UserPriorityOrder.shouldPromote(
            entry = entry,
            isManual = isManualUserEntry(entry, autoKeys),
            inSystemDict = isSystemDictionaryMultiWord(entry.word),
            recentBurst = isRecentBurstWord(entry.word, now),
        )

    private fun shouldPromoteEntry(entry: UserWordEntry, now: Long): Boolean =
        shouldPromoteWithAutoKeys(entry, autoLearnedOnlyKeys, now)

    private fun allowTrailingInitialFor(entry: UserWordEntry, autoKeys: Set<String>): Boolean =
        UserPriorityOrder.shouldApplyPersonalBoost(entry, isManualUserEntry(entry, autoKeys))

    /** 按当前模式与方案构建紧凑编码索引。 */
    private fun buildPriorityIndex(
        entries: List<UserWordEntry>,
        sessionExtras: List<UserWordEntry>,
        mode: InputMode,
        scheme: DoublePinyinScheme,
    ): UserPriorityIndex {
        val autoKeys = autoLearnedOnlyKeys
        return UserPriorityIndex.build(entries, sessionExtras) { entry ->
            val allowTrailing = allowTrailingInitialFor(entry, autoKeys)
            when (mode) {
                InputMode.FULL -> UserWordCode.fullCodes(entry.pinyin, allowTrailingInitial = allowTrailing)
                InputMode.NINE -> listOfNotNull(UserWordCode.nineDigits(entry.pinyin).ifEmpty { null })
                else -> UserWordCode.doubleCodes(entry.pinyin, scheme, allowTrailingInitial = allowTrailing)
            }
        }
    }

    /** 当前输入对应的用户词编码；九键把已确认音节的字母段换成数字。 */
    private fun priorityInputCode(input: String): String? {
        if (!nineDigitMode()) {
            return input.lowercase().replace(PreeditText.SEPARATOR, "").ifEmpty { null }
        }
        // 九键的 composing 本身就是数字码：近音读音的字母数与按键数不等，从字母反推会少算几位
        return input.filter { it in '0'..'9' }.ifEmpty { null }
    }

    /** 九键数字方案下引擎给某条候选的拼音拼写，用于气泡与部分选字；查不到时返回空串。 */
    private fun nineSpellingOf(word: String): String {
        prioritySpellings[word]?.let { return it }
        if (word == sentenceReadingWord && sentenceReadingInput == composing.toString()) return sentenceReading
        // 拉丁候选的注释是字母码或补全标记，不能当拼音用
        if (MixedCandidates.isLatin(word)) return ""
        if (!usesRime()) return ""
        return normalizeSpelling(rimeEngine?.spellingOf(word).orEmpty())
    }

    /** 把 rime 的拼写提示统一成分隔符分音节的小写拼音。 */
    private fun normalizeSpelling(spelling: String): String {
        if (spelling.isEmpty()) return ""
        val separator = PreeditText.SEPARATOR[0]
        // 多数情况下 rime 返回的拼写已符合规范，先线性扫描确认无须分配新串
        var fastOk = true
        var prevSep = true
        for (i in spelling.indices) {
            val c = spelling[i]
            if (c in 'a'..'z') {
                prevSep = false
            } else if (c == separator && !prevSep) {
                prevSep = true
            } else {
                fastOk = false
                break
            }
        }
        if (fastOk && !prevSep) return spelling
        val builder = StringBuilder(spelling.length)
        for (i in spelling.indices) {
            val lower = spelling[i].lowercaseChar()
            val mapped = if (lower == ' ' || lower == '\'') separator else lower
            if (mapped !in 'a'..'z' && mapped != separator) continue
            if (mapped == separator && (builder.isEmpty() || builder[builder.length - 1] == separator)) continue
            builder.append(mapped)
        }
        while (builder.isNotEmpty() && builder[builder.length - 1] == separator) builder.setLength(builder.length - 1)
        return builder.toString()
    }

    /** 第一条候选的拼音拼写，气泡、部分选字与造词共用。 */
    private var topSpelling = ""

    /** 气泡按原输入显示：第一条候选是拉丁候选且输入读不成拼音。 */
    private var latinPreedit = false

    /** 本次输入置顶的用户词到拼音拼写的映射，rime 候选里没有它们时也能算音节。 */
    private var prioritySpellings: Map<String, String> = emptyMap()

    /** 本次候选原始列表中「词面 -> 表情」的映射，供选中表情时定位挂靠原词并换算消耗键数。 */
    private var candidateEmojiByWord: Map<String, String> = emptyMap()

    private var sentenceReadingWord = ""
    private var sentenceReadingInput = ""
    private var sentenceReading = ""

    /** 按本句查词，避免把整份用户词表交给异步推理。 */
    private fun protectedSentenceWords(candidate: String): Set<String> {
        val text = libraryWord(candidate)
        return SentenceRanking.protectedWords(text, sentenceUserWords, rimeEngine?.sentenceLexicon)
    }

    private fun refineSentenceCandidates(
        items: List<String>,
        input: String,
        priority: List<PriorityCandidate>,
    ): List<String> {
        sentenceReadingWord = ""
        val first = items.firstOrNull() ?: return items
        if (!chinese || shapeInput || cantonese || japanese || !usesRime() || glideSessionActive ||
            first.length !in 4..SentenceGuessModels.MAX_CANDIDATE_CHARS || input == noCorrectionCode ||
            input.contains(PreeditText.SEPARATOR) || first in correctionMarksFor(input) ||
            first in quickPhraseText || composition.literals.isNotEmpty()
        ) return items
        val engine = rimeEngine ?: return items
        val dictionary = engine.sentenceLexicon ?: run {
            engine.warmDictionaryWords()
            return items
        }
        val code = priorityInputCode(input) ?: return items
        val kind = when {
            nineDigitMode() -> GuessInputKind.NINE_KEY
            fullPinyinInput() -> GuessInputKind.FULL_PINYIN
            else -> GuessInputKind.DOUBLE_PINYIN
        }
        if (priority.isNotEmpty()) {
            val candidate = priority.first()
            val word = candidate.word
            val pinyin = candidate.pinyin
            val simple = libraryWord(word)
            if (word == first) {
                val key = simple + "\t" + pinyin
                if (recentlyLearnedAt.containsKey(key) || recentlyLearnedAt.containsKey(simple) || traditionalActive) return items
                if (key !in autoLearnedOnlyKeys || key in sentenceUserKeys) return items
                val entry = userPriorityIndex.lookup(code).firstOrNull { it.word == simple && it.pinyin == pinyin }
                if (entry?.count != 1) return items
                return SentenceRanking.preferCompleteEnding(items, dictionary, pinyin.replace(" ", PreeditText.SEPARATOR)) {
                    normalizeSpelling(engine.spellingOf(it))
                }
            }
        }
        val reading = normalizeSpelling(engine.spellingOf(first))
        if (reading.isEmpty()) return items
        val strength = if (ZgSettings.correctionEnabled(this) && ZgSettings.correctionNeighborEnabled(this)) {
            ZgSettings.correctionStrength(this)
        } else CorrectionStrength.NEVER
        val baseRefined = SentenceRanking.refine(
            items, code, reading, dictionary, kind, pinyinEngineScheme(), strength,
            neighbors = correctionNeighbors.ifEmpty { Correction.defaultNeighbors },
            userWords = sentenceUserWords,
            protectedWords = protectedSentenceWords(first),
            repeated = { word, syllables -> word + "\t" + syllables in sentenceUserKeys },
            traditional = traditionalActive,
            blocked = blockedWords,
        )
        var outItems = baseRefined?.candidates ?: items
        var outWord = baseRefined?.word ?: first
        var outReading = baseRefined?.reading ?: reading
        baseRefined?.correctedCode?.let { source ->
            correctionSourcesInput = input
            correctionSources = correctionSources + (outWord to source)
            correctionMarks = correctionMarks + outWord
        }
        val lmRefined = if (
            baseRefined?.correctedCode == null && !privateInput &&
            rerankMode != RerankMode.BASELINE_RIME && rerankMode != RerankMode.MSIME_OFF &&
            SentenceGuessEngine.isRankingReady()
        ) {
            val topCandidate = outItems.firstOrNull() ?: outWord
            val refineDeadline = SystemClock.elapsedRealtime() + SENTENCE_REFINE_BUDGET_MS
            SentenceRanking.refineWithLm(
                candidates = outItems,
                input = code,
                reading = outReading,
                dictionary = dictionary,
                kind = kind,
                scheme = pinyinEngineScheme(),
                context = rerankerContext(includePicked = true),
                rightContext = rightContextForReranker(),
                userWords = sentenceUserWords,
                protectedWords = protectedSentenceWords(topCandidate),
                traditional = traditionalActive,
                blocked = blockedWords,
                spellingOf = { normalizeSpelling(engine.spellingOf(it)) },
                correctedWords = correctionMarksFor(input),
                maxRoundsOverride = 2,
                maxBatch = 24,
                maxTrieNodes = 96,
                totalBudgetMs = SENTENCE_REFINE_BUDGET_MS,
                clockMs = SystemClock::elapsedRealtime,
                score = { ctx, batch, rCtx ->
                    val remaining = refineDeadline - SystemClock.elapsedRealtime()
                    if (remaining < 4L) null
                    else SentenceGuessEngine.scoreBatch(ctx, batch, rCtx, budgetMs = remaining)
                },
            )
        } else {
            null
        }
        if (lmRefined != null) {
            outItems = lmRefined.candidates
            outWord = lmRefined.word
            outReading = lmRefined.reading
        }
        if (baseRefined == null && lmRefined == null) return items
        sentenceReadingInput = input
        sentenceReadingWord = outWord
        sentenceReading = outReading
        return outItems
    }

    /** 候选栏上带原文的写法，与 [candidates] 一一对应；没攒原文时就是同一份。 */
    private var candidateViews: List<String> = emptyList()

    /** 这一轮候选里打得出名字的快捷短语：候选栏上的写法 → 要上屏的内容。 */
    private var quickPhraseText: Map<String, String> = emptyMap()

    /** 这一拍摆在第二位的符号候选（快速打符号），点它只把符号上屏。 */
    private var symbolCandidate: String? = null

    /** 快速打符号命中的符号：编码整串是英文名，或候选最前面几条是汉字名。 */
    private fun symbolFor(input: String, candidates: List<String>): String? {
        if (japanese || shapeInput || !chineseLike) return null
        SymbolNames.forInput(input)?.let { return it }
        // 汉字名要等编码打完才认，半截编码（打 s 就有「上」）不出符号
        if (!completeCode(input)) return null
        return SymbolNames.forCandidates(candidates)
    }

    /** 符号候选摆在第二位：第一位留原来的首选，已经在列表里就不重复。 */
    private fun withSymbolAtSecond(list: List<String>, symbol: String): List<String> {
        if (symbol in list) return list
        val at = minOf(1, list.size)
        return list.subList(0, at) + symbol + list.subList(at, list.size)
    }

    /** 整串编码读完没有：全拼按严格音节切、双拼解得出去、九键能拼成完整音节。 */
    private fun completeCode(input: String): Boolean {
        if (input.isEmpty()) return false
        if (inputMode == InputMode.NINE) {
            return NineKeySyllables.spellDigits(
                digits = input.replace(PreeditText.SEPARATOR, ""),
                bigram = SyllableBigram,
            ).isNotEmpty()
        }
        return validInput(input)
    }

    /** 短语表按当前方案编好的名字编码，短语与方案变了才重建。 */
    private var quickPhrasesCache: List<QuickPhrase>? = null
    private var quickPhraseEntries: List<QuickPhraseTyping.Entry> = emptyList()
    private var quickPhraseSource: List<QuickPhrase> = emptyList()
    private var quickPhraseMode: QuickPhraseTyping.CodeMode? = null

    /** 当前输入方式把名字编成什么码；字形输入与英日不认。 */
    private fun quickPhraseCodeMode(): QuickPhraseTyping.CodeMode? = when (inputMode) {
        InputMode.FULL -> QuickPhraseTyping.CodeMode.Full
        InputMode.NINE -> QuickPhraseTyping.CodeMode.Nine
        InputMode.XIAOHE, InputMode.ZIRANMA, InputMode.MICROSOFT ->
            QuickPhraseTyping.CodeMode.Double(pinyinEngineScheme())
        else -> null
    }

    /** 当前方案的短语索引；开关关着、非中文、字形输入时为空。 */
    private fun phraseEntries(): List<QuickPhraseTyping.Entry> {
        if (!chinese || japanese || shapeInput) return emptyList()
        if (!ZgSettings.quickPhraseTypingEnabled(this)) return emptyList()
        val mode = quickPhraseCodeMode() ?: return emptyList()
        val phrases = quickPhrasesCache ?: ZgSettings.quickPhrases(this).also { quickPhrasesCache = it }
        if (phrases == quickPhraseSource && mode == quickPhraseMode) return quickPhraseEntries
        quickPhraseSource = phrases
        quickPhraseMode = mode
        quickPhraseEntries = QuickPhraseTyping.index(phrases, mode)
        return quickPhraseEntries
    }

    /**
     * 打出来的整串编码正好是某条快捷短语的名字：候选栏最前面摆它要上屏的内容。
     *
     * 已经部分选字或攒了原文时不摆，那一段不该被短语吞掉。
     */
    private fun quickPhraseCandidates(input: String): List<String> {
        val matched = QuickPhraseTyping.match(phraseEntries(), input)
        val usable = if (composition.picked.isEmpty() && composition.literals.isEmpty()) {
            matched
        } else {
            emptyList()
        }
        quickPhraseText = usable.associate { it.display to it.text }
        return usable.map { it.display }
    }

    /** 候选栏上那一条带原文的写法换回引擎给的原来那条。 */
    private fun rawCandidate(word: String): String {
        val index = candidateViews.indexOf(word)
        return if (index >= 0) candidates.getOrElse(index) { word } else word
    }

    /** 攒着原文时候评选进的写法：候选本身也带上原文，看到的就是上屏的那一串。 */
    private fun candidateViewsOf(list: List<String>, input: String): List<String> =
        if (composition.literals.isEmpty()) list else list.map { splitByLiterals(it, input) }

    /** 原始编码上屏：九键优先用能覆盖整串输入的首条候选拼写，取不到时退回数字。 */
    private fun rawCompositionText(): String {
        val input = composing.toString()
        if (input.isEmpty()) return input
        // 强制片假名的大写罗马音按片假名上屏
        if (japanese) return JapaneseRomaji.kanaOf(input)
        if (!chinese) return input
        // 字形输入上屏屏上显示的字形，不是引擎收到的码；笔画走宿主 hasGlyph 探测（缺 ㇜ 降级 ㄥ，绝不写 U+2F04）
        if (strokeMode) return StrokeGlyphRenderer.safeHostText(input.filter { it != PreeditText.SEPARATOR[0] })
        if (shapeInput) return shapeDisplay(input.filter { it != PreeditText.SEPARATOR[0] })
        if (inputMode != InputMode.NINE) return input.replace(PreeditText.SEPARATOR, "")
        val total = input.count { it != PreeditText.SEPARATOR[0] }
        val spelling = candidates.asSequence()
            .map { nineSpellingOf(it).replace(PreeditText.SEPARATOR, "") }
            .firstOrNull { it.length >= total }
            ?: topSpelling.replace(PreeditText.SEPARATOR, "")
        if (spelling.length >= total) return spelling
        // 拼写覆盖不了整串时按音节表拆数字，末尾没打完的那几位直接丢掉，别把数字串写进输入框
        val digits = input.replace(PreeditText.SEPARATOR, "")
        var cut = digits.length
        while (cut > 0) {
            val spelled = NineKeySyllables.spellDigits(
                digits = digits.substring(0, cut),
                bigram = SyllableBigram,
            )
            if (spelled.isNotEmpty()) return spelled.replace(PreeditText.SEPARATOR, "")
            cut--
        }
        return digits
    }

    /** 候选面板要展示全部候选；候选栏平时只拿前面一段，这里补一次全量查询。 */
    private fun fullCandidatesForPanel(): List<String> {
        val input = composing.toString()
        if (input.isEmpty() || !chineseLike) return candidates
        if (strokeMode) {
            val filter = STROKE_PANEL_FILTERS.getOrElse(strokePanelFilterIndex) { StrokeCountFilter.ALL }
            val nativeAll = queryNativeStrokeCandidates(input, CANDIDATE_LIMIT, filter)
            if (nativeAll != null) {
                fullPanelLoadedInput = input
                return nativeAll
            }
        }
        // 英文与日语的候选由应用层出，问 rime 只会拿到中文（英文模式下会混进「我哈特」这种）
        if (!usesRime()) return candidates
        val engine = rimeEngine ?: return candidates
        val code = engineInput(input)
        // 已经读完引擎全部候选、或本次展开已经补过全量时直接复用；
        // 不能拿 raw.size 和 candidates.size 比较：生僻字表动辄两百多字，会让 candidates.size 远大于 rime 全部候选数，
        // 导致面板误判「已经拿全了」而永远丢掉引擎第 33 条之后的常规单字（例如 xiao 里的「咲」）。
        if (fullPanelLoadedInput == code || (code == barCandidateInput && !canLoadMoreCandidates())) {
            return candidates
        }
        syncRimeCorrectionConfig(code, engine)
        val engineRaw = toneRanked(engine.candidatesAll(code).withoutDeletedWords(), input)
        val rawAll = when {
            shapeInput && inputMode != InputMode.ZHUYIN ->
                ShapeLearned.promote(engineRaw, shapeLearnedTable(), code)
            cantonese -> cantoneseLearnedPromote(engineRaw, input)
            else -> engineRaw
        }
        val nativeMarks = engine.nativeCorrectedWords()
        val raw = pruneNoisyNativeCorrections(rawAll, code, nativeMarks)
        if (nativeMarks.isNotEmpty() && correctionSourcesInput == input) {
            correctionMarks = correctionMarks + nativeMarks
        }
        // 面板与候选栏一样并入纠错变体；字形输入的编码空间不是拼音，不并
        val basePenalty = if (shapeInput || cantonese) null else
            correctionBasePenalty.takeIf { correctionSourcesInput == input }
        val all = if (basePenalty == null) {
            raw
        } else {
            Correction.merge(raw, basePenalty, correctionResult.variants, limit = CANDIDATE_LIMIT)
        }
        // 与候选栏那条路径一致：已确认的读音优先，置顶词也接着它走
        val chain = nineFixedChain()
        val ranked = if (chain.isEmpty()) all else {
            CandidateOrder.partitionKeepingEmoji(all) { nineSpellingOf(it).startsWith(chain) }
        }
        val yueSyllables = if (cantonese) YueSyllables.syllableCountOf(input) else 0
        val priority = priorityWordsFor(input).filter { candidate ->
            chain.isEmpty() || candidate.pinyin.replace(" ", "")
                .startsWith(chain.replace(PreeditText.SEPARATOR, ""))
        }
        candidateEmojiByWord = CandidateOrder.splitEmoji(ranked).second
        val lengthBasis = candidateLengthBasis.ifEmpty { input }
        val lexicon = rimeEngine?.sentenceLexicon
        val systemWeightOf: ((String) -> Long)? = lexicon?.let { dict ->
            { word -> systemWeightForCandidate(dict, word) }
        }
        val incompletePrefix = !nineDigitMode() && !shapeInput && !cantonese && !completeCode(lengthBasis)
        val appSoftBoosts = appBoostWordsFor(input, ranked).filter { word ->
            chain.isEmpty() || nineSpellingOf(word).startsWith(chain)
        }
        val assembled = BarCandidates.assemble(
            ranked,
            lengthBasis,
            fullPinyinInput(),
            // 字形输入没有确定切分，长度交给引擎（与候选栏那条路径保持一致）
            nineDigitMode() || shapeInput,
            chineseLike,
            userWordSet,
            priority.filter { it.manual }.map { it.word },
            mixedContext(input, ranked),
            rareCharsFor(input),
            blockedWords,
            quickPhraseCandidates(input),
            syllables = yueSyllables,
            symbol = symbolCandidate,
            learnedCandidates = priority.filterNot { it.manual }.map {
                CandidateOrder.LearnedCandidate(it.word, it.count, it.recentAt, it.score)
            },
            doublePinyinScheme = activeDoublePinyinScheme(),
            allowDoublePinyinAbbrev = activeDoublePinyinAbbrevEnabled(),
            softPriorityWords = appSoftBoosts,
            systemWeightOf = systemWeightOf,
            incompletePrefix = incompletePrefix,
        )
        fullPanelLoadedInput = code
        val refined = refineSentenceCandidates(assembled, input, priority)
        val builtEvidences = buildCandidateEvidences(refined, input, priority)
        val (reranked, rerankedEvs) = rankCandidatesWithEvidence(refined, input, builtEvidences)
        val ordered = applyBackspaceDemote(reranked, pinnedSecond = symbolCandidate, mutate = false)
        candidateEvidences = if (ordered === reranked) rerankedEvs else buildCandidateEvidences(ordered, input, priority)
        return ordered
    }

    /**
     * 注音打了声调键时，声调对得上的候选排在前面，对不上的整段挪到后面。
     *
     * rime 的注音方案不存声调，声调只用来分隔音节，过滤在应用层按读音表比对。
     */
    private fun toneRanked(candidates: List<String>, input: String): List<String> =
        if (inputMode == InputMode.ZHUYIN) ZhuyinTones.rank(candidates, input) else candidates

    /** 全部候选面板顶部显示的编码：保留 Span 样式（笔画模式同步矢量渲染）。 */
    private fun displayInput(): CharSequence = preeditLabel(composing.toString())

    /** 按输入音节数限制候选长度：候选最多和输入一样长，短的保留。 */
    /**
     * 取候选，按需并入模糊音与智能纠错的变体。
     *
     * 模糊音在 26 键全拼与双拼下参与（双拼先解成全拼音节、换完再编回双拼码），
     * 九键送的是数字编码，不在这一路；纠错变体只对 26 键有意义，在原输入解不成合法音节、
     * 或候选为空时展开。变体要打好几次引擎，放到按键处理之后再探测，这一趟先只给主候选。
     */
    /** 把当前纠错开关、强弱与实测键位同步到内核（空串表示关闭内核纠错）。 */
    private fun syncRimeCorrectionConfig(code: String, engine: InputEngine?) {
        val rime = engine as? RimeEngine ?: return
        val enabled = inputMode != InputMode.NINE &&
            chineseLike && !japanese && !cantonese && !shapeInput &&
            ZgSettings.correctionEnabled(this) &&
            code != noCorrectionCode &&
            !code.contains(PreeditText.SEPARATOR) &&
            !glideSessionActive
        if (!enabled) {
            rime.setCorrectionConfig("", "", "")
            return
        }
        val neighbors = correctionNeighbors.ifEmpty { Correction.defaultNeighbors }
        val lead = ZgSettings.correctionStrength(this).id
        if (inputMode != InputMode.FULL) {
            if (!ZgSettings.correctionNeighborEnabled(this)) {
                rime.setCorrectionConfig("", "", "")
            } else {
                rime.setCorrectionConfig(
                    Correction.encodeNeighbors(neighbors, unreadableOnly = true),
                    "n",
                    lead,
                )
            }
            return
        }
        val flags = buildString {
            if (ZgSettings.correctionNeighborEnabled(this@ZheGuangImeService)) append('n')
            if (ZgSettings.correctionTranspositionEnabled(this@ZheGuangImeService)) append('t')
            if (ZgSettings.correctionExtraEnabled(this@ZheGuangImeService)) append('e')
            if (ZgSettings.correctionOmissionEnabled(this@ZheGuangImeService)) append('o')
        }
        if (flags.isEmpty()) {
            rime.setCorrectionConfig("", "", "")
        } else {
            rime.setCorrectionConfig(
                Correction.encodeNeighbors(neighbors, unreadableOnly = false),
                flags,
                lead,
            )
        }
    }

    private fun correctedCandidates(input: String): List<String> {
        candidateLengthBasis = ""
        correctionSources = emptyMap()
        correctionSourcesInput = ""
        correctionBasePenalty = null
        correctionMarks = emptySet()
        val code = engineInput(input)
        if (code.isEmpty()) {
            correctedCacheKey = ""
            return emptyList()
        }
        val engine = activeEngine() ?: return emptyList()
        // 换了编码就回到第一档候选，加读的档位只对当前这串输入有效
        if (code != barCandidateInput) {
            barCandidateInput = code
            barCandidateLimit = CANDIDATE_CHUNK
        }
        syncRimeCorrectionConfig(code, engine)
        var base = engine.candidates(code, barCandidateLimit)
        val dpScheme = activeDoublePinyinScheme()
        val dpAbbrev = activeDoublePinyinAbbrevEnabled()
        // 这一档裁完长度剩得太少时接着往后读，免得候选栏退回未裁剪的原表
        while (base.size >= barCandidateLimit && barCandidateLimit < CANDIDATE_LIMIT &&
            BarCandidates.shapedCount(
                base,
                input,
                fullPinyinInput(),
                nineDigitMode(),
                chinese,
                doublePinyinScheme = dpScheme,
                allowDoublePinyinAbbrev = dpAbbrev,
            ) < BarCandidates.FILL_TARGET
        ) {
            barCandidateLimit = minOf(barCandidateLimit * 2, CANDIDATE_LIMIT)
            base = engine.candidates(code, barCandidateLimit)
        }
        barCandidateRead = base.size
        val nativeMarks = (engine as? RimeEngine)?.nativeCorrectedWords().orEmpty()
        if (nativeMarks.isNotEmpty()) {
            base = pruneNoisyNativeCorrections(base, code, nativeMarks)
        }
        // 退格换回拼音的这串编码按拼音绝对正确处理：只给引擎原序，不并纠错变体
        if (code == noCorrectionCode) {
            correctedCacheKey = ""
            return base
        }
        // 用户手动分了词，纠错变体会破坏音节边界，不再展开
        if (code.contains(PreeditText.SEPARATOR)) {
            correctedCacheKey = ""
            return base
        }
        // 手指还在实时滑行中时只取第一名主候选（或最多并入 1 条滑行次选），不做耗时的错字探测，保证 120Hz 跟手
        if (glideSessionActive) {
            correctedCacheKey = ""
            val topAlt = if (glideVariantsInput == input && glideVariants.size > 1) {
                val v = glideVariants[1]
                if (v.input != code) {
                    val list = engine.probe(v.input).filterNot { MixedCandidates.isLatin(it) }
                    if (list.isNotEmpty()) listOf(v to list) else emptyList()
                } else {
                    emptyList()
                }
            } else {
                emptyList()
            }
            return if (topAlt.isEmpty()) base else Correction.merge(base, 0.0, topAlt, limit = CANDIDATE_LIMIT)
        }
        val glidePairs = if (glideVariantsInput == input && glideVariants.size > 1) {
            glideVariants.drop(1).mapNotNull { variant ->
                if (variant.input == code) return@mapNotNull null
                val list = engine.probe(variant.input).filterNot { MixedCandidates.isLatin(it) }
                if (list.isEmpty()) null else variant to list
            }
        } else {
            emptyList()
        }
        // 九键的「相邻键」不是字母键盘上的邻居，纠错只给 26 键用
        val typo = inputMode != InputMode.NINE && ZgSettings.correctionEnabled(this)
        if (!typo) {
            correctedCacheKey = ""
            if (glidePairs.isEmpty()) return base
            val merged = Correction.merge(base, 0.0, glidePairs, limit = CANDIDATE_LIMIT)
            val baseSet = base.toHashSet()
            correctionSources = buildMap {
                for ((variant, list) in glidePairs) {
                    for (word in list) if (word !in baseSet && word !in this) put(word, variant.input)
                }
            }
            correctionSourcesInput = input
            correctionBasePenalty = 0.0
            return merged
        }
        val valid = validInput(code)
        // 全拼看首选读音能不能覆盖整串；双拼解得出音节就算读得通，末音节只打一半是正常打字态
        val baseReading = baseReadingSpelling(base, engine)
        val covered = if (fullPinyinInput()) {
            CorrectionCoverage.reads(baseReading, code)
        } else {
            DoublePinyin.reads(code, pinyinEngineScheme())
        }
        val weak = base.isEmpty() || (!valid && !covered)
        // 打的是英文单词（base 里有拉丁候选，或命中自学习英文词）：这条输入不纠错
        val latinBase = !valid && (
            base.any { MixedCandidates.isLatin(it) } ||
                (ZgSettings.mixedInputEnabled(this) && learnedEnglishForMixed(input).isNotEmpty())
            )
        // 使用 Correction.shouldRunFallbackProbe 替代 nativeMarks.isEmpty() 遮蔽判断，
        // 同时支持全拼与双拼的兜底错字探测（避免 Rime 单字碎片或误标遮蔽外层纠错）。
        val baseTopWord = base.firstOrNull { !MixedCandidates.isLatin(it) && !CandidateOrder.isEmoji(it) }.orEmpty()
        val baseTopWeight = if (baseTopWord.isNotEmpty()) {
            (engine as? RimeEngine)?.sentenceLexicon?.weightOf(libraryWord(baseTopWord)) ?: 0L
        } else {
            0L
        }
        val shouldFallback = !latinBase && Correction.shouldRunFallbackProbe(
            baseTopWord = baseTopWord,
            baseValid = valid || covered,
            baseTopWeight = baseTopWeight,
            inputLength = code.length,
        )
        val fallbackKinds = if (shouldFallback && ((fullPinyinInput() && code.length >= 3) || (!fullPinyinInput() && code.length >= 2))) {
            correctionKinds(weak || shouldFallback, code)
        } else {
            emptySet()
        }
        if (fallbackKinds.isEmpty()) {
            cancelCorrectionProbe()
            correctedCacheKey = ""
            correctionResult = CorrectionResult()
            correctionSourcesInput = input
            correctionMarks = nativeMarks
            if (glidePairs.isEmpty()) return base
            val merged = Correction.merge(base, 0.0, glidePairs, limit = CANDIDATE_LIMIT)
            val baseSet = base.toHashSet()
            correctionSources = buildMap {
                for ((variant, list) in glidePairs) {
                    for (word in list) if (word !in baseSet && word !in this) put(word, variant.input)
                }
            }
            correctionBasePenalty = 0.0
            return merged
        }
        val strength = ZgSettings.correctionStrength(this)
        val trustBase = latinBase || covered || valid || baseIsWord(base) || strength == CorrectionStrength.NEVER
        val key = "$code|${inputMode.name}|" +
            fallbackKinds.joinToString(",") + "|${usesRime()}|$trustBase|${strength.id}"
        // 仅在输入停顿后补查通用漏键与跨音节对调，避免打字途中抢候选与抢引擎锁
        if (key != correctedCacheKey) {
            probeCorrections(key, code, engine, fallbackKinds, weak, wordsOnly = trustBase && weak)
        }
        val fallbackVariants = if (key == correctedCacheKey) correctionResult.variants else emptyList()
        val variants = if (glidePairs.isEmpty()) {
            fallbackVariants
        } else {
            glidePairs + fallbackVariants
        }
        // 原读音不可信时按纠错后的读音算候选长度，否则 3 字候选会把救回来的词挤到后面
        val reading = if (key == correctedCacheKey) correctionResult.reading else ""
        candidateLengthBasis = if (!trustBase && reading.isNotEmpty()) reading else ""
        val basePenalty = if (trustBase) 0.0 else WEAK_BASE_PENALTY
        val merged = if (variants.isEmpty()) base else Correction.merge(base, basePenalty, variants, limit = CANDIDATE_LIMIT)
        // 原输入读不通时原候选的拼写也不可信，变体里出现的词一律按变体算吃掉的键
        val baseSet = if (basePenalty > 0.0) emptySet() else base.toHashSet()
        correctionSources = buildMap {
            for ((variant, list) in variants) {
                for (word in list) if (word !in baseSet && word !in this) put(word, variant.input)
            }
        }
        correctionSourcesInput = input
        correctionBasePenalty = basePenalty
        correctionMarks = nativeMarks + correctedWords(code, base, variants)
        ZgTrace.on("correct") { "input=$code base=${base.size} nativeMarks=${nativeMarks.size} 变体=${variants.size} 合并=${merged.size}" }
        return merged
    }

    /**
     * 停顿后补查用的纠错种类：
     * - 全拼：补查通用漏键、跨音节对调，弱单字兜底时也补查邻键与多键；
     * - 双拼：支持邻键、对调、多键与漏键变体（交给 [Correction.doublePinyinTypoVariants]）。
     */
    private fun correctionKinds(weak: Boolean, code: String): Set<TypoKind> = buildSet {
        if (!weak || inputMode == InputMode.NINE) return@buildSet
        if (inputMode == InputMode.FULL) {
            if (ZgSettings.correctionTranspositionEnabled(this@ZheGuangImeService)) add(TypoKind.TRANSPOSITION)
            if (ZgSettings.correctionOmissionEnabled(this@ZheGuangImeService)) add(TypoKind.OMISSION)
            if (ZgSettings.correctionNeighborEnabled(this@ZheGuangImeService)) add(TypoKind.NEIGHBOR)
            if (ZgSettings.correctionExtraEnabled(this@ZheGuangImeService)) add(TypoKind.EXTRA)
        } else {
            if (ZgSettings.correctionNeighborEnabled(this@ZheGuangImeService)) add(TypoKind.NEIGHBOR)
            if (ZgSettings.correctionTranspositionEnabled(this@ZheGuangImeService)) add(TypoKind.TRANSPOSITION)
            if (ZgSettings.correctionExtraEnabled(this@ZheGuangImeService)) add(TypoKind.EXTRA)
            if (ZgSettings.correctionOmissionEnabled(this@ZheGuangImeService)) add(TypoKind.OMISSION)
        }
    }

    /** 这一轮输入只够一个音节：双拼两键就是一个音节，全拼按切分与长度。 */
    private fun singleSyllableInput(code: String): Boolean =
        if (fullPinyinInput()) {
            Correction.singleSyllable(code)
        } else {
            code.length <= 2 || (DoublePinyin.syllableCount(code, pinyinEngineScheme())?.let { it <= 1 } ?: false)
        }

    /** 候选栏滑到已绑定候选的末尾，把档位翻一倍再读一次。 */
    private fun loadMoreCandidates() {
        if (!canLoadMoreCandidates()) return
        barCandidateLimit = minOf(barCandidateLimit * 2, CANDIDATE_LIMIT)
        keepCandidateScroll = true
        updateCandidates()
    }

    /** 切布局、切语言或清组字时立即作废后台纠错探测，避免旧探测继续抢引擎锁。 */
    private fun cancelCorrectionProbe() {
        correctionGeneration++
        correctionProbeJob?.cancel()
        correctionProbeJob = null
        correctionProbeKey = ""
    }

    /**
     * 停顿后异步补查通用漏键与跨音节顺序对调，等待 [PAUSE_PROBE_DELAY_MS] 后执行，查完淡入刷新一次候选。
     */
    private fun probeCorrections(
        key: String,
        code: String,
        engine: InputEngine,
        kinds: Set<TypoKind>,
        weak: Boolean,
        wordsOnly: Boolean,
    ) {
        if (correctionProbeKey == key && correctionProbeJob?.isActive == true) return
        correctionProbeJob?.cancel()
        val generation = ++correctionGeneration
        correctionProbeKey = key
        correctedCacheKey = ""
        correctionResult = CorrectionResult()
        if (kinds.isEmpty()) {
            correctedCacheKey = key
            return
        }
        val isDoublePinyin = !fullPinyinInput()
        val dpScheme = pinyinEngineScheme()
        correctionProbeJob = statsScope.launch {
            delay(PAUSE_PROBE_DELAY_MS)
            if (generation != correctionGeneration) return@launch
            val typo = if (isDoublePinyin) {
                Correction.doublePinyinTypoVariants(
                    input = code,
                    scheme = dpScheme,
                    kinds = kinds,
                    limit = if (weak) PROBE_TYPO_WEAK_LIMIT else PROBE_TYPO_LIMIT,
                    perKind = if (weak) PROBE_TYPO_PER_KIND_WEAK else PROBE_TYPO_PER_KIND,
                    neighbors = correctionNeighbors.ifEmpty { Correction.defaultNeighborsFor(dpScheme) },
                    weightOf = { (engine as? RimeEngine)?.codeWeight(it) ?: 0 },
                )
            } else {
                Correction.typoVariants(
                    code,
                    kinds,
                    limit = if (weak) PROBE_TYPO_WEAK_LIMIT else PROBE_TYPO_LIMIT,
                    perKind = if (weak) PROBE_TYPO_PER_KIND_WEAK else PROBE_TYPO_PER_KIND,
                    neighbors = correctionNeighbors.ifEmpty { Correction.defaultNeighbors },
                    isValid = { validInput(it) },
                    syllableCount = { syllableCountOf(it) },
                    weightOf = { (engine as? RimeEngine)?.codeWeight(it) ?: 0 },
                )
            }
            if (typo.isEmpty()) {
                scope.launch {
                    if (generation != correctionGeneration) return@launch
                    correctedCacheKey = key
                }
                return@launch
            }
            val probe = CorrectionProbe(
                fuzzy = emptyList(),
                typo = typo,
                spread = TYPO_PENALTY_SPREAD,
                isStrongHit = { list ->
                    val top = list.firstOrNull()
                    top != null && top.length >= 2 && isKnownWord(top)
                },
            )
            val ask: (String) -> List<String> = { variant ->
                val list = engine.probe(variant).filterNot { MixedCandidates.isLatin(it) }
                if (wordsOnly && list.isNotEmpty() && !isKnownWord(list.first())) {
                    emptyList()
                } else {
                    list
                }
            }
            while (generation == correctionGeneration && probe.step(ask)) {}
            scope.launch {
                if (generation != correctionGeneration) return@launch
                correctionResult = probe.snapshot()
                correctedCacheKey = key
                if (code == engineInput(composing.toString())) {
                    fadeCandidates = true
                    updateCandidates()
                }
            }
        }
    }

    /** 当前模式下输入能否解成该方案的合法编码。 */
    private fun validInput(input: String): Boolean {
        // 双拼输入的是双拼编码，用同方案的解码器判合法性
        if (!fullPinyinInput()) {
            return DoublePinyin.decode(input, pinyinEngineScheme(), limit = 1).any { !it.partial }
        }
        // 严格版：n、m 这些单字母音节也算合法的话，womn 这种乱码会被当成读得通
        return Correction.strictSplits(input)
    }

    /** 首选候选消耗的拼音（空格分隔）；静态表候选没有注释时顺延取第一条带拼写的中文候选。 */
    private fun baseReadingSpelling(base: List<String>, engine: InputEngine): String {
        val rime = engine as? RimeEngine ?: return ""
        for (word in CandidateOrder.splitEmoji(base).first) {
            if (MixedCandidates.isLatin(word)) continue
            val spelling = rime.spellingOf(word)
            if (spelling.isNotEmpty()) return spelling
        }
        return ""
    }

    /** 全拼下原输入的第一条候选是不是现成的词；判断不了时按不是算。 */
    private fun baseIsWord(base: List<String>): Boolean {
        if (inputMode != InputMode.FULL) return false
        val top = CandidateOrder.splitEmoji(base).first.firstOrNull() ?: return false
        return isKnownWord(top)
    }

    /**
     * 全拼输入已能严格切成合法多音节、且首位候选本身就是词典现成整词时，
     * 剔除内核纠错混入的异音拼句碎片，并最多保留 1 条高置信词典整词纠错排在同音整词之后，
     * 防止正常输入被多条不同读音的邻键变体干扰。
     */
    private fun pruneNoisyNativeCorrections(
        list: List<String>,
        code: String,
        nativeMarks: Set<String>,
    ): List<String> {
        if (nativeMarks.isEmpty() || list.size <= 1 || inputMode != InputMode.FULL || !fullPinyinInput()) {
            return list
        }
        if (!validInput(code)) return list
        val expected = CandidateLength.fullPinyin(code)
        if (expected < 2) return list
        val firstWord = CandidateOrder.splitEmoji(list).first.firstOrNull() ?: return list
        if (firstWord in nativeMarks) return list
        val firstLen = firstWord.codePointCount(0, firstWord.length)
        if (firstLen != expected) return list
        val firstKnown = isKnownWord(firstWord) || isKnownWord(HanVariant.toSimplified(firstWord))
        val cleanSentence = !firstKnown && expected >= 4
        if (!firstKnown && !cleanSentence) return list

        val backupLimit = if (cleanSentence) 4 else 1
        val cleanLettersLen = code.count { it in 'a'..'z' || it in 'A'..'Z' }
        val backupCorrs = ArrayList<String>(backupLimit * 2)
        var backupCount = 0
        var lastWasBackup = false
        var lastWasDropped = false
        var stillInExactHead = true
        val exactSameLen = ArrayList<String>(list.size)
        val rest = ArrayList<String>(list.size)
        for (item in list) {
            if (CandidateOrder.isEmoji(item)) {
                when {
                    lastWasBackup -> backupCorrs.add(item)
                    lastWasDropped -> Unit
                    stillInExactHead -> exactSameLen.add(item)
                    else -> rest.add(item)
                }
                continue
            }
            if (item in nativeMarks) {
                if (backupCount < backupLimit) {
                    val allowBackup = if (cleanSentence) {
                        val consumed = rimeEngine?.lastCandidateRecordOf(item)?.correctedConsumedKeys ?: -1
                        if (consumed >= 0) {
                            consumed == cleanLettersLen
                        } else {
                            item.codePointCount(0, item.length) == expected
                        }
                    } else {
                        val simp = HanVariant.toSimplified(item)
                        item.codePointCount(0, item.length) == expected &&
                            (isKnownWord(item) || isKnownWord(simp))
                    }
                    if (allowBackup) {
                        backupCorrs.add(item)
                        backupCount++
                        lastWasBackup = true
                        lastWasDropped = false
                        continue
                    }
                }
                lastWasBackup = false
                lastWasDropped = true
                continue
            }
            lastWasBackup = false
            lastWasDropped = false
            if (stillInExactHead && item.codePointCount(0, item.length) == expected) {
                exactSameLen.add(item)
            } else {
                stillInExactHead = false
                rest.add(item)
            }
        }
        return buildList(exactSameLen.size + backupCorrs.size + rest.size) {
            addAll(exactSameLen)
            addAll(backupCorrs)
            addAll(rest)
        }
    }

    /** 词库词、单字或用户词；词表还没读好时按不是算。 */
    private fun isKnownWord(word: String): Boolean =
        word in userWordSet || rimeEngine?.isDictionaryWord(word) == true

    /** 编码的音节数，纠错变体按它排先后；切不开时按键数算。 */
    private fun syllableCountOf(code: String): Int {
        if (!fullPinyinInput()) {
            return DoublePinyin.decode(code, pinyinEngineScheme(), limit = 1).firstOrNull()?.syllables?.size
                ?: code.length
        }
        return Correction.splitSyllables(code)?.size ?: code.length
    }

    /** 当前输入方式对应的双拼方案，全拼/九键按小鹤占位。 */
    private fun pinyinEngineScheme(): DoublePinyinScheme = when (inputMode) {
        InputMode.XIAOHE -> DoublePinyinScheme.XIAOHE
        InputMode.ZIRANMA -> DoublePinyinScheme.ZIRANMA
        InputMode.MICROSOFT -> DoublePinyinScheme.MICROSOFT
        else -> DoublePinyinScheme.XIAOHE
    }

    private fun currentPosture(): DevicePosture = snapshot?.posture ?: DevicePosture.COMPACT

    /**
     * 打开整页视图。
     *
     * [fromBottom] 为 true 时底边贴着键盘、内容从键盘底边往上浮出（符页的入口在键盘底部），
     * 否则从工具条那行往下展开（全部候选面板）。
     */
    private fun showPageView(view: View, fromBottom: Boolean = false) {
        val metrics = keyboardView.currentMetrics() ?: return
        dismissLanguagePicker(animated = false)
        val floating = isFloatingMode()
        // 冻结当前高度：面板展开时键盘/候选栏会隐藏，不锁住输入法会被撑高
        if (pageLockHeight <= 0) {
            pageLockHeight = root.height.takeIf { it > 0 }
                ?: (metrics.totalHeight.toInt() + navBarHeight).coerceAtLeast(1)
            // 悬浮键盘的窗口本来就撑满整屏，不需要再锁高度
            if (!floating) root.minimumHeight = pageLockHeight
        }
        pageOverlayOpen = true
        markOverlayOpened()
        pageRevealFromBottom = fromBottom
        pageHost.removeAllViews()
        pageHost.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        (pageHost.layoutParams as? FrameLayout.LayoutParams)?.apply {
            topMargin = panelTopMargin
            pageHost.layoutParams = this
        }
        // 底边就是键盘本体的下边框（键盘调节框那条），下面「键盘上下位置」留出的留白不算键盘
        val target = overlayHeight.takeIf { it > 0 }
            ?: metrics.totalHeight.toInt().coerceAtLeast(1)
        if (fromBottom) revealFromBottom(pageHost, target) else revealFromTop(pageHost, target)
        keyboardView.visibility = View.GONE
        candidateBar.visibility = View.GONE
        // 符页等整页视图底色透明，需要把单手侧栏也一并收起，否则按钮会透出来
        if (::oneHandedBar.isInitialized) oneHandedBar.visibility = View.GONE
        // 整页视图盖住键区，手写画板一起收起，别让笔迹接走页面上的触摸
        if (::handwritingPad.isInitialized) handwritingPad.visibility = View.GONE
        // 自动填充气泡是远端 surface，会浮在整页视图上面，先摘掉
        candidateBar.hideInline()
        refreshReadingPanel()
    }

    /** 从顶端把视图展开到目标高度：高度一次到位，内容平移后被裁剪。 */
    private fun revealFromTop(host: View, target: Int) = revealFromEdge(host, target, fromBottom = false)

    /** 从键盘底边往上展开：底边不动，内容从下方浮上来。 */
    private fun revealFromBottom(host: View, target: Int) = revealFromEdge(host, target, fromBottom = true)

    private fun revealFromEdge(host: View, target: Int, fromBottom: Boolean) {
        val params = (host.layoutParams as? FrameLayout.LayoutParams) ?: return
        params.height = target
        host.layoutParams = params
        host.visibility = View.VISIBLE
        host.alpha = 0f
        (host as? ViewGroup)?.clipChildren = true
        pageHeightAnimator?.cancel()
        val offset = if (fromBottom) -target else target
        applyRevealOffset(host, 0f, offset)
        pageHeightAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener { applyRevealOffset(host, it.animatedValue as Float, offset) }
            start()
        }
        host.animate().alpha(1f).setDuration(160L).start()
    }

    /** 收起时按打开方向缩回去，同样只动平移。 */
    private fun collapsePage(host: View, fromBottom: Boolean, onDone: () -> Unit) {
        val params = (host.layoutParams as? FrameLayout.LayoutParams) ?: return
        val target = host.height.takeIf { it > 0 } ?: params.height.takeIf { it > 0 } ?: 0
        val offset = if (fromBottom) -target else target
        pageHeightAnimator?.cancel()
        pageHeightAnimator = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 150L
            interpolator = DecelerateInterpolator()
            addUpdateListener { applyRevealOffset(host, it.animatedValue as Float, offset) }
            start()
        }
        host.animate().alpha(0f).setDuration(130L).withEndAction {
            host.visibility = View.GONE
            host.alpha = 1f
            applyRevealOffset(host, 1f, offset)
            params.height = 0
            host.layoutParams = params
            onDone()
        }.start()
    }

    /** 按展开进度整体平移子视图，超出容器（被 clipChildren 裁掉）的部分不画。 */
    private fun applyRevealOffset(host: View, fraction: Float, target: Int) {
        val group = host as? ViewGroup ?: return
        val offset = -(1f - fraction.coerceIn(0f, 1f)) * target
        for (index in 0 until group.childCount) group.getChildAt(index).translationY = offset
    }

    private fun hidePage() {
        pageOverlayOpen = false
        page = Page.LETTERS
        // 单字模式与笔画面板的笔画数筛选只在这一次展开里有效，收起后下一次照常列全部候选
        singleCharMode = false
        val resetStrokeFilter = strokePanelFilterIndex != 0
        strokePanelFilterIndex = 0
        collapsePage(pageHost, pageRevealFromBottom) { pageHost.removeAllViews() }
        pageRevealFromBottom = false
        root.minimumHeight = 0
        pageLockHeight = 0
        keyboardView.visibility = View.VISIBLE
        candidateBar.visibility = View.VISIBLE
        rebuildLayout()
        refreshReadingPanel()
        if (resetStrokeFilter && strokeMode && composing.isNotEmpty()) {
            updateCandidates()
        }
    }

    /** 展开全部候选；已经展开时只换数据，不重建视图与重播展开动画。 */
    /**
     * 手写候选整页摊开：候选栏右端的下拉箭头打开它，点一个候选直接上屏。
     *
     * 手写没有编码与单字模式，操作条只留收起与退格。
     */
    private fun showHandwritingPanel() {
        if (handwritingCandidates.isEmpty()) return
        val view = CandidatePanelView(
            this,
            adaptedSkin(),
            handwritingCandidates,
            "",
            isFloatingMode(),
            emptySet(),
            emptyList(),
            singleCharMode = false,
            singleCharAvailable = false,
        ) { action ->
            feedback.pick(pageHost)
            when (action) {
                CandidateAction.BACKSPACE -> {
                    hidePage()
                    handleBackspace()
                }

                CandidateAction.RETRY -> {
                    hidePage()
                    dismissHandwritingCandidates()
                }

                else -> hidePage()
            }
        }.apply {
            onCandidate = { word ->
                feedback.pick(this)
                pickCandidate(word)
                hidePage()
            }
        }
        showPageView(view)
    }

    private fun showCandidatePanel(rebuild: Boolean = false) {
        // 候选栏平时只取前面一段，展开全部候选时补一次全量
        candidates = fullCandidatesForPanel()
        val keepEmptyFilteredStrokePanel = strokeMode && strokePanelFilterIndex > 0 && composing.isNotEmpty()
        if (candidates.isEmpty() && !keepEmptyFilteredStrokePanel) {
            if (page == Page.CANDIDATES) hidePage()
            return
        }
        val singles = if (singleCharMode) singleCharsForPanel() else emptyList()
        // 面板里与候选栏一样带上攒下的原文
        candidateViews = candidateViewsOf(candidates, composing.toString())
        val shown = pageHost.getChildAt(0) as? CandidatePanelView
        val marks = correctionMarksFor(composing.toString())
            .mapTo(HashSet()) { splitByLiterals(it, composing.toString()) }
        val filterTabs = if (strokeMode) STROKE_PANEL_FILTER_LABELS else emptyList()
        val selectedFilter = if (strokeMode) strokePanelFilterIndex else 0
        if (!rebuild && page == Page.CANDIDATES && shown != null) {
            shown.update(
                candidateViews,
                singles,
                displayInput(),
                marks,
                singleCharMode,
                newFilterTabs = filterTabs,
                newSelectedFilter = selectedFilter,
            )
            return
        }
        page = Page.CANDIDATES
        preeditView.visibility = View.GONE
        if (::guessBubbleView.isInitialized) guessBubbleView.hideGuess()
        val view = CandidatePanelView(
            context = this,
            skin = adaptedSkin(),
            candidates = candidateViews,
            input = displayInput(),
            bottomRounded = isFloatingMode(),
            correctionMarks = marks,
            singleChars = singles,
            singleCharMode = singleCharMode,
            singleCharAvailable = chinese && !japanese && !shapeInput,
            compactGrid = strokeMode,
            filterTabs = filterTabs,
            selectedFilterIndex = selectedFilter,
            onFilterSelected = { index ->
                if (strokeMode && index in STROKE_PANEL_FILTERS.indices && index != strokePanelFilterIndex) {
                    strokePanelFilterIndex = index
                    showCandidatePanel()
                }
            },
        ) { action ->
            feedback.pick(pageHost)
            when (action) {
                CandidateAction.BACK -> hidePage()

                CandidateAction.BACKSPACE -> {
                    handleBackspace()
                    showCandidatePanel()
                }

                CandidateAction.RETRY -> {
                    composition.clearAll()
                    strokePanelFilterIndex = 0
                    candidates = emptyList()
                    correctedCacheKey = ""
                    updateCandidates()
                    hidePage()
                }

                CandidateAction.TOGGLE_SINGLE_CHAR -> {
                    singleCharMode = !singleCharMode
                    showCandidatePanel()
                }

                CandidateAction.TOGGLE_INPUT -> Unit
            }
        }.apply {
            onCandidate = { word ->
                feedback.pick(this)
                // 单字模式里挑中的字当场上屏，剩下的编码接着挑下一个字
                if (singleCharMode) commitSingleChar(word) else commitWord(rawCandidate(word))
                if (composing.isEmpty()) hidePage() else showCandidatePanel()
            }
        }
        showPageView(view)
    }

    private fun isBlockedCandidate(word: String): Boolean =
        blockedWords.isNotEmpty() && (word in blockedWords || libraryWord(word) in blockedWords)

    /**
     * 单字模式列的单字：只取组字里第一个音节的候选，词与短句都不列。
     *
     * 走独立探测会话，主会话的组字与候选因此不受影响；学过的单字严格按输入次数前置排列；
     * 生僻字开关打开时把这个音节的生僻字接在后面，逐字挑生僻字正是这个模式要干的事。
     */
    private fun singleCharsForPanel(): List<String> {
        // 字形输入的码不是音节，挑不出「第一个音节的单字」
        if (!chineseLike || japanese || shapeInput || composing.isEmpty()) return emptyList()
        val source = composing.toString()
        // 粤拼按自己的音节表取第一个音节，拼音那套切分对不上
        if (cantonese) {
            val code = yueFirstSyllable(source) ?: return emptyList()
            val chars = rimeEngine?.probeAll(code).orEmpty()
                .filter(::isSingleHanChar)
                .withoutDeletedWords()
                .filterNot(::isBlockedCandidate)
            loadCantoneseLearned()
            val learned = cantoneseLearned[code].orEmpty()
                .filter {
                    isSingleHanChar(it.word) &&
                        (deletedUserWords.isEmpty() || libraryWord(it.word) !in deletedUserWords) &&
                        !isBlockedCandidate(it.word)
                }
                .sortedByDescending { it.count }
                .map { it.word }
            val result = LinkedHashSet<String>(learned.size + chars.size)
            result.addAll(learned)
            result.addAll(chars)
            ZgTrace.on("candidates") { "单字模式(粤拼) code='$code' promoted=${learned.size} n=${result.size}" }
            return result.toList()
        }
        val code = firstSyllableQuery(source)?.first ?: return emptyList()
        val probed = rimeEngine?.probeAllWithSpellings(code).orEmpty()
        val chars = ArrayList<String>(probed.size)
        val probedSyllables = LinkedHashSet<String>()
        for ((word, rawSpelling) in probed) {
            if (!isSingleHanChar(word)) continue
            if (deletedUserWords.isNotEmpty() && libraryWord(word) in deletedUserWords) continue
            if (isBlockedCandidate(word)) continue
            chars.add(word)
            val syl = normalizeSpelling(rawSpelling)
                .split(PreeditText.SEPARATOR)
                .singleOrNull { it.isNotEmpty() }
            if (syl != null) probedSyllables.add(syl)
        }
        val charsSet = chars.toHashSet()
        val promoted = learnedSingleCharsForPanel(code, probedSyllables)
        val result = LinkedHashSet<String>(promoted.size + chars.size)
        for (entry in promoted) {
            val shown = displayWord(entry.word)
            if (!isSingleHanChar(shown)) continue
            if (deletedUserWords.isNotEmpty() && libraryWord(shown) in deletedUserWords) continue
            if (isBlockedCandidate(shown)) continue
            if (shown !in charsSet && !canRenderRareChar(shown)) continue
            result.add(shown)
        }
        result.addAll(chars)
        val syllable = firstSyllableLetters(source)
        // 生僻字表按普通话音节建；面板已按滚动分批渲染，这里不再截断条数
        if (syllable.isNotEmpty() && ZgSettings.rareCharsEnabled(this)) {
            RareChars.charsOf(syllable).asSequence()
                .filter(::canRenderRareChar)
                .map(::displayWord)
                .filter(::canRenderRareChar)
                .filterNot { deletedUserWords.isNotEmpty() && libraryWord(it) in deletedUserWords }
                .filterNot(::isBlockedCandidate)
                .forEach { result.add(it) }
        }
        ZgTrace.on("candidates") { "单字模式 code='$code' 音节='$syllable' promoted=${promoted.size} n=${result.size}" }
        return result.toList()
    }

    /** 查询单字模式下匹配当前首音节的已学单字，严格按输入次数降序排列。 */
    private fun learnedSingleCharsForPanel(
        code: String,
        probedSyllables: Set<String>,
    ): List<UserWordEntry> {
        refreshUserPriorityIndex()
        val scheme = pinyinEngineScheme()
        val indexReady = indexMode == inputMode && indexScheme == scheme
        val matched = ArrayList<UserWordEntry>()
        val exactWords = HashSet<String>()
        if (nineDigitMode()) {
            val fixed = nineFixed().firstOrNull()
            if (fixed != null) {
                val digits = UserWordCode.nineDigits(fixed.letters)
                val exactSyllable = Syllables.canonicalFullPinyinSyllable(fixed.letters)
                val activeFuzzy = FuzzyPinyinRules.normalize(fuzzyReadingIds)
                val allowedSyllables = HashSet<String>().apply {
                    add(exactSyllable)
                    if (activeFuzzy.isNotEmpty()) {
                        addAll(FuzzyReadings.alternatives(exactSyllable, activeFuzzy))
                    }
                }
                val bucket = if (indexReady) {
                    userPriorityIndex.lookup(digits)
                } else {
                    sessionLearnedMap.values.filter { UserWordCode.nineDigits(it.pinyin) == digits }
                }
                for (entry in bucket) {
                    if (!isSingleHanChar(entry.word)) continue
                    val syl = Syllables.canonicalFullPinyinSyllable(entry.pinyin)
                    if (syl !in allowedSyllables) continue
                    matched.add(entry)
                    if (syl == exactSyllable) exactWords.add(entry.word)
                }
            } else {
                val bucket = if (indexReady) {
                    userPriorityIndex.lookup(code)
                } else {
                    sessionLearnedMap.values.filter { UserWordCode.nineDigits(it.pinyin) == code }
                }
                for (entry in bucket) {
                    if (!isSingleHanChar(entry.word)) continue
                    matched.add(entry)
                    exactWords.add(entry.word)
                }
            }
        } else {
            val full = fullPinyinInput()
            val primaryCodes = UserWordCode.fuzzyPriorityCodes(
                code = code,
                fullPinyin = full,
                scheme = scheme,
                fuzzyIds = fuzzyReadingIds,
            )
            val lookupCodes = LinkedHashSet(primaryCodes)
            val exactCodes = HashSet<String>()
            primaryCodes.firstOrNull()?.let(exactCodes::add)
            val incomplete = if (full) {
                val canonical = Syllables.canonicalFullPinyin(code.lowercase(Locale.ROOT))
                canonical !in Syllables.ALL && !RareChars.isExtraSyllable(canonical)
            } else {
                code.length < DOUBLE_PINYIN_SYLLABLE_KEYS
            }
            if (incomplete) {
                for (syl in probedSyllables) {
                    val enc = if (full) UserWordCode.full(syl) else UserWordCode.double(syl, scheme)
                    if (enc.isNotEmpty()) {
                        lookupCodes.add(enc)
                        exactCodes.add(enc)
                    }
                }
            }
            if (indexReady) {
                for (lookupCode in lookupCodes) {
                    val isExact = lookupCode in exactCodes
                    for (entry in userPriorityIndex.lookup(lookupCode)) {
                        if (!isSingleHanChar(entry.word)) continue
                        matched.add(entry)
                        if (isExact) exactWords.add(entry.word)
                    }
                }
            } else {
                for (entry in sessionLearnedMap.values) {
                    if (!isSingleHanChar(entry.word)) continue
                    val entryCodes = priorityCodesOf(entry, inputMode, scheme)
                    if (entryCodes.none { it in lookupCodes }) continue
                    matched.add(entry)
                    if (entryCodes.any { it in exactCodes }) exactWords.add(entry.word)
                }
            }
        }
        if (matched.isEmpty()) return emptyList()
        val deduped = if (matched.size <= 1) {
            matched
        } else {
            val bestByWord = LinkedHashMap<String, UserWordEntry>(matched.size)
            for (entry in matched) {
                val previous = bestByWord[entry.word]
                if (previous == null || entry.count > previous.count) {
                    bestByWord[entry.word] = entry
                }
            }
            bestByWord.values.toList()
        }
        return UserPriorityOrder.orderSingleChars(deduped, recentlyLearnedAt, exactWords)
    }

    /** 粤拼第一个音节的查询码（不带声调）与它在输入里占的键数。 */
    private fun yueFirstSyllableQuery(input: String): Pair<String, Int>? {
        val head = input.substringBefore(PreeditText.SEPARATOR)
        val lower = head.lowercase(Locale.ROOT)
        val letters = StringBuilder()
        // 每个音节字母在 head 里结束的位置（1 起算）
        val ends = ArrayList<Int>(lower.length)
        lower.forEachIndexed { index, char ->
            if (char !in 'a'..'z') return@forEachIndexed
            // 声调键不进音节表
            if (char in "vxq") return@forEachIndexed
            letters.append(char)
            ends.add(index + 1)
        }
        for (length in letters.length downTo 1) {
            val candidate = letters.substring(0, length)
            if (candidate in YueSyllables.set) {
                // 紧跟着的声调键也算这个音节占的键
                var keys = ends[length - 1]
                while (keys < lower.length && lower[keys] in "vxq") keys++
                return candidate to keys
            }
        }
        return null
    }

    /** 粤拼组字里第一个音节能切出来的最长前缀；切不出来返回 null。 */
    private fun yueFirstSyllable(input: String): String? {
        val head = input.substringBefore(PreeditText.SEPARATOR)
        // 声调键与数字都不进音节表
        val letters = head.lowercase(Locale.ROOT).filter { it in 'a'..'z' && it !in "vxq" }
        for (length in letters.length downTo 1) {
            val candidate = letters.take(length)
            if (candidate in YueSyllables.set) return candidate
        }
        return null
    }

    /**
     * 单字模式查的编码与它占用的键数。
     *
     * 九键确认过的音节按字母发，其余方案发实际打出来的前几个键，返回 null 表示第一个音节还没打完。
     */
    private fun firstSyllableQuery(input: String): Pair<String, Int>? {
        val separator = PreeditText.SEPARATOR[0]
        val fixed = if (nineDigitMode()) nineFixed().firstOrNull() else null
        if (fixed != null) return fixed.letters to fixed.digits
        val keys = firstSyllableKeys(input)
        val total = input.count { it != separator }
        if (keys <= 0 || keys > total) return null
        val typed = input.filter { it != separator }.take(keys)
        return typed to keys
    }

    /** 组字里第一个音节占几个键。 */
    private fun firstSyllableKeys(input: String): Int {
        val separator = PreeditText.SEPARATOR[0]
        return when {
            // 九键按音节表把数字拆成第一个音节
            nineDigitMode() -> NineKeySyllables.code(firstSyllableLetters(input)).length
            fullPinyinInput() -> {
                val head = input.substringBefore(separator).lowercase(Locale.ROOT)
                if (RareChars.isExtraSyllable(head)) {
                    head.length
                } else {
                    SyllablePick.syllables(input, doublePinyin = false, separator)
                        .firstOrNull()?.length ?: 0
                }
            }

            // 双拼每两键一个音节，末尾没打完的那截按实际键数
            else -> input.split(separator).firstOrNull { it.isNotEmpty() }
                ?.length?.coerceAtMost(DOUBLE_PINYIN_SYLLABLE_KEYS) ?: 0
        }
    }

    /** 组字里第一个音节的字母读法；取不到时为空。 */
    private fun firstSyllableLetters(input: String): String {
        topSpelling.split(PreeditText.SEPARATOR).firstOrNull { it.isNotEmpty() }?.let { return it }
        val separator = PreeditText.SEPARATOR[0]
        return when {
            // 首条是英文或词库词时 topSpelling 是空的，借后面候选的拼写定第一个音节
            nineDigitMode() -> nineFixed().firstOrNull()?.letters
                ?: candidates.asSequence()
                    .filter { !MixedCandidates.isLatin(it) }
                    .mapNotNull { nineSpellingOf(it).split(PreeditText.SEPARATOR).firstOrNull { part -> part.isNotEmpty() } }
                    .firstOrNull()
                    .orEmpty()

            fullPinyinInput() -> {
                val head = input.substringBefore(separator).lowercase(Locale.ROOT)
                if (RareChars.isExtraSyllable(head)) {
                    head
                } else {
                    SyllablePick.syllables(input, doublePinyin = false, separator)
                        .firstOrNull().orEmpty()
                }
            }

            else -> input.split(separator).firstOrNull { it.isNotEmpty() }
                ?.let { DoublePinyin.decode(it, pinyinEngineScheme(), limit = 1).firstOrNull()?.syllables }
                ?.firstOrNull()
                .orEmpty()
        }
    }

    /** 候选是不是一个字，扩展区的字也算一个字。 */
    private fun isSingleHanChar(word: String): Boolean {
        if (word.isEmpty() || word.codePointCount(0, word.length) != 1) return false
        return Character.UnicodeScript.of(word.codePointAt(0)) == Character.UnicodeScript.HAN
    }

    /** 单字模式：挑中的字当场上屏，剩下的编码接着组下一个字。 */
    private fun commitSingleChar(word: String) {
        if (composing.isEmpty()) return
        val connection = targetInputConnection() ?: return
        val query = (if (cantonese) yueFirstSyllableQuery(composing.toString()) else
            firstSyllableQuery(composing.toString())) ?: return
        deleteUndo = null
        val input = composing.toString()
        // 词面与攒下的原文分开记：原文不进词频与学习
        val composed = composition.pickedText + word
        val literals = composition.literalsText
        val text = composed + literals
        // rime 按这个音节的编码记一次选词，学到的单字进用户词典
        var resolvedSyllable = ""
        if (usesRime()) {
            rimeEngine?.setInput(query.first)
            if (chinese && !cantonese && !shapeInput) {
                resolvedSyllable = normalizeSpelling(rimeEngine?.spellingOf(word).orEmpty())
                    .split(PreeditText.SEPARATOR)
                    .singleOrNull { it.isNotEmpty() }
                    .orEmpty()
            }
            rimeEngine?.selectCandidate(word, query.first)
        }
        if (chinese && !cantonese && !shapeInput && resolvedSyllable.isEmpty()) {
            resolvedSyllable = firstSyllableLetters(input)
        }
        val autoSpacePlan = planPanguAutoSpace(connection, text)
        markHostEdit()
        val commitUptime = SystemClock.uptimeMillis()
        lastImeCommitUptimeMs = commitUptime
        if (!connection.commitText(autoSpacePlan.text, 1)) {
            ZgTrace.on("commit") { "单字上屏 '${autoSpacePlan.text}' 返回 false" }
            return
        }
        clearRollbackState()
        if (autoSpacePlan.anySpaceAdded) {
            rollbackStack.push(
                RollbackAction.AutoSpace(
                    committedWord = text,
                    leadingSpaceAdded = autoSpacePlan.leadingSpaceAdded,
                    trailingSpaceAdded = autoSpacePlan.trailingSpaceAdded,
                    internalSpacesAdded = autoSpacePlan.internalSpacesAdded,
                    createdAtMs = commitUptime,
                ),
            )
        }
        backspaceDemote.onNonTopCommit()
        recallDemoteWord = null
        recordCommit(composed, asWord = true)
        if (!cantonese) {
            recordChineseText(composed)
            recordAppWord(composed)
        }
        reviveBlocked(composed)
        if (cantonese) {
            learnCantoneseWord(word, query.first)
        } else if (chinese && !shapeInput && isSingleHanChar(word) && resolvedSyllable.isNotEmpty()) {
            learnUserWord(word, resolvedSyllable)
        }
        recordEnglishWord(composed)
        // 原文跟着这个字一起落屏了，组字里不该再留着
        composition.literals.clear()
        if (literals.isNotEmpty()) {
            recordCommit(literals)
            recordChineseText(literals)
        }
        clearPicked()
        // 前面这一截编码被吃掉了，攒下的原文位置跟着往前挪
        shiftLiterals(query.second)
        // 只丢掉被这一个字吃掉的那部分读音，后面已确认的音节留着接着组
        dropFixedWithin(query.second)
        composing.clear()
        composing.append(SyllablePick.dropKeys(input, query.second, PreeditText.SEPARATOR[0]))
        candidates = emptyList()
        // 落了一个字就是一次正常上屏，联想重新开一轮
        predictionsSuppressed = false
        ZgTrace.on("commit") { "单字模式上屏 '$text'，剩余编码 '${composing}'" }
        updateCandidates()
    }

    /** 打开键盘调节浮层，在当前键盘上直接拖动调整。 */
    private fun enterKeyboardTuning() {
        if (!::root.isInitialized) return
        if (tuneOverlay != null) return
        // 自动填充气泡是远端 surface，调节手柄那一带正好和它重叠，先藏起来
        if (::candidateBar.isInitialized) candidateBar.hideInline()
        if (page != Page.LETTERS) hidePage()
        panelHost.hide(animated = false)
        val dm = resources.displayMetrics
        val overlay = KeyboardTuneOverlay(this, currentSkin().candidateHighlight, panelFont(), object : KeyboardTuneOverlay.Callback {
            override fun onResizeHeight(area: Int, deltaPx: Float) {
                // 固定高度的行（手写的编辑区）不参与换算，拖动只改变高变化的那几行
                val rowWeight = appliedContentWeight
                if (isFloatingMode()) {
                    val next = ZgSettings.floatingKeyHeightDp(this@ZheGuangImeService) -
                        deltaPx / dm.density / rowWeight
                    ZgSettings.setFloatingKeyHeightDp(this@ZheGuangImeService, next)
                } else {
                    val next = ZgSettings.keyHeightDp(this@ZheGuangImeService) - deltaPx / dm.density / rowWeight
                    ZgSettings.setKeyHeightDp(this@ZheGuangImeService, next)
                }
                rebuildLayout()
            }

            override fun onResizeWidth(area: Int, scaleDelta: Float) {
                when {
                    // 分离键盘左右共用同一个比例，拖任意一侧两块同时变。
                    isSplitLayout() -> {
                        val base = ZgSettings.splitScale(this@ZheGuangImeService)
                        ZgSettings.setSplitScale(this@ZheGuangImeService, base + scaleDelta)
                    }

                    isFloatingMode() -> {
                        val base = ZgSettings.floatingWidthScale(this@ZheGuangImeService)
                        ZgSettings.setFloatingWidthScale(this@ZheGuangImeService, base + scaleDelta)
                    }

                    else -> {
                        val base = ZgSettings.keyboardWidthScale(this@ZheGuangImeService)
                        ZgSettings.setKeyboardWidthScale(this@ZheGuangImeService, base + scaleDelta)
                        clampOffsetX()
                    }
                }
                rebuildLayout()
            }

            override fun onResizeOneHandedWidth(widenDeltaPx: Float) {
                val windowWidth = windowWidthPx(dm)
                val width = layoutWidthPx(windowWidth, dm)
                val (cutoutLeft, cutoutRight) = if (width != windowWidth) 0 to 0 else cutoutSideInsets()
                val next = OneHandedLayout.resizeScale(
                    currentEffectiveScale = appliedOneHandedScale,
                    widenDeltaPx = widenDeltaPx,
                    windowWidthPx = width,
                    cutoutLeftPx = cutoutLeft,
                    cutoutRightPx = cutoutRight,
                    density = dm.density,
                )
                ZgSettings.setOneHandedWidthScale(this@ZheGuangImeService, next)
                rebuildLayoutNow("单手键盘调节宽度")
            }

            override fun onResizeMargin(area: Int, deltaPx: Float) {
                // 分离键盘两半外侧留白同步变化。
                val base = ZgSettings.splitMarginDp(this@ZheGuangImeService)
                ZgSettings.setSplitMarginDp(this@ZheGuangImeService, base + deltaPx / dm.density)
                rebuildLayout()
            }

            override fun onMove(dxPx: Float, dyPx: Float) {
                // 浮层已按手势锁定单轴，这里各轴只改自己的设置。
                if (isFloatingMode()) {
                    moveFloating(dxPx, dyPx)
                    return
                }
                if (dxPx != 0f && !isSplitLayout()) {
                    // 分离键盘已禁用圆盘左右拖动，普通键盘左右拖动是整体位移。
                    moveHorizontally(dxPx)
                }
                if (dyPx != 0f) {
                    val raised = ZgSettings.keyboardOffsetYDp(this@ZheGuangImeService) - dyPx / dm.density
                    ZgSettings.setKeyboardOffsetYDp(this@ZheGuangImeService, raised)
                }
                rebuildLayoutNow("键盘调节拖动")
            }

            override fun onReset() {
                if (isOneHandedMode()) {
                    ZgSettings.setOneHandedWidthScale(
                        this@ZheGuangImeService,
                        ZgSettings.DEFAULT_ONE_HANDED_WIDTH_SCALE,
                    )
                    rebuildLayoutNow("单手键盘恢复默认")
                    return
                }
                ZgSettings.setFloatingKeyHeightDp(this@ZheGuangImeService, ZgSettings.DEFAULT_FLOATING_KEY_HEIGHT_DP)
                ZgSettings.setFloatingWidthScale(this@ZheGuangImeService, ZgSettings.DEFAULT_FLOATING_WIDTH_SCALE)
                ZgSettings.setFloatingOffsetXDp(this@ZheGuangImeService, ZgSettings.DEFAULT_FLOATING_OFFSET_X_DP)
                ZgSettings.setFloatingOffsetYDp(this@ZheGuangImeService, ZgSettings.DEFAULT_FLOATING_OFFSET_Y_DP)
                ZgSettings.setKeyHeightDp(this@ZheGuangImeService, ZgSettings.DEFAULT_KEY_HEIGHT_DP)
                ZgSettings.setKeyboardWidthScale(this@ZheGuangImeService, ZgSettings.DEFAULT_KEYBOARD_WIDTH_SCALE)
                ZgSettings.setKeyboardOffsetXDp(this@ZheGuangImeService, ZgSettings.DEFAULT_KEYBOARD_OFFSET_X_DP)
                ZgSettings.setKeyboardOffsetYDp(this@ZheGuangImeService, ZgSettings.DEFAULT_KEYBOARD_OFFSET_Y_DP)
                ZgSettings.setSplitGapDp(this@ZheGuangImeService, ZgSettings.DEFAULT_SPLIT_GAP_DP)
                ZgSettings.setSplitScale(this@ZheGuangImeService, ZgSettings.DEFAULT_SPLIT_SCALE)
                ZgSettings.setSplitMarginDp(this@ZheGuangImeService, ZgSettings.DEFAULT_SPLIT_MARGIN_DP)
                rebuildLayout()
            }

            override fun onDone() = exitKeyboardTuning()
        })
        tuneOverlay = overlay
        markOverlayOpened()
        overlay.setBottomInset(navBarHeight.toFloat())
        // 尺寸与位置由 updateTuningBounds 跟着键盘同步。
        root.addView(overlay, FrameLayout.LayoutParams(0, 0))
        rebuildLayout()
    }

    /** 结束调节，已调整的数值保留。 */
    private fun exitKeyboardTuning() {
        val overlay = tuneOverlay ?: return
        tuneOverlay = null
        if (::root.isInitialized) root.removeView(overlay)
        settingsChanged = true
        rebuildLayout()
    }

    /** 输入视图切换时丢弃调节浮层。 */
    private fun dropTuningOverlay() {
        val overlay = tuneOverlay ?: return
        tuneOverlay = null
        if (::root.isInitialized) root.removeView(overlay)
        // 调节浮层收起后自动填充气泡回到候选栏那一行
        if (inlineChips.isNotEmpty() && ::candidateBar.isInitialized) updateCandidates()
    }

    private fun isSplitLayout(): Boolean = keyboardView.currentMetrics()?.isSplit == true

    /** 普通键盘左右可移动的余量，单位像素。 */
    private fun horizontalSlack(): Float {
        val dm = resources.displayMetrics
        val width = (window?.window?.decorView?.width?.takeIf { it > 0 } ?: dm.widthPixels).toFloat()
        return (width - width * ZgSettings.keyboardWidthScale(this)).coerceAtLeast(0f)
    }

    /** 普通键盘整体左右位移；满宽没有余量时先收窄留出余量并居中，本次位移只用于收窄。 */
    private fun moveHorizontally(dxPx: Float) {
        val density = resources.displayMetrics.density
        val slack = horizontalSlack()
        if (slack < 1f) {
            ZgSettings.setKeyboardWidthScale(this, MOVE_NARROW_SCALE)
            ZgSettings.setKeyboardOffsetXDp(this, 0f)
            return
        }
        val limitDp = slack / density / 2f
        val next = ZgSettings.keyboardOffsetXDp(this) + dxPx / density
        ZgSettings.setKeyboardOffsetXDp(this, next.coerceIn(-limitDp, limitDp))
    }

    /** 宽度变化后把水平位移收进当前余量，避免键盘被推出屏幕。 */
    private fun clampOffsetX() {
        val limitDp = horizontalSlack() / resources.displayMetrics.density / 2f
        val current = ZgSettings.keyboardOffsetXDp(this)
        if (current > limitDp || current < -limitDp) {
            ZgSettings.setKeyboardOffsetXDp(this, current.coerceIn(-limitDp, limitDp))
        }
    }

    private fun showPunctuation() {
        page = Page.PUNCTUATION
        // 新建的符页永远从未锁定开始，锁状态跟着视图走
        punctuationLocked = false
        val view = PunctuationView(
            this,
            currentSkin(),
            adaptedSkin().backdropColor,
            ZgSettings.recentSymbols(this),
            object : PunctuationView.Callback {
                override fun onSymbol(text: String) {
                    feedback.pick(keyboardView)
                    insertPunctuation(text)
                    ZgSettings.addRecentSymbol(this@ZheGuangImeService, text)
                    if (!punctuationLocked) hidePage()
                }

                override fun onBack() {
                    feedback.pick(keyboardView)
                    hidePage()
                }

                override fun onLockChanged(locked: Boolean) {
                    feedback.pick(keyboardView)
                    punctuationLocked = locked
                }
            },
        )
        // 入口在键盘底部，整页从键盘底边往上浮出
        showPageView(view, fromBottom = true)
    }


    private fun showToolMenu() {
        togglePanel(PANEL_TOOL, "工具") {
            ToolMenuView(
                this,
                currentSkin(),
                ZgSettings.traditionalEnabled(this@ZheGuangImeService),
                doublePinyinActive(),
                if (doublePinyinActive()) doublePinyinName(activeDoublePinyin()) else "",
                isDarkTheme(),
                translateBarOpen,
                ScreenFloatingService.isActive(this@ZheGuangImeService),
                ZgSettings.keyboardHandwriting(this@ZheGuangImeService),
                ZgSettings.glideTyping(this@ZheGuangImeService),
                oneHanded = isOneHandedMode(),
                callback = object : ToolMenuView.Callback {
                    override fun onItem(id: String, centerX: Int, centerY: Int) =
                        handleToolAction(id, centerX, centerY)
                },
            )
        }
    }

    /**
     * 工具菜单与候选区工具栏共用的动作分派。
     *
     * [centerX] / [centerY] 是点击位置，只给主题切换的圆形展开动画用。
     */
    private fun handleToolAction(id: String, centerX: Int, centerY: Int) {
        when (id) {
            "tool_keyboard_settings" -> {
                panelHost.hide(animated = false)
                enterKeyboardTuning()
            }

            "tool_language" -> {
                panelHost.hide(animated = false)
                openSettings(SettingsIntents.PAGE_MULTILINGUAL)
            }

            "tool_instant_translate" -> {
                panelHost.hide(animated = false)
                toggleTranslateBar()
            }

            "tool_screen_translate" -> {
                panelHost.hide(animated = false)
                toggleScreenFloatingButton()
            }

            "tool_traditional" -> {
                val enabled = !ZgSettings.traditionalEnabled(this)
                ZgSettings.setTraditionalEnabled(this, enabled)
                traditionalOptionPushed = null
                backspaceDemote.reset()
                recallDemoteWord = null
                panelHost.hide(animated = false)
                rebuildLayout("切换简繁")
                updateCandidates()
                val suffix = if (chinese && !japanese) "" else "（中文键盘生效）"
                toast((if (enabled) "已切换为繁体" else "已切换为简体") + suffix)
            }

            "tool_double_pinyin" -> toggleDoublePinyin()

            "tool_handwriting" -> toggleKeyboardHandwriting()

            "tool_glide" -> toggleGlideTyping()

            "tool_voice" -> {
                panelHost.hide(animated = false)
                selectKeyboardLayout(LayoutMenuView.LayoutChoice.VOICE)
            }

            "tool_quick_phrase" -> showQuickPhrasePanel()

            "tool_sound" -> {
                panelHost.hide(animated = false)
                openSettings(SettingsIntents.PAGE_FEEDBACK)
            }

            "tool_app_settings" -> {
                panelHost.hide(animated = false)
                openSettings()
            }

            "tool_night" -> {
                val dark = isDarkTheme()
                panelHost.hide(animated = false)
                animateThemeChange(centerX, centerY) {
                    ZgSettings.setThemeMode(this, if (dark) ZgSettings.THEME_LIGHT else ZgSettings.THEME_DARK)
                    applyAppearance()
                }
            }

            "tool_floating" -> toggleFloatingKeyboard()

            "tool_one_handed" -> toggleOneHandedMode()

            "tool_emoji" -> togglePanel(PANEL_EMOJI, "表情") {
                EmojiPanelView(
                    this,
                    theme,
                    panelFont(),
                    ZgSettings.recentEmoji(this),
                    onPick = { emoji ->
                        feedback.pick(panelHost)
                        insertText(emoji)
                        ZgSettings.addRecentEmoji(this, emoji)
                    },
                    onBackspace = {
                        feedback.pick(panelHost)
                        handleBackspace()
                    },
                )
            }

            "tool_text_edit" -> togglePanel(
                PANEL_TEXT_EDIT,
                "文字编辑",
                headerAction = { undoButton() },
            ) {
                TextEditPanelView(this, theme, panelFont()) { handleTextEdit(it) }.also { textEditPanel = it }
            }

            "tool_clipboard" -> {
                if (clipboardSearchOpen) {
                    closeClipboardSearch(rebuild = true)
                } else {
                    openClipboardPanel()
                }
            }

            "tool_keyboard_layout" -> showLayoutMenu()

            "tool_toolbar" -> showToolBarCustomize()

            else -> toast("这个功能还没接")
        }
    }

    /** 工具栏与定制面板共用的当前动态状态。 */
    private fun currentToolState(): ToolBarShortcuts.State {
        val doublePinyin = doublePinyinActive()
        return ToolBarShortcuts.State(
            traditional = ZgSettings.traditionalEnabled(this),
            doublePinyin = doublePinyin,
            doublePinyinScheme = if (doublePinyin) doublePinyinName(activeDoublePinyin()) else "",
            dark = isDarkTheme(),
        )
    }

    /** 定制候选区工具栏：一行工具栏加一片可加入口的网格。 */
    private fun showToolBarCustomize() {
        togglePanel(PANEL_TOOLBAR, "定制工具栏") {
            ToolBarCustomizeView(
                this,
                currentSkin(),
                panelFont(),
                currentToolState(),
                ZgSettings.toolbarAppIcon(this),
                ZgSettings.toolBarTools(this),
                object : ToolBarCustomizeView.Callback {
                    override fun onToolsChanged(ids: List<String>) {
                        ZgSettings.setToolBarTools(this@ZheGuangImeService, ids)
                        rebuildLayout("定制工具栏")
                    }

                    override fun onReject(message: String) = toast(message)
                },
            )
        }
    }

    /** 最近一次按下的键在窗口里的中心，工具栏入口用它当主题动画的起点。 */
    private fun pressedKeyCenter(): IntArray {
        val out = IntArray(2)
        val key = lastTouchKey
        if (key != null && ::keyboardView.isInitialized) {
            val location = IntArray(2)
            keyboardView.getLocationInWindow(location)
            out[0] = location[0] + ((key.left + key.right) / 2f).toInt()
            out[1] = location[1] + ((key.top + key.bottom) / 2f).toInt()
            return out
        }
        if (::root.isInitialized) {
            val location = IntArray(2)
            root.getLocationInWindow(location)
            out[0] = location[0] + root.width / 2
            out[1] = location[1]
        }
        return out
    }

    /** 快捷短语面板：点一条直接上屏，右上角「编辑」跳去设置页增删改。 */
    private fun showQuickPhrasePanel() {
        togglePanel(
            PANEL_PHRASE,
            "快捷短语",
            headerAction = {
                panelTextAction("编辑") { openSettings(SettingsIntents.PAGE_QUICK_PHRASE) }
            },
        ) {
            QuickPhrasePanelView(this, theme, panelFont(), ZgSettings.quickPhrases(this)) { phrase ->
                feedback.pick(panelHost)
                insertText(phrase.text, learn = false, statsSource = CommitSource.QUICK_PHRASE)
            }
        }
    }

    /** 面板标题右侧的文字按钮。 */
    private fun panelTextAction(label: String, onClick: () -> Unit): View = TextView(this).apply {
        text = label
        setTextColor(theme.candidateHighlight)
        panelFont().applyTo(this, 13f)
        setPadding(panelDp(12), panelDp(6), panelDp(12), panelDp(6))
        isClickable = true
        setOnClickListener { onClick() }
    }

    /** 打开输入法设置页；[page] 为空时停在设置首页。 */
    private fun openSettings(page: String? = null) {
        val intent = Intent(this, ZgSettingsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (page != null) intent.putExtra(SettingsIntents.EXTRA_PAGE, page)
        startActivity(intent)
    }

    /** 当前击键/选词/编辑要送往的输入连接：翻译栏或剪贴板搜索框聚焦时送往内置输入框，否则送往宿主应用。 */
    private fun targetInputConnection(): InputConnection? {
        if (clipboardSearchOpen && clipboardSearchFocused && ::clipboardSearchBar.isInitialized) {
            val editor = clipboardSearchBar.editText
            return clipboardSearchConnection?.takeIf { it.first === editor }?.second
                ?: editor.onCreateInputConnection(EditorInfo())?.also { clipboardSearchConnection = editor to it }
        }
        if (translateBarOpen && translateBarFocused && ::translateBar.isInitialized) {
            val editor = translateBar.editText
            return translateInternalConnection?.takeIf { it.first === editor }?.second
                ?: editor.onCreateInputConnection(EditorInfo())?.also { translateInternalConnection = editor to it }
        }
        return currentInputConnection
    }

    @Deprecated("Deprecated in Java")
    override fun onViewClicked(focusChanged: Boolean) {
        @Suppress("DEPRECATION")
        super.onViewClicked(focusChanged)
        onHostInputClicked()
    }

    private fun markOverlayOpened() {
        lastOverlayOpenedAt = SystemClock.uptimeMillis()
    }

    private fun markHostEdit() {
        lastHostEditAt = SystemClock.uptimeMillis()
    }

    private fun isPageOverlayOpen(): Boolean =
        pageOverlayOpen || page == Page.PUNCTUATION || page == Page.CANDIDATES

    /** 当前是否展开了允许通过宿主光标变化兜底收起的浮层（文字编辑面板靠点击/唤起事件收起，避免编辑光标时误收）。 */
    private fun hasSelectionDismissibleOverlay(): Boolean {
        if (::panelHost.isInitialized && panelHost.currentKey != null && panelHost.currentKey != PANEL_TEXT_EDIT) {
            return true
        }
        if (isPageOverlayOpen()) return true
        if (::translateOptionOverlay.isInitialized && translateOptionOverlay.visibility == View.VISIBLE) return true
        if (::deleteDialog.isInitialized && deleteDialog.visibility == View.VISIBLE) return true
        if (tuneOverlay != null) return true
        if (::languagePicker.isInitialized && languagePicker.visibility == View.VISIBLE) return true
        return false
    }

    /** 点击输入框时统一收起当前展开的工具菜单、表情/剪贴板/编辑等面板、符页/全部候选与下拉弹层。 */
    private fun dismissInputOverlays(animated: Boolean = true): Boolean {
        var dismissed = false
        if (::translateOptionOverlay.isInitialized && translateOptionOverlay.visibility == View.VISIBLE) {
            translateOptionOverlay.dismiss()
            dismissed = true
        }
        if (::deleteDialog.isInitialized && deleteDialog.visibility == View.VISIBLE) {
            deleteDialog.dismiss()
            dismissed = true
        }
        if (::languagePicker.isInitialized && languagePicker.visibility == View.VISIBLE) {
            dismissLanguagePicker(animated = false)
            dismissed = true
        }
        if (tuneOverlay != null) {
            exitKeyboardTuning()
            dismissed = true
        }
        if (::panelHost.isInitialized && panelHost.currentKey != null) {
            panelHost.hide(animated = animated)
            refreshReadingPanel()
            dismissed = true
        }
        if (isPageOverlayOpen()) {
            hidePage()
            dismissed = true
        }
        return dismissed
    }

    /** 用户点击宿主应用输入框：归还内置输入框焦点并收起当前展开的菜单与面板。 */
    private fun onHostInputClicked() {
        if (translateBarOpen && translateBarFocused) {
            setTranslateBarFocus(false)
        }
        if (clipboardSearchOpen) {
            closeClipboardSearch(rebuild = true)
        }
        dismissInputOverlays(animated = true)
    }

    private fun openClipboardPanel(initialSplitKey: String? = null) {
        if (clipboardSearchOpen) closeClipboardSearch(rebuild = false)
        togglePanel(PANEL_CLIPBOARD, "剪贴板") {
            val tokens = currentTokens()
            val font = panelFont()
            val cached = cachedClipboardPanel
            if (cached != null && cached.parent == null && cached.matchesStyle(tokens, font)) {
                cached.open(initialSplitKey)
                return@togglePanel cached
            }
            ClipboardPanelView(
                this,
                tokens,
                font,
                clipboardRepository,
                onPick = { commitClipEntry(it) },
                onInsertText = { insertText(it, learn = false, statsSource = CommitSource.CLIPBOARD_PASTE) },
                onStep = { feedback.step(panelHost) },
                onOpenSearch = { openClipboardSearch() },
                initialSplitKey = initialSplitKey,
            ).also { cachedClipboardPanel = it }
        }
    }

    private fun openClipboardSearch() {
        if (!::clipboardSearchBar.isInitialized) return
        if (hardwareBar) {
            toast("实体键盘候选栏模式请先切回屏幕键盘再搜索剪贴板")
            return
        }
        if (translateBarOpen) {
            closeTranslateBar(commitWritten = true, rebuild = false)
        }
        if (!composition.isEmpty) {
            composition.clearAll()
            candidates = emptyList()
            resetRimeIfReady()
        }
        if (page != Page.LETTERS) hidePage()
        if (::panelHost.isInitialized && panelHost.isPanelVisible) panelHost.hide(animated = false)
        clipboardRepository.capture()
        clipboardRepository.syncFromCloud(force = true)
        clipboardRepository.addChangeListener(clipboardSearchRepoListener)
        clipboardSearchOpen = true
        clipboardSearchFocused = true
        markOverlayOpened()
        clipboardSearchConnection = null
        clipboardSearchBar.setQuery("")
        clipboardSearchBar.setFocusedVisual(true)
        clipboardSearchBar.renderResults(clipboardRepository.items, "")
        clipboardSearchBar.editText.post { clipboardSearchBar.editText.requestFocus() }
        rebuildLayout("打开剪贴板搜索")
        updateCandidates()
    }

    private fun clearClipboardSearchQuery() {
        if (!clipboardSearchOpen || !::clipboardSearchBar.isInitialized) return
        if (!composition.isEmpty) {
            composition.clearAll()
            candidates = emptyList()
            resetRimeIfReady()
        }
        predictions = emptyList()
        clipboardSearchFocused = true
        clipboardSearchBar.setQuery("")
        clipboardSearchBar.setFocusedVisual(true)
        clipboardSearchBar.renderResults(clipboardRepository.items, "")
        clipboardSearchBar.editText.post { clipboardSearchBar.editText.requestFocus() }
        updateCandidates()
    }

    private fun setClipboardSearchFocus(focused: Boolean) {
        if (!clipboardSearchOpen || clipboardSearchFocused == focused) return
        if (!composition.isEmpty) {
            composition.clearAll()
            candidates = emptyList()
            resetRimeIfReady()
        }
        predictions = emptyList()
        clipboardSearchFocused = focused
        if (::clipboardSearchBar.isInitialized) {
            clipboardSearchBar.setFocusedVisual(focused)
            if (focused) {
                clipboardSearchBar.editText.post { clipboardSearchBar.editText.requestFocus() }
            }
        }
        updateCandidates()
    }

    private fun closeClipboardSearch(rebuild: Boolean = true) {
        if (!clipboardSearchOpen) return
        if (clipboardSearchFocused && !composition.isEmpty) {
            composition.clearAll()
            candidates = emptyList()
            resetRimeIfReady()
        }
        clipboardRepository.removeChangeListener(clipboardSearchRepoListener)
        clipboardSearchOpen = false
        clipboardSearchFocused = false
        clipboardSearchConnection = null
        if (::clipboardSearchBar.isInitialized) {
            clipboardSearchBar.setQuery("")
            clipboardSearchBar.setFocusedVisual(false)
            clipboardSearchBar.clearResults()
            clipboardSearchBar.visibility = View.GONE
        }
        if (rebuild) {
            rebuildLayout("关闭剪贴板搜索")
            updateCandidates()
        }
    }

    private fun toggleTranslateBar() {
        if (translateBarOpen) {
            closeTranslateBar(commitWritten = true)
        } else {
            openTranslateBar()
        }
    }

    private fun openTranslateBar() {
        if (!::translateBar.isInitialized) return
        if (hardwareBar) {
            toast("实体键盘候选栏模式暂不支持翻译栏")
            return
        }
        if (clipboardSearchOpen) {
            closeClipboardSearch(rebuild = false)
        }
        if (!composition.isEmpty) {
            composition.clearAll()
            candidates = emptyList()
            resetRimeIfReady()
        }
        if (page != Page.LETTERS) hidePage()
        if (::panelHost.isInitialized && panelHost.isPanelVisible) panelHost.hide(animated = false)
        translateBarOpen = true
        translateBarFocused = true
        markOverlayOpened()
        translateInternalConnection = null
        liveTranslate.reset()
        translateBar.setBarText("")
        translateBar.editText.post { translateBar.editText.requestFocus() }
        refreshTranslateBar()
        // 自动模型的服务商先在后台问一次模型名，别让第一次翻译现等
        val warmConfig = ZgSettings.translateSessionConfig(this).toOnlineConfig()
        if (warmConfig.provider.autoModel) {
            scope.launch(Dispatchers.IO) { OnlineModelResolver.resolve(warmConfig) }
        }
        rebuildLayout("打开翻译栏")
        updateCandidates()
    }

    private fun clearTranslateBar() {
        if (!translateBarOpen) return
        if (!composition.isEmpty) {
            composition.clearAll()
            candidates = emptyList()
            resetRimeIfReady()
        }
        predictions = emptyList()
        if (!translateBarFocused) {
            translateBarFocused = true
            if (::translateBar.isInitialized) {
                translateBar.editText.post { translateBar.editText.requestFocus() }
            }
        }
        liveTranslate.clear()
        refreshTranslateBar()
        updateCandidates()
    }

    private fun closeTranslateBar(commitWritten: Boolean = true, rebuild: Boolean = true, touchHost: Boolean = true) {
        if (!translateBarOpen) return
        if (::translateOptionOverlay.isInitialized) translateOptionOverlay.dismiss()
        if (translateBarFocused && !composition.isEmpty) {
            composition.clearAll()
            candidates = emptyList()
            resetRimeIfReady()
        }
        liveTranslate.close(commitWritten = commitWritten, touchHost = touchHost)
        translateBarOpen = false
        translateBarFocused = false
        translateInternalConnection = null
        if (::translateBar.isInitialized) {
            translateBar.setBarText("")
            translateBar.visibility = View.GONE
        }
        if (rebuild) {
            rebuildLayout("关闭翻译栏")
            updateCandidates()
        }
    }

    private fun setTranslateBarFocus(focused: Boolean) {
        if (!translateBarOpen || translateBarFocused == focused) return
        if (!composition.isEmpty) {
            composition.clearAll()
            candidates = emptyList()
            resetRimeIfReady()
        }
        predictions = emptyList()
        translateBarFocused = focused
        if (focused && ::translateBar.isInitialized) {
            translateBar.editText.post { translateBar.editText.requestFocus() }
            liveTranslate.enter()
        } else {
            liveTranslate.leave()
        }
        refreshTranslateBar()
        updateCandidates()
    }

    private fun refreshTranslateBar() {
        if (!::translateBar.isInitialized || !translateBarOpen) return
        val mode = TranslateEngineMode.of(ZgSettings.translateEngineMode(this))
        val provider = OnlineTranslateProvider.of(ZgSettings.translateOnlineProvider(this))
        val source = TranslateLanguage.sourceOf(ZgSettings.translateSourceLang(this))
        val target = TranslateLanguage.targetOf(ZgSettings.translateTargetLang(this))
        translateBar.render(
            mode = mode,
            provider = provider,
            source = source,
            target = target,
            focused = translateBarFocused,
            loading = liveTranslate.isLoading,
            showDownload = liveTranslate.isOfflineModelMissing(),
            hint = liveTranslate.buildHint(),
        )
    }

    private fun showTranslateModeMenu(anchor: View) {
        if (!::translateOptionOverlay.isInitialized || !::root.isInitialized) return
        val current = TranslateEngineMode.of(ZgSettings.translateEngineMode(this))
        val defaultMode = TranslateEngineMode.DEFAULT
        val offlineLabel = "离线翻译" + if (defaultMode == TranslateEngineMode.OFFLINE) "（默认）" else ""
        val onlineLabel = OnlineTranslateProvider.of(ZgSettings.translateOnlineProvider(this))
            .let { if (it.isBuiltIn) it.label else "在线翻译" } +
            if (defaultMode == TranslateEngineMode.ONLINE) "（默认）" else ""
        val options = listOf(
            TranslateOptionOverlay.Option(
                id = TranslateEngineMode.OFFLINE.code,
                label = offlineLabel,
                selected = current == TranslateEngineMode.OFFLINE,
            ),
            TranslateOptionOverlay.Option(
                id = TranslateEngineMode.ONLINE.code,
                label = onlineLabel,
                selected = current == TranslateEngineMode.ONLINE,
            ),
            TranslateOptionOverlay.Option(
                id = "settings",
                label = "翻译设置…",
                selected = false,
            ),
        )
        markOverlayOpened()
        translateOptionOverlay.show(currentSkin(), anchor, root, options) { picked ->
            when (picked.id) {
                "settings" -> openSettings(SettingsIntents.PAGE_TRANSLATE)
                TranslateEngineMode.OFFLINE.code, TranslateEngineMode.ONLINE.code -> {
                    ZgSettings.setTranslateEngineMode(this, picked.id)
                    refreshTranslateBar()
                    liveTranslate.retranslate()
                }
            }
        }
    }

    private fun translateHostInputAll() {
        if (!translateBarOpen) return
        if (privateInput) {
            toast("隐私输入框不支持翻译全文")
            return
        }
        val ic = currentInputConnection ?: return
        if (!translateBarFocused && !composition.isEmpty) {
            commitCompositionNow()
        }
        val fullText = liveTranslate.readHostAllText(ic)
        if (fullText.isBlank()) {
            toast("输入框里没有可翻译的文字")
            return
        }
        if (!liveTranslate.canStartTranslation(toastWhenOfflineMissing = true)) return
        if (!translateBarFocused) {
            predictions = emptyList()
            translateBarFocused = true
            if (::translateBar.isInitialized) {
                translateBar.editText.post { translateBar.editText.requestFocus() }
            }
            updateCandidates()
        } else if (!composition.isEmpty) {
            composition.clearAll()
            candidates = emptyList()
            predictions = emptyList()
            resetRimeIfReady()
            updateCandidates()
        }
        liveTranslate.translateHostAll(fullText)
        refreshTranslateBar()
    }

    private fun toggleScreenFloatingButton() {
        if (ScreenFloatingService.isActive(this)) {
            ScreenFloatingService.stop(this)
            toast("已关闭识屏悬浮键")
            return
        }
        val useCloudOcr = ZgSettings.screenOcrUseCloud(this)
        if (!useCloudOcr && !dev.yunluo.zheguang.handwriting.ScreenOcrEngine.isAvailable(this)) {
            toast("当前设备架构暂不支持本地识屏，可在翻译设置开启云端 OCR")
            return
        }
        if (!ScreenFloatingService.canDrawOverlays(this)) {
            toast("请先开启「显示在其他应用上层」权限")
            ScreenFloatingService.requestOverlayPermission(this)
            return
        }
        // OCR / 翻译模型的预热由 :screen 进程自己做，输入法主进程不加载这些模型
        ScreenFloatingService.start(this)
        // 趁输入法还在前台时提前拿一次录屏会话，避免切去别的 App 后才申请被后台弹窗拦截；
        // 会话是否已存在由 :screen 进程里的授权页判断（已有就直接收尾）
        ScreenCapturePermissionActivity.launch(this, prepareOnly = true)
    }

    private fun startScreenTranslate() {
        val useCloudOcr = ZgSettings.screenOcrUseCloud(this)
        if (!useCloudOcr && !dev.yunluo.zheguang.handwriting.ScreenOcrEngine.isAvailable(this)) {
            toast("当前设备架构暂不支持本地识屏，可在翻译设置开启云端 OCR")
            return
        }
        if (translateBarOpen) closeTranslateBar(commitWritten = true, rebuild = true)
        requestHideSelf(0)
        scope.launch {
            kotlinx.coroutines.delay(180L)
            ScreenCapturePermissionActivity.launch(this@ZheGuangImeService)
        }
    }

    private fun showTranslateLanguageMenu(anchor: View, isSource: Boolean) {
        if (!::translateOptionOverlay.isInitialized || !::root.isInitialized) return
        val baseList = if (isSource) TranslateLanguage.sourceOptions else TranslateLanguage.targetOptions
        val offlineMode = TranslateEngineMode.of(ZgSettings.translateEngineMode(this)) == TranslateEngineMode.OFFLINE
        val orderedList = if (offlineMode) {
            val installed = baseList.filter { it.isOfflinePartner && dev.yunluo.zheguang.translate.TranslateModelCatalog.isPartnerInstalled(this, it) }
            val pinned = baseList.filter { it == TranslateLanguage.AUTO || it == TranslateLanguage.EN }
            (pinned + installed + baseList).distinct()
        } else {
            baseList
        }
        val currentCode = if (isSource) ZgSettings.translateSourceLang(this) else ZgSettings.translateTargetLang(this)
        val options = orderedList.map { lang ->
            val tag = if (offlineMode && lang.isOfflinePartner &&
                dev.yunluo.zheguang.translate.TranslateModelCatalog.isPartnerInstalled(this, lang)
            ) {
                " · 已离线"
            } else {
                ""
            }
            TranslateOptionOverlay.Option(
                id = lang.code,
                label = "${lang.label}$tag",
                selected = lang.code == currentCode,
            )
        }
        markOverlayOpened()
        translateOptionOverlay.show(currentSkin(), anchor, root, options) { picked ->
            val chosen = if (isSource) TranslateLanguage.sourceOf(picked.id) else TranslateLanguage.targetOf(picked.id)
            if (isSource) {
                val curTarget = TranslateLanguage.targetOf(ZgSettings.translateTargetLang(this))
                if (chosen != TranslateLanguage.AUTO && chosen == curTarget) {
                    val prevSource = TranslateLanguage.sourceOf(ZgSettings.translateSourceLang(this))
                    val nextTarget = if (prevSource != TranslateLanguage.AUTO) {
                        prevSource
                    } else if (chosen == TranslateLanguage.ZH) {
                        TranslateLanguage.EN
                    } else {
                        TranslateLanguage.ZH
                    }
                    ZgSettings.setTranslateTargetLang(this, nextTarget.code)
                }
                ZgSettings.setTranslateSourceLang(this, chosen.code)
            } else {
                val curSource = TranslateLanguage.sourceOf(ZgSettings.translateSourceLang(this))
                if (curSource != TranslateLanguage.AUTO && curSource == chosen) {
                    val prevTarget = TranslateLanguage.targetOf(ZgSettings.translateTargetLang(this))
                    ZgSettings.setTranslateSourceLang(this, prevTarget.code)
                }
                ZgSettings.setTranslateTargetLang(this, chosen.code)
            }
            refreshTranslateBar()
            liveTranslate.retranslate()
        }
    }

    private fun swapTranslateLanguages() {
        val src = TranslateLanguage.sourceOf(ZgSettings.translateSourceLang(this))
        val target = TranslateLanguage.targetOf(ZgSettings.translateTargetLang(this))
        ZgSettings.setTranslateSourceLang(this, target.code)
        val nextTarget = if (src != TranslateLanguage.AUTO) {
            src
        } else if (target == TranslateLanguage.ZH) {
            TranslateLanguage.EN
        } else {
            TranslateLanguage.ZH
        }
        ZgSettings.setTranslateTargetLang(this, nextTarget.code)
        refreshTranslateBar()
        liveTranslate.retranslate()
    }

    private fun hostFieldEmpty(): Boolean = runCatching {
        val ic = currentInputConnection ?: return@runCatching false
        ic.getTextBeforeCursor(1, 0)?.isEmpty() == true && ic.getTextAfterCursor(1, 0)?.isEmpty() == true
    }.getOrDefault(false)

    /** 保留旧界面快照，从入口处圆形展开新主题。 */
    private fun animateThemeChange(windowX: Int, windowY: Int, change: () -> Unit) {
        if (root.width <= 0 || root.height <= 0) {
            change()
            return
        }
        val snapshot = runCatching {
            Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also {
                root.draw(Canvas(it))
            }
        }.getOrNull()
        if (snapshot == null) {
            change()
            return
        }
        val overlay = ThemeRevealOverlay(this, snapshot)
        val location = IntArray(2)
        root.getLocationInWindow(location)
        overlay.centerX = (windowX - location[0]).coerceIn(0, root.width).toFloat()
        overlay.centerY = (windowY - location[1]).coerceIn(0, root.height).toFloat()
        root.addView(
            overlay,
            FrameLayout.LayoutParams(root.width, root.height),
        )
        change()
        val radius = hypot(
            maxOf(overlay.centerX, root.width - overlay.centerX).toDouble(),
            maxOf(overlay.centerY, root.height - overlay.centerY).toDouble(),
        ).toFloat()
        ValueAnimator.ofFloat(0f, radius).apply {
            duration = 420L
            interpolator = DecelerateInterpolator()
            addUpdateListener { overlay.radius = it.animatedValue as Float }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    root.removeView(overlay)
                    snapshot.recycle()
                }
            })
            start()
        }
    }

    /** 普通键盘与悬浮键盘互切，两种形态各自记住自己的大小和位置。 */
    private fun toggleFloatingKeyboard() {
        val next = !isFloatingMode()
        if (next && ZgSettings.oneHandedEnabled(this)) {
            ZgSettings.setOneHandedEnabled(this, false)
        }
        ZgSettings.setFloatingKeyboardEnabled(this, next)
        panelHost.hide(animated = false)
        if (page != Page.LETTERS) hidePage()
        dropTuningOverlay()
        settingsChanged = true
        rebuildLayout("切换悬浮键盘")
        toast(if (next) "悬浮键盘已开启，长按工具栏可移动" else "已回到普通键盘")
    }

    /** 开启或关闭单手模式；与悬浮键盘互斥，保留各自的位置与宽度记忆。 */
    private fun toggleOneHandedMode() {
        val next = !isOneHandedMode()
        if (next && isFloatingMode()) {
            ZgSettings.setFloatingKeyboardEnabled(this, false)
        }
        ZgSettings.setOneHandedEnabled(this, next)
        panelHost.hide(animated = false)
        if (page != Page.LETTERS) hidePage()
        dropTuningOverlay()
        settingsChanged = true
        rebuildLayout("切换单手模式")
        toast(if (next) "单手模式已开启" else "已关闭单手模式")
    }

    /** 交换单手模式键盘所在的左右侧并记住选择。 */
    private fun swapOneHandedSide() {
        if (!isOneHandedMode()) return
        val nextRight = !ZgSettings.oneHandedRight(this)
        ZgSettings.setOneHandedRight(this, nextRight)
        settingsChanged = true
        rebuildLayout("单手模式切换左右")
        toast(if (nextRight) "单手键盘已移到右侧" else "单手键盘已移到左侧")
    }

    /** 切换键盘手写：开启后可在普通键盘上直接滑动手写，与所有需要通过滑动触发的手势互斥。 */
    private fun toggleKeyboardHandwriting() {
        val next = if (inputMode == InputMode.HANDWRITING) {
            handwritingLayout = false
            inputMode = handwritingReturnMode.takeIf { it != InputMode.HANDWRITING && it != InputMode.VOICE }
                ?: lastQwertyMode
            persistMode()
            applyEngineMode()
            true
        } else {
            !ZgSettings.keyboardHandwriting(this)
        }
        ZgSettings.setKeyboardHandwriting(this, next)
        panelHost.hide(animated = false)
        resetHandwriting(refresh = false)
        if (next) {
            runCatching {
                HandwritingEngine.warmup(
                    this,
                    dev.yunluo.zheguang.core.HandwritingEngineMode.of(ZgSettings.handwritingEngineMode(this)),
                )
            }
        }
        applyTouchSettings()
        settingsChanged = true
        rebuildLayout("切换键盘手写")
        toast(if (next) "已开启键盘手写" else "已关闭键盘手写")
    }

    /** 切换滑行输入：开启后在键盘上滑动经过按键即可拼词，自动关闭其他键盘滑动手势（保留退格手势）。 */
    private fun toggleGlideTyping() {
        val next = !ZgSettings.glideTyping(this)
        if (next && (inputMode == InputMode.HANDWRITING || inputMode == InputMode.VOICE)) {
            handwritingLayout = false
            voiceLayout = false
            inputMode = handwritingReturnMode.takeIf { it != InputMode.HANDWRITING && it != InputMode.VOICE }
                ?: lastQwertyMode
            persistMode()
            applyEngineMode()
        }
        ZgSettings.setGlideTyping(this, next)
        panelHost.hide(animated = false)
        resetHandwriting(refresh = false)
        clearEnglishGlideFix(refresh = false)
        if (next && english) warmUpEnglishDictionary()
        if (next && chinese) rimeEngine?.codeWeight("a")
        applyTouchSettings()
        settingsChanged = true
        rebuildLayout("切换滑行输入")
        toast(if (next) "已开启滑行输入" else "已关闭滑行输入")
    }

    /** 工具菜单的双拼快捷开关：26 键在全拼与记着的双拼方案之间互切，九键下切回 26 键双拼。 */
    private fun toggleDoublePinyin() {
        val enable = !doublePinyinActive()
        // 关掉双拼时先记下现在这套方案，下次打开恢复它
        if (!enable) ZgSettings.setLastDoublePinyin(this, doublePinyinCode(activeDoublePinyin()))
        val target = if (enable) doublePinyinMode(rememberedDoublePinyinCode()) else InputMode.FULL
        ZgSettings.setDoublePinyin(this, doublePinyinCode(target))
        panelHost.hide(animated = false)
        // 英文/日语下只改中文键盘的那套方案：布局与手写 / 字形记忆一概不动，
        // 否则按一下这颗键就把九键、手写、注音用户的布局悄悄改成了 26 键
        if (!chinese) {
            lastQwertyMode = target
            rebuildLayout("切换双拼")
            toast((if (enable) "已开启双拼" else "已关闭双拼") + "（中文键盘生效）")
            return
        }
        lastQwertyMode = target
        lastShapeLayout = null
        languageFromNine = false
        // 输入方式成对写：双拼要清掉九键布局，否则 applyModeFromSettings 会先命中 nine
        ZgSettings.setInputLayout(this, "qwerty")
        // 选了双拼就是离开手写与语音，落盘以双拼为准
        handwritingLayout = false
        voiceLayout = false
        inputMode = target
        forceSplit = false
        resetSwitchingState()
        applyEngineMode()
        rebuildLayout("切换双拼")
        toast("已切到${target.label}")
    }

    /** 切布局、切语言或切双拼方案前统一清理旧组字、纠错探测、手写与预测状态；重排由调用方随后执行。 */
    private fun resetSwitchingState() {
        pendingSpace = null
        shiftState = ShiftState.OFF
        cancelCorrectionProbe()
        composition.clearAll()
        candidates = emptyList()
        predictions = emptyList()
        predictionsSuppressed = false
        resetHandwriting(refresh = false)
        clearPredictionContext()
        // 方案切换在跑时这几个动作会去等引擎锁（切换本来就要重建会话），跳过
        if (rimeModeReady) {
            rimeEngine?.clearPredictions()
            rimeEngine?.invalidatePredictions()
            resetRimeIfReady()
        }
        page = Page.LETTERS
    }

    /** 双拼处于开启状态：九键下不算双拼，英文/日语下看记着的中文 26 键方案。 */
    private fun doublePinyinActive(): Boolean =
        (if (chinese) inputMode else lastQwertyMode) in doublePinyinModes

    /** 当前生效的双拼方案，调用前先确认 [doublePinyinActive]。 */
    private fun activeDoublePinyin(): InputMode = if (chinese) inputMode else lastQwertyMode

    /**
     * 记着的双拼方案：`double_pinyin` 还是方案就用它（九键 / 手写 / 字形下也留着上次选的），
     * 已经被关成全拼时退回关掉那一刻记下的那一套。
     */
    private fun rememberedDoublePinyinCode(): String {
        val saved = ZgSettings.doublePinyin(this)
        return if (saved in ZgSettings.DOUBLE_PINYIN_SCHEMES) saved else ZgSettings.lastDoublePinyin(this)
    }

    /** 双拼方案的短名，工具菜单圆形入口取它的第一个字。 */
    private fun doublePinyinName(mode: InputMode): String = when (mode) {
        InputMode.ZIRANMA -> "自然码"
        InputMode.MICROSOFT -> "微软"
        else -> "小鹤"
    }

    /** 双拼方案与设置值互转，非双拼方案一律算全拼。 */
    private fun doublePinyinCode(mode: InputMode): String = when (mode) {
        InputMode.XIAOHE -> ZgSettings.DOUBLE_PINYIN_XIAOHE
        InputMode.ZIRANMA -> ZgSettings.DOUBLE_PINYIN_ZIRANMA
        InputMode.MICROSOFT -> ZgSettings.DOUBLE_PINYIN_MICROSOFT
        else -> ZgSettings.DOUBLE_PINYIN_NONE
    }

    /** 设置值转回输入方案，认不出的值按小鹤算。 */
    private fun doublePinyinMode(code: String): InputMode = when (code) {
        ZgSettings.DOUBLE_PINYIN_ZIRANMA -> InputMode.ZIRANMA
        ZgSettings.DOUBLE_PINYIN_MICROSOFT -> InputMode.MICROSOFT
        else -> InputMode.XIAOHE
    }

    private fun showLayoutMenu() {
        val current = when {
            japanese -> LayoutMenuView.LayoutChoice.JAPANESE
            cantonese -> LayoutMenuView.LayoutChoice.CANTONESE
            english -> LayoutMenuView.LayoutChoice.ENGLISH
            inputMode == InputMode.NINE -> LayoutMenuView.LayoutChoice.NINE
            inputMode == InputMode.STROKE -> LayoutMenuView.LayoutChoice.STROKE
            inputMode == InputMode.CANGJIE -> LayoutMenuView.LayoutChoice.CANGJIE
            inputMode == InputMode.ZHUYIN -> LayoutMenuView.LayoutChoice.ZHUYIN
            inputMode == InputMode.HANDWRITING -> LayoutMenuView.LayoutChoice.HANDWRITING
            inputMode == InputMode.VOICE -> LayoutMenuView.LayoutChoice.VOICE
            else -> LayoutMenuView.LayoutChoice.QWERTY
        }
        // 笔画、注音、手写与语音没有分体排布
        // 九键与笔画也有分体形态（一半数字键盘、一半九格），注音、手写与语音不分体
        val splitEnabled = ZgSettings.splitEnabled(this) &&
            inputMode != InputMode.ZHUYIN && inputMode != InputMode.HANDWRITING && inputMode != InputMode.VOICE
        togglePanel(PANEL_LAYOUT, "键盘选择") {
            LayoutMenuView(
                this,
                currentSkin(),
                current,
                splitEnabled,
                allowSplit = !isFloatingMode() && !isOneHandedMode() &&
                    inputMode != InputMode.HANDWRITING && inputMode != InputMode.VOICE,
                onSelect = { choice ->
                    panelHost.hide(animated = false)
                    selectKeyboardLayout(choice)
                },
                onSplitChange = { enabled ->
                    panelHost.hide(animated = false)
                    setSplitLayout(enabled)
                },
            )
        }
    }

    /** 请求只属于发起时的输入框和键盘。下载期间继续打字，完成后由用户再次选择。 */
    private fun waitForLanguage(target: Language, select: () -> Unit): Boolean {
        languageDownloadJob?.cancel()
        if (LanguagePackDownloads.available(this, target.code)) return false
        val original = language
        val mode = inputMode
        val keyAt = lastKeyAt
        val connection = targetInputConnection()
        toast("正在下载${target.displayName}词库，可继续使用当前键盘")
        languageDownloadJob = scope.launch {
            if (!LanguagePackDownloads.ensure(this@ZheGuangImeService, target.code)) {
                toast("语言包下载失败，请检查网络和存储空间后重试")
            } else if (inputViewShown && original == language && mode == inputMode &&
                connection === targetInputConnection() && keyAt == lastKeyAt && composition.isEmpty
            ) {
                select()
            } else {
                toast("${target.displayName}词库已就绪，请重新选择键盘")
            }
        }
        return true
    }

    private fun selectKeyboardLayout(choice: LayoutMenuView.LayoutChoice) {
        languageDownloadJob?.cancel()
        val target = when (choice) {
            LayoutMenuView.LayoutChoice.JAPANESE -> Language.JAPANESE
            LayoutMenuView.LayoutChoice.CANTONESE -> Language.CANTONESE
            else -> null
        }
        if (target != null && waitForLanguage(target) { selectKeyboardLayout(choice) }) return
        // 换键盘时把大写状态复位：九键与字形布局没有 Shift 键，带着 ONCE/LOCK 过去会让字母直接上屏
        shiftState = ShiftState.OFF
        backspaceDemote.reset()
        recallDemoteWord = null
        when (choice) {
            LayoutMenuView.LayoutChoice.NINE -> {
                handwritingLayout = false
                voiceLayout = false
                // 只记 26 键拼音方案：字形布局由 lastShapeLayout 记，手写不是 26 键方案
                if (chinese && inputMode in qwertyPinyinModes) {
                    lastQwertyMode = inputMode
                }
                languageFromNine = false
                inputMode = InputMode.NINE
                lastShapeLayout = null
                language = Language.CHINESE
                enableLanguage(Language.CHINESE)
                forceSplit = false
            }

            LayoutMenuView.LayoutChoice.QWERTY -> {
                handwritingLayout = false
                voiceLayout = false
                // 从九键或英文/日语全键回来都恢复上次用的 26 键方案，别退成全拼
                inputMode = lastQwertyMode
                lastShapeLayout = null
                language = Language.CHINESE
                enableLanguage(Language.CHINESE)
                languageFromNine = false
                forceSplit = false
            }

            LayoutMenuView.LayoutChoice.STROKE,
            LayoutMenuView.LayoutChoice.CANGJIE,
            LayoutMenuView.LayoutChoice.ZHUYIN,
            -> {
                handwritingLayout = false
                voiceLayout = false
                val mode = when (choice) {
                    LayoutMenuView.LayoutChoice.STROKE -> InputMode.STROKE
                    LayoutMenuView.LayoutChoice.CANGJIE -> InputMode.CANGJIE
                    else -> InputMode.ZHUYIN
                }
                inputMode = mode
                lastShapeLayout = shapeLayoutCode(mode)
                language = Language.CHINESE
                enableLanguage(Language.CHINESE)
                languageFromNine = false
                forceSplit = false
            }

            LayoutMenuView.LayoutChoice.HANDWRITING -> {
                // 进手写前记下用的中文方案，手写下 rime 会话留在它上面
                if (chinese && inputMode != InputMode.HANDWRITING && inputMode != InputMode.VOICE) {
                    handwritingReturnMode = inputMode
                }
                handwritingLayout = true
                voiceLayout = false
                inputMode = InputMode.HANDWRITING
                lastShapeLayout = null
                language = Language.CHINESE
                enableLanguage(Language.CHINESE)
                languageFromNine = false
                forceSplit = false
                runCatching {
                    HandwritingEngine.warmup(
                        this,
                        dev.yunluo.zheguang.core.HandwritingEngineMode.of(ZgSettings.handwritingEngineMode(this)),
                    )
                }
            }

            LayoutMenuView.LayoutChoice.VOICE -> {
                if (chinese && inputMode != InputMode.HANDWRITING && inputMode != InputMode.VOICE) {
                    voiceReturnMode = inputMode
                }
                voiceLayout = true
                handwritingLayout = false
                inputMode = InputMode.VOICE
                lastShapeLayout = null
                language = Language.CHINESE
                enableLanguage(Language.CHINESE)
                languageFromNine = false
                forceSplit = false
                warmupSpeechEngine()
            }

            LayoutMenuView.LayoutChoice.ENGLISH -> {
                voiceLayout = false
                rememberSourceLayout()
                inputMode = InputMode.FULL
                language = Language.ENGLISH
                enableLanguage(Language.ENGLISH)
            }

            LayoutMenuView.LayoutChoice.JAPANESE -> {
                voiceLayout = false
                rememberSourceLayout()
                inputMode = InputMode.FULL
                language = Language.JAPANESE
                enableLanguage(Language.JAPANESE)
            }

            LayoutMenuView.LayoutChoice.CANTONESE -> {
                voiceLayout = false
                rememberSourceLayout()
                inputMode = InputMode.FULL
                language = Language.CANTONESE
                enableLanguage(Language.CANTONESE)
            }
        }
        forceSplit = false
        resetSwitchingState()
        if (choice == LayoutMenuView.LayoutChoice.JAPANESE || choice == LayoutMenuView.LayoutChoice.CANTONESE) {
            syncOptionalAssets()
        }
        applyEngineMode()
        if (english) warmUpEnglishDictionary()
        if (activeFieldDecision.transientLanguage == TransientLanguage.NONE) {
            if (!learningDisabled) {
                loadAppLanguageMemory().remember(currentInputEditorInfo?.packageName, language.code)
                appLanguageMemoryDirty = true
                appLanguageMemoryRevision++
                schedulePairFlush()
            }
            if (activeFieldDecision.isCodeOrTerminal) {
                transientLanguageActive = true
            } else {
                transientLanguageActive = false
                userGlobalLanguage = language
            }
        }
        persistMode()
        maybeAutoCapitalizeEnglish(rebuild = false)
        rebuildLayout()
    }

    /** 从中文切去英文/日语前记下来源布局，切回中文时据此回到九键或原来的 26 键方案。 */
    private fun rememberSourceLayout() {
        if (!chinese) return
        languageFromNine = inputMode == InputMode.NINE
        // 字形布局记在 lastShapeLayout 里，切回来仍按它
        if (inputMode in shapeModes) lastShapeLayout = shapeLayoutCode(inputMode)
        // 手写记在 handwritingLayout 里，别让它顶掉 26 键方案
        if (inputMode in qwertyPinyinModes) lastQwertyMode = inputMode
    }

    /**
     * 分体开关。
     *
     * 九键 / 笔画也有分体形态（一半数字键盘、一半九格），所以打开时就地重排，不再切回 26 键；
     * 注音 / 手写不分体，切过去时不把 `split_enabled` 写成关——那是用户在 26 键上的选择。
     */
    private fun setSplitLayout(enabled: Boolean) {
        ZgSettings.setSplitEnabled(this, enabled)
        forceSplit = false
        composition.clearAll()
        candidates = emptyList()
        page = Page.LETTERS
        rebuildLayout()
    }

    /**
     * 九格式键盘（九键 / 笔画）当前该用的分体形态；不在分体或不是这类布局时 null。
     *
     * 分体跟「分离键盘」开关与折叠姿态走，与 26 键同一个口径；数字半边在哪边看 prefs。
     */
    private fun nineSplitForm(
        posture: DevicePosture,
        width: Int,
        density: Float,
        floating: Boolean,
        oneHanded: Boolean = false,
    ): NineSplit? {
        if (page != Page.LETTERS || floating || oneHanded) return null
        if (inputMode != InputMode.NINE && !(shapeInput && inputMode == InputMode.STROKE)) return null
        if (!ZgSettings.splitEnabled(this) && !forceSplit) return null
        val target = if (forceSplit) DevicePosture.EXPANDED_FLAT else posture
        if (!KeyboardMetricsCalculator.shouldSplit(target, width, density)) return null
        return NineSplit(ZgSettings.nineSplitNumbersLeft(this))
    }

    /** 九格式分体形态里中缝那颗键：数字键盘与九格左右互换，记进 prefs。 */
    private fun toggleNineSplitSide() {
        ZgSettings.setNineSplitNumbersLeft(this, !ZgSettings.nineSplitNumbersLeft(this))
        rebuildLayout("九键分体换边")
        toast(if (ZgSettings.nineSplitNumbersLeft(this)) "数字键盘在左" else "数字键盘在右")
    }

    /** 只在主线程读键盘状态并发布结果。等待期间输入仍留在 composition，完成时按最新整串取候选。 */
    private fun applyEngineMode(retry: Boolean = true) {
        if (strokeMode) warmStrokeEngineAsync()
        val engine = rimeEngine ?: return
        // 英文复用已有中文会话，冷启动时提前准备切回中文要用的方案。
        if (english && (rimeModeReady || pendingSchemaId != null)) return
        val id = when {
            japanese -> "jaroomaji"
            cantonese -> cantoneseSchemaId
            english && languageFromNine -> rimeSchemaId(InputMode.NINE)
            else -> rimeSchemaId(inputMode)
        }
        if (rimeModeReady && engine.isSessionAlive && id == appliedSchemaId) return
        if (id == pendingSchemaId && rimeSchemaJob?.isActive == true) return
        cancelRimeSchemaSwitch()
        pendingSchemaId = id
        rimeSchemaJob = scope.launch {
            val ready = withContext(Dispatchers.IO) {
                rimeSchemaMutex.withLock {
                    // nativeSelectSchema 无法中途取消。等前一个请求释放锁后再检查一次。
                    currentCoroutineContext().ensureActive()
                    runCatching {
                        val selected = engine.switchSchema(id)
                        if (selected && (id == "jaroomaji" || id == cantoneseSchemaId)) {
                            engine.setOption("ascii_mode", false)
                        }
                        selected
                    }.getOrElse {
                        Log.w(TAG, "switch schema $id failed", it)
                        false
                    }
                }
            }
            // 被更新请求取消的任务无法从 withContext 回到这里。
            if (rimeEngine !== engine || pendingSchemaId != id) return@launch
            pendingSchemaId = null
            appliedSchemaId = id.takeIf { ready }
            rimeModeReady = ready
            ZgTrace.on("rime") { "schema=$id ready=$ready" }
            if (!ready) {
                Log.w(TAG, "rime schema $id unavailable")
                if (retry) {
                    delay(250L)
                    applyEngineMode(retry = false)
                } else {
                    pendingSpace = null
                    toast("输入方案加载失败，请重新切换键盘")
                }
                return@launch
            }
            correctedCacheKey = ""
            if (::keyboardView.isInitialized && (!composition.isEmpty || predictions.isEmpty())) {
                updateCandidates()
            }
            finishPendingSpace()
            warmSecondaryTables()
            prefetchRimeSchema()
            if (withContext(Dispatchers.IO) { engine.needsPhraseTableSync(id) }) userDictDirty = true
            if (userDictDirty) scheduleUserDictSync()
        }
    }

    private fun cancelRimeSchemaSwitch() {
        rimeSchemaJob?.cancel()
        pendingSchemaId = null
        rimeModeReady = false
        appliedSchemaId = null
    }

    private fun applyModeFromSettings(): Boolean {
        val previous = inputMode
        val previousLanguage = language
        val previousWordMode = englishWordMode
        enabledLanguages = ZgSettings.enabledLanguages(this)
        languageSwitchMode = ZgSettings.languageSwitchMode(this)
        languagePair = ZgSettings.languagePair(this)
        val savedLanguage = ZgSettings.inputLanguage(this)
        language = Language.entries.firstOrNull { it.code == savedLanguage } ?: Language.CHINESE
        // 恢复设置或迁移后可能只剩语言偏好，先用能离线输入的键盘，避免进入空方案。
        if (language.code !in enabledLanguages || !LanguagePackDownloads.available(this, language.code)) {
            language = Language.entries.firstOrNull {
                it.code in enabledLanguages && LanguagePackDownloads.available(this, it.code)
            } ?: Language.CHINESE
            enableLanguage(language)
            ZgSettings.setInputLanguage(this, language.code)
        }
        englishWordMode = ZgSettings.englishWordMode(this)
        val layout = ZgSettings.inputLayout(this)
        val scheme = ZgSettings.doublePinyin(this)
        val shapeMode = shapeModeOf(layout)
        lastShapeLayout = shapeMode?.let { shapeLayoutCode(it) }
        handwritingLayout = layout == ZgSettingsKeys.LAYOUT_HANDWRITING
        voiceLayout = layout == ZgSettingsKeys.LAYOUT_VOICE
        inputMode = when {
            shapeMode != null -> shapeMode
            handwritingLayout -> InputMode.HANDWRITING
            voiceLayout -> InputMode.VOICE
            layout == ZgSettingsKeys.LAYOUT_NINE -> InputMode.NINE
            scheme == "xiaohe" -> InputMode.XIAOHE
            scheme == "ziranma" -> InputMode.ZIRANMA
            scheme == "microsoft" -> InputMode.MICROSOFT
            else -> InputMode.FULL
        }
        // 实体键盘打的是字母，九键方案按 26 键的同一套拼音走
        hardwareFromNine = hardwareBar && inputMode == InputMode.NINE
        if (hardwareFromNine) {
            inputMode = when (scheme) {
                "xiaohe" -> InputMode.XIAOHE
                "ziranma" -> InputMode.ZIRANMA
                "microsoft" -> InputMode.MICROSOFT
                else -> InputMode.FULL
            }
        }
        // 用户真正选的 26 键方案；英文/日语下的 FULL 只是占位，不能覆盖它
        lastQwertyMode = when (scheme) {
            "xiaohe" -> InputMode.XIAOHE
            "ziranma" -> InputMode.ZIRANMA
            "microsoft" -> InputMode.MICROSOFT
            else -> InputMode.FULL
        }
        // 实体键盘打不出笔画、注音、手写与语音，同样临时走 26 键拼音，存设置时仍写对应布局
        if (hardwareBar && (inputMode in shapeModes || inputMode == InputMode.HANDWRITING || inputMode == InputMode.VOICE)) {
            inputMode = lastQwertyMode
        }
        // 手写与语音键盘只在中文下出现，英文用 26 键打字（日语在下面统一换成全拼占位）
        if (!chinese && (inputMode == InputMode.HANDWRITING || inputMode == InputMode.VOICE)) inputMode = lastQwertyMode
        // 九键用户停在英文/日语/粤语时用 26 键打字，切回中文再回九键
        languageFromNine = !chineseLike && inputMode == InputMode.NINE
        if (languageFromNine) inputMode = lastQwertyMode
        // 日语与粤拼都用 26 键全拼占位，方案由 applyEngineMode 按语言切
        if (japanese || cantonese) inputMode = InputMode.FULL
        // 手写/语音下 rime 会话留在最近用的那个中文方案上，联想与拼写反查还要用
        if (chinese && inputMode != InputMode.HANDWRITING && inputMode != InputMode.VOICE) {
            handwritingReturnMode = inputMode
            voiceReturnMode = inputMode
        }
        applyEngineMode()
        if (english) warmUpEnglishDictionary()
        if (ZgSettings.keyboardHandwriting(this)) {
            runCatching {
                HandwritingEngine.warmup(
                    this,
                    dev.yunluo.zheguang.core.HandwritingEngineMode.of(ZgSettings.handwritingEngineMode(this)),
                )
            }
        }
        // 皮肤与配色跟语言/输入方式无关，这里不清缓存：清了会当场重解背景图与字体，切语言卡一下
        fuzzyReadingIds = RimeBoot.fuzzyIds(this)
        quickPhrasesCache = null
        effectConfigCache = null
        syncFuzzySchema()
        syncGrammarModel()
        syncOptionalAssets()
        applyTouchSettings()
        if (language != previousLanguage) clearPredictionContext()
        return inputMode != previous || language != previousLanguage || englishWordMode != previousWordMode
    }

    /**
     * 触摸手势用的设置：快捷标点触发距离、移动光标的方式、退格连删速度与左滑功能、退格上滑清空。
     *
     * 键盘视图还没建出来时 setup 是空跑，所以 [onCreateInputView] 建完视图也要再调一次。
     */
    private fun applyTouchSettings() {
        val flickRatio = ZgSettings.quickPunctuationFlickRatio(this)
        val spaceVoice = ZgSettings.voiceSpaceLongPress(this)
        val kbHandwriting = ZgSettings.keyboardHandwriting(this)
        val glideTyping = ZgSettings.glideTyping(this)
        if (::gestureController.isInitialized) {
            gestureController.flickRatio = flickRatio
            gestureController.cursorMoveMode = ZgSettings.cursorMoveMode(this)
            gestureController.spaceVoiceEnabled = spaceVoice
            gestureController.swipeGesturesEnabled = !kbHandwriting && !glideTyping
            gestureController.glideTypingEnabled = glideTypingActive
            gestureController.glideNineKeyMode = inputMode == InputMode.NINE
        }
        if (!::keyboardView.isInitialized) return
        keyboardView.spaceVoiceBadgeEnabled = spaceVoice
        keyboardView.backspaceRepeatIntervalMs = ZgSettings.backspaceRepeatIntervalMs(this).toLong()
        keyboardView.backspaceContinuousDelete = ZgSettings.backspaceContinuousDelete(this)
        keyboardView.backspaceClearPreeditEnabled = !kbHandwriting && ZgSettings.backspaceClearPreedit(this)
        keyboardView.backspaceFastDeleteEnabled = !kbHandwriting && ZgSettings.backspaceFastDelete(this)
        keyboardView.backspaceQuickClear = !kbHandwriting && ZgSettings.quickClearInputEnabled(this)
        keyboardView.quickClearRatio = flickRatio
    }

    /** 语言列表里有没有勾日语。 */
    private fun japaneseEnabled(): Boolean =
        ZgSettings.LANGUAGE_JAPANESE in ZgSettings.enabledLanguages(this) &&
            LanguagePackDownloads.available(this, ZgSettings.LANGUAGE_JAPANESE)

    /** 语言列表里有没有勾粤语。 */
    private fun cantoneseEnabled(): Boolean =
        ZgSettings.LANGUAGE_CANTONESE in ZgSettings.enabledLanguages(this) &&
            LanguagePackDownloads.available(this, ZgSettings.LANGUAGE_CANTONESE)

    /** 粤拼方案在 rime 里的 id；方案文件来自可选资源包。 */
    private val cantoneseSchemaId = "zheguang_jyutping"

    /**
     * 销毁旧引擎并在后台重建。
     *
     * [cancelRimeSchemaSwitch] 只能取消挂起态的协程，无法打断正在执行的 native `switchSchema`；
     * 先在后台通过 [rimeSchemaMutex] 等方案切换彻底退出，再销毁旧引擎并拉起新实例。
     */
    private fun reloadRimeEngine(resetRuntime: Boolean = false) {
        val old = rimeEngine ?: return
        cancelRimeSchemaSwitch()
        rimeEngine = null
        userDictSyncStamp.incrementAndGet()
        userDictDirty = true
        startRimeEngine(replacing = old, resetRuntime = resetRuntime)
    }

    /** 可选语法模型切换、下载完成或删除后：后台卸载旧 mmap、重写方案补丁并热重建引擎。 */
    private fun syncGrammarModel() {
        if (rimeEngine == null) return
        val wanted = RimeBoot.grammarSignature(this)
        if (wanted == rimeGrammarSignature) return
        grammarReloadJob?.cancel()
        grammarReloadJob = scope.launch {
            delay(GRAMMAR_RELOAD_DELAY_MS)
            val latest = RimeBoot.grammarSignature(this@ZheGuangImeService)
            if (latest == rimeGrammarSignature) return@launch
            reloadRimeEngine(resetRuntime = true)
        }
    }

    /** 可选方案包按需铺：勾选状态变了就把引擎重造一次，补拷资源并重新部署。 */
    private fun syncOptionalAssets() {
        if (rimeEngine == null) return
        if (japaneseEnabled() == rimeJapaneseLoaded && cantoneseEnabled() == rimeCantoneseLoaded) return
        reloadRimeEngine()
    }

    /**
     * 模糊音或简拼设置变动后，后台重写方案补丁并重新部署。
     *
     * 部署会占住 rime 的全局锁，主线程只做判断；先把引用摘掉再关旧引擎、部署，输入路径不会去碰正在部署的实例。
     */
    private fun syncFuzzySchema() {
        if (rimeEngine == null) return
        if (RimeBoot.fuzzyIds(this) == rimeFuzzyRules &&
            RimeBoot.abbrevConfig(this) == rimeAbbrevConfig
        ) {
            return
        }
        if (fuzzyReloadJob?.isActive == true) return
        fuzzyReloadJob = scope.launch {
            // 开关是连着点的，等手停下来再部署，只装最后一份
            delay(FUZZY_RELOAD_DELAY_MS)
            val wantedFuzzy = RimeBoot.fuzzyIds(this@ZheGuangImeService)
            val wantedAbbrev = RimeBoot.abbrevConfig(this@ZheGuangImeService)
            if (wantedFuzzy == rimeFuzzyRules && wantedAbbrev == rimeAbbrevConfig) return@launch
            reloadRimeEngine()
        }
    }

    private fun enableLanguage(target: Language) {
        if (target.code in enabledLanguages) return
        enabledLanguages = enabledLanguages + target.code
        ZgSettings.setEnabledLanguages(this, enabledLanguages)
        languagePair = ZgSettings.languagePair(this)
    }

    /** 语言键：按当前切换方式选择下一种语言。 */
    private fun cycleLanguage() {
        val available = Language.entries.filter { it.code in enabledLanguages }
        if (available.size <= 1) {
            toast("请先在设置里启用更多语言")
            return
        }
        val next = if (languageSwitchMode == ZgSettings.LANGUAGE_SWITCH_PAIR) {
            val pair = languagePair.mapNotNull { code -> available.firstOrNull { it.code == code } }
            if (pair.size >= 2) {
                if (language == pair[0]) pair[1] else pair[0]
            } else {
                val index = available.indexOf(language)
                if (index < 0) available.first() else available[(index + 1) % available.size]
            }
        } else {
            val index = available.indexOf(language)
            if (index < 0) available.first() else available[(index + 1) % available.size]
        }
        switchLanguage(next)
    }

    /** 切到指定语言，并同步输入模式、引擎与键盘布局。 */
    private fun switchLanguage(next: Language) {
        languageDownloadJob?.cancel()
        if (next.code !in enabledLanguages || next == language) {
            dismissLanguagePicker(animated = false)
            return
        }
        dismissLanguagePicker(animated = false)
        if (waitForLanguage(next) { switchLanguage(next) }) return
        // 正在打的编码按原文上屏，切语言不该把这串字丢掉
        if (!composition.isEmpty) commitRawInput()
        backspaceDemote.reset()
        recallDemoteWord = null
        val wasNine = inputMode == InputMode.NINE
        val wasHandwriting = inputMode == InputMode.HANDWRITING
        val wasVoice = inputMode == InputMode.VOICE
        language = next
        when {
            // 日语与粤拼都用 26 键全键打字，方案由 applyEngineMode 按语言切
            next == Language.JAPANESE || next == Language.CANTONESE -> {
                if (wasNine) languageFromNine = true
                inputMode = InputMode.FULL
            }
            wasNine && next == Language.ENGLISH -> {
                languageFromNine = true
                inputMode = lastQwertyMode.takeIf { it != InputMode.NINE } ?: InputMode.FULL
            }
            // 手写/语音切到英文：临时用 26 键打字，切回中文再回去
            (wasHandwriting || wasVoice) && next == Language.ENGLISH ->
                inputMode = lastQwertyMode.takeIf { it != InputMode.NINE } ?: InputMode.FULL
            // 字形输入切到英文：同样临时用 26 键打字，字形布局记进 lastShapeLayout，切回中文再回去
            inputMode in shapeModes && next == Language.ENGLISH -> {
                lastShapeLayout = shapeLayoutCode(inputMode)
                inputMode = lastQwertyMode.takeIf { it != InputMode.NINE } ?: InputMode.FULL
            }
            !wasNine && next == Language.CHINESE && languageFromNine && !hardwareBar -> {
                languageFromNine = false
                inputMode = InputMode.NINE
            }
            // 从日语/英文回来：用户选的是手写/语音就回去，是字形布局就回字形布局，
            // 否则恢复用户选的 26 键方案，别退成占位全拼、也别把字形布局与手写冲掉
            !wasNine && next == Language.CHINESE -> {
                // 接着实体键盘时打不出字形码也写不了字，仍按 26 键拼音走，等换回屏幕键盘再还原
                inputMode = when {
                    hardwareBar -> lastQwertyMode.takeIf { it != InputMode.NINE } ?: InputMode.FULL
                    handwritingLayout -> InputMode.HANDWRITING
                    voiceLayout -> InputMode.VOICE
                    else -> shapeModeOf(ZgSettings.inputLayout(this))
                        ?: lastShapeLayout?.let(::shapeModeOf)
                        ?: (lastQwertyMode.takeIf { it != InputMode.NINE } ?: InputMode.FULL)
                }
            }
        }
        resetSwitchingState()
        if (next == Language.JAPANESE || next == Language.CANTONESE) syncOptionalAssets()
        applyEngineMode()
        if (english) warmUpEnglishDictionary()
        if (activeFieldDecision.transientLanguage == TransientLanguage.NONE) {
            if (!learningDisabled) {
                loadAppLanguageMemory().remember(currentInputEditorInfo?.packageName, next.code)
                appLanguageMemoryDirty = true
                appLanguageMemoryRevision++
                schedulePairFlush()
            }
            if (activeFieldDecision.isCodeOrTerminal) {
                // 代码/终端内手动切语言仅记住该应用，不覆盖全局语言偏好
                transientLanguageActive = true
            } else {
                transientLanguageActive = false
                userGlobalLanguage = next
            }
        }
        persistMode()
        maybeAutoCapitalizeEnglish(rebuild = false)
        rebuildLayout("切换语言")
        if (voiceMode) warmupSpeechEngine()
    }

    /** 字段策略临时切语言（如密码/URL/数字/代码框或应用记忆）：不改写用户全局语言设置。 */
    private fun applyTransientOrFieldLanguage(target: Language) {
        if (target == language) return
        val wasNine = inputMode == InputMode.NINE
        val wasHandwriting = inputMode == InputMode.HANDWRITING
        val wasVoice = inputMode == InputMode.VOICE
        language = target
        when {
            target == Language.JAPANESE || target == Language.CANTONESE -> {
                if (wasNine) languageFromNine = true
                inputMode = InputMode.FULL
            }
            target == Language.ENGLISH && (wasNine || wasHandwriting || wasVoice || inputMode in shapeModes) -> {
                if (wasNine) languageFromNine = true
                if (inputMode in shapeModes) lastShapeLayout = shapeLayoutCode(inputMode)
                inputMode = lastQwertyMode.takeIf { it != InputMode.NINE } ?: InputMode.FULL
            }
            target == Language.CHINESE && !wasNine && languageFromNine && !hardwareBar -> {
                languageFromNine = false
                inputMode = InputMode.NINE
            }
        }
        applyEngineMode()
        if (english) warmUpEnglishDictionary()
    }

    /** 按语言代码切换，供语言滑块使用。 */
    private fun switchLanguageByCode(code: String) {
        val target = Language.entries.firstOrNull { it.code == code } ?: return
        switchLanguage(target)
    }

    /** 语言键的显示文字：全部循环显示当前语言，双语言循环显示选定的两种语言。 */
    private fun languageKeyLabel(): String {
        if (languageSwitchMode != ZgSettings.LANGUAGE_SWITCH_PAIR) return language.singleLabel
        val pair = languagePair.mapNotNull { code -> Language.entries.firstOrNull { it.code == code } }
        if (pair.size >= 2) {
            // 当前语言不在双语言组合里时，显示它自己的标签
            if (pair.none { it == language }) return language.pairLabel
            return pair.joinToString("/") { it.pairLabel }
        }
        return language.singleLabel
    }

    /** 长按语言键时在键上方打开语言滑块。 */
    private fun showLanguagePicker(anchor: KeyRect) {
        if (!::languagePicker.isInitialized) return
        // 自动填充气泡是远端 surface，会浮在选择器上面，先藏起来
        if (::candidateBar.isInitialized) candidateBar.hideInline()
        val items = Language.entries
            .filter { it.code in enabledLanguages }
            .map { LanguagePickerView.Item(it.code, it.displayName, it.singleLabel) }
        if (items.isEmpty()) return
        // 双语言循环时从组合外的第一种语言起步，长按后可以直接选到额外语言
        val pickerSelection = if (languageSwitchMode == ZgSettings.LANGUAGE_SWITCH_PAIR) {
            items.firstOrNull { it.code !in languagePair }?.code ?: language.code
        } else {
            language.code
        }
        languagePicker.bind(items, pickerSelection, currentSkin())
        val width = languagePicker.desiredWidth()
        val height = languagePicker.desiredHeight(items.size)
        val rootWidth = root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val surfaceLeft = (surface.layoutParams as FrameLayout.LayoutParams).leftMargin
        val centerX = surfaceLeft + anchor.left + anchor.width / 2f
        val margin = (8f * resources.displayMetrics.density).toInt()
        languagePickerLeft = (centerX - width / 2f).toInt()
            .coerceIn(margin, (rootWidth - width - margin).coerceAtLeast(margin))
        val gap = (6f * resources.displayMetrics.density).toInt()
        languagePickerTop = (panelTopMargin + anchor.top - height - gap).toInt()
            .coerceAtLeast(panelTopMargin + margin)
        (languagePicker.layoutParams as FrameLayout.LayoutParams).apply {
            this.width = width
            this.height = height
            leftMargin = languagePickerLeft
            topMargin = languagePickerTop
        }
        languagePicker.visibility = View.VISIBLE
        languagePicker.requestLayout()
        languagePicker.bringToFront()
        languagePicker.showAnimated()
        if (::panelHost.isInitialized) panelHost.hide(animated = false)
        feedback.longPress(currentPosture(), keyboardView)
    }

    /** 让滑块跟随手指上下选择语言。 */
    private fun dragLanguagePicker(x: Float, y: Float) {
        if (!::languagePicker.isInitialized || languagePicker.visibility != View.VISIBLE) return
        languagePicker.updateSelectionAt(y + panelTopMargin - languagePickerTop)
    }

    /** 抬手确认滑块里选中的语言。 */
    private fun commitLanguagePicker() {
        if (!::languagePicker.isInitialized || languagePicker.visibility != View.VISIBLE) return
        val code = languagePicker.selectedCode()
        if (code == null) {
            dismissLanguagePicker(animated = false)
            if (inlineChips.isNotEmpty()) updateCandidates()
            return
        }
        switchLanguageByCode(code)
    }

    /** 收起语言滑块。 */
    private fun dismissLanguagePicker(animated: Boolean) {
        if (::languagePicker.isInitialized) languagePicker.dismiss(animated)
    }

    /** 长按英文逗号键在字母模式与单词模式之间切换。 */
    private fun toggleEnglishWordMode() {
        if (!english) return
        if (!composition.isEmpty) commitRawInput()
        englishWordMode = !englishWordMode
        ZgSettings.setEnglishWordMode(this, englishWordMode)
        feedback.longPress(currentPosture(), keyboardView)
        rebuildLayout("英文单词模式")
        toast(if (englishWordMode) "单词模式" else "字母模式")
    }

    private fun persistMode() {
        val persistedLangCode = if (transientLanguageActive) userGlobalLanguage.code else language.code
        // 手写布局在英文/日语与实体键盘期间只是临时换成 26 键，落盘仍然写手写
        if (handwritingLayout) {
            ZgSettings.setInputLayout(this, ZgSettingsKeys.LAYOUT_HANDWRITING)
            ZgSettings.setInputLanguage(this, persistedLangCode)
            return
        }
        if (voiceLayout) {
            ZgSettings.setInputLayout(this, ZgSettingsKeys.LAYOUT_VOICE)
            ZgSettings.setInputLanguage(this, persistedLangCode)
            return
        }
        val nine = inputMode == InputMode.NINE || hardwareFromNine || (!chinese && languageFromNine)
        // 英文/日语与实体键盘下 inputMode 只是占位或临时方案，字形布局仍按用户选的那套落盘
        val shape = shapeLayoutCode(inputMode) ?: lastShapeLayout
        ZgSettings.setInputLayout(
            this,
            shape ?: if (nine) ZgSettingsKeys.LAYOUT_NINE else ZgSettingsKeys.LAYOUT_QWERTY,
        )
        ZgSettings.setInputLanguage(this, persistedLangCode)
        // 字形方案不是双拼，别用它覆盖记着的双拼方案
        if (shape != null) return
        // 英文/日语下 inputMode 只是占位，别用它覆盖用户选的双拼方案
        if (!chinese) return
        // 九键 / 手写同样不是 26 键方案：双拼要跨布局记忆，切回去还是原来那套
        if (inputMode !in qwertyPinyinModes) return
        ZgSettings.setDoublePinyin(this, doublePinyinCode(inputMode))
    }

    private fun cachedEffectConfig(): KeyboardEffectConfig {
        effectConfigCache?.let { return it }
        return ZgSettings.effectConfig(this).also { effectConfigCache = it }
    }

    private fun applySkinToViews(skin: KeyboardSkin) {
        // 工具条与候选栏直接压在背景图上，前景先按图里对应区域的明暗换一遍
        val adapted = if (skin === skinCache) adaptedSkin() else skin.adaptedToWallpaper(skinFaceWidthPx, skinFaceHeightPx)
        val embedded = embeddedSkinCache?.takeIf { embeddedSkinBase === adapted }
            ?: adapted.copy(
                keyboardBackground = 0x00000000,
                candidateBarBackground = 0x00000000,
                // 背景图铺满整块键盘（含候选栏），交给 surface 画
                backgroundImage = null,
            ).also {
                embeddedSkinBase = adapted
                embeddedSkinCache = it
            }
        keyboardView.stickerProvider = { KeyboardLookSkins.sticker(this@ZheGuangImeService, it) }
        // 墨迹跟键面文字同色，压在背景图上才看得清
        if (::handwritingPad.isInitialized) {
            handwritingPad.setInk(embedded.keyText, HANDWRITING_INK_WIDTH_DP * resources.displayMetrics.density)
            // 压暗层与墨迹跟键盘本体同一套圆角，别糊到圆角外面
            handwritingPad.setBoardCorners(
                skin.boardCornerRadiusDp * resources.displayMetrics.density,
                isFloatingMode(),
            )
        }
        if (skin !== lastStickerCheckedSkin) {
            lastStickerCheckedSkin = skin
            val stickerSignature = (
                skin.appearances.values.map { it.stickerFile } +
                    skin.toolbarIcons.values
                )
                .filter { it.isNotEmpty() }
                .sorted()
                .joinToString(",")
            if (stickerSignature != appliedStickerSignature) {
                appliedStickerSignature = stickerSignature
                keyboardView.clearStickerCache()
            }
        }
        keyboardView.setSkin(embedded)
        if (::voicePad.isInitialized) voicePad.applySkin(embedded)
        if (::voiceBanner.isInitialized) voiceBanner.applySkin(embedded)
        if (::translateBar.isInitialized) translateBar.applySkin(embedded)
        if (::clipboardSearchBar.isInitialized) {
            clipboardSearchBar.applySkin(embedded)
            if (clipboardSearchOpen) {
                clipboardSearchBar.renderResults(clipboardRepository.items)
            }
        }
        keyboardView.setEffectConfig(cachedEffectConfig())
        keyboardView.keyPreviewEnabled = ZgSettings.keyPreviewEnabled(this)
        candidateBar.setSkin(embedded)
        if (::oneHandedBar.isInitialized) oneHandedBar.applySkin(embedded)
        if (::deleteDialog.isInitialized) deleteDialog.setSkin(skin)
        if (::hardwareBarView.isInitialized) hardwareBarView.setSkin(skin)
        applyRootBackground(skin)
        if (::pressOverlay.isInitialized) {
            pressOverlay.color = pressOverlayColor(skin.keyPressed)
            pressOverlay.cornerRadius = skin.cornerRadiusDp * resources.displayMetrics.density
        }
    }

    private fun applyRootBackground(skin: KeyboardSkin) {
        val density = resources.displayMetrics.density
        val radius = skin.boardCornerRadiusDp * density
        // 悬浮键盘不贴屏幕底边，四个角都要圆
        val roundedBottom = isFloatingMode()
        surfaceRoundedBottom = roundedBottom
        val tokens = currentTokens()
        val existingDrawable = surface.background as? KeyboardSurfaceDrawable
        val surfaceUnchanged = existingDrawable != null &&
            lastRootSkin === skin &&
            lastRootRoundedBottom == roundedBottom &&
            lastRootRadius == radius
        if (!surfaceUnchanged) {
            val drawable = existingDrawable ?: KeyboardSurfaceDrawable()
            drawable.color = skin.keyboardBackground
            // 键盘背景描一圈按键描边色，浮在应用内容上时有淡淡的边界
            drawable.strokeColor = skin.keyStroke
            drawable.strokeWidth = 1f * density
            drawable.setCorners(radius, roundedBottom)
            drawable.image = skin.backgroundImage
            drawable.imageScale = skin.backgroundImageScale
            drawable.imageOffsetX = skin.backgroundImageOffsetX
            drawable.imageOffsetY = skin.backgroundImageOffsetY
            drawable.imageAlpha = skin.backgroundImageAlpha
            drawable.imageBlur = skin.backgroundImageBlur
            drawable.darken = skin.backgroundImageDarken
            if (surface.background !== drawable) surface.background = drawable
            drawable.invalidateSelf()
            // 候选栏是 surface 的子视图，不裁的话药丸会漏到顶部圆角外面
            surfaceCornerRadiusPx = radius
            surface.clipToOutline = radius > 0f
            surface.invalidateOutline()
        }
        val panelReady = ::panelHost.isInitialized
        // 面板跟键盘背景同一套圆角：悬浮键盘不贴屏幕底边，面板底部两个角也要圆
        if (panelReady && (!surfaceUnchanged || lastRootTokens !== tokens)) {
            panelHost.applyTheme(tokens, skin.boardCornerRadiusDp, roundedBottom, KeyboardFont.of(skin))
        }
        lastRootSkin = skin
        lastRootTokens = if (panelReady) tokens else null
        lastRootRoundedBottom = roundedBottom
        lastRootRadius = radius
    }

    private fun applyAppearance() {
        if (!::keyboardView.isInitialized) return
        val previousSkin = skinCache
        val previousDark = appliedDarkTheme
        invalidateThemeCache()
        val tokens = currentTokens()
        val skin = currentSkin()
        applySkinToViews(skin)
        if (::preeditView.isInitialized) applyPreeditColors(tokens)
        if (previousDark != null && previousDark != appliedDarkTheme &&
            ToolBarShortcuts.NIGHT in ZgSettings.toolBarTools(this)
        ) {
            rebuildLayout("切换深浅色")
        }
        // 配色真的变了才重建已经打开的面板/整页视图
        if (previousSkin != skin) rebuildThemedContent()
        updateCandidates()
    }

    /** 顶部两个圆角、底部直角的轮廓，给 `clipToOutline` 用；悬浮键盘四个角都圆。 */
    private val topCornerOutline = object : android.view.ViewOutlineProvider() {
        private val path = android.graphics.Path()
        private val rect = android.graphics.RectF()

        override fun getOutline(view: View, outline: android.graphics.Outline) {
            val radius = surfaceCornerRadiusPx
            if (radius <= 0f) {
                outline.setRect(0, 0, view.width, view.height)
                return
            }
            if (surfaceRoundedBottom) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
                return
            }
            path.reset()
            // 往下多画一个圆角高，让底部保持直角
            rect.set(0f, 0f, view.width.toFloat(), view.height + radius)
            path.addRoundRect(
                rect,
                floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f),
                android.graphics.Path.Direction.CW,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                outline.setPath(path)
            } else {
                @Suppress("DEPRECATION")
                outline.setConvexPath(path)
            }
        }
    }

    /** 按下高亮盖在键面之上，必须半透明，不然键面文字会被整块盖掉。 */
    private fun pressOverlayColor(pressed: Int): Int =
        (pressed and 0x00FFFFFF) or (PRESS_OVERLAY_ALPHA shl 24)

    /** 预编辑胶囊跟当前配色走，圆角与设置里的按键圆角同步。 */
    private fun applyPreeditColors(tokens: ThemeTokens) {
        val density = resources.displayMetrics.density
        val skin = currentSkin()
        if (lastPreeditView === preeditView &&
            lastPreeditTokens === tokens &&
            lastPreeditSkin === skin &&
            lastPreeditDensity == density &&
            preeditView.background is GradientDrawable
        ) {
            return
        }
        // 胶囊只有 28dp 高，圆角最多收到半高
        preeditCornerRadiusPx = (ZgSettings.keyCornerRadius(this) * density)
            .coerceIn(0f, PREEDIT_PILL_DP * density / 2f)
        preeditView.setTextColor(tokens.keyText)
        preeditView.caretColor = tokens.candidateHighlight
        preeditView.typeface = skin.typeface()
        preeditView.setTextSize(
            android.util.TypedValue.COMPLEX_UNIT_SP,
            16f * skin.fontScale,
        )
        preeditView.background = GradientDrawable().apply {
            cornerRadius = preeditCornerRadiusPx
            setColor((tokens.keyBackground and 0x00FFFFFF) or 0xFF000000.toInt())
            // 胶囊浮在应用内容上，不描边的话边界看不出来
            setStroke((1f * density).toInt(), tokens.keyStroke)
        }
        preeditView.invalidateOutline()
        if (::guessBubbleView.isInitialized) {
            guessBubbleView.applyStyle(tokens, skin, preeditCornerRadiusPx)
        }
        lastPreeditView = preeditView
        lastPreeditTokens = tokens
        lastPreeditSkin = skin
        lastPreeditDensity = density
    }

    private fun isDarkTheme(): Boolean = KeyboardPalettes.isDark(this)

    /** 当前配色：M3 方案，或经典玻璃皮肤对应的颜色。 */
    private fun currentTokens(): ThemeTokens {
        tokensCache?.let { return it }
        val tokens = KeyboardPalettes.tokens(this, isDarkTheme())
        tokensCache = tokens
        return tokens
    }

    private fun currentSkin(): KeyboardSkin {
        // 外观按「键盘布局 × 朝向」各存一套，换了布局或转了向就是另一份皮肤
        val scope = ZgSettings.appearanceScope(this)
        if (scope != skinScope) invalidateThemeCache()
        skinCache?.let { return it }
        val dark = isDarkTheme()
        val skin = KeyboardLookSkins.skin(this, dark)
        skinCache = skin
        skinScope = scope
        appliedDarkTheme = dark
        return skin
    }

    /** 直接画在背景图上的视图用的皮肤：前景按键盘面那块图的实际明暗换过。 */
    private fun adaptedSkin(): KeyboardSkin {
        val skin = currentSkin()
        adaptedSkinCache?.let { cached ->
            if (adaptedSkinBase === skin &&
                adaptedSkinWidth == skinFaceWidthPx &&
                adaptedSkinHeight == skinFaceHeightPx
            ) {
                return cached
            }
        }
        return skin.adaptedToWallpaper(skinFaceWidthPx, skinFaceHeightPx).also {
            adaptedSkinBase = skin
            adaptedSkinWidth = skinFaceWidthPx
            adaptedSkinHeight = skinFaceHeightPx
            adaptedSkinCache = it
        }
    }

    /** 清掉配色缓存，外观设置变了才需要。 */
    private fun invalidateThemeCache() {
        tokensCache = null
        skinCache = null
        adaptedSkinCache = null
        adaptedSkinBase = null
        adaptedSkinWidth = -1f
        adaptedSkinHeight = -1f
        embeddedSkinCache = null
        embeddedSkinBase = null
        effectConfigCache = null
        appliedDarkTheme = null
        lastStickerCheckedSkin = null
        lastRootSkin = null
        lastRootTokens = null
        lastRootRoundedBottom = null
        lastRootRadius = -1f
        lastPreeditTokens = null
        lastPreeditSkin = null
        lastPreeditDensity = -1f
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    /** 当天统计文件名用的日期，按分钟缓存，打字时不重复建日期格式。 */
    private fun todayStamp(): String {
        val now = SystemClock.uptimeMillis()
        // 日期跨过零点就作废缓存，缓存期内也不能把新一天的输入记到前一天
        val day = LocalDate.now().toEpochDay()
        if (statsDateStamp.isNotEmpty() && day == statsDateStampDay &&
            now - statsDateStampAt < STATS_DATE_CACHE_MS
        ) {
            return statsDateStamp
        }
        statsDateStamp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        statsDateStampAt = now
        statsDateStampDay = day
        return statsDateStamp
    }

    /** 当前是否启用盘古之白中英/数字自动空格（默认关闭，仅安全非隐私/非代码/非日语/非字形场景启用）。 */
    private fun panguAutoSpaceAllowed(): Boolean =
        ZgSettings.panguAutoSpaceEnabled(this) &&
            !privateInput &&
            !activeFieldDecision.disableAutoSpace &&
            !activeSceneProfile.preferAscii &&
            !japanese &&
            !shapeInput &&
            !(clipboardSearchOpen && clipboardSearchFocused)

    /** 按光标前后文规划盘古之白自动空格（含前边界、内部混排边界与后边界）。 */
    private fun planPanguAutoSpace(
        connection: InputConnection,
        inserting: String,
        includeAfter: Boolean = true,
    ): dev.yunluo.zheguang.core.AutoSpaceResult {
        if (!panguAutoSpaceAllowed() || inserting.isEmpty()) {
            return dev.yunluo.zheguang.core.AutoSpaceResult(inserting)
        }
        val before16 = runCatching { connection.getTextBeforeCursor(16, 0) }
            .getOrNull()?.toString().orEmpty()
        val after4 = if (includeAfter) {
            runCatching { connection.getTextAfterCursor(4, 0) }.getOrNull()?.toString().orEmpty()
        } else {
            ""
        }
        return AutoSpacing.plan(
            beforeCursor = before16,
            inserting = inserting,
            afterCursor = after4,
            enabled = true,
            sceneDisabled = activeFieldDecision.disableAutoSpace,
        )
    }

    /** 记一次按键，只统计打字用的键。 */
    private fun recordKey(spec: KeySpec) {
        // 隐私或无痕输入框、剪贴板搜索框里的按键不进统计
        if (statsSuppressed) return
        if (spec.action !in TYPING_ACTIONS) return
        val kind = when {
            spec.action == KeyAction.BACKSPACE -> KeyKind.DELETE
            isLetterKey(spec) -> KeyKind.LETTER
            else -> KeyKind.OTHER
        }
        val today = ZgSettings.typingTodayEnabled(this)
        val analysis = ZgSettings.typingAnalysisEnabled(this)
        if (!today && !analysis) return
        statsSession.key(spec.label, SystemClock.uptimeMillis(), kind, today, analysis)
        scheduleStatsFlush()
    }

    /** 记一次字母键的落点。 */
    private fun recordTouch(spec: KeySpec, fx: Float, fy: Float) {
        if (statsSuppressed) return
        if (!isLetterKey(spec)) return
        if (!ZgSettings.typingAnalysisEnabled(this)) return
        statsSession.touch(spec.label, fx, fy)
    }

    /** 输入字母或九键数字的键。 */
    private fun isLetterKey(spec: KeySpec): Boolean =
        spec.action == KeyAction.TEXT && spec.label.isNotBlank() && spec.label.all { it.isLetterOrDigit() }

    /** 记一次语音输入开始，锚定说话起始时刻以计算语音输入速度。 */
    private fun recordVoiceStart() {
        if (statsSuppressed || !ZgSettings.typingTodayEnabled(this)) {
            statsSession.voiceCancel()
            return
        }
        statsSession.voiceStart(SystemClock.uptimeMillis())
    }

    /** 记一次语音停录，提前锁定说话结束时刻避免识别或润色等待拉低语速。 */
    private fun recordVoiceStop() {
        statsSession.voiceStop(SystemClock.uptimeMillis())
    }

    /** 取消或作废未定稿的语音计时。 */
    private fun recordVoiceCancel() {
        statsSession.voiceCancel()
    }

    /** 记一次语音定稿上屏：计入字数、上屏次数与说话有效时长（不受单次打字长度上限截断）。 */
    private fun recordVoiceCommit(text: String, atMs: Long = SystemClock.uptimeMillis()) {
        if (statsSuppressed || text.isEmpty() || !ZgSettings.typingTodayEnabled(this)) {
            statsSession.voiceCancel()
            return
        }
        statsSession.voiceCommit(text, atMs, trackToday = true)
        scheduleStatsFlush()
    }

    /** 记一次上屏：剪贴板粘贴与快捷短语不计入统计，只有选词上屏才算进词频。 */
    private fun recordCommit(
        text: String,
        asWord: Boolean = false,
        source: CommitSource = CommitSource.TYPING,
    ) {
        if (source == CommitSource.CLIPBOARD_PASTE || source == CommitSource.QUICK_PHRASE) {
            statsSession.commit(text, SystemClock.uptimeMillis(), trackWord = false, trackToday = false, source = source)
            return
        }
        if (source == CommitSource.VOICE) {
            recordVoiceCommit(text)
            return
        }
        // 隐私或无痕输入框、剪贴板搜索框里的上屏不进统计
        if (statsSuppressed) return
        if (text.isEmpty() || text.length > STATS_MAX_COMMIT) return
        // 词频、今日输入各有各的开关，都关掉就什么也不记
        val trackWord = asWord && ZgSettings.typingWordsEnabled(this)
        val today = ZgSettings.typingTodayEnabled(this)
        if (!trackWord && !today) return
        statsSession.commit(text, SystemClock.uptimeMillis(), trackWord, today, source)
        scheduleStatsFlush()
    }

    /** 停手一段时间后再把统计写盘，打字过程中不做文件 IO。 */
    private fun scheduleStatsFlush() {
        lastStatsActivityAt = SystemClock.uptimeMillis()
        if (statsFlushJob?.isActive == true) return
        statsFlushJob = scope.launch {
            while (true) {
                val idle = SystemClock.uptimeMillis() - lastStatsActivityAt
                if (idle >= STATS_FLUSH_DELAY_MS) break
                delay(STATS_FLUSH_DELAY_MS - idle)
            }
            flushStats()
        }
    }

    /** 把还没落盘的统计写出去，销毁前用 blocking 同步写完。 */
    private fun flushStats(blocking: Boolean = false) {
        statsFlushJob?.cancel()
        statsFlushJob = null
        val batches = statsSession.drain()
        if (batches.isEmpty()) return
        // 写盘走自己的作用域并串行化，既不会被 IME 的 scope 取消，也不会互相覆盖读到的旧值；
        // 在锁内再读取最新的设备名与稳定 deviceId，避免改名瞬间挂起的刷新把旧名字写回当天统计。
        val appContext = applicationContext
        val write: suspend () -> Unit = {
            statsWriteMutex.withLock {
                withContext(Dispatchers.IO) {
                    val deviceName = ZgSettings.deviceName(appContext)
                    val deviceId = ZgSettings.deviceId(appContext)
                    for (batch in batches) {
                        runCatching { statsRepository.merge(batch, deviceName, deviceId) }
                            .onFailure { Log.w(TAG, "flush typing stats failed", it) }
                    }
                }
            }
        }
        if (blocking) {
            runBlocking { write() }
        } else {
            statsScope.launch { write() }
        }
    }

    /** 一改就重上色的设置键，外观与特效那批八套配置的键都在里面。 */
    private val APPEARANCE_KEYS = setOf(
        ZgSettingsKeys.THEME_MODE,
        ZgSettingsKeys.KEYBOARD_COLOR_SOURCE,
        ZgSettingsKeys.KEYBOARD_SEED_COLOR,
    ) + ZgSettingsKeys.ALL_SCOPED_APPEARANCE_KEYS + ZgSettingsKeys.ALL_LEGACY_APPEARANCE_KEYS +
        ZgSettingsKeys.APPEARANCE_MAIN_SCOPE

    private companion object {
        const val TAG = "ZheGuangIme"
        const val PREEDIT_PILL_DP = 28f

        /** 松手后等识别结果的时长，超过就先把语音界面收掉。 */
        const val VOICE_UI_TIMEOUT_MS = 2_000L

        /** 开启 AI 语音润色时延长语音收尾提示展示时长，避免润色尚未返回前界面提前收起。 */
        const val VOICE_UI_POLISH_TIMEOUT_MS = 18_000L

        /** 内联填充气泡的行内高度、最小宽度、左右留白与条数上限。 */
        const val INLINE_CHIP_HEIGHT_DP = 36f
        const val INLINE_CHIP_MIN_WIDTH_DP = 56f
        const val INLINE_CHIP_SIDE_PAD_DP = 24f

        /** 气泡右端留给收起叉的宽度（叉自身 + 一点间隙）。 */
        const val INLINE_CLOSE_ROOM_DP = 42f
        const val INLINE_MAX_CHIPS = 3

        /** 内联气泡的文字字号（sp，再乘皮肤缩放）。 */
        const val INLINE_CHIP_TEXT_SP = 15f

        /** 等密码管理器返回气泡内容的上限，超时就把已拿到的先挂上。 */
        const val INLINE_COLLECT_TIMEOUT_MS = 600L

        /** 窗口宽度与上次排布用的宽度差超过多少像素才算真的变了。 */
        const val LAYOUT_WIDTH_TOLERANCE_PX = 1

        /** 气泡编辑时的字距（em），让光标左右各留一点空隙。 */
        const val PREEDIT_EDIT_SPACING = 0.25f

        /** 单按 Shift 切中英：按住超过这么久再松开不算。 */
        const val HARDWARE_SHIFT_TAP_MS = 500L

        /** 紧跟在数字后面时保持半角的标点。 */
        const val HALF_WIDTH_AFTER_DIGIT = ".,:"

        /** 悬浮候选栏离屏幕边缘、离光标的距离与最大宽度。 */
        const val HARDWARE_FLOAT_MARGIN_DP = 8f
        const val HARDWARE_FLOAT_GAP_DP = 6f
        const val HARDWARE_FLOAT_MAX_WIDTH_DP = 560f

        /** 按下高亮盖在键面上，用半透明才不会盖掉键面文字。 */
        const val PRESS_OVERLAY_ALPHA = 0x66

        /** 一次最多保留多少条候选，跟 rime 方案的 page_size 一致。 */
        const val CANDIDATE_LIMIT = 300

        /** 4+ 字整句神经精修单键总耗时预算（毫秒）。 */
        const val SENTENCE_REFINE_BUDGET_MS = 24L

        /** 双拼一个音节占几个键。 */
        const val DOUBLE_PINYIN_SYLLABLE_KEYS = 2

        /** 候选栏第一档读几条；滑到末尾时每档翻倍。 */
        const val CANDIDATE_CHUNK = 32

        /** 联想栏首屏无需滚动即可见的大致词数（仅对首屏计曝光）。 */
        const val VISIBLE_PREDICTION_SLOTS = PredictionRanker.VISIBLE_SLOTS

        /** 超过这个时间就保留已经显示的联想顺序。 */
        const val PREDICTION_UPDATE_MS = 80L

        /** 未点击预测词的软降权底限（只后移不删空，避免预测栏越打越少）。 */
        const val UNCLICKED_PREDICTION_FLOOR = 0.25

        /** 两次 rime 页缓存预读的最小间隔。 */
        const val RIME_PREFETCH_INTERVAL_MS = 60_000L

        /** 词对停手多久后落盘。 */
        const val PAIR_FLUSH_DELAY_MS = 30_000L

        /** 联想融合的参数；评测工装按同一份配置跑，量到的顺序才和用户看到的一致。 */
        val PREDICTION_CONFIG = PredictionFusion.Config()

        /** 笔画逐字模式的联想融合参数：放宽 1~2 字个人搭配与已点选联想词的权重，使其重启后稳居前排，不影响拼音平衡。 */
        val STROKE_PREDICTION_CONFIG = PredictionFusion.Config(
            personalWeight = 1.65,
            confidenceEvents = 2,
            personalSingleCharScale = 0.90,
            allowSingleCharPersonalSuffix = true,
        )

        /** 笔画模式误选后 5 秒内按退格键可原子撤回刚记入的学习增量。 */
        const val STROKE_UNDO_LEARN_WINDOW_MS = 5_000L

        /** 自学习与连续表查表时用的上文字数。 */
        const val CHINESE_CONTEXT_CHARS = 6

        /** 本会话连着打的汉字留几个（供融合表查表与旧窗口使用）。 */
        const val RECENT_CHINESE_CHARS = 16

        /** 本会话连着打的汉字最多保留多少字（供 MSIME 64 字重排器上下文）。 */
        const val RERANKER_RECENT_CHINESE_CHARS = 64

        /** 读输入框上文时往光标前看几个字符。 */
        const val EDITOR_CONTEXT_LOOKBEHIND = 128

        /** 两次读输入框上文的最小间隔，光标每动一下就跨进程读一次太贵。 */
        const val EDITOR_CONTEXT_INTERVAL_MS = 600L

        /** 英文单词模式一次取多少条补全候选。 */
        const val ENGLISH_CANDIDATE_LIMIT = 50

        /** 实体键盘英文同步时读光标前多少字符。 */
        const val ENGLISH_SYNC_CHARS = 64

        /** 实体键盘英文同步时从光标前文字里取的单词形态。 */
        val ENGLISH_SYNC_WORD = Regex("[A-Za-z][A-Za-z']*")


        /** 英文联想只认这种形态的上屏文本，其余算断句。 */
        val ENGLISH_WORD = Regex("^[A-Za-z][A-Za-z']*$")

        /** 日语一次取多少条候选。 */
        const val JAPANESE_CANDIDATE_LIMIT = 30

        /** 统计落盘前的空闲时长。 */
        const val STATS_FLUSH_DELAY_MS = 3_000L

        /** 字形置顶表攒多久再整份重写。 */
        const val SHAPE_LEARNED_SAVE_DELAY_MS = 5_000L

        /** 手写墨迹的粗细（dp）。 */
        const val HANDWRITING_INK_WIDTH_DP = 3.5f

        /** 手写切分打分时每段取几条候选（只要首选分，取多了白传）。 */
        const val PROBE_TOP_K = 3

        /** 叠字模式下已有较高分预览时，多写一笔使整段暴跌低于该阈值时先暂保旧预览，避免单笔闪烁。 */
        const val STACK_HOLD_PREVIEW_SCORE = 0.45f
        const val STACK_CRASH_SCORE = 0.12f

        /** 用户词库推给 rime 前的空闲时长。 */
        const val USER_DICT_IDLE_MS = 3_000L
        const val USER_DICT_QUIET_MS = 1_500L

        /** 用户词权重的保鲜间隔：rime 里的权重按 tick 衰减，久了要重新补一遍。 */
        const val USER_WORDS_REFRESH_MS = 15 * 60_000L

        /** 剪贴板建议最多显示多少字。 */
        const val PASTE_PREVIEW_MAX = 20

        /** 把剪贴板内容压成单行用的空白。 */
        private val WHITESPACE = Regex("\\s+")

        /** 按键当下探测纠错变体的时间预算，超出的部分放到后台接着查。 */
        const val SYNC_PROBE_BUDGET_MS = 10L

        /** 停顿后补查通用漏键与跨音节对调的延迟时长，毫秒。 */
        const val PAUSE_PROBE_DELAY_MS = 220L

        /** 模糊音开关连着点时的合并窗口：停手后才重建引擎。 */
        const val FUZZY_RELOAD_DELAY_MS = 600L

        /** 语法模型切换/删除后的防抖等待时长，毫秒。 */
        const val GRAMMAR_RELOAD_DELAY_MS = 120L

        /** 收键盘空闲多久后裁剪大型语法模型的进程页表映射，毫秒。 */
        const val GRAMMAR_IDLE_TRIM_DELAY_MS = 15_000L

        /** 检测到 Rime 会话异常空候选后的自愈冷却时长，毫秒。 */
        const val RIME_RECOVERY_COOLDOWN_MS = 10_000L

        /** 连续打字期间每多少次上屏检查一次大型语法模型 RSS 上限（实测 9 句即可映射 ~190MB，12 句一检可把峰值压稳）。 */
        const val GRAMMAR_PSS_CHECK_COMMITS = 12

        /** 连续打字期间大型语法模型的进程 RSS 软封顶阈值（MB）。 */
        const val GRAMMAR_PSS_CAP_MB = 64

        /** 一次纠错探测最多试几个变体（读得通时只试几个，读不通时四种都要给到名额）。 */
        const val PROBE_TYPO_LIMIT = 3
        const val PROBE_TYPO_WEAK_LIMIT = 10

        /** 每种错法最多出几条规定探测的变体。 */
        const val PROBE_TYPO_PER_KIND = 3
        const val PROBE_TYPO_PER_KIND_WEAK = 6

        /** 原输入读不通时原候选合并纠错变体的罚分。 */
        const val WEAK_BASE_PENALTY = 2.4

        /** 纠错变体比最可信那条多出这么多罚分就不再探测。 */
        const val TYPO_PENALTY_SPREAD = 1.0

        /** 日期字符串的缓存时长。 */
        const val STATS_DATE_CACHE_MS = 60_000L

        /** 单次上屏超过这个长度就不计入统计（粘贴、剪贴板）。 */
        const val STATS_MAX_COMMIT = 24

        /** 26 键与 9 键加权行高之和，布局还没算出来时用它把像素拖拽换算成键高。 */
        const val CONTENT_ROW_WEIGHT = 4f

        /** 满宽时方向盘左右拖动第一次收窄到的宽度比例。 */
        const val MOVE_NARROW_SCALE = 0.85f

        /** 悬浮键盘最窄宽度，再窄就放不下常用键宽。 */
        const val MIN_FLOATING_WIDTH_DP = 320f

        const val PANEL_HEIGHT_RATIO = 1.0f
        const val PANEL_TOOL = "tool"
        const val PANEL_LAYOUT = "layout"

        const val PANEL_CLIPBOARD = "clipboard"
        const val PANEL_TEXT_EDIT = "text_edit"
        const val PANEL_EMOJI = "emoji"
        const val PANEL_PHRASE = "phrase"
        const val PANEL_TOOLBAR = "toolbar"

        /** 文字编辑面板右上角撤销图标的边长。 */
        const val UNDO_BUTTON_DP = 34

        /** 面板开着时点这几个工具栏入口不先收面板，交给 togglePanel 自己切换。 */
        val PANEL_TOOL_IDS = setOf("tool_emoji", "tool_text_edit", "tool_clipboard", "tool_keyboard_layout")

        /** 语音词库纠错开启模糊音时的默认模糊音集合（用户未单独勾选时生效）。 */
        private val DEFAULT_VOICE_FUZZY_IDS = setOf(
            "zh_z", "ch_c", "sh_s", "n_l", "ang_an", "eng_en", "ing_in",
        )

        /** 语音词库纠错从个人学习词/导入词里纳入的非标准专有词上限。 */
        private const val MAX_OOV_VOICE_TARGETS = 3_000

        /** 笔画模式候选条单字药丸最小触控宽度（dp）。 */
        private const val STROKE_CANDIDATE_MIN_WIDTH_DP = 48f

        /** 笔画展开面板的笔画数过滤标签与对应档位。 */
        private val STROKE_PANEL_FILTER_LABELS = listOf("全部", "≤5画", "6-9画", "10+画")
        private val STROKE_PANEL_FILTERS = listOf(
            StrokeCountFilter.ALL,
            StrokeCountFilter.UP_TO_5,
            StrokeCountFilter.SIX_TO_9,
            StrokeCountFilter.TEN_PLUS,
        )

        /** 计入输入统计的按键。 */
        val TYPING_ACTIONS = setOf(
            KeyAction.TEXT,
            KeyAction.SPACE,
            KeyAction.BACKSPACE,
            KeyAction.ENTER,
            KeyAction.COMMA,
            KeyAction.PERIOD,
        )
    }
}
