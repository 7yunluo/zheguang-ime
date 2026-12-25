// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.handwriting

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import dev.yunluo.zheguang.engine.DoublePinyinScheme
import dev.yunluo.zheguang.engine.GuessInputKind

/** 运行在独立 `:inference` 进程中的「猜你想打」推理服务，空闲 5 分钟或退入后台时自动释放模型内存。 */
class SentenceGuessService : Service() {

    private var inference: SentenceGuessInference? = null
    private val idleHandler = Handler(Looper.getMainLooper())
    private val idleReleaseRunnable = Runnable { releaseInference() }

    private val binder = object : ISentenceGuessService.Stub() {

        override fun warmupRanking(): Boolean {
            cancelIdleRelease()
            return shared().loadReranker().also { scheduleIdleRelease() }
        }

        override fun rank(context: String?, words: Array<out String>?): FloatArray {
            cancelIdleRelease()
            return try {
                shared().rank(context.orEmpty(), words?.asList().orEmpty()) ?: floatArrayOf()
            } finally {
                scheduleIdleRelease()
            }
        }

        override fun correctVoiceText(
            text: String?,
            protectedWords: Array<out String>?,
            personalPairs: Array<out String>?,
        ): String {
            cancelIdleRelease()
            return try {
                val input = text.orEmpty()
                if (input.length < 3) return input
                var initialContext = ""
                val protSet = if (protectedWords.isNullOrEmpty()) {
                    emptySet()
                } else {
                    val out = HashSet<String>(protectedWords.size)
                    for (entry in protectedWords) {
                        if (entry.startsWith(SentenceGuessEngine.VOICE_CONTEXT_PREFIX)) {
                            initialContext = entry.removePrefix(SentenceGuessEngine.VOICE_CONTEXT_PREFIX)
                        } else if (entry.length >= 2) {
                            out.add(entry)
                        }
                    }
                    out
                }
                val pairMap = HashMap<String, MutableList<String>>()
                if (personalPairs != null) {
                    for (entry in personalPairs) {
                        val tab = entry.indexOf('\t')
                        if (tab != 2 || entry.length != 5) continue
                        val prev = entry.substring(0, 2)
                        val next = entry.substring(3, 5)
                        pairMap.getOrPut(prev) { ArrayList(4) }.add(next)
                    }
                }
                shared().correctVoiceText(input, protSet, pairMap, initialContext)
            } catch (_: Throwable) {
                text.orEmpty()
            } finally {
                scheduleIdleRelease()
            }
        }

        override fun warmup(): Boolean {
            cancelIdleRelease()
            return shared().loadModel().also { scheduleIdleRelease() }
        }

        override fun isModelLoaded(): Boolean = synchronized(this@SentenceGuessService) {
            inference?.isModelLoaded() == true
        }

        override fun unloadModel() {
            synchronized(this@SentenceGuessService) { inference?.unloadModel() }
        }

        override fun guess(
            candidate: String?,
            rawInput: String?,
            reading: String?,
            precedingContext: String?,
            inputKind: String?,
            doublePinyinScheme: String?,
            traditional: Boolean,
            encodedNeighbors: String?,
            protectedWords: Array<out String>?,
        ): String {
            cancelIdleRelease()
            return try {
                val cand = candidate.orEmpty()
                val raw = rawInput.orEmpty()
                if (cand.isEmpty() || raw.isEmpty()) return ""
                val scheme = DoublePinyinScheme.entries.firstOrNull {
                    it.name.equals(doublePinyinScheme, ignoreCase = true)
                } ?: DoublePinyinScheme.XIAOHE
                val protectedSet = if (protectedWords.isNullOrEmpty()) {
                    emptySet()
                } else {
                    protectedWords.asSequence().filter { it.isNotEmpty() }.toHashSet()
                }
                shared().guess(
                    candidate = cand,
                    rawInput = raw,
                    reading = reading.orEmpty(),
                    precedingContext = precedingContext.orEmpty(),
                    inputKind = GuessInputKind.of(inputKind),
                    doublePinyinScheme = scheme,
                    traditional = traditional,
                    encodedNeighbors = encodedNeighbors.orEmpty(),
                    protectedWords = protectedSet,
                )
            } catch (_: Throwable) {
                ""
            } finally {
                scheduleIdleRelease()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) {
            cancelIdleRelease()
            releaseInference()
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cancelIdleRelease()
        releaseInference()
        return false
    }

    override fun onDestroy() {
        cancelIdleRelease()
        releaseInference()
        super.onDestroy()
    }

    private fun cancelIdleRelease() {
        idleHandler.removeCallbacks(idleReleaseRunnable)
    }

    private fun scheduleIdleRelease() {
        cancelIdleRelease()
        idleHandler.postDelayed(idleReleaseRunnable, IDLE_RELEASE_MS)
    }

    private fun releaseInference() {
        synchronized(this@SentenceGuessService) {
            inference?.close()
            inference = null
        }
    }

    private fun shared(): SentenceGuessInference = synchronized(this) {
        inference ?: SentenceGuessInference(applicationContext).also { inference = it }
    }

    private companion object {
        const val IDLE_RELEASE_MS = 300_000L
    }
}
