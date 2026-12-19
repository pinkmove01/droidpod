package me.hyunseob.droidpod;

import java.util.Arrays;
import java.util.Collections;

/** The plain-Java rules of the continuous auto-click watcher. */
final class AutoClickRulesTest {
    static void run() {
        keywords();
        matching();
        packages();
        cooldown();
    }

    private static void keywords() {
        Check.eq("[수락]", AutoClick.keywords("수락").toString(), "the default word");
        Check.eq("[수락, 받기]", AutoClick.keywords(" 수락 , 받기 ,, ").toString(), "several words are trimmed");
        Check.eq("[수락, 거절]", AutoClick.keywords("수락，거절").toString(), "a full-width comma separates too");
        Check.eq("[수락]", AutoClick.keywords("수락\n수락").toString(), "the same word twice is kept once");
        Check.eq("[Accept]", AutoClick.keywords("Accept, accept").toString(), "case-only twins keep the first");
        Check.eq("[]", AutoClick.keywords(" , ").toString(), "blank pieces are dropped");
        Check.eq("[]", AutoClick.keywords(null).toString(), "nothing saved is no word");
        Check.eq("[]", AutoClick.keywords("").toString(), "an empty field is no word");
        String longWord = new String(new char[100]).replace('\0', 'a');
        Check.eq(AutoClick.MAX_KEYWORD_LEN, AutoClick.keywords(longWord).get(0).length(), "a word too long is cut");
        Check.eq(AutoClick.MAX_KEYWORDS, AutoClick.keywords("a,b,c,d,e,f,g,h,i,j,k").size(), "only so many words");

        Check.eq("수락, 받기", AutoClick.normalizeText("   수락 ,받기 , 수락 "), "saved text is cleaned");
        // A decomposed Hangul syllable (NFD) is the same word as the composed one.
        Check.eq("[수락]", AutoClick.keywords("\u1109\u116E\u1105\u1161\u11A8").toString(),
                "Hangul typed as jamo is composed before comparing");
    }

    private static void matching() {
        java.util.List<String> words = Arrays.asList("수락", "Accept");
        Check.eq("수락", AutoClick.match("수락", null, words), "a button's text matches");
        Check.eq("수락", AutoClick.match("  수락 ", "", words), "outer spaces do not matter");
        Check.eq("Accept", AutoClick.match("accept", "", words), "case does not matter");
        Check.eq("Accept", AutoClick.match("", "ACCEPT", words), "a content description matches too");
        Check.eq(null, AutoClick.match("수락하기", "", words), "a longer label is not the word");
        Check.eq(null, AutoClick.match("수락 대기 중", null, words), "a message that mentions the word is not a button");
        Check.eq(null, AutoClick.match("", "", words), "nothing to match");
        Check.eq(null, AutoClick.match("수락", null, Collections.<String>emptyList()), "no words, no match");
        Check.eq("수락", AutoClick.match("\u1109\u116E\u1105\u1161\u11A8", null, words),
                "a decomposed label matches the composed word");
    }

    private static void packages() {
        Check.eq("[]", AutoClick.packages("").toString(), "an empty filter lets every app through");
        Check.that(AutoClick.packageAllowed("", "com.example.call"), "empty filter allows any app");
        Check.that(AutoClick.packageAllowed("", "com.other"), "empty filter allows another app");

        String filter = " com.example.call , com.example.phone.* ";
        Check.eq("[com.example.call, com.example.phone.*]", AutoClick.packages(filter).toString(),
                "entries are trimmed");
        Check.that(AutoClick.packageAllowed(filter, "com.example.call"), "an exact package passes");
        Check.that(!AutoClick.packageAllowed(filter, "com.example.call2"), "a sibling package does not");
        Check.that(AutoClick.packageAllowed(filter, "com.example.phone"), "a prefix covers its own name");
        Check.that(AutoClick.packageAllowed(filter, "com.example.phone.ui"), "a prefix covers a sub-package");
        Check.that(!AutoClick.packageAllowed(filter, "com.example.phonebook"), "a prefix stops at a dot");
        Check.that(!AutoClick.packageAllowed(filter, ""), "an empty package never passes a filter");
        Check.that(!AutoClick.packageAllowed(filter, null), "a null package never passes a filter");

        Check.that(AutoClick.validPackages(""), "an empty filter is valid");
        Check.that(AutoClick.validPackages("com.example.app, com.example.*"), "proper entries are valid");
        Check.that(!AutoClick.validPackages("com.example.app, example"), "a single part is not a package");
        Check.that(!AutoClick.validPackages("com.1example.app"), "a part cannot start with a digit");
        Check.that(!AutoClick.validPackages("com.example.app/.."), "a path is not a package");
        Check.that(!AutoClick.packageAllowed("not a package", "com.example.app"), "an invalid entry matches nothing");
        Check.eq("com.a, com.b.*", AutoClick.normalizePackages(" com.a  com.b.*, "), "saved filter is cleaned");
    }

    private static void cooldown() {
        Check.eq(AutoClick.DEFAULT_COOLDOWN_MS, AutoClick.normalizeCooldown(0L), "zero falls back to the default");
        Check.eq(AutoClick.DEFAULT_COOLDOWN_MS, AutoClick.normalizeCooldown(-5L), "negative falls back to the default");
        Check.eq(AutoClick.MIN_COOLDOWN_MS, AutoClick.normalizeCooldown(1L), "too short is raised");
        Check.eq(AutoClick.MAX_COOLDOWN_MS, AutoClick.normalizeCooldown(3_600_000L), "too long is lowered");
        Check.eq(1500L, AutoClick.normalizeCooldown(1500L), "a value in range is kept");
    }
}
