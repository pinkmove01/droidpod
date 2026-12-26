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
        labeledScreen();
        zeroMinutesAndMorning();
        arrivalCue();
        clockAndSpeed();
        etaFallback();
        inactiveStates();
        stateTransitions();
        server();
    }

    private static void json() {
        Hud.Reading active = new Hud.Reading(true, "10:32", 7, "2.4km", 48, 1798250000000L);
        Check.eq("{\"active\":true,\"eta\":\"10:32\",\"remaining_min\":7,\"remaining_distance\":\"2.4km\","
                        + "\"speed_kmh\":48,\"updated_at_ms\":1798250000000}",
                Hud.toJson(active), "the active JSON document is exact");
        Hud.Reading off = Hud.inactive(1798250000000L);
        Check.eq("{\"active\":false,\"eta\":null,\"remaining_min\":null,\"remaining_distance\":null,"
                        + "\"speed_kmh\":null,\"updated_at_ms\":1798250000000}",
                Hud.toJson(off), "the inactive JSON document keeps every key as null");
        Check.eq("{\"active\":false,\"eta\":null,\"remaining_min\":null,\"remaining_distance\":null,"
                        + "\"speed_kmh\":null,\"updated_at_ms\":0}", Hud.toJson(null), "null formats as inactive");
        Check.eq(18480, Hud.PORT, "the HUD port");
        Check.eq("/hud", Hud.PATH, "the HUD path");
    }

    private static void http() {
        Hud.Reading active = new Hud.Reading(true, "10:32", 7, "2.4km", 48, 1798250000000L);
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
        Check.eq(now, r.updatedAtMs, "the reading carries its timestamp");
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
            Check.eq(now, r.updatedAtMs, "inactive carries its timestamp");
        }
    }

    private static void stateTransitions() {
        Hud.reset();
        Check.that(!Hud.current().active, "the relay starts inactive");
        Hud.Reading a = new Hud.Reading(true, "10:32", 7, "2.4km", 48, 100L);
        Hud.publish(a);
        Check.eq(a, Hud.current(), "publishing an active reading replaces it");
        Hud.publish(Hud.inactive(200L));
        Check.that(!Hud.current().active, "publishing an inactive reading turns it off");
        Check.eq(200L, Hud.current().updatedAtMs, "the inactive reading carries the new time");
        Hud.publish(null);
        Check.eq(200L, Hud.current().updatedAtMs, "a null reading changes nothing");
        Hud.reset();
        Check.eq(0L, Hud.current().updatedAtMs, "reset clears the reading");
    }

    private static void server() throws RuntimeException {
        Hud.reset();
        HudServer server = new HudServer(0, Hud::current);
        Check.that(server.start(), "the server binds a free port");
        try {
            int port = server.boundPort();
            Check.that(port > 0, "the bound port is known");
            Hud.Reading active = new Hud.Reading(true, "10:32", 7, "2.4km", 48, 1798250000000L);
            Hud.publish(active);
            String[] ok = get(port, "GET /hud HTTP/1.1\r\nHost: phone\r\n\r\n");
            Check.that(ok[0].startsWith("HTTP/1.1 200 OK"), "GET /hud answers 200: " + ok[0]);
            Check.that(ok[0].contains("Content-Type: application/json; charset=utf-8"), "the content type header");
            Check.eq(Hud.toJson(active), ok[1], "the body is the active reading");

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
