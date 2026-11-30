// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.engine

import java.util.concurrent.ConcurrentHashMap

/**
 * 基于紧凑 [WordList] 的可变词集合，用来替代几十万词常驻几十 MB 的 `HashSet<String>`。
 *
 * 底表只占两个原始数组（30 万词约 3 MB / 4 个对象），会话期间的少量增删落在极小的并发增量集上；
 * 判存在（[contains]）零对象分配，线程安全。
 */
class CompactWordSet(private val base: WordList = WordList.EMPTY) : AbstractMutableSet<String>() {

    private val added: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val removed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override val size: Int
        get() = base.size + added.size - removed.size

    override fun contains(element: String): Boolean {
        if (element.isEmpty()) return false
        if (element in added) return true
        if (element in removed) return false
        return element in base
    }

    override fun add(element: String): Boolean {
        if (element.isEmpty()) return false
        if (removed.remove(element)) return true
        if (element in base) return false
        return added.add(element)
    }

    override fun remove(element: String): Boolean {
        if (element.isEmpty()) return false
        if (added.remove(element)) return true
        if (element !in base) return false
        return removed.add(element)
    }

    override fun iterator(): MutableIterator<String> {
        val snapshot = ArrayList<String>(size.coerceAtLeast(0))
        for (i in 0 until base.size) {
            val word = base.wordAt(i)
            if (word !in removed) snapshot.add(word)
        }
        snapshot.addAll(added)
        var cursor = 0
        var last: String? = null
        return object : MutableIterator<String> {
            override fun hasNext(): Boolean = cursor < snapshot.size
            override fun next(): String {
                val word = snapshot[cursor++]
                last = word
                return word
            }
            override fun remove() {
                val target = last ?: throw IllegalStateException()
                this@CompactWordSet.remove(target)
                last = null
            }
        }
    }

    companion object {
        /** 由可就地排序的词表构建紧凑词集。 */
        fun fromMutableList(words: MutableList<String>): CompactWordSet =
            CompactWordSet(WordList.fromMutableList(words))
    }
}
