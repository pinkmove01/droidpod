package me.hyunseob.droidpod;

import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The local read-only HUD relay for the back-seat tablet: what the navigation
 * screen says, as a tiny JSON document served on port 18480 at {@code /hud}.
 *
 * <p>Only the numeric navigation facts leave the phone: whether guidance is
 * running, the arrival clock (HH:mm), remaining minutes, remaining distance,
 * speed, the next turn (a fixed direction word and its distance) and when the
 * reading was taken. No destination name, road name, passenger detail or
 * coordinate is ever put in the document.
 *
 * <p>When Kakao Navi is minimized to its mini-bar while it is still guiding,
 * the mini-bar shows only the next turn ("↱ 43m") and never the arrival clock,
 * remaining time or distance. While its "길안내 주행 중" notification is still
 * up, {@link #keepAlive} keeps serving the last full-screen reading (freshly
 * stamped) with the turn taken live from the mini-bar.
 *
 * <p>Nothing here touches Android, so the plain-JVM tests cover the parsing,
 * the JSON and the HTTP reply directly. The screen walking is in
 * {@link PhoneAccessibilityService} and the socket is in {@link HudServer}.
 */
final class Hud {
    private Hud() {
    }

    static final int PORT = 18480;
    static final String PATH = "/hud";
    static final String CONTENT_TYPE = "application/json; charset=utf-8";
    static final int MAX_SPEED_KMH = 300;
    static final int MAX_REMAINING_MINUTES = 24 * 60;

    // The fixed turn_dir words the tablet draws an arrow from. Only these leave the phone.
    static final String TURN_LEFT = "left";
    static final String TURN_RIGHT = "right";
    static final String TURN_SLIGHT_LEFT = "slight_left";
    static final String TURN_SLIGHT_RIGHT = "slight_right";
    static final String TURN_STRAIGHT = "straight";
    static final String TURN_UTURN = "uturn";
    static final String TURN_EXIT = "exit";
    static final String TURN_ARRIVE = "arrive";

    /** One reading of the navigation screen, frozen so any thread can serve it. */
    static final class Reading {
        final boolean active;
        /** Arrival clock "HH:mm", or null when none could be read. */
        final String eta;
        final Integer remainingMin;
        /** e.g. "2.4km" or "300m", or null. */
        final String remainingDistance;
        final Integer speedKmh;
        /** One of the TURN_* words, or null when no turn cue was on the screen. */
        final String turnDir;
        /** Distance to the next turn, e.g. "43m" or "1.2km", or null. */
        final String turnDistance;
        /** Wall clock when this reading was taken (ms since epoch). */
        final long updatedAtMs;

        Reading(boolean active, String eta, Integer remainingMin, String remainingDistance,
                Integer speedKmh, String turnDir, String turnDistance, long updatedAtMs) {
            this.active = active;
            this.eta = eta;
            this.remainingMin = remainingMin;
            this.remainingDistance = remainingDistance;
            this.speedKmh = speedKmh;
            this.turnDir = turnDir;
            this.turnDistance = turnDistance;
            this.updatedAtMs = updatedAtMs;
        }

        /** The same reading stamped with a new time. */
        Reading refreshed(long nowWallMs) {
            return new Reading(active, eta, remainingMin, remainingDistance, speedKmh,
                    turnDir, turnDistance, nowWallMs);
        }

        /**
         * The same reading kept alive while Kakao Navi is minimized to its
         * mini-bar: freshly stamped, with the mini-bar's turn when it shows one
         * and the last known turn otherwise.
         */
        Reading keptAlive(long nowWallMs, Turn miniBarTurn) {
            if (miniBarTurn != null && miniBarTurn.dir != null) {
                return new Reading(active, eta, remainingMin, remainingDistance, speedKmh,
                        miniBarTurn.dir, miniBarTurn.distance, nowWallMs);
            }
            return refreshed(nowWallMs);
        }
    }

    /**
     * What the relay serves while Kakao Navi is minimized to its mini-bar: the
     * last full-screen reading, re-stamped now so the tablet does not mark it
     * stale, with the mini-bar's next turn when it shows one. Null when the
     * navigation notification is gone or there was no active reading to keep.
     */
    static Reading keepAlive(Reading last, boolean navNotificationActive, Turn miniBarTurn, long nowWallMs) {
        if (last == null || !last.active || !navNotificationActive) return null;
        return last.keptAlive(nowWallMs, miniBarTurn);
    }

    private static final Reading EMPTY =
            new Reading(false, null, null, null, null, null, null, 0L);
    private static final AtomicReference<Reading> CURRENT = new AtomicReference<>(EMPTY);

    /** What the HUD server serves now. */
    static Reading current() {
        return CURRENT.get();
    }

    /** Replaces the reading the server serves. */
    static void publish(Reading reading) {
        if (reading != null) CURRENT.set(reading);
    }

    /** Back to the unset, inactive reading (tests). */
    static void reset() {
        CURRENT.set(EMPTY);
    }

    static Reading inactive(long nowWallMs) {
        return new Reading(false, null, null, null, null, null, null, nowWallMs);
    }

    // ---------------------------------------------------------------- parsing

    /** A distance; excluded before a slash so the "48km" inside "48km/h" is never a distance. */
    private static final Pattern DISTANCE_TOKEN = Pattern.compile(
            "(\\d+(?:\\.\\d+)?)\\s*(km|KM|Km|킬로미터|킬로|m|미터)(?![A-Za-z가-힣/])");
    private static final Pattern CLOCK_TOKEN = Pattern.compile(
            "(오전|오후|AM|PM|am|pm)?\\s*(\\d{1,2}):(\\d{2})");
    private static final Pattern MINUTES_TOKEN = Pattern.compile("(\\d{1,3})\\s*분");
    private static final Pattern SPEED_KMH = Pattern.compile(
            "(\\d{1,3})\\s*(?:km\\s*/\\s*(?:h|hr|hour)|킬로미터\\s*/\\s*시|킬로\\s*/\\s*시)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SPEED_SISI = Pattern.compile("시속\\s*(\\d{1,3})");
    private static final Pattern SPEED_LABEL = Pattern.compile("속도\\s*[:：]?\\s*(\\d{1,3})");
    private static final Pattern PURE_SPEED = Pattern.compile(
            "^\\s*(\\d{1,3})\\s*(?:km\\s*/\\s*h)?\\s*$", Pattern.CASE_INSENSITIVE);

    /**
     * Reads the navigation screen text into a HUD reading. Inactive when the
     * screen is not giving guidance to a destination: pick-up guidance, a
     * button or review card, the search home or steering-only text.
     */
    static Reading read(List<String> rawTexts, long nowWallMs) {
        List<String> lines = Announcement.lines(rawTexts);
        if (lines.isEmpty()) return inactive(nowWallMs);
        Announcement.Trip trip = Announcement.analyze(lines);
        if (!trip.guidance || trip.pickup) return inactive(nowWallMs);
        Integer remainingMin = remainingMinutes(lines, trip);
        String remainingDistance = extractDistance(lines);
        Integer speed = extractSpeed(lines);
        String eta = extractEtaClock(lines, nowWallMs, remainingMin);
        Turn turn = extractTurn(lines);
        return new Reading(true, eta, remainingMin, remainingDistance, speed,
                turn.dir, turn.distance, nowWallMs);
    }

    /** A turn banner ("우회전 391m 현동4길 방면"), pick-up wording or a review card is never read. */
    private static boolean skipLine(String line) {
        if (line == null) return true;
        String s = line.trim();
        if (s.isEmpty()) return true;
        if (s.contains("방면")) return true;
        if (s.contains("손님") || s.contains("승객")) return true;
        if (s.contains("출발지") || s.contains("픽업")) return true;
        if (s.contains("어떠셨") || s.contains("어땠나요")) return true;
        if (s.contains("소요") || s.contains("출발・") || s.contains("출발·")) return true;
        return false;
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static Integer remainingMinutes(List<String> lines, Announcement.Trip trip) {
        if (trip.eta != null) {
            int m = Announcement.etaMinutes(trip.eta);
            if (m >= 0) return m;
        }
        // "0분 남음" is refused by the announcement formatter (it would speak
        // "0분"), so read a zero remaining time here directly.
        for (String line : lines) {
            if (skipLine(line)) continue;
            if (!(line.contains("남음") || line.contains("남은"))) continue;
            Matcher mm = MINUTES_TOKEN.matcher(line);
            if (!mm.find()) continue;
            int m = parseInt(mm.group(1));
            if (m >= 0 && m <= MAX_REMAINING_MINUTES) return m;
        }
        return null;
    }

    private static String distanceIn(String line) {
        Matcher m = DISTANCE_TOKEN.matcher(line);
        if (!m.find()) return null;
        String unit = m.group(2);
        boolean km = unit.startsWith("k") || unit.startsWith("K") || unit.startsWith("킬");
        return m.group(1) + (km ? "km" : "m");
    }

    /** Remaining distance as "2.4km" or "300m", or null. Turn-banner distances are ignored. */
    static String extractDistance(List<String> rawLines) {
        List<String> lines = Announcement.lines(rawLines);
        // 1) "남은 거리" label, value on the same line or the next one.
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (skipLine(line)) continue;
            if (!(line.contains("남은 거리") || line.contains("남은거리"))) continue;
            String d = distanceIn(line);
            if (d != null) return d;
            if (i + 1 < lines.size() && !skipLine(lines.get(i + 1))) {
                d = distanceIn(lines.get(i + 1));
                if (d != null) return d;
            }
        }
        // 2) Kakao Navi's summary line: "오후 12:46 3.6km 6분 남음".
        for (String line : lines) {
            if (skipLine(line)) continue;
            if (line.contains("남음") || line.contains("남은")) {
                String d = distanceIn(line);
                if (d != null) return d;
            }
        }
        // 3) A line mentioning arrival with a distance.
        for (String line : lines) {
            if (skipLine(line)) continue;
            if (line.contains("도착")) {
                String d = distanceIn(line);
                if (d != null) return d;
            }
        }
        // 4) A distance beside a remaining time.
        for (String line : lines) {
            if (skipLine(line)) continue;
            if (line.contains("분")) {
                String d = distanceIn(line);
                if (d != null) return d;
            }
        }
        return null;
    }

    /** The first clock on the line as 24-hour "HH:mm", honouring 오전/오후, or null. */
    static String clockIn(String line) {
        if (line == null) return null;
        Matcher m = CLOCK_TOKEN.matcher(line);
        while (m.find()) {
            String ampm = m.group(1);
            int h = parseInt(m.group(2));
            int min = parseInt(m.group(3));
            if (h < 0 || min < 0 || min > 59) continue;
            if (ampm == null) {
                if (h > 23) continue;
            } else {
                if (h < 1 || h > 12) continue;
                boolean pm = ampm.equals("오후") || ampm.equalsIgnoreCase("pm");
                if (pm) {
                    if (h < 12) h += 12;
                } else if (h == 12) {
                    h = 0;
                }
            }
            return String.format(Locale.US, "%02d:%02d", h, min);
        }
        return null;
    }

    private static String clockAfter(long nowWallMs, int minutes) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(nowWallMs);
        c.add(Calendar.MINUTE, minutes);
        return String.format(Locale.US, "%02d:%02d",
                c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
    }

    /**
     * Arrival clock "HH:mm": a clock beside "도착", else the clock on the
     * "… 남음" summary line, else the current time plus the remaining minutes.
     */
    static String extractEtaClock(List<String> rawLines, long nowWallMs, Integer remainingMin) {
        List<String> lines = Announcement.lines(rawLines);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (skipLine(line) || !line.contains("도착")) continue;
            String t = clockIn(line);
            if (t != null) return t;
            if (i + 1 < lines.size() && !skipLine(lines.get(i + 1))) {
                t = clockIn(lines.get(i + 1));
                if (t != null) return t;
            }
        }
        for (String line : lines) {
            if (skipLine(line)) continue;
            if (line.contains("남음") || line.contains("남은")) {
                String t = clockIn(line);
                if (t != null) return t;
            }
        }
        if (remainingMin != null && remainingMin >= 0 && remainingMin <= MAX_REMAINING_MINUTES) {
            return clockAfter(nowWallMs, remainingMin);
        }
        return null;
    }

    private static Integer parseSpeed(String digits) {
        int v = parseInt(digits);
        return v >= 0 && v <= MAX_SPEED_KMH ? Integer.valueOf(v) : null;
    }

    /** Speed in km/h from "48km/h", "시속 48" or a "속도" label, or null. */
    static Integer extractSpeed(List<String> rawLines) {
        List<String> lines = Announcement.lines(rawLines);
        for (String line : lines) {
            if (skipLine(line)) continue;
            Matcher m = SPEED_KMH.matcher(line);
            if (!m.find()) continue;
            Integer v = parseSpeed(m.group(1));
            if (v != null) return v;
        }
        for (String line : lines) {
            if (skipLine(line)) continue;
            Matcher s = SPEED_SISI.matcher(line);
            if (s.find()) {
                Integer v = parseSpeed(s.group(1));
                if (v != null) return v;
            }
            Matcher l = SPEED_LABEL.matcher(line);
            if (l.find()) {
                Integer v = parseSpeed(l.group(1));
                if (v != null) return v;
            }
        }
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (skipLine(line) || !line.contains("속도")) continue;
            if (i + 1 >= lines.size()) continue;
            Matcher n = PURE_SPEED.matcher(lines.get(i + 1));
            if (!n.matches()) continue;
            Integer v = parseSpeed(n.group(1));
            if (v != null) return v;
        }
        return null;
    }

    // ---------------------------------------------------------------- turn arrow

    /** The next turn on the guidance screen: a fixed direction word and its distance. */
    static final class Turn {
        final String dir;
        final String distance;

        Turn(String dir, String distance) {
            this.dir = dir;
            this.distance = distance;
        }
    }

    private static final Turn NO_TURN = new Turn(null, null);

    /** "약한 좌회전", "좌측 방향", "왼쪽 방향" — a gentle left, never the plain 좌회전. */
    private static final Pattern CUE_SLIGHT_LEFT = Pattern.compile("약한\\s*좌회전|좌측\\s*방향|왼쪽\\s*방향");
    /** "약한 우회전", "우측 방향", "오른쪽 방향". */
    private static final Pattern CUE_SLIGHT_RIGHT = Pattern.compile("약한\\s*우회전|우측\\s*방향|오른쪽\\s*방향");
    /** "유턴", "U턴", "U-턴". */
    private static final Pattern CUE_UTURN = Pattern.compile("유턴|U\\s*[-·]?\\s*턴", Pattern.CASE_INSENSITIVE);
    private static final Pattern CUE_LEFT = Pattern.compile("좌회전");
    private static final Pattern CUE_RIGHT = Pattern.compile("우회전");
    private static final Pattern CUE_STRAIGHT = Pattern.compile("직진");
    /** "진출", "나들목", "출구", and the standalone Latin "IC" (not inside another word). */
    private static final Pattern CUE_EXIT = Pattern.compile("진출|나들목|출구|(?<![A-Za-z])IC(?![A-Za-z])");

    /**
     * Arrow glyphs the minimized mini-bar draws beside the distance instead of
     * a word: "↱ 43m". ↰ ↱ are the turn arrows, ↖ ↗ the gentle ones, ↩ ↪ U-turn.
     */
    private static final Pattern CUE_ARROW_SLIGHT_LEFT = Pattern.compile("↖");
    private static final Pattern CUE_ARROW_SLIGHT_RIGHT = Pattern.compile("↗");
    private static final Pattern CUE_ARROW_UTURN = Pattern.compile("[↩↪]");
    private static final Pattern CUE_ARROW_LEFT = Pattern.compile("[↰←⬅]");
    private static final Pattern CUE_ARROW_RIGHT = Pattern.compile("[↱→➡]");
    private static final Pattern CUE_ARROW_STRAIGHT = Pattern.compile("[↑⬆]");

    private static final Pattern[] TURN_CUE_PATTERNS = {
        CUE_SLIGHT_LEFT, CUE_SLIGHT_RIGHT, CUE_UTURN, CUE_LEFT, CUE_RIGHT, CUE_STRAIGHT, CUE_EXIT,
        CUE_ARROW_SLIGHT_LEFT, CUE_ARROW_SLIGHT_RIGHT, CUE_ARROW_UTURN,
        CUE_ARROW_LEFT, CUE_ARROW_RIGHT, CUE_ARROW_STRAIGHT
    };
    private static final String[] TURN_CUE_DIRS = {
        TURN_SLIGHT_LEFT, TURN_SLIGHT_RIGHT, TURN_UTURN, TURN_LEFT, TURN_RIGHT, TURN_STRAIGHT, TURN_EXIT,
        TURN_SLIGHT_LEFT, TURN_SLIGHT_RIGHT, TURN_UTURN,
        TURN_LEFT, TURN_RIGHT, TURN_STRAIGHT
    };

    /** Wording that only shows when the destination is right ahead. */
    private static final String[] ARRIVE_CUES = {
        "목적지 부근", "목적지 근처", "목적지에 도착", "목적지 도착", "목적지까지 얼마",
        "도착지 부근", "도착지 근처", "도착지에 도착", "곧 도착", "곧 목적지",
        "잠시 후 도착", "도착 임박", "도착임박", "도착했습니다"
    };
    /** "도착 50m" / "목적지까지 100m": an arrival countdown with its own distance. */
    private static final Pattern ARRIVE_DISTANCE_LINE = Pattern.compile(
            "^(?:목적지|도착지|도착)(?:\\s*까지)?\\s*\\d+(?:\\.\\d+)?\\s*(?:km|KM|Km|킬로미터|킬로|m|미터)"
                    + "(?:\\s*(?:앞|전|남음|남은 거리))?\\s*$");

    /**
     * A line that is never a turn instruction: the departure cue
     * ("출발 0m 현동2천2교 방면"), passenger text or a past-trip card.
     */
    private static boolean skipTurnLine(String line) {
        if (line == null) return true;
        String s = line.trim();
        if (s.isEmpty()) return true;
        if (s.startsWith("출발")) return true;
        if (s.contains("손님") || s.contains("승객")) return true;
        if (s.contains("출발지") || s.contains("픽업")) return true;
        if (s.contains("어떠셨") || s.contains("어땠나요")) return true;
        if (s.contains("소요")) return true;
        return false;
    }

    /** The turn direction named in one line, or null. */
    static String turnDirIn(String line) {
        if (line == null) return null;
        String bestDir = null;
        int bestAt = Integer.MAX_VALUE;
        for (int i = 0; i < TURN_CUE_PATTERNS.length; i++) {
            Matcher m = TURN_CUE_PATTERNS[i].matcher(line);
            if (!m.find()) continue;
            int at = m.start();
            // The earliest cue on the line wins; at the same place the table order does
            // (so "약한 좌회전" is slight_left, not the plain 좌회전 inside it).
            if (at < bestAt) {
                bestAt = at;
                bestDir = TURN_CUE_DIRS[i];
            }
        }
        if (bestDir != null) return bestDir;
        for (String w : ARRIVE_CUES) {
            if (line.contains(w)) return TURN_ARRIVE;
        }
        if (ARRIVE_DISTANCE_LINE.matcher(line.trim()).matches()) return TURN_ARRIVE;
        return null;
    }

    /**
     * The next turn from the guidance screen: direction (one of the TURN_* words)
     * and its distance ("43m", "1.2km") or null. Reads the turn cue line
     * ("우회전 43m", or a road sign "우회전 391m 현동4길 방면" — only the direction
     * and distance are kept, never the road name). The departure line
     * ("출발 0m 현동2천2교 방면") is not a turn.
     */
    static Turn extractTurn(List<String> rawLines) {
        List<String> lines = Announcement.lines(rawLines);
        for (String line : lines) {
            if (skipTurnLine(line)) continue;
            String dir = turnDirIn(line);
            if (dir == null) continue;
            return new Turn(dir, distanceIn(line));
        }
        return NO_TURN;
    }

    /** A line that holds only a distance, like the "43m" beside the mini-bar's arrow. */
    private static final Pattern PURE_DISTANCE_LINE = Pattern.compile(
            "^\\s*\\d+(?:\\.\\d+)?\\s*(?:km|KM|Km|킬로미터|킬로|m|미터)\\s*$");

    /**
     * The next turn read from Kakao Navi's minimized mini-bar. It shows only
     * the next turn ("출발 0m" and "↱ 43m"), never the arrival clock, remaining
     * time or remaining distance. The same rules as {@link #extractTurn} apply;
     * when the arrow and its distance sit on separate lines they are paired.
     */
    static Turn extractMiniBarTurn(List<String> rawLines) {
        List<String> lines = Announcement.lines(rawLines);
        Turn t = extractTurn(lines);
        if (t.dir == null) return NO_TURN;
        if (t.distance != null) return t;
        for (String line : lines) {
            if (skipTurnLine(line)) continue;
            if (PURE_DISTANCE_LINE.matcher(line).matches()) {
                return new Turn(t.dir, distanceIn(line));
            }
        }
        return t;
    }

    // ---------------------------------------------------------------- JSON & HTTP

    /** The exact document the tablet parses. Nulls are written out, never omitted. */
    static String toJson(Reading r) {
        Reading x = r == null ? EMPTY : r;
        StringBuilder sb = new StringBuilder(128);
        sb.append("{\"active\":").append(x.active ? "true" : "false");
        sb.append(",\"eta\":").append(x.eta == null ? "null" : quote(x.eta));
        sb.append(",\"remaining_min\":").append(x.remainingMin == null ? "null" : x.remainingMin.toString());
        sb.append(",\"remaining_distance\":")
                .append(x.remainingDistance == null ? "null" : quote(x.remainingDistance));
        sb.append(",\"speed_kmh\":").append(x.speedKmh == null ? "null" : x.speedKmh.toString());
        sb.append(",\"turn_dir\":").append(x.turnDir == null ? "null" : quote(x.turnDir));
        sb.append(",\"turn_distance\":").append(x.turnDistance == null ? "null" : quote(x.turnDistance));
        sb.append(",\"updated_at_ms\":").append(x.updatedAtMs);
        sb.append('}');
        return sb.toString();
    }

    private static String quote(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    /** A routed HTTP reply: status line, headers and the JSON body. */
    static final class Reply {
        final int status;
        final String reason;
        final String body;

        Reply(int status, String reason, String body) {
            this.status = status;
            this.reason = reason;
            this.body = body;
        }
    }

    /**
     * Routes one request line to its reply. Only {@code GET /hud} (and HEAD)
     * is served; a query string is ignored, every other path is 404 and every
     * other method is 405.
     */
    static Reply route(String requestLine, Reading reading) {
        String line = requestLine == null ? "" : requestLine.trim();
        String[] parts = line.split("\\s+");
        if (parts.length < 2) {
            return new Reply(400, "Bad Request", "{\"error\":\"bad_request\"}");
        }
        String method = parts[0];
        String target = parts[1];
        int q = target.indexOf('?');
        String path = q >= 0 ? target.substring(0, q) : target;
        if (!PATH.equals(path)) {
            return new Reply(404, "Not Found", "{\"error\":\"not_found\"}");
        }
        if (!"GET".equals(method) && !"HEAD".equals(method)) {
            return new Reply(405, "Method Not Allowed", "{\"error\":\"method_not_allowed\"}");
        }
        return new Reply(200, "OK", toJson(reading == null ? inactive(0L) : reading));
    }

    static boolean isHead(Reply reply) {
        return reply != null && reply.body == null;
    }

    /** The full HTTP/1.1 response; HEAD sends the headers (and length) without the body. */
    static String toHttp(Reply reply, boolean head) {
        byte[] body = reply.body == null ? new byte[0] : reply.body.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(256);
        sb.append("HTTP/1.1 ").append(reply.status).append(' ').append(reply.reason).append("\r\n");
        sb.append("Content-Type: ").append(CONTENT_TYPE).append("\r\n");
        sb.append("Content-Length: ").append(body.length).append("\r\n");
        sb.append("Cache-Control: no-store\r\n");
        if (reply.status == 405) sb.append("Allow: GET, HEAD\r\n");
        sb.append("Connection: close\r\n\r\n");
        if (!head && reply.body != null) sb.append(reply.body);
        return sb.toString();
    }

    /** The response for one request line, as it goes on the wire. */
    static String responseFor(String requestLine, Reading reading) {
        String line = requestLine == null ? "" : requestLine.trim();
        boolean head = line.startsWith("HEAD ");
        return toHttp(route(requestLine, reading), head);
    }
}
