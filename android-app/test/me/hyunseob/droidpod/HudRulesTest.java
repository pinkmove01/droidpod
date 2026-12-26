package me.hyunseob.droidpod;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TimeZone;

/** The plain-Java rules of the local HUD relay (port 18480, /hud). */
final class HudRulesTest {
    static void run() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        json();
        http();
        kakaoSummary();
        observedKakaoTree();
        turns();
        noTurnCases();
        labeledScreen();
        zeroMinutesAndMorning();
        arrivalCue();
        clockAndSpeed();
        etaFallback();
        inactiveStates();
        stateTransitions();
        miniBarKeepAlive();
        server();
    }

    private static void json() {
        // The exact document the back-seat tablet (피클티비 버전26) parses.
        Hud.Reading active = new Hud.Reading(true, "12:48", 35, "26km", 0, "right", "43m", 1798254000000L);
        Check.eq("{\"active\":true,\"eta\":\"12:48\",\"remaining_min\":35,\"remaining_distance\":\"26km\","
                        + "\"speed_kmh\":0,\"turn_dir\":\"right\",\"turn_distance\":\"43m\","
                        + "\"updated_at_ms\":1798254000000}",
                Hud.toJson(active), "the active JSON document is exact, in contract key order");
        Hud.Reading off = Hud.inactive(1798250000000L);
        Check.eq("{\"active\":false,\"eta\":null,\"remaining_min\":null,\"remaining_distance\":null,"
                        + "\"speed_kmh\":null,\"turn_dir\":null,\"turn_distance\":null,"
                        + "\"updated_at_ms\":1798250000000}",
                Hud.toJson(off), "the inactive JSON document keeps every key as null");
        Check.eq("{\"active\":false,\"eta\":null,\"remaining_min\":null,\"remaining_distance\":null,"
                        + "\"speed_kmh\":null,\"turn_dir\":null,\"turn_distance\":null,\"updated_at_ms\":0}",
                Hud.toJson(null), "null formats as inactive");
        Hud.Reading straightOnly = new Hud.Reading(true, "10:32", 7, "2.4km", 48, "straight", null, 1L);
        Check.that(Hud.toJson(straightOnly).contains("\"turn_dir\":\"straight\",\"turn_distance\":null,"),
                "a turn without a distance writes turn_distance as null");
        Check.eq(18480, Hud.PORT, "the HUD port");
        Check.eq("/hud", Hud.PATH, "the HUD path");
    }

    private static void http() {
        Hud.Reading active = new Hud.Reading(true, "10:32", 7, "2.4km", 48, "left", "120m", 1798250000000L);
        String json = Hud.toJson(active);
        Hud.Reply ok = Hud.route("GET /hud HTTP/1.1", active);
        Check.eq(200, ok.status, "GET /hud is 200");
        Check.eq(json, ok.body, "GET /hud answers the reading");
        String http = Hud.toHttp(ok, false);
        Check.that(http.startsWith("HTTP/1.1 200 OK\r\n"), "the status line is 200 OK");
        Check.that(http.contains("Content-Type: application/json; charset=utf-8\r\n"), "the content type matches");
        Check.that(http.contains("Content-Length: " + json.getBytes(StandardCharsets.UTF_8).length + "\r\n"),
                "the content length matches the body");
        Check.that(http.endsWith("\r\n\r\n" + json), "the body follows the blank line");

        Check.eq(200, Hud.route("GET /hud?t=1 HTTP/1.1", active).status, "a query string is ignored");
        String head = Hud.toHttp(Hud.route("HEAD /hud HTTP/1.1", active), true);
        Check.that(head.contains("Content-Length: " + json.getBytes(StandardCharsets.UTF_8).length + "\r\n"),
                "HEAD keeps the content length");
        Check.that(head.endsWith("\r\n\r\n"), "HEAD sends no body");
        Check.eq(404, Hud.route("GET /other HTTP/1.1", active).status, "another path is 404");
        Hud.Reply post = Hud.route("POST /hud HTTP/1.1", active);
        Check.eq(405, post.status, "POST is refused");
        Check.that(Hud.toHttp(post, false).contains("Allow: GET, HEAD\r\n"), "405 names the allowed methods");
        Check.eq(400, Hud.route("", active).status, "an empty request line is 400");
        Check.eq(400, Hud.route("GET", active).status, "a request line without a path is 400");
    }

    private static void kakaoSummary() {
        long now = 1798250000000L;
        Hud.Reading r = Hud.read(Arrays.asList("우회전 391m 현동4길 방면", "오후 12:46 3.6km 6분 남음", "48km/h"), now);
        Check.that(r.active, "a Kakao Navi summary line is active");
        Check.eq("12:46", r.eta, "the arrival clock is read as HH:mm");
        Check.eq(6, r.remainingMin, "remaining minutes are read");
        Check.eq("3.6km", r.remainingDistance, "the summary distance is read, not the turn banner's 391m");
        Check.eq(48, r.speedKmh, "the speed is read");
        Check.eq("right", r.turnDir, "the turn banner gives the turn direction");
        Check.eq("391m", r.turnDistance, "the turn banner gives the turn distance, not the trip distance");
        Check.eq(now, r.updatedAtMs, "the reading carries its timestamp");
    }

    /** The accessibility tree droidpod-12 saw on the subphone: View desc="우회전 43m". */
    private static void observedKakaoTree() {
        long now = 1798254000000L;
        Hud.Reading r = Hud.read(Arrays.asList(
                "창원시 마산합포구 현동",
                "시속 0km",
                "출발 0m 현동2천2교 방면",
                "우회전 43m",
                "오후 12:31 26km 35분 남음"), now);
        Check.that(r.active, "the observed KakaoNavi tree is active");
        Check.eq("12:31", r.eta, "the observed tree: eta");
        Check.eq(35, r.remainingMin, "the observed tree: remaining minutes");
        Check.eq("26km", r.remainingDistance, "the observed tree: remaining distance");
        Check.eq(0, r.speedKmh, "the observed tree: speed 0");
        Check.eq("right", r.turnDir, "the observed tree: 우회전 43m is right");
        Check.eq("43m", r.turnDistance, "the observed tree: 43m to the turn");
        String json = Hud.toJson(r);
        Check.eq("{\"active\":true,\"eta\":\"12:31\",\"remaining_min\":35,\"remaining_distance\":\"26km\","
                        + "\"speed_kmh\":0,\"turn_dir\":\"right\",\"turn_distance\":\"43m\","
                        + "\"updated_at_ms\":1798254000000}", json, "the observed tree JSON");
        Check.that(!json.contains("현동"), "no road or place name leaves the phone");
        Check.that(!json.contains("방면"), "no 방면 road sign text leaves the phone");
    }

    private static final String SUMMARY = "오후 12:46 3.6km 6분 남음";

    private static void turns() {
        // Each line with the Kakao summary so the screen is live guidance.
        String[][] cases = {
            {"우회전 43m", "right", "43m"},
            {"좌회전 120m", "left", "120m"},
            {"직진 1.2km", "straight", "1.2km"},
            {"계속 직진 500m", "straight", "500m"},
            {"유턴 80m", "uturn", "80m"},
            {"U턴 80m", "uturn", "80m"},
            {"U-턴 80m", "uturn", "80m"},
            {"약한 좌회전 300m", "slight_left", "300m"},
            {"좌측 방향 300m", "slight_left", "300m"},
            {"왼쪽 방향 300m", "slight_left", "300m"},
            {"약한 우회전 300m", "slight_right", "300m"},
            {"우측 방향 300m", "slight_right", "300m"},
            {"오른쪽 방향 300m", "slight_right", "300m"},
            {"진출 300m", "exit", "300m"},
            {"나들목 300m", "exit", "300m"},
            {"출구 300m", "exit", "300m"},
            {"IC 300m", "exit", "300m"},
            {"우회전 391m 현동4길 방면", "right", "391m"},
            {"목적지 근처", "arrive", null},
            {"목적지 부근 200m", "arrive", "200m"},
            {"목적지 50m", "arrive", "50m"},
            {"도착 50m", "arrive", "50m"},
            {"도착 임박", "arrive", null},
            {"곧 도착 100m", "arrive", "100m"},
        };
        for (String[] c : cases) {
            Hud.Reading r = Hud.read(Arrays.asList(c[0], SUMMARY), 1798250000000L);
            Check.that(r.active, "turn screen is active: " + c[0]);
            Check.eq(c[1], r.turnDir, "turn_dir for: " + c[0]);
            Check.eq(c[2], r.turnDistance, "turn_distance for: " + c[0]);
        }
        // Direction words alone (no distance) still give the arrow.
        Hud.Reading bare = Hud.read(Arrays.asList("우회전", SUMMARY), 1798250000000L);
        Check.eq("right", bare.turnDir, "a bare 우회전 gives the direction");
        Check.eq(null, bare.turnDistance, "a bare 우회전 has no distance");
        // The earliest cue on the line wins; 약한 좌회전 is not plain 좌회전.
        Check.eq("slight_left", Hud.turnDirIn("약한 좌회전 300m"), "약한 좌회전 is slight_left");
        Check.eq("slight_right", Hud.turnDirIn("약한 우회전 300m"), "약한 우회전 is slight_right");
        Check.eq(null, Hud.turnDirIn("창원시 마산합포구 현동"), "a place name is no turn");
        Check.eq(null, Hud.turnDirIn("ICBM 시험"), "IC inside a word is no exit");
    }

    private static void noTurnCases() {
        long now = 1798250000000L;
        // The departure cue is not a turn.
        Hud.Reading dep = Hud.read(Arrays.asList("출발 0m 현동2천2교 방면", SUMMARY), now);
        Check.that(dep.active, "the departure banner screen is still active");
        Check.eq(null, dep.turnDir, "출발 0m … 방면 is not a turn");
        Check.eq(null, dep.turnDistance, "출발 0m gives no turn distance");
        Check.eq("3.6km", dep.remainingDistance, "the trip distance is still the summary 3.6km");

        // A labelled screen with 목적지 / 도착 예정 labels is not an arrival arrow.
        Hud.Reading plain = Hud.read(Arrays.asList("목적지", "창원역", "남은 시간", "23분", "도착 예정 오후 3:20"), now);
        Check.that(plain.active, "the labelled screen is active");
        Check.eq(null, plain.turnDir, "목적지 and 도착 예정 labels give no arrow");
        Check.eq(null, plain.turnDistance, "no turn distance invented");

        // A turn word in passenger or review text is never read.
        Hud.Reading pickup = Hud.read(Arrays.asList("손님 위치로 우회전 100m", "남은 시간", "3분"), now);
        Check.that(!pickup.active, "pick-up guidance is inactive");
        Check.eq(null, pickup.turnDir, "inactive has no turn direction");
        Check.eq(null, pickup.turnDistance, "inactive has no turn distance");
        Check.eq(null, Hud.extractTurn(Collections.singletonList("지난 길안내는 어떠셨나요? 우회전 100m")).dir,
                "a review card is no turn");
        Check.eq(null, Hud.extractTurn(Collections.singletonList("출발 0m 현동2천2교 방면")).dir,
                "extractTurn ignores the departure line");
    }

    private static void labeledScreen() {
        List<String> lines = Arrays.asList("목적지", "창원역", "남은 시간", "23분", "남은 거리", "12.3 km",
                "도착 예정 오후 3:20", "속도 62km/h");
        Hud.Reading r = Hud.read(lines, 1798250000000L);
        Check.that(r.active, "a labelled guidance screen is active");
        Check.eq("15:20", r.eta, "오후 3:20 is 15:20");
        Check.eq(23, r.remainingMin, "remaining minutes from the label");
        Check.eq("12.3km", r.remainingDistance, "the distance is normalised to km");
        Check.eq(62, r.speedKmh, "a 속도 label with km/h reads");
        Check.eq(null, r.turnDir, "a labelled screen without a turn cue has no turn_dir");
        Check.eq(null, r.turnDistance, "a labelled screen without a turn cue has no turn_distance");

        Hud.Reading oneHour = Hud.read(Arrays.asList("남은 시간", "1시간 5분", "남은 거리 12.3km"), 1798250000000L);
        Check.that(oneHour.active, "an hour-plus screen is active");
        Check.eq(65, oneHour.remainingMin, "1시간 5분 is 65 minutes");
        Check.eq("12.3km", oneHour.remainingDistance, "distance on the 남은 거리 line");
    }

    private static void zeroMinutesAndMorning() {
        Hud.Reading r = Hud.read(Collections.singletonList("오전 9:05 300m 0분 남음"), 1798250000000L);
        Check.that(r.active, "0분 남음 is still guidance");
        Check.eq(0, r.remainingMin, "zero minutes is read as 0, not dropped");
        Check.eq("09:05", r.eta, "오전 9:05 is 09:05");
        Check.eq("300m", r.remainingDistance, "a metre distance stays in metres");
    }

    private static void arrivalCue() {
        Hud.Reading r = Hud.read(Arrays.asList("목적지 부근", "창원역", "남은 거리 200m"), 1798250000000L);
        Check.that(r.active, "목적지 부근 is active guidance");
        Check.eq("200m", r.remainingDistance, "the distance during arrival");
        Check.eq(null, r.remainingMin, "no minutes are invented");
        Check.eq(null, r.speedKmh, "no speed is invented");
        Check.eq("arrive", r.turnDir, "목적지 부근 is the arrive arrow");
        Check.eq(null, r.turnDistance, "no turn distance on 목적지 부근");
    }

    private static void clockAndSpeed() {
        Check.eq("00:30", Hud.clockIn("오전 12:30"), "오전 12:30 is 00:30");
        Check.eq("12:05", Hud.clockIn("오후 12:05"), "오후 12:05 stays 12:05");
        Check.eq("13:05", Hud.clockIn("오후 1:05"), "오후 1:05 is 13:05");
        Check.eq("15:20", Hud.clockIn("PM 3:20"), "PM 3:20 is 15:20");
        Check.eq("10:32", Hud.clockIn("10:32"), "a 24-hour clock is kept");
        Check.eq(null, Hud.clockIn("25:99"), "an impossible clock is refused");
        Check.eq(50, Hud.extractSpeed(Collections.singletonList("시속 50")).intValue(), "시속 50 reads");
        Check.eq(37, Hud.extractSpeed(Arrays.asList("현재 속도", "37")).intValue(), "a 속도 label with the value below");
        Check.eq(120, Hud.extractSpeed(Collections.singletonList("120 km/h")).intValue(), "km/h reads");
        Check.eq(null, Hud.extractSpeed(Collections.singletonList("999 km/h")), "an impossible speed is refused");
        Check.eq(null, Hud.extractSpeed(Collections.singletonList("우회전 391m 현동4길 방면")), "a turn banner has no speed");
        Check.eq(null, Hud.extractDistance(Collections.singletonList("48km/h")), "km/h is a speed, not a distance");
        Check.eq("3.6km", Hud.extractDistance(Collections.singletonList("48km/h 3.6km 6분 남음")),
                "the distance on a speed line is still read");
    }

    private static void etaFallback() {
        long now = 1798246800000L; // 2026-12-26 01:00:00 UTC
        Hud.Reading r = Hud.read(Arrays.asList("남은 시간", "23분", "남은 거리", "12.3 km"), now);
        Check.that(r.active, "a screen without a clock is active");
        Check.eq("01:23", r.eta, "the arrival clock falls back to now plus remaining minutes");
        Check.eq("12.3km", r.remainingDistance, "distance from label and value lines");
    }

    private static void inactiveStates() {
        long now = 1798250000000L;
        String[][] off = {
            {},
            {"카카오내비", "목적지를 검색하세요"},
            {"최근 목적지", "닫기", "4분"},
            {"손님 위치로 이동", "출발지", "창원시 의창구", "남은 시간", "3분"},
            {"지난 길안내는 어떠셨나요?", "함주공원", "12.25(금)・15:27 출발・26km", "별로예요", "좋아요", "닫기"},
            {"함주공원 | 경남 함안군 가야읍 함안대로 619-1 | 25km・31분 소요 | 이번 길안내는 어떠셨나요?", "저장"},
        };
        for (String[] lines : off) {
            Hud.Reading r = Hud.read(Arrays.asList(lines), now);
            Check.that(!r.active, "not a trip: " + Arrays.toString(lines));
            Check.eq(null, r.eta, "inactive has no eta: " + Arrays.toString(lines));
            Check.eq(null, r.remainingMin, "inactive has no minutes: " + Arrays.toString(lines));
            Check.eq(null, r.remainingDistance, "inactive has no distance: " + Arrays.toString(lines));
            Check.eq(null, r.speedKmh, "inactive has no speed: " + Arrays.toString(lines));
            Check.eq(null, r.turnDir, "inactive has no turn direction: " + Arrays.toString(lines));
            Check.eq(null, r.turnDistance, "inactive has no turn distance: " + Arrays.toString(lines));
            Check.eq(now, r.updatedAtMs, "inactive carries its timestamp");
        }
    }

    private static void stateTransitions() {
        Hud.reset();
        Check.that(!Hud.current().active, "the relay starts inactive");
        Hud.Reading a = new Hud.Reading(true, "10:32", 7, "2.4km", 48, "right", "43m", 100L);
        Hud.publish(a);
        Check.eq(a, Hud.current(), "publishing an active reading replaces it");
        Hud.Reading fresh = Hud.current().refreshed(150L);
        Check.eq(150L, fresh.updatedAtMs, "refreshed restamps the time");
        Check.eq("right", fresh.turnDir, "refreshed keeps turn_dir");
        Check.eq("43m", fresh.turnDistance, "refreshed keeps turn_distance");
        Check.eq("2.4km", fresh.remainingDistance, "refreshed keeps the other fields");
        Hud.publish(fresh);
        Hud.publish(Hud.inactive(200L));
        Check.that(!Hud.current().active, "publishing an inactive reading turns it off");
        Check.eq(200L, Hud.current().updatedAtMs, "the inactive reading carries the new time");
        Hud.publish(null);
        Check.eq(200L, Hud.current().updatedAtMs, "a null reading changes nothing");
        Hud.reset();
        Check.eq(0L, Hud.current().updatedAtMs, "reset clears the reading");
    }

    /** The mini-bar Kakao Navi shrinks to while still guiding: only "출발 0m" and "↱ 43m". */
    private static void miniBarKeepAlive() {
        long now = 1798250000000L;

        // The mini-bar's own turn line: an arrow glyph and the distance, nothing else.
        String[][] miniTurns = {
            {"↱ 120m", "right", "120m"},
            {"↰ 80m", "left", "80m"},
            {"↑ 300m", "straight", "300m"},
            {"↖ 200m", "slight_left", "200m"},
            {"↗ 200m", "slight_right", "200m"},
            {"↩ 50m", "uturn", "50m"},
            {"→ 1.2km", "right", "1.2km"},
            {"← 300m", "left", "300m"},
            {"⬆ 400m", "straight", "400m"},
            {"우회전 120m", "right", "120m"},
        };
        for (String[] c : miniTurns) {
            Hud.Turn t = Hud.extractMiniBarTurn(Arrays.asList("출발 0m", c[0]));
            Check.eq(c[1], t.dir, "mini-bar turn_dir for: " + c[0]);
            Check.eq(c[2], t.distance, "mini-bar turn_distance for: " + c[0]);
        }
        // Arrow and distance on separate nodes are paired.
        Hud.Turn split = Hud.extractMiniBarTurn(Arrays.asList("출발 0m", "↱", "120m"));
        Check.eq("right", split.dir, "a mini-bar arrow node gives the direction");
        Check.eq("120m", split.distance, "the distance node beside the arrow is paired");
        Hud.Turn glyphOnly = Hud.extractMiniBarTurn(Collections.singletonList("↱"));
        Check.eq("right", glyphOnly.dir, "a bare arrow still gives the direction");
        Check.eq(null, glyphOnly.distance, "a bare arrow has no distance");

        // The mini-bar has no turn to show: the caller keeps the last known turn.
        Check.eq(null, Hud.extractMiniBarTurn(Arrays.asList("출발 0m")).dir,
                "출발 0m alone is not a turn");
        Check.eq(null, Hud.extractMiniBarTurn(Arrays.asList("출발 0m 현동2천2교 방면")).dir,
                "the departure banner is not a turn");
        Check.eq(null, Hud.extractMiniBarTurn(Collections.<String>emptyList()).dir,
                "an empty mini-bar gives no turn");
        Check.eq(null, Hud.extractMiniBarTurn(Collections.singletonList("120m")).dir,
                "a distance with no arrow gives no turn");

        // While the "길안내 주행 중" notification is up, the last full-screen reading is kept.
        Hud.Reading last = new Hud.Reading(true, "12:31", 35, "26km", 0, "left", "43m", 100L);
        Hud.Turn mini = Hud.extractMiniBarTurn(Arrays.asList("출발 0m", "↱ 120m"));
        Hud.Reading kept = Hud.keepAlive(last, true, mini, now);
        Check.that(kept != null && kept.active, "the reading stays active while the notification is up");
        Check.eq("12:31", kept.eta, "keepAlive keeps eta");
        Check.eq(35, kept.remainingMin, "keepAlive keeps remaining_min");
        Check.eq("26km", kept.remainingDistance, "keepAlive keeps remaining_distance");
        Check.eq(0, kept.speedKmh, "keepAlive keeps speed_kmh");
        Check.eq("right", kept.turnDir, "keepAlive takes the turn_dir from the mini-bar");
        Check.eq("120m", kept.turnDistance, "keepAlive takes the turn_distance from the mini-bar");
        Check.eq(now, kept.updatedAtMs, "keepAlive stamps updated_at_ms fresh");
        Check.eq("{\"active\":true,\"eta\":\"12:31\",\"remaining_min\":35,\"remaining_distance\":\"26km\","
                        + "\"speed_kmh\":0,\"turn_dir\":\"right\",\"turn_distance\":\"120m\","
                        + "\"updated_at_ms\":1798250000000}", Hud.toJson(kept),
                "the kept reading has the same JSON contract, in contract key order");

        // A mini-bar with no readable turn keeps the last known turn cleanly.
        Hud.Reading keptTurn = Hud.keepAlive(last, true, null, now);
        Check.eq("left", keptTurn.turnDir, "no mini-bar turn keeps the last turn_dir");
        Check.eq("43m", keptTurn.turnDistance, "no mini-bar turn keeps the last turn_distance");
        Check.eq("left", Hud.keepAlive(last, true, Hud.extractMiniBarTurn(Collections.singletonList("출발 0m")), now).turnDir,
                "a mini-bar without a turn keeps the last direction");
        Check.eq(now, keptTurn.updatedAtMs, "the kept reading is re-stamped even without a turn");

        // Without the notification, or without an active reading, nothing is kept.
        Check.eq(null, Hud.keepAlive(last, false, mini, now),
                "no navigation notification keeps nothing");
        Check.eq(null, Hud.keepAlive(Hud.inactive(100L), true, mini, now),
                "an inactive reading is not kept alive");
        Check.eq(null, Hud.keepAlive(null, true, mini, now), "a null reading is not kept alive");

        // The navigation notification wording that keeps it alive is Kakao Navi's own.
        Check.that(Announcement.looksLikeActiveGuidance(
                        Arrays.asList("길안내 주행 중", "빠르고 즐거운 운전, 카카오내비")),
                "길안내 주행 중 is an active navigation notification");
        Check.that(!Announcement.looksLikeActiveGuidance(
                        Arrays.asList("안전운전 주행 중", "빠르고 즐거운 운전, 카카오내비")),
                "안전운전 주행 중 does not keep the HUD alive");
        Check.that(!Announcement.looksLikeActiveGuidance(Collections.<String>emptyList()),
                "an empty notification list is not active guidance");
    }

    private static void server() throws RuntimeException {
        Hud.reset();
        HudServer server = new HudServer(0, Hud::current);
        Check.that(server.start(), "the server binds a free port");
        try {
            int port = server.boundPort();
            Check.that(port > 0, "the bound port is known");
            Hud.Reading active = new Hud.Reading(true, "10:32", 7, "2.4km", 48, "left", "120m", 1798250000000L);
            Hud.publish(active);
            String[] ok = get(port, "GET /hud HTTP/1.1\r\nHost: phone\r\n\r\n");
            Check.that(ok[0].startsWith("HTTP/1.1 200 OK"), "GET /hud answers 200: " + ok[0]);
            Check.that(ok[0].contains("Content-Type: application/json; charset=utf-8"), "the content type header");
            Check.eq(Hud.toJson(active), ok[1], "the body is the active reading");
            Check.that(ok[1].contains("\"turn_dir\":\"left\",\"turn_distance\":\"120m\""),
                    "the socket serves turn_dir and turn_distance: " + ok[1]);

            Hud.publish(Hud.inactive(1798250001000L));
            String[] off = get(port, "GET /hud HTTP/1.1\r\nHost: phone\r\n\r\n");
            Check.eq(Hud.toJson(Hud.inactive(1798250001000L)), off[1], "the server serves the new inactive reading");

            String[] missing = get(port, "GET /secret HTTP/1.1\r\nHost: phone\r\n\r\n");
            Check.that(missing[0].startsWith("HTTP/1.1 404"), "another path is 404: " + missing[0]);
            String[] post = get(port, "POST /hud HTTP/1.1\r\nHost: phone\r\nContent-Length: 0\r\n\r\n");
            Check.that(post[0].startsWith("HTTP/1.1 405"), "POST is 405: " + post[0]);
            String[] head = get(port, "HEAD /hud HTTP/1.1\r\nHost: phone\r\n\r\n");
            Check.that(head[0].startsWith("HTTP/1.1 200 OK"), "HEAD /hud is 200");
            Check.eq("", head[1], "HEAD has no body");
        } finally {
            server.stop();
        }
        Check.that(!server.isRunning(), "the server stops");
        Check.that(!server.isBound(), "the listening socket is closed after stop");
    }

    /** One request on a new connection; returns [head, body]. */
    private static String[] get(int port, String request) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 3000);
            s.setSoTimeout(3000);
            OutputStream out = s.getOutputStream();
            out.write(request.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[1024];
            int n;
            while ((n = in.read(chunk)) != -1) buf.write(chunk, 0, n);
            String all = new String(buf.toByteArray(), StandardCharsets.UTF_8);
            int split = all.indexOf("\r\n\r\n");
            if (split < 0) return new String[]{all, ""};
            return new String[]{all.substring(0, split), all.substring(split + 4)};
        } catch (Exception e) {
            return new String[]{"FAILED " + e, ""};
        }
    }
}
