#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

"""ZheGuang IME Comprehensive Intelligence Benchmark Suite (B1-B10).

Runs reproducible BEFORE / AFTER evaluations locally on Windows (JVM + C++ CLI/CTest)
without requiring a connected Android device, and writes structured JSON + Markdown reports
to `eval/runs/<tag>/summary.json` and `eval/runs/<tag>/report.md`.

Usage:
  python eval/run_intelligence_bench.py before-v0
  python eval/run_intelligence_bench.py after-v1 --compare eval/runs/before-v0/summary.json
  python eval/run_intelligence_bench.py quick --only B1,B2,B5,B6 --workers 8
"""

from __future__ import annotations

import argparse
import collections
import concurrent.futures
import glob
import hashlib
import json
import math
import os
import re
import shutil
import statistics
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
EVAL_DIR = ROOT / "eval"
FIX_DIR = EVAL_DIR / "fixtures"
DEFAULT_CLI = ROOT / "windows" / "build-x64" / "Release" / "zheguang-cli.exe"
DEFAULT_TEST_PIPELINE = ROOT / "windows" / "build-x64" / "Release" / "test_pipeline.exe"
DEFAULT_SPEECH_TEST = ROOT / "windows" / "build-x64" / "desktop-speech" / "Release" / "test_speech_core.exe"
DEFAULT_CTEST_BUILD = ROOT / "windows" / "build-x64"
DEFAULT_RERANK_DIR = EVAL_DIR / "runs" / "coordinated-v1"
DICT_PATH = ROOT / "engine-rime" / "src" / "main" / "assets" / "rime" / "zheguang_pinyin_26.dict.yaml"
DEFAULT_LM_MODEL = ROOT / "engine-handwriting" / "src" / "main" / "assets" / "rerank" / "lm_step.ort"
DEFAULT_LM_VOCAB = ROOT / "engine-handwriting" / "src" / "main" / "assets" / "rerank" / "rerank-vocab.json"

# Exact Double-Pinyin encoding matching DoublePinyin.kt
INITIALS = ("zh", "ch", "sh", "b", "p", "m", "f", "d", "t", "n", "l",
            "g", "k", "h", "j", "q", "x", "r", "z", "c", "s", "y", "w")
INITIAL_KEYS = {"zh": "v", "ch": "i", "sh": "u"}
DP_FINALS = {
    "flypy": {
        "a": "a", "o": "o", "e": "e", "ai": "d", "ei": "w", "ao": "c", "ou": "z",
        "an": "j", "en": "f", "ang": "h", "eng": "g", "er": "r",
        "i": "i", "ia": "x", "ie": "p", "iao": "n", "iu": "q", "ian": "m",
        "in": "b", "iang": "l", "ing": "k", "iong": "s",
        "u": "u", "ua": "x", "uo": "o", "uai": "k", "ui": "v", "uan": "r",
        "un": "y", "uang": "l", "ong": "s", "v": "v", "ue": "t", "ve": "t",
    },
    "ziranma": {
        "a": "a", "o": "o", "e": "e", "ai": "l", "ei": "z", "ao": "k", "ou": "b",
        "an": "j", "en": "f", "ang": "h", "eng": "g", "er": "r",
        "i": "i", "ia": "w", "ie": "x", "iao": "c", "iu": "q", "ian": "m",
        "in": "n", "iang": "d", "ing": "y", "iong": "s",
        "u": "u", "ua": "w", "uo": "o", "uai": "y", "ui": "v", "uan": "r",
        "un": "p", "uang": "d", "ong": "s", "v": "v", "ue": "t", "ve": "t",
    },
    "microsoft": {
        "a": "a", "o": "o", "e": "e", "ai": "l", "ei": "z", "ao": "k", "ou": "b",
        "an": "j", "en": "f", "ang": "h", "eng": "g", "er": "r",
        "i": "i", "ia": "w", "ie": "x", "iao": "c", "iu": "q", "ian": "m",
        "in": "n", "iang": "d", "ing": ";", "iong": "s",
        "u": "u", "ua": "w", "uo": "o", "uai": "y", "ui": "v", "uan": "r",
        "un": "p", "uang": "d", "ong": "s", "v": "y", "ue": "t", "ve": "t",
    },
}


def encode_dp_syl(syl: str, scheme: str) -> str:
    finals = DP_FINALS[scheme]
    init = ""
    for cand in INITIALS:
        if syl.startswith(cand) and len(syl) > len(cand):
            init = cand
            break
    fin = syl[len(init):]
    fk = finals.get(fin, fin)
    if init:
        return INITIAL_KEYS.get(init, init) + fk
    if scheme == "microsoft":
        return "o" + fk
    if len(fin) == 1:
        return fin + fin
    if len(fin) == 2:
        return fin
    return fin[0] + fk


def encode_scheme(syllables: list[str], prefix: str) -> tuple[str, str, str]:
    """Return (first_char_code, full_clause_code, abbrev_code) for a schema prefix."""
    if prefix == "pinyin":
        return syllables[0], "".join(syllables), "".join(s[0] for s in syllables)
    encoded = [encode_dp_syl(s, prefix) for s in syllables]
    return encoded[0], "".join(encoded), "".join(c[0] for c in encoded)


def read_tsv(path: Path) -> list[dict[str, str]]:
    rows: list[dict[str, str]] = []
    header: list[str] | None = None
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line:
            continue
        if line.startswith("#"):
            # Some existing fixtures (e.g. prediction_cases.tsv) prefix their header with "# id\t..."
            if header is None and re.match(r"^#\s*id\t", line):
                header = line.lstrip("#").strip().split("\t")
            continue
        fields = line.split("\t")
        if header is None:
            header = fields
            continue
        if len(fields) < len(header):
            fields += [""] * (len(header) - len(fields))
        rows.append(dict(zip(header, fields)))
    return rows


def filter_split(rows: list[dict[str, str]], split: str) -> list[dict[str, str]]:
    if split == "all":
        return rows
    return [r for r in rows if r.get("split") == split]


def summarize_ranks(ranks: list[int], cutoff: int = 4, ratio: float = 0.5) -> dict[str, Any]:
    n = len(ranks)
    if n == 0:
        return {"n": 0, "top1": 0.0, "top3": 0.0, "top5": 0.0, "miss": 0.0, "mrr": 0.0, "score": 0.0, "ci": 0.0}
    scores = [ratio ** (r - 1) if 1 <= r <= cutoff else 0.0 for r in ranks]
    mean = statistics.fmean(scores)
    ci = 1.96 * statistics.pstdev(scores) / math.sqrt(n) if n > 1 else 0.0
    return {
        "n": n,
        "top1": round(sum(1 for r in ranks if r == 1) / n, 4),
        "top3": round(sum(1 for r in ranks if 1 <= r <= 3) / n, 4),
        "top5": round(sum(1 for r in ranks if 1 <= r <= 5) / n, 4),
        "miss": round(sum(1 for r in ranks if r < 1) / n, 4),
        "mrr": round(statistics.fmean((1.0 / r if r >= 1 else 0.0) for r in ranks), 4),
        "score": round(mean, 4),
        "ci": round(ci, 4),
    }


def char_error_rate(hyp: str, ref: str) -> float:
    """Levenshtein character error rate."""
    if not ref:
        return 0.0 if not hyp else 1.0
    n, m = len(ref), len(hyp)
    prev = list(range(m + 1))
    for i in range(1, n + 1):
        curr = [i] + [0] * m
        rc = ref[i - 1]
        for j in range(1, m + 1):
            cost = 0 if rc == hyp[j - 1] else 1
            curr[j] = min(prev[j] + 1, curr[j - 1] + 1, prev[j - 1] + cost)
        prev = curr
    return prev[m] / n


# =============================================================================
# Fast Batched Parallel zheguang-cli.exe Runner (Escape-separated, isolated homes)
# =============================================================================
def parse_cli_block(block: str) -> tuple[str, list[str]]:
    m_pre = re.search(r'preedit="([^"]*)"', block)
    preedit = m_pre.group(1) if m_pre else ""
    cands: list[str] = []
    for line in block.splitlines()[1:]:
        m = re.match(r"^\s*\d+\.\s+(.+?)(?:\s+—\s+.*)?$", line)
        if m:
            txt = re.sub(r"\s+\(生僻\)$", "", m.group(1).strip())
            cands.append(txt)
    return preedit, cands


def _cli_worker(
    worker_id: int,
    cli_path: Path,
    jobs: list[tuple[str, str, str]],
    batch_size: int = 24,
) -> dict[str, tuple[str, list[str]]]:
    """Run (tag, schema, keys) jobs inside an isolated temp ZHEGUANG_HOME using Escape batching."""
    tmp = Path(tempfile.mkdtemp(prefix=f"zg_eval_w{worker_id}_"))
    results: dict[str, tuple[str, list[str]]] = {}
    try:
        env = os.environ.copy()
        env["ZHEGUANG_HOME"] = str(tmp)
        subprocess.run([str(cli_path), "deploy"], env=env, capture_output=True, timeout=60)

        # Group by schema; run inputs containing digits singly so digit keys cannot interfere across batches
        by_schema: dict[str, list[tuple[str, str]]] = collections.defaultdict(list)
        singles: list[tuple[str, str, str]] = []
        for tag, schema, keys in jobs:
            if any(c.isdigit() for c in keys) or not keys:
                singles.append((tag, schema, keys))
            else:
                by_schema[schema].append((tag, keys))

        for schema, items in by_schema.items():
            for start in range(0, len(items), batch_size):
                chunk = items[start:start + batch_size]
                tokens: list[str] = []
                for idx, (_, keys) in enumerate(chunk):
                    if idx > 0:
                        tokens.append("Escape")
                    tokens.extend(list(keys))
                proc = subprocess.run(
                    [str(cli_path), "type", schema] + tokens,
                    env=env,
                    capture_output=True,
                    text=True,
                    encoding="utf-8",
                    errors="replace",
                    timeout=120,
                )
                blocks = re.split(r"(?m)^\[", proc.stdout)[1:]
                # Extract the block immediately before each Escape] and the final block
                chunk_idx = 0
                for b_i, blk in enumerate(blocks):
                    if blk.startswith("Escape]"):
                        tag = chunk[chunk_idx][0]
                        prev_blk = blocks[b_i - 1] if b_i > 0 else ""
                        results[tag] = parse_cli_block(prev_blk)
                        chunk_idx += 1
                if chunk_idx < len(chunk):
                    tag = chunk[chunk_idx][0]
                    results[tag] = parse_cli_block(blocks[-1] if blocks else "")

        for tag, schema, keys in singles:
            proc = subprocess.run(
                [str(cli_path), "type", schema] + list(keys),
                env=env,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=30,
            )
            blocks = re.split(r"(?m)^\[", proc.stdout)[1:]
            results[tag] = parse_cli_block(blocks[-1] if blocks else "")
        return results
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def run_cli_jobs(
    cli_path: Path,
    jobs: list[tuple[str, str, str]],
    workers: int = 8,
) -> dict[str, tuple[str, list[str]]]:
    if not jobs:
        return {}
    buckets: list[list[tuple[str, str, str]]] = [[] for _ in range(workers)]
    for i, job in enumerate(jobs):
        buckets[i % workers].append(job)
    merged: dict[str, tuple[str, list[str]]] = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as ex:
        futs = [ex.submit(_cli_worker, i, cli_path, b) for i, b in enumerate(buckets) if b]
        for f in concurrent.futures.as_completed(futs):
            merged.update(f.result())
    return merged


def _cli_contextual_worker(
    worker_id: int,
    cli_path: Path,
    jobs: list[tuple[str, str, str, str, str, str]],
) -> dict[str, tuple[str, list[str]]]:
    """Run (tag, schema, keys, left_ctx, right_ctx, app_id) singly inside one deployed ZHEGUANG_HOME."""
    tmp = Path(tempfile.mkdtemp(prefix=f"zg_eval_ctx_w{worker_id}_"))
    results: dict[str, tuple[str, list[str]]] = {}
    try:
        env = os.environ.copy()
        env["ZHEGUANG_HOME"] = str(tmp)
        subprocess.run([str(cli_path), "deploy"], env=env, capture_output=True, timeout=60)
        for tag, schema, keys, left_ctx, right_ctx, app_id in jobs:
            cmd = [str(cli_path), "type"]
            if left_ctx:
                cmd += ["--context", left_ctx]
            if right_ctx:
                cmd += ["--right-context", right_ctx]
            if app_id:
                cmd += ["--app", app_id]
            cmd.append(schema)
            cmd.extend(list(keys))
            proc = subprocess.run(
                cmd,
                env=env,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=30,
            )
            blocks = re.split(r"(?m)^\[", proc.stdout)[1:]
            results[tag] = parse_cli_block(blocks[-1] if blocks else "")
        return results
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def run_cli_contextual_jobs(
    cli_path: Path,
    jobs: list[tuple[str, str, str, str, str, str]],
    workers: int = 8,
) -> dict[str, tuple[str, list[str]]]:
    if not jobs:
        return {}
    buckets: list[list[tuple[str, str, str, str, str, str]]] = [[] for _ in range(workers)]
    for i, job in enumerate(jobs):
        buckets[i % workers].append(job)
    merged: dict[str, tuple[str, list[str]]] = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as ex:
        futs = [ex.submit(_cli_contextual_worker, i, cli_path, b) for i, b in enumerate(buckets) if b]
        for f in concurrent.futures.as_completed(futs):
            merged.update(f.result())
    return merged


class LmStepScorer:
    """Real bundled lm_step.ort + rerank-vocab.json scorer matching SentenceGuessInference.kt."""

    def __init__(self, model_path: Path = DEFAULT_LM_MODEL, vocab_path: Path = DEFAULT_LM_VOCAB):
        import numpy as np
        import onnxruntime as ort

        self.np = np
        data = json.loads(vocab_path.read_text(encoding="utf-8"))
        self.tokens: list[str] = data["tokens"]
        self.tok2id: dict[str, int] = {t: i for i, t in enumerate(self.tokens)}
        self.unk_id = self.tok2id.get("<unk>", 1)
        self.bos_id = self.tok2id.get("<bos>", 2)
        so = ort.SessionOptions()
        so.intra_op_num_threads = 4
        so.inter_op_num_threads = 1
        self.sess = ort.InferenceSession(str(model_path), sess_options=so, providers=["CPUExecutionProvider"])
        self._empty_k = np.zeros((8, 8, 0, 56), dtype=np.float32)
        self._empty_v = np.zeros((8, 8, 0, 56), dtype=np.float32)
        self._empty_h = np.zeros((0, 448), dtype=np.float32)
        self._empty_z = np.zeros((0,), dtype=np.float32)

    def single_char_vocab(self) -> str:
        return "".join(t for t in self.tokens if len(t) == 1)

    def score_batch(self, ctx: str, cands: list[str]) -> list[float]:
        if not cands:
            return []
        np = self.np
        trimmed = ctx[-64:] if len(ctx) > 64 else ctx
        ctx_ids = [self.bos_id] + [self.tok2id.get(ch, self.unk_id) for ch in trimmed]
        m = len(ctx_ids)
        bodies = [[self.tok2id.get(ch, self.unk_id) for ch in c] if c else [self.unk_id] for c in cands]
        max_len = max(len(b) for b in bodies)
        pref_idx: dict[tuple[int, ...], int] = {}
        prefs: list[tuple[int, ...]] = []
        for b in bodies:
            for t in range(1, len(b)):
                p = tuple(b[:t])
                if p not in pref_idx:
                    pref_idx[p] = len(prefs)
                    prefs.append(p)
        n_nodes = m + len(prefs)
        nodes = np.array(ctx_ids + [p[-1] for p in prefs], dtype=np.int64)
        pos = np.array(list(range(m)) + [m + len(p) - 1 for p in prefs], dtype=np.int64)
        vis = np.zeros((n_nodes, n_nodes), dtype=np.bool_)
        for i in range(m):
            vis[i, : i + 1] = True
        for pi, p in enumerate(prefs):
            row = m + pi
            vis[row, :m] = True
            for qi, q in enumerate(prefs):
                if len(q) <= len(p) and p[: len(q)] == q:
                    vis[row, m + qi] = True
        b_cnt = len(bodies)
        cand_mat = np.zeros((b_cnt, max_len), dtype=np.int64)
        steps_mat = np.zeros((b_cnt, max_len), dtype=np.int64)
        lengths = np.array([len(b) for b in bodies], dtype=np.int64)
        for i, b in enumerate(bodies):
            for t, tid in enumerate(b):
                cand_mat[i, t] = tid
                steps_mat[i, t] = (m - 1) if t == 0 else (m + pref_idx[tuple(b[:t])])
        feeds = {
            "cache_k": self._empty_k,
            "cache_v": self._empty_v,
            "cache_h": self._empty_h,
            "cache_z": self._empty_z,
            "nodes": nodes,
            "positions": pos,
            "visible": vis,
            "candidates": cand_mat,
            "steps": steps_mat,
            "lengths": lengths,
        }
        return [float(x) for x in self.sess.run(["scores"], feeds)[0].tolist()]


# =============================================================================
# JDK 21 Discovery & Embedded JVM Probe (Tests REAL core.jar + engine.jar for B7/B8/B9)
# =============================================================================
def find_jdk21() -> Path | None:
    candidates = [
        os.environ.get("ZHEGUANG_JDK21", ""),
        os.environ.get("JAVA_HOME", ""),
    ]
    gradle_jdks = Path.home() / ".gradle" / "jdks"
    if gradle_jdks.is_dir():
        for p in sorted(gradle_jdks.glob("*21*/*")):
            if (p / "bin" / "javac.exe").is_file():
                candidates.insert(0, str(p))
        for p in sorted(gradle_jdks.glob("*21*")):
            if (p / "bin" / "javac.exe").is_file():
                candidates.insert(0, str(p))
    for c in candidates:
        if not c:
            continue
        p = Path(c)
        javac = p / "bin" / "javac.exe"
        if javac.is_file():
            out = subprocess.run([str(javac), "-version"], capture_output=True, text=True)
            ver = (out.stdout + out.stderr).strip()
            if " 21." in ver:
                return p
    return None


def find_jar_in_gradle_cache(group_path: str, artifact: str) -> Path | None:
    base = Path.home() / ".gradle" / "caches" / "modules-2" / "files-2.1" / group_path / artifact
    if not base.is_dir():
        return None
    jars = [
        p for p in base.rglob("*.jar")
        if "sources" not in p.name and "javadoc" not in p.name
    ]
    return sorted(jars)[-1] if jars else None


JVM_PROBE_JAVA = r"""
import dev.yunluo.zheguang.core.*;
import dev.yunluo.zheguang.engine.*;
import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.util.*;
import kotlin.jvm.functions.Function1;
import kotlin.jvm.functions.Function2;
import kotlin.sequences.SequencesKt;

public class JvmBenchProbe {
    static BufferedReader bridgeIn;
    static PrintWriter bridgeOut;
    static boolean useLmBridge = false;
    static Set<Character> lmVocabChars = new HashSet<>();

    static float[] queryLmBridge(String ctx, List<String> cands) {
        if (!useLmBridge || cands == null || cands.isEmpty()) return null;
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"ctx\":\"").append(esc(ctx == null ? "" : ctx)).append("\",\"cands\":[");
            for (int i = 0; i < cands.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append('"').append(esc(cands.get(i))).append('"');
            }
            sb.append("]}");
            bridgeOut.println(sb.toString());
            bridgeOut.flush();
            String resp = bridgeIn.readLine();
            if (resp == null || resp.isEmpty() || resp.equals("ERR")) return null;
            String[] parts = resp.split(",");
            float[] out = new float[parts.length];
            for (int i = 0; i < parts.length; i++) out[i] = Float.parseFloat(parts[i]);
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean isInLmVocab(String s) {
        if (s == null || s.isEmpty() || lmVocabChars.isEmpty()) return true;
        for (int i = 0; i < s.length(); i++) {
            if (!lmVocabChars.contains(s.charAt(i))) return false;
        }
        return true;
    }

    static List<Map<String, String>> readTsv(String path) throws Exception {
        List<Map<String, String>> rows = new ArrayList<>();
        List<String> lines = Files.readAllLines(Paths.get(path), StandardCharsets.UTF_8);
        String[] header = null;
        for (String line : lines) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] fields = line.split("\t", -1);
            if (header == null) { header = fields; continue; }
            Map<String, String> row = new LinkedHashMap<>();
            for (int i = 0; i < header.length; i++) {
                row.put(header[i], i < fields.length ? fields[i] : "");
            }
            rows.add(row);
        }
        return rows;
    }

    static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "");
    }

    static boolean classExists(String name) {
        try { Class.forName(name); return true; } catch (Throwable t) { return false; }
    }

    static String jsonStrList(List<String> list) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append("\"").append(esc(list.get(i))).append("\"");
        }
        sb.append("]");
        return sb.toString();
    }

    // -------------------------------------------------------------------------
    // B7: Stateful Personalization & 1-Shot Mistake Immunity
    // -------------------------------------------------------------------------
    static String runB7() {
        long nowMs = 1798180000000L;
        long nowSec = nowMs / 1000L;

        // B7a: Cross-sentence topic entity retention across punctuation & ASCII (real SessionTopicCache)
        String[][] topicConvos = {
            {"今天我们重点讨论晢珖输入法。", "晢珖"},
            {"正在排查Kubernetes集群的问题。", "Kubernetes"},
            {"明天找陈骁确认一下需求！", "陈骁"},
            {"这个版本用Rust重写了核心模块。", "Rust"},
            {"下午和林敏评审一下架构图？", "林敏"},
            {"刚才测试了DeepSeek的推理速度。", "DeepSeek"},
            {"把日志发到Grafana里看一眼。", "Grafana"},
            {"新买的ThinkPad键盘手感很好。", "ThinkPad"},
            {"帮我预约一下瑞金医院的号。", "瑞金医院"},
            {"我们准备升级到PostgreSQL新版本。", "PostgreSQL"},
            {"联系张伟处理一下上线流程。", "张伟"},
            {"这个功能参考了TypeScript的类型系统。", "TypeScript"},
            {"周末打算去莫干山露营放松。", "莫干山"},
            {"刚在LeetCode上刷了三道动态规划。", "LeetCode"},
            {"请问FastAPI支持流式响应吗？", "FastAPI"},
            {"把文档同步到Notion空间里。", "Notion"},
            {"昨天看了三体电视剧大结局。", "三体"},
            {"排查一下Redis缓存穿透的原因。", "Redis"},
            {"明天上午和王芳对齐排期。", "王芳"},
            {"这次迭代重点优化了PyTorch模型。", "PyTorch"},
        };
        boolean hasTopicCache = classExists("dev.yunluo.zheguang.core.SessionTopicCache");
        int topicRetained = 0;
        List<String> topicFails = new ArrayList<>();
        SessionTopicCache topicCache = new SessionTopicCache(SessionTopicCache.DEFAULT_MAX_TOKENS);
        for (String[] pair : topicConvos) {
            String sentence = pair[0];
            String entity = pair[1];
            topicCache.clear();
            topicCache.recordCommit(sentence, nowMs, false, null);
            float boost = topicCache.boostFor(entity, nowMs + 1000L, false);
            if (boost > 0.1f) {
                topicRetained++;
            } else {
                topicFails.add(entity + "(boost=" + boost + ")");
            }
        }
        // Verify stopword gate & privateInput zero-leak on SessionTopicCache
        topicCache.clear();
        topicCache.recordCommit("今天我们这个可以讨论晢珖。", nowMs, false, null);
        boolean topicStopwordOk = topicCache.boostFor("我们", nowMs + 1000L, false) == 0f
            && topicCache.boostFor("这个", nowMs + 1000L, false) == 0f;
        topicCache.recordCommit("绝密口令测试。", nowMs, true, null);
        boolean topicPrivacyOk = topicCache.boostFor("绝密口令", nowMs + 1000L, false) == 0f
            && topicCache.boostFor("晢珖", nowMs + 1000L, true) == 0f;

        // B7b: Persistent 1-shot backspace mistake immunity (surviving intervening commit & TSV round-trip)
        String[][] mistakes = {
            {"我来", "shishi", "事实", "试试"},
            {"尊重", "shishi", "实施", "事实"},
            {"今天", "shoudao", "受到", "收到"},
            {"明天", "chidaole", "吃到了", "迟到了"},
            {"我们", "quanli", "权力", "权利"},
            {"生活", "bixu", "必须", "必需"},
            {"人的", "xinli", "心里", "心理"},
            {"寻物", "qishi", "其实", "启事"},
            {"应该", "guode", "过的", "过得"},
            {"为何", "buhui", "不会", "不回"},
            {"上午", "shidian", "试点", "十点"},
            {"今晚", "jiudian", "酒店", "九点"},
            {"回家", "zailiao", "在聊", "再聊"},
            {"预报", "youyu", "由于", "有雨"},
            {"钥匙", "zaina", "在那", "在哪"},
            {"挂号", "nage", "那个", "哪个"},
            {"买点", "maicai", "卖菜", "买菜"},
            {"公式", "gongshi", "攻势", "公式"},
            {"智能", "zhineng", "只能", "智能"},
            {"机制", "jizhi", "极致", "机制"},
        };
        int immediateDemote = 0;
        int persistentImmunity = 0;
        boolean regretOodOk = true;
        boolean hasRegret = classExists("dev.yunluo.zheguang.core.ContextualRegret");
        for (String[] m : mistakes) {
            String ctx = m[0], code = m[1], wrong = m[2], right = m[3];
            // 1. Immediate backspace demote (BackspaceDemoteTracker)
            BackspaceDemoteTracker tracker = new BackspaceDemoteTracker();
            tracker.onTopCommit(wrong, "");
            for (int i = wrong.length() - 1; i >= 0; i--) {
                tracker.onBackspaceDeleted(String.valueOf(wrong.charAt(i)), nowMs);
            }
            tracker.onComposingInput();
            List<String> afterImmediate = tracker.apply(Arrays.asList(wrong, right), w -> false, null, null);
            if (afterImmediate.get(0).equals(right)) immediateDemote++;

            // 2. Persistent 1-shot immunity via ContextualRegret across TSV serialization & intervening turns
            ContextualRegret reg = ContextualRegret.Companion.empty();
            reg.recordBackspaceReplace(ctx, code, wrong, right, nowSec);
            ContextualRegret reloaded = ContextualRegret.Companion.parse(reg.toText(nowSec), nowSec + 60L);
            float dWrong = reloaded.netDelta(ctx, code, wrong, nowSec + 60L);
            float dRight = reloaded.netDelta(ctx, code, right, nowSec + 60L);
            float dOod = reloaded.netDelta("完全无关", "nihao", "你好", nowSec + 60L);
            if (Math.abs(dOod) > 1e-6f) regretOodOk = false;
            if (dRight - dWrong > 0.5f && dWrong < 0f && dRight > 0f) persistentImmunity++;
        }

        // B7c: Per-app domain vocabulary recall (10 domain words @ count=3 vs 3 generic stop words @ count=10)
        AppWords appWords = AppWords.Companion.empty();
        String pkg = "com.vscode.editor";
        String[] generic = {"我们", "这个", "可以"};
        String[] domain = {"编译器", "结构体", "协程", "并发", "索引", "泛型", "断点", "堆栈", "宏定义", "闭包"};
        for (String g : generic) for (int k = 0; k < 10; k++) appWords.record(pkg, g);
        for (String d : domain) for (int k = 0; k < 3; k++) appWords.record(pkg, d);
        int domainRecalled = 0;
        List<String> appDomainFails = new ArrayList<>();
        for (String d : domain) {
            String py = PinyinLexicon.INSTANCE.pinyin(d);
            String code = (py != null) ? py.replace(" ", "") : "";
            boolean hit = false;
            if (!code.isEmpty()) {
                List<AppWords.ScoredAppWord> matched = appWords.lookupByCode(
                    pkg, code, 6, AppWords.MIN_CODE_PROMOTE_COUNT, AppWords.MIN_LIFT, nowSec
                );
                for (AppWords.ScoredAppWord sw : matched) {
                    if (sw.getWord().equals(d) && sw.getBoost() > 0f) {
                        hit = true;
                        break;
                    }
                }
            }
            if (hit) domainRecalled++;
            else appDomainFails.add(d + "(" + code + ")");
        }
        boolean appStopwordBlocked = true;
        for (String g : generic) {
            if (appWords.boostFor(pkg, g, AppWords.MIN_CODE_PROMOTE_COUNT, AppWords.MIN_LIFT, nowSec) > 0f) {
                appStopwordBlocked = false;
            }
        }

        // B7d: Privacy guard (privateInput=true MUST produce empty context & zero topic leak)
        String privCtx = ModelContext.INSTANCE.extractForReranker("我们要尊重", "今天很好", "测试", true, false, 64, null, false);
        boolean privacyOk = privCtx.isEmpty() && topicPrivacyOk;

        return String.format(Locale.US,
            "{\"has_topic_cache\":%s,\"topic_retained\":%d,\"topic_total\":%d,\"topic_rate\":%.4f," +
            "\"topic_stopword_ok\":%s,\"topic_fails\":%s," +
            "\"has_contextual_regret\":%s,\"immediate_demote\":%d,\"persistent_immunity\":%d,\"mistake_total\":%d,\"persistent_rate\":%.4f,\"regret_ood_ok\":%s," +
            "\"app_domain_recalled\":%d,\"app_domain_total\":%d,\"app_domain_rate\":%.4f,\"app_stopword_blocked\":%s,\"app_domain_fails\":%s," +
            "\"privacy_guard_ok\":%s}",
            hasTopicCache, topicRetained, topicConvos.length, (double) topicRetained / topicConvos.length,
            topicStopwordOk, jsonStrList(topicFails),
            hasRegret, immediateDemote, persistentImmunity, mistakes.length, (double) persistentImmunity / mistakes.length, regretOodOk,
            domainRecalled, domain.length, (double) domainRecalled / domain.length, appStopwordBlocked, jsonStrList(appDomainFails),
            privacyOk
        );
    }

    // -------------------------------------------------------------------------
    // B8a: Smart Punctuation (real SmartPunctuation.resolve vs smart_punct_cases.tsv)
    // -------------------------------------------------------------------------
    static String runB8Punct(String path, String split) throws Exception {
        List<Map<String, String>> rows = readTsv(path);
        int total = 0, exact = 0, cursorExact = 0;
        int techTotal = 0, techFalseConv = 0;
        int tuneN = 0, tuneOk = 0, finalN = 0, finalOk = 0;
        boolean hasSmartPunct = classExists("dev.yunluo.zheguang.core.SmartPunctuation");
        List<String> sampleFails = new ArrayList<>();
        for (Map<String, String> r : rows) {
            String rowSplit = r.get("split");
            if (!split.equals("all") && !split.equals(rowSplit)) continue;
            total++;
            String tb = r.get("text_before");
            String key = r.get("key");
            boolean cn = "1".equals(r.get("chinese_mode"));
            boolean pair = "1".equals(r.get("auto_pair"));
            String expText = r.get("expected_text");
            int expCursor = Integer.parseInt(r.get("expected_cursor_inside"));
            String cat = r.get("category");
            boolean isTech = cat.equals("decimal_num") || cat.equals("version_num") || cat.equals("ip_num")
                || cat.equals("time_colon") || cat.equals("date_sep") || cat.equals("numeric_sym")
                || cat.equals("url_path") || cat.equals("latin_follow");

            PunctLanguage lang = cn ? PunctLanguage.CHINESE : PunctLanguage.ENGLISH;
            SmartPunctResult res = SmartPunctuation.INSTANCE.resolve(
                key, lang, tb, "", new HardwareKeys.QuoteState(false, false),
                pair, true, false, true
            );
            String actual = res.getText();
            boolean ok = actual.equals(expText);
            if (ok) {
                exact++;
                if (res.getCursorOffsetFromEnd() == expCursor) cursorExact++;
            } else if (sampleFails.size() < 20) {
                sampleFails.add(r.get("id") + "(" + cat + "):" + tb + "+" + key + "->got=" + actual + ",want=" + expText);
            }
            if ("tune".equals(rowSplit)) { tuneN++; if (ok) tuneOk++; }
            else if ("final".equals(rowSplit)) { finalN++; if (ok) finalOk++; }
            if (isTech) {
                techTotal++;
                if (!ok) techFalseConv++;
            }
        }
        return String.format(Locale.US,
            "{\"n\":%d,\"exact\":%d,\"pass_rate\":%.4f,\"cursor_exact_rate\":%.4f," +
            "\"tech_n\":%d,\"tech_false_conv\":%d,\"tech_false_conv_rate\":%.4f," +
            "\"by_split\":{\"tune\":{\"n\":%d,\"pass_rate\":%.4f},\"final\":{\"n\":%d,\"pass_rate\":%.4f}}," +
            "\"has_smart_punct\":%s,\"sample_fails\":%s}",
            total, exact, total > 0 ? (double) exact / total : 0.0,
            total > 0 ? (double) cursorExact / total : 0.0,
            techTotal, techFalseConv, techTotal > 0 ? (double) techFalseConv / techTotal : 0.0,
            tuneN, tuneN > 0 ? (double) tuneOk / tuneN : 0.0,
            finalN, finalN > 0 ? (double) finalOk / finalN : 0.0,
            hasSmartPunct, jsonStrList(sampleFails)
        );
    }

    // -------------------------------------------------------------------------
    // B8b: Smart Scene (SmartConversions + FormulaCalc + ClipboardIntent + FieldInputPolicy + SceneClassifier + EmailSuffixes)
    // -------------------------------------------------------------------------
    static String runB8Scene(String path, String split) throws Exception {
        List<Map<String, String>> rows = readTsv(path);
        boolean hasConversions = classExists("dev.yunluo.zheguang.core.SmartConversions");
        boolean hasClipboardIntent = classExists("dev.yunluo.zheguang.core.ClipboardIntent");
        boolean hasSceneClassifier = classExists("dev.yunluo.zheguang.core.SceneClassifier");
        long nowMs = 1798180000000L;

        Map<String, int[]> byKind = new LinkedHashMap<>();
        int total = 0, passed = 0;
        int tuneN = 0, tuneOk = 0, finalN = 0, finalOk = 0;
        List<String> sampleFails = new ArrayList<>();

        for (Map<String, String> r : rows) {
            String rowSplit = r.get("split");
            if (!split.equals("all") && !split.equals(rowSplit)) continue;
            total++;
            String kind = r.get("kind");
            String inp = r.get("input");
            String meta = r.get("context_or_meta");
            String exp = r.get("expected_match");
            int[] cnt = byKind.computeIfAbsent(kind, k -> new int[2]);
            cnt[0]++;
            boolean ok = false;
            String gotDesc = "";

            if (kind.equals("date_time")) {
                LocalDateTime dt = (meta != null && !meta.isEmpty())
                    ? LocalDateTime.parse(meta)
                    : LocalDateTime.of(2026, 12, 25, 9, 30);
                List<String> cands = SmartConversions.INSTANCE.forComposing(inp, Collections.emptyList(), dt);
                gotDesc = cands.toString();
                for (String alt : exp.split("\\|")) {
                    for (String c : cands) {
                        if (c.contains(alt)) { ok = true; break; }
                    }
                    if (ok) break;
                }
            } else if (kind.equals("math")) {
                String res = FormulaCalc.INSTANCE.previewAnywhere(inp, false, false);
                gotDesc = String.valueOf(res);
                ok = exp.equals("NONE") ? (res == null) : exp.equals(res);
            } else if (kind.equals("unit_rmb")) {
                List<String> cands = SmartConversions.INSTANCE.forComposing(
                    inp, Collections.emptyList(), LocalDateTime.of(2026, 12, 25, 9, 30)
                );
                gotDesc = cands.toString();
                if (exp.equals("NONE")) {
                    ok = cands.isEmpty();
                } else {
                    String wantNorm = exp.replace(" ", "").toLowerCase(Locale.ROOT);
                    for (String c : cands) {
                        if (c.replace(" ", "").toLowerCase(Locale.ROOT).contains(wantNorm)) {
                            ok = true;
                            break;
                        }
                    }
                }
            } else if (kind.equals("clipboard")) {
                ClipboardIntentResult res = ClipboardIntent.INSTANCE.extract(inp, nowMs, nowMs, false);
                if (exp.equals("NONE")) {
                    ok = (res == null || res.getKind() == ClipboardIntentKind.PLAIN);
                    gotDesc = (res == null) ? "null" : (res.getKind().name() + ":" + res.getPrimaryText());
                } else {
                    int colon = exp.indexOf(':');
                    String wantKind = exp.substring(0, colon);
                    String wantVal = exp.substring(colon + 1);
                    gotDesc = (res == null) ? "null" : (res.getKind().name() + ":" + res.getPrimaryText());
                    ok = (res != null && res.getKind().name().equals(wantKind) && res.getPrimaryText().equals(wantVal));
                }
            } else if (kind.equals("field_mode")) {
                if (inp.startsWith("TYPE_") || inp.startsWith("IME_")) {
                    int inputType = 0;
                    int imeOptions = 0;
                    if (inp.equals("TYPE_TEXT_VARIATION_PASSWORD")) {
                        inputType = SceneClassifier.TYPE_CLASS_TEXT | SceneClassifier.TYPE_TEXT_VARIATION_PASSWORD;
                    } else if (inp.equals("TYPE_TEXT_VARIATION_URI")) {
                        inputType = SceneClassifier.TYPE_CLASS_TEXT | SceneClassifier.TYPE_TEXT_VARIATION_URI;
                    } else if (inp.equals("TYPE_TEXT_VARIATION_EMAIL_ADDRESS")) {
                        inputType = SceneClassifier.TYPE_CLASS_TEXT | SceneClassifier.TYPE_TEXT_VARIATION_EMAIL_ADDRESS;
                    } else if (inp.equals("TYPE_CLASS_NUMBER")) {
                        inputType = SceneClassifier.TYPE_CLASS_NUMBER;
                    } else if (inp.equals("TYPE_CLASS_PHONE")) {
                        inputType = SceneClassifier.TYPE_CLASS_PHONE;
                    } else if (inp.equals("IME_ACTION_SEARCH")) {
                        imeOptions = SceneClassifier.IME_ACTION_SEARCH;
                    }
                    FieldInputDecision fdec = FieldInputPolicy.INSTANCE.resolve(inputType, imeOptions, null, "zh", null, true);
                    SceneProfile sp = SceneClassifier.INSTANCE.classify(null, inputType, imeOptions, null);
                    if (exp.equals("ENGLISH")) {
                        ok = fdec.getEffectiveLanguage().equals("en") && fdec.isPrivate() && sp.getSuppressLearning();
                        gotDesc = "lang=" + fdec.getEffectiveLanguage() + ",priv=" + fdec.isPrivate();
                    } else {
                        ok = sp.getScene().name().equals(exp);
                        gotDesc = sp.getScene().name();
                    }
                } else {
                    SceneProfile sp = SceneClassifier.INSTANCE.classify(inp, 0, 0, null);
                    gotDesc = sp.getScene().name();
                    ok = sp.getScene().name().equals(exp);
                }
            } else if (kind.equals("email_suffix")) {
                EmailSuffixes.Match m = EmailSuffixes.INSTANCE.match(inp, EmailSuffixes.INSTANCE.getDEFAULT_SUFFIXES());
                gotDesc = (m == null) ? "null" : m.getSuffixes().toString();
                if (exp.equals("NONE")) ok = (m == null);
                else {
                    String want = exp.startsWith("@") ? exp.substring(1) : exp;
                    ok = (m != null && m.getSuffixes().contains(want));
                }
            }
            if (ok) { passed++; cnt[1]++; }
            else if (sampleFails.size() < 20) {
                sampleFails.add(r.get("id") + "(" + kind + "): in=" + inp + " | got=" + gotDesc + " | want=" + exp);
            }
            if ("tune".equals(rowSplit)) { tuneN++; if (ok) tuneOk++; }
            else if ("final".equals(rowSplit)) { finalN++; if (ok) finalOk++; }
        }

        // Verify AdaptiveEmailSuffixes custom domain learning
        AdaptiveEmailSuffixes aes = AdaptiveEmailSuffixes.Companion.empty();
        aes.recordFromEmail("alice@company.io", nowMs / 1000L);
        aes.recordFromEmail("bob@company.io", nowMs / 1000L);
        List<String> orderedEmail = aes.orderedSuffixes(nowMs / 1000L);
        boolean adaptiveEmailOk = !orderedEmail.isEmpty() && orderedEmail.get(0).equals("company.io");

        StringBuilder bk = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, int[]> e : byKind.entrySet()) {
            if (!first) bk.append(",");
            first = false;
            int n = e.getValue()[0], p = e.getValue()[1];
            bk.append(String.format(Locale.US, "\"%s\":{\"n\":%d,\"pass\":%d,\"rate\":%.4f}",
                e.getKey(), n, p, n > 0 ? (double) p / n : 0.0));
        }
        bk.append("}");
        return String.format(Locale.US,
            "{\"n\":%d,\"pass\":%d,\"pass_rate\":%.4f," +
            "\"by_split\":{\"tune\":{\"n\":%d,\"pass_rate\":%.4f},\"final\":{\"n\":%d,\"pass_rate\":%.4f}}," +
            "\"has_smart_conversions\":%s,\"has_clipboard_intent\":%s,\"has_scene_classifier\":%s," +
            "\"adaptive_email_ok\":%s,\"by_kind\":%s,\"sample_fails\":%s}",
            total, passed, total > 0 ? (double) passed / total : 0.0,
            tuneN, tuneN > 0 ? (double) tuneOk / tuneN : 0.0,
            finalN, finalN > 0 ? (double) finalOk / finalN : 0.0,
            hasConversions, hasClipboardIntent, hasSceneClassifier,
            adaptiveEmailOk, bk.toString(), jsonStrList(sampleFails)
        );
    }

    // -------------------------------------------------------------------------
    // B9a: Voice Post-Processing (VoiceDisfluencyClean + SpeechTextClean + VoiceDictCorrector + VoiceLmCorrector w/ REAL lm_step.ort)
    // -------------------------------------------------------------------------
    static double cer(String hyp, String ref) {
        int n = ref.length(), m = hyp.length();
        if (n == 0) return m == 0 ? 0.0 : 1.0;
        int[] prev = new int[m + 1];
        for (int j = 0; j <= m; j++) prev[j] = j;
        for (int i = 1; i <= n; i++) {
            int[] curr = new int[m + 1];
            curr[0] = i;
            char rc = ref.charAt(i - 1);
            for (int j = 1; j <= m; j++) {
                int cost = rc == hyp.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(Math.min(prev[j] + 1, curr[j - 1] + 1), prev[j - 1] + cost);
            }
            prev = curr;
        }
        return (double) prev[m] / n;
    }

    static VoiceLmCorrector buildRealVoiceLmCorrector(String dictPath) throws Exception {
        List<String> lines = Files.readAllLines(Paths.get(dictPath), StandardCharsets.UTF_8);
        SentenceLexicon lex = SentenceLexicon.Companion.read(SequencesKt.asSequence(lines.iterator()), true);
        VoiceLmCorrector.Lexicon adapter = new VoiceLmCorrector.Lexicon() {
            @Override public String charPinyin(char ch) { return lex.charPinyinOf(ch); }
            @Override public String exactWordPinyin(String word) { return lex.wordPinyinOf(word); }
            @Override public int wordWeight(String word) { return (int) Math.min(lex.weightOf(word), (long) Integer.MAX_VALUE); }
            @Override public List<Character> topCharsForSyllable(String syllable) { return lex.topChars(syllable); }
            @Override public List<VoiceLmCorrector.WeightedWord> topWordsForPinyin(String pinyinKey) {
                List<GuessSyllableWord> raw = lex.homophones(pinyinKey);
                List<VoiceLmCorrector.WeightedWord> out = new ArrayList<>(raw.size());
                for (GuessSyllableWord w : raw) {
                    out.add(new VoiceLmCorrector.WeightedWord(w.getWord(), (int) Math.min(w.getWeight(), (long) Integer.MAX_VALUE)));
                }
                return out;
            }
            @Override public List<String> fourCharSuffixesForPrefix2(String prefix2) { return lex.fourCharSuffixes(prefix2); }
            @Override public List<String> assocTwoCharNext(String prev2, int limit) { return AssociationTable.INSTANCE.twoCharNext(prev2, limit); }
            @Override public Collection<String> allSyllables() { return lex.allSyllables(); }
        };
        Function2<String, List<String>, float[]> scorer = (ctx, clauses) -> queryLmBridge(ctx, clauses);
        Function1<String, Boolean> inVocab = s -> isInLmVocab(s);
        return new VoiceLmCorrector(adapter, Collections.emptyMap(), Collections.emptySet(), scorer, inVocab);
    }

    static String runB9Voice(String path, String split, VoiceLmCorrector voiceLm) throws Exception {
        List<Map<String, String>> rows = readTsv(path);
        Set<String> defaultFuzzy = new LinkedHashSet<>(Arrays.asList(
            "zh_z", "ch_c", "sh_s", "n_l", "ang_an", "eng_en", "ing_in"
        ));
        Set<String> baseProtected = new LinkedHashSet<>(Arrays.asList("成功"));

        int total = 0, exact = 0, rulesExact = 0, negTotal = 0, negEdited = 0;
        int tuneN = 0, tuneOk = 0, finalN = 0, finalOk = 0;
        int oovTotal = 0, oovPreserved = 0;
        double cerSum = 0.0, rulesCerSum = 0.0;
        Map<String, int[]> byCat = new LinkedHashMap<>();
        List<String> sampleFails = new ArrayList<>();

        for (Map<String, String> r : rows) {
            String rowSplit = r.get("split");
            if (!split.equals("all") && !split.equals(rowSplit)) continue;
            total++;
            String raw = r.get("raw_asr");
            String exp = r.get("expected");
            String termsStr = r.get("personal_terms");
            String cat = r.get("category");
            int[] cnt = byCat.computeIfAbsent(cat, k -> new int[3]); // [n, fullExact, rulesExact]
            cnt[0]++;

            List<VoiceDictCorrector.Target> targets = new ArrayList<>();
            Set<String> caseProtected = new LinkedHashSet<>(baseProtected);
            if (termsStr != null && !termsStr.isEmpty()) {
                for (String term : termsStr.split(",")) {
                    String t = term.trim();
                    if (!t.isEmpty()) {
                        caseProtected.add(t);
                        targets.add(new VoiceDictCorrector.Target(
                            t, "", VoiceDictCorrector.PRIORITY_MANUAL, 10, 0.0, false
                        ));
                    }
                }
            }
            VoiceDictCorrector dict = targets.isEmpty()
                ? VoiceDictCorrector.Companion.getEMPTY()
                : VoiceDictCorrector.Companion.build(targets, defaultFuzzy, baseProtected, null, null);

            // Production order: Disfluency/Self-Repair -> CJK Spacing -> ITN Numbers -> Personal Dict -> Neural VoiceLmCorrector
            String out = VoiceDisfluencyClean.INSTANCE.clean(raw, true, true, true).getText();
            out = SpeechTextClean.INSTANCE.normalizeCjkSpacing(out, SpeechPunctuationMode.AUTO);
            out = SpeechTextClean.INSTANCE.normalizeChineseNumbers(out);
            out = dict.correct(out, "");
            String rulesOut = out;
            if (rulesOut.equals(exp)) { rulesExact++; cnt[2]++; }
            rulesCerSum += cer(rulesOut, exp);

            if (voiceLm != null && useLmBridge) {
                out = voiceLm.correct(out, caseProtected, Collections.emptyMap(), "");
            }

            boolean ok = out.equals(exp);
            if (ok) { exact++; cnt[1]++; }
            else if (sampleFails.size() < 20) {
                sampleFails.add(r.get("id") + "(" + cat + "): got=" + out + " | want=" + exp);
            }
            if ("tune".equals(rowSplit)) { tuneN++; if (ok) tuneOk++; }
            else if ("final".equals(rowSplit)) { finalN++; if (ok) finalOk++; }
            cerSum += cer(out, exp);
            if (cat.equals("negative_keep")) {
                negTotal++;
                if (!out.equals(raw)) negEdited++;
            }
            if (exp.contains("晢珖")) {
                oovTotal++;
                if (out.contains("晢珖")) oovPreserved++;
            }
        }
        StringBuilder bc = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, int[]> e : byCat.entrySet()) {
            if (!first) bc.append(",");
            first = false;
            int n = e.getValue()[0], p = e.getValue()[1], rp = e.getValue()[2];
            bc.append(String.format(Locale.US, "\"%s\":{\"n\":%d,\"exact\":%d,\"rate\":%.4f,\"rules_only_rate\":%.4f}",
                e.getKey(), n, p, n > 0 ? (double) p / n : 0.0, n > 0 ? (double) rp / n : 0.0));
        }
        bc.append("}");
        return String.format(Locale.US,
            "{\"n\":%d,\"exact\":%d,\"exact_rate\":%.4f,\"avg_cer\":%.4f," +
            "\"rules_only_exact_rate\":%.4f,\"rules_only_avg_cer\":%.4f," +
            "\"lm_enabled\":%s,\"oov_preserved\":%d,\"oov_total\":%d," +
            "\"neg_n\":%d,\"neg_false_edit\":%d,\"neg_false_edit_rate\":%.4f," +
            "\"by_split\":{\"tune\":{\"n\":%d,\"exact_rate\":%.4f},\"final\":{\"n\":%d,\"exact_rate\":%.4f}}," +
            "\"by_category\":%s,\"sample_fails\":%s}",
            total, exact, total > 0 ? (double) exact / total : 0.0,
            total > 0 ? cerSum / total : 0.0,
            total > 0 ? (double) rulesExact / total : 0.0,
            total > 0 ? rulesCerSum / total : 0.0,
            (voiceLm != null && useLmBridge), oovPreserved, oovTotal,
            negTotal, negEdited, negTotal > 0 ? (double) negEdited / negTotal : 0.0,
            tuneN, tuneN > 0 ? (double) tuneOk / tuneN : 0.0,
            finalN, finalN > 0 ? (double) finalOk / finalN : 0.0,
            bc.toString(), jsonStrList(sampleFails)
        );
    }

    // -------------------------------------------------------------------------
    // B9b: Contextual Handwriting (static lexicon vs full production assembleWithContext w/ REAL lm_step.ort)
    // -------------------------------------------------------------------------
    static String runB9Handwriting(String path, String split) throws Exception {
        List<Map<String, String>> rows = readTsv(path);
        int total = 0, top1 = 0, top2 = 0, staticTop1 = 0;
        int tuneN = 0, tuneOk = 0, finalN = 0, finalOk = 0;
        List<String> sampleFails = new ArrayList<>();

        Function2<String, List<String>, float[]> lmFn = useLmBridge
            ? (ctx, cands) -> queryLmBridge(ctx, cands)
            : null;
        Function1<String, Boolean> inVocabFn = useLmBridge
            ? s -> isInLmVocab(s)
            : null;

        for (Map<String, String> r : rows) {
            String rowSplit = r.get("split");
            if (!split.equals("all") && !split.equals(rowSplit)) continue;
            total++;
            String leftCtx = r.get("left_context");
            String target = r.get("target");
            String spec = r.get("candidates_with_scores");
            List<HandwritingCandidate> cands = new ArrayList<>();
            for (String item : spec.split("\\|")) {
                String[] kv = item.split(":");
                cands.add(new HandwritingCandidate(kv[0], Float.parseFloat(kv[1]), false, false));
            }
            // 1. Static-only contextual rerank (PinyinLexicon + AssociationTable + script continuity, no LM)
            HandwritingContext staticCtx = new HandwritingContext(leftCtx, null, null, null, null);
            List<String> staticRanked = HandwritingCandidates.INSTANCE.assembleWithContext(cands, staticCtx, 10);
            if (!staticRanked.isEmpty() && staticRanked.get(0).equals(target)) staticTop1++;

            // 2. Full production contextual rerank (static + real lm_step.ort)
            HandwritingContext fullCtx = new HandwritingContext(leftCtx, null, null, lmFn, inVocabFn);
            List<String> ranked = HandwritingCandidates.INSTANCE.assembleWithContext(cands, fullCtx, 10);
            int idx = ranked.indexOf(target);
            boolean ok = (idx == 0);
            if (ok) top1++;
            else if (sampleFails.size() < 16) {
                sampleFails.add(r.get("id") + ": ctx=" + leftCtx + " want=" + target + " got=" + ranked);
            }
            if (idx >= 0 && idx < 2) top2++;
            if ("tune".equals(rowSplit)) { tuneN++; if (ok) tuneOk++; }
            else if ("final".equals(rowSplit)) { finalN++; if (ok) finalOk++; }
        }
        return String.format(Locale.US,
            "{\"n\":%d,\"top1\":%d,\"top1_rate\":%.4f,\"top2_rate\":%.4f," +
            "\"static_top1\":%d,\"static_top1_rate\":%.4f,\"lm_enabled\":%s," +
            "\"by_split\":{\"tune\":{\"n\":%d,\"top1_rate\":%.4f},\"final\":{\"n\":%d,\"top1_rate\":%.4f}}," +
            "\"has_context_api\":true,\"sample_fails\":%s}",
            total, top1, total > 0 ? (double) top1 / total : 0.0,
            total > 0 ? (double) top2 / total : 0.0,
            staticTop1, total > 0 ? (double) staticTop1 / total : 0.0,
            useLmBridge,
            tuneN, tuneN > 0 ? (double) tuneOk / tuneN : 0.0,
            finalN, finalN > 0 ? (double) finalOk / finalN : 0.0,
            jsonStrList(sampleFails)
        );
    }

    // -------------------------------------------------------------------------
    // B9c: Adaptive Touch Hit-Test Replay (2,385 taps, seed 20261225L, mirrors AdaptiveHitTestTest.kt)
    // -------------------------------------------------------------------------
    static String runB9AdaptiveHit() throws Exception {
        float density = 3f;
        Method editDefault = EditRow.class.getMethod("default", EditRowPreset.class);
        EditRowLayout editRow = (EditRowLayout) editDefault.invoke(EditRow.INSTANCE, EditRowPreset.CLASSIC);
        KeyboardSpec spec = KeyboardLayouts.INSTANCE.qwerty(
            false, true, false, false, false,
            QuickPunctuation.INSTANCE.getDefaults(), QuickPunctuation.Swipe.UP,
            false, false, null, "", editRow, true,
            ToolBarShortcuts.INSTANCE.getDefaults(), true, EnterAction.RETURN
        );
        KeyboardMetrics metrics = KeyboardMetricsCalculator.INSTANCE.compute(
            spec, (int) (411 * density), (int) (240 * density), density,
            DevicePosture.COMPACT, null, 0, 0, null, KeyboardMetricsCalculator.DEFAULT_KEY_GAP_DP
        );
        Map<Character, KeyRect> keyRects = new HashMap<>();
        for (KeyRect kr : metrics.getKeys()) {
            if (kr.getSpec().getAction() == KeyAction.TEXT && kr.getSpec().getText().length() == 1) {
                char c = Character.toLowerCase(kr.getSpec().getText().charAt(0));
                if (c >= 'a' && c <= 'z') keyRects.put(c, kr);
            }
        }
        String[] pinyinTokens = {
            "zhongguo","jintian","tianqi","zhenhao","women","yiqi","chifan","xiexie",
            "meiwenti","shuru","jianpan","zhineng","kuaile","gongzuo","xuexi","pengyou",
            "mingtian","shangwu","kaihui","queding","shijian","dizhi","dianhua","haoma",
            "shouji","diannao","chengxu","kaifa","ceshi","wangcheng","xianzai","kaishi",
            "zhuyi","anquan","yanzhengma","kuaidi","danhao","feichang","ganxie","bangzhu",
            "huanying","shiyong","zheguang","shurufa","tiyan","liuchang","zhunque","gaoxiao",
            "wanshang","xiuxi","zaoan","wanan","jiayou","kexue","jishu","renmin",
            "shenghuo","meihao","weilai","fazhan","chuangxin","sheji","chanpin","yonghu"
        };
        String[] englishTokens = {
            "the","quick","brown","keyboard","smart","typing","should","always",
            "understand","your","fingers","without","fighting","against","natural","motion",
            "through","thoughtful","context","prediction","working","together","building","something",
            "reliable","people","enjoy","every","single","morning","because","accuracy",
            "matters","when","writing","messages","quickly","during","meetings","around",
            "world","design","quality","testing","question","answer","between","different",
            "languages","smooth","experience","mobile","screen","touch","gesture","helper"
        };
        Set<Character> leftHalf = new HashSet<>(Arrays.asList(
            'q','w','e','r','t','a','s','d','f','g','z','x','c','v'
        ));
        Random rng = new Random(20261225L);
        Map<Character, TouchOffset> cal = new HashMap<>();
        for (char ch = 'a'; ch <= 'z'; ch++) {
            float bx = leftHalf.contains(ch) ? 0.21f : -0.17f;
            float by = leftHalf.contains(ch) ? 0.08f : 0.11f;
            float sx = 0f, sy = 0f;
            int n = 40;
            for (int k = 0; k < n; k++) {
                sx += bx + (float) (rng.nextGaussian() * 0.14);
                sy += by + (float) (rng.nextGaussian() * 0.12);
            }
            cal.put(ch, new TouchOffset(sx / n, sy / n, n));
        }
        KeyTouchProfile profile = new KeyTouchProfile(cal, null);
        int zhTotal = 0, zhStatic = 0, zhAdapt = 0;
        int enTotal = 0, enStatic = 0, enAdapt = 0;
        int offHits = 0, lmHits = 0;
        for (int pass = 0; pass < 2; pass++) {
            String[] toks = (pass == 0) ? pinyinTokens : englishTokens;
            HitPriorMode mode = (pass == 0) ? HitPriorMode.PINYIN_FULL : HitPriorMode.ENGLISH;
            for (int rep = 0; rep < 3; rep++) {
                for (String tok : toks) {
                    StringBuilder comp = new StringBuilder();
                    for (int i = 0; i < tok.length(); i++) {
                        char intended = tok.charAt(i);
                        KeyRect rect = keyRects.get(intended);
                        float bx = leftHalf.contains(intended) ? 0.21f : -0.17f;
                        float by = leftHalf.contains(intended) ? 0.08f : 0.11f;
                        float tapX = (rect.getLeft() + rect.getRight()) * 0.5f + (bx + (float) (rng.nextGaussian() * 0.23)) * rect.getWidth();
                        float tapY = (rect.getTop() + rect.getBottom()) * 0.5f + (by + (float) (rng.nextGaussian() * 0.20)) * rect.getHeight();
                        String prefix = comp.toString();
                        String exp = String.valueOf(intended);
                        KeyRect hStatic = metrics.hitTest(tapX, tapY);
                        KeyRect hOff = AdaptiveHitTest.INSTANCE.hitTest(metrics, tapX, tapY,
                            new AdaptiveHitContext(HitPriorMode.NONE, "", profile, false, null, AdaptiveHitTest.DEFAULT_LM_WEIGHT, AdaptiveHitTest.DEFAULT_SPATIAL_SIGMA));
                        KeyRect hLm = AdaptiveHitTest.INSTANCE.hitTest(metrics, tapX, tapY,
                            new AdaptiveHitContext(mode, prefix, KeyTouchProfile.Companion.getEMPTY(), false, null, AdaptiveHitTest.DEFAULT_LM_WEIGHT, AdaptiveHitTest.DEFAULT_SPATIAL_SIGMA));
                        KeyRect hComb = AdaptiveHitTest.INSTANCE.hitTest(metrics, tapX, tapY,
                            new AdaptiveHitContext(mode, prefix, profile, false, null, AdaptiveHitTest.DEFAULT_LM_WEIGHT, AdaptiveHitTest.DEFAULT_SPATIAL_SIGMA));
                        boolean sOk = hStatic != null && hStatic.getSpec().getText().equalsIgnoreCase(exp);
                        boolean cOk = hComb != null && hComb.getSpec().getText().equalsIgnoreCase(exp);
                        if (hOff != null && hOff.getSpec().getText().equalsIgnoreCase(exp)) offHits++;
                        if (hLm != null && hLm.getSpec().getText().equalsIgnoreCase(exp)) lmHits++;
                        if (pass == 0) { zhTotal++; if (sOk) zhStatic++; if (cOk) zhAdapt++; }
                        else { enTotal++; if (sOk) enStatic++; if (cOk) enAdapt++; }
                        comp.append(intended);
                    }
                }
            }
        }
        int totalKeys = zhTotal + enTotal;
        int staticHits = zhStatic + enStatic;
        int adaptHits = zhAdapt + enAdapt;
        double beforeAcc = (double) staticHits / totalKeys;
        double offsetAcc = (double) offHits / totalKeys;
        double lmAcc = (double) lmHits / totalKeys;
        double afterAcc = (double) adaptHits / totalKeys;
        int beforeErr = totalKeys - staticHits;
        int afterErr = totalKeys - adaptHits;
        double errRed = beforeErr > 0 ? (double) (beforeErr - afterErr) / beforeErr : 0.0;
        return String.format(Locale.US,
            "{\"total_taps\":%d,\"static_acc\":%.4f,\"offset_only_acc\":%.4f,\"lm_only_acc\":%.4f," +
            "\"adaptive_acc\":%.4f,\"mistype_reduction\":%.4f," +
            "\"zh_static_acc\":%.4f,\"zh_adaptive_acc\":%.4f,\"en_static_acc\":%.4f,\"en_adaptive_acc\":%.4f}",
            totalKeys, beforeAcc, offsetAcc, lmAcc, afterAcc, errRed,
            (double) zhStatic / zhTotal, (double) zhAdapt / zhTotal,
            (double) enStatic / enTotal, (double) enAdapt / enTotal
        );
    }

    public static void main(String[] args) throws Exception {
        String fixDir = args[0];
        String split = args[1];
        String outFile = args[2];
        String dictPath = args.length > 3 ? args[3] : "";
        String vocabCharsFile = args.length > 4 ? args[4] : "";
        useLmBridge = args.length > 5 && "--lm-bridge".equals(args[5]);
        if (useLmBridge) {
            bridgeIn = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            bridgeOut = new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8), true);
        }
        if (vocabCharsFile != null && !vocabCharsFile.isEmpty() && Files.exists(Paths.get(vocabCharsFile))) {
            String chars = new String(Files.readAllBytes(Paths.get(vocabCharsFile)), StandardCharsets.UTF_8);
            for (int i = 0; i < chars.length(); i++) lmVocabChars.add(chars.charAt(i));
        }

        VoiceLmCorrector voiceLm = null;
        if (useLmBridge && dictPath != null && !dictPath.isEmpty() && Files.exists(Paths.get(dictPath))) {
            voiceLm = buildRealVoiceLmCorrector(dictPath);
        }

        String b7 = runB7();
        String b8p = runB8Punct(fixDir + "/smart_punct_cases.tsv", split);
        String b8s = runB8Scene(fixDir + "/smart_scene_cases.tsv", split);
        String b9v = runB9Voice(fixDir + "/voice_postproc_cases.tsv", split, voiceLm);
        String b9h = runB9Handwriting(fixDir + "/handwriting_context_cases.tsv", split);
        String b9a = runB9AdaptiveHit();
        String json = "{" +
            "\"B7_stateful\":" + b7 + "," +
            "\"B8_smart_punct\":" + b8p + "," +
            "\"B8_smart_scene\":" + b8s + "," +
            "\"B9_voice\":" + b9v + "," +
            "\"B9_handwriting\":" + b9h + "," +
            "\"B9_adaptive_hit\":" + b9a +
            "}";
        Files.write(Paths.get(outFile), json.getBytes(StandardCharsets.UTF_8));
        if (useLmBridge) {
            bridgeOut.println("DONE");
            bridgeOut.flush();
        }
    }
}
"""


def run_jvm_probes(jdk21: Path, split: str) -> dict[str, Any]:
    core_jar = ROOT / "core" / "build" / "libs" / "core.jar"
    engine_jar = ROOT / "engine" / "build" / "libs" / "engine.jar"
    if not core_jar.is_file() or not engine_jar.is_file():
        env = os.environ.copy()
        env["JAVA_HOME"] = str(jdk21)
        subprocess.run(
            [str(ROOT / "gradlew.bat"), ":core:jar", ":engine:jar", "--console=plain"],
            cwd=str(ROOT), env=env, check=True,
        )
    kt_jar = find_jar_in_gradle_cache("org.jetbrains.kotlin", "kotlin-stdlib")
    exp_jar = find_jar_in_gradle_cache("net.objecthunter", "exp4j")
    if not kt_jar or not exp_jar:
        raise RuntimeError(f"Missing Gradle jars: kotlin-stdlib={kt_jar}, exp4j={exp_jar}")
    cp = os.pathsep.join([str(core_jar), str(engine_jar), str(kt_jar), str(exp_jar)])

    scorer: LmStepScorer | None = None
    if DEFAULT_LM_MODEL.is_file() and DEFAULT_LM_VOCAB.is_file():
        try:
            scorer = LmStepScorer(DEFAULT_LM_MODEL, DEFAULT_LM_VOCAB)
        except Exception as exc:
            print(f"WARN: LmStepScorer unavailable ({exc}); running JVM probes without neural LM bridge", flush=True)

    tmp = Path(tempfile.mkdtemp(prefix="zg_jvm_probe_"))
    try:
        src = tmp / "JvmBenchProbe.java"
        src.write_text(JVM_PROBE_JAVA, encoding="utf-8")
        javac = jdk21 / "bin" / "javac.exe"
        java = jdk21 / "bin" / "java.exe"
        c = subprocess.run(
            [str(javac), "-encoding", "UTF-8", "-cp", cp, str(src)],
            capture_output=True, text=True, encoding="utf-8", errors="replace",
        )
        if c.returncode != 0:
            raise RuntimeError(f"javac failed:\n{c.stderr}\n{c.stdout}")
        run_cp = cp + os.pathsep + str(tmp)
        out_json = tmp / "jvm_out.json"
        vocab_file = tmp / "vocab_chars.txt"
        if scorer is not None:
            vocab_file.write_text(scorer.single_char_vocab(), encoding="utf-8")
        else:
            vocab_file.write_text("", encoding="utf-8")

        cmd = [
            str(java), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-cp", run_cp,
            "JvmBenchProbe", str(FIX_DIR), split, str(out_json),
            str(DICT_PATH), str(vocab_file),
        ]
        if scorer is not None:
            cmd.append("--lm-bridge")
            proc = subprocess.Popen(
                cmd,
                stdin=subprocess.PIPE,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
                encoding="utf-8",
                errors="replace",
            )
            assert proc.stdin is not None and proc.stdout is not None and proc.stderr is not None
            try:
                for line in proc.stdout:
                    line = line.strip()
                    if not line:
                        continue
                    if line == "DONE":
                        break
                    req = json.loads(line)
                    scores = scorer.score_batch(req.get("ctx", ""), req.get("cands", []))
                    proc.stdin.write(",".join(f"{v:.6f}" for v in scores) + "\n")
                    proc.stdin.flush()
            finally:
                try:
                    proc.stdin.close()
                except Exception:
                    pass
                stderr_txt = proc.stderr.read()
                rc = proc.wait(timeout=180)
                if rc != 0:
                    raise RuntimeError(f"JvmBenchProbe failed (rc={rc}):\n{stderr_txt}")
        else:
            r = subprocess.run(
                cmd, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=120,
            )
            if r.returncode != 0:
                raise RuntimeError(f"JvmBenchProbe failed:\n{r.stderr}\n{r.stdout}")
        return json.loads(out_json.read_text(encoding="utf-8"))
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


# =============================================================================
# Individual Benchmark Drivers (B1 - B10)
# =============================================================================
def bench_b1(cli_path: Path, split: str, workers: int, run_dir: Path) -> dict[str, Any]:
    rows = filter_split(read_tsv(FIX_DIR / "t9_cases.tsv"), split)
    schemas = [
        ("zheguang_pinyin", "pinyin"),
        ("zheguang_flypy", "flypy"),
        ("zheguang_ziranma", "ziranma"),
        ("zheguang_microsoft", "microsoft"),
    ]
    jobs: list[tuple[str, str, str]] = []
    meta: dict[str, tuple[str, str, str]] = {}
    for schema, prefix in schemas:
        for r in rows:
            cid = r["id"]
            syls = r["pinyin"].split(" ")
            c_code, cl_code, ab_code = encode_scheme(syls, prefix)
            for st_suffix, code, target in [
                ("chars", c_code, r["text"][0]),
                ("clauses", cl_code, r["text"]),
                ("abbrev", ab_code, r["text"]),
            ]:
                tag = f"{cid}:{prefix}_{st_suffix}"
                jobs.append((tag, schema, code))
                meta[tag] = (cid, f"{prefix}_{st_suffix}", target)

    t0 = time.perf_counter()
    res = run_cli_jobs(cli_path, jobs, workers=workers)
    elapsed = round(time.perf_counter() - t0, 2)

    by_stage: dict[str, list[int]] = collections.defaultdict(list)
    by_split_stage: dict[str, dict[str, list[int]]] = collections.defaultdict(lambda: collections.defaultdict(list))
    split_by_id = {r["id"]: r.get("split", "") for r in rows}
    eval_lines: list[str] = []
    clause_fails: list[dict[str, Any]] = []
    for tag, (cid, stage, target) in meta.items():
        _, cands = res.get(tag, ("", []))
        rk = cands.index(target) + 1 if target in cands else -1
        by_stage[stage].append(rk)
        sp = split_by_id.get(cid, "")
        if sp in ("tune", "final"):
            by_split_stage[sp][stage].append(rk)
        eval_lines.append(f"EVAL\t{cid}\t{stage}\t{rk}\t{'|'.join(cands[:5]) if cands else '-'}")
        if stage == "pinyin_clauses" and rk != 1:
            clause_fails.append({"id": cid, "target": target, "rank": rk, "top3": cands[:3]})

    (run_dir / "b1_replay.tsv").write_text("\n".join(eval_lines) + "\n", encoding="utf-8")
    stages_out = {st: summarize_ranks(rs, cutoff=4) for st, rs in sorted(by_stage.items())}
    overall_ranks = by_stage["pinyin_chars"] + by_stage["pinyin_clauses"]
    stages_out["overall"] = summarize_ranks(overall_ranks, cutoff=4)
    by_split_out = {
        sp: {
            st: summarize_ranks(by_split_stage[sp][st], cutoff=4)
            for st in ("pinyin_clauses", "pinyin_abbrev", "flypy_clauses")
            if by_split_stage[sp][st]
        }
        for sp in ("tune", "final")
    }
    return {
        "n_cases": len(rows),
        "n_probes": len(jobs),
        "elapsed_s": elapsed,
        "stages": stages_out,
        "by_split": by_split_out,
        "pinyin_clause_failures": clause_fails[:20],
    }


def bench_b2(cli_path: Path, split: str, workers: int) -> dict[str, Any]:
    rows = filter_split(read_tsv(FIX_DIR / "long_sentence_cases.tsv"), split)
    jobs = [(r["id"], "zheguang_pinyin", r["pinyin"].replace(" ", "")) for r in rows]
    t0 = time.perf_counter()
    res = run_cli_jobs(cli_path, jobs, workers=workers)
    elapsed = round(time.perf_counter() - t0, 2)

    ranks: list[int] = []
    cers: list[float] = []
    by_domain: dict[str, list[int]] = collections.defaultdict(list)
    by_split: dict[str, list[int]] = collections.defaultdict(list)
    sample_fails: list[dict[str, Any]] = []
    for r in rows:
        _, cands = res.get(r["id"], ("", []))
        target = r["text"]
        rk = cands.index(target) + 1 if target in cands else -1
        top1_txt = cands[0] if cands else ""
        ranks.append(rk)
        cers.append(char_error_rate(top1_txt, target))
        by_domain[r["domain"]].append(rk)
        if r.get("split") in ("tune", "final"):
            by_split[r["split"]].append(rk)
        if rk != 1 and len(sample_fails) < 20:
            sample_fails.append({"id": r["id"], "domain": r["domain"], "target": target, "rank": rk, "top3": cands[:3]})

    out = summarize_ranks(ranks, cutoff=5)
    out["avg_cer"] = round(statistics.fmean(cers), 4) if cers else 0.0
    out["elapsed_s"] = elapsed
    out["by_domain"] = {d: summarize_ranks(rs, cutoff=5) for d, rs in sorted(by_domain.items())}
    out["by_split"] = {sp: summarize_ranks(rs, cutoff=5) for sp, rs in sorted(by_split.items())}
    out["sample_fails"] = sample_fails
    return out


def bench_b3(cli_path: Path, test_pipeline: Path, rerank_dir: Path, split: str, workers: int) -> dict[str, Any]:
    # B3a: Left-context neural reranking from desktop_predict_fullctx_coordinated_v2.tsv (n=2400)
    probe_rows = read_tsv(FIX_DIR / "prediction_cases.tsv")
    probes = {r["id"]: r for r in probe_rows}
    left_rerank: dict[str, Any] = {}
    for label, fname in [
        ("baseline_rime", "desktop_predict_fullctx_baseline_rime.tsv"),
        ("lastword_v2", "desktop_predict_lastword_coordinated_v2.tsv"),
        ("fullctx_v2", "desktop_predict_fullctx_coordinated_v2.tsv"),
    ]:
        p = rerank_dir / fname
        if p.is_file():
            ranks = []
            for line in p.read_text(encoding="utf-8").splitlines():
                if not line.startswith("EVAL\t"):
                    continue
                _, pid, cfg, rk, *_ = line.split("\t")
                if cfg == "reorder_after" and pid in probes:
                    if split == "all" or probes[pid]["split"] == split:
                        ranks.append(int(rk))
            m = summarize_ranks(ranks, cutoff=8)
            m["hit8"] = round(sum(1 for r in ranks if 1 <= r <= 8) / len(ranks), 4) if ranks else 0.0
            left_rerank[label] = m

    # B3a-live: Live stratified 160-probe (80 tune + 80 final) left-context rerank check on zheguang-cli.exe
    tune_multi = [r for r in probe_rows if r.get("split") == "tune" and len(r.get("target", "")) >= 2 and r.get("target_pinyin")]
    final_multi = [r for r in probe_rows if r.get("split") == "final" and len(r.get("target", "")) >= 2 and r.get("target_pinyin")]
    def take_even(lst: list[dict[str, str]], k: int) -> list[dict[str, str]]:
        if len(lst) <= k:
            return lst
        step = len(lst) / k
        return [lst[int(i * step)] for i in range(k)]
    live_sample = (
        take_even(tune_multi, 80) + take_even(final_multi, 80)
        if split == "all"
        else take_even(tune_multi if split == "tune" else final_multi, 80)
    )
    t_live = time.perf_counter()
    no_ctx_jobs = [(r["id"], "zheguang_pinyin", r["target_pinyin"].replace(" ", "")) for r in live_sample]
    ctx_jobs = [(r["id"], "zheguang_pinyin", r["target_pinyin"].replace(" ", ""), r["context"], "", "") for r in live_sample]
    res_no_ctx = run_cli_jobs(cli_path, no_ctx_jobs, workers=workers)
    res_with_ctx = run_cli_contextual_jobs(cli_path, ctx_jobs, workers=workers)
    no_ctx_ranks = []
    with_ctx_ranks = []
    for r in live_sample:
        tgt = r["target"]
        _, c0 = res_no_ctx.get(r["id"], ("", []))
        _, c1 = res_with_ctx.get(r["id"], ("", []))
        no_ctx_ranks.append(c0.index(tgt) + 1 if tgt in c0 else -1)
        with_ctx_ranks.append(c1.index(tgt) + 1 if tgt in c1 else -1)
    left_rerank_live = {
        "n": len(live_sample),
        "elapsed_s": round(time.perf_counter() - t_live, 2),
        "no_context": summarize_ranks(no_ctx_ranks, cutoff=5),
        "with_context": summarize_ranks(with_ctx_ranks, cutoff=5),
    }

    # B3b: FIM right-context disambiguation (fim_right_context.tsv, n=160) using --context & --right-context
    fim_rows = filter_split(read_tsv(FIX_DIR / "fim_right_context.tsv"), split)
    fim_jobs = [
        (r["id"], "zheguang_pinyin", r["target_pinyin"].replace(" ", ""), r["left_context"], r["right_context"], "")
        for r in fim_rows
    ]
    t0 = time.perf_counter()
    res = run_cli_contextual_jobs(cli_path, fim_jobs, workers=workers)
    elapsed = round(time.perf_counter() - t0, 2)

    ranks_all: list[int] = []
    beats_dist = 0
    by_cat: dict[str, list[int]] = collections.defaultdict(list)
    by_split: dict[str, list[int]] = collections.defaultdict(list)
    split_beats: dict[str, list[int]] = collections.defaultdict(list)
    sample_fails: list[dict[str, Any]] = []
    for r in fim_rows:
        _, cands = res.get(r["id"], ("", []))
        tgt, dist = r["target"], r["distractor"]
        rt = cands.index(tgt) + 1 if tgt in cands else -1
        rd = cands.index(dist) + 1 if dist in cands else -1
        ranks_all.append(rt)
        by_cat[r["category"]].append(rt)
        beat = 1 if (rt > 0 and (rd < 0 or rt < rd)) else 0
        beats_dist += beat
        sp = r.get("split", "")
        if sp in ("tune", "final"):
            by_split[sp].append(rt)
            split_beats[sp].append(beat)
        if not beat and len(sample_fails) < 20:
            sample_fails.append({
                "id": r["id"], "cat": r["category"], "left": r["left_context"], "target": tgt,
                "right": r["right_context"], "distractor": dist, "rank": rt, "top3": cands[:3],
            })
    fim_summary = summarize_ranks(ranks_all, cutoff=5)
    fim_summary["target_beats_distractor"] = round(beats_dist / len(fim_rows), 4) if fim_rows else 0.0
    fim_summary["elapsed_s"] = elapsed
    fim_summary["by_category"] = {c: summarize_ranks(rs, cutoff=5) for c, rs in sorted(by_cat.items())}
    fim_summary["by_split"] = {
        sp: {
            **summarize_ranks(rs, cutoff=5),
            "target_beats_distractor": round(sum(split_beats[sp]) / len(split_beats[sp]), 4) if split_beats[sp] else 0.0,
        }
        for sp, rs in sorted(by_split.items())
    }
    fim_summary["sample_fails"] = sample_fails

    # B3c: Real lm_step.ort KV-cache latency via test_pipeline.exe
    kv_timing: dict[str, Any] = {}
    if test_pipeline.is_file():
        p = subprocess.run([str(test_pipeline)], capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=60)
        kv_timing["passed"] = (p.returncode == 0)
        combined = p.stdout + "\n" + p.stderr
        m = re.search(r"KV_TIMING_64CH\s+uncached_us=(\d+)\s+cached_hit_us=(\d+)\s+slide2_us=(\d+)", combined)
        if m:
            kv_timing["uncached_ms"] = round(int(m.group(1)) / 1000.0, 2)
            kv_timing["cached_hit_ms"] = round(int(m.group(2)) / 1000.0, 2)
            kv_timing["slide2_ms"] = round(int(m.group(3)) / 1000.0, 2)

    return {
        "left_rerank": left_rerank,
        "left_rerank_live": left_rerank_live,
        "fim_right_context": fim_summary,
        "kv_cache_timing": kv_timing,
    }


def bench_b4(jdk21: Path, split: str, run_dir: Path) -> dict[str, Any]:
    out_tsv = run_dir / "b4_pred_events.tsv"
    env = os.environ.copy()
    env["JAVA_HOME"] = str(jdk21)
    eval_args = (
        f"--probes eval/fixtures/prediction_cases.tsv "
        f"--personal eval/fixtures/personal_pairs.tsv.gz "
        f"--split {split} --out {out_tsv.as_posix()}"
    )
    t0 = time.perf_counter()
    p = subprocess.run(
        [str(ROOT / "gradlew.bat"), ":core:predictionEval", f"-PevalArgs={eval_args}", "--console=plain"],
        cwd=str(ROOT), env=env, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=300,
    )
    elapsed = round(time.perf_counter() - t0, 2)
    if p.returncode != 0:
        raise RuntimeError(f":core:predictionEval failed:\n{p.stderr}\n{p.stdout}")

    load_ms = heap_mb = None
    m_info = re.search(r"table_load_ms=(\d+)\s+heap_mb=(\d+)", p.stdout)
    if m_info:
        load_ms, heap_mb = int(m_info.group(1)), int(m_info.group(2))

    probes = {r["id"]: r for r in read_tsv(FIX_DIR / "prediction_cases.tsv")}
    by_cfg: dict[str, dict[str, int]] = collections.defaultdict(dict)
    top1_words = collections.Counter()
    for line in out_tsv.read_text(encoding="utf-8").splitlines():
        if not line.startswith("EVAL\t"):
            continue
        f = line.split("\t")
        pid, cfg, rk = f[1], f[2], int(f[3])
        by_cfg[cfg][pid] = rk
        if cfg == "full" and len(f) > 4 and f[4] != "-":
            top1_words[f[4].split("|")[0]] += 1

    def summarize_pred_map(pmap: dict[str, int]) -> dict[str, Any]:
        ranks = list(pmap.values())
        s = summarize_ranks(ranks, cutoff=8)
        s["hit8"] = round(sum(1 for r in ranks if 1 <= r <= 8) / len(ranks), 4) if ranks else 0.0
        multi = [r for pid, r in pmap.items() if len(probes[pid]["target"]) >= 2]
        s["multi_n"] = len(multi)
        s["multi_top3"] = round(sum(1 for r in multi if 1 <= r <= 3) / len(multi), 4) if multi else 0.0
        return s

    configs_out: dict[str, Any] = {}
    by_split_out: dict[str, dict[str, Any]] = {"tune": {}, "final": {}}
    for cfg in ("full", "cont_only", "no_personal", "no_static", "old_max", "all_contexts", "ctx_decay50", "no_func"):
        if cfg not in by_cfg:
            continue
        configs_out[cfg] = summarize_pred_map(by_cfg[cfg])
        for sp in ("tune", "final"):
            sub = {pid: rk for pid, rk in by_cfg[cfg].items() if probes[pid].get("split") == sp}
            if sub:
                by_split_out[sp][cfg] = summarize_pred_map(sub)

    n_full = len(by_cfg.get("full", {})) or 1
    top6_func_share = sum(cnt for _, cnt in top1_words.most_common(6)) / n_full
    return {
        "table_load_ms": load_ms,
        "heap_mb": heap_mb,
        "elapsed_s": elapsed,
        "top6_word_monopoly": round(top6_func_share, 4),
        "top6_words": top1_words.most_common(6),
        "configs": configs_out,
        "by_split": by_split_out,
    }


def bench_b5(cli_path: Path, split: str, workers: int) -> dict[str, Any]:
    rows = filter_split(read_tsv(FIX_DIR / "e2e_typo_cases.tsv"), split)
    jobs = [(r["id"], r["schema"], r["typed"]) for r in rows]
    t0 = time.perf_counter()
    res = run_cli_jobs(cli_path, jobs, workers=workers)
    elapsed = round(time.perf_counter() - t0, 2)

    typo_ranks: list[int] = []
    dp_ranks: list[int] = []
    clean_ranks: list[int] = []
    by_cat: dict[str, list[int]] = collections.defaultdict(list)
    by_split_py: dict[str, list[int]] = collections.defaultdict(list)
    by_split_dp: dict[str, list[int]] = collections.defaultdict(list)
    sample_fails: list[dict[str, Any]] = []
    for r in rows:
        _, cands = res.get(r["id"], ("", []))
        exp = r["expected_text"]
        rk = cands.index(exp) + 1 if exp in cands else -1
        cat = r["category"]
        sp = r.get("split", "")
        by_cat[cat].append(rk)
        if cat == "clean_control":
            clean_ranks.append(rk)
        elif cat.startswith("dp_"):
            dp_ranks.append(rk)
            typo_ranks.append(rk)
            if sp in ("tune", "final"):
                by_split_dp[sp].append(rk)
        else:
            typo_ranks.append(rk)
            if sp in ("tune", "final"):
                by_split_py[sp].append(rk)
        if rk != 1 and len(sample_fails) < 20 and cat != "clean_control":
            sample_fails.append({"id": r["id"], "cat": cat, "schema": r["schema"], "typed": r["typed"], "want": exp, "rank": rk, "top3": cands[:3]})

    full_py_typo = [r for c, rs in by_cat.items() if c != "clean_control" and not c.startswith("dp_") for r in rs]
    return {
        "elapsed_s": elapsed,
        "all_typos": summarize_ranks(typo_ranks, cutoff=5),
        "full_pinyin_typos": summarize_ranks(full_py_typo, cutoff=5),
        "double_pinyin_typos": summarize_ranks(dp_ranks, cutoff=5),
        "clean_controls": summarize_ranks(clean_ranks, cutoff=5),
        "by_category": {c: summarize_ranks(rs, cutoff=5) for c, rs in sorted(by_cat.items())},
        "by_split": {
            sp: {
                "full_pinyin_typos": summarize_ranks(by_split_py[sp], cutoff=5),
                "double_pinyin_typos": summarize_ranks(by_split_dp[sp], cutoff=5),
            }
            for sp in ("tune", "final")
        },
        "sample_fails": sample_fails,
    }


def bench_b6(cli_path: Path, split: str, workers: int) -> dict[str, Any]:
    rows = filter_split(read_tsv(FIX_DIR / "mixed_cn_en_cases.tsv"), split)
    jobs = [(r["id"], r["schema"], r["input"]) for r in rows]
    t0 = time.perf_counter()
    res = run_cli_jobs(cli_path, jobs, workers=workers)
    elapsed = round(time.perf_counter() - t0, 2)

    by_cat: dict[str, list[int]] = collections.defaultdict(list)
    by_split_en: dict[str, list[int]] = collections.defaultdict(list)
    en_all: list[int] = []
    cn_ctrl: list[int] = []
    case_exact = 0
    case_total = 0
    sample_fails: list[dict[str, Any]] = []
    for r in rows:
        _, cands = res.get(r["id"], ("", []))
        exp = r["expected"]
        cat = r["category"]
        sp = r.get("split", "")
        if cat == "cn_control":
            rk = cands.index(exp) + 1 if exp in cands else -1
            cn_ctrl.append(rk)
        else:
            # Case-insensitive match for recall; also track exact casing on camelCase/acronyms
            low_cands = [c.lower() for c in cands]
            rk = low_cands.index(exp.lower()) + 1 if exp.lower() in low_cands else -1
            en_all.append(rk)
            if sp in ("tune", "final"):
                by_split_en[sp].append(rk)
            if cat == "en_camelcase_acronym":
                case_total += 1
                if exp in cands[:5]:
                    case_exact += 1
        by_cat[cat].append(rk)
        if (rk < 1 or rk > 5) and len(sample_fails) < 20 and cat != "cn_control":
            sample_fails.append({"id": r["id"], "cat": cat, "input": r["input"], "want": exp, "rank": rk, "top3": cands[:3]})

    return {
        "elapsed_s": elapsed,
        "all_en_mixed": summarize_ranks(en_all, cutoff=5),
        "cn_controls": summarize_ranks(cn_ctrl, cutoff=5),
        "camelcase_exact_top5_rate": round(case_exact / case_total, 4) if case_total else 0.0,
        "by_category": {c: summarize_ranks(rs, cutoff=5) for c, rs in sorted(by_cat.items())},
        "by_split": {sp: summarize_ranks(rs, cutoff=5) for sp, rs in sorted(by_split_en.items())},
        "sample_fails": sample_fails,
    }


def bench_b8_cli_datetime(cli_path: Path, split: str, workers: int) -> dict[str, Any]:
    rows = [r for r in filter_split(read_tsv(FIX_DIR / "smart_scene_cases.tsv"), split) if r["kind"] == "date_time"]
    jobs = [(r["id"], "zheguang_pinyin", r["input"]) for r in rows]
    res = run_cli_jobs(cli_path, jobs, workers=min(workers, 4))
    hits = 0
    date_pat = re.compile(r"(20\d{2}[-年/]\d{1,2}[-月/]\d{1,2}|\d{1,2}月\d{1,2}[日号]|\d{2}:\d{2}|星期[一二三四五六日天]|周[一二三四五六日天])")
    details = []
    for r in rows:
        _, cands = res.get(r["id"], ("", []))
        ok = any(date_pat.search(c) for c in cands[:8])
        if ok:
            hits += 1
        details.append({"id": r["id"], "input": r["input"], "hit": ok, "top5": cands[:5]})
    return {"n": len(rows), "hit": hits, "rate": round(hits / len(rows), 4) if rows else 0.0, "details": details}


def bench_b10(jdk21: Path, skip_tests: bool) -> dict[str, Any]:
    # 1. Fixture integrity check (existing check_fixtures.py + all 8 new fixtures)
    cf = subprocess.run([sys.executable, str(EVAL_DIR / "check_fixtures.py")], capture_output=True, text=True, encoding="utf-8", errors="replace")
    new_fixtures = [
        ("long_sentence_cases.tsv", 150),
        ("fim_right_context.tsv", 160),
        ("e2e_typo_cases.tsv", 250),
        ("mixed_cn_en_cases.tsv", 200),
        ("smart_punct_cases.tsv", 60),
        ("smart_scene_cases.tsv", 60),
        ("voice_postproc_cases.tsv", 120),
        ("handwriting_context_cases.tsv", 100),
    ]
    fix_counts = {}
    for fname, exp_n in new_fixtures:
        p = FIX_DIR / fname
        rows = read_tsv(p) if p.is_file() else []
        t = sum(1 for r in rows if r.get("split") == "tune")
        f = sum(1 for r in rows if r.get("split") == "final")
        fix_counts[fname] = {"n": len(rows), "expected": exp_n, "tune": t, "final": f, "ok": len(rows) == exp_n}

    out: dict[str, Any] = {
        "check_fixtures_rc": cf.returncode,
        "new_fixtures": fix_counts,
        "all_fixtures_valid": cf.returncode == 0 and all(v["ok"] for v in fix_counts.values()),
    }
    if skip_tests:
        out["tests_skipped"] = True
        return out

    # 2. Gradle JVM unit tests
    env = os.environ.copy()
    env["JAVA_HOME"] = str(jdk21)
    g = subprocess.run(
        [str(ROOT / "gradlew.bat"), ":core:test", ":engine:test", ":desktop-sync:test", "--console=plain"],
        cwd=str(ROOT), env=env, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=300,
    )
    kt_stats = {}
    for mod in ("core", "engine", "desktop-sync"):
        files = glob.glob(str(ROOT / mod / "build" / "test-results" / "test" / "TEST-*.xml"))
        tests = failures = errors = skipped = 0
        for fpath in files:
            root = ET.parse(fpath).getroot()
            tests += int(root.attrib.get("tests", 0))
            failures += int(root.attrib.get("failures", 0))
            errors += int(root.attrib.get("errors", 0))
            skipped += int(root.attrib.get("skipped", 0))
        kt_stats[mod] = {"suites": len(files), "tests": tests, "failures": failures, "errors": errors, "skipped": skipped}
    out["gradle_rc"] = g.returncode
    out["kotlin_tests"] = kt_stats

    # 3. C++ CTest (excluding slow Rust cargo build tests #31/#32)
    if DEFAULT_CTEST_BUILD.is_dir():
        c = subprocess.run(
            ["ctest", "--test-dir", str(DEFAULT_CTEST_BUILD), "-C", "Release",
             "-E", "test_m6_settings_model|test_desktop_sync", "--output-on-failure"],
            capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=180,
        )
        m_pass = re.search(r"(\d+)% tests passed,\s*(\d+) tests failed out of (\d+)", c.stdout)
        passed = failed = total = 0
        if m_pass:
            failed, total = int(m_pass.group(2)), int(m_pass.group(3))
            passed = total - failed
        failed_tests = re.findall(r"^\s*\d+\s*-\s*([^\s(]+)", c.stdout, flags=re.MULTILINE)
        out["cpp_ctest"] = {
            "rc": c.returncode,
            "passed": passed,
            "failed": failed,
            "total": total,
            "failed_tests": failed_tests,
        }

    # 4. Desktop speech C++ unit tests (test_speech_core.exe)
    if DEFAULT_SPEECH_TEST.is_file():
        sp = subprocess.run(
            [str(DEFAULT_SPEECH_TEST)],
            capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=120,
        )
        out["cpp_speech_core"] = {"rc": sp.returncode, "passed": sp.returncode == 0}

    # 5. Rust desktop-sync-rs cargo test
    rust_dir = ROOT / "desktop-sync-rs"
    if (rust_dir / "Cargo.toml").is_file() and shutil.which("cargo"):
        rt = subprocess.run(
            ["cargo", "test", "--quiet"],
            cwd=str(rust_dir), capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=180,
        )
        passed_r = sum(int(m) for m in re.findall(r"(\d+)\s+passed;", rt.stdout))
        failed_r = sum(int(m) for m in re.findall(r"(\d+)\s+failed;", rt.stdout))
        out["rust_cargo_test"] = {
            "rc": rt.returncode,
            "passed": passed_r,
            "failed": failed_r,
        }
    return out


# =============================================================================
# Markdown Report & BEFORE vs AFTER Comparator
# =============================================================================
def pct(v: float | None) -> str:
    return "-" if v is None else f"{v * 100:.1f}%"


def delta_pp(new_v: float | None, old_v: float | None) -> str:
    if new_v is None or old_v is None:
        return "-"
    d = (new_v - old_v) * 100.0
    return f"{d:+.1f}pp"


def extract_key_metrics(s: dict[str, Any]) -> list[tuple[str, float | None, str]]:
    """Canonical flat table of primary BEFORE/AFTER metrics across B1-B10."""
    def g(*keys):
        cur = s
        for k in keys:
            if not isinstance(cur, dict) or k not in cur:
                return None
            cur = cur[k]
        return cur

    return [
        ("B1  PY Clauses Top-1", g("B1", "stages", "pinyin_clauses", "top1"), "pct"),
        ("B1  PY Clauses Miss", g("B1", "stages", "pinyin_clauses", "miss"), "pct_low"),
        ("B1  PY Abbrev Top-1", g("B1", "stages", "pinyin_abbrev", "top1"), "pct"),
        ("B1  Flypy Clauses Top-1", g("B1", "stages", "flypy_clauses", "top1"), "pct"),
        ("B1  Flypy Abbrev Top-1", g("B1", "stages", "flypy_abbrev", "top1"), "pct"),
        ("B2  Long-Sentence Top-1", g("B2", "top1"), "pct"),
        ("B2  Long-Sentence Miss", g("B2", "miss"), "pct_low"),
        ("B2  Long-Sentence CER", g("B2", "avg_cer"), "pct_low"),
        ("B3  Left-Ctx Rerank Top-1", g("B3", "left_rerank", "fullctx_v2", "top1"), "pct"),
        ("B3  FIM Right-Ctx Top-1", g("B3", "fim_right_context", "top1"), "pct"),
        ("B3  FIM Target>Distractor", g("B3", "fim_right_context", "target_beats_distractor"), "pct"),
        ("B3  KV Cache Slide-2 (ms)", g("B3", "kv_cache_timing", "slide2_ms"), "ms"),
        ("B4  Next-Word Top-1 (full)", g("B4", "configs", "full", "top1"), "pct"),
        ("B4  Next-Word Top-3 (full)", g("B4", "configs", "full", "top3"), "pct"),
        ("B4  Next-Word Multi@3", g("B4", "configs", "full", "multi_top3"), "pct"),
        ("B4  Next-Word Score@8", g("B4", "configs", "full", "score"), "num"),
        ("B5  Full-PY Typo Top-1", g("B5", "full_pinyin_typos", "top1"), "pct"),
        ("B5  Full-PY Typo Top-3", g("B5", "full_pinyin_typos", "top3"), "pct"),
        ("B5  Full-PY Typo Miss", g("B5", "full_pinyin_typos", "miss"), "pct_low"),
        ("B5  Double-PY Typo Top-3", g("B5", "double_pinyin_typos", "top3"), "pct"),
        ("B5  Clean Control Top-1", g("B5", "clean_controls", "top1"), "pct"),
        ("B6  EN Colliding Top-5", g("B6", "by_category", "en_colliding_py", "top5"), "pct"),
        ("B6  EN Short-Tech Top-5", g("B6", "by_category", "en_short_tech", "top5"), "pct"),
        ("B6  EN Long-Tech Top-1", g("B6", "by_category", "en_long_tech", "top1"), "pct"),
        ("B6  CN+EN Phrase Top-5", g("B6", "by_category", "cn_en_mixed_phrase", "top5"), "pct"),
        ("B6  Pure-CN Control Top-1", g("B6", "cn_controls", "top1"), "pct"),
        ("B7  Cross-Sentence Topic", g("B7", "topic_rate"), "pct"),
        ("B7  1-Shot Persistent Imm.", g("B7", "persistent_rate"), "pct"),
        ("B7  Per-App Domain Recall", g("B7", "app_domain_rate"), "pct"),
        ("B8  Smart Punct Pass", g("B8", "smart_punct", "pass_rate"), "pct"),
        ("B8  Punct Tech False-Conv", g("B8", "smart_punct", "tech_false_conv_rate"), "pct_low"),
        ("B8  Smart Scene Pass", g("B8", "smart_scene", "pass_rate"), "pct"),
        ("B8  Live Date/Time Hit", g("B8", "live_datetime", "rate"), "pct"),
        ("B9  Voice PostProc Exact", g("B9", "voice", "exact_rate"), "pct"),
        ("B9  Voice Neg False-Edit", g("B9", "voice", "neg_false_edit_rate"), "pct_low"),
        ("B9  Handwriting Ctx Top-1", g("B9", "handwriting", "top1_rate"), "pct"),
        ("B3  Live Left-Ctx (no ctx)", g("B3", "left_rerank_live", "no_context", "top1"), "pct"),
        ("B3  Live Left-Ctx (with ctx)", g("B3", "left_rerank_live", "with_context", "top1"), "pct"),
        ("B9  Voice Rules-Only Exact", g("B9", "voice", "rules_only_exact_rate"), "pct"),
        ("B9  Handwriting Static Top-1", g("B9", "handwriting", "static_top1_rate"), "pct"),
        ("B9  Adaptive Hit Static Acc", g("B9", "adaptive_hit_test", "static_acc"), "pct"),
        ("B9  Adaptive Hit MAP Acc", g("B9", "adaptive_hit_test", "adaptive_acc"), "pct"),
        ("B9  Adaptive Mistype Reduct.", g("B9", "adaptive_hit_test", "mistype_reduction"), "pct"),
    ]


def format_markdown(summary: dict[str, Any], baseline: dict[str, Any] | None = None) -> str:
    lines = [
        f"# ZheGuang IME Intelligence Benchmark Report (`{summary['tag']}`)",
        "",
        f"- **Split**: `{summary['split']}` | **Git HEAD**: `{summary['git_head']}` | **Total Elapsed**: `{summary['total_elapsed_s']}s`",
        "",
    ]
    cur_metrics = extract_key_metrics(summary)
    base_map = {k: v for k, v, _ in extract_key_metrics(baseline)} if baseline else {}

    if baseline:
        lines.append(f"| Metric | BEFORE (`{baseline.get('tag', 'base')}`) | AFTER (`{summary['tag']}`) | Delta |")
        lines.append("|---|---:|---:|---:|")
    else:
        lines.append(f"| Metric | Value (`{summary['tag']}`) |")
        lines.append("|---|---:|")

    for name, val, fmt in cur_metrics:
        def fmt_v(x):
            if x is None:
                return "-"
            if fmt in ("pct", "pct_low"):
                return f"{x * 100:.1f}%"
            if fmt == "ms":
                return f"{x:.2f}ms"
            return f"{x:.4f}"

        if baseline:
            bv = base_map.get(name)
            if val is None or bv is None:
                d_str = "-"
            elif fmt in ("pct", "pct_low"):
                d_str = f"{(val - bv) * 100:+.1f}pp"
            elif fmt == "ms":
                d_str = f"{val - bv:+.2f}ms"
            else:
                d_str = f"{val - bv:+.4f}"
            lines.append(f"| {name} | {fmt_v(bv)} | **{fmt_v(val)}** | {d_str} |")
        else:
            lines.append(f"| {name} | **{fmt_v(val)}** |")

    # Append tune vs final split transparency table when available
    def g(*keys):
        cur = summary
        for k in keys:
            if not isinstance(cur, dict) or k not in cur:
                return None
            cur = cur[k]
        return cur

    split_rows = [
        ("B1  PY Clauses Top-1", g("B1", "by_split", "tune", "pinyin_clauses", "top1"), g("B1", "by_split", "final", "pinyin_clauses", "top1"), "pct"),
        ("B2  Long-Sentence Top-1", g("B2", "by_split", "tune", "top1"), g("B2", "by_split", "final", "top1"), "pct"),
        ("B3  FIM Right-Ctx Top-1", g("B3", "fim_right_context", "by_split", "tune", "top1"), g("B3", "fim_right_context", "by_split", "final", "top1"), "pct"),
        ("B3  FIM Target>Distractor", g("B3", "fim_right_context", "by_split", "tune", "target_beats_distractor"), g("B3", "fim_right_context", "by_split", "final", "target_beats_distractor"), "pct"),
        ("B4  Next-Word Top-1 (full)", g("B4", "by_split", "tune", "full", "top1"), g("B4", "by_split", "final", "full", "top1"), "pct"),
        ("B4  Next-Word Top-3 (full)", g("B4", "by_split", "tune", "full", "top3"), g("B4", "by_split", "final", "full", "top3"), "pct"),
        ("B4  Next-Word Multi@3", g("B4", "by_split", "tune", "full", "multi_top3"), g("B4", "by_split", "final", "full", "multi_top3"), "pct"),
        ("B4  Next-Word Score@8", g("B4", "by_split", "tune", "full", "score"), g("B4", "by_split", "final", "full", "score"), "num"),
        ("B5  Full-PY Typo Top-3", g("B5", "by_split", "tune", "full_pinyin_typos", "top3"), g("B5", "by_split", "final", "full_pinyin_typos", "top3"), "pct"),
        ("B5  Double-PY Typo Top-3", g("B5", "by_split", "tune", "double_pinyin_typos", "top3"), g("B5", "by_split", "final", "double_pinyin_typos", "top3"), "pct"),
        ("B6  EN/Mixed Top-5", g("B6", "by_split", "tune", "top5"), g("B6", "by_split", "final", "top5"), "pct"),
        ("B8  Smart Punct Pass", g("B8", "smart_punct", "by_split", "tune", "pass_rate"), g("B8", "smart_punct", "by_split", "final", "pass_rate"), "pct"),
        ("B8  Smart Scene Pass", g("B8", "smart_scene", "by_split", "tune", "pass_rate"), g("B8", "smart_scene", "by_split", "final", "pass_rate"), "pct"),
        ("B9  Voice PostProc Exact", g("B9", "voice", "by_split", "tune", "exact_rate"), g("B9", "voice", "by_split", "final", "exact_rate"), "pct"),
        ("B9  Handwriting Ctx Top-1", g("B9", "handwriting", "by_split", "tune", "top1_rate"), g("B9", "handwriting", "by_split", "final", "top1_rate"), "pct"),
    ]
    present = [r for r in split_rows if r[1] is not None or r[2] is not None]
    if present:
        lines.extend([
            "",
            "## Split Generalization (`tune` vs `final`)",
            "",
            "| Metric | `tune` | `final` | Gap (`final - tune`) |",
            "|---|---:|---:|---:|",
        ])
        for name, tv, fv, fmt in present:
            if fmt == "pct":
                ts = "-" if tv is None else f"{tv * 100:.1f}%"
                fs = "-" if fv is None else f"{fv * 100:.1f}%"
                gs = "-" if (tv is None or fv is None) else f"{(fv - tv) * 100:+.1f}pp"
            else:
                ts = "-" if tv is None else f"{tv:.4f}"
                fs = "-" if fv is None else f"{fv:.4f}"
                gs = "-" if (tv is None or fv is None) else f"{fv - tv:+.4f}"
            lines.append(f"| {name} | {ts} | {fs} | {gs} |")

    return "\n".join(lines) + "\n"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tag", help="Run tag (saved to eval/runs/<tag>/)")
    parser.add_argument("--split", choices=("all", "tune", "final"), default="all")
    parser.add_argument("--workers", type=int, default=8)
    parser.add_argument("--cli", type=Path, default=DEFAULT_CLI)
    parser.add_argument("--test-pipeline", type=Path, default=DEFAULT_TEST_PIPELINE)
    parser.add_argument("--rerank-dir", type=Path, default=DEFAULT_RERANK_DIR)
    parser.add_argument("--only", default="", help="Comma-separated subset e.g. B1,B2,B5,B6")
    parser.add_argument("--skip-tests", action="store_true", help="Skip B10 Gradle/CTest test runs")
    parser.add_argument("--compare", type=Path, default=None, help="Path to baseline summary.json for delta table")
    args = parser.parse_args()

    wanted = {x.strip().upper() for x in args.only.split(",") if x.strip()} if args.only else {f"B{i}" for i in range(1, 11)}
    run_dir = EVAL_DIR / "runs" / args.tag
    run_dir.mkdir(parents=True, exist_ok=True)

    git_head = subprocess.run(["git", "rev-parse", "--short", "HEAD"], cwd=str(ROOT), capture_output=True, text=True).stdout.strip()
    jdk21 = find_jdk21()
    if not jdk21 and ({"B4", "B7", "B8", "B9", "B10"} & wanted):
        print("ERROR: JDK 21 not found (set ZHEGUANG_JDK21 or install Temurin 21 in ~/.gradle/jdks)", file=sys.stderr)
        return 2
    if not args.cli.is_file() and ({"B1", "B2", "B3", "B5", "B6", "B8"} & wanted):
        print(f"ERROR: zheguang-cli.exe not found at {args.cli}", file=sys.stderr)
        return 2

    t_all = time.perf_counter()
    summary: dict[str, Any] = {
        "tag": args.tag,
        "split": args.split,
        "git_head": git_head,
        "cli_path": str(args.cli),
    }

    if "B1" in wanted:
        print("==> Running B1 (Short/Medium Typing: 203 cases x 4 schemes x 3 stages)...", flush=True)
        summary["B1"] = bench_b1(args.cli, args.split, args.workers, run_dir)
    if "B2" in wanted:
        print("==> Running B2 (Long-Sentence Decoding: 150 cases)...", flush=True)
        summary["B2"] = bench_b2(args.cli, args.split, args.workers)
    if "B3" in wanted:
        print("==> Running B3 (Contextual Rerank + 160 FIM Right-Context + KV-Cache Timing)...", flush=True)
        summary["B3"] = bench_b3(args.cli, args.test_pipeline, args.rerank_dir, args.split, args.workers)
    if "B4" in wanted:
        print("==> Running B4 (Next-Word Prediction via :core:predictionEval: 2400 probes)...", flush=True)
        summary["B4"] = bench_b4(jdk21, args.split, run_dir)
    if "B5" in wanted:
        print("==> Running B5 (End-to-End Typo Recovery: 200 typos + 50 clean controls)...", flush=True)
        summary["B5"] = bench_b5(args.cli, args.split, args.workers)
    if "B6" in wanted:
        print("==> Running B6 (CN/EN Mixed & Code-Switching: 150 EN/mixed + 50 CN controls)...", flush=True)
        summary["B6"] = bench_b6(args.cli, args.split, args.workers)
    if {"B7", "B8", "B9"} & wanted:
        print("==> Running B7/B8/B9 JVM Probes (Stateful, Smart Punct, Smart Scene, Voice, Handwriting)...", flush=True)
        jvm_res = run_jvm_probes(jdk21, args.split)
        if "B7" in wanted:
            summary["B7"] = jvm_res["B7_stateful"]
        if "B8" in wanted:
            live_dt = bench_b8_cli_datetime(args.cli, args.split, args.workers)
            summary["B8"] = {
                "smart_punct": jvm_res["B8_smart_punct"],
                "smart_scene": jvm_res["B8_smart_scene"],
                "live_datetime": live_dt,
            }
        if "B9" in wanted:
            summary["B9"] = {
                "voice": jvm_res["B9_voice"],
                "handwriting": jvm_res["B9_handwriting"],
                "adaptive_hit_test": jvm_res.get("B9_adaptive_hit", {}),
            }
    if "B10" in wanted:
        print("==> Running B10 (Fixture Validation & Unit Test Guardrails)...", flush=True)
        summary["B10"] = bench_b10(jdk21, args.skip_tests)

    summary["total_elapsed_s"] = round(time.perf_counter() - t_all, 2)
    json_path = run_dir / "summary.json"
    md_path = run_dir / "report.md"
    json_path.write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    baseline = json.loads(args.compare.read_text(encoding="utf-8")) if args.compare and args.compare.is_file() else None
    md = format_markdown(summary, baseline)
    md_path.write_text(md, encoding="utf-8")
    print("\n" + md, flush=True)
    print(f"Saved JSON -> {json_path}")
    print(f"Saved MD   -> {md_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
