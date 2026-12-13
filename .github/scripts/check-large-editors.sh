#!/usr/bin/env bash
# Sourced by the upgrade smoke while the seeded Hosts editor is open.
assert_editor_draft() {
  ui_dump | python3 -c '
import sys, xml.etree.ElementTree as ET
nodes = list(ET.parse(sys.stdin).iter("node"))
field, = [n for n in nodes if n.get("resource-id", "").endswith(":id/large_editor_input")]
assert field.get("focused") == "false", "Editor took focus without a tap"
assert (sys.argv[1] in field.get("text", "")) == (sys.argv[2] == "present"), "Unexpected draft text"
' "$1" "$2"
}
wait_for_editor_default() {
  local first_line
  IFS= read -r first_line < NekoBox/app/src/main/assets/built-in-templates/region.yaml
  for ((attempt=0; attempt<12; attempt++)); do
    if assert_editor_draft "$first_line" present 2>/dev/null; then return; fi
  done
  assert_editor_draft "$first_line" present
}

wait_for_templates_screen() {
  printf 'Waiting for Custom after %s.\n' "$1"
  wait_for_view text 'Custom' >/dev/null
  wait_for_view content-desc 'Global no-reload node switching' enabled >/dev/null
}

assert_editor_draft '192.0.2.53' present
tap_view content-desc 'Clear draft'
assert_editor_draft '192.0.2.53' absent
tap_view text 'DoH'
assert_editor_draft 'https://resolver.fixture.example/dns-query' present
tap_view text 'Hosts'
assert_editor_draft '192.0.2.53' absent
tap_view content-desc 'Close editor'
open_overflow
tap_view text 'DoH and Hosts'
tap_view text 'Hosts'
wait_for_view content-desc 'Detect' enabled >/dev/null
assert_editor_draft '192.0.2.53' present

tap_view content-desc 'Subscription Config File'
wait_for_view resource-id "$pkg:id/btn_extract_dns" enabled >/dev/null
ui_dump | python3 -c '
import sys, xml.etree.ElementTree as ET
field, = [n for n in ET.parse(sys.stdin).iter("node") if n.get("resource-id", "").endswith(":id/editor")]
text = field.get("text", "")
assert all(part in text for part in ("proxies:", "fixture.example", "port: 1080", "dns:", "hosts:")), "Config must contain the entire local group source"
'
tap_view resource-id "$pkg:id/btn_extract_dns"
wait_for_view content-desc 'Detect' enabled >/dev/null
ui_dump | python3 -c '
import sys, xml.etree.ElementTree as ET
nodes = list(ET.parse(sys.stdin).iter("node"))
assert any(n.get("content-desc") == "Detect" for n in nodes), "Manager Detect missing"
assert not any(n.get("content-desc") == "Subscription Config File" for n in nodes), "Config links back to its own editor"
'
tap_view content-desc 'Close editor'
# The dialog and activity use separate windows. Wait for the toolbar to receive taps.
wait_for_view resource-id "$pkg:id/btn_extract_dns" enabled >/dev/null
tap_view content-desc 'Navigate up'
# Returning from Subscription Config reveals the original Hosts editor.
wait_for_view content-desc 'Subscription Config File' >/dev/null
assert_editor_draft '192.0.2.53' present
tap_view content-desc 'Close editor'
wait_for_view text "$marker" >/dev/null
printf 'Returned from Config through the original Hosts editor to the imported profile.\n'

tap_view content-desc 'Navigation menu'
tap_view text 'Custom'
wait_for_templates_screen 'selecting the navigation menu item'
tap_view content-desc 'Navigation menu'
wait_for_view text 'Smart routing' >/dev/null
"${adb_cmd[@]}" shell input keyevent 4
wait_for_view text 'Region Mapping' enabled >/dev/null
ui_dump | python3 -c '
import sys, xml.etree.ElementTree as ET
labels = {node.get("text") for node in ET.parse(sys.stdin).iter("node")}
assert not labels.intersection({"Configuration Template", "Conversion Script"}), "Removed template editors are still visible"
'
tap_view text 'Region Mapping'
wait_for_view content-desc 'Template actions' enabled >/dev/null
tap_view content-desc 'Clear draft'
tap_view resource-id "$pkg:id/large_editor_input"
"${adb_cmd[@]}" shell input text 'TemplateSmokeFixture:%s[fixture]'
wait_for_view text 'TemplateSmokeFixture: [fixture]' >/dev/null
tap_view content-desc 'Save'
wait_for_templates_screen 'saving the edited region mapping'

tap_view text 'Region Mapping'
wait_for_view text 'TemplateSmokeFixture: [fixture]' >/dev/null
tap_view content-desc 'Template actions'
wait_for_view content-desc 'Upload' enabled >/dev/null
tap_view content-desc 'Reset'
wait_for_view content-desc 'Template actions' enabled >/dev/null
wait_for_editor_default
tap_view content-desc 'Close editor'
tap_view text 'Region Mapping'
wait_for_view text 'TemplateSmokeFixture: [fixture]' >/dev/null
tap_view content-desc 'Template actions'
tap_view content-desc 'Reset'
wait_for_editor_default
tap_view content-desc 'Save'
wait_for_templates_screen 'saving the restored default'
tap_view text 'Region Mapping'
wait_for_editor_default
tap_view content-desc 'Close editor'
tap_view content-desc 'Navigation menu'
tap_view text 'Configuration'
wait_for_view text "$marker" >/dev/null
open_overflow
tap_view text 'DoH and Hosts'
wait_for_view resource-id "$pkg:id/large_editor_input" enabled >/dev/null
printf 'DoH/Hosts drafts survive tab changes and discard on close. Template reset persists only on Save.\n'
