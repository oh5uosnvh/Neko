package io.nekohasekai.sagernet.group;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.representer.Representer;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.CollectionStartEvent;
import org.yaml.snakeyaml.events.CollectionEndEvent;
import org.yaml.snakeyaml.events.AliasEvent;

import java.io.StringReader;
import java.net.IDN;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Safe pre26 domain-mapping grammar, independent from the global DNS hosts editor. */
public final class GroupHosts {
    private GroupHosts() {}
    private static final int MAX_ENTRIES = 4096;
    private static final int MAX_ALIAS_DEPTH = 16;
    public static Map<?, ?> loadDocument(String text) {
        if (text == null || text.trim().isEmpty()) return Collections.emptyMap();
        if (text.length() > 16 * 1024 * 1024) throw invalid("YAML exceeds 16 MiB");
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setAllowRecursiveKeys(false);
        options.setMaxAliasesForCollections(32);
        options.setNestingDepthLimit(64);
        options.setCodePointLimit(16 * 1024 * 1024);
        Object root;
        try {
            DumperOptions dumper = new DumperOptions();
            // Share the same limits with both constructor and composer.
            Yaml yaml = new Yaml(new SafeConstructor(options), new Representer(dumper), dumper, options);
            validateYamlEvents(yaml, text);
            root = yaml.load(text);
        } catch (RuntimeException e) { throw invalid("Invalid or unsafe YAML"); }
        if (root == null) return Collections.emptyMap();
        if (!(root instanceof Map)) throw invalid("Expected a YAML mapping");
        return (Map<?, ?>) root;
    }

    private static void validateYamlEvents(Yaml yaml, String text) {
        // Event parsing is iterative: reject deep input/cyclic aliases before object construction.
        List<String> activeAnchors = new ArrayList<>();
        int aliases = 0;
        int events = 0;
        for (Event event : yaml.parse(new StringReader(text))) {
            if (++events > 1000000) throw invalid("YAML structure too large");
            if (event instanceof CollectionStartEvent) {
                activeAnchors.add(((CollectionStartEvent) event).getAnchor());
                if (activeAnchors.size() > 64) throw invalid("YAML nesting exceeds 64 levels");
            } else if (event instanceof CollectionEndEvent) {
                activeAnchors.remove(activeAnchors.size() - 1);
            } else if (event instanceof AliasEvent) {
                if (++aliases > 32 || activeAnchors.contains(((AliasEvent) event).getAnchor())) {
                    throw invalid("Cyclic or excessive YAML aliases");
                }
            }
        }
    }

    public static Map<String, List<String>> parseHosts(String text) {
        Map<?, ?> root = loadEditorDocument(text);
        Map<String, List<String>> result = new LinkedHashMap<>();
        readHosts(root.containsKey("hosts") ? root.get("hosts") : root, result);
        validateAliases(result);
        return result;
    }

    /** Relax only flat editor snippets; full subscription YAML keeps its strict parser. */
    private static Map<?, ?> loadEditorDocument(String text) {
        if (text == null || text.trim().isEmpty()) return Collections.emptyMap();
        if (text.length() > 16 * 1024 * 1024) throw invalid("YAML exceeds 16 MiB");
        Map<String, Object> flat = new LinkedHashMap<>();
        boolean eligible = true;
        for (String line : text.split("\\r?\\n")) {
            String row = line.trim();
            if (row.isEmpty() || row.startsWith("#")) continue;
            int split = editorColon(row);
            if (split < 1 || row.substring(split + 1).trim().isEmpty()) { eligible = false; break; }
            String rawKey = row.substring(0, split).trim();
            String key;
            try {
                if (rawKey.startsWith("\"") || rawKey.startsWith("'")) {
                    Object parsed = loadDocument("key: " + rawKey + "\n").get("key");
                    key = hostsPattern(parsed);
                } else key = hostsPattern(rawKey);
            } catch (IllegalArgumentException e) { eligible = false; break; }
            String valueText = row.substring(split + 1).trim();
            Object value;
            try {
                value = loadDocument("value: " + valueText + "\n").get("value");
            } catch (IllegalArgumentException e) {
                eligible = false;
                break;
            }
            if (flat.containsKey(key)) throw invalid("Duplicate normalized editor key");
            flat.put(key, value);
            if (flat.size() > MAX_ENTRIES) throw invalid("Editor exceeds 4096 entries");
        }
        if (eligible && !flat.isEmpty()) return flat;
        return loadDocument(text);
    }

    private static int editorColon(String text) {
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\' && quote == '\"') { i++; continue; }
                if (c == quote) {
                    if (quote == '\'' && i + 1 < text.length() && text.charAt(i + 1) == '\'') { i++; continue; }
                    quote = 0;
                }
            } else if (c == '\'' || c == '\"') quote = c;
            else if (c == ':') return i;
        }
        return -1;
    }

    private static void readHosts(Object value, Map<String, List<String>> target) {
        if (value == null) return;
        for (Map.Entry<?, ?> entry : asMap(value, "hosts").entrySet()) {
            String key = hostsPattern(entry.getKey());
            Object v = entry.getValue();
            List<?> input = v instanceof List ? (List<?>) v : Collections.singletonList(v);
            if (input.isEmpty() || input.size() > 64) throw invalid("hosts needs 1..64 IPs or one domain alias");
            List<String> output = new ArrayList<>();
            for (Object item : input) {
                if (!(item instanceof String)) throw invalid("hosts values must be IP addresses or a domain alias");
                String s = ((String) item).trim();
                if (isIp(s)) output.add(unbracket(s));
                else if (input.size() == 1 && !s.matches("[0-9.]+") && !s.contains(":")) output.add(domain(s));
                else throw invalid("hosts cannot mix IP addresses with domain aliases");
            }
            if (target.put(key, new ArrayList<>(new LinkedHashSet<>(output))) != null) throw invalid("Duplicate normalized hosts entry");
        }
    }
    private static Map<?, ?> asMap(Object value, String field) {
        if (!(value instanceof Map)) throw invalid(field + " must be a mapping");
        Map<?, ?> map = (Map<?, ?>) value;
        if (map.size() > MAX_ENTRIES) throw invalid(field + " exceeds 4096 entries");
        return map;
    }
    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }
    public static String dump(Object value) {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        return new Yaml(options).dump(value);
    }
    public static String dumpFlow(Object value) {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.FLOW);
        options.setSplitLines(false);
        return new Yaml(options).dump(value).trim();
    }

    public static String domain(String raw) {
        if (raw == null) throw invalid("Missing domain");
        String s = raw.trim();
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        try { s = IDN.toASCII(s).toLowerCase(Locale.ROOT); }
        catch (IllegalArgumentException e) { throw invalid("Invalid domain"); }
        // IDNA also recognizes Unicode separators, including the root dot.
        if (s.endsWith(".") && !raw.trim().endsWith(".")) s = s.substring(0, s.length() - 1);
        if (s.isEmpty() || s.length() > 253) throw invalid("Invalid domain");
        for (String label : s.split("\\.", -1)) {
            if (label.isEmpty() || label.length() > 63 || !label.matches("[a-z0-9_](?:[a-z0-9_-]*[a-z0-9_])?")) throw invalid("Invalid domain");
        }
        return s;
    }
    public static String pattern(Object raw) {
        if (!(raw instanceof String)) throw invalid("Domain pattern must be a string");
        String s = ((String) raw).trim();
        String prefix = s.startsWith("+.") || s.startsWith("*.") ? s.substring(0, 2) : s.startsWith(".") ? "." : "";
        String name = domain(s.substring(prefix.length()));
        return prefix + name;
    }
    /** Hosts-only grammar: a non-DNS alias is a literal key, never a DNS/wildcard pattern. */
    public static String hostsPattern(Object raw) {
        if (!(raw instanceof String)) throw invalid("Hosts source must be a string");
        String value = ((String) raw).trim();
        // ISO controls are all in the BMP; no Java streams or API 24 dependency.
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) throw invalid("Invalid Hosts source alias");
        }
        if (isWildcard(value)) return pattern(value);
        try {
            return domain(value);
        } catch (IllegalArgumentException e) {
            // Keep free labels exact. Do not admit URLs, addresses with ports, wildcard
            // syntax, or control characters into the text alias namespace.
            if (value.isEmpty() || value.length() > 253) throw invalid("Invalid Hosts source alias");
            for (int i = 0; i < value.length(); i++) {
                if (":/\\*?#".indexOf(value.charAt(i)) >= 0) throw invalid("Invalid Hosts source alias");
            }
            return value;
        }
    }
    private static boolean isWildcard(String key) {
        return key.startsWith("+.") || key.startsWith("*.") || key.startsWith(".");
    }
    /** Only DNS-compatible keys may be serialized into the neko-policy transport. */
    public static boolean isDnsPattern(String key) {
        try { return key.equals(pattern(key)); }
        catch (IllegalArgumentException e) { return false; }
    }
    public static boolean matches(String pattern, String host) {
        return matchesDomain(pattern, domain(host));
    }
    private static boolean matchesDomain(String pattern, String name) {
        if (pattern.startsWith("+.")) {
            String suffix = pattern.substring(2);
            return name.equals(suffix) || name.endsWith("." + suffix);
        }
        if (pattern.startsWith("*.")) {
            String suffix = pattern.substring(1);
            if (!name.endsWith(suffix)) return false;
            String first = name.substring(0, name.length() - suffix.length());
            return !first.isEmpty() && !first.contains(".");
        }
        if (pattern.startsWith(".")) return name.endsWith(pattern) && name.length() > pattern.length();
        return name.equals(pattern);
    }
    public static int specificity(String key) {
        if (!key.startsWith(".") && !key.startsWith("+.") && !key.startsWith("*.")) return 10000 + key.length();
        return key.replaceFirst("^[+*]?\\.", "").length() * 4 + (key.startsWith("*.") ? 2 : key.startsWith(".") ? 1 : 0);
    }
    public static String bestMatch(Map<String, ?> map, String host) {
        if (map.isEmpty()) return null;
        String name = domain(host);
        if (map.containsKey(name)) return name;
        String best = null;
        for (String key : map.keySet()) {
            if (isWildcard(key) && matchesDomain(key, name) && (best == null || specificity(key) > specificity(best))) best = key;
        }
        return best;
    }
    public static String bestHostMatch(Map<String, ?> hosts, String host) {
        if (hosts.isEmpty() || host == null) return null;
        try { return bestMatch(hosts, host); }
        catch (IllegalArgumentException e) {
            String exact = host.trim();
            return hosts.containsKey(exact) && !isWildcard(exact) ? exact : null;
        }
    }
    /** Keep only hosts entries that can apply to one of the given node server domains. */
    public static Map<String, List<String>> nodeRelevantHosts(Map<String, List<String>> hosts, Collection<String> nodeDomains) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        if (nodeDomains == null || hosts == null || hosts.isEmpty()) return result;
        for (String raw : new LinkedHashSet<>(nodeDomains)) {
            if (raw == null) continue;
            String node = raw.trim();
            if (node.isEmpty() || isIp(node)) continue;
            for (int depth = 0; depth < MAX_ALIAS_DEPTH; depth++) {
                String key = bestHostMatch(hosts, node);
                if (key == null || result.containsKey(key)) break;
                List<String> values = hosts.get(key);
                result.put(key, values);
                if (values.size() != 1 || isIp(values.get(0))) break;
                node = values.get(0);
            }
        }
        return result;
    }
    private static void validateAliases(Map<String, List<String>> hosts) {
        for (String start : hosts.keySet()) {
            Set<String> seen = new LinkedHashSet<>();
            String key = start;
            while (key != null) {
                if (!seen.add(key)) throw invalid("Cyclic hosts aliases");
                if (seen.size() > MAX_ALIAS_DEPTH) throw invalid("hosts alias chain exceeds 16 levels");
                List<String> value = hosts.get(key);
                if (value.size() != 1 || isIp(value.get(0))) break;
                key = bestHostMatch(hosts, value.get(0));
            }
        }
    }
    private static String unbracket(String s) {
        return s.startsWith("[") && s.endsWith("]") ? s.substring(1, s.length() - 1) : s;
    }
    public static boolean isIp(String value) {
        if (value == null) return false;
        String s = unbracket(value);
        if (s.contains(":")) {
            if (!s.matches("[0-9a-fA-F:.]+")) return false;
            try { return InetAddress.getByName(s).getAddress().length >= 4; }
            catch (Exception e) { return false; }
        }
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String p : parts) {
            if (!p.matches("[0-9]{1,3}") || Integer.parseInt(p) > 255 || (p.length() > 1 && p.startsWith("0"))) return false;
        }
        return true;
    }
    public static Map<String, List<String>> fromSubscription(String text) {
        return fromDocument(loadDocument(text));
    }

    private static Map<String, List<String>> fromDocument(Map<?, ?> root) {
        Object dns = root.get("dns");
        if (dns instanceof Map && Boolean.FALSE.equals(((Map<?, ?>) dns).get("use-hosts"))) return Collections.emptyMap();
        Map<String, List<String>> hosts = new LinkedHashMap<>();
        readHosts(root.get("hosts"), hosts);
        validateAliases(hosts);
        return hosts;
    }

    /** Preview an unsaved editor document using its own inline node addresses. */
    static Map<String, List<String>> fromDraft(String text) {
        try {
            Map<?, ?> root = loadDocument(text);
            if (!(root.get("proxies") instanceof List<?>)) return Collections.emptyMap();
            Set<String> domains = new LinkedHashSet<>();
            for (Object node : (List<?>) root.get("proxies")) {
                if (!(node instanceof Map<?, ?>)) continue;
                Object address = ((Map<?, ?>) node).get("server");
                if (address instanceof String) domains.add((String) address);
            }
            return nodeRelevantHosts(fromDocument(root), domains);
        } catch (IllegalArgumentException e) {
            return Collections.emptyMap();
        }
    }

    /** Local file imports retain only mappings used by nodes that were actually parsed. */
    public static Map<String, List<String>> fromImportedFile(String text, Collection<String> nodeDomains) {
        if (nodeDomains.isEmpty()) return Collections.emptyMap();
        try {
            return nodeRelevantHosts(fromSubscription(text), nodeDomains);
        } catch (IllegalArgumentException e) {
            return Collections.emptyMap();
        }
    }
}
