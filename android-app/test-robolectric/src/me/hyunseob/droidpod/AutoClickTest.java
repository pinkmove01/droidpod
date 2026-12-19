package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.os.Looper;
import android.os.PowerManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;

/** The on-device continuous auto-click watcher and its card on the Settings tab. */
@RunWith(RobolectricTestRunner.class)
public class AutoClickTest {
    private static final String CALL_APP = "com.example.call";
    private static final String OTHER_APP = "com.example.other";
    private static final String BUTTON = "android.widget.Button";
    private static final String TEXT = "android.widget.TextView";

    @Before
    public void freshInstall() {
        TestApp.reset();
        TestApp.allow(true, true, true, true);
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SETUP_COMPLETED, true).commit();
        A11y.reset();
        PowerManager pm = (PowerManager) TestApp.app().getSystemService(Context.POWER_SERVICE);
        shadowOf(pm).setIsInteractive(true);
    }

    // ---- the watcher

    private static AccessibilityEvent event(String pkg) {
        AccessibilityEvent ev = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
        ev.setPackageName(pkg);
        return ev;
    }

    private static void idle(long ms) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms));
    }

    private static List<Integer> clicksOn(Node node) {
        List<Integer> actions = new ArrayList<>();
        shadowOf(node.info).setOnPerformActionListener((action, args) -> {
            actions.add(action);
            return true;
        });
        return actions;
    }

    /** One made-up app screen and the clickable button it holds. */
    private static final class Screen1 {
        final Node root;
        final Node button;
        final List<Integer> actions;

        Screen1(Node root, Node button) {
            this.root = root;
            this.button = button;
            this.actions = clicksOn(button);
        }
    }

    /** A call screen: a full-screen root holding a "Accept" button and a message line. */
    private static Screen1 callScreen(String pkg, String buttonText) {
        Node root = Node.of(pkg, "android.widget.FrameLayout", 0, 0, 320, 470);
        Node button = Node.of(pkg, BUTTON, 20, 300, 300, 360).click().text(buttonText);
        Node message = Node.of(pkg, TEXT, 20, 100, 300, 140).text("Incoming call");
        root.add(message, button);
        return new Screen1(root, button);
    }

    @Test
    public void clicksTheWatchedWordAndHoldsTheNextCallUntilTheCooldownEnds() {
        A11y a = new A11y();
        Screen1 screen = callScreen(CALL_APP, "수락");
        a.clear().app("Call", screen.root);

        // Off by default: an event changes nothing.
        a.service.onAccessibilityEvent(event(CALL_APP));
        idle(400);
        assertTrue("off until the owner turns it on", screen.actions.isEmpty());
        assertEquals(0L, BridgeState.get().autoClickLastAt);

        Prefs.saveAutoClick(TestApp.app(), true, "수락", "");
        a.service.onAccessibilityEvent(event(CALL_APP));
        idle(400);

        assertEquals(1, screen.actions.size());
        assertEquals(Integer.valueOf(AccessibilityNodeInfo.ACTION_CLICK), screen.actions.get(0));
        assertEquals("수락", BridgeState.get().autoClickLastKeyword);
        assertTrue(BridgeState.get().autoClickLastOk);
        assertTrue("when it was clicked is recorded", BridgeState.get().autoClickLastAt > 0L);

        // Events inside the cooldown do not click the button again.
        a.service.onAccessibilityEvent(event(CALL_APP));
        a.service.onAccessibilityEvent(event(CALL_APP));
        idle(400);
        assertEquals("events inside the cooldown do not click again", 1, screen.actions.size());

        // A new call appears while the cooldown is still running: it is clicked once the cooldown ends.
        Screen1 secondCall = callScreen(CALL_APP, "수락");
        a.clear().app("Call", secondCall.root);
        a.service.onAccessibilityEvent(event(CALL_APP));
        idle(300);
        assertEquals("held until the cooldown passes", 0, secondCall.actions.size());
        idle(800);
        assertEquals("then clicked", 1, secondCall.actions.size());
    }

    @Test
    public void respectsCooldown() {
        A11y a = new A11y();
        Screen1 screen = callScreen(CALL_APP, "수락");
        a.clear().app("Call", screen.root);
        Prefs.saveAutoClick(TestApp.app(), true, "수락", "");

        a.service.onAccessibilityEvent(event(CALL_APP));
        idle(400);
        assertEquals(1, screen.actions.size());

        // A different screen with the word right away stays inside the cooldown.
        Screen1 otherScreen = callScreen(CALL_APP, "수락");
        a.clear().app("Call", otherScreen.root);
        a.service.onAccessibilityEvent(event(CALL_APP));
        idle(400);
        assertEquals("within the cooldown nothing is clicked", 0, otherScreen.actions.size());

        idle(1000);
        assertEquals("after the cooldown it is clicked", 1, otherScreen.actions.size());
    }

    @Test
    public void matchesDescriptionAndClicksTheClickableAncestor() {
        A11y a = new A11y();
        Node root = Node.of(CALL_APP, "android.widget.FrameLayout", 0, 0, 320, 470);
        Node button = Node.of(CALL_APP, BUTTON, 20, 300, 300, 360).click(); // no text of its own
        Node label = Node.of(CALL_APP, TEXT, 40, 310, 280, 350).text("수락"); // the label inside the button
        button.add(label);
        root.add(button);
        List<Integer> buttonActions = clicksOn(button);
        List<Integer> labelActions = clicksOn(label);
        a.clear().app("Call", root);
        Prefs.saveAutoClick(TestApp.app(), true, "수락", "");

        a.service.onAccessibilityEvent(event(CALL_APP));
        idle(400);
        assertEquals("the clickable ancestor is clicked", 1, buttonActions.size());
        assertTrue("the label itself is not clickable", labelActions.isEmpty());

        // A content description matches too.
        A11y b = new A11y();
        Node root2 = Node.of(OTHER_APP, "android.widget.FrameLayout", 0, 0, 320, 470);
        Node descButton = Node.of(OTHER_APP, BUTTON, 20, 300, 300, 360).click().desc("Accept");
        root2.add(descButton);
        List<Integer> descActions = clicksOn(descButton);
        b.clear().app("Other", root2);
        Prefs.saveAutoClick(TestApp.app(), true, "Accept, 수락", "");
        idle(2000);
        b.service.onAccessibilityEvent(event(OTHER_APP));
        idle(400);
        assertEquals("a content description matches", 1, descActions.size());
        assertEquals("Accept", BridgeState.get().autoClickLastKeyword);
    }

    @Test
    public void doesNotMatchPartOfALongerText() {
        A11y a = new A11y();
        Node root = Node.of(CALL_APP, "android.widget.FrameLayout", 0, 0, 320, 470);
        Node button = Node.of(CALL_APP, BUTTON, 20, 300, 300, 360).click().text("수락 대기 중");
        root.add(button);
        List<Integer> actions = clicksOn(button);
        a.clear().app("Call", root);
        Prefs.saveAutoClick(TestApp.app(), true, "수락", "");

        a.service.onAccessibilityEvent(event(CALL_APP));
        idle(400);
        assertTrue("a message that mentions the word is not a button", actions.isEmpty());
    }

    @Test
    public void packageFilterAndSkippedApps() {
        A11y a = new A11y();
        Screen1 screen = callScreen(CALL_APP, "수락");
        a.clear().app("Call", screen.root);
        Prefs.saveAutoClick(TestApp.app(), true, "수락", "com.example.phone");

        a.service.onAccessibilityEvent(event(CALL_APP));
        idle(400);
        assertTrue("an app outside the filter is left alone", screen.actions.isEmpty());

        // An app inside the filter is watched.
        A11y b = new A11y();
        Screen1 phoneScreen = callScreen("com.example.phone", "수락");
        b.clear().app("Phone", phoneScreen.root);
        b.service.onAccessibilityEvent(event("com.example.phone"));
        idle(400);
        assertEquals("an app inside the filter is clicked", 1, phoneScreen.actions.size());

        // DroidPod itself and the system UI are never clicked.
        for (String pkg : new String[] {BridgeService.PACKAGE, "com.android.systemui"}) {
            A11y c = new A11y();
            Screen1 own = callScreen(pkg, "수락");
            c.clear().app("Own", own.root);
            Prefs.saveAutoClick(TestApp.app(), true, "수락", "");
            idle(2000);
            c.service.onAccessibilityEvent(event(pkg));
            idle(400);
            assertTrue(pkg + " is never touched", own.actions.isEmpty());
        }
    }

    @Test
    public void protectedAppIsNeverReadOrTouched() {
        A11y a = new A11y();
        Screen1 screen = callScreen(CALL_APP, "수락");
        a.clear().app("Call", screen.root);
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, CALL_APP).commit();
        Prefs.saveAutoClick(TestApp.app(), true, "수락", "");

        a.service.onAccessibilityEvent(event(CALL_APP));
        idle(400);
        assertTrue("a protected app is left alone", screen.actions.isEmpty());

        // With the guard switched off the same app is watched.
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SENSITIVE_GUARD, false).commit();
        a.service.onAccessibilityEvent(event(CALL_APP));
        idle(400);
        assertEquals("with the guard off it is clicked", 1, screen.actions.size());
    }

    @Test
    public void doesNothingWhileScreenIsOff() {
        A11y a = new A11y();
        Screen1 screen = callScreen(CALL_APP, "수락");
        a.clear().app("Call", screen.root);
        Prefs.saveAutoClick(TestApp.app(), true, "수락", "");
        PowerManager pm = (PowerManager) TestApp.app().getSystemService(Context.POWER_SERVICE);
        shadowOf(pm).setIsInteractive(false);

        a.service.onAccessibilityEvent(event(CALL_APP));
        idle(400);
        assertTrue("nothing is clicked while the screen is off", screen.actions.isEmpty());

        shadowOf(pm).setIsInteractive(true);
        a.service.onAccessibilityEvent(event(CALL_APP));
        idle(400);
        assertEquals("and it clicks once the screen is back on", 1, screen.actions.size());
    }

    // ---- the Settings card

    private static final int AUTO_CLICK_TEXT = 4;
    private static final int AUTO_CLICK_PACKAGE = 5;

    @Test
    public void settingsCard() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
        Transcript log = new Transcript();
        Screen s = Screen.launch(log);
        s.tap("Settings").showAll("Settings, auto-click off");

        s.tap("Continuous auto-click").show("turning it on works with the default word");
        assertTrue(Prefs.autoClickEnabled(TestApp.app()));
        assertEquals("수락", Prefs.autoClickText(TestApp.app()));

        s.type(AUTO_CLICK_TEXT, "  ").tap("Save", 1).show("no word cannot be saved while it is on");

        s.type(AUTO_CLICK_TEXT, " 수락 , 받기 ");
        s.type(AUTO_CLICK_PACKAGE, "not a package");
        s.tap("Save", 1).show("a filter that is not a package is refused");
        assertEquals("수락", Prefs.autoClickText(TestApp.app()));
        assertEquals("", Prefs.autoClickPackage(TestApp.app()));

        s.type(AUTO_CLICK_PACKAGE, " com.example.call , com.example.phone.* ");
        s.tap("Save", 1).show("the words and filter are cleaned and saved");
        assertEquals("수락, 받기", Prefs.autoClickText(TestApp.app()));
        assertEquals("com.example.call, com.example.phone.*", Prefs.autoClickPackage(TestApp.app()));

        s.state("the watcher clicked a button", e -> {
            e.autoClickLastAt = 1_765_500_000_000L;
            e.autoClickLastKeyword = "수락";
            e.autoClickLastOk = true;
        }).show("the last click and its time");
        s.state("the app refused the next click", e -> {
            e.autoClickLastAt = 1_765_500_060_000L;
            e.autoClickLastKeyword = "받기";
            e.autoClickLastOk = false;
        }).show("a refused click");
        s.state("another click went through", e -> {
            e.autoClickLastAt = 1_765_500_120_000L;
            e.autoClickLastKeyword = "받기";
            e.autoClickLastOk = true;
        }).show("a later click");

        s.tap("Continuous auto-click").show("turning it off");
        assertFalse(Prefs.autoClickEnabled(TestApp.app()));

        Golden.check("screen-settings-autoclick", log.text());
    }
}
