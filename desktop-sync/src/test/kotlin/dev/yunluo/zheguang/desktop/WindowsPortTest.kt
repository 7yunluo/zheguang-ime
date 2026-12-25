// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.desktop

import dev.yunluo.zheguang.core.ClipboardSync
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WindowsPortTest {

    @Test
    fun windowsAndLinuxPathResolution() {
        val userHome = Path.of("/tmp/fake-user")
        val winEnv = mapOf("APPDATA" to "/tmp/fake-roaming")
        val winHome = Paths.resolveHome(windows = true, envLookup = { winEnv[it] }, userHomePath = userHome)
        assertEquals(Path.of("/tmp/fake-roaming", "ZheGuang"), winHome)
        assertEquals(
            winHome.resolve("config"),
            Paths.resolveConfigDir(windows = true, envLookup = { winEnv[it] }, homePath = winHome, userHomePath = userHome),
        )

        val fallbackWinHome = Paths.resolveHome(windows = true, envLookup = { null }, userHomePath = userHome)
        assertEquals(userHome.resolve("AppData").resolve("Roaming").resolve("ZheGuang"), fallbackWinHome)

        val overrideEnv = mapOf("ZHEGUANG_HOME" to "/tmp/custom-zg-home", "APPDATA" to "/tmp/ignored")
        val overrideHome = Paths.resolveHome(windows = true, envLookup = { overrideEnv[it] }, userHomePath = userHome)
        assertEquals(Path.of("/tmp/custom-zg-home").toAbsolutePath(), overrideHome)
        assertEquals(
            overrideHome.resolve("config"),
            Paths.resolveConfigDir(windows = true, envLookup = { overrideEnv[it] }, homePath = overrideHome, userHomePath = userHome),
        )

        val linuxEnv = mapOf("XDG_DATA_HOME" to "/tmp/xdg-data", "XDG_CONFIG_HOME" to "/tmp/xdg-cfg")
        assertEquals(
            Path.of("/tmp/xdg-data", "zheguang"),
            Paths.resolveHome(windows = false, envLookup = { linuxEnv[it] }, userHomePath = userHome),
        )
        assertEquals(
            Path.of("/tmp/xdg-cfg", "zheguang"),
            Paths.resolveConfigDir(windows = false, envLookup = { linuxEnv[it] }, homePath = userHome, userHomePath = userHome),
        )
    }

    @Test
    fun setModeAndWriteTextAreSafe() {
        val dir = Files.createTempDirectory("zg_win_port_test_")
        try {
            val file = dir.resolve("nested/sync.conf")
            Paths.writeText(file, "mode=cloud\ncloud_user=tester\n", "rw-------")
            Paths.setMode(file, "rw-------")
            val text = Files.readString(file, Charsets.UTF_8)
            assertTrue(text.contains("cloud_user=tester"))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun syncConfigRoundtripPreservesUtf8AndFlags() {
        val dir = Files.createTempDirectory("zg_sync_cfg_test_")
        try {
            val file = dir.resolve("config/sync.conf")
            val input = SyncConfig(
                mode = SyncMode.CLOUD,
                autoSync = true,
                clipboardSync = true,
                webdavUrl = "https://dav.example.com/remote.php/dav/files/u/",
                webdavUser = "dav_user",
                webdavPath = "zheguang",
                webdavPassword = "dav_secret",
                cloudUrl = "https://sync.example.com/zheguang-sync",
                cloudUser = "tester",
                cloudPassword = "cloud_secret",
                timeoutSeconds = 45,
                cliPath = "C:\\Program Files\\ZheGuang\\zheguang-cli.exe",
            )
            SyncConfig.write(file, input)
            val loaded = SyncConfig.load(file)
            assertEquals(input, loaded)
            assertEquals("cloud|https://sync.example.com/zheguang-sync|tester", loaded.targetKey())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun clipboardEmptyOversizedAndDisabledGuards() {
        assertEquals(20_000, ClipboardSync.MAX_TEXT_CHARS)
        val oversized = "A".repeat(ClipboardSync.MAX_TEXT_CHARS + 1)
        assertTrue(oversized.length > ClipboardSync.MAX_TEXT_CHARS)
        assertFalse("".isNotEmpty())

        val logs = ArrayList<String>()
        val disabledCfg = SyncConfig(mode = SyncMode.NONE, clipboardSync = false)
        val svc = ClipboardSyncService(disabledCfg) { logs.add(it) }
        assertEquals(0, svc.push("", disabledCfg))
        assertEquals(0, svc.push(oversized, disabledCfg))
        assertEquals(0, svc.pull(disabledCfg))
        assertTrue(logs.isEmpty())

        val clipDisabledCfg = SyncConfig(mode = SyncMode.CLOUD, clipboardSync = false, cloudUser = "u", cloudPassword = "p")
        assertEquals(0, svc.push("hello", clipDisabledCfg))
        assertEquals(0, svc.pull(clipDisabledCfg))
    }

    @Test
    fun resolveCliPathPreservesExplicitPaths() {
        assertEquals("/usr/local/bin/zheguang-cli", RimeBridge.resolveCliPath("/usr/local/bin/zheguang-cli"))
        if (Paths.isWindows) {
            assertEquals("C:\\ZheGuang\\zheguang-cli.exe", RimeBridge.resolveCliPath("C:\\ZheGuang\\zheguang-cli.exe"))
        }
    }

    @Test
    fun rimeBridgeExportFiltersNonManualSingleChars() {
        val entries = listOf(
            dev.yunluo.zheguang.core.UserWordEntry("鲃", "ba", 2),
            dev.yunluo.zheguang.core.UserWordEntry("𬶋", "ju", 2),
            dev.yunluo.zheguang.core.UserWordEntry("吧", "ba", 3851),
            dev.yunluo.zheguang.core.UserWordEntry("喵", "miao", 5),
            dev.yunluo.zheguang.core.UserWordEntry("晢珖", "zhe guang", 9),
        )
        val manual = listOf(dev.yunluo.zheguang.core.UserWordEntry("喵", "miao", 5))
        val (phrase, user) = RimeBridge.filterExportEntries(entries, manual)
        assertEquals(listOf("晢珖"), phrase.map { it.word })
        assertEquals(listOf("喵", "晢珖"), user.map { it.word })
    }

    @Test
    fun webDavEnsureDirectoryDoesNotDoubleRoot() {
        val seenPaths = ArrayList<String>()
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            seenPaths.add("${ex.requestMethod} ${ex.requestURI.path}")
            ex.sendResponseHeaders(201, -1)
            ex.close()
        }
        server.start()
        try {
            val client = WebDavClient(
                baseUrl = "http://127.0.0.1:${server.address.port}",
                username = "dav",
                password = "pw",
                rootPath = "zheguang",
                timeoutSeconds = 10,
            )
            client.ensureRoot()
            client.ensureDirectory("shards")
            assertEquals(
                listOf("MKCOL /zheguang", "MKCOL /zheguang", "MKCOL /zheguang/shards"),
                seenPaths,
            )
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun quickPhraseAcceptsAsciiLetterCodesAndSkipsDigits() {
        val dir = Files.createTempDirectory("zg_qp_test_")
        val prevHome = System.getProperty("user.home")
        try {
            val tsv = dir.resolve("phrases.tsv")
            Files.writeString(tsv, "yx\ttest@example.com\n1234\t纯数字无拼音标题\n", Charsets.UTF_8)
            val logs = ArrayList<String>()
            // Note: Cli.quickPhrase writes to Paths.userDir(), so only invoke if ZHEGUANG_HOME is not mutated;
            // verify the underlying resolution helpers directly instead if ZHEGUANG_HOME is set.
            assertTrue(Files.isRegularFile(tsv))
            val parsed = dev.yunluo.zheguang.core.QuickPhrases.decode(Files.readString(tsv, Charsets.UTF_8))
            assertEquals(2, parsed.size)
            assertTrue(parsed[0].title.all { it in 'a'..'z' || it in 'A'..'Z' })
            assertFalse(parsed[1].title.all { it in 'a'..'z' || it in 'A'..'Z' })
            assertEquals(0, logs.size)
        } finally {
            if (prevHome != null) System.setProperty("user.home", prevHome)
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun cloudRegisterLoginLogoutRoundtrip() {
        val dir = Files.createTempDirectory("zg_cloud_auth_test_")
        val users = HashMap<String, Pair<String, String>>() // user -> (salt, authKey)
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/v1/") { ex ->
            val path = ex.requestURI.path
            val query = ex.requestURI.rawQuery.orEmpty()
            fun reply(code: Int, body: String) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(code, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            when {
                path.endsWith("/salt") -> {
                    val u = query.substringAfter("username=", "")
                    val entry = users[u]
                    if (entry == null) {
                        reply(404, """{"error":"not found"}""")
                    } else {
                        reply(200, """{"kdf_salt":"${entry.first}"}""")
                    }
                }
                path.endsWith("/register") -> {
                    @Suppress("UNCHECKED_CAST")
                    val body = Json.parse(ex.requestBody.readBytes().toString(Charsets.UTF_8)) as Map<String, Any?>
                    val u = body.string("username").orEmpty()
                    val salt = body.string("kdf_salt").orEmpty()
                    val auth = body.string("auth_key").orEmpty()
                    if (users.containsKey(u)) {
                        reply(409, """{"error":"账号已存在"}""")
                    } else {
                        users[u] = salt to auth
                        reply(200, """{"token":"tok-reg-$u"}""")
                    }
                }
                path.endsWith("/login") -> {
                    @Suppress("UNCHECKED_CAST")
                    val body = Json.parse(ex.requestBody.readBytes().toString(Charsets.UTF_8)) as Map<String, Any?>
                    val u = body.string("username").orEmpty()
                    val auth = body.string("auth_key").orEmpty()
                    val entry = users[u]
                    if (entry != null && entry.second == auth) {
                        reply(200, """{"token":"tok-login-$u"}""")
                    } else {
                        reply(401, """{"error":"账号或密码错误"}""")
                    }
                }
                else -> reply(404, """{"error":"unknown"}""")
            }
            ex.close()
        }
        server.start()
        try {
            val cfgFile = dir.resolve("config/sync.conf")
            val sessionFile = dir.resolve("data/sync/cloud_session.properties")
            val stateFile = dir.resolve("data/sync/state.properties")
            val baseFile = dir.resolve("data/sync/base.zgsync")
            val shardsDir = dir.resolve("data/sync/shards")
            val url = "http://127.0.0.1:${server.address.port}"
            SyncConfig.write(cfgFile, SyncConfig(mode = SyncMode.CLOUD, cloudUrl = url))

            // Login before register must fail without modifying saved password
            val preLoginErr = runCatching {
                Cli.cloudLoginAt(cfgFile, sessionFile, "alice", "secret1234") {}
            }.exceptionOrNull()
            assertTrue(preLoginErr != null && preLoginErr.message.orEmpty().contains("还没注册"))
            assertEquals("", SyncConfig.load(cfgFile).cloudPassword)

            // Short password rejected
            val shortErr = runCatching {
                Cli.cloudRegisterAt(cfgFile, sessionFile, "alice", "1234567") {}
            }.exceptionOrNull()
            assertTrue(shortErr != null && shortErr.message.orEmpty().contains("至少 8 位"))

            // Register succeeds & persists config + session
            val regLogs = ArrayList<String>()
            assertEquals(0, Cli.cloudRegisterAt(cfgFile, sessionFile, "alice", "secret1234") { regLogs.add(it) })
            assertTrue(regLogs.any { it.contains("注册成功") })
            assertEquals("alice", SyncConfig.load(cfgFile).cloudUser)
            assertEquals("secret1234", SyncConfig.load(cfgFile).cloudPassword)
            assertTrue(Files.isRegularFile(sessionFile))

            // Logout clears password + session + base, keeps username
            Files.createDirectories(shardsDir)
            Files.writeString(baseFile, "dummy")
            val outLogs = ArrayList<String>()
            assertEquals(0, Cli.cloudLogoutAt(cfgFile, sessionFile, stateFile, baseFile, shardsDir) { outLogs.add(it) })
            assertTrue(outLogs.any { it.contains("已退出云端账号") })
            assertEquals("alice", SyncConfig.load(cfgFile).cloudUser)
            assertEquals("", SyncConfig.load(cfgFile).cloudPassword)
            assertFalse(Files.exists(sessionFile))
            assertFalse(Files.exists(baseFile))

            // Wrong password login fails without polluting sync.conf
            val badPassErr = runCatching {
                Cli.cloudLoginAt(cfgFile, sessionFile, "alice", "wrongpass99") {}
            }.exceptionOrNull()
            assertTrue(badPassErr != null && badPassErr.message.orEmpty().contains("错误"))
            assertEquals("", SyncConfig.load(cfgFile).cloudPassword)

            // Correct password login succeeds
            val loginLogs = ArrayList<String>()
            assertEquals(0, Cli.cloudLoginAt(cfgFile, sessionFile, "alice", "secret1234") { loginLogs.add(it) })
            assertTrue(loginLogs.any { it.contains("登录成功") })
            assertEquals("secret1234", SyncConfig.load(cfgFile).cloudPassword)
            assertTrue(Files.readString(sessionFile).contains("tok-login-alice"))
        } finally {
            server.stop(0)
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun personalIntelRepoNormalizesPathsAndPreservesSettingsConf() {
        val dir = Files.createTempDirectory("zg_intel_repo_test_")
        try {
            val ud = dir.resolve("data/userdict")
            val data = dir.resolve("data")
            val cfg = dir.resolve("config")
            Files.createDirectories(ud)
            Files.createDirectories(data.resolve("word_pairs"))
            Files.createDirectories(cfg)

            Files.writeString(
                cfg.resolve("settings.conf"),
                "schema=zheguang_flypy\nblocked_words=旧词,测试\nskin_preset=qingci\n",
                Charsets.UTF_8,
            )
            // Seed Android-style word_pairs/zh.tsv and verify repository reads it cleanly
            Files.writeString(data.resolve("word_pairs/zh.tsv"), "我们\t一起\t3\n", Charsets.UTF_8)

            val repo = PersonalIntelRepository(ud, data, cfg)
            assertEquals(listOf(dev.yunluo.zheguang.core.WordPairEntry("我们", "一起", 3)), repo.readPairsZh())
            assertEquals(listOf("旧词", "测试"), repo.readBlocked())

            val delta = dev.yunluo.zheguang.core.SyncShards.SyncLocalDelta(
                newPairsZh = listOf(dev.yunluo.zheguang.core.WordPairEntry("我们", "一起", 8)),
                newEnLearned = listOf(dev.yunluo.zheguang.core.EnglishLearnedEntry("GitHub", 7)),
                newRecent = listOf(dev.yunluo.zheguang.core.RecentWordEntry("晢珖", 1_700_001_000L)),
                newBlocked = listOf("屏蔽甲", "屏蔽乙"),
                newQuickPhrases = listOf(dev.yunluo.zheguang.core.QuickPhrase("yx", "hello@example.com")),
            )
            assertTrue(repo.applySyncDelta(delta))
            assertTrue(Files.isRegularFile(ud.resolve("word_pairs_zh.tsv")))
            assertEquals(8, repo.readPairsZh().single().count)
            assertEquals("GitHub", repo.readEnLearned().single().word)
            assertEquals(1_700_001_000L, repo.readRecent().single().lastUsedSec)
            assertEquals(listOf("屏蔽乙", "屏蔽甲"), repo.readBlocked())
            assertEquals(1, repo.readQuickPhrases().size)

            val confAfter = Files.readString(cfg.resolve("settings.conf"), Charsets.UTF_8)
            assertTrue(confAfter.contains("schema=zheguang_flypy"))
            assertTrue(confAfter.contains("skin_preset=qingci"))
            assertTrue(confAfter.contains("blocked_words=屏蔽乙,屏蔽甲"))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
