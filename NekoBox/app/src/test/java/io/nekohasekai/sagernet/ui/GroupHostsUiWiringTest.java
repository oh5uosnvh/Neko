package io.nekohasekai.sagernet.ui;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.stream.Stream;
import org.junit.Test;
import static org.junit.Assert.*;

/** Wiring only: behavioral target-policy tests and full ConfigBuilder tests live separately. */
public class GroupHostsUiWiringTest {
    private Path app() {
        for (Path path = Paths.get(System.getProperty("user.dir")); path != null; path = path.getParent()) {
            for (String suffix : new String[]{"", "app", "NekoBox/app"}) {
                Path candidate = path.resolve(suffix);
                if (Files.exists(candidate.resolve("src/main/java/io/nekohasekai/sagernet/ui/PrivateDnsDialogHelper.kt"))) return candidate;
            }
        }
        throw new AssertionError("app source missing");
    }
    private String source(String relative) throws Exception {
        return new String(Files.readAllBytes(app().resolve(relative)), StandardCharsets.UTF_8);
    }
    @Test public void subscriptionSettingsPrecedeDnsAndUpdateSettings() throws Exception {
        org.w3c.dom.NodeList categories = javax.xml.parsers.DocumentBuilderFactory.newInstance()
            .newDocumentBuilder().parse(app().resolve("src/main/res/xml/group_preferences.xml").toFile())
            .getElementsByTagName("PreferenceCategory");
        java.util.List<String> titles = new java.util.ArrayList<>();
        for (int i = 0; i < categories.getLength(); i++) {
            titles.add(((org.w3c.dom.Element) categories.item(i)).getAttribute("app:title"));
        }
        assertEquals(java.util.Arrays.asList("@string/subscription_settings", "@string/group_filter", "@string/group_custom_dns",
            "@string/update_settings", "@string/cag_misc"), titles);
    }

    @Test public void unifiedManagerKeepsBothTabsAndActionsWired() throws Exception {
        String helper = source("src/main/java/io/nekohasekai/sagernet/ui/PrivateDnsDialogHelper.kt");
        assertTrue(helper.contains("fun showForCurrentGroup(fragment: Fragment, hosts: Boolean = false"));
        assertTrue(helper.contains("loadTarget(group, includeHosts = hosts, requireEligible = true)"));
        assertTrue(helper.contains("GroupDnsTargetPolicy.canPick(group, source) { addresses }"));
        assertTrue(helper.contains("GroupHosts.nodeRelevantHosts(inherited, addresses)"));
        assertTrue(helper.contains("draft.doh.autofill(target.detectedDoh)"));
        assertTrue(helper.contains("LocalDnsRowSelection(profile, draft.doh.text, draft.doh.shouldDefaultPolicies)"));
        assertTrue(helper.contains("local.editorText()"));
        assertTrue(helper.contains("source?.dnsCandidates(addresses)"));
        assertTrue(helper.contains("detect.visibility = if (target.hasClashSource) View.VISIBLE else View.GONE"));
        assertTrue(helper.contains("dialog.showNotice(R.string.group_dns_manager_empty_candidates)"));
        assertTrue(helper.contains("preserveSourceOrder = true"));
        assertFalse(helper.contains("canFetch"));
        assertFalse(helper.contains("RawUpdater"));
        assertTrue(helper.indexOf("picker.show()") < helper.indexOf("val discovery = owner.lifecycleScope.launch"));
        assertTrue(helper.contains("candidates.chunked(2)"));
        assertTrue(helper.contains("val picker = BottomChoiceSheet("));
        assertTrue(helper.contains("candidateSheet(activity, R.string.group_dns_candidates_title"));
        assertTrue(helper.contains("candidateSheet(activity, R.string.group_dns_manager_hosts_candidates"));
        assertTrue(helper.contains("selection.canConfirm(allowEmpty = manager)"));
        assertTrue(helper.contains("GroupDnsManagement.inheritedHosts(group, source?.sidebands ?: GroupYamlSidebands.Empty)"));
        assertTrue(helper.contains("var mapped = group.rewriteHosts"));
        assertTrue(helper.contains("val controlMotion = ContentSwap(tabControl)"));
        assertTrue(helper.contains("if (changedTab) controlMotion.change(outgoing, incoming, animate = activity.pageMotionEnabled()"));
        String swap = helper.substring(helper.indexOf("swap.setOnClickListener"), helper.indexOf("save.setOnClickListener"));
        assertTrue(swap.contains("GroupDnsManagement.swapHosts(group.id)"));
        assertFalse(swap.contains("showTab("));
        assertFalse(swap.contains("markSaved("));
        assertFalse(swap.contains("onSaved"));
        assertTrue(helper.contains("GroupDnsManagement.save(group.id, overrideDoh, enabled, overrideHosts, baseline)"));
        assertFalse(helper.contains("reloadService()"));
        assertTrue(helper.contains("hostsLoad?.cancel()"));
        assertTrue(helper.contains("val source = if (fromEditor) editorSource else LocalGroupDnsSource.fromSnapshot"));
        assertTrue(helper.contains("val initialHosts = if (includeHosts) readHosts() else null"));
        assertTrue(source("src/main/java/io/nekohasekai/sagernet/group/SubscriptionConfigStore.kt")
            .contains("configurationText: String get() = editorYaml ?: content"));
        String updater = source("src/main/java/io/nekohasekai/sagernet/group/RawUpdater.kt");
        assertFalse(updater.contains("fun inspectSubscriptionDns("));
        assertFalse(updater.contains("fun fetchSubscriptionConfigText("));
        assertTrue(updater.contains("GroupDnsManagement.rememberEditorDns(currentGroup, localDnsOverride)"));
        assertTrue(helper.contains("val dialog = LargeEditorSheet("));
        assertTrue(helper.contains("dialog.setDetails(root)"));
        assertTrue(helper.contains("dialog.setDismissEnabled(!busy)"));
        assertTrue(helper.contains("detect.setOnClickListener { detectCandidates() }"));
        assertTrue(helper.contains("centerTitle = true"));
        assertTrue(helper.contains("tabs.measure(free, MeasureSpec.makeMeasureSpec(actionHeight, MeasureSpec.EXACTLY))"));
        assertTrue(helper.contains("R.string.group_dns_manager_detect)).apply"));
        assertTrue(helper.contains("R.string.subscription_config_card_btn)).apply"));
        assertTrue(helper.contains("val save = dialog.save"));
        assertTrue(helper.contains("draft.hasChanges"));
        assertTrue(source("src/main/res/values/group_dns_manager.xml").contains(">DoH and Hosts</string>"));
        assertTrue(source("src/main/res/values-zh-rCN/group_dns_manager.xml").contains(">DoH 与 Hosts</string>"));
    }

    @Test public void editorAndCandidateRowsAreMultilineAndNotEllipsized() throws Exception {
        String helper = source("src/main/java/io/nekohasekai/sagernet/ui/PrivateDnsDialogHelper.kt");
        String shell = source("src/main/java/io/nekohasekai/sagernet/ui/LargeEditorSheet.kt");
        assertTrue(shell.contains("InputType.TYPE_TEXT_FLAG_MULTI_LINE"));
        assertTrue(shell.contains("setSingleLine(false)"));
        assertTrue(shell.contains("setHorizontallyScrolling(false)"));
        assertTrue(helper.contains("maxLines = Int.MAX_VALUE"));
        assertTrue(helper.contains("ellipsize = null"));
        assertTrue(helper.contains("val box = CheckBox(context).apply {\n                    background = null\n                    wrapCandidate()"));
        assertTrue(helper.contains("container.addView(CheckBox(activity).apply {\n                background = null\n                wrapCandidate()"));
    }
    @Test public void templatesUseSharedShellAndSeparateImportFromSave() throws Exception {
        String screen = source("src/main/java/io/nekohasekai/sagernet/ui/BuiltInTemplatesFragment.kt");
        String shell = source("src/main/java/io/nekohasekai/sagernet/ui/LargeEditorSheet.kt");
        assertTrue(screen.contains("inflater.inflate(R.layout.layout_appbar, this, false)"));
        assertTrue(screen.contains("toolbar.setTitle(R.string.built_in_templates_title)"));
        assertTrue(screen.contains("showNavigationPopup(anchor)"));
        assertTrue(screen.contains("val templateOrder = listOf(Kind.REGION, Kind.FLAG, Kind.ORDER, Kind.FILTER)"));
        assertFalse(screen.contains("Kind.CONFIG"));
        assertFalse(screen.contains("Kind.SCRIPT"));
        assertTrue(screen.contains("ActivityResultContracts.OpenDocument()"));
        assertTrue(screen.contains("BuiltInTemplates.read(app, kind)"));
        assertTrue(screen.contains("BuiltInTemplates.save(app, kind, text)"));
        assertTrue(screen.contains("refreshTemplateOrdering()"));
        assertTrue(screen.contains("return LargeEditorSheet("));
        assertTrue(screen.contains("android.R.attr.textAppearanceListItem"));
        assertTrue(screen.contains("FlMenu.showCompact(gear, actions)"));
        assertTrue(screen.contains("R.string.built_in_templates_reset -> resetDraft()"));
        assertTrue(screen.contains("R.string.built_in_templates_upload -> chooseDocument()"));
        assertFalse(screen.contains("input.hint"));
        assertTrue(shell.contains("R.style.TextAppearance_NekoPro_ToolbarTitle"));
        assertTrue(shell.contains("R.color.vpn_bar_panel"));
        assertTrue(shell.contains("R.color.large_editor_action_text"));
    }
    @Test public void editorUsesUnifiedManagerAndNodeSelectionUsesOnlyOutline() throws Exception {
        String editorLayout = source("src/main/res/layout/layout_subscription_config.xml");
        String editor = source("src/main/java/io/nekohasekai/sagernet/ui/SubscriptionConfigActivity.kt");
        assertTrue(editorLayout.contains("@+id/subscription_config_date"));
        assertTrue(editorLayout.contains("@+id/btn_extract_dns"));
        assertFalse(editorLayout.contains("btn_jump_dns"));
        assertFalse(editorLayout.contains("btn_preview_dns_snippet"));
        assertTrue(editor.contains("PrivateDnsDialogHelper.showManagerForEditor(this@SubscriptionConfigActivity, groupId, source"));
        assertTrue(editor.contains("LocalGroupDnsSource.forEditor(format, document.yamlContext)"));
        assertTrue(editor.contains("binding.btnExtractDns.isVisible = available"));
        assertTrue(editor.contains("localDnsOverride = dnsChange"));
        assertTrue(editor.contains("GroupDnsManagement.RecoveredBaseline(snapshotAtMs, it)"));
        assertTrue(editor.contains("revision?.let { recoveredSubscriptionRevision = it }"));
        assertTrue(editor.contains("expectedRecoveredRevision = recoveredSubscriptionRevision"));
        assertFalse(editor.contains("fetchSubscriptionConfigText"));
        assertFalse(editor.contains("readImportedHosts"));
        assertFalse(source("src/main/res/menu/subscription_config_menu.xml").contains("action_fetch_remote_config"));
        assertTrue(editor.contains("MenuItemCompat.setIconTintList"));
        assertFalse(editor.contains("supportActionBar?.subtitle"));
        assertFalse(source("src/main/res/layout/layout_profile.xml").contains("selected_indicator"));
        assertTrue(source("src/main/res/layout/layout_profile.xml").contains("app:strokeWidth=\"0dp\""));
        String configuration = source("src/main/java/io/nekohasekai/sagernet/ui/ConfigurationFragment.kt");
        assertTrue(configuration.contains("card.strokeWidth = if (selected) selectedStrokeWidth else 0"));
        assertTrue(configuration.contains("PrivateDnsDialogHelper.showForCurrentGroup(this, groupId = targetGroupId)"));
        assertFalse(configuration.contains("profileName.setTextColor(if (selected)"));
    }
    @Test public void applicationSourceDoesNotReintroduceCaptureRestrictions() throws Exception {
        try (Stream<Path> files = Files.walk(app().resolve("src/main"))) {
            files.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".kt") || p.toString().endsWith(".java"))
                .forEach(p -> {
                    try {
                        String text = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
                        assertFalse(p.toString(), text.contains("FLAG_SECURE"));
                        assertFalse(p.toString(), text.contains("setRecentsScreenshotEnabled(false)"));
                        assertFalse(p.toString(), text.contains("SecureFlagPolicy.SecureOn"));
                    } catch (java.io.IOException e) { throw new AssertionError(e); }
                });
        }
    }
}
