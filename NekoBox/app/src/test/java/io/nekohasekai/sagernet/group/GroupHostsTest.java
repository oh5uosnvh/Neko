package io.nekohasekai.sagernet.group;

import java.util.Arrays;
import java.util.Map;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class GroupHostsTest {
    @Test public void editorPreviewUsesOnlyDomainsInTheDraftAndKeepsAliasTargets() {
        String draft = "proxies: [{server: new.example}, {server: 192.0.2.8}]\n" +
                "hosts: {new.example: alias.example, alias.example: 192.0.2.2, old.example: 192.0.2.3}\n";
        assertEquals(2, GroupHosts.fromDraft(draft).size());
        assertTrue(GroupHosts.fromDraft(draft).containsKey("new.example"));
        assertTrue(GroupHosts.fromDraft(draft).containsKey("alias.example"));
        assertTrue(GroupHosts.fromDraft(draft + "dns: {use-hosts: false}\n").isEmpty());
    }
    @Test public void supportsPre26YamlAliasesWildcardsAndMultiAddress() {
        Map<String,List<String>> h = GroupHosts.parseHosts("*.example: 192.0.2.1\n+.example: [192.0.2.2, '2001:db8::1']\nNode.Example.: alias.test\nalias.test: 192.0.2.3\n");
        assertEquals("node.example", GroupHosts.bestMatch(h, "NODE.example."));
        assertEquals("*.example", GroupHosts.bestMatch(h, "other.example"));
        assertEquals("+.example", GroupHosts.bestMatch(h, "two.level.example"));
        assertEquals(Arrays.asList("192.0.2.2", "2001:db8::1"), h.get("+.example"));
        assertEquals(h, GroupHosts.parseHosts(GroupHosts.dump(h)));
    }
    @Test public void rejectsMalformedUnsafeAndCyclicInput() {
        for (String text : Arrays.asList("a.test: [192.0.2.1, b.test]", "a.test: []", "a.test: b.test\nb.test: a.test", "a.test: 192.0.2.1\nA.TEST.: 192.0.2.2", "a.test: !!java.lang.ProcessBuilder {}", "a.test: http://bad.test", "a.test: [1, 2]", "a.test: [300.1.1.1, 192.0.2.1]")) {
            assertThrows(text, IllegalArgumentException.class, () -> GroupHosts.parseHosts(text));
        }
    }
    @Test public void acceptsEmptyDeletionAndHonorsSubscriptionUseHostsFalse() {
        assertTrue(GroupHosts.parseHosts("").isEmpty());
        assertTrue(GroupHosts.parseHosts("{}").isEmpty());
        assertTrue(GroupHosts.fromSubscription("hosts:\n  a.test: 192.0.2.1\ndns:\n  use-hosts: false").isEmpty());
        assertEquals(Arrays.asList("192.0.2.1"), GroupHosts.fromSubscription("hosts:\n  a.test: 192.0.2.1").get("a.test"));
    }
    @Test public void oneLevelWildcardDoesNotMatchApexOrDeepNames() {
        assertTrue(GroupHosts.matches("*.example", "one.example"));
        assertFalse(GroupHosts.matches("*.example", "example"));
        assertFalse(GroupHosts.matches("*.example", "two.one.example"));
        assertFalse(GroupHosts.matches(".example", "example"));
        assertTrue(GroupHosts.matches("+.example", "example"));
    }
    @Test public void importedYamlKeepsMatchedHostsAndAliasDependenciesOnly() {
        String yaml = "dns:\n  use-hosts: true\nhosts:\n"
            + "  first.example: target.example\n  target.example: 192.0.2.10\n"
            + "  other.example: 192.0.2.11\nproxies:\n  - server: first.example\n";
        Map<String, List<String>> imported = GroupHosts.fromImportedFile(yaml, Arrays.asList("FIRST.example", "bad value"));
        assertEquals(Arrays.asList("target.example"), imported.get("first.example"));
        assertEquals(Arrays.asList("192.0.2.10"), imported.get("target.example"));
        assertEquals(2, imported.size());
        assertTrue(GroupHosts.fromImportedFile("dns:\n  use-hosts: true\nproxies: []", Arrays.asList("first.example")).isEmpty());
    }
    @Test public void unicodeAndFreeAliasesUseExactHostsKeysWithoutRelaxingDnsPolicies() {
        String idn = java.net.IDN.toASCII("测试yyds.com");
        Map<String, List<String>> hosts = GroupHosts.parseHosts("测试yyds.com:target.example\n测试yyds:192.0.2.8\n测试 节点:192.0.2.9\n*.com:192.0.2.4");
        assertEquals(idn, GroupHosts.bestHostMatch(hosts, " 测试YYDS.COM。 "));
        assertEquals(idn, GroupHosts.bestHostMatch(hosts, idn));
        assertEquals(GroupHosts.domain("测试yyds"), GroupHosts.bestHostMatch(hosts, "测试yyds"));
        assertEquals("测试 节点", GroupHosts.bestHostMatch(hosts, " 测试 节点 "));
        assertNull(GroupHosts.bestHostMatch(hosts, "另一个测试 节点"));
        assertNull(GroupHosts.bestHostMatch(hosts, "测试 节点.com"));
        assertFalse(GroupHosts.isDnsPattern("测试 节点"));
        assertThrows(IllegalArgumentException.class, () -> GroupHosts.pattern("测试 节点"));
        assertThrows(IllegalArgumentException.class, () -> GroupHosts.parseHosts("alias.example:测试 节点"));
        assertThrows(IllegalArgumentException.class, () -> GroupHosts.parseHosts("测试yyds.com:192.0.2.8\n" + idn + ":192.0.2.9"));
        assertEquals(List.of("192.0.2.9"), GroupHosts.nodeRelevantHosts(hosts, List.of("测试 节点")).get("测试 节点"));
        assertEquals(hosts, GroupHosts.parseHosts(GroupHosts.dump(hosts)));
    }
    @Test public void limitsAliasDepthAndEntrySize() {
        StringBuilder cyclic = new StringBuilder();
        for (int i=0;i<18;i++) cyclic.append("n").append(i).append(".test: n").append(i+1).append(".test\n");
        assertThrows(IllegalArgumentException.class, () -> GroupHosts.parseHosts(cyclic.toString()));
        assertFalse(GroupHosts.isIp("300.1.1.1"));
        assertFalse(GroupHosts.isIp("example.com"));
        assertTrue(GroupHosts.isIp("2001:db8::1"));
    }

    @Test public void freeAliasRejectsEmbeddedControlCharactersAndDelimiters() {
        assertEquals("测试 🐯", GroupHosts.hostsPattern(" 测试 🐯 "));
        for (char control : new char[] { 0, 9, 10, 31, 127, 128, 159 }) {
            assertThrows(IllegalArgumentException.class, () -> GroupHosts.hostsPattern("A" + control + "B"));
        }
        for (char delimiter : ":/\\*?#".toCharArray()) {
            assertThrows(IllegalArgumentException.class, () -> GroupHosts.hostsPattern("A " + delimiter + "B"));
        }
    }
}
