package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Notification;
import android.content.Context;
import android.graphics.Rect;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.UserHandle;
import android.service.notification.StatusBarNotification;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.util.ReflectionHelpers;

/** The local HUD relay: screen reading, state transitions, the 18480 server and its Settings card. */
@RunWith(RobolectricTestRunner.class)
public class HudTest {
    private static final String NAVI = Announcement.KAKAO_NAVI;
    private static final String OTHER_APP = "com.example.other";
    private static final String LAYOUT = "android.widget.FrameLayout";
    private static final String TEXT = "android.widget.TextView";

    @Before
    public void freshInstall() {
        TestApp.reset();
        TestApp.allow(true, true, true, true);
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SETUP_COMPLETED, true).commit();
        A11y.reset();
        Hud.reset();
        PowerManager pm = (PowerManager) TestApp.app().getSystemService(Context.POWER_SERVICE);
        shadowOf(pm).setIsInteractive(true);
    }

    private static AccessibilityEvent event(String pkg) {
        AccessibilityEvent ev = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
        ev.setPackageName(pkg);
        return ev;
    }

    private static void idle(long ms) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms));
    }

    private static Node textScreen(String pkg, String... lines) {
        Node root = Node.of(pkg, LAYOUT, 0, 0, 320, 470);
        int y = 10;
        for (String line : lines) {
            root.add(Node.of(pkg, TEXT, 10, y, 310, y + 30).text(line));
            y += 40;
        }
        return root;
    }

    @Test
    public void publishesNavigationReadingEvenWhenAnnouncementsAreOff() {
        A11y a = new A11y();
        assertFalse("passenger announcements stay off as shipped", Prefs.announcementEnabled(TestApp.app()));
        assertTrue("the HUD relay is on by default", Prefs.hudEnabled(TestApp.app()));

        // The tree droidpod-12 saw on the subphone: a View desc="우회전 43m".
        Node root = Node.of(NAVI, LAYOUT, 0, 0, 320, 470);
        root.add(Node.of(NAVI, TEXT, 10, 10, 310, 40).text("창원시 마산합포구 현동"));
        root.add(Node.of(NAVI, TEXT, 10, 50, 310, 80).desc("시속 0km"));
        root.add(Node.of(NAVI, TEXT, 10, 90, 310, 120).text("출발 0m 현동2천2교 방면"));
        root.add(Node.of(NAVI, TEXT, 10, 130, 310, 160).desc("우회전 43m"));
        root.add(Node.of(NAVI, TEXT, 10, 170, 310, 200).desc("오후 12:31 26km 35분 남음"));
        a.clear().app("Kakao Navi", root);
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);

        Hud.Reading r = Hud.current();
        assertTrue("a Kakao Navi guidance screen is active", r.active);
        assertEquals("12:31", r.eta);
        assertEquals(Integer.valueOf(35), r.remainingMin);
        assertEquals("26km", r.remainingDistance);
        assertEquals(Integer.valueOf(0), r.speedKmh);
        assertEquals("right", r.turnDir);
        assertEquals("43m", r.turnDistance);
        assertTrue("the reading has a timestamp", r.updatedAtMs > 0L);
        assertEquals("the announcement switch is separate", 0L, BridgeState.get().announcementScheduledAt);
    }

    @Test
    public void refreshesWhileGuidingAndTurnsInactiveAfterGrace() {
        A11y a = new A11y();
        a.clear().app("Kakao Navi", textScreen(NAVI,
                "우회전 391m 현동4길 방면", "오후 12:46 3.6km 6분 남음"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue(Hud.current().active);
        assertEquals("right", Hud.current().turnDir);
        assertEquals("391m", Hud.current().turnDistance);
        long first = Hud.current().updatedAtMs;

        // While guidance is up the screen is re-read, so updated_at_ms stays fresh for the tablet.
        // The screen changes with no event: only the periodic recheck can pick it up.
        a.clear().app("Kakao Navi", textScreen(NAVI,
                "약한 좌회전 2.8km 중리공단 방면", "오후 12:48 2.1km 5분 남음"));
        idle(2500);
        assertEquals("the periodic recheck re-reads the screen", Integer.valueOf(5), Hud.current().remainingMin);
        assertEquals("2.1km", Hud.current().remainingDistance);
        assertEquals("the turn arrow follows the new screen", "slight_left", Hud.current().turnDir);
        assertEquals("2.8km", Hud.current().turnDistance);
        assertTrue("the refreshed reading is not older", Hud.current().updatedAtMs >= first);

        // Guidance ends (back to the Navi home screen): a 10 s grace, then inactive.
        a.clear().app("Kakao Navi", textScreen(NAVI, "카카오내비", "목적지를 검색하세요"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue("still within the end grace", Hud.current().active);
        long graceStamp = Hud.current().updatedAtMs;
        Hud.Reading graceReading = Hud.current();
        idle(5000);
        assertTrue("5 s in, the grace holds the last good snapshot", Hud.current().active);
        assertEquals("the held snapshot keeps the last turn", "slight_left", Hud.current().turnDir);
        assertNotSame("the held snapshot is re-stamped during the grace so the tablet does not call it stale",
                graceReading, Hud.current());
        assertTrue("the held snapshot's timestamp is not older", Hud.current().updatedAtMs >= graceStamp);
        idle(6000);
        assertFalse("after the grace the relay reports inactive", Hud.current().active);
        assertNull(Hud.current().eta);
        assertNull(Hud.current().remainingMin);
        assertNull(Hud.current().remainingDistance);
        assertNull(Hud.current().speedKmh);
        assertNull(Hud.current().turnDir);
        assertNull(Hud.current().turnDistance);
    }

    @Test
    public void momentaryGapKeepsTheLastGoodSnapshotAndRecovers() {
        A11y a = new A11y();
        a.clear().app("Kakao Navi", textScreen(NAVI, "좌회전 120m", "오후 12:46 3.6km 6분 남음"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue(Hud.current().active);
        assertEquals("left", Hud.current().turnDir);
        assertEquals("120m", Hud.current().turnDistance);
        long good = Hud.current().updatedAtMs;

        // A rerouting / loading tree: guidance wording is momentarily gone.
        a.clear().app("Kakao Navi", textScreen(NAVI, "경로를 계산 중입니다"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue("a momentary empty tree does not flash inactive", Hud.current().active);
        assertEquals("left", Hud.current().turnDir);
        Hud.Reading duringGap = Hud.current();
        idle(2500);
        assertTrue("still active a few seconds later", Hud.current().active);
        assertNotSame("the snapshot is re-published during the gap", duringGap, Hud.current());
        assertTrue("updated_at_ms is not older during the gap", Hud.current().updatedAtMs >= good);

        // The guidance tree comes back within the grace: the new reading replaces it.
        a.clear().app("Kakao Navi", textScreen(NAVI, "우회전 43m", "오후 12:47 3.5km 5분 남음"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue(Hud.current().active);
        assertEquals("right", Hud.current().turnDir);
        assertEquals("43m", Hud.current().turnDistance);

        // Another app in front is not read: the grace runs out and the relay goes inactive.
        a.clear().app("Other", textScreen(OTHER_APP, "우회전 10m"));
        a.service.onAccessibilityEvent(event(OTHER_APP));
        idle(12000);
        assertFalse("after the grace another app leaves the relay inactive", Hud.current().active);
        assertNull(Hud.current().turnDir);
    }

    @Test
    public void guardsOtherAppsProtectedAppsAndScreenOff() {
        A11y a = new A11y();
        a.clear().app("Other", textScreen(OTHER_APP,
                "우회전 391m 현동4길 방면", "오후 12:46 3.6km 6분 남음"));
        a.service.onAccessibilityEvent(event(OTHER_APP));
        idle(500);
        assertFalse("another app is never read", Hud.current().active);

        // A protected navigation app is left alone.
        a.clear().app("Kakao Navi", textScreen(NAVI,
                "우회전 391m 현동4길 방면", "오후 12:46 3.6km 6분 남음", "48km/h"));
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, NAVI).commit();
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertFalse("a protected app is left alone", Hud.current().active);

        // With the guard off but the screen off, nothing is read either.
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SENSITIVE_GUARD, false).commit();
        PowerManager pm = (PowerManager) TestApp.app().getSystemService(Context.POWER_SERVICE);
        shadowOf(pm).setIsInteractive(false);
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertFalse("nothing is read while the screen is off", Hud.current().active);

        shadowOf(pm).setIsInteractive(true);
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue("once it can be read, the reading is published", Hud.current().active);
        assertEquals(Integer.valueOf(48), Hud.current().speedKmh);
    }

    /** A notification Kakao Navi posts while it is guiding: title "길안내 주행 중". */
    private static StatusBarNotification naviNotification(int id, String title, String text) {
        Notification n = new Notification.Builder(TestApp.app(), "c")
                .setContentTitle(title).setContentText(text).build();
        return new StatusBarNotification(NAVI, NAVI, id, null, 10100 + id, 1, 0, n,
                UserHandle.getUserHandleForUid(Process.myUid()), 1_765_500_000_000L + id);
    }

    /** The mini-bar Kakao Navi shrinks to: a small system window over another app. */
    private static void addMiniBar(A11y a, String... lines) {
        a.window(AccessibilityWindowInfo.TYPE_SYSTEM, NAVI, new Rect(562, 704, 934, 998),
                textScreen(NAVI, lines));
    }

    private static String[] guidingScreen() {
        return new String[] {"출발 0m 현동2천2교 방면", "우회전 43m", "오후 12:31 26km 35분 남음", "시속 0km"};
    }

    @Test
    public void miniBarKeepsTheLastReadingWhileTheGuidanceNotificationIsUp() {
        A11y a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        NotificationBridgeService listener = NotificationBridgeService.instance;
        try {
            StatusBarNotification notif =
                    naviNotification(7, "길안내 주행 중", "빠르고 즐거운 운전, 카카오내비");
            listener.onNotificationPosted(notif);

            // Full-screen Kakao Navi guidance: the whole reading is readable.
            a.clear().app("Kakao Navi", textScreen(NAVI, guidingScreen()));
            a.service.onAccessibilityEvent(event(NAVI));
            idle(500);
            Hud.Reading full = Hud.current();
            assertTrue(full.active);
            assertEquals("12:31", full.eta);
            assertEquals(Integer.valueOf(35), full.remainingMin);
            assertEquals("26km", full.remainingDistance);
            assertEquals(Integer.valueOf(0), full.speedKmh);
            assertEquals("right", full.turnDir);
            assertEquals("43m", full.turnDistance);

            // Minimized to the mini-bar over another app (no accessibility event of its own:
            // the 2 s recheck has to notice). The mini-bar exposes no text here.
            a.clear().app("Other", textScreen(OTHER_APP, "설정"));
            addMiniBar(a);
            idle(2500);
            assertTrue("the reading stays active in the mini-bar", Hud.current().active);
            assertEquals("12:31", Hud.current().eta);
            assertEquals(Integer.valueOf(35), Hud.current().remainingMin);
            assertEquals("26km", Hud.current().remainingDistance);
            assertEquals(Integer.valueOf(0), Hud.current().speedKmh);
            assertEquals("right", Hud.current().turnDir);
            assertEquals("43m", Hud.current().turnDistance);
            long miniStamp = Hud.current().updatedAtMs;
            assertTrue("updated_at_ms is not older after minimizing", miniStamp >= full.updatedAtMs);
            Hud.Reading firstMini = Hud.current();

            // Well past the 10 s grace it is still active, and freshly stamped every 2 s
            // so the tablet never calls it stale.
            idle(12_000);
            assertTrue("still active 14 s after minimizing", Hud.current().active);
            assertEquals("12:31", Hud.current().eta);
            assertEquals(Integer.valueOf(35), Hud.current().remainingMin);
            assertEquals("26km", Hud.current().remainingDistance);
            assertNotSame("the kept reading is re-published so the stamp stays fresh",
                    firstMini, Hud.current());
            assertTrue("updated_at_ms moves on while kept alive",
                    Hud.current().updatedAtMs > miniStamp);
        } finally {
            PhoneAccessibilityService.instance = null;
        }
    }

    @Test
    public void miniBarTurnIsReadLiveWhileTheRestOfTheReadingIsKept() {
        A11y a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        NotificationBridgeService listener = NotificationBridgeService.instance;
        try {
            listener.onNotificationPosted(
                    naviNotification(8, "길안내 주행 중", "빠르고 즐거운 운전, 카카오내비"));
            a.clear().app("Kakao Navi", textScreen(NAVI, guidingScreen()));
            a.service.onAccessibilityEvent(event(NAVI));
            idle(500);
            assertTrue(Hud.current().active);
            assertEquals("43m", Hud.current().turnDistance);

            // Minimized to the mini-bar, which shows "출발 0m" and "↱ 120m".
            a.clear().app("Other", textScreen(OTHER_APP, "설정"));
            addMiniBar(a, "출발 0m", "↱ 120m");
            idle(2500);
            assertTrue(Hud.current().active);
            assertEquals("the mini-bar's turn updates live", "right", Hud.current().turnDir);
            assertEquals("the mini-bar's turn distance updates live", "120m", Hud.current().turnDistance);
            assertEquals("eta is kept from the full screen", "12:31", Hud.current().eta);
            assertEquals("remaining minutes are kept", Integer.valueOf(35), Hud.current().remainingMin);
            assertEquals("remaining distance is kept", "26km", Hud.current().remainingDistance);
            assertEquals("speed is kept", Integer.valueOf(0), Hud.current().speedKmh);

            // The mini-bar changes its arrow: picked up on the next recheck.
            a.clear().app("Other", textScreen(OTHER_APP, "설정"));
            addMiniBar(a, "출발 0m", "↰ 80m");
            idle(2500);
            assertEquals("left", Hud.current().turnDir);
            assertEquals("80m", Hud.current().turnDistance);

            // A mini-bar with no readable turn text keeps the last known turn cleanly.
            a.clear().app("Other", textScreen(OTHER_APP, "설정"));
            addMiniBar(a, "출발 0m");
            idle(2500);
            assertTrue(Hud.current().active);
            assertEquals("left", Hud.current().turnDir);
            assertEquals("80m", Hud.current().turnDistance);
            assertEquals("12:31", Hud.current().eta);
        } finally {
            PhoneAccessibilityService.instance = null;
        }
    }

    @Test
    public void miniBarReadingExpiresAfterTheGraceOnceTheGuidanceNotificationIsGone() {
        A11y a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        NotificationBridgeService listener = NotificationBridgeService.instance;
        try {
            StatusBarNotification notif =
                    naviNotification(9, "길안내 주행 중", "빠르고 즐거운 운전, 카카오내비");
            listener.onNotificationPosted(notif);
            a.clear().app("Kakao Navi", textScreen(NAVI, guidingScreen()));
            a.service.onAccessibilityEvent(event(NAVI));
            idle(500);
            assertTrue(Hud.current().active);

            a.clear().app("Other", textScreen(OTHER_APP, "설정"));
            addMiniBar(a, "출발 0m", "↱ 120m");
            idle(2500);
            assertTrue("kept alive by the notification", Hud.current().active);
            idle(12_000);
            assertTrue("still alive 14 s into the mini-bar", Hud.current().active);

            // The trip ends: 길안내 주행 중 goes away. The 10 s grace runs, then inactive.
            listener.onNotificationRemoved(notif);
            idle(500);
            assertTrue("inside the end grace the last reading is still served", Hud.current().active);
            idle(8000);
            assertTrue("8.5 s after the notification is gone, still inside the 10 s grace", Hud.current().active);
            idle(3000);
            assertFalse("after the grace the relay reports inactive", Hud.current().active);
            assertNull(Hud.current().eta);
            assertNull(Hud.current().remainingMin);
            assertNull(Hud.current().remainingDistance);
            assertNull(Hud.current().speedKmh);
            assertNull(Hud.current().turnDir);
            assertNull(Hud.current().turnDistance);
            idle(5000);
            assertFalse("it stays inactive", Hud.current().active);
        } finally {
            PhoneAccessibilityService.instance = null;
        }
    }

    @Test
    public void naviFullScreenWithoutGuidanceIsNotKeptAliveByTheNotification() {
        A11y a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        NotificationBridgeService listener = NotificationBridgeService.instance;
        try {
            listener.onNotificationPosted(
                    naviNotification(10, "길안내 주행 중", "빠르고 즐거운 운전, 카카오내비"));
            a.clear().app("Kakao Navi", textScreen(NAVI, guidingScreen()));
            a.service.onAccessibilityEvent(event(NAVI));
            idle(500);
            assertTrue(Hud.current().active);

            // Kakao Navi itself in front on its search home: the full screen is readable
            // and is not guidance, so the notification does not keep the old reading.
            a.clear().app("Kakao Navi", textScreen(NAVI, "카카오내비", "목적지를 검색하세요"));
            a.service.onAccessibilityEvent(event(NAVI));
            idle(500);
            assertTrue("inside the grace", Hud.current().active);
            idle(11_000);
            assertFalse("Kakao Navi in front without guidance ends after the 10 s grace",
                    Hud.current().active);
        } finally {
            PhoneAccessibilityService.instance = null;
        }
    }

    @Test
    public void switchStartsAndStopsThePort18480Relay() throws Exception {
        A11y a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        ReflectionHelpers.setField(a.service, "connected", true);
        try {
            Prefs.setHudEnabled(TestApp.app(), true);
            idle(500);
            HudServer server = ReflectionHelpers.getField(a.service, "hudServer");
            assertNotNull("the relay server is running", server);
            assertTrue("port 18480 is bound", server.isBound());
            assertEquals(18480, server.boundPort());

            a.clear().app("Kakao Navi", textScreen(NAVI,
                    "목적지", "창원역", "남은 시간", "23분", "남은 거리", "12.3 km",
                    "도착 예정 오후 3:20", "속도 62km/h"));
            a.service.onAccessibilityEvent(event(NAVI));
            idle(500);

            String body = getHud();
            assertTrue("the reading is served: " + body, body.contains("\"active\":true"));
            assertTrue(body, body.contains("\"eta\":\"15:20\""));
            assertTrue(body, body.contains("\"remaining_min\":23"));
            assertTrue(body, body.contains("\"remaining_distance\":\"12.3km\""));
            assertTrue(body, body.contains("\"speed_kmh\":62"));
            assertTrue(body, body.contains("\"turn_dir\":null,\"turn_distance\":null"));
            assertFalse("no destination name leaves the phone", body.contains("창원역"));
            assertFalse(body, body.contains("dest"));

            Prefs.setHudEnabled(TestApp.app(), false);
            idle(500);
            assertNull("turning the switch off stops the server",
                    ReflectionHelpers.getField(a.service, "hudServer"));
            assertFalse("and publishes an inactive reading", Hud.current().active);

            a.service.onAccessibilityEvent(event(NAVI));
            idle(500);
            assertFalse("no reading is published while the relay is off", Hud.current().active);
        } finally {
            Prefs.setHudEnabled(TestApp.app(), false);
            idle(200);
            ReflectionHelpers.setField(a.service, "connected", false);
            PhoneAccessibilityService.instance = null;
        }
    }

    private static String getHud() throws Exception {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", Hud.PORT), 3000);
            s.setSoTimeout(3000);
            OutputStream out = s.getOutputStream();
            out.write("GET /hud HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n"
                    .getBytes(StandardCharsets.US_ASCII));
            out.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[1024];
            int n;
            while ((n = in.read(chunk)) != -1) buf.write(chunk, 0, n);
            String all = new String(buf.toByteArray(), StandardCharsets.UTF_8);
            assertTrue("200 OK: " + all, all.startsWith("HTTP/1.1 200 OK"));
            assertTrue(all.contains("Content-Type: application/json; charset=utf-8"));
            int split = all.indexOf("\r\n\r\n");
            assertTrue("a body follows the headers", split >= 0);
            return all.substring(split + 4);
        }
    }

    @Test
    public void settingsCard() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
        Transcript log = new Transcript();
        Screen s = Screen.launch(log);
        s.tap("Settings").showAll("Settings, HUD relay on by default");
        assertTrue(Prefs.hudEnabled(TestApp.app()));

        s.tap("HUD relay (tablet)").show("the HUD relay is turned off");
        assertFalse(Prefs.hudEnabled(TestApp.app()));

        s.tap("HUD relay (tablet)").show("the HUD relay is turned on again");
        assertTrue(Prefs.hudEnabled(TestApp.app()));

        Golden.check("screen-settings-hud", log.text());
    }
}
