#!/usr/bin/env bash
set -euo pipefail

if [[ ${ANDROID_SERIAL:-} != emulator-5554 ]] ||
   [[ $(adb -s "$ANDROID_SERIAL" shell getprop ro.kernel.qemu | tr -d '\r') != 1 ]]; then
  echo 'Android regression checks require the CI emulator.' >&2
  exit 1
fi

# Isolate the emulator before the debug build/install leaves it idle for minutes.
# shellcheck source=.github/scripts/ci-emulator-ui.sh
source "$(dirname "$0")/ci-emulator-ui.sh"
prepare_ci_ui_emulator "$ANDROID_SERIAL"

if [[ ${NEKOPRO_ARM64_CANDIDATE:-false} == true ]]; then
  # Applies to every Gradle invocation below, including check-editor-perf.sh.
  export ORG_GRADLE_PROJECT_nekoproCiAbiMode=x86_64-emulator
fi

# The crash probe needs a fresh debug install and runs before any other UI tests.
crash_status=0
bash NekoBox/gradlew -p NekoBox :app:installOssDebug :app:installOssDebugAndroidTest --no-daemon \
    -PforegroundCrashProbe=true &&
    bash .github/scripts/check-crash-share.sh --disposable-emulator || crash_status=$?

# Both A/B test exits live inside this disposable emulator.
adb -s "$ANDROID_SERIAL" shell appops set mod.nb4a.mg ACTIVATE_VPN allow

instrumentation_status=0
extra=io.nekohasekai.sagernet.ui.BackupImportModeInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.GroupDnsManagerSheetInstrumentedTest
extra+=,io.nekohasekai.sagernet.ipinfo.IpQuerySheetInstrumentedTest
extra+=,io.nekohasekai.sagernet.database.GroupCredentialStoreInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.GroupCredentialSheetInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.ConfigurationEditorMotionInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.ConfigSavedToastInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.ThemePickerInstrumentedTest
extra+=,io.nekohasekai.sagernet.widget.NodeFeedbackMotionInstrumentedTest
extra+=,io.nekohasekai.sagernet.database.DeleteUndoInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.GroupJumpNavigationInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.CreatedGroupNavigationInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.UrlTestScrollInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.UrlTestBatchEnvironmentInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.GroupTimingStressInstrumentedTest
extra+=,io.nekohasekai.sagernet.widget.SelectedGroupDeletionMotionInstrumentedTest
extra+=,io.nekohasekai.sagernet.database.LatencyWriterInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.GroupSearchInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.GlobalSearchCardGestureInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.profile.ChainSettingsInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.ConfigEditorHandleInstrumentedTest
extra+=,io.nekohasekai.sagernet.utils.CrashShareInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.LargeUiStateInstrumentedTest
extra+=,io.nekohasekai.sagernet.group.RecoveredGroupConfigInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.SubscriptionLinkWarningInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.DuplicateGroupNavigationInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.GroupPickerGestureInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.CardSwipeDeletionInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.GroupCardClipboardExportInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.SubscriptionUserAgentInstrumentedTest
extra+=,io.nekohasekai.sagernet.group.BatchGroupImportInstrumentedTest
extra+=,io.nekohasekai.sagernet.group.NodeFileSelectionInstrumentedTest
extra+=,io.nekohasekai.sagernet.group.AppRouteTrafficInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.RecentTaskVisibilityInstrumentedTest
extra+=,io.nekohasekai.sagernet.ui.SelectionSwitchInstrumentedTest
# Keep the overlap test on one transport; leave all its traffic assertions intact.
if prepare_ci_wifi_underlay "$ANDROID_SERIAL"; then
  bash .github/scripts/check-editor-perf.sh "$1,$extra" || instrumentation_status=$?
else
  instrumentation_status=1
  evidence="${EDITOR_PERF_OUT:-${RUNNER_TEMP:-/tmp}/editor-perf}"
  mkdir -p "$evidence"
  timeout 12s adb -s "$ANDROID_SERIAL" shell dumpsys connectivity > "$evidence/underlay-preflight.txt" 2>&1 || :
fi
if (( instrumentation_status != 0 )); then
  evidence="${EDITOR_PERF_OUT:-${RUNNER_TEMP:-/tmp}/editor-perf}"
  mkdir -p "$evidence"
  debug_pkg=mod.nb4a.mg
  report_dir=no_backup/crash-reports
  # The foreground handler may restart the process before AndroidRuntime logs it.
  # This disposable emulator uses fixtures only; app-generated traces omit messages.
  adb -s "$ANDROID_SERIAL" shell run-as "$debug_pkg" ls -1 "$report_dir" |
    while IFS= read -r name; do
      name=${name%$'\r'}
      [[ $name =~ ^crash-[0-9]+-[0-9]+-java\.log$ ]] || continue
      adb -s "$ANDROID_SERIAL" exec-out run-as "$debug_pkg" cat "$report_dir/$name" </dev/null > "$evidence/$name" || :
    done || :
fi

# The next Gradle invocation replaces connected test reports, including on failure.
results=NekoBox/app/build/outputs/androidTest-results/connected
if [[ -d "$results" ]]; then
  evidence="${EDITOR_PERF_OUT:-${RUNNER_TEMP:-/tmp}/editor-perf}"
  mkdir -p "$evidence"
  cp -a "$results" "$evidence/ui-connected"
fi

# The restore fixtures replace the debug app's database. Run them in a separate
# instrumentation invocation after other UI tests, before the signed upgrade.
backup_status=0
bash NekoBox/gradlew -p NekoBox :app:connectedOssDebugAndroidTest --no-daemon \
    -Pandroid.testInstrumentationRunnerArguments.class=io.nekohasekai.sagernet.backup.BackupRestoreInstrumentedTest || backup_status=$?

upgrade_status=0
case "$GITHUB_REF" in
  refs/heads/feat/*|refs/heads/main|refs/tags/v*)
    # Debug and release now have the same application ID and different signing keys.
    # Remove only the disposable debug fixture before exercising both signed apps.
    # The connected-test runner may already have removed its target. An adb error
    # is not evidence of absence; require an actual successful package listing.
    pkg=mod.nb4a.mg
    if installed=$(adb -s "$ANDROID_SERIAL" shell pm list packages --user 0 "$pkg"); then
      if grep -Fxq "package:$pkg" <<< "${installed//$'\r'/}"; then
        adb -s "$ANDROID_SERIAL" uninstall "$pkg" || upgrade_status=$?
      fi
    else
      upgrade_status=1
    fi
    if (( upgrade_status == 0 )); then
      bash .github/scripts/check-android-upgrade.sh "$2" || upgrade_status=$?
    fi
    ;;
esac

printf 'Android regression exit codes: crash=%s instrumentation=%s backup=%s upgrade=%s\n' "$crash_status" "$instrumentation_status" "$backup_status" "$upgrade_status"
(( crash_status == 0 && instrumentation_status == 0 && backup_status == 0 && upgrade_status == 0 ))
