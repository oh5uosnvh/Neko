#!/usr/bin/env bash
# Shared by the UI gates on the disposable API 35 GitHub Actions emulator.

prepare_ci_ui_emulator() {
    [[ ${GITHUB_ACTIONS:-} == true ]] || return 0
    local serial=${1:-} installed enabled disabled
    local messages=com.google.android.apps.messaging
    if [[ ! $serial =~ ^emulator-[0-9]+$ ]]; then
        echo 'CI UI isolation requires an explicit emulator serial.' >&2
        return 1
    fi
    local -a emulator=(timeout 12s adb -s "$serial" shell)
    if [[ $("${emulator[@]}" getprop ro.kernel.qemu | tr -d '\r') != 1 ||
          $("${emulator[@]}" getprop ro.build.version.sdk | tr -d '\r') != 35 ||
          $("${emulator[@]}" getprop sys.boot_completed | tr -d '\r') != 1 ||
          $("${emulator[@]}" am get-current-user | tr -d '\r') != 0 ]]; then
        echo 'CI UI isolation requires a booted API 35 emulator running user 0.' >&2
        return 1
    fi

    # An ANR from the image's unused Google Messages can cover the app, leaving
    # its activity resumed but preventing focus and UIAutomator interaction.
    # Do not suppress ANRs globally or change the system chooser/resolver.
    installed=$("${emulator[@]}" pm list packages --user 0 "$messages" | tr -d '\r') || return 1
    grep -Fxq "package:$messages" <<< "$installed" || return 0
    enabled=$("${emulator[@]}" pm list packages -e --user 0 "$messages" | tr -d '\r') || return 1
    if grep -Fxq "package:$messages" <<< "$enabled"; then
        "${emulator[@]}" pm disable-user --user 0 "$messages" || return 1
        # Also clear any process/ANR dialog left over from emulator startup.
        "${emulator[@]}" am force-stop --user 0 "$messages" || return 1
    fi
    disabled=$("${emulator[@]}" pm list packages -d --user 0 "$messages" | tr -d '\r') || return 1
    if ! grep -Fxq "package:$messages" <<< "$disabled"; then
        printf 'Failed to isolate %s on %s.\n' "$messages" "$serial" >&2
        return 1
    fi
}

capture_ui_focus() {
    local serial=$1
    [[ $serial =~ ^emulator-[0-9]+$ ]] || return 1
    local -a emulator=(timeout 12s adb -s "$serial" shell)
    "${emulator[@]}" dumpsys window displays | grep -E 'mCurrentFocus=|mFocusedApp=' || :
    "${emulator[@]}" dumpsys activity activities | grep -E 'ResumedActivity:' || :
}
