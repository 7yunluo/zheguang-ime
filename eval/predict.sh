#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

# 联想整链路门禁：真机录制 rime 预测段 → 离线跑融合与消融 → 打分 → 与基线配对比较。
#
# 用法：bash eval/predict.sh <标签> [基线目录]
#   基线目录默认 eval/baseline/predict；不存在时只打分不比较。
# 退出码：与 score_predict.py 一致（2 证据无效 > 1 退步 > 3 门禁没跑完 > 0 通过）。
set -u

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LABEL="${1:-}"
BASELINE="${2:-$ROOT/eval/baseline/predict}"
PROBES="$ROOT/eval/fixtures/prediction_cases.tsv"
TEST="dev.yunluo.zheguang.rimengine.EvalPredictTest"
RUN="$ROOT/eval/runs/${LABEL}"

if [ -z "$LABEL" ]; then
  echo "用法：bash eval/predict.sh <标签> [基线目录]" >&2
  exit 2
fi
if [ ! -f "$PROBES" ]; then
  echo "INCOMPLETE 没有探针：$PROBES（先跑 dict/build_prediction_eval.py）" >&2
  exit 3
fi

cd "$ROOT" || exit 2
mkdir -p "$RUN"

echo "== 探针 $(grep -vc '^#' "$PROBES") 条"
if ! adb get-state >/dev/null 2>&1; then
  echo "INCOMPLETE 没有连接的设备，联想回放要真机跑 rime" >&2
  exit 3
fi

echo "== 真机录制 rime 预测段"
./gradlew :engine-rime:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class="$TEST" -q
status=$?
if [ $status -ne 0 ]; then
  echo "INCOMPLETE 回放测试失败（exit $status）" >&2
  exit 3
fi

# 事件打在 stdout 上，AGP 收的 logcat 是唯一能留下的副本（测试包跑完就卸载了）
LOGCAT=$(ls -t "$ROOT"/engine-rime/build/outputs/androidTest-results/connected/*/*/logcat-*EvalPredictTest* 2>/dev/null | head -1)
if [ -z "$LOGCAT" ] || [ ! -f "$LOGCAT" ]; then
  echo "INCOMPLETE 没找到回放的 logcat" >&2
  exit 3
fi
sed -n 's/.*System\.out: \(PRED\t.*\)$/\1/p' "$LOGCAT" > "$RUN/predict-rime.tsv"
sed -n 's/.*System\.out: \(EVAL\t.*\)$/\1/p' "$LOGCAT" > "$RUN/all-events.tsv"
grep $'\treorder_' "$RUN/all-events.tsv" > "$RUN/candidates.tsv" || true
rm -f "$RUN/all-events.tsv"
hit=$(awk -F'\t' '$3=="ok" && $4!="-" {c++} END {print c+0}' "$RUN/predict-rime.tsv")
lines=$(wc -l < "$RUN/predict-rime.tsv" | tr -d ' ')
echo "== rime 预测段 $hit / $lines 条有候选；调序事件 $(wc -l < "$RUN/candidates.tsv" | tr -d ' ') 条"
if [ "$lines" -eq 0 ]; then
  echo "INCOMPLETE 没有收到 PRED 事件" >&2
  exit 3
fi

echo "== 离线跑融合与消融"
./gradlew :core:predictionEval \
  -PevalArgs="--probes $PROBES --rime $RUN/predict-rime.tsv \
    --personal $ROOT/eval/fixtures/personal_pairs.tsv.gz --out $RUN/events.tsv" -q || exit 3
if [ ! -s "$RUN/events.tsv" ]; then
  echo "INCOMPLETE 没有 EVAL 事件" >&2
  exit 3
fi

echo "== 打分：联想行"
python3 eval/score_predict.py "$RUN/events.tsv" --probes "$PROBES" \
  --baseline "$BASELINE" --json "$RUN/score.json"
status=$?
if [ $status -ne 0 ]; then
  exit $status
fi

echo "== 打分：上文调序"
python3 eval/score_predict.py "$RUN/candidates.tsv" --probes "$PROBES" \
  --require reorder_after,reorder_before --baseline "$BASELINE-candidates" \
  --baseline-name candidates-score.json --json "$RUN/candidates-score.json"
status=$?
if [ $status -ne 0 ]; then
  exit $status
fi

if [ -f "$BASELINE/score.json" ]; then
  exit 0
fi
echo "没有基线（$BASELINE），本次结果可存为基线："
echo "  mkdir -p \"$BASELINE\" && cp $RUN/events.tsv $RUN/predict-rime.tsv $RUN/score.json \"$BASELINE\"/"
exit 0
