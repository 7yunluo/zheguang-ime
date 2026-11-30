// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.desktop

import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.PrintStream
import kotlin.system.exitProcess

/** 命令行入口。 */
fun main(args: Array<String>) {
    if (Paths.isWindows || !Charsets.UTF_8.name().equals(System.getProperty("stdout.encoding"), ignoreCase = true)) {
        System.setOut(PrintStream(FileOutputStream(FileDescriptor.out), true, Charsets.UTF_8))
        System.setErr(PrintStream(FileOutputStream(FileDescriptor.err), true, Charsets.UTF_8))
    }
    val out: (String) -> Unit = { println(it) }
    val code = try {
        run(args.toList(), out)
    } catch (e: IOException) {
        System.err.println("出错了：${e.message}")
        1
    } catch (e: Exception) {
        System.err.println("出错了：${e.javaClass.simpleName}：${e.message}")
        1
    }
    exitProcess(code)
}

/** 按第一条参数分派命令。 */
private fun run(args: List<String>, out: (String) -> Unit): Int {
    val command = args.firstOrNull()
    val rest = args.drop(1)
    return when (command) {
        null, "help", "-h", "--help" -> {
            println(Cli.usage())
            0
        }
        "init" -> Cli.init(out)
        "import" -> Cli.importFiles(rest, out)
        "export" -> Cli.export(rest, out)
        "rime-import" -> Cli.rimeImport(out)
        "rime-export" -> Cli.rimeExport(out)
        "fuzzy" -> Cli.fuzzy(rest, out)
        "quick-phrase" -> Cli.quickPhrase(rest, out)
        "config" -> Cli.config(rest, out)
        "cloud-login" -> Cli.cloudLogin(rest, out)
        "cloud-register" -> Cli.cloudRegister(rest, out)
        "cloud-logout" -> Cli.cloudLogout(out)
        "webdav-test" -> Cli.webdavTest(out)
        "sync" -> Cli.sync(rest, out)
        "clipboard-push" -> Cli.clipboardPush(rest, out)
        "clipboard-pull" -> Cli.clipboardPull(out)
        "clipboard-watch" -> Cli.clipboardWatch(out)
        "status" -> Cli.status(out)
        else -> {
            System.err.println("不认识的命令：$command")
            println(Cli.usage())
            2
        }
    }
}
