// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

/** 候选来源枚举（用于调试、评测与门控；不单独决定能否参与重排）。 */
enum class CandidateSource {
    RIME_DICTIONARY,
    RIME_LATTICE,
    RIME_CORRECTED,
    USER_PINNED,
    USER_LEARNED,
    QUICK_PHRASE,
    ASSOCIATION_COMPLETION,
    PREDICTION,
    MACBERT,
    KEYBOARD_LATTICE,
    HOMOPHONE_LEXICON,
}

/** 协同重排运行模式（用于四组对照评测与灰度切换）。 */
enum class RerankMode(val id: String) {
    /** 关闭应用层 MSIME 普通候选重排，仅保留白霜·墨奇与 Rime 词库。 */
    BASELINE_RIME("baseline_rime"),

    /** 改造前行为路径（无门控锁首位，仅用于基线对照）。 */
    CURRENT_MSIME("current_msime"),

    /** 候选证据 + 保守可信词典门控 + 64 字上下文 + 结构化 trace。 */
    COORDINATED_V1("coordinated_v1"),

    /** 分级锁首位（硬锁置顶/专名/唯一词典命中，放行同音词典词上下文消歧 + 词频先验 + 高置信搭配补词）。 */
    COORDINATED_V2("coordinated_v2"),

    /** 关闭全部 MSIME 重排（普通候选与下一词联想），验证白霜基础链路未退化。 */
    MSIME_OFF("msime_off"),
    ;

    companion object {
        fun of(id: String?): RerankMode =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: CURRENT_MSIME
    }
}

/** Rime 原始候选元数据快照。 */
data class RawCandidateRecord(
    val text: String,
    val spelling: String = "",
    val originalIndex: Int = -1,
    val correctedConsumedKeys: Int = -1,
) {
    val corrected: Boolean get() = correctedConsumedKeys > 0
}

/** 随候选在装配与重排链路间传递的统一证据对象。 */
data class CandidateEvidence(
    val text: String,
    val spelling: String = "",
    val originalIndex: Int = -1,
    val source: CandidateSource = CandidateSource.RIME_LATTICE,
    val coversWholeInput: Boolean = false,
    val corrected: Boolean = false,
    val trustedDictionaryHit: Boolean = false,
    val dictionaryWeight: Long = 0L,
    val userPinned: Boolean = false,
    val userLearned: Boolean = false,
    val completion: Boolean = false,
    val editCost: Float = 0f,
    val fuzzyMatched: Boolean = false,
    val userLearnedCount: Int = 0,
    val readingWeight: Long = 0L,
    val maxWordWeight: Long = 0L,
    val ctxCompoundReadingMatch: Boolean = false,
)

/** 单次重排的结构化 trace（生产环境仅在诊断开关打开时格式化输出）。 */
data class RerankTrace(
    val rerankKind: String,
    val contextChars: Int,
    val candidateCount: Int,
    val eligibleCount: Int,
    val trustedTop: Boolean,
    val pinnedTop: Boolean = false,
    val modelCalled: Boolean,
    val modelResult: String,
    val winnerSource: CandidateSource? = null,
    val winnerOriginalRank: Int = 0,
    val beforeSources: Map<CandidateSource, Int> = emptyMap(),
    val afterSources: Map<CandidateSource, Int> = emptyMap(),
    val evidenceMs: Double = 0.0,
    val modelMs: Double = 0.0,
    val totalMs: Double = 0.0,
    val trustedTopChanged: Boolean = false,
    val untrustedOverTrusted: Boolean = false,
    val pinnedChanged: Boolean = false,
    val correctedPromoted: Boolean = false,
) {
    fun toTraceString(): String = buildString {
        append("rerank_kind=").append(rerankKind)
        append(" context_chars=").append(contextChars)
        append(" candidate_count=").append(candidateCount)
        append(" eligible_count=").append(eligibleCount)
        append(" trusted_top=").append(trustedTop)
        append(" model_called=").append(modelCalled)
        append(" model_result=").append(modelResult)
        append(" winner_source=").append(winnerSource?.name ?: "NONE")
        append(" winner_original_rank=").append(winnerOriginalRank)
        if (beforeSources.isNotEmpty()) {
            append(" before_sources=").append(formatSources(beforeSources))
        }
        if (afterSources.isNotEmpty()) {
            append(" after_sources=").append(formatSources(afterSources))
        }
        append(" evidence_ms=").append(formatMs(evidenceMs))
        append(" model_ms=").append(formatMs(modelMs))
        append(" total_ms=").append(formatMs(totalMs))
    }

    private fun formatSources(counts: Map<CandidateSource, Int>): String =
        counts.entries.sortedBy { it.key.name }.joinToString(",") { "${it.key.name}:${it.value}" }

    private fun formatMs(value: Double): String = String.format(java.util.Locale.US, "%.2f", value)
}
