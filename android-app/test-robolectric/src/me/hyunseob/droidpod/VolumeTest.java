package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.media.AudioManager;
import android.os.SystemClock;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** The phone_volume action: argument checks and the AudioManager calls it makes. */
@RunWith(RobolectricTestRunner.class)
public class VolumeTest {
    private AudioManager am;

    @Before
    public void freshInstall() {
        TestApp.reset();
        A11y.reset();
        Volume.resetForTest();
        am = (AudioManager) TestApp.app().getSystemService(Context.AUDIO_SERVICE);
    }

    private JSONObject call(String action, String json) {
        RpcDispatcher rpc = new RpcDispatcher(TestApp.app());
        try {
            return rpc.dispatch(action, new JSONObject(json), SystemClock.uptimeMillis() + 5000L, "Claude", 30_000L);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private JSONObject volume(String json) {
        return call("volume", json);
    }

    private static void assertInvalid(JSONObject out, String why) {
        assertEquals(why + ": " + out, "not_sent", out.optString("outcome"));
        assertEquals(why + ": " + out, "invalid_args", out.optString("error_code"));
    }

    @Test
    public void readsAndChangesTheMediaStream() {
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        assertTrue("the test stream has volume steps", max >= 4);
        am.setStreamVolume(AudioManager.STREAM_MUSIC, 5, 0);

        JSONObject got = volume("{\"action\":\"get\"}");
        assertEquals(got.toString(), "sent", got.optString("outcome"));
        assertEquals("media", got.optString("stream"));
        assertEquals(5, got.optInt("previous"));
        assertEquals(5, got.optInt("level"));
        assertEquals(max, got.optInt("max"));
        assertFalse(got.optBoolean("muted"));
        assertEquals("6 fields", 6, got.length());

        JSONObject down = volume("{\"action\":\"down\",\"steps\":2}");
        assertEquals(down.toString(), "sent", down.optString("outcome"));
        assertEquals(5, down.optInt("previous"));
        assertEquals(3, down.optInt("level"));
        assertEquals(3, am.getStreamVolume(AudioManager.STREAM_MUSIC));

        JSONObject up = volume("{\"action\":\"up\",\"steps\":2,\"stream\":\"media\"}");
        assertEquals(up.toString(), 3, up.optInt("previous"));
        assertEquals(5, up.optInt("level"));
        assertEquals(5, am.getStreamVolume(AudioManager.STREAM_MUSIC));

        JSONObject set = volume("{\"action\":\"set\",\"level\":2}");
        assertEquals(set.toString(), 5, set.optInt("previous"));
        assertEquals(2, set.optInt("level"));
        assertEquals(2, am.getStreamVolume(AudioManager.STREAM_MUSIC));

        // Raising never goes over the stream maximum.
        am.setStreamVolume(AudioManager.STREAM_MUSIC, max, 0);
        JSONObject top = volume("{\"action\":\"up\",\"steps\":15}");
        assertEquals(top.toString(), max, top.optInt("level"));
        assertEquals(max, top.optInt("previous"));
    }

    @Test
    public void mutesAndRestoresThePreviousLevel() {
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.min(4, max), 0);
        int start = am.getStreamVolume(AudioManager.STREAM_MUSIC);

        JSONObject muted = volume("{\"action\":\"mute\"}");
        assertEquals(muted.toString(), "sent", muted.optString("outcome"));
        assertEquals(start, muted.optInt("previous"));
        assertEquals(0, muted.optInt("level"));
        assertTrue(muted.optBoolean("muted"));
        assertEquals(0, am.getStreamVolume(AudioManager.STREAM_MUSIC));

        // Muting again while silent keeps the remembered level.
        JSONObject again = volume("{\"action\":\"mute\"}");
        assertEquals(0, again.optInt("previous"));
        assertEquals(0, again.optInt("level"));
        assertTrue(again.optBoolean("muted"));

        JSONObject unmuted = volume("{\"action\":\"unmute\"}");
        assertEquals(unmuted.toString(), "sent", unmuted.optString("outcome"));
        assertEquals(0, unmuted.optInt("previous"));
        assertEquals(start, unmuted.optInt("level"));
        assertFalse(unmuted.optBoolean("muted"));
        assertEquals(start, am.getStreamVolume(AudioManager.STREAM_MUSIC));

        // Unmuting when already audible changes nothing.
        JSONObject still = volume("{\"action\":\"unmute\"}");
        assertEquals(start, still.optInt("level"));
        assertFalse(still.optBoolean("muted"));
    }

    @Test
    public void unmuteWithoutARememberedLevelUsesAboutHalf() {
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
        JSONObject out = volume("{\"action\":\"unmute\"}");
        assertEquals(out.toString(), "sent", out.optString("outcome"));
        int want = Math.max(1, (max + 1) / 2);
        assertEquals(want, out.optInt("level"));
        assertEquals(want, am.getStreamVolume(AudioManager.STREAM_MUSIC));
    }

    @Test
    public void eachStreamNameMapsToItsOwnAudioManagerStream() {
        String[] names = {"media", "call", "ring", "alarm", "notification"};
        int[] ids = {AudioManager.STREAM_MUSIC, AudioManager.STREAM_VOICE_CALL, AudioManager.STREAM_RING,
                AudioManager.STREAM_ALARM, AudioManager.STREAM_NOTIFICATION};
        for (int i = 0; i < names.length; i++) {
            int max = am.getStreamMaxVolume(ids[i]);
            int level = Math.min(2, max);
            am.setStreamVolume(ids[i], level, 0);
            JSONObject got = volume("{\"action\":\"get\",\"stream\":\"" + names[i] + "\"}");
            assertEquals(names[i] + ": " + got, "sent", got.optString("outcome"));
            assertEquals(names[i], got.optString("stream"));
            assertEquals(names[i], level, got.optInt("level"));
            assertEquals(names[i], max, got.optInt("max"));
        }
    }

    @Test
    public void rejectsInvalidArgumentsWithoutTouchingTheVolume() {
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        am.setStreamVolume(AudioManager.STREAM_MUSIC, 4, 0);
        String[] bad = {
            "{}",
            "{\"action\":\"louder\"}",
            "{\"action\":3}",
            "{\"action\":\"get\",\"stream\":\"music\"}",
            "{\"action\":\"get\",\"stream\":3}",
            "{\"action\":\"up\",\"steps\":0}",
            "{\"action\":\"up\",\"steps\":16}",
            "{\"action\":\"up\",\"steps\":\"2\"}",
            "{\"action\":\"up\",\"level\":2}",
            "{\"action\":\"down\",\"level\":1}",
            "{\"action\":\"set\"}",
            "{\"action\":\"set\",\"level\":-1}",
            "{\"action\":\"set\",\"level\":101}",
            "{\"action\":\"set\",\"level\":" + (max + 1) + "}",
            "{\"action\":\"set\",\"level\":2,\"steps\":1}",
            "{\"action\":\"set\",\"level\":2.5}",
            "{\"action\":\"mute\",\"steps\":1}",
            "{\"action\":\"unmute\",\"level\":3}",
            "{\"action\":\"get\",\"steps\":1}",
            "{\"action\":\"get\",\"extra\":true}",
        };
        for (String json : bad) assertInvalid(volume(json), json);
        assertEquals("nothing changed", 4, am.getStreamVolume(AudioManager.STREAM_MUSIC));
    }

    @Test
    public void worksWithoutTheAccessibilityService() {
        PhoneAccessibilityService.instance = null;
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.min(2, max), 0);
        JSONObject out = volume("{\"action\":\"up\"}");
        assertEquals(out.toString(), "sent", out.optString("outcome"));
        assertEquals(Math.min(3, max), out.optInt("level"));
    }
}
