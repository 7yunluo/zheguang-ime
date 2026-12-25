// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

/** 按键在统计里的类别，用来识别改错。 */
enum class KeyKind {
    /** 输入字母或九键数字的键。 */
    LETTER,

    /** 退格。 */
    DELETE,

    /** 其他键。 */
    OTHER,
}

/** 上屏内容的来源，用于区分真实输入与不计入统计的粘贴或快捷短语。 */
enum class CommitSource {
    /** 键盘、手写、滑行、联想等真实打字上屏。 */
    TYPING,

    /** 语音识别定稿上屏：计入字数、上屏次数与说话有效时长。 */
    VOICE,

    /** 剪贴板粘贴：不计入字数、上屏次数、词频与输入速度。 */
    CLIPBOARD_PASTE,

    /** 快捷短语插入：不计入字数、上屏次数、词频与输入速度。 */
    QUICK_PHRASE,
}

/**
 * 按键与上屏的即时累加，按日期分批，由调用方定期 [drain] 落盘。
 *
 * @param today 取当前日期，格式 yyyy-MM-dd
 */
class TypingStatsSession(private val today: () -> String) {

    private val batches = LinkedHashMap<String, Batch>()

    /** 刚按下、还没被删掉的字母键。 */
    private var lastLetter: String? = null
    private var lastLetterAt = 0L

    /** 被一次退格删掉的字母键，等着看下一个键改成什么。 */
    private var deletedLetter: String? = null
    private var deleteRun = 0

    /** 当前语音识别会话的开始与停录时刻（单调毫秒，负数表示无活跃会话）。 */
    private var voiceStartedAt = -1L
    private var voiceStoppedAt = -1L

    /**
     * 记一次按键。
     *
     * @param trackToday 是否计入今日输入（按键数、退格数、速度时长）
     * @param trackAnalysis 是否计入输入分析（按键次数与改错）
     */
    fun key(
        label: String,
        atMs: Long,
        kind: KeyKind = KeyKind.OTHER,
        trackToday: Boolean = true,
        trackAnalysis: Boolean = true,
    ) {
        val name = normalizeLabel(label)
        if (name.isEmpty()) return
        if (!trackToday && !trackAnalysis) return
        val batch = batchOf(today())
        if (trackToday) batch.keystrokes++
        if (trackAnalysis) batch.keys[name] = (batch.keys[name] ?: 0) + 1
        trackTypo(batch, name, atMs, kind, trackToday, trackAnalysis)
        if (!trackToday) return
        if (batch.lastKeyAt > 0L && atMs > batch.lastKeyAt) {
            batch.typingMs += minOf(atMs - batch.lastKeyAt, TypingStats.IDLE_GAP_MS)
        }
        if (atMs > batch.lastKeyAt) batch.lastKeyAt = atMs
    }

    /**
     * 记一次语音输入开始，锚定说话起始时刻以便定稿时换算语速。
     */
    fun voiceStart(atMs: Long) {
        resetTypo()
        voiceStartedAt = atMs
        voiceStoppedAt = -1L
    }

    /**
     * 记一次语音录音结束（松手停录，尚未等到最终识别或云端润色定稿）。
     *
     * 提前记录说话结束时刻，避免云端识别或润色等待耗时拉低真实语速。
     */
    fun voiceStop(atMs: Long) {
        if (voiceStartedAt >= 0L && atMs >= voiceStartedAt) {
            voiceStoppedAt = atMs
        }
    }

    /** 取消或作废当前语音会话，不计字数也不计耗时。 */
    fun voiceCancel() {
        voiceStartedAt = -1L
        voiceStoppedAt = -1L
    }

    /**
     * 记一次语音定稿上屏：计入上屏字数、上屏次数与说话有效时长，不计按键与选词词频。
     *
     * @param trackToday 是否计入今日输入（字数、上屏次数与速度时长）
     */
    fun voiceCommit(text: String, atMs: Long, trackToday: Boolean = true) {
        val startedAt = voiceStartedAt
        val stoppedAt = voiceStoppedAt
        voiceStartedAt = -1L
        voiceStoppedAt = -1L
        resetTypo()
        if (!trackToday) return
        val chars = text.trim().count { !it.isWhitespace() }
        if (chars <= 0) return
        val batch = batchOf(today())
        batch.commits++
        batch.committed += chars
        val endAt = if (stoppedAt >= 0L && stoppedAt >= startedAt) stoppedAt else atMs
        val durationMs = when {
            startedAt >= 0L && endAt > startedAt ->
                minOf(endAt - startedAt, MAX_VOICE_DURATION_MS)
            startedAt < 0L && batch.lastKeyAt > 0L && atMs > batch.lastKeyAt ->
                minOf(atMs - batch.lastKeyAt, TypingStats.IDLE_GAP_MS)
            else -> 0L
        }
        if (durationMs > 0L) {
            batch.typingMs += durationMs
        }
        val activityAt = maxOf(atMs, if (stoppedAt >= 0L) stoppedAt else atMs)
        if (activityAt > batch.lastKeyAt) batch.lastKeyAt = activityAt
    }

    /**
     * 记一次上屏。
     *
     * @param trackWord 是否计入词频，只有选词上屏的候选才算词
     * @param trackToday 是否计入今日输入（上屏次数与字数）
     * @param source 上屏来源；剪贴板粘贴与快捷短语只打断改错追踪，不计入任何输入统计
     */
    fun commit(
        word: String,
        atMs: Long,
        trackWord: Boolean = true,
        trackToday: Boolean = true,
        source: CommitSource = CommitSource.TYPING,
    ) {
        when (source) {
            CommitSource.CLIPBOARD_PASTE, CommitSource.QUICK_PHRASE -> {
                resetTypo()
                return
            }

            CommitSource.VOICE -> {
                voiceCommit(word, atMs, trackToday = trackToday)
                return
            }

            CommitSource.TYPING -> Unit
        }
        val text = word.trim()
        if (text.isEmpty()) return
        if (!trackWord && !trackToday) return
        val batch = batchOf(today())
        resetTypo()
        if (trackToday) {
            batch.commits++
            batch.committed += text.count { !it.isWhitespace() }
            if (atMs > batch.lastKeyAt) batch.lastKeyAt = atMs
        }
        if (trackWord && text.length <= TypingStats.MAX_WORD_LENGTH && text.none { it.isWhitespace() }) {
            batch.words[text] = (batch.words[text] ?: 0) + 1
        }
    }

    /**
     * 记一次按键落点。
     *
     * @param fx 落点在键内的横向位置，0 为左缘、1 为右缘
     * @param fy 落点在键内的纵向位置，0 为上缘、1 为下缘
     */
    fun touch(label: String, fx: Float, fy: Float) {
        val name = normalizeLabel(label)
        if (name.isEmpty()) return
        val points = batchOf(today()).touches.getOrPut(name) { ArrayDeque() }
        points.addLast(TouchPoint.of(fx, fy))
        while (points.size > TypingStats.STORE_TOUCHES_PER_KEY) points.removeFirst()
    }

    /** 打断正在识别的改错，下一个键重新开始。 */
    fun breakCorrection() = resetTypo()

    /** 取出并清空尚未落盘的增量。 */
    fun drain(): List<TypingStats> {
        if (batches.isEmpty()) return emptyList()
        val drained = batches.map { (date, batch) -> batch.toStats(date) }
        batches.clear()
        return drained
    }

    /** 字母 → 一次退格 → 另一个字母，记成一次改错。 */
    private fun trackTypo(
        batch: Batch,
        name: String,
        atMs: Long,
        kind: KeyKind,
        trackToday: Boolean,
        trackAnalysis: Boolean,
    ) {
        when (kind) {
            KeyKind.LETTER -> {
                val typed = deletedLetter
                if (trackAnalysis && typed != null && deleteRun == 1 && typed != name && atMs - lastLetterAt <= TYPO_WINDOW_MS) {
                    val pair = KeyPair(typed, name)
                    batch.typos[pair] = (batch.typos[pair] ?: 0) + 1
                }
                lastLetter = name
                lastLetterAt = atMs
                deletedLetter = null
                deleteRun = 0
            }

            KeyKind.DELETE -> {
                if (trackToday) batch.deletes++
                deleteRun++
                deletedLetter = if (deleteRun == 1) lastLetter else null
                lastLetter = null
            }

            KeyKind.OTHER -> resetTypo()
        }
    }

    private fun resetTypo() {
        lastLetter = null
        deletedLetter = null
        deleteRun = 0
    }

    private fun batchOf(date: String): Batch {
        batches[date]?.let { return it }
        // 跨零点时旧的一天排在前面等着落盘，只保留最近几批
        while (batches.size >= MAX_BATCHES) {
            batches.remove(batches.keys.first())
        }
        return Batch().also { batches[date] = it }
    }

    /** 单个字母统一大写，半角逗号句号并到全角，与热力图上的键面标签对齐。 */
    private fun normalizeLabel(label: String): String {
        val text = label.trim()
        return when {
            text.isEmpty() -> ""
            text.length == 1 && text[0].isLetter() -> text.uppercase()
            text == "," -> "，"
            text == "." -> "。"
            else -> text
        }
    }

    private class Batch {
        var committed = 0
        var keystrokes = 0
        var typingMs = 0L
        var lastKeyAt = 0L
        var deletes = 0
        var commits = 0
        val keys = HashMap<String, Int>()
        val words = HashMap<String, Int>()
        val touches = LinkedHashMap<String, ArrayDeque<TouchPoint>>()
        val typos = HashMap<KeyPair, Int>()

        fun toStats(date: String) = TypingStats(
            date = date,
            committed = committed,
            keystrokes = keystrokes,
            typingMs = typingMs,
            keyCounts = keys.toMap(),
            wordCounts = words.toMap(),
            deletes = deletes,
            commits = commits,
            touches = touches.mapValues { it.value.toList() },
            typos = typos.toMap(),
        )
    }

    companion object {
        /** 同时保留的天数。 */
        private const val MAX_BATCHES = 3

        /** 按错的键到改成的键之间允许的最长间隔。 */
        const val TYPO_WINDOW_MS = 3_000L

        /** 单次语音会话允许计入有效时长的上限，避免异常卡死拉爆耗时。 */
        const val MAX_VOICE_DURATION_MS = 120_000L
    }
}
