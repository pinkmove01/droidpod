package me.hyunseob.droidpod;

import android.content.Context;
import android.media.AudioManager;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONObject;

/**
 * The {@code phone_volume} action: reads and changes one audio stream's
 * volume through {@link AudioManager}. It touches no screen, so it needs no
 * accessibility service and holds no screen lease.
 *
 * <p>The argument rules live in {@link VolumeRules}; this class maps the
 * stream names to AudioManager streams and makes the calls.
 */
final class Volume {
    private Volume() {
    }

    private static final Set<String> KEYS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("action", "stream", "steps", "level")));

    /** The last non-zero level seen for each stream, so unmute can go back to it. */
    private static final ConcurrentHashMap<Integer, Integer> LAST_UNMUTED = new ConcurrentHashMap<>();

    /** Forgets remembered unmute levels (tests). */
    static void resetForTest() {
        LAST_UNMUTED.clear();
    }

    static int streamId(String stream) {
        switch (stream) {
            case VolumeRules.STREAM_CALL:
                return AudioManager.STREAM_VOICE_CALL;
            case VolumeRules.STREAM_RING:
                return AudioManager.STREAM_RING;
            case VolumeRules.STREAM_ALARM:
                return AudioManager.STREAM_ALARM;
            case VolumeRules.STREAM_NOTIFICATION:
                return AudioManager.STREAM_NOTIFICATION;
            case VolumeRules.STREAM_MEDIA:
            default:
                return AudioManager.STREAM_MUSIC;
        }
    }

    private static String stringArg(JSONObject p, String key) throws BridgeException {
        if (!p.has(key) || p.isNull(key)) return null;
        Object v = p.opt(key);
        if (!(v instanceof String)) {
            throw BridgeException.notSent("invalid_args", key + " must be a string.");
        }
        return ((String) v).trim();
    }

    static JSONObject handle(Context ctx, JSONObject p) throws Exception {
        PhoneAccessibilityService.rejectUnknownKeys(p, KEYS, true, "phone_volume", null);

        String action = stringArg(p, "action");
        if (action == null || !VolumeRules.validAction(action)) {
            throw BridgeException.notSent("invalid_args",
                    "action must be one of up, down, set, mute, unmute, get.");
        }
        String stream = stringArg(p, "stream");
        if (stream == null || stream.isEmpty()) stream = VolumeRules.DEFAULT_STREAM;
        if (!VolumeRules.validStream(stream)) {
            throw BridgeException.notSent("invalid_args",
                    "stream must be one of media, call, ring, alarm, notification.");
        }
        Integer steps = PhoneAccessibilityService.strictInt(p, "steps", true);
        Integer level = PhoneAccessibilityService.strictInt(p, "level", true);
        String err = VolumeRules.checkSteps(steps);
        if (err != null) throw BridgeException.notSent("invalid_args", err);
        err = VolumeRules.checkLevel(level);
        if (err != null) throw BridgeException.notSent("invalid_args", err);
        err = VolumeRules.checkCombination(action, steps != null, level != null);
        if (err != null) throw BridgeException.notSent("invalid_args", err);

        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            throw BridgeException.notSent("volume_unavailable", "The phone has no AudioManager.");
        }
        int id = streamId(stream);
        int max = am.getStreamMaxVolume(id);
        if (VolumeRules.ACTION_SET.equals(action)) {
            err = VolumeRules.checkLevelForStream(level, max);
            if (err != null) throw BridgeException.notSent("invalid_args", err);
        }
        int previous = am.getStreamVolume(id);
        try {
            switch (action) {
                case VolumeRules.ACTION_GET:
                    break;
                case VolumeRules.ACTION_SET:
                    am.setStreamVolume(id, level, 0);
                    break;
                case VolumeRules.ACTION_UP: {
                    int count = steps == null ? 1 : steps;
                    for (int i = 0; i < count; i++) {
                        am.adjustStreamVolume(id, AudioManager.ADJUST_RAISE, 0);
                    }
                    break;
                }
                case VolumeRules.ACTION_DOWN: {
                    int count = steps == null ? 1 : steps;
                    for (int i = 0; i < count; i++) {
                        am.adjustStreamVolume(id, AudioManager.ADJUST_LOWER, 0);
                    }
                    break;
                }
                case VolumeRules.ACTION_MUTE:
                    if (previous > 0) LAST_UNMUTED.put(id, previous);
                    am.setStreamVolume(id, 0, 0);
                    break;
                case VolumeRules.ACTION_UNMUTE:
                    if (previous == 0) {
                        Integer remembered = LAST_UNMUTED.get(id);
                        int restore = remembered != null && remembered > 0
                                ? Math.min(max, remembered)
                                : VolumeRules.defaultUnmuteLevel(max);
                        am.setStreamVolume(id, restore, 0);
                    }
                    break;
                default:
                    break;
            }
        } catch (SecurityException e) {
            throw BridgeException.notSent("volume_blocked",
                    "Android did not allow changing this stream's volume: " + e.getMessage());
        }
        int now = am.getStreamVolume(id);
        if (now > 0) LAST_UNMUTED.put(id, now);

        JSONObject out = new JSONObject();
        out.put("outcome", BridgeException.SENT);
        out.put("stream", stream);
        out.put("previous", previous);
        out.put("level", now);
        out.put("max", max);
        out.put("muted", now == 0);
        return out;
    }
}
