package me.hyunseob.droidpod;

/**
 * The plain-Java rules of the {@code phone_volume} tool: which actions and
 * streams exist, what arguments go together, and how a level moves.
 *
 * <p>Nothing here touches Android, so the JVM tests cover it directly.
 * {@link Volume} does the AudioManager calls on the phone.
 */
final class VolumeRules {
    private VolumeRules() {
    }

    static final String ACTION_UP = "up";
    static final String ACTION_DOWN = "down";
    static final String ACTION_SET = "set";
    static final String ACTION_MUTE = "mute";
    static final String ACTION_UNMUTE = "unmute";
    static final String ACTION_GET = "get";

    static final String STREAM_MEDIA = "media";
    static final String STREAM_CALL = "call";
    static final String STREAM_RING = "ring";
    static final String STREAM_ALARM = "alarm";
    static final String STREAM_NOTIFICATION = "notification";
    static final String DEFAULT_STREAM = STREAM_MEDIA;

    static final String[] ACTIONS = {
        ACTION_UP, ACTION_DOWN, ACTION_SET, ACTION_MUTE, ACTION_UNMUTE, ACTION_GET
    };
    static final String[] STREAMS = {
        STREAM_MEDIA, STREAM_CALL, STREAM_RING, STREAM_ALARM, STREAM_NOTIFICATION
    };

    static final int MIN_STEPS = 1;
    static final int MAX_STEPS = 15;
    /** A sanity cap before the phone's own stream maximum is known. */
    static final int MAX_LEVEL = 100;

    static boolean validAction(String action) {
        if (action == null) return false;
        for (String a : ACTIONS) {
            if (a.equals(action)) return true;
        }
        return false;
    }

    static boolean validStream(String stream) {
        if (stream == null) return false;
        for (String s : STREAMS) {
            if (s.equals(stream)) return true;
        }
        return false;
    }

    /** null when steps is acceptable (or absent), else the message to report. */
    static String checkSteps(Integer steps) {
        if (steps == null) return null;
        if (steps < MIN_STEPS || steps > MAX_STEPS) {
            return "steps must be an integer from " + MIN_STEPS + " to " + MAX_STEPS + ".";
        }
        return null;
    }

    /** null when level is acceptable (or absent), else the message to report. */
    static String checkLevel(Integer level) {
        if (level == null) return null;
        if (level < 0 || level > MAX_LEVEL) {
            return "level must be an integer from 0 to " + MAX_LEVEL + ".";
        }
        return null;
    }

    /** null when level fits the stream's own maximum, else the message to report. */
    static String checkLevelForStream(Integer level, int max) {
        if (level == null) return null;
        if (level < 0 || level > max) {
            return "level must be an integer from 0 to " + max + " for this stream.";
        }
        return null;
    }

    /** Which of steps and level may go with the action; null when the combination is fine. */
    static String checkCombination(String action, boolean hasSteps, boolean hasLevel) {
        if (ACTION_SET.equals(action)) {
            if (!hasLevel) return "set requires level.";
            if (hasSteps) return "steps is only used with up and down.";
            return null;
        }
        if (ACTION_UP.equals(action) || ACTION_DOWN.equals(action)) {
            if (hasLevel) return "level is only used with set.";
            return null;
        }
        if (hasSteps || hasLevel) {
            return "steps and level are only used with up, down and set.";
        }
        return null;
    }

    /** The level after raising by steps, never above max. */
    static int raised(int previous, int max, int steps) {
        long next = (long) previous + steps;
        if (max >= 0 && next > max) next = max;
        if (next < 0) next = 0;
        return (int) next;
    }

    /** The level after lowering by steps, never below 0. */
    static int lowered(int previous, int steps) {
        return Math.max(0, previous - steps);
    }

    /** A level to restore to when unmuting with no remembered level: about half, at least 1. */
    static int defaultUnmuteLevel(int max) {
        if (max <= 0) return 0;
        return Math.max(1, (max + 1) / 2);
    }
}
