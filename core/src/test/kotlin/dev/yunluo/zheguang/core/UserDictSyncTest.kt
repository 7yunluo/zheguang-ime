// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals

/** 两条通道：词库要重建静态短语表，手动词与学习词只通知观察者。 */
class UserDictSyncTest {

    @Test
    fun `changed 只通知观察者而 request 两者都通知`() {
        val requests = AtomicInteger()
        val changes = AtomicInteger()
        val done = AtomicInteger()
        UserDictSync.install(object : UserDictSync.Handler {
            override fun request() {
                requests.incrementAndGet()
            }
        })
        UserDictSync.installObserver(object : UserDictSync.Observer {
            override fun onChanged() {
                changes.incrementAndGet()
            }
        })
        try {
            UserDictSync.changed()
            assertEquals(0, requests.get())
            assertEquals(1, changes.get())

            UserDictSync.request()
            assertEquals(1, requests.get())
            assertEquals(2, changes.get())

            UserDictSync.request { done.incrementAndGet() }
            assertEquals(3, changes.get())
            // 默认实现不回完成回调，计数按实现方的约定走
            assertEquals(0, done.get())
        } finally {
            UserDictSync.install(object : UserDictSync.Handler {
                override fun request() = Unit
            })
            UserDictSync.installObserver(null)
        }
    }
}
