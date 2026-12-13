#!/usr/bin/env bash
# Install ossDebug + ossDebugAndroidTest on a clean, unlocked API 35 AVD before running.
# Usage: ANDROID_SERIAL=emulator-5554 bash .github/scripts/check-crash-share.sh --disposable-emulator
set -euo pipefail

fail() { printf '%s\n' "$*" >&2; exit 1; }
[[ $# == 1 && $1 == --disposable-emulator && ${ANDROID_SERIAL:-} =~ ^emulator-[0-9]+$ ]] ||
    fail 'Explicit disposable AVD opt-in and ANDROID_SERIAL=emulator-<port> required.'
adb=(adb -s "$ANDROID_SERIAL")
shell() { timeout 12s "${adb[@]}" shell "$@" | tr -d '\r'; }
[[ $(shell getprop ro.kernel.qemu) == 1 && $(shell getprop ro.build.version.sdk) == 35 &&
   $(shell getprop sys.boot_completed) == 1 && $(shell am get-current-user) == 0 ]] ||
    fail 'Requires a booted API 35 Android Emulator running user 0.'
# shellcheck source=.github/scripts/ci-emulator-ui.sh
source "$(dirname "$0")/ci-emulator-ui.sh"
prepare_ci_ui_emulator "$ANDROID_SERIAL"

fail_focus() {
    capture_ui_focus "$ANDROID_SERIAL" >&2
    fail "$@"
}

pkg=mod.nb4a.mg
namespace=io.nekohasekai.sagernet
main="$pkg/$namespace.ui.MainActivity"
runner="$namespace.utils.ForegroundCrashProbe"
report_dir=no_backup/crash-reports
stamp=1700000000000
old="crash-$stamp-1-native.log"
fixture=$(printf 'NekoPro older build\ntimeEpochMs=%s\nsdk=35\nprocess=%s\nkind=native\nstatus=6\nimportance=100' "$stamp" "$pkg")
app() { shell run-as "$pkg" "$@"; }
foreground() {
    local activities
    activities=$(shell dumpsys activity activities) || return
    grep -E '^[[:space:]]*ResumedActivity:' <<< "$activities"
}
main_foreground() {
    local resumed windows focus
    resumed=$(foreground) || return
    [[ $resumed == *" u0 $main "* ]] || return 1
    windows=$(shell dumpsys window displays) || return
    focus=$(grep -F 'mCurrentFocus=' <<< "$windows") || return
    [[ $focus == *" u0 $main}"* || $focus == *" u0 $main "* ]]
}
sharesheet_foreground() {
    local resumed
    resumed=$(foreground) || return
    # The API 35 Google APIs image resumes the system ChooserActivityLauncher alias.
    grep -Eq ' u0 (android|com\.android\.intentresolver|com\.google\.android\.intentresolver)/([[:alnum:]_]+\.)*\.?(ChooserActivity(Launcher)?|ResolverActivity)([ }]|$)' <<< "$resumed"
}

# Never clear/replace existing app data. Refuse an initialized target (reinstall on a fresh AVD).
[[ $(app id -u) =~ ^[0-9]+$ ]] || fail 'Install the debuggable ossDebug APK first.'
registrations=$(shell pm list instrumentation "$pkg")
mapfile -t components < <(printf '%s\n' "$registrations" | awk -v runner="$runner" '
    /^instrumentation:/ {
        sub(/^instrumentation:/, "", $1)
        split($1, component, "/")
        if (component[2] == runner) print $1
    }')
if [[ ${#components[@]} != 1 ]]; then
    printf 'Installed instrumentation for %s:\n%s\n' "$pkg" "$registrations" >&2
    fail 'Expected exactly one registered Android crash-test runner.'
fi
probe=${components[0]}
entries=$(app ls -A .)
if [[ -n $entries ]] && grep -Eqv '^(cache|code_cache|lib|no_backup)$' <<< "$entries"; then
    fail 'Debug app data is not empty; use a freshly installed app on a disposable AVD.'
fi
if [[ $'\n'$entries$'\n' == *$'\nno_backup\n'* ]]; then
    [[ -z $(app ls -A no_backup) ]] || fail 'The AVD already has private app data.'
fi

app mkdir -p "$report_dir"
# Stream only fixture data; don't expose reports or system logs in shell output/artifacts.
printf '%s\n' "$fixture" | timeout 12s "${adb[@]}" shell -T \
    "run-as $pkg sh -c 'cat > $report_dir/$old'"
[[ $(app cat "$report_dir/$old") == "$fixture" ]] || fail 'Historical report fixture did not round-trip.'
[[ $(shell pm grant "$pkg" android.permission.POST_NOTIFICATIONS) == '' ]] || fail 'Permission grant failed.'
start_main() {
    local started
    started=$(shell am start -W -n "$main")
    [[ $started == *'Status: ok'* ]] || fail 'MainActivity could not start.'
    for ((i=0; i<24; i++)); do
        if main_foreground; then return; fi
        sleep .25
    done
    fail_focus 'MainActivity did not reach the resumed and focused foreground.'
}
check_history() {
    for ((i=0; i<12; i++)); do
        main_foreground || fail_focus 'Normal launch lost foreground with a historical report present.'
        sleep .25
    done
    [[ $(app cat "$report_dir/$old") == "$fixture" ]] || fail 'Historical report was changed.'
    [[ $(app ls -1 "$report_dir") != *"$old.shown"* ]] || fail 'Historical report was acknowledged.'
}
start_main
check_history
pid=$(shell pidof "$pkg")
[[ $pid =~ ^[0-9]+$ ]] || fail 'Expected exactly one foreground UI PID.'
# The successful instrumentation result only means armed. The following host assertions
# determine success, never the instrumentation status of an app that dies mid-test.
armed=$(timeout 15s "${adb[@]}" shell am instrument --no-restart -w --no-logcat \
    -e crashShareSmoke throw -e expectedPid "$pid" "$probe" | tr -d '\r')
[[ $armed == *"INSTRUMENTATION_RESULT: armedPid=$pid"* && $armed == *'INSTRUMENTATION_CODE: -1'* ]] ||
    fail 'Attach-only crash probe did not arm.'
for ((i=0; i<40; i++)); do
    if [[ -z $(shell pidof "$pkg" || :) ]] && sharesheet_foreground; then break; fi
    sleep .25
done
[[ -z $(shell pidof "$pkg" || :) ]] || fail 'Main UI PID did not exit or main was restarted by sharing.'
sharesheet_foreground || fail_focus 'No system chooser/resolver in foreground after crash.'
[[ $(shell pidof "$pkg:crash_report") =~ ^[0-9]+$ ]] || fail 'Crash report process not running.'
reports=$(app ls -1 "$report_dir")
mapfile -t fresh < <(grep -E "^crash-[0-9]+-$pid-java\\.log$" <<< "$reports")
[[ ${#fresh[@]} == 1 ]] || fail 'Expected exactly one fresh Java report for the crashed UI PID.'
report=$(app cat "$report_dir/${fresh[0]}")
[[ $report == *'ForegroundCrashProbe'* && $report == *'java.lang.RuntimeException'* &&
   $report != *'synthetic-crash-share-secret.invalid'* ]] || fail 'Crash provenance/sanitization check failed.'
# Dismiss without selecting an external recipient, and check another normal launch.
shell input keyevent KEYCODE_BACK >/dev/null
start_main
[[ $(shell pidof "$pkg") != "$pid" ]] || fail 'Manual relaunch did not use a fresh UI PID.'
check_history

printf '%s\n' 'API 35: old report stayed private; foreground UI PID exited; system chooser appeared.'
