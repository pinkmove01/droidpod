package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Notification;
import android.content.Context;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.UserHandle;
import android.service.notification.StatusBarNotification;
import android.view.accessibility.AccessibilityEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;

/** The automatic passenger announcement: guidance detection, timer, playback and its Settings card. */
@RunWith(RobolectricTestRunner.class)
public class AnnouncementTest {
    private static final String NAVI = Announcement.KAKAO_NAVI;
    private static final String TAXI = Announcement.KAKAO_T_DRIVER;
    private static final String OTHER_APP = "com.example.other";
    private static final String LAYOUT = "android.widget.FrameLayout";
    private static final String TEXT = "android.widget.TextView";

    /** Records what would have been played and reports it finished at once. */
    private static final class FakeEngine implements AnnouncementPlayer.Engine {
        final List<String> spoken = new ArrayList<>();
        final List<Integer> bundled = new ArrayList<>();
        final AtomicInteger stops = new AtomicInteger();

        @Override
        public void play(Context ctx, String text, Runnable onFinished) {
            spoken.add(text);
            if (onFinished != null) onFinished.run();
        }

        @Override
        public void playBundled(Context ctx, int rawResId, Runnable onFinished) {
            bundled.add(rawResId);
            if (onFinished != null) onFinished.run();
        }

        @Override
        public void stop() {
            stops.incrementAndGet();
        }
    }

    private FakeEngine engine;

    @Before
    public void freshInstall() {
        TestApp.reset();
        TestApp.allow(true, true, true, true);
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SETUP_COMPLETED, true).commit();
        A11y.reset();
        engine = new FakeEngine();
        AnnouncementPlayer.setEngineForTest(engine);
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

    /** A Kakao Navi guidance screen: destination title above the remaining time and distance. */
    private static Node guidanceScreen(String pkg, String dest, String eta) {
        Node root = Node.of(pkg, LAYOUT, 0, 0, 320, 470);
        Node title = Node.of(pkg, TEXT, 10, 10, 310, 40).text(dest);
        Node remainingLabel = Node.of(pkg, TEXT, 10, 300, 150, 330).text("남은 시간");
        Node remainingVal = Node.of(pkg, TEXT, 160, 300, 310, 330).text(eta);
        Node distLabel = Node.of(pkg, TEXT, 10, 340, 150, 370).text("남은 거리");
        Node distVal = Node.of(pkg, TEXT, 160, 340, 310, 370).text("12.3 km");
        root.add(title, remainingLabel, remainingVal, distLabel, distVal);
        return root;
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

    /** A notification Kakao Navi posts while it is guiding. */
    private static StatusBarNotification naviNotification(int id, String text) {
        return naviNotification(id, "카카오내비", text);
    }

    /** A notification Kakao Navi posts with a given title (길안내 주행 중 / 안전운전 주행 중). */
    private static StatusBarNotification naviNotification(int id, String title, String text) {
        Notification n = new Notification.Builder(TestApp.app(), "c")
                .setContentTitle(title).setContentText(text).build();
        return new StatusBarNotification(NAVI, NAVI, id, null, 10100 + id, 1, 0, n,
                UserHandle.getUserHandleForUid(Process.myUid()), 1_765_500_000_000L + id);
    }

    // ---- the announcer

    @Test
    public void announcesAfterTheDelayAndOnlyOncePerTrip() {
        A11y a = new A11y();
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        Prefs.saveAnnouncement(TestApp.app(), true, 90, Announcement.DEFAULT_TEMPLATE);

        // Off by default: an event does nothing until the owner turns it on.
        Prefs.saveAnnouncement(TestApp.app(), false, 90, Announcement.DEFAULT_TEMPLATE);
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertEquals(0L, BridgeState.get().announcementScheduledAt);
        Prefs.saveAnnouncement(TestApp.app(), true, 90, Announcement.DEFAULT_TEMPLATE);

        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue("the announcement is scheduled", BridgeState.get().announcementScheduledAt > 0L);
        assertEquals("창원역", BridgeState.get().announcementScheduledDest);
        assertEquals("23분", BridgeState.get().announcementScheduledEta);
        assertEquals("nothing is spoken yet", 0, engine.spoken.size());

        idle(89_000);
        assertEquals("still nothing before the delay ends", 0, engine.bundled.size());
        idle(2_000);
        assertEquals("played once after the delay", 1, engine.bundled.size());
        assertEquals("the bundled departure voice is the default",
                Integer.valueOf(R.raw.passenger_announcement), engine.bundled.get(0));
        assertTrue("nothing goes through TTS in voice mode", engine.spoken.isEmpty());
        assertTrue("the last announcement is recorded", BridgeState.get().announcementLastAt > 0L);
        assertEquals(0L, BridgeState.get().announcementScheduledAt);
        assertEquals("창원역", BridgeState.get().announcementLastDest);
        assertEquals("23분", BridgeState.get().announcementLastEta);

        // The same trip keeps showing the guidance screen: no second announcement.
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertEquals(0L, BridgeState.get().announcementScheduledAt);
        idle(95_000);
        assertEquals("the same trip is announced only once", 1, engine.bundled.size());

        // Guidance ends (back to the Navi home screen) and stays gone for the grace period ...
        a.clear().app("Kakao Navi", textScreen(NAVI, "카카오내비", "목적지를 검색하세요"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        a.service.onAccessibilityEvent(event(NAVI));
        idle(21_000);

        // ... and a new trip to the same place is announced again.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue("a new trip is scheduled again", BridgeState.get().announcementScheduledAt > 0L);
        idle(91_000);
        assertEquals(2, engine.bundled.size());
    }

    @Test
    public void readsDestinationAndTimeFromKakaoTDriver() {
        A11y a = new A11y();
        a.clear().app("Kakao T Driver", textScreen(TAXI,
                "목적지", "마산역", "도착 예정", "1시간 5분"));
        Prefs.saveAnnouncement(TestApp.app(), true, 30, Announcement.DEFAULT_TEMPLATE, false, true);

        a.service.onAccessibilityEvent(event(TAXI));
        idle(500);
        assertTrue(BridgeState.get().announcementScheduledAt > 0L);
        assertEquals("마산역", BridgeState.get().announcementScheduledDest);
        assertEquals("1시간 5분", BridgeState.get().announcementScheduledEta);
        idle(31_000);
        assertEquals(1, engine.spoken.size());
        assertTrue(engine.spoken.get(0).contains("목적지는 마산역이며"));
        assertTrue(engine.spoken.get(0).contains("약 1시간 5분입니다"));
    }

    @Test
    public void skipsPickupGuidance() {
        A11y a = new A11y();
        a.clear().app("Kakao T Driver", textScreen(TAXI,
                "손님 위치로 이동", "출발지", "창원시 의창구", "남은 시간", "3분"));
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE);

        a.service.onAccessibilityEvent(event(TAXI));
        idle(500);
        assertEquals("pick-up guidance schedules nothing", 0L, BridgeState.get().announcementScheduledAt);
        idle(20_000);
        assertTrue("and nothing is spoken", engine.spoken.isEmpty());
    }

    @Test
    public void usesTheFallbackWhenTheTimeIsUnknown() {
        A11y a = new A11y();
        a.clear().app("Kakao Navi", textScreen(NAVI, "목적지", "창원역"));
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE, false, true);

        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue("a destination alone still schedules", BridgeState.get().announcementScheduledAt > 0L);
        assertEquals("창원역", BridgeState.get().announcementScheduledDest);
        assertEquals("", BridgeState.get().announcementScheduledEta);
        idle(11_000);
        assertEquals(1, engine.spoken.size());
        assertEquals(Announcement.FALLBACK_TEMPLATE, engine.spoken.get(0));
        assertEquals("", BridgeState.get().announcementLastEta);
    }

    @Test
    public void cancelsWhenGuidanceEndsBeforeTheDelay() {
        A11y a = new A11y();
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        Prefs.saveAnnouncement(TestApp.app(), true, 60, Announcement.DEFAULT_TEMPLATE, false, true);

        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue(BridgeState.get().announcementScheduledAt > 0L);

        // Back to the Navi home screen before the delay is up.
        a.clear().app("Kakao Navi", textScreen(NAVI, "카카오내비", "최근 검색"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertEquals("still within the grace period", BridgeState.get().announcementScheduledAt > 0L, true);
        idle(3_500);
        assertEquals("still within the 20-second grace period", BridgeState.get().announcementScheduledAt > 0L, true);
        idle(18_000);
        assertEquals("the schedule is cancelled once guidance is gone", 0L, BridgeState.get().announcementScheduledAt);
        idle(65_000);
        assertTrue("nothing is spoken", engine.spoken.isEmpty());

        // Guidance starts again for the same destination: it is a new trip.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue(BridgeState.get().announcementScheduledAt > 0L);
        idle(61_000);
        assertEquals(1, engine.spoken.size());
    }

    @Test
    public void aChangedRoadSignMidTripDoesNotRestartTheTrip() {
        A11y a = new A11y();
        a.clear().app("Kakao Navi", textScreen(NAVI,
                "우회전 391m 현동4길 방면", "오후 12:46 3.6km 6분 남음"));
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE);

        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue("the road sign screen is guidance", BridgeState.get().announcementScheduledAt > 0L);
        assertEquals("the 방면 banner is not taken as the destination", "", BridgeState.get().announcementScheduledDest);
        assertEquals("the remaining time still reads", "6분", BridgeState.get().announcementScheduledEta);
        idle(11_000);
        assertEquals("the departure voice plays once", 1, engine.bundled.size());

        // The top banner changes to another road sign mid-trip.
        a.clear().app("Kakao Navi", textScreen(NAVI,
                "우회전 2.8km 중리공단 방면", "오후 12:48 2.1km 5분 남음"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertEquals("no new announcement is scheduled for the changed banner",
                0L, BridgeState.get().announcementScheduledAt);
        idle(20_000);
        assertEquals("the departure is not played again", 1, engine.bundled.size());

        // Near the destination the arrival voice plays, still within the same trip.
        a.clear().app("Kakao Navi", textScreen(NAVI,
                "우회전 300m 다이소 마산삼계점 방면", "오후 12:52 200m 2분 남음"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertEquals("the arrival is held back until two minutes after departure", 1, engine.bundled.size());
        idle(90_000);
        assertEquals("still held back before two minutes have passed", 1, engine.bundled.size());
        idle(12_000);
        assertEquals("the arrival voice plays once for the same trip", 2, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_arrival), engine.bundled.get(1));
    }

    @Test
    public void briefPopupDoesNotEndTheTrip() {
        A11y a = new A11y();
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE);

        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(11_000);
        assertEquals(1, engine.bundled.size());

        // A short popup or loading screen hides the guidance for a few seconds.
        a.clear().app("Kakao Navi", textScreen(NAVI, "경로를 다시 계산하는 중"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(8_000);
        // Guidance comes back before the 20-second grace period is over.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "10분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(15_000);
        assertEquals("the brief popup did not schedule a second departure",
                0L, BridgeState.get().announcementScheduledAt);
        assertEquals("and did not play the departure again", 1, engine.bundled.size());

        // The trip is still the same one, so the arrival voice plays after two minutes.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "2분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(100_000);
        assertEquals("the arrival still plays for the same trip", 2, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_arrival), engine.bundled.get(1));
    }

    @Test
    public void secondTripAfterArrivalAnnouncesDeparture() {
        A11y a = new A11y();
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE);

        // Trip 1: the departure plays after the delay.
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(11_000);
        assertEquals(1, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_announcement), engine.bundled.get(0));

        // Two minutes later the arrival cue shows up and the arrival voice plays.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "2분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(121_000);
        assertEquals("trip 1 plays departure and arrival", 2, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_arrival), engine.bundled.get(1));

        // The guidance screen goes away for only 5 seconds, far less than the 20-second grace.
        a.clear().app("Kakao Navi", textScreen(NAVI, "카카오내비", "목적지를 검색하세요"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(5_000);

        // Trip 2: a new destination is scheduled and plays its own departure voice.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "마산역", "15분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue("trip 2 is scheduled after a short gap following arrival",
                BridgeState.get().announcementScheduledAt > 0L);
        assertEquals("마산역", BridgeState.get().announcementScheduledDest);
        idle(11_000);
        assertEquals("trip 2 plays its own departure voice", 3, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_announcement), engine.bundled.get(2));
    }

    @Test
    public void secondTripStartingDirectlyAfterArrivalAnnouncesDeparture() {
        A11y a = new A11y();
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE);

        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(11_000);
        assertEquals(1, engine.bundled.size());
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "2분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(121_000);
        assertEquals(2, engine.bundled.size());

        // A new destination appears right away with 15 minutes left: clearly not arrival jitter.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "마산역", "15분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(6_500);
        assertTrue("a clearly non-arriving screen for 5 seconds counts as the next trip",
                BridgeState.get().announcementScheduledAt > 0L);
        assertEquals("마산역", BridgeState.get().announcementScheduledDest);
        idle(11_000);
        assertEquals(3, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_announcement), engine.bundled.get(2));
    }

    @Test
    public void arrivalRedLightJitterDoesNotRestartTheTrip() {
        A11y a = new A11y();
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE);

        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(11_000);
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "2분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(121_000);
        assertEquals(2, engine.bundled.size());

        // At a red light the remaining time flickers between 2 and 3 minutes: still the same trip.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "3분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(6_000);
        assertEquals("3 minutes is not a new trip", 0L, BridgeState.get().announcementScheduledAt);
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "2분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(6_000);
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "3분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(6_000);
        assertEquals("the red-light jitter never schedules another departure",
                0L, BridgeState.get().announcementScheduledAt);
        assertEquals("and never replays the departure", 2, engine.bundled.size());
    }

    @Test
    public void secondTripAfterLeavingNavAppAndEndingGuidanceAnnouncesDeparture() {
        A11y a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        NotificationBridgeService listener = NotificationBridgeService.instance;
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE);

        // Trip 1 in Kakao Navi, with its active guidance notification up.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        StatusBarNotification notif = naviNotification(1, "창원역까지 23분 남음");
        listener.onNotificationPosted(notif);
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(11_000);
        assertEquals(1, engine.bundled.size());

        // The driver switches to another app and guidance ends: the navigation notification goes away.
        a.clear().app("Other", textScreen(OTHER_APP, "설정"));
        listener.onNotificationRemoved(notif);
        idle(500);
        idle(30_000);

        // Opening Kakao Navi again with a new destination starts a new trip.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "마산역", "15분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue("the background trip ended, so the second destination is scheduled",
                BridgeState.get().announcementScheduledAt > 0L);
        assertEquals("마산역", BridgeState.get().announcementScheduledDest);
        idle(11_000);
        assertEquals("the second trip plays its own departure voice", 2, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_announcement), engine.bundled.get(1));
        PhoneAccessibilityService.instance = null;
    }

    @Test
    public void leavingNavAppWhileGuidanceNotificationRemainsDoesNotResetTrip() {
        A11y a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        NotificationBridgeService listener = NotificationBridgeService.instance;
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE);

        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        StatusBarNotification notif = naviNotification(2, "창원역까지 23분 남음");
        listener.onNotificationPosted(notif);
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(11_000);
        assertEquals(1, engine.bundled.size());

        // Another app for longer than the 20-second grace, while the navigation notification stays up.
        a.clear().app("Other", textScreen(OTHER_APP, "설정"));
        idle(500);
        idle(30_000);
        assertEquals("no new departure while in another app", 1, engine.bundled.size());

        // Back to the same guidance screen: the trip was kept, so nothing is replayed.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(15_000);
        assertEquals("returning to the same trip does not schedule another departure",
                0L, BridgeState.get().announcementScheduledAt);
        assertEquals(1, engine.bundled.size());

        // And the same trip still gets its arrival announcement after the holdback.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "2분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(80_000);
        assertEquals("the same trip still plays its arrival voice", 2, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_arrival), engine.bundled.get(1));
        PhoneAccessibilityService.instance = null;
    }

    @Test
    public void routeChangeViaSafeDrivingNotificationResetsTrip() {
        A11y a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        NotificationBridgeService listener = NotificationBridgeService.instance;
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE);

        // Trip 1 starts. Within 0.2s Kakao Navi flickers 길안내 → 안전운전 → 길안내;
        // that burst at guidance start is not a route change and is ignored.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        listener.onNotificationPosted(naviNotification(3, "길안내 주행 중", "빠르고 즐거운 운전, 카카오내비"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        long due = BridgeState.get().announcementScheduledAt;
        assertTrue("trip 1 is scheduled", due > 0L);
        idle(100);
        listener.onNotificationPosted(naviNotification(3, "안전운전 주행 중", "빠르고 즐거운 운전, 카카오내비"));
        idle(10);
        listener.onNotificationPosted(naviNotification(3, "길안내 주행 중", "빠르고 즐거운 운전, 카카오내비"));
        idle(600);
        assertEquals("the start burst keeps the same scheduled trip",
                due, BridgeState.get().announcementScheduledAt);
        idle(10_000);
        assertEquals("the departure plays once", 1, engine.bundled.size());

        // 90 seconds after the trip started the driver changes the destination before arriving.
        idle(80_000);
        // Kakao Navi posts 안전운전 주행 중, then 길안내 주행 중 for the new route.
        listener.onNotificationPosted(naviNotification(3, "안전운전 주행 중", "빠르고 즐거운 운전, 카카오내비"));
        idle(20);
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "마산역", "15분"));
        listener.onNotificationPosted(naviNotification(3, "길안내 주행 중", "빠르고 즐거운 운전, 카카오내비"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(1_000);
        assertTrue("the safe-driving notice reset the trip, so the new destination is scheduled",
                BridgeState.get().announcementScheduledAt > 0L);
        assertEquals("마산역", BridgeState.get().announcementScheduledDest);
        assertEquals("15분", BridgeState.get().announcementScheduledEta);
        idle(11_000);
        assertEquals("the second destination plays its own departure voice",
                2, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_announcement), engine.bundled.get(1));
        PhoneAccessibilityService.instance = null;
    }

    @Test
    public void burstSafeDrivingWithinStartWindowDoesNotResetTrip() {
        A11y a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        NotificationBridgeService listener = NotificationBridgeService.instance;
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE);

        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        listener.onNotificationPosted(naviNotification(3, "길안내 주행 중", "빠르고 즐거운 운전, 카카오내비"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        long scheduledAt = BridgeState.get().announcementScheduledAt;
        assertTrue("the trip is scheduled", scheduledAt > 0L);

        // Within the start window (well under 5 seconds) Kakao Navi briefly shows 안전운전 주행 중.
        idle(100);
        listener.onNotificationPosted(naviNotification(3, "안전운전 주행 중", "빠르고 즐거운 운전, 카카오내비"));
        idle(10);
        assertEquals("the start-window burst does not drop the pending schedule",
                scheduledAt, BridgeState.get().announcementScheduledAt);
        listener.onNotificationPosted(naviNotification(3, "길안내 주행 중", "빠르고 즐거운 운전, 카카오내비"));
        idle(600);
        assertEquals("and does not cancel or reschedule the trip",
                scheduledAt, BridgeState.get().announcementScheduledAt);
        assertEquals("창원역", BridgeState.get().announcementScheduledDest);

        idle(10_000);
        assertEquals("the departure plays once", 1, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_announcement), engine.bundled.get(0));
        PhoneAccessibilityService.instance = null;
    }

    @Test
    public void tmapAndNaverMapRecognizedAsTargetPackages() {
        assertTrue("TMAP is watched", Announcement.isTargetPackage(Announcement.TMAP));
        assertTrue("Naver Map is watched", Announcement.isTargetPackage(Announcement.NAVER_MAP));
        assertEquals("com.skt.tmap.ku", Announcement.TMAP);
        assertEquals("com.nhn.android.nmap", Announcement.NAVER_MAP);

        // The guidance and arrival wording the two apps typically show is understood.
        Announcement.Trip tmap = Announcement.analyze(Arrays.asList(
                "남은 시간", "23분", "남은 거리", "12.3 km", "도착 예정 오후 3:20"));
        assertTrue("a TMAP guidance screen is guidance", tmap.guidance);
        assertEquals("23분", tmap.eta);
        assertTrue("a TMAP arrival screen is arriving",
                Announcement.analyze(Arrays.asList("목적지 도착", "남은 거리 200m")).arriving);
        assertTrue("a TMAP notification saying 주행 중 is active guidance",
                Announcement.looksLikeActiveGuidance(Arrays.asList("티맵", "주행 중")));

        Announcement.Trip naver = Announcement.analyze(Arrays.asList(
                "목적지", "창원역", "남은 시간 15분", "남은 거리 8.1km"));
        assertTrue("a Naver Map guidance screen is guidance", naver.guidance);
        assertEquals("창원역", naver.dest);
        assertEquals("15분", naver.eta);
        assertTrue("a Naver Map 곧 도착 screen is arriving",
                Announcement.analyze(Arrays.asList("곧 도착", "창원역")).arriving);
        assertTrue("a Naver Map notification saying 경로 안내 중 is active guidance",
                Announcement.looksLikeActiveGuidance(Arrays.asList("네이버 지도", "경로 안내 중")));

        // Both packages drive the announcer end to end.
        A11y a = new A11y();
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE);

        a.clear().app("TMAP", textScreen(Announcement.TMAP,
                "남은 시간", "23분", "남은 거리", "12.3 km"));
        a.service.onAccessibilityEvent(event(Announcement.TMAP));
        idle(500);
        assertTrue("TMAP guidance schedules the announcement",
                BridgeState.get().announcementScheduledAt > 0L);
        assertEquals("23분", BridgeState.get().announcementScheduledEta);
        idle(11_000);
        assertEquals("TMAP plays the departure voice", 1, engine.bundled.size());

        // End the TMAP trip: its home screen stays up for the 20-second grace.
        a.clear().app("TMAP", textScreen(Announcement.TMAP, "목적지를 검색하세요"));
        a.service.onAccessibilityEvent(event(Announcement.TMAP));
        idle(500);
        idle(21_000);

        a.clear().app("Naver Map", textScreen(Announcement.NAVER_MAP,
                "목적지", "창원역", "남은 시간", "15분", "남은 거리", "8.1 km"));
        a.service.onAccessibilityEvent(event(Announcement.NAVER_MAP));
        idle(500);
        assertTrue("Naver Map guidance schedules the announcement",
                BridgeState.get().announcementScheduledAt > 0L);
        assertEquals("창원역", BridgeState.get().announcementScheduledDest);
        assertEquals("15분", BridgeState.get().announcementScheduledEta);
        idle(11_000);
        assertEquals("Naver Map plays the departure voice", 2, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_announcement), engine.bundled.get(1));
    }

    @Test
    public void ignoresOtherAppsProtectedAppsAndScreenOff() {
        A11y a = new A11y();
        a.clear().app("Other", guidanceScreen(OTHER_APP, "창원역", "23분"));
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE);

        a.service.onAccessibilityEvent(event(OTHER_APP));
        idle(500);
        assertEquals("another app is not watched", 0L, BridgeState.get().announcementScheduledAt);

        // A protected navigation app is not read.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, NAVI).commit();
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertEquals("a protected app is left alone", 0L, BridgeState.get().announcementScheduledAt);

        // With the guard off but the screen off, nothing is read either.
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SENSITIVE_GUARD, false).commit();
        PowerManager pm = (PowerManager) TestApp.app().getSystemService(Context.POWER_SERVICE);
        shadowOf(pm).setIsInteractive(false);
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertEquals("nothing is read while the screen is off", 0L, BridgeState.get().announcementScheduledAt);

        shadowOf(pm).setIsInteractive(true);
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue("once it can be read, the announcement is scheduled", BridgeState.get().announcementScheduledAt > 0L);
    }

    @Test
    public void turningTheSwitchOffDropsTheSchedule() {
        A11y a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        Prefs.saveAnnouncement(TestApp.app(), true, 30, Announcement.DEFAULT_TEMPLATE);

        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue(BridgeState.get().announcementScheduledAt > 0L);

        Prefs.saveAnnouncement(TestApp.app(), false, 30, Announcement.DEFAULT_TEMPLATE);
        assertEquals("the schedule is cleared", 0L, BridgeState.get().announcementScheduledAt);
        assertTrue("a playing announcement is stopped", engine.stops.get() > 0);
        idle(35_000);
        assertTrue(engine.spoken.isEmpty());
        PhoneAccessibilityService.instance = null;
    }

    @Test
    public void playsArrivalVoiceOnceAfterTwoMinutes() {
        A11y a = new A11y();
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE);

        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(11_000);
        assertEquals(1, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_announcement), engine.bundled.get(0));

        // The remaining time drops to 2 minutes right after departure: too soon for the arrival voice.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "2분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertEquals("the arrival is held back for two minutes", 1, engine.bundled.size());
        idle(110_000);
        assertEquals("still held back before two minutes have passed", 1, engine.bundled.size());
        idle(12_000);
        assertEquals("the arrival voice plays after two minutes", 2, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_arrival), engine.bundled.get(1));
        assertEquals("창원역", BridgeState.get().announcementLastDest);
        assertEquals("", BridgeState.get().announcementLastEta);

        // At most once per trip.
        a.service.onAccessibilityEvent(event(NAVI));
        idle(20_000);
        assertEquals("the arrival is played only once per trip", 2, engine.bundled.size());

        // Guidance ends and stays gone for the grace period ...
        a.clear().app("Kakao Navi", textScreen(NAVI, "카카오내비", "목적지를 검색하세요"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        a.service.onAccessibilityEvent(event(NAVI));
        idle(21_000);

        // ... and a new trip gets its own departure and arrival announcements.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(11_000);
        assertEquals("a new trip plays the departure voice again", 3, engine.bundled.size());
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "1분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(125_000);
        assertEquals("and its own arrival voice", 4, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_arrival), engine.bundled.get(3));
    }

    @Test
    public void arrivalCueWordsTriggerTheArrivalVoice() {
        A11y a = new A11y();
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "10분"));
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE);
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(11_000);
        assertEquals(1, engine.bundled.size());
        idle(121_000);
        assertEquals("a 10-minute screen never triggers the arrival", 1, engine.bundled.size());

        a.clear().app("Kakao Navi", textScreen(NAVI, "목적지 부근", "창원역", "남은 거리 200m"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertEquals("목적지 부근 triggers the arrival voice", 2, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_arrival), engine.bundled.get(1));
    }

    @Test
    public void arrivalSwitchOffPlaysOnlyTheDeparture() {
        A11y a = new A11y();
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE, true, false);
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(11_000);
        assertEquals(1, engine.bundled.size());

        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "1분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(200_000);
        assertEquals("no arrival voice when the arrival switch is off", 1, engine.bundled.size());
    }

    @Test
    public void ttsModePlaysDepartureTextAndArrivalText() {
        A11y a = new A11y();
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE, false, true);
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(11_000);
        assertEquals(1, engine.spoken.size());
        assertTrue(engine.spoken.get(0).contains("목적지는 창원역이며"));
        assertTrue("no voice file is played in TTS mode", engine.bundled.isEmpty());

        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "2분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(122_000);
        assertEquals(2, engine.spoken.size());
        assertEquals(Announcement.DEFAULT_ARRIVAL_TEMPLATE, engine.spoken.get(1));
        assertTrue(engine.bundled.isEmpty());
    }

    @Test
    public void arrivalReviewCardDoesNotReplayDeparture() {
        A11y a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        NotificationBridgeService listener = NotificationBridgeService.instance;
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE);

        // Trip 1: both the departure and the arrival voices play.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "함주공원", "23분"));
        listener.onNotificationPosted(naviNotification(5, "길안내 주행 중", "빠르고 즐거운 운전, 카카오내비"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(11_000);
        assertEquals(1, engine.bundled.size());

        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "함주공원", "2분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(121_000);
        assertEquals("trip 1 plays departure and arrival", 2, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_arrival), engine.bundled.get(1));

        // Arrival ends: Kakao Navi posts 안전운전 주행 중 and the arrival-complete card remains.
        StatusBarNotification safe =
                naviNotification(5, "안전운전 주행 중", "빠르고 즐거운 운전, 카카오내비");
        listener.onNotificationPosted(safe);
        a.clear().app("Kakao Navi", textScreen(NAVI,
                "함주공원 | 경남 함안군 가야읍 함안대로 619-1 | 25km・31분 소요 | 이번 길안내는 어떠셨나요?",
                "저장"));
        idle(1_500);
        listener.onNotificationRemoved(safe);
        idle(95_000);
        assertEquals("the arrival-complete card is not a new trip", 2, engine.bundled.size());
        assertEquals(0L, BridgeState.get().announcementScheduledAt);

        // The post-arrival home/review card (the real nodes on the spare phone) stays silent too.
        a.clear().app("Kakao Navi", textScreen(NAVI,
                "지난 길 안내는 어떠셨나요?", "함주공원", "12.25(금)・15:27 출발・26km",
                "별로예요", "좋아요", "닫기", "방문한 이곳 주차 어땠나요?, 설문",
                "운전만 해도 최대 3,000P 적립", "안전운전", "뭐먹을까 주변검색",
                "전기차 주변검색", "LPG 주변검색", "주차장 주변검색",
                "최근 목적지", "전체보기", "저장하기", "최소화하기"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(1_000);
        assertEquals(0L, BridgeState.get().announcementScheduledAt);
        idle(95_000);
        assertEquals("the post-arrival review home card does not replay the departure",
                2, engine.bundled.size());

        // Trip 2: a real new destination still gets its departure voice.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "마산역", "15분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue("the next passenger's destination is scheduled",
                BridgeState.get().announcementScheduledAt > 0L);
        assertEquals("마산역", BridgeState.get().announcementScheduledDest);
        assertEquals("15분", BridgeState.get().announcementScheduledEta);
        idle(11_000);
        assertEquals("trip 2 plays its own departure voice", 3, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_announcement), engine.bundled.get(2));
        PhoneAccessibilityService.instance = null;
    }

    @Test
    public void buttonsAndArrivalCuesAloneScheduleNothing() {
        A11y a = new A11y();
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE);

        // The 00:37 misread: a recent-destination / search home line with 닫기 and 4분.
        a.clear().app("Kakao Navi", textScreen(NAVI, "최근 목적지", "닫기", "4분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertEquals("최근 목적지 + 닫기 + 4분 schedules nothing",
                0L, BridgeState.get().announcementScheduledAt);

        a.clear().app("Kakao Navi", textScreen(NAVI, "목적지를 검색하세요", "닫기", "4분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertEquals("the search home with 닫기 and 4분 schedules nothing",
                0L, BridgeState.get().announcementScheduledAt);

        // An arrival cue with no live trip is the end of a trip, not a new departure.
        a.clear().app("Kakao Navi", textScreen(NAVI, "목적지 부근", "함주공원", "남은 거리 200m"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertEquals("an arrival screen without a trip schedules nothing",
                0L, BridgeState.get().announcementScheduledAt);

        idle(70_000);
        assertTrue("and nothing is spoken", engine.bundled.isEmpty());
        assertTrue(engine.spoken.isEmpty());
    }

    @Test
    public void leftoverCloseRouteScreenAfterArrivalDoesNotRestart() {
        A11y a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        NotificationBridgeService listener = NotificationBridgeService.instance;
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE);

        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(11_000);
        assertEquals(1, engine.bundled.size());

        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "2분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        idle(121_000);
        assertEquals(2, engine.bundled.size());

        // Guidance ends with the safe-driving notice while a leftover screen still shows the
        // same destination with 3 minutes (just above the arrival threshold).
        StatusBarNotification safe =
                naviNotification(6, "안전운전 주행 중", "빠르고 즐거운 운전, 카카오내비");
        listener.onNotificationPosted(safe);
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "3분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(1_000);
        assertEquals("a close leftover screen of the same destination is not scheduled",
                0L, BridgeState.get().announcementScheduledAt);
        idle(40_000);
        assertEquals("and nothing is played", 2, engine.bundled.size());
        listener.onNotificationRemoved(safe);

        // A different destination for the next passenger still plays its departure.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "마산역", "15분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue("a different destination is scheduled",
                BridgeState.get().announcementScheduledAt > 0L);
        assertEquals("마산역", BridgeState.get().announcementScheduledDest);
        idle(11_000);
        assertEquals(3, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_announcement), engine.bundled.get(2));
        PhoneAccessibilityService.instance = null;
    }

    // ---- the Settings card

    private static final int WEBHOOK_URL = 1;
    private static final int ANNOUNCEMENT_DELAY = 6;
    private static final int ANNOUNCEMENT_TEMPLATE = 7;

    @Test
    public void settingsCard() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
        Transcript log = new Transcript();
        Screen s = Screen.launch(log);
        s.tap("Settings").showAll("Settings, announcement off");

        s.tap("Passenger announcement").show("turning it on works with the default delay and text");
        assertTrue(Prefs.announcementEnabled(TestApp.app()));
        assertEquals(60, Prefs.announcementDelaySeconds(TestApp.app()));
        assertEquals(Announcement.DEFAULT_TEMPLATE, Prefs.announcementTemplate(TestApp.app()));
        assertTrue("the bundled voice is on by default", Prefs.announcementVoiceEnabled(TestApp.app()));
        assertTrue("the arrival announcement is on by default", Prefs.announcementArrivalEnabled(TestApp.app()));

        s.type(ANNOUNCEMENT_DELAY, " 3 ").tap("Save", 2).show("a delay below the minimum is refused");
        assertEquals(60, Prefs.announcementDelaySeconds(TestApp.app()));

        s.type(ANNOUNCEMENT_DELAY, " 120 ");
        s.type(ANNOUNCEMENT_TEMPLATE, "  {dest}까지 {eta} 걸려요  ");
        s.tap("Save", 2).show("the delay and text are cleaned and saved");
        assertEquals(120, Prefs.announcementDelaySeconds(TestApp.app()));
        assertEquals("{dest}까지 {eta} 걸려요", Prefs.announcementTemplate(TestApp.app()));

        s.tap("Test Departure").show("the departure test button plays the bundled voice");
        assertEquals(1, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_announcement), engine.bundled.get(0));
        s.tap("Test Arrival").show("the arrival test button plays the bundled arrival voice");
        assertEquals(2, engine.bundled.size());
        assertEquals(Integer.valueOf(R.raw.passenger_arrival), engine.bundled.get(1));

        s.tap("Use bundled voice files (default)").show("turning the bundled voice off");
        s.tap("Test Departure").show("the departure test button reads the text with TTS");
        assertEquals(1, engine.spoken.size());
        assertEquals("창원역까지 23분 걸려요", engine.spoken.get(0));
        s.tap("Test Arrival").show("the arrival test button reads the arrival text with TTS");
        assertEquals(2, engine.spoken.size());
        assertEquals(Announcement.DEFAULT_ARRIVAL_TEMPLATE, engine.spoken.get(1));

        s.tap("Include arrival announcement").show("turning the arrival announcement off");
        s.tap("Save", 2).show("the voice and arrival switches are saved");
        assertFalse(Prefs.announcementVoiceEnabled(TestApp.app()));
        assertFalse(Prefs.announcementArrivalEnabled(TestApp.app()));
        s.tap("Use bundled voice files (default)");
        s.tap("Include arrival announcement");
        s.tap("Save", 2).show("turning the bundled voice and arrival back on");
        assertTrue(Prefs.announcementVoiceEnabled(TestApp.app()));
        assertTrue(Prefs.announcementArrivalEnabled(TestApp.app()));

        s.state("route guidance starts", e -> {
            e.announcementScheduledAt = 1_765_500_120_000L;
            e.announcementScheduledDest = "창원역";
            e.announcementScheduledEta = "23분";
        }).show("scheduled");
        s.state("the announcement played", e -> {
            e.announcementScheduledAt = 0L;
            e.announcementScheduledDest = "";
            e.announcementScheduledEta = "";
            e.announcementLastAt = 1_765_500_180_000L;
            e.announcementLastDest = "마산역";
            e.announcementLastEta = "1시간 5분";
        }).show("the last announcement");
        s.state("the fallback announcement played", e -> {
            e.announcementLastAt = 1_765_500_240_000L;
            e.announcementLastDest = "";
            e.announcementLastEta = "";
        }).show("the fallback announcement names no destination");

        // The webhook field is still the first field, so the announcement fields did not shift anything before them.
        s.type(WEBHOOK_URL, "https://hooks.example.com/droidpod");
        s.tap("Save", 0);

        s.tap("Passenger announcement").show("turning it off");
        assertFalse(Prefs.announcementEnabled(TestApp.app()));

        Golden.check("screen-settings-announcement", log.text());
    }
}
