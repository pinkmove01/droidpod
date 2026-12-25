package me.hyunseob.droidpod;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The plain-Java rules of the automatic passenger announcement: which apps
 * count as route guidance, how the destination and remaining time are read
 * off their screens, and how the spoken text is put together.
 *
 * <p>Nothing here touches Android, so the JVM tests cover it directly. The
 * screen walking, the timer and the speech are in
 * {@link PhoneAccessibilityService} and {@link AnnouncementPlayer}.
 */
final class Announcement {
    private Announcement() {
    }

    /** 카카오 T 택시 기사용. */
    static final String KAKAO_T_DRIVER = "com.kakao.taxi.driver";
    /** 카카오내비. */
    static final String KAKAO_NAVI = "com.locnall.KimGiSa";
    /** 티맵 (TMAP). */
    static final String TMAP = "com.skt.tmap.ku";
    /** 네이버지도 (Naver Map). */
    static final String NAVER_MAP = "com.nhn.android.nmap";
    private static final List<String> TARGET_PACKAGES =
            Collections.unmodifiableList(Arrays.asList(KAKAO_T_DRIVER, KAKAO_NAVI, TMAP, NAVER_MAP));

    static final String PLACEHOLDER_DEST = "{dest}";
    static final String PLACEHOLDER_ETA = "{eta}";

    static final String DEFAULT_TEMPLATE =
            "승객님, 안내 말씀드립니다. 목적지는 {dest}이며, 예상 소요 시간은 약 {eta}입니다. "
                    + "고객님이 선택하신 경로로 운행 중이며, 혹시 다른 경로를 원하시면 미리 말씀해 주세요. "
                    + "차 안에 비치된 태블릿으로 TV, 드라마, 영화, 예능까지 시청하실 수 있습니다. "
                    + "목적지까지 안전하고 편안하게 모시겠습니다. 매일교통 박기사입니다. 감사합니다.";
    static final String FALLBACK_TEMPLATE =
            "승객님, 안내 말씀드립니다. 고객님이 선택하신 경로로 운행 중이며, 혹시 다른 경로를 원하시면 미리 말씀해 주세요. "
                    + "차 안에 비치된 태블릿으로 TV, 드라마, 영화, 예능까지 시청하실 수 있습니다. "
                    + "목적지까지 안전하고 편안하게 모시겠습니다. 매일교통 박기사입니다. 감사합니다.";
    /** What the test play button puts in the placeholders. */
    static final String TEST_DEST = "창원역";
    static final String TEST_ETA = "23분";

    /** The arrival announcement read by TextToSpeech when the bundled voice is off. */
    static final String DEFAULT_ARRIVAL_TEMPLATE =
            "승객님, 곧 목적지에 도착합니다. 잊으신 물건이 없는지 확인하시고 안전하게 내려 주세요. "
                    + "매일교통 박기사입니다. 감사합니다.";

    static final int DEFAULT_DELAY_SECONDS = 60;
    static final int MIN_DELAY_SECONDS = 5;
    static final int MAX_DELAY_SECONDS = 1800;
    static final int MAX_TEMPLATE_LEN = 1000;
    static final int MAX_DEST_LEN = 30;
    static final int MAX_ETA_HOURS = 48;
    /** The arrival announcement is held back this long after the departure announcement. */
    static final int ARRIVAL_MIN_AFTER_DEPARTURE_SECONDS = 120;
    /** A remaining time at or under this many minutes counts as nearing the destination. */
    static final int NEAR_ARRIVAL_MINUTES = 2;
    /** Above this many minutes, a screen seen after arrival is clearly a new trip (2~3분 jitter is tolerated). */
    static final int BEYOND_ARRIVAL_MINUTES = NEAR_ARRIVAL_MINUTES + 1;

    /** Wording a navigation notification uses only while it is still guiding. */
    private static final String[] ACTIVE_GUIDANCE_WORDS = {
        "안내 중", "안내중", "주행 중", "주행중", "운행 중", "운행중"
    };

    /**
     * Kakao Navi's notice while safe-driving mode is on: it is posted when
     * guidance ends or the route changes. It also contains "주행 중", so it
     * must be told apart from the active guidance wording above.
     */
    private static final String[] SAFE_DRIVING_WORDS = {
        "안전운전 주행", "안전운전주행", "안전운전 중", "안전운전중"
    };

    /** Words that mark guidance toward the passenger's pick-up point, not the destination. */
    private static final String[] PICKUP_WORDS = {
        "손님 위치", "손님위치", "승객 위치", "승객위치", "손님 계신", "손님계신", "손님까지",
        "출발지", "출발 위치", "출발위치", "픽업", "호출 위치", "호출위치",
        "탑승 위치", "탑승위치", "승차 위치", "승차위치", "태우러"
    };

    /** Labels a turn-by-turn route screen shows once guidance to the destination has started. */
    private static final String[] GUIDANCE_WORDS = {
        "남은 시간", "남은시간", "남은 거리", "남은거리", "도착 예정", "도착예정",
        "도착 시간", "도착시간", "안내 시작", "안내시작", "경로 안내", "경로안내",
        "길 안내", "길안내", "목적지", "도착지", "예상 소요", "예상소요",
        "소요 시간", "소요시간", "예상 도착", "예상도착"
    };

    /** What a navigation screen shows when the destination is right ahead. */
    private static final String[] ARRIVAL_WORDS = {
        "목적지 부근", "목적지에 도착", "목적지 도착", "도착지 부근", "도착지에 도착",
        "도착했습니다", "곧 도착", "곧 목적지", "잠시 후 도착", "목적지까지 얼마 안",
        "도착 임박", "도착임박"
    };

    /**
     * Wording that only shows once guidance to the destination has ended: the
     * arrival review and the post-arrival home card ("지난 길 안내는 어떠셨나요?").
     * "길 안내" sits inside these questions, so without this they would look
     * like a live guidance label and start another trip.
     */
    private static final String[] REVIEW_WORDS = {
        "어떠셨나요", "어땠나요", "지난 길 안내", "지난 길안내", "이번 길안내", "이번 길 안내",
        "길 안내는 어떠셨", "길안내는 어떠셨", "안내를 종료합니다", "운행을 종료합니다",
        "수고하셨습니다"
    };

    /**
     * Buttons, menus and status labels drawn around a navigation app's screen.
     * Stored with whitespace removed (see {@link #labelKey(String)}). A label
     * like 닫기 or 저장 beside a guidance word is not a place name.
     */
    private static final Set<String> UI_LABELS = new HashSet<>(Arrays.asList(
            "닫기", "저장", "저장하기", "확인", "취소", "취소하기", "안내종료", "경로취소",
            "전체경로", "상세경로", "교통상황", "계속안내", "음성서비스", "주차권이용정보",
            "주차권정보", "주변장소탐색", "주변장소탐색펼치기", "재검색", "설정", "더보기",
            "메뉴", "목록", "완료", "이전", "다음", "검색", "홈", "별로예요", "좋아요",
            "최소화하기", "전체보기", "최근목적지", "목적지검색", "안전운전", "뭐먹을까주변검색",
            "전기차주변검색", "LPG주변검색", "주차장주변검색", "방문한이곳주차어땠나요?,설문",
            "방문한이곳주차어땠나요?", "설문", "운전만해도최대3,000P적립", "3,000P적립",
            "출발", "도착", "보기", "접기", "펼치기", "새로고침", "공유", "복사", "편집",
            "삭제", "추가", "예", "아니요", "아니오", "켜기", "끄기", "시작", "종료", "중지"
    ));

    /** Fragments of buttons and review prompts that are never a destination. */
    private static final String[] NON_DESTINATION_FRAGMENTS = {
        "어떠셨나요", "어땠나요", "주변검색", "주변 검색", "적립", "설문"
    };

    /** Labels right before the remaining time. */
    private static final String[] ETA_LABELS = {
        "남은 시간", "남은시간", "도착 예정", "도착예정", "도착 시간", "도착시간",
        "예상 소요", "예상소요", "남은 소요", "남은소요", "소요 시간", "소요시간"
    };

    private static final Pattern ETA_HOUR_MIN = Pattern.compile("(\\d{1,2})\\s*시간(?:\\s*(\\d{1,2})\\s*분)?");
    private static final Pattern ETA_MIN = Pattern.compile("(\\d{1,3})\\s*분");
    private static final Pattern PURE_ETA = Pattern.compile(
            "^\\s*(?:약\\s*)?(?:\\d{1,2}\\s*시간(?:\\s*\\d{1,2}\\s*분)?|\\d{1,3}\\s*분)\\s*$");
    private static final Pattern DISTANCE = Pattern.compile(
            "\\d+(?:\\.\\d+)?\\s*(?:km|KM|Km|킬로미터|킬로|m|미터)(?![A-Za-z가-힣])");
    private static final Pattern CLOCK = Pattern.compile("\\d{1,2}:\\d{2}");
    /** A past-trip summary card line: "12.25(금)・15:27 출발・26km". */
    private static final Pattern PAST_TRIP_TIME = Pattern.compile("\\d{1,2}:\\d{2}\\s*출발");
    /** A trip total, not a remaining time: "25km・31분 소요". */
    private static final Pattern TOTAL_ETA = Pattern.compile(
            "\\d{1,2}\\s*시간(?:\\s*\\d{1,2}\\s*분)?\\s*소요|\\d{1,3}\\s*분\\s*소요");
    private static final Pattern DEST_LABEL = Pattern.compile(
            "^(?:목적지|도착\\s*지)(?:\\s*[:：\\-]\\s*|\\s+|$)(.*)$");
    private static final Pattern ARRIVAL_LABEL = Pattern.compile("^도착\\s*[:：\\-]\\s*(.+)$");
    private static final Pattern UNTIL_PATTERN = Pattern.compile("^(.+?)\\s*까지(?:\\s|$|[.,!?~])");
    private static final Pattern TOWARD_PATTERN = Pattern.compile(
            "^(.+?)(?:으로|로)\\s*(?:이동|안내|출발|가는|가요|가기|향합니다|향해)");

    private static final Set<String> GENERIC = new HashSet<>(Arrays.asList(
            "목적지", "도착지", "도착", "도착 예정", "도착예정", "도착 예정 시간", "출발지", "출발",
            "손님", "손님 위치", "현재 위치", "위치", "안내", "안내 시작", "경로", "경로 안내",
            "길 안내", "남은 시간", "남은 거리", "예상 소요 시간", "시간", "거리", "운행 중",
            "도착지 정보", "목적지 정보", "부근", "주변", "근처", "지도", "상세", "전체 경로",
            "카카오내비", "카카오 T", "카카오T", "카카오맵", "티맵",
            "네이버지도", "네이버 지도", "네이버내비", "TMAP", "Tmap", "T map"));

    private static final String[] SENTENCE_ENDINGS = {
        "니다.", "니다", "세요", "습니다", "합니다", "이다", "있다", "한다"
    };

    static boolean isTargetPackage(String pkg) {
        if (pkg == null) return false;
        for (String p : TARGET_PACKAGES) {
            if (p.equals(pkg)) return true;
        }
        return false;
    }

    /** NFC, non-breaking spaces made ordinary, outer whitespace trimmed. */
    static String clean(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFC);
        return n.replace('\u00a0', ' ').trim();
    }

    /** The template as it is kept: cleaned, blank falls back to the default, length capped. */
    static String normalizeTemplate(String raw) {
        String t = clean(raw);
        if (t.isEmpty()) return DEFAULT_TEMPLATE;
        t = t.replaceAll("\\s+", " ").trim();
        if (t.length() > MAX_TEMPLATE_LEN) t = t.substring(0, MAX_TEMPLATE_LEN).trim();
        return t;
    }

    /** A saved delay brought back into the range the announcer uses. */
    static int normalizeDelaySeconds(int seconds) {
        if (seconds <= 0) return DEFAULT_DELAY_SECONDS;
        if (seconds < MIN_DELAY_SECONDS) return MIN_DELAY_SECONDS;
        if (seconds > MAX_DELAY_SECONDS) return MAX_DELAY_SECONDS;
        return seconds;
    }

    /** Reads the delay field: a whole number of seconds in range, or -1 when it is not one. */
    static int parseDelaySeconds(String raw) {
        String s = clean(raw);
        if (s.isEmpty() || !s.matches("\\d{1,5}")) return -1;
        int v;
        try {
            v = Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return -1;
        }
        if (v < MIN_DELAY_SECONDS || v > MAX_DELAY_SECONDS) return -1;
        return v;
    }

    /** One reading of a navigation screen. */
    static final class Trip {
        /** True when the screen is giving route guidance to a destination. */
        final boolean guidance;
        /** True when the screen is guidance toward the pick-up point. */
        final boolean pickup;
        /** The destination as it should be spoken, or null when it could not be read cleanly. */
        final String dest;
        /** The remaining time (e.g. "23분", "1시간 5분"), or null when it could not be read. */
        final String eta;
        /** True when the screen says the destination is near or has been reached. */
        final boolean arriving;

        /** True when live guidance wording, a distance or a remaining time is on the screen. */
        final boolean context;

        Trip(boolean guidance, boolean pickup, String dest, String eta) {
            this(guidance, pickup, dest, eta, false, false);
        }

        Trip(boolean guidance, boolean pickup, String dest, String eta, boolean arriving) {
            this(guidance, pickup, dest, eta, arriving, false);
        }

        Trip(boolean guidance, boolean pickup, String dest, String eta, boolean arriving, boolean context) {
            this.guidance = guidance;
            this.pickup = pickup;
            this.dest = dest;
            this.eta = eta;
            this.arriving = arriving;
            this.context = context;
        }

        /** Dest when known; guidance to another destination is a different trip. Empty when unknown. */
        String key() {
            return dest == null ? "" : "d:" + dest;
        }
    }

    /** Reads destination, remaining time and the kind of guidance off the text the screen shows. */
    static Trip analyze(List<String> rawTexts) {
        List<String> lines = lines(rawTexts);
        if (lines.isEmpty()) return new Trip(false, false, null, null);
        if (containsAny(lines, PICKUP_WORDS)) return new Trip(false, true, null, null);
        // The post-arrival review/home card ("지난 길 안내는 어떠셨나요?", "…분 소요",
        // "15:27 출발・26km", 닫기/좋아요/별로예요) marks the end of a trip, never a new one.
        if (isReviewScreen(lines)) return new Trip(false, false, null, null);
        String dest = extractDestination(lines);
        String eta = extractEta(lines);
        boolean context = hasGuidanceContext(lines);
        boolean arriving = isArriving(lines, eta);
        boolean guidance = (dest != null && eta != null)
                || ((dest != null || eta != null) && context)
                || arriving;
        return new Trip(guidance, false, dest, eta, arriving, context);
    }

    /**
     * True when a screen in front of the driver may start a new trip and schedule
     * its departure announcement: live guidance (not pick-up guidance, an arrival
     * cue or the post-arrival review card), with a destination or a remaining time
     * and real guidance wording, distance or a remaining time around it.
     */
    static boolean canStartTrip(Trip trip) {
        if (trip == null || !trip.guidance || trip.pickup || trip.arriving) return false;
        if (trip.dest == null && trip.eta == null) return false;
        return trip.context;
    }

    /**
     * True when the screen shows the destination is right ahead: a 2-minute or
     * shorter remaining time, 0 minutes included, or an arrival cue.
     */
    static boolean isArriving(List<String> rawLines, String eta) {
        List<String> lines = lines(rawLines);
        if (eta != null && isNearArrivalEta(eta)) return true;
        if (containsAny(lines, ARRIVAL_WORDS)) return true;
        for (String line : lines) {
            if (mentionsPickup(line) || line.contains("손님") || line.contains("승객")) continue;
            if (isUiLabel(line) || isTripSummaryLine(line) || isReviewLine(line)) continue;
            int minutes = etaMinutes(line);
            if (minutes >= 0 && minutes <= NEAR_ARRIVAL_MINUTES) return true;
        }
        return false;
    }

    /**
     * True when the route screen clearly belongs to a new trip after the
     * arrival announcement already played: it is no longer arriving and the
     * remaining time is above the 2~3 minute red-light jitter range.
     */
    static boolean isClearlyBeyondArrival(Trip trip) {
        if (trip == null || trip.pickup || trip.arriving) return false;
        return etaMinutes(trip.eta) > BEYOND_ARRIVAL_MINUTES;
    }

    /**
     * True when texts (typically a navigation app's own notification) show
     * that route guidance is still running: a full guidance reading, or
     * wording that only appears while it is guiding.
     */
    static boolean looksLikeActiveGuidance(List<String> rawTexts) {
        List<String> lines = lines(rawTexts);
        if (isReviewScreen(lines)) return false;
        Trip t = analyze(lines);
        if (t.pickup) return false;
        if (t.guidance) return true;
        // "안전운전 주행 중" also contains "주행 중"; with nothing else it is not guidance.
        if (looksLikeSafeDrivingOnly(lines)) return false;
        return containsAny(lines, ACTIVE_GUIDANCE_WORDS);
    }

    /**
     * True when the texts show only the safe-driving notice ("안전운전 주행 중") —
     * posted when a route changes or guidance ends — and no destination guidance.
     */
    static boolean looksLikeSafeDrivingOnly(List<String> rawTexts) {
        List<String> lines = lines(rawTexts);
        if (!containsAny(lines, SAFE_DRIVING_WORDS)) return false;
        Trip t = analyze(lines);
        if (t.pickup || t.guidance) return false;
        for (String line : lines) {
            if (mentionsSafeDriving(line)) continue;
            if (containsAny(Collections.singletonList(line), ACTIVE_GUIDANCE_WORDS)) return false;
            if (isGuidanceLine(line) || containsDistance(Collections.singletonList(line))) return false;
        }
        return true;
    }

    private static boolean mentionsSafeDriving(String line) {
        for (String w : SAFE_DRIVING_WORDS) {
            if (line.contains(w)) return true;
        }
        return false;
    }

    /** True when a remaining time such as "2분" or "0분" is at most {@link #NEAR_ARRIVAL_MINUTES}. */
    static boolean isNearArrivalEta(String eta) {
        int minutes = etaMinutes(eta);
        return minutes >= 0 && minutes <= NEAR_ARRIVAL_MINUTES;
    }

    /** The total minutes in a remaining time (0 included), or -1 when none reads. */
    static int etaMinutes(String raw) {
        String s = clean(raw);
        if (s.isEmpty()) return -1;
        if (s.startsWith("약")) s = s.substring(1).trim();
        Matcher hm = ETA_HOUR_MIN.matcher(s);
        if (hm.find()) {
            int h = parseInt(hm.group(1));
            int m = hm.group(2) == null ? 0 : parseInt(hm.group(2));
            if (h < 0 || m < 0) return -1;
            return h * 60 + m;
        }
        Matcher mm = ETA_MIN.matcher(s);
        if (mm.find()) {
            int m = parseInt(mm.group(1));
            return m < 0 ? -1 : m;
        }
        return -1;
    }

    static List<String> lines(List<String> rawTexts) {
        List<String> out = new ArrayList<>();
        if (rawTexts == null) return out;
        for (String raw : rawTexts) {
            String text = clean(raw);
            if (text.isEmpty()) continue;
            for (String part : text.split("\\r?\\n")) {
                String p = part.trim();
                if (!p.isEmpty()) out.add(p);
            }
        }
        return out;
    }

    private static boolean containsAny(List<String> lines, String[] words) {
        for (String line : lines) {
            for (String w : words) {
                if (line.contains(w)) return true;
            }
        }
        return false;
    }

    private static boolean containsDistance(List<String> lines) {
        for (String line : lines) {
            if (isUiLabel(line) || isTripSummaryLine(line) || isReviewLine(line)) continue;
            if (DISTANCE.matcher(line).find()) return true;
        }
        return false;
    }

    /** Live guidance wording, a remaining-time line or a distance, never a review card. */
    private static boolean hasGuidanceContext(List<String> lines) {
        for (String line : lines) {
            if (isUiLabel(line) || isTripSummaryLine(line) || isReviewLine(line)) continue;
            if (isGuidanceLine(line)) return true;
            if (line.contains("남음")) return true;
            if (DISTANCE.matcher(line).find()) return true;
        }
        return false;
    }

    private static boolean mentionsPickup(String line) {
        for (String w : PICKUP_WORDS) {
            if (line.contains(w)) return true;
        }
        return false;
    }

    // ---- destination

    /** The destination to announce, or null when no line holds one cleanly. */
    static String extractDestination(List<String> rawLines) {
        // A turn-by-turn road sign such as "우회전 391m 현동4길 방면" or
        // "우회전 2.8km 중리공단 방면" is a direction, never the trip destination.
        List<String> lines = new ArrayList<>();
        for (String line : lines(rawLines)) {
            if (!isDirectionLine(line)) lines.add(line);
        }
        // 1) An explicit 목적지 / 도착지 label, with the value on the same line or the next one.
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (mentionsPickup(line) || isUiLabel(line) || isReviewLine(line)) continue;
            Matcher m = DEST_LABEL.matcher(line);
            if (!m.matches()) continue;
            String sameLine = cleanDestination(m.group(1));
            if (sameLine != null) return sameLine;
            if (i + 1 < lines.size() && !mentionsPickup(lines.get(i + 1))) {
                String next = cleanDestination(lines.get(i + 1));
                if (next != null) return next;
            }
        }
        // 2) "도착: 창원역" (not "도착 예정" etc., which the label pattern does not match).
        for (String line : lines) {
            if (mentionsPickup(line) || isUiLabel(line) || isReviewLine(line)) continue;
            Matcher m = ARRIVAL_LABEL.matcher(line);
            if (m.matches()) {
                String c = cleanDestination(m.group(1));
                if (c != null) return c;
            }
        }
        // 3) "창원역까지", "창원역으로 안내 시작".
        for (String line : lines) {
            if (mentionsPickup(line) || isUiLabel(line) || isReviewLine(line)) continue;
            String c = matchGroup(UNTIL_PATTERN, line);
            if (c == null) c = matchGroup(TOWARD_PATTERN, line);
            c = cleanDestination(c);
            if (c != null) return c;
        }
        // 4) A bare place name right next to a guidance label (e.g. the destination title
        //    above "남은 시간").
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (mentionsPickup(line) || isGuidanceLine(line) || isValueLine(line)) continue;
            if (isUiLabel(line) || isReviewLine(line)) continue;
            boolean nearLabel = (i > 0 && isGuidanceLine(lines.get(i - 1)))
                    || (i + 1 < lines.size() && isGuidanceLine(lines.get(i + 1)));
            if (!nearLabel) continue;
            String c = cleanDestination(line);
            if (c != null) return c;
        }
        return null;
    }

    /** A turn banner line such as "우회전 391m 현동4길 방면": a road sign, not a destination. */
    private static boolean isDirectionLine(String line) {
        return line.contains("방면");
    }

    /**
     * Whitespace-free label key with outer punctuation dropped, so "닫기 "
     * and "닫기?" match the same button label.
     */
    private static String labelKey(String line) {
        String k = clean(line).replaceAll("\\s+", "");
        while (k.endsWith("?") || k.endsWith("？") || k.endsWith(".") || k.endsWith("!")) {
            k = k.substring(0, k.length() - 1);
        }
        return k;
    }

    /** A button, menu or status label rather than a place or guidance wording. */
    private static boolean isUiLabel(String line) {
        String k = labelKey(line);
        if (k.isEmpty()) return false;
        if (UI_LABELS.contains(k)) return true;
        for (String f : NON_DESTINATION_FRAGMENTS) {
            if (line.contains(f)) return true;
        }
        return false;
    }

    /** A past-trip summary card line, e.g. "12.25(금)・15:27 출발・26km" or "25km・31분 소요". */
    private static boolean isTripSummaryLine(String line) {
        String s = clean(line);
        if (s.isEmpty()) return false;
        if (PAST_TRIP_TIME.matcher(s).find()) return true;
        if (s.contains("출발・") || s.contains("출발·") || s.contains("출발ㆍ")) return true;
        if (s.contains("소요") && !s.contains("남은") && !s.contains("예상")
                && !s.contains("도착") && TOTAL_ETA.matcher(s).find()) return true;
        return false;
    }

    private static boolean isReviewLine(String line) {
        for (String w : REVIEW_WORDS) {
            if (line.contains(w)) return true;
        }
        return isTripSummaryLine(line);
    }

    /** True when the texts are the post-arrival review/home card rather than live guidance. */
    static boolean isReviewScreen(List<String> rawTexts) {
        List<String> lines = lines(rawTexts);
        for (String line : lines) {
            if (isReviewLine(line)) return true;
        }
        return false;
    }

    /** A prompt or sentence (…하세요, …습니다), not a label or a value. */
    private static boolean isSentenceLine(String line) {
        String s = clean(line);
        for (String end : SENTENCE_ENDINGS) {
            if (s.endsWith(end)) return true;
        }
        return false;
    }

    private static boolean isGuidanceLine(String line) {
        if (isReviewLine(line) || isUiLabel(line) || isSentenceLine(line)) return false;
        for (String w : GUIDANCE_WORDS) {
            if (line.contains(w)) return true;
        }
        for (String w : ETA_LABELS) {
            if (line.contains(w)) return true;
        }
        return false;
    }

    /** A line that is a number, a distance, a time value or a clock rather than a name. */
    private static boolean isValueLine(String line) {
        if (PURE_ETA.matcher(line).matches()) return true;
        if (DISTANCE.matcher(line).find()) return true;
        if (CLOCK.matcher(line).find()) return true;
        for (int i = 0; i < line.length(); i++) {
            if (Character.isLetter(line.charAt(i))) return false;
        }
        return true;
    }

    private static String matchGroup(Pattern p, String line) {
        Matcher m = p.matcher(line);
        return m.find() ? m.group(1) : null;
    }

    /** A destination candidate cleaned up, or null when it does not look like one. */
    static String cleanDestination(String raw) {
        if (raw == null) return null;
        String s = clean(raw);
        int nl = s.indexOf('\n');
        if (nl >= 0) s = s.substring(0, nl).trim();
        s = s.replaceFirst("^[•·▶▸\\-–—*\\s]+", "").trim();
        s = stripWrapping(s);
        s = s.replaceAll("[\\s,.;:!?~]+$", "").trim();
        if (s.endsWith("까지")) s = s.substring(0, s.length() - 2).trim();
        s = stripWrapping(s);
        s = s.replaceAll("\\s+", " ");
        if (s.isEmpty() || s.length() > MAX_DEST_LEN) return null;
        if (s.indexOf('{') >= 0 || s.indexOf('}') >= 0) return null;
        if (GENERIC.contains(s)) return null;
        if (isUiLabel(s) || isTripSummaryLine(s) || isReviewLine(s)) return null;
        if (mentionsPickup(s)) return null;
        boolean hasLetter = false;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetter(s.charAt(i))) {
                hasLetter = true;
                break;
            }
        }
        if (!hasLetter) return null;
        for (String end : SENTENCE_ENDINGS) {
            if (s.endsWith(end)) return null;
        }
        if (s.contains("안내") || s.contains("도착 예정") || s.contains("남은")) return null;
        return s;
    }

    private static String stripWrapping(String s) {
        String out = s.trim();
        while (out.length() >= 2) {
            char first = out.charAt(0);
            char last = out.charAt(out.length() - 1);
            boolean wrap = (first == '"' && last == '"') || (first == '\'' && last == '\'')
                    || (first == '「' && last == '」') || (first == '『' && last == '』')
                    || (first == '(' && last == ')') || (first == '[' && last == ']')
                    || (first == '<' && last == '>') || (first == '“' && last == '”')
                    || (first == '‘' && last == '’');
            if (!wrap) break;
            out = out.substring(1, out.length() - 1).trim();
        }
        return out;
    }

    // ---- remaining time

    /** The remaining time to announce ("23분", "1시간 5분"), or null when none reads cleanly. */
    static String extractEta(List<String> rawLines) {
        List<String> lines = lines(rawLines);
        // 1) A value right after (or on) a "남은 시간" / "도착 예정" label.
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (mentionsPickup(line) || isUiLabel(line) || isReviewLine(line)) continue;
            if (!containsAny(Collections.singletonList(line), ETA_LABELS)) continue;
            String eta = etaFrom(line);
            if (eta != null) return eta;
            if (i + 1 < lines.size() && !mentionsPickup(lines.get(i + 1))) {
                String next = cleanEta(lines.get(i + 1));
                if (next != null) return next;
            }
        }
        // 2) A pure value line, then any line with a time value that is not about the passenger.
        for (String line : lines) {
            if (mentionsPickup(line) || line.contains("손님") || line.contains("승객")) continue;
            if (isUiLabel(line) || isReviewLine(line)) continue;
            if (PURE_ETA.matcher(line).matches()) {
                String eta = etaFrom(line);
                if (eta != null) return eta;
            }
        }
        for (String line : lines) {
            if (mentionsPickup(line) || line.contains("손님") || line.contains("승객")) continue;
            if (isUiLabel(line) || isReviewLine(line)) continue;
            // Kakao Navi shows the clock, the distance and the remaining time on one
            // line ("오후 12:46 3.6km 6분 남음"), so a clock does not rule the line
            // out; etaFrom itself only reads a time with 분 or 시간 ("15:20" is not one).
            String eta = etaFrom(line);
            if (eta != null) return eta;
        }
        return null;
    }

    /** The first time value in text, formatted for speech, or null. */
    static String etaFrom(String text) {
        String s = clean(text);
        if (s.isEmpty()) return null;
        Matcher hm = ETA_HOUR_MIN.matcher(s);
        if (hm.find()) {
            int h = parseInt(hm.group(1));
            int m = hm.group(2) == null ? 0 : parseInt(hm.group(2));
            return formatEta(h, m);
        }
        Matcher mm = ETA_MIN.matcher(s);
        if (mm.find()) {
            int m = parseInt(mm.group(1));
            return formatEta(0, m);
        }
        return null;
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static String formatEta(int hours, int minutes) {
        if (hours < 0 || minutes < 0) return null;
        int total = hours * 60 + minutes;
        if (total <= 0) return null;
        if (total >= 600) return null;
        int h = total / 60;
        int m = total % 60;
        if (h > MAX_ETA_HOURS) return null;
        if (h == 0) return m + "분";
        return m == 0 ? h + "시간" : h + "시간 " + m + "분";
    }

    /** A stored or extracted remaining time cleaned up, or null when it is not one. */
    static String cleanEta(String raw) {
        String s = clean(raw);
        if (s.isEmpty()) return null;
        if (s.startsWith("약")) s = s.substring(1).trim();
        if (!PURE_ETA.matcher(s).matches()) return null;
        return etaFrom(s);
    }

    // ---- spoken text

    /**
     * The announcement to speak: the template with {dest} and {eta} filled in.
     * When either value is missing or not clean, the shorter fallback is used.
     */
    static String format(String template, String dest, String eta) {
        String d = cleanDestination(dest);
        String e = cleanEta(eta);
        if (d == null || e == null) return FALLBACK_TEMPLATE;
        return normalizeTemplate(template)
                .replace(PLACEHOLDER_DEST, d)
                .replace(PLACEHOLDER_ETA, e);
    }

    /** The sample announcement the test play button reads out. */
    static String sample(String template) {
        return format(template, TEST_DEST, TEST_ETA);
    }
}
