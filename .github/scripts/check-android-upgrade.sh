#!/usr/bin/env bash
set -euo pipefail

# Never use an attached personal device for this regression test.
serial='emulator-5554'
adb_cmd=(adb -s "$serial")
[[ $("${adb_cmd[@]}" shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]]
# shellcheck source=.github/scripts/ci-emulator-ui.sh
source "$(dirname "$0")/ci-emulator-ui.sh"
prepare_ci_ui_emulator "$serial"
expected_version=${3:-$(grep -E '^VERSION_NAME=' NekoBox/nb4a.properties | head -n1 | cut -d= -f2- | tr -d '\r\n ')}
new_apk=${2:-NekoBox/app/build/outputs/apk/oss/release/NekoBox-${expected_version}-x86_64.apk}
# A fresh fork has no old APK signed with its key. Verify reinstall data retention;
# later CI runs may pass a previous MG release as the first argument.
old_apk=${1:-$new_apk}
pkg=$(grep -E '^PACKAGE_NAME=' NekoBox/nb4a.properties | cut -d= -f2- | tr -d '\r\n ')
main_class=io.nekohasekai.sagernet.ui.MainActivity
# The pinned historical MG release predates the permanent application ID.
old_pkg=$pkg
if [[ $old_apk != "$new_apk" ]]; then
  aapt="${ANDROID_HOME:?}/build-tools/$(ls "$ANDROID_HOME/build-tools" | sort -V | tail -1)/aapt"
  badging=$("$aapt" dump badging "$old_apk")
  old_pkg=$(sed -n "s/^package: name='\([^']*\)'.*/\1/p" <<< "$badging")
  [[ -n $old_pkg ]]
fi
activity=$old_pkg/$main_class
marker=NekoPro-Upgrade-Smoke

export ADB_SERIAL=$serial

ui_dump() {
  "${adb_cmd[@]}" shell uiautomator dump /data/local/tmp/neko-upgrade-window.xml >/dev/null &&
    "${adb_cmd[@]}" exec-out cat /data/local/tmp/neko-upgrade-window.xml
}

wait_for_view() {
  local attr=$1 value=$2 mode=${3:-visible} xml result
  for ((attempt=0; attempt<12; attempt++)); do
    if xml=$(ui_dump) && result=$(python3 -c '
import sys, re, xml.etree.ElementTree as ET
for node in ET.fromstring(sys.stdin.read()).iter("node"):
    actual = node.get(sys.argv[1], "")
    expected = sys.argv[2]
    if sys.argv[1] == "text":
        # ProfileNameTextView inserts zero-width separators to preserve glyph spacing.
        actual = "".join(ch for ch in actual if ch not in "\u200b\u200c\u200d\ufeff")
        expected = "".join(ch for ch in expected if ch not in "\u200b\u200c\u200d\ufeff")
    if actual != expected or (sys.argv[3] == "enabled" and node.get("enabled") != "true"):
        continue
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.attrib["bounds"]))
    if x2 > x1 and y2 > y1:
        print((x1+x2)//2, (y1+y2)//2)
        break
else:
    sys.exit(1)
' "$attr" "$value" "$mode" <<< "$xml"); then
      printf '%s\n' "$result"
      return 0
    fi
    sleep 1
  done
  mkdir -p "$RUNNER_TEMP/native-ui-evidence"
  capture_ui_focus "$serial" > "$RUNNER_TEMP/native-ui-evidence/failure-focus.txt" || true
  "${adb_cmd[@]}" exec-out screencap -p > "$RUNNER_TEMP/native-ui-evidence/failure.png" || true
  ui_dump > "$RUNNER_TEMP/native-ui-evidence/failure.xml" || true
  "${adb_cmd[@]}" logcat -d -b all -t 8000 > "$RUNNER_TEMP/native-ui-evidence/logcat.txt" || true
  echo "Timed out waiting for $mode $attr=$value" >&2
  return 1
}

tap_view() {
  local position x y
  position=$(wait_for_view "$1" "$2" enabled) || return 1
  read -r x y <<< "$position"
  "${adb_cmd[@]}" shell input tap "$x" "$y"
}

"${adb_cmd[@]}" install -g "$old_apk"
"${adb_cmd[@]}" shell am start -W -n "$activity" -a android.intent.action.VIEW -d "socks://fixture.example:1080#$marker"
wait_for_view text 'Import profile' >/dev/null
read -r x y <<< "$(wait_for_view resource-id android:id/button1)"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view text "$marker" >/dev/null

# Import with the old APK, where Heysocks is still stored as a JSON ConfigBean.
legacy_xhttp=$(python3 -c 'from urllib.parse import urlencode; print("xhttp://192.0.2.2:443?" + urlencode({"password":"upgrade-fixture", "sess":"ab"*68, "auth":"cd"*49}) + "#Legacy-XHTTP-Smoke")')
"${adb_cmd[@]}" shell "am start -W -n '$activity' -a android.intent.action.VIEW -d '$legacy_xhttp'"
wait_for_view text 'Import profile' >/dev/null
read -r x y <<< "$(wait_for_view resource-id android:id/button1)"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view text 'Legacy-XHTTP-Smoke' >/dev/null

# Seed a completed cache on the disposable emulator; this is UI evidence, not a live probe.
FIXTURE_PACKAGE="$old_pkg" python3 .github/scripts/seed-cached-topology.py

# Android keeps each package's database private. Exercise the app's real JSON
# export/import across identities before checking signed in-place reinstall.
if [[ $old_pkg != "$pkg" ]]; then
  "${adb_cmd[@]}" shell am start -W -n "$activity"
  tap_view content-desc 'Navigation menu'
  tap_view text 'Tools'
  tap_view content-desc 'Backup'
  # Old releases differ in which sections default to checked.
  for section in backup_configurations backup_rules backup_settings; do
    id="$old_pkg:id/$section"
    wait_for_view resource-id "$id" >/dev/null
    checked=$(ui_dump | python3 -c 'import sys, xml.etree.ElementTree as E; print(next(n.get("checked") for n in E.parse(sys.stdin).iter("node") if n.get("resource-id") == sys.argv[1]))' "$id")
    if [[ $checked == false ]]; then tap_view resource-id "$id"; fi
  done
  tap_view resource-id "$old_pkg:id/action_share"
  # Transfer only the synthetic backup prepared by the old release's share UI.
  # seed-cached-topology already enabled root on this CI emulator.
  backup_dir="/data/user/0/$old_pkg/cache/share_backup"
  export_file=''
  for ((i=0; i<25; i++)); do
    export_file=$("${adb_cmd[@]}" shell ls "$backup_dir" 2>/dev/null | tr -d '\r') || :
    [[ $export_file == nekobox_backup_*.json ]] && break
    sleep .2
  done
  [[ $export_file == nekobox_backup_*.json && $export_file != */* ]]
  filename=MG-migration.json
  destination=/sdcard/Download/$filename
  "${adb_cmd[@]}" shell cp "$backup_dir/$export_file" "$destination"
  "${adb_cmd[@]}" shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file://$destination" >/dev/null
  "${adb_cmd[@]}" shell am force-stop "$old_pkg"
  activity=$pkg/$main_class
  "${adb_cmd[@]}" install -g "$new_apk"
  "${adb_cmd[@]}" shell am start -W -n "$activity"
  tap_view content-desc 'Navigation menu'
  tap_view text 'Tools'
  tap_view content-desc 'Backup'
  tap_view resource-id "$pkg:id/action_import_file"
  tap_view content-desc 'Show roots'
  tap_view text 'Downloads'
  tap_view text "$filename"
  tap_view resource-id "$pkg:id/backup_rules"
  tap_view resource-id "$pkg:id/backup_settings"
  tap_view resource-id android:id/button1
  wait_for_view text "$marker" >/dev/null
  wait_for_view text 'Legacy-XHTTP-Smoke' >/dev/null
  printf 'Migrated the old signed app backup into %s with both fixtures present.\n' "$pkg"
fi
export FIXTURE_PACKAGE=$pkg
"${adb_cmd[@]}" shell am force-stop "$pkg"
"${adb_cmd[@]}" install -r -g "$new_apk"
package_info=$("${adb_cmd[@]}" shell dumpsys package "$pkg")
if ! grep -Fq "versionName=${expected_version}" <<< "$package_info"; then
  echo "Installed version is not ${expected_version}." >&2
  exit 1
fi
"${adb_cmd[@]}" shell am start -W -n "$activity"
wait_for_view text "$marker" >/dev/null
printf 'Signed MG install/reinstall to %s preserved the imported test profile.\n' "$expected_version"

open_overflow() {
  tap_view content-desc 'More options'
}

tap_card_view() {
  local position x y
  position=$(ui_dump | python3 .github/scripts/locate-card-action.py "$1" "$2") || return 1
  read -r x y <<< "$position"
  "${adb_cmd[@]}" shell input tap "$x" "$y"
}

assert_node_share_menu() {
  wait_for_view text 'Export QR code' >/dev/null
  wait_for_view text 'Export to Clipboard' >/dev/null
  wait_for_view text 'Export to file' >/dev/null
  ui_dump | python3 -c '
import sys, xml.etree.ElementTree as ET
texts = {n.get("text", "") for n in ET.parse(sys.stdin).iter("node")}
assert {"Export QR code", "Export to Clipboard", "Export to file"} <= texts
assert not {"SN Link", "Standard", "Configuration"} & texts
'
}

wait_for_view resource-id "$pkg:id/title_bar_title" >/dev/null
read -r x y <<< "$(wait_for_view content-desc 'Navigation menu')"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view text 'Smart routing' >/dev/null
wait_for_view text 'Global proxy' >/dev/null
mkdir -p "$RUNNER_TEMP/native-ui-evidence"
"${adb_cmd[@]}" exec-out screencap -p > "$RUNNER_TEMP/native-ui-evidence/navigation.png"
ui_dump > "$RUNNER_TEMP/native-ui-evidence/navigation.xml"
"${adb_cmd[@]}" shell input keyevent 4
wait_for_view text "$marker" >/dev/null
xml=$(ui_dump)
python3 -c '
import sys, xml.etree.ElementTree as ET
removed = {"surge_status_card", "surge_active_ip_summary", "surge_active_profile", "surge_route_mode_chip",
           "profile_ip_probe", "profile_ip_info"}
for node in ET.fromstring(sys.stdin.read()).iter("node"):
    assert node.get("resource-id", "").split("/")[-1] not in removed, "Removed connection header or topology view remains visible"
' <<< "$xml"

wait_for_view text '42ms' >/dev/null
ui_dump | python3 .github/scripts/locate-card-action.py "$marker" profile_status single >/dev/null
printf 'Single-column cards retain the cached latency and traffic without topology controls.\n'

tap_card_view "$marker" share
assert_node_share_menu
"${adb_cmd[@]}" shell input keyevent 4
wait_for_view text "$marker" >/dev/null

wait_for_view text 'Legacy-XHTTP-Smoke' >/dev/null
read -r x y <<< "$(ui_dump | python3 .github/scripts/locate-card-action.py Legacy-XHTTP-Smoke edit)"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view text 'Gateway address' >/dev/null
wait_for_view text 'Gateway port' >/dev/null
wait_for_view text '192.0.2.2' >/dev/null
xml=$(ui_dump)
python3 -c '
import sys, xml.etree.ElementTree as ET
texts = {n.get("text", "") for n in ET.fromstring(sys.stdin.read()).iter("node")}
assert "Custom config" not in texts, "Legacy XHTTP still opens the JSON editor"
' <<< "$xml"
"${adb_cmd[@]}" shell input keyevent 4
wait_for_view text 'Legacy-XHTTP-Smoke' >/dev/null
printf 'Previous-release JSON XHTTP profile opens its native form after upgrade.\n'

for parent in 'TCPing' 'URL Test'; do
  open_overflow
  read -r x y <<< "$(wait_for_view text "$parent")"
  "${adb_cmd[@]}" shell input tap "$x" "$y"
  wait_for_view text 'Test all' >/dev/null
  wait_for_view text 'Retest failed' >/dev/null
  wait_for_view text 'Test untested' >/dev/null
  read -r x y <<< "$(wait_for_view content-desc "$parent")"
  "${adb_cmd[@]}" shell input tap "$x" "$y"
  wait_for_view text 'TCPing' >/dev/null
  "${adb_cmd[@]}" shell input keyevent 4
  wait_for_view text "$marker" >/dev/null
done
open_overflow
wait_for_view text 'DoH and Hosts' >/dev/null
ui_dump | python3 -c '
import sys, xml.etree.ElementTree as ET
texts = {n.get("text", "") for n in ET.fromstring(sys.stdin.read()).iter("node")}
assert not texts.intersection({"Speed and topology", "Test speed", "By Download Speed", "By Upload Speed",
                               "Test group topology", "Hide topology information"})
'
"${adb_cmd[@]}" shell input keyevent 4
wait_for_view text "$marker" >/dev/null
printf 'TCPing and URL Test retain their submenus; retired actions are absent.\n'

read -r x y <<< "$(wait_for_view resource-id "$pkg:id/native_topbar_add")"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view text 'Scan QR code' >/dev/null
wait_for_view text 'Import from Clipboard' >/dev/null
wait_for_view text 'Import from file' >/dev/null
wait_for_view text 'New group' >/dev/null
wait_for_view text 'Manual Settings' >/dev/null
"${adb_cmd[@]}" shell input keyevent 4
wait_for_view text "$marker" >/dev/null
read -r x y <<< "$(wait_for_view resource-id "$pkg:id/native_topbar_search")"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view resource-id "$pkg:id/search_src_text" >/dev/null
"${adb_cmd[@]}" shell input text Legacy-XHTTP-Smoke
wait_for_view text 'Legacy-XHTTP-Smoke' >/dev/null
xml=$(ui_dump)
python3 -c '
import sys, xml.etree.ElementTree as ET
nodes = list(ET.fromstring(sys.stdin.read()).iter("node"))
def normalized(value):
    return "".join(ch for ch in value if ch not in "\u200b\u200c\u200d\ufeff")
assert any(n.get("resource-id", "").endswith("/profile_name") and normalized(n.get("text", "")) == "Legacy-XHTTP-Smoke" for n in nodes), "Search result missing"
assert not any(n.get("resource-id", "").endswith("/profile_name") and normalized(n.get("text", "")) == "NekoPro-Upgrade-Smoke" for n in nodes), "Search did not filter unrelated profile"
' <<< "$xml"
"${adb_cmd[@]}" shell input keyevent 4

mkdir -p "$RUNNER_TEMP/native-ui-evidence"
"${adb_cmd[@]}" exec-out screencap -p > "$RUNNER_TEMP/native-ui-evidence/configuration.png"
ui_dump > "$RUNNER_TEMP/native-ui-evidence/configuration.xml"
printf 'Native import menu and toolbar search opened successfully.\n'
"${adb_cmd[@]}" shell am force-stop "$pkg"
"${adb_cmd[@]}" shell am start -W -n "$activity"
wait_for_view text "$marker" >/dev/null
open_overflow
read -r x y <<< "$(wait_for_view text 'Sort and appearance')"
"${adb_cmd[@]}" shell input tap "$x" "$y"
read -r x y <<< "$(wait_for_view text 'Dual Column')"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view content-desc 'Sort and appearance' >/dev/null
ui_dump | python3 -c '
import sys, xml.etree.ElementTree as ET
rows = [n for n in ET.parse(sys.stdin).iter("node") if n.get("resource-id", "").endswith(":id/action_layout_double")]
assert len(rows) == 1 and rows[0].get("selected") == "true", "Dual Column must stay selected in the open submenu"
'
# Android Back can dismiss the entire popup. Use the submenu's own back row,
# like the TCPing/URL Test checks above, before checking the root menu.
tap_view content-desc 'Sort and appearance'
wait_for_view text 'TCPing' >/dev/null
"${adb_cmd[@]}" shell input keyevent 4
wait_for_view resource-id "$pkg:id/double_column_menu" >/dev/null
ui_dump | python3 .github/scripts/locate-card-action.py "$marker" profile_status dual >/dev/null
ui_dump | python3 .github/scripts/locate-card-action.py 'Legacy-XHTTP-Smoke' profile_type >/dev/null
"${adb_cmd[@]}" exec-out screencap -p > "$RUNNER_TEMP/native-ui-evidence/dual-column.png"
printf 'Dual-column cards retain protocol and cached latency labels without topology controls.\n'
tap_card_view "$marker" double_column_menu
tap_view text 'Share'
assert_node_share_menu
tap_view content-desc 'Share'
wait_for_view text 'Edit' >/dev/null
"${adb_cmd[@]}" shell input keyevent 4
wait_for_view text "$marker" >/dev/null
printf 'Both card layouts present the same three direct node-link export actions.\n'
"${adb_cmd[@]}" logcat -c
open_overflow
position=$(wait_for_view text 'DoH and Hosts')
read -r x y <<< "$position"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view text 'Choose a group' >/dev/null
wait_for_view text 'No groups have a private DNS policy or Hosts mapping that matches a node, or a manual configuration.' >/dev/null
ui_dump | python3 -c '
import sys, xml.etree.ElementTree as ET
nodes = list(ET.parse(sys.stdin).iter("node"))
assert not any(n.get("class") == "android.widget.EditText" for n in nodes), "The group picker must not contain an editor"
'
"${adb_cmd[@]}" exec-out screencap -p > "$RUNNER_TEMP/native-ui-evidence/hosts-empty.png"
"${adb_cmd[@]}" shell input keyevent 4
wait_for_view text "$marker" >/dev/null
python3 .github/scripts/seed-dns-smoke.py
"${adb_cmd[@]}" shell am start -W -n "$activity"
wait_for_view text "$marker" >/dev/null
open_overflow
position=$(wait_for_view text 'DoH and Hosts')
read -r x y <<< "$position"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view text 'DoH and Hosts' >/dev/null
ui_dump | python3 -c '
import sys, xml.etree.ElementTree as ET
fields = [n.get("text", "") for n in ET.parse(sys.stdin).iter("node") if n.get("class") == "android.widget.EditText"]
assert len(fields) == 1, "Expected one DoH editor"
lines = [line.strip() for line in fields[0].splitlines() if line.strip()]
assert lines == ["nameserver-policy:", "fixture.example:", "- https://resolver.fixture.example/dns-query"], "The draft must retain the scoped DoH rule without the public default"
'
position=$(wait_for_view text 'Hosts')
read -r x y <<< "$position"
"${adb_cmd[@]}" shell input tap "$x" "$y"
position=$(wait_for_view content-desc 'Detect' enabled)
ui_dump | python3 -c '
import sys, xml.etree.ElementTree as ET
assert any(n.get("class") == "android.widget.EditText" and "192.0.2.53" in n.get("text", "")
           for n in ET.parse(sys.stdin).iter("node")), "Hosts should already be filled before Detect"
'
read -r x y <<< "$position"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view text 'Hosts candidates' >/dev/null
wait_for_view resource-id android:id/button1 enabled >/dev/null
"${adb_cmd[@]}" exec-out screencap -p > "$RUNNER_TEMP/native-ui-evidence/hosts-candidates.png"
ui_dump > "$RUNNER_TEMP/native-ui-evidence/hosts-candidates.xml"
python3 -c '
import re, sys, xml.etree.ElementTree as ET
nodes = list(ET.parse(sys.stdin).iter("node"))
confirm, = [n for n in nodes if n.get("resource-id") == "android:id/button1"]
actions = {"android:id/button2": "cancel", "dns_candidate_clear": "clear", "dns_candidate_smart": "smart", "android:id/button1": "save"}
visible = [(rid if rid.startswith("android:") else rid.rsplit("/", 1)[-1], n.get("text", "").casefold())
           for n in nodes if (rid := n.get("resource-id", ""))]
assert [(key, value) for key, value in visible if key in actions] == list(actions.items()), "Missing or reordered Hosts actions"
assert confirm.get("enabled") == "true", "Save should be enabled"
assert any("fixture.example" in n.get("text", "") and n.get("checked") == "true"
           for n in nodes), "Imported Hosts mapping was not preselected"
assert not any(n.get("class") == "android.widget.EditText" for n in nodes), "Detect should show a choice dialog"
title = next(n for n in nodes if n.get("text") == "Hosts candidates")
assert len(re.findall(r"\d+", title.get("bounds", ""))) == 4
' < "$RUNNER_TEMP/native-ui-evidence/hosts-candidates.xml"
tap_view resource-id android:id/button2
wait_for_view text 'DoH and Hosts' >/dev/null
"${adb_cmd[@]}" shell dumpsys window windows > "$RUNNER_TEMP/native-ui-evidence/hosts-window.txt"
"${adb_cmd[@]}" exec-out screencap -p > "$RUNNER_TEMP/native-ui-evidence/hosts-management.png"
ui_dump > "$RUNNER_TEMP/native-ui-evidence/hosts-management.xml"
printf 'DoH/Hosts manager opened on Android and preselected the matching local Hosts candidate.\n'
source .github/scripts/check-large-editors.sh
source .github/scripts/check-unified-ui.sh
