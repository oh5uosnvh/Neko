#!/usr/bin/env bash
# Sourced by check-android-upgrade.sh; only disposable emulator helpers are used.
capture_unified() {
  "${adb_cmd[@]}" exec-out screencap -p > "$RUNNER_TEMP/native-ui-evidence/$1.png"
  ui_dump > "$RUNNER_TEMP/native-ui-evidence/$1.xml"
}
tap_text() {
  tap_view text "$1"
}
nav_to() {
  tap_view content-desc 'Navigation menu'
  tap_text "$1"
}
# Close the hosts editor before exercising new top-level pages.
tap_view content-desc 'Close editor'
nav_to 'Route'
wait_for_view resource-id "$pkg:id/action_new_route" >/dev/null
open_overflow
wait_for_view text 'Reset' >/dev/null
wait_for_view text 'Manage Route Assets' >/dev/null
xml=$(ui_dump)
[[ "$xml" != *'Update built-in rules'* ]]
capture_unified route-actions
"${adb_cmd[@]}" shell input keyevent 4
wait_for_view resource-id "$pkg:id/action_new_route" >/dev/null
capture_unified route-cards
tap_view resource-id "$pkg:id/action_new_route"
wait_for_view text 'Route Name' >/dev/null
wait_for_view text 'Custom Config' >/dev/null
wait_for_view text 'Applications' >/dev/null
xml=$(ui_dump)
[[ "$xml" != *'Rule URL'* ]]
capture_unified route-editor
"${adb_cmd[@]}" shell input keyevent 4
wait_for_view resource-id "$pkg:id/action_new_route" >/dev/null
nav_to 'Settings'
wait_for_view text 'Auto Connect' >/dev/null
xml=$(ui_dump)
[[ "$xml" != *'Card drag speed'* && "$xml" != *'Page transition duration'* ]]
capture_unified settings-alignment
nav_to 'Custom area'
wait_for_view text 'Page transition duration' enabled >/dev/null
wait_for_view content-desc 'Swipe to switch groups' enabled >/dev/null
tap_text 'Card drag speed'
wait_for_view text '5.0' >/dev/null
capture_unified drag-speed-editor
xml=$(ui_dump)
python3 -c '
import sys, xml.etree.ElementTree as E
texts={n.get("text", "").lower() for n in E.fromstring(sys.stdin.read()).iter("node")}
for label in ("cancel", "clear", "copy", "save"):
    assert label in texts, "Missing editor action: " + label
' <<< "$xml"
tap_view resource-id android:id/button2
wait_for_view content-desc 'Navigation menu' enabled >/dev/null
wait_for_view text 'Card drag speed' >/dev/null
capture_unified custom-area-alignment
nav_to 'Tools'
tap_view content-desc 'Backup'
wait_for_view resource-id "$pkg:id/action_export" >/dev/null
# WebDAV controls are below local backup controls on short emulator screens.
for ((attempt=0; attempt<7; attempt++)); do
  xml=$(ui_dump)
  if [[ "$xml" == *'WebDAV settings'* ]]; then break; fi
  "${adb_cmd[@]}" shell input swipe 160 550 160 180 300
done
tap_text 'WebDAV settings'
wait_for_view text 'Server URL' >/dev/null
capture_unified webdav-settings
tap_text 'Server URL'
wait_for_view resource-id android:id/edit >/dev/null
wait_for_view text 'Clear' >/dev/null
wait_for_view text 'Copy' >/dev/null
wait_for_view text 'Save' >/dev/null
capture_unified webdav-server-editor
printf 'Unified route actions, drag editor and WebDAV settings opened on Android.\n'
