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

# The overlap test exercises URLTest without an OS network handover. Use a
# single transport on this disposable emulator and wait for its real default
# route, rather than relying on the Wi-Fi toggle or emulator boot completion.
prepare_ci_wifi_underlay() {
    [[ ${GITHUB_ACTIONS:-} == true ]] || return 0
    local serial=${1:-} dump default wifi= stable=0 previous= deadline line caps cellular
    local agent='^[[:space:]]*NetworkAgentInfo\{network\{([0-9]+)\}.*Transports: ([A-Z_]+) Capabilities: ([A-Z0-9_&]+)'
    if [[ ! $serial =~ ^emulator-[0-9]+$ ]]; then
        echo 'CI network isolation requires an explicit emulator serial.' >&2
        return 1
    fi
    local -a emulator=(timeout 12s adb -s "$serial" shell)
    if [[ $("${emulator[@]}" getprop ro.kernel.qemu | tr -d '\r') != 1 ]]; then
        echo 'CI network isolation requires an Android emulator.' >&2
        return 1
    fi
    "${emulator[@]}" svc wifi enable || return 1
    "${emulator[@]}" svc data disable || return 1

    deadline=$((SECONDS + 90))
    while (( SECONDS < deadline )); do
        dump=$("${emulator[@]}" dumpsys connectivity) || return 1
        default=
        wifi=
        cellular=0
        if [[ $dump =~ Active\ default\ network:\ ([0-9]+) ]]; then
            default=${BASH_REMATCH[1]}
            # The app requests the best non-VPN network, not just the system default.
            # Wait until mobile data has actually lost its eligible network agent.
            while IFS= read -r line; do
                if [[ $line =~ $agent ]]; then
                    caps="&${BASH_REMATCH[3]}&"
                    if [[ ${BASH_REMATCH[1]} == "$default" && ${BASH_REMATCH[2]} == WIFI && $caps == *'&VALIDATED&'* ]]; then
                        wifi=$default
                    elif [[ ${BASH_REMATCH[2]} == CELLULAR && $caps == *'&INTERNET&'* && $caps == *'&NOT_RESTRICTED&'* && $caps == *'&NOT_VPN&'* ]]; then
                        cellular=1
                    fi
                fi
            done <<< "$dump"
        fi
        if [[ -n $wifi && $cellular == 0 ]]; then
            if [[ $wifi != "$previous" ]]; then stable=0; fi
            stable=$((stable + 1))
            if (( stable >= 3 )); then
                printf 'CI emulator %s: validated Wi-Fi is the stable default (netId=%s); mobile data disabled.\n' "$serial" "$wifi"
                return 0
            fi
        else
            stable=0
        fi
        previous=$wifi
        sleep 1
    done
    printf 'No stable Wi-Fi-only underlay on %s (last default netId=%s; eligible cellular=%s).\n' "$serial" "${default:-none}" "$cellular" >&2
    return 1
}

capture_ui_focus() {
    local serial=$1
    [[ $serial =~ ^emulator-[0-9]+$ ]] || return 1
    local -a emulator=(timeout 12s adb -s "$serial" shell)
    "${emulator[@]}" dumpsys window displays | grep -E 'mCurrentFocus=|mFocusedApp=' || :
    "${emulator[@]}" dumpsys activity activities | grep -E 'ResumedActivity:' || :
}
