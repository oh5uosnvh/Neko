#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/../.."
source .github/scripts/ci-emulator-ui.sh
prepare_ci_ui_emulator "${ANDROID_SERIAL:-}"
evidence="${EDITOR_PERF_OUT:-${RUNNER_TEMP:-/tmp}/editor-perf}"
mkdir -p "$evidence"
log="$evidence/editor-perf.log"
start=$(adb shell "date '+%m-%d %H:%M:%S.000'" | tr -d '\r')
class=io.nekohasekai.sagernet.ui.SubscriptionConfigPerformanceTest
if [[ -n ${1:-} ]]; then class="$class,$1"; fi

status=0
bash NekoBox/gradlew -p NekoBox :app:connectedOssDebugAndroidTest --no-daemon \
    "-Pandroid.testInstrumentationRunnerArguments.class=$class" || status=$?
# UTP snapshots logcat per test. A long suite can overwrite earlier measurements
# in the device ring buffer before the Gradle command returns.
results=NekoBox/app/build/outputs/androidTest-results/connected
python3 .github/scripts/collect-editor-perf.py "$results" > "$log"
cat "$log"
if (( status != 0 )); then
    adb logcat -d -T "$start" -v threadtime -s 'NekoCrashTrace:E' '*:S' > "$evidence/debug-crash-traces.log" || :
    if [[ ${GITHUB_ACTIONS:-} == true ]]; then
        capture_ui_focus "$ANDROID_SERIAL" > "$evidence/failure-focus.txt" || :
    fi
    exit "$status"
fi

# Group documents exercise YAML, Base64 imports and plain links. The node editor
# exercises JSON independently. Require all six measurements for each size.
for format in YAML BASE64 PLAIN JSON; do
    for lines in 30000 70000; do
        for metric in open scroll type find_tail replace_all undo; do
            if ! grep -Eq "^$format/$lines \([0-9]+ bytes\) measured $metric " "$log"; then
                printf 'Missing editor metric: %s/%s %s\n' "$format" "$lines" "$metric" >&2
                exit 1
            fi
        done
    done
done
