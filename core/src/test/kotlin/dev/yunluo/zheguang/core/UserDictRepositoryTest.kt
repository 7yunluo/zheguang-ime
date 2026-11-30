// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class UserDictRepositoryTest {

    private fun repository(): UserDictRepository =
        UserDictRepository(Files.createTempDirectory("userdict").toFile())

    @Test
    fun `添加修改与删除手动词`() {
        val repo = repository()
        repo.add("晢珖", "zhe guang", 2)
        repo.add("晢珖", "zhe guang", 3)
        assertEquals(5, repo.baseEntries().single().count)

        repo.update("晢珖", "zhe guang", "晢珖输入法", "zhe guang shu ru fa", 7)
        assertEquals("晢珖输入法", repo.baseEntries().single().word)
        assertEquals(7, repo.baseEntries().single().count)

        repo.delete("晢珖输入法", "zhe guang shu ru fa")
        assertTrue(repo.baseEntries().isEmpty())
    }

    @Test
    fun `导入合并与覆盖`() {
        val repo = repository()
        repo.add("晢珖", "zhe guang", 1)
        repo.importText("测试\tce shi\t2\n", replace = false)
        assertEquals(2, repo.baseEntries().size)

        repo.importText("输入法\tshu ru fa\t3\n", replace = true)
        assertEquals(1, repo.baseEntries().size)
        assertEquals("输入法", repo.baseEntries().single().word)
    }

    @Test
    fun `学习词与手动词合在用户词库里`() {
        val repo = repository()
        repo.add("晢珖", "zhe guang", 1)
        repo.learn("输入法", "shu ru fa", 2)
        assertEquals(2, repo.userEntries().size)
        assertEquals(1, repo.learnedEntries().size)
        assertEquals(2, repo.summary().userCount)

        // 学词不改推给 rime 的版本，避免每学一个词就重建自定义短语
        val version = repo.version()
        repo.learn("晢珖键盘", "zhe guang jian pan", 1)
        assertEquals(version, repo.version())
    }

    @Test
    fun `删词连用户词库与各份词库一起删`() {
        val repo = repository()
        repo.add("测试词", "ce shi ci", 1)
        repo.learn("学习词", "xue xi ci", 1)
        repo.installDictionary(
            UserDictRepository.DictionaryMeta("user-a", "导入的用户词库", "导入", "本地文件", UserDictRepository.SOURCE_USER),
            "测试词\tce shi ci\t3\n别的\tbie de\t1\n",
        )
        repo.installDictionary(
            UserDictRepository.DictionaryMeta("list-a", "下载的词库", "下载", "MIT"),
            "测试词\tce shi ci\t3\n再一个\tzai yi ge\t1\n",
        )

        val result = repo.deleteWordEverywhere("测试词")

        assertTrue(result.manual)
        assertFalse(result.learned)
        assertTrue(result.deleted)
        assertEquals(setOf("导入的用户词库", "下载的词库"), result.dictionaryTitles.toSet())
        assertTrue(repo.baseEntries().isEmpty())
        // 学习词只在删到它时才算删过
        assertEquals(1, repo.learnedEntries().size)
        assertEquals(setOf("别的"), repo.dictionaryEntries("user-a").map { it.word }.toSet())
        assertEquals(setOf("再一个"), repo.dictionaryEntries("list-a").map { it.word }.toSet())
        // 词库条数跟着清单一起更新
        assertEquals(1, repo.dictionaries().first { it.id == "user-a" }.count)

        val learned = repo.deleteWordEverywhere("学习词")
        assertTrue(learned.learned)
        assertFalse(learned.manual)
        // 导入的用户词库算用户词库的一部分，剩下的词还在
        assertEquals(listOf("别的"), repo.userEntries().map { it.word })
    }

    @Test
    fun `词库启停与删除不影响用户词库`() {
        val repo = repository()
        repo.add("晢珖", "zhe guang", 1)
        val meta = UserDictRepository.DictionaryMeta("it", "IT", "互联网词汇", "MIT")
        repo.installDictionary(meta, "字符串\tzi fu chuan\t100\n初始化\tchu shi hua\t50\n")
        assertEquals(2, repo.dictionaries().single().count)
        assertEquals(1, repo.userEntries().size)
        // 静态层只装词库，手动词走用户词典那条路
        assertEquals(2, repo.staticEntries().size)

        repo.setDictionaryEnabled("it", false)
        assertTrue(repo.staticEntries().isEmpty())
        assertEquals(1, repo.userEntries().size)

        repo.setDictionaryEnabled("it", true)
        repo.removeDictionary("it")
        assertTrue(repo.dictionaries().isEmpty())
        assertTrue(repo.staticEntries().isEmpty())
    }

    @Test
    fun `导入的词库单独成库`() {
        val repo = repository()
        repo.add("晢珖", "zhe guang", 1)
        val meta = UserDictRepository.DictionaryMeta(
            id = "import-1",
            title = "我的词表",
            summary = "导入",
            license = "本地文件",
            source = UserDictRepository.SOURCE_IMPORT,
        )
        repo.installDictionary(meta, "内卷\tnei juan\t9\n")
        assertEquals(UserDictRepository.SOURCE_IMPORT, repo.dictionaries().single().source)
        assertEquals(1, repo.userEntries().size)
        assertEquals("内卷", repo.dictionaryEntries("import-1").single().word)
    }

    @Test
    fun `导入的用户词库单独成库`() {
        val repo = repository()
        repo.add("晢珖", "zhe guang", 1)
        val meta = UserDictRepository.DictionaryMeta(
            id = "user-frost",
            title = "rime_frost",
            summary = "从 rime userdb 导入",
            license = "本地文件",
        )
        val imported = repo.importUserWords(
            meta,
            listOf(UserWordEntry("阿里云", "a li yun", 130), UserWordEntry("啊", "a", 2817)),
        )
        assertEquals(UserDictRepository.SOURCE_USER, imported.source)
        assertEquals(2, imported.count)
        assertEquals(listOf("user-frost"), repo.importedDictionaries().map { it.id })
        assertTrue(repo.wordlistDictionaries().isEmpty())
        assertEquals(2, repo.importedEntries().size)
        // 导入的用户词库不写进手动词，但要喂给引擎
        assertEquals(listOf("晢珖"), repo.baseEntries().map { it.word })
        assertEquals(2, repo.staticEntries().size)
        val summary = repo.summary()
        assertEquals(1, summary.imported)
        assertEquals(2, summary.importedWords)
        assertEquals(0, summary.dictionaries)

        // 再导一份是两份，互不合并
        repo.importUserWords(meta.copy(id = "user-ice", title = "rime_ice"), listOf(UserWordEntry("内卷", "nei juan", 9)))
        assertEquals(2, repo.importedDictionaries().size)
        assertEquals(3, repo.importedEntries().size)

        // 停用一份就不算进引擎
        repo.setDictionaryEnabled("user-ice", false)
        assertEquals(2, repo.importedEntries().size)
        repo.removeDictionary("user-ice")
        assertEquals(2, repo.importedEntries().size)
        assertEquals(1, repo.importedDictionaries().size)
    }

    @Test
    fun `改删一份词库里的单条`() {
        val repo = repository()
        repo.installDictionary(
            UserDictRepository.DictionaryMeta("net", "网络", "热词", "MIT"),
            "内卷\tnei juan\t9\n躺平\ttang ping\t8\n",
        )
        assertEquals(2, repo.dictionaries().single().count)

        repo.updateDictionaryEntry("net", "内卷", "nei juan", "内卷化", "nei juan hua", 12)
        val updated = repo.dictionaryEntries("net")
        assertEquals(listOf("内卷化", "躺平"), updated.map { it.word }.sortedBy { it != "内卷化" })
        assertEquals(12, updated.first { it.word == "内卷化" }.count)
        assertEquals(2, repo.dictionaries().single().count)

        repo.removeDictionaryEntry("net", "躺平", "tang ping")
        assertEquals(listOf("内卷化"), repo.dictionaryEntries("net").map { it.word })
        assertEquals(1, repo.dictionaries().single().count)
    }

    @Test
    fun `词库有变动就请求重建短语表`() {
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val changes = java.util.concurrent.atomic.AtomicInteger()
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
            val repo = repository()
            // 手动词走用户词典：只通知观察者，静态表不用重建
            repo.add("晢珖", "zhe guang", 1)
            assertEquals(0, requests.get())
            assertTrue(changes.get() >= 1)

            // 学词同理，别为它重建几十万行
            val afterAdd = changes.get()
            repo.learn("输入法", "shu ru fa", 1)
            assertEquals(0, requests.get())
            assertTrue(changes.get() > afterAdd)

            repo.installDictionary(
                UserDictRepository.DictionaryMeta("net", "网络", "热词", "MIT"),
                "内卷\tnei juan\t9\n",
            )
            val afterInstall = requests.get()
            assertTrue(afterInstall > 0)

            repo.setDictionaryEnabled("net", false)
            assertTrue(requests.get() > afterInstall)

            val afterToggle = requests.get()
            repo.removeDictionary("net")
            assertTrue(requests.get() > afterToggle)
        } finally {
            UserDictSync.install(object : UserDictSync.Handler {
                override fun request() = Unit
            })
            UserDictSync.installObserver(null)
        }
    }

    @Test
    fun `静态层只装词库学词与手动词各走各的`() {
        val repo = repository()
        repo.add("晢珖", "zhe guang", 1)
        repo.learn("输入法", "shu ru fa", 1)
        repo.installDictionary(
            UserDictRepository.DictionaryMeta("net", "网络", "热词", "MIT"),
            "内卷\tnei juan\t9\n",
        )

        // 静态表只装词库词，手动词与学习词写用户词典
        assertEquals(setOf("内卷"), repo.staticEntries().map { it.word }.toSet())
        assertFalse(repo.staticText().contains("晢珖"))
        assertFalse(repo.staticText().contains("输入法"))
        assertEquals(setOf("晢珖", "输入法"), repo.ownEntries().map { it.word }.toSet())
        // 降级用的整份文本里三样都在
        assertEquals(
            setOf("晢珖", "输入法", "内卷"),
            UserWords.parse(repo.fullText()).map { it.word }.toSet(),
        )
    }

    @Test
    fun `静态层版本不随学词变而用户词指纹随它变`() {
        val repo = repository()
        repo.installDictionary(
            UserDictRepository.DictionaryMeta("net", "网络", "热词", "MIT"),
            "内卷\tnei juan\t9\n",
        )
        val static = repo.staticVersion()
        val own = repo.ownStamp()

        repo.learn("输入法", "shu ru fa", 1)
        repo.add("晢珖", "zhe guang", 1)
        assertEquals(static, repo.staticVersion())
        assertNotEquals(own, repo.ownStamp())

        // 词库变了静态层版本才跟着变
        repo.installDictionary(
            UserDictRepository.DictionaryMeta("net2", "网络二", "热词", "MIT"),
            "躺平\ttang ping\t8\n",
        )
        assertNotEquals(static, repo.staticVersion())
    }

    @Test
    fun `静态层流式遍历与多份词库合并`() {
        val repo = repository()
        repo.installDictionary(
            UserDictRepository.DictionaryMeta("net", "网络", "热词", "MIT"),
            "内卷\tnei juan\t9\n躺平\ttang ping\t5\n",
        )
        repo.importUserWords(
            UserDictRepository.DictionaryMeta("user-a", "导入", "导入", "本地文件"),
            listOf(UserWordEntry("内卷", "nei juan", 20), UserWordEntry("摸鱼", "mo yu", 7)),
        )
        val first = repo.staticText()
        assertEquals(first, repo.staticText())

        val streamed = ArrayList<UserWordEntry>()
        repo.forEachStaticEntry { w, p, c -> streamed.add(UserWordEntry(w, p, c)) }
        assertEquals(
            listOf(
                UserWordEntry("摸鱼", "mo yu", 7),
                UserWordEntry("内卷", "nei juan", 20),
                UserWordEntry("躺平", "tang ping", 5),
            ),
            streamed,
        )

        // 全量流式遍历：手动/学习词与导入用户词库同词频相加，再与下载词表取较大词频
        repo.add("内卷", "nei juan", 3)
        repo.learn("躺平", "tang ping", 2)
        repo.add("自造词", "zi zao ci", 4)
        val full = ArrayList<UserWordEntry>()
        repo.forEachFullEntry { w, p, c -> full.add(UserWordEntry(w, p, c)) }
        assertEquals(
            listOf(
                UserWordEntry("摸鱼", "mo yu", 7),
                UserWordEntry("内卷", "nei juan", 23),
                UserWordEntry("躺平", "tang ping", 5),
                UserWordEntry("自造词", "zi zao ci", 4),
            ),
            full,
        )

        repo.setDictionaryEnabled("net", false)
        repo.setDictionaryEnabled("user-a", false)
        assertTrue(repo.staticText().isEmpty())
    }

    @Test
    fun `共享实例与无序旧词库文件兜底归并`() {
        val dir = Files.createTempDirectory("userdict-shared").toFile()
        assertSame(UserDictRepository.shared(dir), UserDictRepository.shared(dir))

        val repo = UserDictRepository(dir)
        repo.installDictionary(
            UserDictRepository.DictionaryMeta("legacy", "旧词库", "旧格式", "MIT"),
            "内卷\tnei juan\t9\n",
        )
        // 模拟一份未按 (拼音, 词面) 排序且带繁体和注释的旧词库文件
        java.io.File(dir, "dicts/legacy.txt").writeText(
            "# comment\n電腦\tdian nao\t12\n阿狸\ta li\t3\n电脑\tdian nao\t5\n",
            Charsets.UTF_8,
        )
        val streamed = ArrayList<UserWordEntry>()
        repo.forEachStaticEntry { w, p, c -> streamed.add(UserWordEntry(w, p, c)) }
        assertEquals(
            listOf(
                UserWordEntry("阿狸", "a li", 3),
                UserWordEntry("电脑", "dian nao", 12),
            ),
            streamed,
        )

        // 规范有序文件的流式 SHA-256 与内存版 canonicalEntriesHash 逐字节一致
        val canonicalRepo = repository()
        canonicalRepo.importUserWords(
            UserDictRepository.DictionaryMeta("user-hash", "哈希校验", "导入", "本地文件"),
            listOf(
                UserWordEntry("晢珖", "zhe guang", 9),
                UserWordEntry("阿里云", "a li yun", 130),
                UserWordEntry("测试", "ce shi", 2),
            ),
        )
        val manifestFromFile = canonicalRepo.syncManifest()
        val manifestFromSnapshot = SyncShards.manifestOf(canonicalRepo.syncSnapshot())
        assertEquals(manifestFromSnapshot.dictionaries, manifestFromFile.dictionaries)
    }

    @Test
    fun `改导入词库里的某一条写回那份词库`() {
        val repo = repository()
        val meta = UserDictRepository.DictionaryMeta(
            id = "user-a",
            title = "rime_frost",
            summary = "从 rime userdb 导入",
            license = "本地文件",
        )
        repo.importUserWords(meta, listOf(UserWordEntry("阿里云", "a li yun", 130)))

        assertEquals(listOf("user-a"), repo.importedDictionaryIdsOf("阿里云", "a li yun"))
        assertEquals(1, repo.updateImportedEntry("阿里云", "a li yun", "阿里云盘", "a li yun pan", 7))

        // 写回的是那份导入词库，来源不变，条数不变
        assertEquals(listOf("阿里云盘"), repo.dictionaryEntries("user-a").map { it.word })
        assertEquals(1, repo.dictionaries().first { it.id == "user-a" }.count)
        val entry = repo.userEntries().single()
        assertEquals("阿里云盘", entry.word)
        assertEquals(7, entry.count)

        // 停用的份不参与
        repo.setDictionaryEnabled("user-a", false)
        assertTrue(repo.importedDictionaryIdsOf("阿里云盘", "a li yun pan").isEmpty())
    }

    @Test
    fun `导入词库的词条自己缓存`() {
        val repo = repository()
        val meta = UserDictRepository.DictionaryMeta(
            id = "user-frost",
            title = "rime_frost",
            summary = "从 rime userdb 导入",
            license = "本地文件",
        )
        repo.importUserWords(meta, listOf(UserWordEntry("阿里云", "a li yun", 130)))
        val first = repo.importedEntries()
        // 同一个实例：弹键盘时谁再要都不会重读几十万条
        assertSame(first, repo.importedEntries())

        // 学词与改手动词只写用户词库，不该让导入词库跟着重读
        repo.learn("输入法", "shu ru fa", 1)
        repo.add("晢珖", "zhe guang", 1)
        assertSame(first, repo.importedEntries())

        // 动词库才重读
        repo.setDictionaryEnabled("user-frost", false)
        assertTrue(repo.importedEntries().isEmpty())
        repo.setDictionaryEnabled("user-frost", true)
        assertEquals(1, repo.importedEntries().size)
    }

    @Test
    fun `导出用户词库含导入的词`() {
        val repo = repository()
        repo.add("晢珖", "zhe guang", 1)
        repo.learn("输入法", "shu ru fa", 1)
        repo.importUserWords(
            UserDictRepository.DictionaryMeta("user-a", "rime_frost", "从 rime userdb 导入", "本地文件"),
            listOf(UserWordEntry("阿里云", "a li yun", 130)),
        )
        repo.installDictionary(
            UserDictRepository.DictionaryMeta("net", "网络", "热词", "MIT"),
            "内卷\tnei juan\t9\n",
        )
        val restored = UserWords.parse(repo.userText())
        assertEquals(setOf("晢珖", "输入法", "阿里云"), restored.map { it.word }.toSet())
    }

    @Test
    fun `导入的词并进用户词库且次数会加上学到的`() {
        val repo = repository()
        repo.importUserWords(
            UserDictRepository.DictionaryMeta("user-a", "rime_frost", "从 rime userdb 导入", "本地文件"),
            listOf(UserWordEntry("阿里云", "a li yun", 130)),
        )
        // 导入的词就是用户词库里的词
        assertEquals(listOf("阿里云"), repo.userEntries().map { it.word })

        // 学一次，次数在导入带进来的起始值上累加，不会停在 130
        repo.learn("阿里云", "a li yun", 1)
        assertEquals(131, repo.userEntries().single().count)

        // 手动词与导入的词同名时也相加；手动词与学习词之间仍取较大的那个
        repo.add("阿里云", "a li yun", 2)
        assertEquals(132, repo.userEntries().single().count)

        // 下载的词表不算用户词库，同词只取次数较大的那个，不重复计数
        repo.installDictionary(
            UserDictRepository.DictionaryMeta("net", "网络", "热词", "MIT"),
            "阿里云\ta li yun\t9\n",
        )
        // 导入的用户词库那份在静态层，带着自己的次数；手动词与学习词另走用户词典
        assertEquals(130, repo.staticEntries().single { it.word == "阿里云" }.count)
        assertEquals(132, UserWords.parse(repo.fullText()).single { it.word == "阿里云" }.count)
    }

    @Test
    fun `旧的下载目录会迁移`() {
        val root = Files.createTempDirectory("userdict").toFile()
        val legacy = root.resolve("downloads").apply { mkdirs() }
        legacy.resolve("net.txt").writeText("内卷\tnei juan\t9\n")
        root.resolve("downloads.tsv").writeText("net\t网络\t热词\tMIT\t1\t1\t12\n")

        val repo = UserDictRepository(root)
        assertEquals("网络", repo.dictionaries().single().title)
        assertTrue(root.resolve("dicts").isDirectory)
        assertFalse(root.resolve("downloads").exists())
    }

    @Test
    fun `摘要按合并后的用户词库计数`() {
        val repo = repository()
        repo.add("晢珖", "zhe guang", 1)
        repo.learn("晢珖", "zhe guang", 3)
        repo.learn("输入法", "shu ru fa", 1)

        val summary = repo.summary()
        assertEquals(1, summary.manual)
        assertEquals(1, summary.learned)
        assertEquals(repo.userEntries().size, summary.userCount)
    }

    @Test
    fun `同一个词库目录的并发写入不丢词`() {
        val root = Files.createTempDirectory("userdict").toFile()
        val workers = 8
        val perWorker = 20
        val threads = (0 until workers).map { worker ->
            Thread {
                val repo = UserDictRepository(root)
                repeat(perWorker) { index ->
                    repo.add("词$worker-$index", "ci " + ('a' + worker) + ('a' + index), 1)
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }

        val repo = UserDictRepository(root)
        assertEquals(workers * perWorker, repo.baseEntries().size)
        assertTrue(root.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun `繁体学习词按简体落盘`() {
        val repo = repository()
        repo.learn("電腦", "dian nao", 2)
        repo.learn("电脑", "dian nao", 3)
        val entry = repo.learnedEntries().single()
        assertEquals("电脑", entry.word)
        assertEquals(5, entry.count)
        assertEquals("电脑", repo.userEntries().single().word)
    }

    @Test
    fun `繁体手动词与词库条目都归一成简体`() {
        val repo = repository()
        repo.add("臺灣", "tai wan", 1)
        assertEquals("台湾", repo.baseEntries().single().word)
        repo.installDictionary(
            UserDictRepository.DictionaryMeta("t", "测试", "", "MIT"),
            "頭髮\t tou fa\t 4\n",
        )
        assertEquals("头发", repo.dictionaryEntries("t").single().word)
        repo.deleteWordEverywhere("臺灣")
        assertTrue(repo.baseEntries().isEmpty())
    }

    @Test
    fun `老词库里的繁体词第一次打开就归成简体`() {
        val root = Files.createTempDirectory("userdict").toFile()
        root.resolve("learned.txt").writeText("電腦\tdian nao\t3\n电脑\tdian nao\t2\n")
        root.resolve("user_words.txt").writeText("臺灣\ttai wan\t1\n")
        val repo = UserDictRepository(root)
        assertEquals(listOf("电脑"), repo.learnedEntries().map { it.word })
        assertEquals(3, repo.learnedEntries().single().count)
        assertEquals(listOf("台湾"), repo.baseEntries().map { it.word })
        // 迁移只跑一次：标记文件写过之后再打开不会重复改写
        assertTrue(root.resolve("han_variants.v1").isFile)
        val again = UserDictRepository(root)
        assertEquals(listOf("电脑"), again.learnedEntries().map { it.word })
    }

    @Test
    fun `addStaticWordsTo 与 staticEntries 的词面集合完全一致`() {
        val repo = repository()
        repo.importUserWords(
            UserDictRepository.DictionaryMeta("user-a", "导入A", "", ""),
            listOf(UserWordEntry("云词一", "yun ci yi", 2), UserWordEntry("共享词", "gong xiang ci", 3)),
        )
        repo.importUserWords(
            UserDictRepository.DictionaryMeta("user-b", "导入B", "", ""),
            listOf(UserWordEntry("共享词", "gong xiang ci", 5)),
        )
        repo.installDictionary(
            UserDictRepository.DictionaryMeta("dl-1", "下载", "", "MIT"),
            "下载词\txia zai ci\t1\n",
        )
        repo.installDictionary(
            UserDictRepository.DictionaryMeta("dl-off", "停用", "", "MIT"),
            "停用词\tting yong ci\t1\n",
        )
        repo.setDictionaryEnabled("dl-off", false)

        val collected = HashSet<String>()
        repo.addStaticWordsTo(collected)
        assertEquals(repo.staticEntries().map { it.word }.toSet(), collected)
        assertEquals(setOf("user-a", "user-b"), repo.importedDictionaryIdsOf("共享词", "gong xiang ci").toSet())
    }
}
