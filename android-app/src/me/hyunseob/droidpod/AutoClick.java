package me.hyunseob.droidpod;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The plain-Java rules of the on-device continuous auto-click watcher: which
 * words it looks for, what counts as a match, which apps the package filter
 * lets through, and how the saved text is kept.
 *
 * <p>Nothing here touches Android, so the JVM tests cover it directly. The
 * screen walking and the click itself are in {@link PhoneAccessibilityService}.
 */
final class AutoClick {
    private AutoClick() {
    }

    /** The word watched for until the owner types another. */
    static final String DEFAULT_TEXT = "수락";
    /** How long the same button is spared after a click, until the owner changes it. */
    static final long DEFAULT_COOLDOWN_MS = 1500L;
    static final long MIN_COOLDOWN_MS = 100L;
    static final long MAX_COOLDOWN_MS = 60_000L;
    static final int MAX_KEYWORDS = 8;
    static final int MAX_KEYWORD_LEN = 60;

    /** NFC, non-breaking spaces made ordinary, ends trimmed. Case is left as written. */
    static String clean(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFC);
        return n.replace('\u00a0', ' ').trim();
    }

    /**
     * The words to watch for, from a field that holds one word or several
     * separated by commas. Blank pieces are dropped, a word too long is cut,
     * and only the first of words that differ only in case is kept.
     */
    static List<String> keywords(String raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        List<String> pieces = split(raw);
        List<String> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String piece : pieces) {
            String k = clean(piece);
            if (k.isEmpty()) continue;
            if (k.length() > MAX_KEYWORD_LEN) k = k.substring(0, MAX_KEYWORD_LEN);
            if (seen.add(k.toLowerCase(Locale.ROOT))) out.add(k);
            if (out.size() >= MAX_KEYWORDS) break;
        }
        return out;
    }

    /**
     * The first keyword that is exactly a node's text or its content
     * description (ignoring case and outer spaces), or null. Exact rather than
     * a substring, so a message that merely mentions the word is not a button.
     */
    static String match(String text, String desc, List<String> keywords) {
        if (keywords == null || keywords.isEmpty()) return null;
        String t = clean(text);
        String d = clean(desc);
        for (String k : keywords) {
            if (!t.isEmpty() && t.equalsIgnoreCase(k)) return k;
            if (!d.isEmpty() && d.equalsIgnoreCase(k)) return k;
        }
        return null;
    }

    /** The words as they are stored: cleaned, one spelling each, joined with ", ". */
    static String normalizeText(String raw) {
        List<String> kw = keywords(raw);
        StringBuilder sb = new StringBuilder();
        for (String k : kw) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(k);
        }
        return sb.toString();
    }

    /** Package filter entries: commas or spaces separate them; empty means any app. */
    static List<String> packages(String raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        for (String piece : raw.split("[,\\s]+")) {
            String p = piece.trim();
            if (!p.isEmpty()) out.add(p);
        }
        return out;
    }

    /** Whether every entry is a package name with at least two parts, or a prefix ending in ".*". */
    static boolean validPackages(String raw) {
        for (String p : packages(raw)) {
            if (!SensitiveApps.isEntry(p)) return false;
        }
        return true;
    }

    /** The filter as it is stored: entries trimmed, joined with ", ". */
    static String normalizePackages(String raw) {
        List<String> entries = packages(raw);
        StringBuilder sb = new StringBuilder();
        for (String p : entries) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(p);
        }
        return sb.toString();
    }

    /** Whether pkg passes the saved filter; an empty filter lets every app through. */
    static boolean packageAllowed(String filter, String pkg) {
        List<String> entries = packages(filter);
        if (entries.isEmpty()) return true;
        if (pkg == null || pkg.isEmpty()) return false;
        for (String entry : entries) {
            if (SensitiveApps.isEntry(entry) && SensitiveApps.entryCovers(entry, pkg)) return true;
        }
        return false;
    }

    /** A stored cooldown brought back into the range the watcher uses. */
    static long normalizeCooldown(long ms) {
        if (ms <= 0L) return DEFAULT_COOLDOWN_MS;
        if (ms < MIN_COOLDOWN_MS) return MIN_COOLDOWN_MS;
        if (ms > MAX_COOLDOWN_MS) return MAX_COOLDOWN_MS;
        return ms;
    }

    private static List<String> split(String raw) {
        return java.util.Arrays.asList(raw.split("[,，\\n]+"));
    }
}
