#!/usr/bin/env bash
# 用法: research/run_research.sh [测试过滤，默认 research.*]
# 环境变量:
#   RESEARCH_USE_MIRROR=1  使用 Google Maven Central 镜像（解决云端 IP 偶发 429）
#   RESEARCH_OFFLINE=1     离线运行（依赖缓存就绪后可秒级执行）
set -euo pipefail
cd "$(dirname "$0")/.."
FILTER="${1:-research.*}"
EXTRA_ARGS=()
if [[ "${RESEARCH_USE_MIRROR:-0}" == "1" ]]; then
  EXTRA_ARGS+=(-I research/gradle/maven-mirror.init.gradle)
fi
if [[ "${RESEARCH_OFFLINE:-0}" == "1" ]]; then
  EXTRA_ARGS+=(--offline)
fi
mkdir -p research/results
set +e
bash ./gradlew "${EXTRA_ARGS[@]}" -I research/gradle/research.init.gradle :app:testDebugUnitTest --tests "$FILTER" --console=plain -i > research/results/last_run.log 2>&1
RC=$?
set -e
grep -E "^(research\.|\s*\[R1\])|PASSED|FAILED|BUILD|tests completed|e: file:" research/results/last_run.log || true
exit "$RC"
