#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

# 九键候选质量门禁：夹具校验 → 单测 → 真机回放 → 打分 → 与基线配对比较。
#
# 用法：bash eval/run.sh <标签> [基线目录]
#   FUZZY=1 时 26 键回放带全套模糊音（默认关，基线可比性靠它保持一致）。
#   基线目录默认 eval/baseline/current；不存在时只打分不比较。
# 退出码：与 compare.py 一致（2 证据无效 > 1 退步 > 3 门禁没跑完 > 0 通过）。
set -u

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LABEL="${1:-}"
BASELINE="${2:-$ROOT/eval/baseline/current}"
REPLAY_TESTS="dev.yunluo.zheguang.rimengine.EvalReplayTest,dev.yunluo.zheguang.rimengine.EvalReplayPinyinTest"
PACKAGE="dev.yunluo.zheguang"
RUN="$ROOT/eval/runs/${LABEL}"

if [ -z "$LABEL" ]; then
  echo "用法：bash eval/run.sh <标签> [基线目录]" >&2
  exit 2
fi

cd "$ROOT" || exit 2
mkdir -p "$RUN"

echo "== 夹具校验"
python3 eval/check_fixtures.py || exit $?

for test in EvalReplayTest EvalReplayPinyinTest; do
  if [ ! -f "$ROOT/engine-rime/src/androidTest/kotlin/dev/yunluo/zheguang/rimengine/$test.kt" ]; then
    echo "INCOMPLETE 回放测试还没写：engine-rime/src/androidTest/.../$test.kt" >&2
    exit 3
  fi
done

echo "== 纯 Kotlin 单测"
./gradlew :core:test :engine:test -q || exit $?

echo "== 清用户词库（回放必须冷启动）"
adb shell run-as "$PACKAGE" rm -rf files/rime/user

echo "== 真机回放（模糊音 ${FUZZY:-0}）"
./gradlew :engine-rime:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class="$REPLAY_TESTS" \
  -Pandroid.testInstrumentationRunnerArguments.fuzzy="${FUZZY:-0}" -q
status=$?
if [ $status -ne 0 ]; then
  echo "INCOMPLETE 回放测试失败（exit $status）" >&2
  exit 3
fi

# 回放测试把事件写进 additional_test_output（AGP 收进结果目录），stdout 只是备份
cat "$ROOT"/engine-rime/build/outputs/androidTest-results/connected/*/*/replay.tsv 2>/dev/null \
  | grep '^EVAL' > "$RUN/replay.tsv"
if [ ! -s "$RUN/replay.tsv" ]; then
  grep -ho 'EVAL	.*' "$ROOT"/engine-rime/build/outputs/androidTest-results/connected/*/*/logcat-*.txt \
    2>/dev/null | head -n -0 > "$RUN/replay.tsv"
fi
lines=$(wc -l < "$RUN/replay.tsv" | tr -d ' ')
echo "== 事件 $lines 条"
if [ "$lines" -eq 0 ]; then
  echo "INCOMPLETE 没有收到 EVAL 事件" >&2
  exit 3
fi

echo "== 打分"
python3 eval/score.py "$RUN/replay.tsv" --json "$RUN/score.json"
status=$?
if [ $status -ne 0 ]; then
  exit $status
fi

if [ -f "$BASELINE/replay.tsv" ]; then
  echo "== 与基线比较：$BASELINE"
  python3 eval/compare.py "$BASELINE/replay.tsv" "$RUN/replay.tsv" --json "$RUN/compare.json"
  exit $?
fi

echo "没有基线（$BASELINE/replay.tsv），本次结果可存为基线："
echo "  mkdir -p \"\$(dirname $BASELINE)\" && cp -r $RUN $BASELINE"
exit 0
