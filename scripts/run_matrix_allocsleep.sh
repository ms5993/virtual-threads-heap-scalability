#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CP="${ROOT_DIR}/out"
OUTROOT="${ROOT_DIR}/results/alloc_sleep"

MAIN="VtAllocSleepBenchmark"
MODE="vt"

HEAPS=(1g 2g 4g)
CONCURRENCY_LIST=(2000 8000 16000 32000 64000)
REPS=5

DURATION_SEC=10
WARMUP_SEC=3

ALLOC_KB=64
TASK_DURATION_MS=10
SAMPLE_EVERY=100
TOUCH=true

# Cooldowns
SLEEP_BETWEEN_RUNS=2
SLEEP_BETWEEN_HEAPS=12

# Sanity checks
if [[ ! -f "${CP}/${MAIN}.class" ]]; then
  echo "ERROR: Missing ${CP}/${MAIN}.class"
  echo "Compile it, e.g.: javac -d out src/${MAIN}.java"
  exit 1
fi

mkdir -p "${OUTROOT}"

warmup () {
  local heap="$1"
  echo "== WARMUP alloc_sleep heap=${heap} =="
  java -Xms"${heap}" -Xmx"${heap}" \
    -Dmode="${MODE}" -Dconcurrency=8000 \
    -DdurationSec=3 -DwarmupSec=1 \
    -DallocKB="${ALLOC_KB}" -DtaskDurationMs="${TASK_DURATION_MS}" \
    -DsampleEvery=500 -Dtouch="${TOUCH}" \
    -cp "${CP}" "${MAIN}" > /dev/null
}

run_one () {
  local heap="$1" conc="$2" rep="$3"
  local outdir="${OUTROOT}/heap${heap}/c${conc}"
  mkdir -p "${outdir}"

  local repid
  repid=$(printf "%02d" "${rep}")

  local csv="${outdir}/rep${repid}.csv"
  local gclog="${outdir}/rep${repid}.gc.log"
  local timelog="${outdir}/rep${repid}.time.txt"

  echo "== alloc_sleep heap=${heap} conc=${conc} rep=${repid} =="

  { /usr/bin/time -l \
      java -Xms"${heap}" -Xmx"${heap}" \
      "-Xlog:gc*:file=${gclog}:time,level,tags" \
      -Dbenchmark=alloc_sleep \
      -Dmode="${MODE}" -Dconcurrency="${conc}" \
      -DdurationSec="${DURATION_SEC}" -DwarmupSec="${WARMUP_SEC}" \
      -DallocKB="${ALLOC_KB}" -DtaskDurationMs="${TASK_DURATION_MS}" \
      -DsampleEvery="${SAMPLE_EVERY}" -Dtouch="${TOUCH}" \
      -cp "${CP}" "${MAIN}" ; } \
    2> "${timelog}" \
    | tee "${csv}" > /dev/null

  sleep "${SLEEP_BETWEEN_RUNS}"
}

for heap in "${HEAPS[@]}"; do
  warmup "${heap}"

  for conc in "${CONCURRENCY_LIST[@]}"; do
    for rep in $(seq 1 "${REPS}"); do
      run_one "${heap}" "${conc}" "${rep}"
    done
  done

  echo "== COOLDOWN after heap=${heap} (${SLEEP_BETWEEN_HEAPS}s) =="
  sleep "${SLEEP_BETWEEN_HEAPS}"
done

echo "DONE: ${OUTROOT}"
