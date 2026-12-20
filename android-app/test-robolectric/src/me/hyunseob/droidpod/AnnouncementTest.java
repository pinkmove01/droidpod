package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.os.Looper;
import android.os.PowerManager;
import android.view.accessibility.AccessibilityEvent;
import java.util.ArrayList;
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
        final AtomicInteger stops = new AtomicInteger();

        @Override
        public void play(Context ctx, String text, Runnable onFinished) {
            spoken.add(text);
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
        assertEquals("still nothing before the delay ends", 0, engine.spoken.size());
        idle(2_000);
        assertEquals("spoken once after the delay", 1, engine.spoken.size());
        String said = engine.spoken.get(0);
        assertTrue("the destination is in the announcement: " + said, said.contains("목적지는 창원역이며"));
        assertTrue("the time is in the announcement: " + said, said.contains("약 23분입니다"));
        assertTrue("the last announcement is recorded", BridgeState.get().announcementLastAt > 0L);
        assertEquals(0L, BridgeState.get().announcementScheduledAt);
        assertEquals("창원역", BridgeState.get().announcementLastDest);
        assertEquals("23분", BridgeState.get().announcementLastEta);

        // The same trip keeps showing the guidance screen: no second announcement.
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertEquals(0L, BridgeState.get().announcementScheduledAt);
        idle(95_000);
        assertEquals("the same trip is announced only once", 1, engine.spoken.size());

        // Guidance ends (back to the Navi home screen) ...
        a.clear().app("Kakao Navi", textScreen(NAVI, "카카오내비", "목적지를 검색하세요"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        a.service.onAccessibilityEvent(event(NAVI));
        idle(3_500);

        // ... and a new trip to the same place is announced again.
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue("a new trip is scheduled again", BridgeState.get().announcementScheduledAt > 0L);
        idle(91_000);
        assertEquals(2, engine.spoken.size());
    }

    @Test
    public void readsDestinationAndTimeFromKakaoTDriver() {
        A11y a = new A11y();
        a.clear().app("Kakao T Driver", textScreen(TAXI,
                "목적지", "마산역", "도착 예정", "1시간 5분"));
        Prefs.saveAnnouncement(TestApp.app(), true, 30, Announcement.DEFAULT_TEMPLATE);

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
        Prefs.saveAnnouncement(TestApp.app(), true, 10, Announcement.DEFAULT_TEMPLATE);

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
        Prefs.saveAnnouncement(TestApp.app(), true, 60, Announcement.DEFAULT_TEMPLATE);

        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertTrue(BridgeState.get().announcementScheduledAt > 0L);

        // Back to the Navi home screen before the delay is up.
        a.clear().app("Kakao Navi", textScreen(NAVI, "카카오내비", "최근 검색"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertEquals("still within the grace period", BridgeState.get().announcementScheduledAt > 0L, true);
        idle(3_500);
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
    public void aDifferentDestinationReplacesThePendingAnnouncement() {
        A11y a = new A11y();
        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "창원역", "23분"));
        Prefs.saveAnnouncement(TestApp.app(), true, 50, Announcement.DEFAULT_TEMPLATE);

        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertEquals("창원역", BridgeState.get().announcementScheduledDest);
        idle(40_000);

        a.clear().app("Kakao Navi", guidanceScreen(NAVI, "마산역", "35분"));
        a.service.onAccessibilityEvent(event(NAVI));
        idle(500);
        assertEquals("마산역", BridgeState.get().announcementScheduledDest);
        assertEquals("35분", BridgeState.get().announcementScheduledEta);

        // The old deadline passes without speaking; the new one does speak.
        idle(15_000);
        assertEquals(0, engine.spoken.size());
        idle(36_000);
        assertEquals(1, engine.spoken.size());
        assertTrue(engine.spoken.get(0).contains("마산역"));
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
        assertEquals(90, Prefs.announcementDelaySeconds(TestApp.app()));
        assertEquals(Announcement.DEFAULT_TEMPLATE, Prefs.announcementTemplate(TestApp.app()));

        s.type(ANNOUNCEMENT_DELAY, " 3 ").tap("Save", 2).show("a delay below the minimum is refused");
        assertEquals(90, Prefs.announcementDelaySeconds(TestApp.app()));

        s.type(ANNOUNCEMENT_DELAY, " 120 ");
        s.type(ANNOUNCEMENT_TEMPLATE, "  {dest}까지 {eta} 걸려요  ");
        s.tap("Save", 2).show("the delay and text are cleaned and saved");
        assertEquals(120, Prefs.announcementDelaySeconds(TestApp.app()));
        assertEquals("{dest}까지 {eta} 걸려요", Prefs.announcementTemplate(TestApp.app()));

        s.tap("Test Play").show("the test button plays the sample announcement");
        assertEquals(1, engine.spoken.size());
        assertEquals("창원역까지 23분 걸려요", engine.spoken.get(0));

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
