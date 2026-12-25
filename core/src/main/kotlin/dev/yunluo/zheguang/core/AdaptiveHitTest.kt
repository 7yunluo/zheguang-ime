// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min

/** 动态热区使用的语言先验模式。 */
enum class HitPriorMode {
    NONE,
    PINYIN_FULL,
    DOUBLE_PINYIN,
    ENGLISH,
}

/**
 * 用户的个性化按键落点偏移档案，直接复用 [TypingStats] 已记录的 [TouchOffset]。
 *
 * 样本不足 [SHRINKAGE_PRIOR_SAMPLES]（15 次）时通过贝叶斯收缩自动衰减向 0，
 * 避免少量偶然抖动把热区拉歪。
 */
data class KeyTouchProfile(
    val keyOffsets: Map<Char, TouchOffset> = emptyMap(),
    val overallOffset: TouchOffset? = null,
) {
    /** 计算键 [ch] 经贝叶斯收缩与安全限幅后的有效中心偏移 `(dx, dy)`（单位：键宽/键高比例）。 */
    fun shrunkOffset(ch: Char): Pair<Float, Float> {
        val key = ch.lowercaseChar()
        val perKey = keyOffsets[key]
        val wKey = if (perKey != null && perKey.samples > 0) {
            perKey.samples.toFloat() / (perKey.samples + SHRINKAGE_PRIOR_SAMPLES)
        } else {
            0f
        }
        val keyDx = if (perKey != null) perKey.dx.coerceIn(-MAX_OFFSET_RATIO, MAX_OFFSET_RATIO) else 0f
        val keyDy = if (perKey != null) perKey.dy.coerceIn(-MAX_OFFSET_RATIO, MAX_OFFSET_RATIO) else 0f

        val global = overallOffset
        val wGlobal = if (global != null && global.samples > 0) {
            (1f - wKey) * (global.samples.toFloat() / (global.samples + GLOBAL_PRIOR_SAMPLES)) * GLOBAL_BLEND_WEIGHT
        } else {
            0f
        }
        val globalDx = if (global != null) global.dx.coerceIn(-MAX_OFFSET_RATIO, MAX_OFFSET_RATIO) else 0f
        val globalDy = if (global != null) global.dy.coerceIn(-MAX_OFFSET_RATIO, MAX_OFFSET_RATIO) else 0f

        val dx = (wKey * keyDx + wGlobal * globalDx).coerceIn(-MAX_OFFSET_RATIO, MAX_OFFSET_RATIO)
        val dy = (wKey * keyDy + wGlobal * globalDy).coerceIn(-MAX_OFFSET_RATIO, MAX_OFFSET_RATIO)
        return dx to dy
    }

    companion object {
        val EMPTY = KeyTouchProfile()

        /** 单键偏移贝叶斯收缩先验样本数：samples < 15 时显著向 0 收缩。 */
        const val SHRINKAGE_PRIOR_SAMPLES = 15f

        /** 全局手势偏差先验样本数。 */
        const val GLOBAL_PRIOR_SAMPLES = 30f

        /** 单键样本稀缺时混入全局手势偏移的最大比例。 */
        const val GLOBAL_BLEND_WEIGHT = 0.45f

        /** 单键中心最大允许偏移（键宽/键高的比例），防止跨键吞并。 */
        const val MAX_OFFSET_RATIO = 0.28f

        /** 直接从已有的 [TypingStats] 提取 26 键个人落点偏移档案。 */
        fun fromStats(stats: TypingStats): KeyTouchProfile {
            val offsets = HashMap<Char, TouchOffset>(26)
            for (ch in 'a'..'z') {
                val offset = stats.touchOffset(ch.uppercaseChar().toString())
                if (offset != null && offset.samples > 0) {
                    offsets[ch] = offset
                }
            }
            return KeyTouchProfile(
                keyOffsets = offsets,
                overallOffset = stats.overallTouchOffset(),
            )
        }
    }
}

/**
 * 单次落指的动态热区上下文。
 *
 * @param mode 当前语言先验模式
 * @param composing 当前正在组字的编码（全拼/双拼/英文前缀）
 * @param touchProfile 用户的个人拇指落点偏移档案
 * @param disabled 是否强制禁用（密码、URL、邮箱、代码/终端与纯数字框一律禁用！）
 * @param customNextCharPriors 可选外部词典前缀概率（如 `:app` 侧 `EnglishDictionary` 词表前瞻）
 * @param lmWeight 语言先验对数似然权重 λ
 * @param spatialSigma 高斯空间标准差 σ（按键宽/键高归一化）
 */
data class AdaptiveHitContext(
    val mode: HitPriorMode = HitPriorMode.NONE,
    val composing: String = "",
    val touchProfile: KeyTouchProfile = KeyTouchProfile.EMPTY,
    val disabled: Boolean = false,
    val customNextCharPriors: Map<Char, Float>? = null,
    val lmWeight: Float = AdaptiveHitTest.DEFAULT_LM_WEIGHT,
    val spatialSigma: Float = AdaptiveHitTest.DEFAULT_SPATIAL_SIGMA,
)

/**
 * 高斯 MAP 动态热区命中引擎（像 iOS / Gboard 一样随下一字母概率与个人拇指偏移隐形调大正确键热区）。
 *
 * 核心公式：
 * $$\text{score}(k) = -\frac{((x-\mu_{x,k})/w_k)^2 + ((y-\mu_{y,k})/h_k)^2}{2\sigma^2} + \lambda \cdot \alpha_{\text{edge}} \cdot \ln P(k \mid \text{composing})$$
 *
 * 安全护栏：
 * 1. 非字母键（空格、退格、Shift、回车、逗号、句号、符号、工具条）永远不参与热区抢占；
 * 2. 密码/URL/邮箱/代码/数字框下通过 `disabled = true` 彻底关闭；
 * 3. **35% 外缘安全阀**：仅当落点落在几何命中键的 35% 外缘区（`u < 0.35 || u > 0.65 || v < 0.35 || v > 0.65`）时，
 *    语言先验才允许调整归属；刻意点在任意键中心核内时永远忠实命中该键。
 */
object AdaptiveHitTest {

    /** 默认空间高斯标准差（归一化到键宽/键高）。 */
    const val DEFAULT_SPATIAL_SIGMA = 0.42f

    /** 默认语言模型对数先验权重 λ。 */
    const val DEFAULT_LM_WEIGHT = 0.24f

    /** 35% 外缘安全阀阈值：键内相对坐标落在 `[0.35, 0.65]` 中心核内时禁止语言先验劫持。 */
    const val OUTER_EDGE_ZONE = 0.35f

    /** 仅检索距离落点不超过此归一化半径的邻近字母键。 */
    private const val MAX_NEIGHBOR_DIST_SQ = 1.25f * 1.25f

    /** 极低概率平滑底线，防止 `ln(0)`，同时保证用户刻意按偏门键仍可达。 */
    private const val MIN_PRIOR_PROB = 0.004f

    /**
     * 执行带个人落点校准与语言先验的高斯 MAP 命中判定。
     */
    fun hitTest(
        metrics: KeyboardMetrics,
        x: Float,
        y: Float,
        context: AdaptiveHitContext?,
    ): KeyRect? {
        val geometric = metrics.hitTest(x, y) ?: return null
        if (context == null || context.disabled) return geometric
        val geoChar = letterOf(geometric) ?: return geometric

        val u = if (geometric.width > 0f) (x - geometric.left) / geometric.width else 0.5f
        val v = if (geometric.height > 0f) (y - geometric.top) / geometric.height else 0.5f
        val inCenterCore = u in OUTER_EDGE_ZONE..(1f - OUTER_EDGE_ZONE) &&
            v in OUTER_EDGE_ZONE..(1f - OUTER_EDGE_ZONE)

        val hasPersonalOffsets = context.touchProfile.keyOffsets.isNotEmpty() ||
            context.touchProfile.overallOffset != null
        val useLm = !inCenterCore && context.mode != HitPriorMode.NONE && context.lmWeight > 0f
        if (!useLm && !hasPersonalOffsets) return geometric

        val priors = if (useLm) {
            nextLetterPriors(context.mode, context.composing, context.customNextCharPriors)
        } else {
            null
        }
        // 在外缘带内按离中心核距离做平滑增强，避免阈值处跳变
        val edgeGain = if (!useLm) 0f else edgeActivation(u, v)

        val sigma = context.spatialSigma.coerceIn(0.20f, 1.0f)
        val invTwoSigmaSq = 1f / (2f * sigma * sigma)
        val lambda = context.lmWeight * edgeGain

        var bestKey = geometric
        var bestScore = Float.NEGATIVE_INFINITY

        for (key in metrics.keys) {
            val ch = letterOf(key) ?: continue
            val w = key.width
            val h = key.height
            if (w <= 0f || h <= 0f) continue

            val (dxRatio, dyRatio) = context.touchProfile.shrunkOffset(ch)
            // 落点落在几何键核心内时，只允许微弱的个人偏移参与竞争，防止核心直击被邻键抢走
            val offsetScale = if (inCenterCore) 0.35f else 1f
            val muX = (key.left + key.right) * 0.5f + dxRatio * w * offsetScale
            val muY = (key.top + key.bottom) * 0.5f + dyRatio * h * offsetScale

            val nx = (x - muX) / w
            val ny = (y - muY) / h
            val distSq = nx * nx + ny * ny
            if (distSq > MAX_NEIGHBOR_DIST_SQ) continue

            val spatialLogLik = -distSq * invTwoSigmaSq
            val priorLog = if (priors != null && lambda > 0f) {
                val p = priors[ch - 'a'].coerceAtLeast(MIN_PRIOR_PROB)
                lambda * ln(p)
            } else {
                0f
            }
            val score = spatialLogLik + priorLog
            if (score > bestScore || (score == bestScore && ch == geoChar)) {
                bestScore = score
                bestKey = key
            }
        }
        return bestKey
    }

    /** 计算落点在 35% 外缘带中的平滑激活系数（中心核为 0，键边缘升至 1）。 */
    private fun edgeActivation(u: Float, v: Float): Float {
        val distFromLeft = u.coerceIn(0f, 1f)
        val distFromRight = (1f - u).coerceIn(0f, 1f)
        val distFromTop = v.coerceIn(0f, 1f)
        val distFromBottom = (1f - v).coerceIn(0f, 1f)
        val minEdgeDist = min(min(distFromLeft, distFromRight), min(distFromTop, distFromBottom))
        if (minEdgeDist >= OUTER_EDGE_ZONE) return 0f
        // 从 0.35 线性渐变到 0.08 处达到满激活，保证靠近键缝时语言先验充分生效
        val t = (OUTER_EDGE_ZONE - minEdgeDist) / (OUTER_EDGE_ZONE - 0.08f)
        return t.coerceIn(0.25f, 1f)
    }

    /**
     * 计算给定模式与组字前缀下 `a..z`（长度 26 数组）的下一字母先验概率分布。
     */
    fun nextLetterPriors(
        mode: HitPriorMode,
        composing: String,
        customOverrides: Map<Char, Float>? = null,
    ): FloatArray {
        val dist = when (mode) {
            HitPriorMode.PINYIN_FULL -> PinyinNextPrior.distribution(composing)
            HitPriorMode.DOUBLE_PINYIN -> DoublePinyinNextPrior.distribution(composing)
            HitPriorMode.ENGLISH -> EnglishNextPrior.distribution(composing)
            HitPriorMode.NONE -> FloatArray(26) { 1f / 26f }
        }
        if (customOverrides.isNullOrEmpty()) return dist
        val merged = dist.copyOf()
        var sum = 0f
        for (i in 0 until 26) {
            val ch = ('a'.code + i).toChar()
            val ext = customOverrides[ch]
            if (ext != null && ext >= 0f) {
                merged[i] = merged[i] * 0.35f + ext * 0.65f
            }
            sum += merged[i]
        }
        if (sum > 0f) {
            for (i in 0 until 26) merged[i] /= sum
        }
        return merged
    }

    private fun letterOf(key: KeyRect): Char? {
        if (key.spec.action != KeyAction.TEXT || key.spec.text.length != 1) return null
        val ch = key.spec.text[0].lowercaseChar()
        return if (ch in 'a'..'z') ch else null
    }
}

/**
 * 基于 `Syllables.FULL_PINYIN_ALL` 静态构建的全拼下一字母概率前瞻。
 *
 * 能精确识别如 `zh → a/e/i/o/u`、`zhon → g`、`shua → i/n`、`ni → a/e/n/u` 等合法续接，
 * 同时兼容多音节连续输入与首字母简拼。
 */
private object PinyinNextPrior {

    private val validSyllables: Set<String> = Syllables.FULL_PINYIN_ALL.toHashSet()

    // 前缀 → 合法下一字母及其权重（高频音节权重更高）
    private val nextByPrefix: Map<String, FloatArray>
    private val syllableStartWeights: FloatArray

    /** 普通话常见声母/零声母起始字母频率先验（近似语料分布）。 */
    private val START_FREQ: Map<Char, Float> = mapOf(
        's' to 1.55f, 'z' to 1.50f, 'y' to 1.45f, 'd' to 1.45f, 'j' to 1.40f,
        'x' to 1.35f, 'w' to 1.35f, 'b' to 1.30f, 'h' to 1.30f, 'l' to 1.25f,
        'c' to 1.20f, 'g' to 1.20f, 'm' to 1.15f, 'q' to 1.10f, 't' to 1.10f,
        'n' to 1.05f, 'f' to 1.00f, 'r' to 0.90f, 'k' to 0.90f, 'p' to 0.85f,
        'a' to 0.70f, 'e' to 0.65f, 'o' to 0.45f,
    )

    /** 可作简拼的常见单字母声母（允许连打 `zg`、`bj` 等简拼时下一键开新音节）。 */
    private val ABBREV_INITIALS: Set<Char> = setOf(
        'b', 'p', 'm', 'f', 'd', 't', 'n', 'l', 'g', 'k', 'h',
        'j', 'q', 'x', 'r', 'z', 'c', 's', 'y', 'w',
    )

    init {
        val prefixMap = HashMap<String, FloatArray>(512)
        val starts = FloatArray(26)
        for (syllable in Syllables.FULL_PINYIN_ALL) {
            if (syllable.isEmpty()) continue
            val first = syllable[0]
            if (first !in 'a'..'z') continue
            val baseWeight = START_FREQ[first] ?: 0.5f
            starts[first - 'a'] += baseWeight
            for (len in 1 until syllable.length) {
                val prefix = syllable.substring(0, len)
                val nextCh = syllable[len]
                if (nextCh !in 'a'..'z') continue
                val arr = prefixMap.getOrPut(prefix) { FloatArray(26) }
                // 续接长度越长，该确定性续接越强（如 zhon → g）
                arr[nextCh - 'a'] += baseWeight * (1f + 0.35f * len)
            }
        }
        syllableStartWeights = normalize(starts)
        nextByPrefix = prefixMap.mapValues { (_, arr) -> normalize(arr) }
    }

    fun distribution(composing: String): FloatArray {
        val clean = composing.lowercase().trim()
        if (clean.isEmpty() || clean.endsWith('\'')) {
            return smooth(syllableStartWeights)
        }
        // 只看最后一个音节分隔符之后的片段，且最多回看 12 字符
        val segment = clean.substringAfterLast('\'').takeLast(12).filter { it in 'a'..'z' }
        if (segment.isEmpty()) return smooth(syllableStartWeights)

        val n = segment.length
        // reachable[i] = segment[0..i-1] 能否被合法切成若干完整音节（或低权简拼）
        val reachable = FloatArray(n + 1)
        reachable[0] = 1f
        for (i in 0 until n) {
            val base = reachable[i]
            if (base <= 0f) continue
            val maxLen = min(6, n - i)
            for (len in 1..maxLen) {
                val sub = segment.substring(i, i + len)
                val weight = when {
                    sub in validSyllables -> base * 1.0f
                    len == 2 && (sub == "zh" || sub == "ch" || sub == "sh") -> base * 0.14f
                    len == 1 && sub[0] in ABBREV_INITIALS -> base * 0.10f
                    else -> 0f
                }
                if (weight > reachable[i + len]) reachable[i + len] = weight
            }
        }

        val accum = FloatArray(26)
        var anyMatched = false
        for (split in 0..n) {
            val r = reachable[split]
            if (r <= 0f) continue
            val tail = segment.substring(split)
            if (tail.isEmpty()) {
                // 整串已构成完整音节，允许开启下一个音节
                addScaled(accum, syllableStartWeights, r * 0.65f)
                anyMatched = true
            } else {
                val cont = nextByPrefix[tail]
                if (cont != null) {
                    // 未完成音节的合法续接（如 zh → a/e/i/o/u, zhon → g）给最强权重
                    val boost = if (tail in validSyllables) 1.0f else 2.2f
                    addScaled(accum, cont, r * boost)
                    anyMatched = true
                }
            }
        }
        if (!anyMatched) {
            // 兜底：若前缀已含打错字母，至少按末尾 1–3 字符续接或新音节起始引导
            for (len in min(3, n) downTo 1) {
                val cont = nextByPrefix[segment.takeLast(len)]
                if (cont != null) {
                    addScaled(accum, cont, 1.0f)
                    anyMatched = true
                    break
                }
            }
            if (!anyMatched) return smooth(syllableStartWeights)
        }
        return smooth(normalize(accum))
    }

    private fun addScaled(target: FloatArray, src: FloatArray, scale: Float) {
        for (i in 0 until 26) target[i] += src[i] * scale
    }

    private fun normalize(raw: FloatArray): FloatArray {
        var sum = 0f
        for (v in raw) sum += v
        if (sum <= 0f) return FloatArray(26) { 1f / 26f }
        return FloatArray(26) { raw[it] / sum }
    }

    private fun smooth(dist: FloatArray): FloatArray {
        val floor = 0.004f
        var sum = 0f
        val out = FloatArray(26) { i ->
            val v = dist[i] * 0.94f + floor
            sum += v
            v
        }
        for (i in 0 until 26) out[i] /= sum
        return out
    }
}

/**
 * 双拼下一字母先验：偶数位引导有效声母，奇数位引导有效韵母键位。
 */
private object DoublePinyinNextPrior {

    private val initialKeys = "qwrtypsdfghjklzxcvbnm"
    private val finalKeys = "qwertyuiopasdfghjklzxcvbnm"

    fun distribution(composing: String): FloatArray {
        val letters = composing.lowercase().substringAfterLast('\'').filter { it in 'a'..'z' }
        val expectingInitial = letters.length % 2 == 0
        val out = FloatArray(26) { 0.01f }
        if (expectingInitial) {
            for (ch in initialKeys) out[ch - 'a'] = 0.045f
            // 零声母常用键 a/e/o
            out['a' - 'a'] = 0.03f
            out['e' - 'a'] = 0.03f
            out['o' - 'a'] = 0.025f
        } else {
            val prev = letters.last()
            for (ch in finalKeys) out[ch - 'a'] = 0.035f
            // 元音键在双拼韵母里频率最高
            for (v in "aeiou") out[v - 'a'] = 0.075f
            // j/q/x 后高频接 i/u/v/x/n/m
            if (prev in "jqx") {
                for (c in "iuvnm") out[c - 'a'] = 0.085f
            }
        }
        var sum = 0f
        for (v in out) sum += v
        for (i in 0 until 26) out[i] /= sum
        return out
    }
}

/**
 * 内置轻量级英文字符 Unigram + Bigram + Trigram 下一字母概率模型（零外部文件 IO）。
 */
private object EnglishNextPrior {

    private val unigram = FloatArray(26)
    private val bigram = Array(26) { FloatArray(26) }
    private val trigram = HashMap<String, FloatArray>(128)

    init {
        // 标准英文字符频率（%）
        val uniFreq = mapOf(
            'e' to 12.7f, 't' to 9.1f, 'a' to 8.2f, 'o' to 7.5f, 'i' to 7.0f, 'n' to 6.7f,
            's' to 6.3f, 'h' to 6.1f, 'r' to 6.0f, 'd' to 4.3f, 'l' to 4.0f, 'c' to 2.8f,
            'u' to 2.8f, 'm' to 2.4f, 'w' to 2.4f, 'f' to 2.2f, 'g' to 2.0f, 'y' to 2.0f,
            'p' to 1.9f, 'b' to 1.5f, 'v' to 1.0f, 'k' to 0.8f, 'j' to 0.2f, 'x' to 0.2f,
            'q' to 0.1f, 'z' to 0.1f,
        )
        for ((ch, w) in uniFreq) unigram[ch - 'a'] = w

        // 常见英文双字母转移（高频权重）
        val biPairs = listOf(
            "th" to 3.6f, "he" to 3.1f, "in" to 2.4f, "er" to 2.1f, "an" to 2.0f, "re" to 1.9f,
            "on" to 1.8f, "at" to 1.5f, "en" to 1.5f, "nd" to 1.4f, "ti" to 1.3f, "es" to 1.3f,
            "or" to 1.3f, "te" to 1.2f, "of" to 1.2f, "ed" to 1.2f, "is" to 1.1f, "it" to 1.1f,
            "al" to 1.1f, "ar" to 1.1f, "st" to 1.1f, "to" to 1.1f, "nt" to 1.0f, "ng" to 1.0f,
            "se" to 0.9f, "ha" to 0.9f, "as" to 0.9f, "ou" to 0.9f, "io" to 0.8f, "le" to 0.8f,
            "ve" to 0.8f, "co" to 0.8f, "me" to 0.8f, "de" to 0.8f, "hi" to 0.8f, "ri" to 0.7f,
            "ro" to 0.7f, "ic" to 0.7f, "ne" to 0.7f, "ea" to 0.7f, "ra" to 0.7f, "ce" to 0.7f,
            "li" to 0.6f, "ch" to 0.6f, "ll" to 0.6f, "be" to 0.6f, "ma" to 0.6f, "si" to 0.6f,
            "om" to 0.6f, "ur" to 0.6f, "ca" to 0.5f, "el" to 0.5f, "ta" to 0.5f, "la" to 0.5f,
            "ns" to 0.5f, "di" to 0.5f, "fo" to 0.5f, "ho" to 0.5f, "pe" to 0.5f, "ec" to 0.5f,
            "pr" to 0.5f, "no" to 0.5f, "ct" to 0.5f, "us" to 0.5f, "ac" to 0.5f, "ot" to 0.5f,
            "il" to 0.5f, "tr" to 0.5f, "ly" to 0.5f, "nc" to 0.5f, "et" to 0.5f, "ut" to 0.5f,
            "ss" to 0.5f, "so" to 0.5f, "rs" to 0.5f, "un" to 0.5f, "lo" to 0.5f, "wa" to 0.5f,
            "ge" to 0.4f, "ie" to 0.4f, "wh" to 0.5f, "ee" to 0.5f, "wi" to 0.5f, "em" to 0.4f,
            "ad" to 0.4f, "ol" to 0.4f, "rt" to 0.4f, "po" to 0.4f, "we" to 0.5f, "na" to 0.4f,
            "ul" to 0.4f, "ni" to 0.4f, "ts" to 0.4f, "mo" to 0.4f, "ow" to 0.4f, "pa" to 0.4f,
            "im" to 0.4f, "mi" to 0.4f, "ai" to 0.4f, "sh" to 0.5f, "ir" to 0.4f, "su" to 0.4f,
            "id" to 0.4f, "os" to 0.4f, "iv" to 0.4f, "ia" to 0.4f, "am" to 0.4f, "fi" to 0.4f,
            "ci" to 0.4f, "vi" to 0.4f, "pl" to 0.4f, "ig" to 0.4f, "tu" to 0.4f, "ev" to 0.4f,
            "ld" to 0.4f, "ry" to 0.4f, "mp" to 0.4f, "fe" to 0.4f, "bl" to 0.4f, "ab" to 0.4f,
            "gh" to 0.4f, "ty" to 0.4f, "op" to 0.4f, "wo" to 0.4f, "sa" to 0.4f, "ay" to 0.4f,
            "ex" to 0.4f, "ke" to 0.4f, "fr" to 0.4f, "oo" to 0.5f, "av" to 0.4f, "ag" to 0.4f,
            "if" to 0.4f, "ap" to 0.4f, "gr" to 0.4f, "od" to 0.4f, "bo" to 0.4f, "sp" to 0.4f,
            "rd" to 0.4f, "do" to 0.4f, "uc" to 0.4f, "bu" to 0.4f, "ei" to 0.4f, "ov" to 0.4f,
            "by" to 0.4f, "rm" to 0.4f, "ep" to 0.4f, "tt" to 0.4f, "oc" to 0.4f, "fa" to 0.4f,
            "ef" to 0.4f, "cu" to 0.4f, "rn" to 0.4f, "sc" to 0.4f, "gi" to 0.4f, "da" to 0.4f,
            "yo" to 0.5f, "cr" to 0.4f, "cl" to 0.4f, "du" to 0.4f, "ga" to 0.4f, "qu" to 3.0f,
            "ck" to 0.6f, "ph" to 0.4f, "kn" to 0.4f, "wr" to 0.3f, "dr" to 0.4f, "br" to 0.4f,
        )
        for ((pair, w) in biPairs) {
            bigram[pair[0] - 'a'][pair[1] - 'a'] = w
        }

        // 高频英文三字母转移（如 th→e/a/i/o, qu→i/e/a/o, in→g/t/d/e/s, sh→e/o/a/i/u）
        val triList = listOf(
            "the" to 5.0f, "tha" to 2.0f, "thi" to 1.8f, "tho" to 1.2f, "thr" to 0.9f,
            "and" to 4.0f, "ing" to 4.5f, "ion" to 3.5f, "tio" to 3.2f, "ent" to 2.5f,
            "ati" to 2.0f, "for" to 2.2f, "her" to 2.2f, "ter" to 2.0f, "hat" to 1.8f,
            "ere" to 1.8f, "ate" to 1.8f, "his" to 1.8f, "con" to 1.8f, "res" to 1.5f,
            "ver" to 1.8f, "all" to 1.8f, "ons" to 1.5f, "nce" to 1.8f, "men" to 1.5f,
            "ith" to 1.6f, "ted" to 1.6f, "ers" to 1.6f, "pro" to 1.6f, "thi" to 1.6f,
            "wit" to 1.8f, "are" to 1.8f, "ess" to 1.5f, "not" to 1.6f, "ive" to 1.5f,
            "was" to 1.6f, "ect" to 1.5f, "rea" to 1.5f, "com" to 1.8f, "eve" to 1.5f,
            "per" to 1.5f, "int" to 1.5f, "est" to 1.5f, "sta" to 1.5f, "cti" to 1.5f,
            "ica" to 1.5f, "ist" to 1.4f, "ear" to 1.4f, "ain" to 1.4f, "one" to 1.6f,
            "our" to 1.6f, "iti" to 1.4f, "rat" to 1.4f, "qui" to 3.0f, "que" to 2.8f,
            "qua" to 2.4f, "quo" to 1.5f, "you" to 2.8f, "whe" to 2.2f, "wha" to 2.2f,
            "whi" to 2.0f, "who" to 1.8f, "why" to 1.5f, "hel" to 2.2f, "wor" to 2.0f,
            "ght" to 2.5f, "igh" to 2.2f, "oug" to 2.2f, "uld" to 2.2f, "oul" to 2.2f,
            "she" to 2.0f, "sho" to 1.8f, "sha" to 1.5f, "chi" to 1.4f, "cha" to 1.6f,
            "che" to 1.6f, "str" to 1.8f, "pre" to 1.8f, "tra" to 1.6f, "tri" to 1.4f,
            "tru" to 1.3f, "app" to 1.8f, "ple" to 1.8f, "goo" to 1.8f, "ood" to 1.8f,
            "tim" to 1.8f, "ime" to 1.8f, "day" to 1.8f, "way" to 1.8f, "out" to 1.8f,
            "can" to 1.8f, "but" to 1.6f, "hav" to 2.0f, "ave" to 2.0f, "fro" to 2.0f,
            "rom" to 2.0f, "abo" to 1.8f, "bou" to 1.8f, "bec" to 1.8f, "cau" to 1.8f,
            "aus" to 1.8f, "use" to 1.8f, "lik" to 1.8f, "ike" to 1.8f, "mak" to 1.8f,
            "ake" to 1.8f, "kno" to 1.8f, "now" to 1.8f, "jus" to 1.8f, "ust" to 1.8f,
            "get" to 1.6f, "see" to 1.6f, "new" to 1.6f, "two" to 1.5f, "how" to 1.6f,
        )
        for ((tri, w) in triList) {
            val key = tri.substring(0, 2)
            val arr = trigram.getOrPut(key) { FloatArray(26) }
            arr[tri[2] - 'a'] += w
        }
    }

    fun distribution(composing: String): FloatArray {
        val letters = composing.lowercase().filter { it in 'a'..'z' }
        val out = FloatArray(26)
        val uniNorm = normalize(unigram)
        if (letters.isEmpty()) {
            // 词首字母分布：接近 unigram 但稍微抬高常见词首字母 (t/a/s/w/i/c/p/h/m/b/f/d)
            for (i in 0 until 26) out[i] = uniNorm[i]
            for (ch in "taswicphmbfd") out[ch - 'a'] *= 1.35f
            return smooth(normalize(out))
        }
        val prev1 = letters.last() - 'a'
        val biNorm = normalize(bigram[prev1])
        val triArr = if (letters.length >= 2) trigram[letters.takeLast(2)] else null
        val triNorm = triArr?.let(::normalize)

        for (i in 0 until 26) {
            out[i] = when {
                triNorm != null -> triNorm[i] * 0.62f + biNorm[i] * 0.28f + uniNorm[i] * 0.10f
                else -> biNorm[i] * 0.72f + uniNorm[i] * 0.28f
            }
        }
        return smooth(normalize(out))
    }

    private fun normalize(raw: FloatArray): FloatArray {
        var sum = 0f
        for (v in raw) sum += v
        if (sum <= 0f) return FloatArray(26) { 1f / 26f }
        return FloatArray(26) { raw[it] / sum }
    }

    private fun smooth(dist: FloatArray): FloatArray {
        val floor = 0.005f
        var sum = 0f
        val out = FloatArray(26) { i ->
            val v = dist[i] * 0.92f + floor
            sum += v
            v
        }
        for (i in 0 until 26) out[i] /= sum
        return out
    }
}
