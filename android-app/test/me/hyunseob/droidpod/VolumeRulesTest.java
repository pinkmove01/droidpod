package me.hyunseob.droidpod;

/** The plain-Java rules of the phone_volume tool. */
final class VolumeRulesTest {
    static void run() {
        names();
        stepsAndLevel();
        combinations();
        levels();
    }

    private static void names() {
        for (String a : new String[]{"up", "down", "set", "mute", "unmute", "get"}) {
            Check.that(VolumeRules.validAction(a), "action " + a + " is known");
        }
        Check.that(!VolumeRules.validAction("louder"), "an unknown action is refused");
        Check.that(!VolumeRules.validAction(null), "a null action is refused");
        for (String s : new String[]{"media", "call", "ring", "alarm", "notification"}) {
            Check.that(VolumeRules.validStream(s), "stream " + s + " is known");
        }
        Check.that(!VolumeRules.validStream("music"), "an unknown stream is refused");
        Check.that(!VolumeRules.validStream(""), "an empty stream is refused");
        Check.eq("media", VolumeRules.DEFAULT_STREAM, "the default stream is media");
        Check.eq(6, VolumeRules.ACTIONS.length, "six actions");
        Check.eq(5, VolumeRules.STREAMS.length, "five streams");
    }

    private static void stepsAndLevel() {
        Check.eq(null, VolumeRules.checkSteps(null), "steps may be absent");
        Check.eq(null, VolumeRules.checkSteps(1), "one step is fine");
        Check.eq(null, VolumeRules.checkSteps(15), "fifteen steps is the top");
        Check.that(VolumeRules.checkSteps(0) != null, "zero steps is refused");
        Check.that(VolumeRules.checkSteps(16) != null, "sixteen steps is refused");
        Check.that(VolumeRules.checkSteps(-2) != null, "negative steps is refused");
        Check.eq(null, VolumeRules.checkLevel(null), "level may be absent");
        Check.eq(null, VolumeRules.checkLevel(0), "level 0 is fine");
        Check.eq(null, VolumeRules.checkLevel(100), "level 100 passes the sanity cap");
        Check.that(VolumeRules.checkLevel(-1) != null, "a negative level is refused");
        Check.that(VolumeRules.checkLevel(101) != null, "a level over the sanity cap is refused");
        Check.eq(null, VolumeRules.checkLevelForStream(7, 7), "level equal to max is allowed");
        Check.that(VolumeRules.checkLevelForStream(8, 7).contains("0 to 7"), "level over max names the range");
    }

    private static void combinations() {
        Check.eq(null, VolumeRules.checkCombination("up", false, false), "up alone");
        Check.eq(null, VolumeRules.checkCombination("up", true, false), "up with steps");
        Check.eq(null, VolumeRules.checkCombination("down", true, false), "down with steps");
        Check.eq(null, VolumeRules.checkCombination("set", false, true), "set with level");
        Check.eq(null, VolumeRules.checkCombination("get", false, false), "get alone");
        Check.eq(null, VolumeRules.checkCombination("mute", false, false), "mute alone");
        Check.eq(null, VolumeRules.checkCombination("unmute", false, false), "unmute alone");
        Check.that(VolumeRules.checkCombination("set", false, false) != null, "set needs level");
        Check.that(VolumeRules.checkCombination("set", true, true) != null, "set refuses steps");
        Check.that(VolumeRules.checkCombination("up", false, true) != null, "up refuses level");
        Check.that(VolumeRules.checkCombination("down", false, true) != null, "down refuses level");
        Check.that(VolumeRules.checkCombination("get", true, false) != null, "get refuses steps");
        Check.that(VolumeRules.checkCombination("mute", false, true) != null, "mute refuses level");
        Check.that(VolumeRules.checkCombination("unmute", true, false) != null, "unmute refuses steps");
    }

    private static void levels() {
        Check.eq(8, VolumeRules.raised(5, 15, 3), "raising three steps");
        Check.eq(15, VolumeRules.raised(13, 15, 5), "raising stops at max");
        Check.eq(3, VolumeRules.lowered(5, 2), "lowering two steps");
        Check.eq(0, VolumeRules.lowered(1, 5), "lowering stops at zero");
        Check.eq(0, VolumeRules.lowered(0, 1), "lowering from zero stays zero");
        Check.eq(8, VolumeRules.defaultUnmuteLevel(15), "the fallback unmute is about half");
        Check.eq(3, VolumeRules.defaultUnmuteLevel(5), "the fallback never goes under one");
        Check.eq(1, VolumeRules.defaultUnmuteLevel(1), "a one-step stream unmutes to one");
        Check.eq(0, VolumeRules.defaultUnmuteLevel(0), "a stream with no steps stays at zero");
    }
}
