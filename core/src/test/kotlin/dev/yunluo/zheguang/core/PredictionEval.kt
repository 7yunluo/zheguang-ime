// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import java.io.File

/**
 * 联想整链路评测：探针 + rime 预测段录制 → 各组配置下的联想行与目标名次。
 *
 * 事件格式（一行一个）：`EVAL<TAB>id<TAB>config<TAB>rank<TAB>候选|候选|…`，
 * `rank` 从 1 起、不在联想行里记 -1。融合走 `PredictionFusion`，与服务层同一份实现与参数。
 */

/** 探针：已经打出来的文字、上一条上屏的词与它的拼音、真正接下去的词。 */
private class Probe(
    val id: String,
    val context: String,
    val lastWord: String,
    val target: String,
    val split: String,
)

/** 一组要跑的配置；[wholeWordOverride] 为 null 时按上屏词的形状判。 */
private class Named(val name: String, val config: PredictionFusion.Config, val wholeWordOverride: Boolean? = null)

private val CONFIGS = listOf(
    Named("full", PredictionFusion.Config()),
    // 关掉本机自学习那一路（代理夹具），看它值多少
    Named("no_personal", PredictionFusion.Config(usePersonal = false)),
    // 静态表那一路：关掉、以及权重扫描
    Named("no_static", PredictionFusion.Config(useStatic = false)),
    Named("s080", PredictionFusion.Config(staticWeight = 0.8)),
    Named("s120", PredictionFusion.Config(staticWeight = 1.2)),
    Named("s180", PredictionFusion.Config(staticWeight = 1.8)),
    Named("no_func", PredictionFusion.Config(dropFunctionWords = true)),
    // 单字上文的行宽扫描
    Named("sc2", PredictionFusion.Config(singleCharLimit = 2)),
    Named("sc3", PredictionFusion.Config(singleCharLimit = 3)),
    Named("sc6", PredictionFusion.Config(singleCharLimit = 6)),
    // 权重扫描（自学习 / 连续表 / rime）
    Named("p120", PredictionFusion.Config(personalWeight = 1.2)),
    Named("c120", PredictionFusion.Config(continuationWeight = 1.2)),
    Named("c300", PredictionFusion.Config(continuationWeight = 3.0)),
    Named("r040", PredictionFusion.Config(rimeWeight = 0.4)),
    Named("r120", PredictionFusion.Config(rimeWeight = 1.2)),
    // 2026-11 之前的融法，用来量融合改口径的收益
    Named("old_max", PredictionFusion.Config(maxFusion = true)),
    Named("cont_only", PredictionFusion.Config(useRime = false, usePersonal = false, useStatic = false)),
    Named("rime_only", PredictionFusion.Config(useContinuation = false, useStatic = false, usePersonal = false)),
    Named("no_wholeword", PredictionFusion.Config(), wholeWordOverride = false),
    // 几路上文并进同一路（默认已经改成按次序取第一个有结果的，这组留作对照）
    Named("all_contexts", PredictionFusion.Config(allContexts = true)),
    // 多路上文各算一路、逐路降权
    Named("ctx_decay50", PredictionFusion.Config(perContextSignals = true, contextDecay = 0.5)),
)

fun main(args: Array<String>) {
    val options = parseArgs(args)
    val probesPath = options["probes"] ?: "eval/fixtures/prediction_cases.tsv"
    val rimePath = options["rime"]
    val outPath = options["out"]
    val dumpFusedPath = options["dump-fused"]
    val split = options["split"] ?: "all"
    val personal = options["personal"]?.let { readPersonal(File(it)) }
    val probes = readProbes(File(probesPath))
    if (probes.isEmpty()) {
        System.err.println("没有探针：$probesPath")
        kotlin.system.exitProcess(3)
    }
    val rime = rimePath?.let { readRime(File(it)) } ?: emptyMap()
    // 底表加载是这条链路最贵的一步（真机 662ms），改表长的时候要一起看
    val loadStart = System.nanoTime()
    ContinuationTable.warm()
    val loadMs = (System.nanoTime() - loadStart) / 1_000_000
    val heap = Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) / (1024 * 1024) }
    println("EVALINFO table_load_ms=$loadMs heap_mb=$heap")
    val events = ArrayList<String>(probes.size * CONFIGS.size)
    val fusedDump = if (dumpFusedPath != null) ArrayList<String>(probes.size) else null
    var evaluated = 0
    for (probe in probes) {
        if (split != "all" && probe.split != split) continue
        evaluated++
        val contexts = contextsOf(probe.context, probe.lastWord)
        val predictions = rime[probe.id].orEmpty()
        val naturalWholeWord = PredictionPolicy.endsWithWholeWord(probe.lastWord)
        for (named in CONFIGS) {
            val detailed = PredictionFusion.mergeDetailed(
                contexts = contexts,
                rime = predictions,
                personal = personal,
                wholeWord = named.wholeWordOverride ?: naturalWholeWord,
                config = named.config,
            )
            val merged = detailed.candidates.map { it.word }
            val rank = merged.indexOf(probe.target) + 1
            val place = if (merged.isEmpty()) "-" else merged.joinToString("|")
            events.add("EVAL\t${probe.id}\t${named.name}\t${if (rank == 0) -1 else rank}\t$place")
            if (fusedDump != null && named.name == "full") {
                val candSpec = detailed.candidates.joinToString("|") { c ->
                    "${c.word}:${c.weight}:${if (c.personalBoosted) 1 else 0}"
                }
                val fullCtx = contexts.firstOrNull().orEmpty()
                fusedDump.add("${probe.id}\t$fullCtx\t${probe.target}\t${probe.split}\t$candSpec")
            }
        }
    }
    if (fusedDump != null && dumpFusedPath != null) {
        val f = File(dumpFusedPath)
        f.parentFile?.mkdirs()
        f.writeText(fusedDump.joinToString("\n", postfix = "\n"))
    }
    val text = events.joinToString("\n", postfix = "\n")
    if (outPath != null) {
        val file = File(outPath)
        file.parentFile?.mkdirs()
        file.writeText(text)
    } else {
        print(text)
    }
    val hit = rime.count { it.value.isNotEmpty() }
    println("EVALINFO probes=$evaluated configs=${CONFIGS.size} rime_segment=$hit/${rime.size}")
}

/** 参数按 `--key value` 取。 */
private fun parseArgs(args: Array<String>): Map<String, String> {
    val options = HashMap<String, String>()
    var index = 0
    while (index < args.size - 1) {
        val key = args[index]
        if (key.startsWith("--")) {
            options[key.removePrefix("--")] = args[index + 1]
            index += 2
        } else {
            index++
        }
    }
    return options
}

private fun readProbes(file: File): List<Probe> {
    if (!file.isFile) return emptyList()
    val probes = ArrayList<Probe>()
    file.forEachLine { line ->
        if (line.isBlank() || line.startsWith("#")) return@forEachLine
        val fields = line.split('\t')
        if (fields.size < 6 || fields[0] == "id") return@forEachLine
        probes.add(Probe(fields[0], fields[1], fields[2], fields[4], fields[5]))
    }
    return probes
}

/** 本机自学习的代理夹具：`上文<TAB>词<TAB>次数`，gzip 可选。 */
private fun readPersonal(file: File): PredictionFusion.Personal {
    val rows = HashMap<String, MutableList<Pair<String, Int>>>()
    val stream = file.inputStream().let { if (file.name.endsWith(".gz")) java.util.zip.GZIPInputStream(it) else it }
    stream.bufferedReader().useLines { lines ->
        for (line in lines) {
            if (line.isBlank() || line.startsWith("#")) continue
            val fields = line.split('\t')
            if (fields.size < 3) continue
            val count = fields[2].toIntOrNull() ?: continue
            rows.getOrPut(fields[0]) { ArrayList() }.add(fields[1] to count)
        }
    }
    return object : PredictionFusion.Personal {
        override fun observations(context: String): Int =
            rows[context]?.sumOf { it.second } ?: 0

        override fun candidateScores(context: String): List<Pair<String, Int>> =
            rows[context].orEmpty()
    }
}

/** rime 预测段录制：`PRED<TAB>id<TAB>ok|miss<TAB>候选|候选…`。 */
private fun readRime(file: File): Map<String, List<String>> {
    if (!file.isFile) return emptyMap()
    val map = HashMap<String, List<String>>()
    file.forEachLine { line ->
        if (!line.startsWith("PRED\t")) return@forEachLine
        val fields = line.split('\t')
        if (fields.size < 3) return@forEachLine
        val words = if (fields.getOrNull(2) == "ok" && fields.size >= 4) {
            fields[3].split('|').filter { it.isNotEmpty() && it != "-" }
        } else {
            emptyList()
        }
        map[fields[1]] = words
    }
    return map
}

/**
 * 服务层那几路上文：本会话刚打的末 6 字、上一个词、输入框里光标前的（这里就是 corpus 里那串）。
 */
private fun contextsOf(context: String, lastWord: String): List<String> {
    val recent = context.takeLast(16)
    val contexts = LinkedHashSet<String>()
    recent.takeLast(6).takeIf { it.isNotEmpty() }?.let(contexts::add)
    lastWord.takeIf { it.isNotEmpty() }?.let(contexts::add)
    recent.takeIf { it.isNotEmpty() }?.let(contexts::add)
    return contexts.toList()
}
