package me.hyunseob.droidpod;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The plain-Java rules of the automatic passenger announcement. */
final class AnnouncementRulesTest {
    static void run() {
        targets();
        delay();
        template();
        eta();
        destination();
        analyze();
        arrival();
        afterArrival();
        safeDriving();
        otherNavApps();
        uiLabelsAndReviewCards();
    }

    private static void targets() {
        Check.that(Announcement.isTargetPackage(Announcement.KAKAO_NAVI), "Kakao Navi is watched");
        Check.that(Announcement.isTargetPackage(Announcement.KAKAO_T_DRIVER), "Kakao T Driver is watched");
        Check.that(Announcement.isTargetPackage(Announcement.TMAP), "TMAP is watched");
        Check.that(Announcement.isTargetPackage(Announcement.NAVER_MAP), "Naver Map is watched");
        Check.that(!Announcement.isTargetPackage("com.kakao.talk"), "KakaoTalk is not");
        Check.that(!Announcement.isTargetPackage("com.nhn.android.nmap.other"), "another Naver package is not");
        Check.that(!Announcement.isTargetPackage(""), "an empty package is not");
        Check.that(!Announcement.isTargetPackage(null), "null is not");
        Check.eq("com.locnall.KimGiSa", Announcement.KAKAO_NAVI, "the Kakao Navi package name");
        Check.eq("com.kakao.taxi.driver", Announcement.KAKAO_T_DRIVER, "the Kakao T Driver package name");
        Check.eq("com.skt.tmap.ku", Announcement.TMAP, "the TMAP package name");
        Check.eq("com.nhn.android.nmap", Announcement.NAVER_MAP, "the Naver Map package name");
    }

    private static void delay() {
        Check.eq(60, Announcement.DEFAULT_DELAY_SECONDS, "the default delay is 60 seconds");
        Check.eq(60, Announcement.normalizeDelaySeconds(0), "zero falls back to the default");
        Check.eq(60, Announcement.normalizeDelaySeconds(-5), "negative falls back to the default");
        Check.eq(5, Announcement.normalizeDelaySeconds(1), "too short is raised");
        Check.eq(1800, Announcement.normalizeDelaySeconds(99999), "too long is lowered");
        Check.eq(120, Announcement.normalizeDelaySeconds(120), "a value in range is kept");

        Check.eq(90, Announcement.parseDelaySeconds("90"), "a whole number");
        Check.eq(90, Announcement.parseDelaySeconds(" 90 "), "spaces around it");
        Check.eq(-1, Announcement.parseDelaySeconds(""), "blank is refused");
        Check.eq(-1, Announcement.parseDelaySeconds("0"), "below the minimum is refused");
        Check.eq(-1, Announcement.parseDelaySeconds("1801"), "above the maximum is refused");
        Check.eq(-1, Announcement.parseDelaySeconds("1분"), "a word is refused");
        Check.eq(-1, Announcement.parseDelaySeconds("-90"), "a sign is refused");
    }

    private static void template() {
        Check.eq(Announcement.DEFAULT_TEMPLATE, Announcement.normalizeTemplate(""), "blank falls back to the default");
        Check.eq(Announcement.DEFAULT_TEMPLATE, Announcement.normalizeTemplate("   "), "spaces fall back to the default");
        Check.eq(Announcement.DEFAULT_TEMPLATE, Announcement.normalizeTemplate(null), "null falls back to the default");
        Check.eq("가 나 다", Announcement.normalizeTemplate("  가\n나\t 다  "), "whitespace is collapsed");
        Check.that(Announcement.normalizeTemplate("가").length() <= Announcement.MAX_TEMPLATE_LEN, "length stays bounded");

        String full = Announcement.format(Announcement.DEFAULT_TEMPLATE, "창원역", "23분");
        Check.that(full.contains("목적지는 창원역이며"), "the destination is filled in: " + full);
        Check.that(full.contains("예상 소요 시간은 약 23분입니다"), "the remaining time is filled in");
        Check.that(!full.contains("{dest}") && !full.contains("{eta}"), "no placeholder is left");
        Check.that(full.startsWith("승객님, 안내 말씀드립니다."), "the speech starts with the greeting");

        Check.eq(Announcement.FALLBACK_TEMPLATE, Announcement.format(Announcement.DEFAULT_TEMPLATE, null, "23분"),
                "a missing destination uses the fallback");
        Check.eq(Announcement.FALLBACK_TEMPLATE, Announcement.format(Announcement.DEFAULT_TEMPLATE, "창원역", null),
                "a missing time uses the fallback");
        Check.eq(Announcement.FALLBACK_TEMPLATE, Announcement.format(Announcement.DEFAULT_TEMPLATE, "", ""),
                "both missing use the fallback");
        Check.eq(Announcement.FALLBACK_TEMPLATE, Announcement.format(Announcement.DEFAULT_TEMPLATE, "창원역", "곧"),
                "a time that is not a time uses the fallback");
        Check.that(Announcement.FALLBACK_TEMPLATE.length() < full.length(), "the fallback is shorter");
        Check.that(!Announcement.FALLBACK_TEMPLATE.contains("{dest}"), "the fallback has no placeholders");

        String custom = Announcement.format("곧 {dest} 도착합니다. {eta} 남았습니다.", "창원역", "1시간 5분");
        Check.eq("곧 창원역 도착합니다. 1시간 5분 남았습니다.", custom, "a custom template is used as written");

        String sample = Announcement.sample(Announcement.DEFAULT_TEMPLATE);
        Check.that(sample.contains("창원역"), "the test sample names 창원역");
        Check.that(sample.contains("23분"), "the test sample names 23분");
    }

    private static void eta() {
        Check.eq("23분", Announcement.etaFrom("23분"), "minutes");
        Check.eq("23분", Announcement.etaFrom("약 23분"), "with 약");
        Check.eq("1시간 5분", Announcement.etaFrom("1시간 5분"), "hours and minutes");
        Check.eq("2시간", Announcement.etaFrom("2시간"), "whole hours");
        Check.eq("1시간 5분", Announcement.etaFrom("65분"), "minutes over an hour stay as written");

        Check.eq("23분", Announcement.extractEta(Arrays.asList("남은 시간", "23분")),
                "a value under the label");
        Check.eq("1시간 5분", Announcement.extractEta(Arrays.asList("도착 예정 시간", "1시간 5분")),
                "an hour value under the label");
        Check.eq("23분", Announcement.extractEta(Arrays.asList("남은 시간 23분")),
                "a value on the label line");
        Check.eq("23분", Announcement.extractEta(Arrays.asList("남은 거리 12.3km", "23분")),
                "a pure value line");
        Check.eq(null, Announcement.extractEta(Arrays.asList("도착 15:20")), "a clock is not a remaining time");
        Check.eq("6분", Announcement.extractEta(Arrays.asList("오후 12:46 3.6km 6분 남음")),
                "Kakao Navi's clock, distance and remaining time on one line");
        Check.eq("2분", Announcement.extractEta(Arrays.asList("오후 12:52 300m 2분 남음")),
                "a near-arrival Kakao Navi status line still reads its time");
        Check.eq(null, Announcement.extractEta(Arrays.asList("오후 3:20 도착")),
                "a clock without a remaining time is still refused");
        Check.eq(null, Announcement.extractEta(Arrays.asList("손님까지 3분")), "the passenger's pick-up time is not used");
        Check.eq(null, Announcement.extractEta(Arrays.asList("", "   ")), "nothing to read");
        Check.eq("23분", Announcement.extractEta(Arrays.asList("남은 시간", "23분", "1시간 5분")),
                "the labelled value wins over a later line");
        Check.eq("10분", Announcement.cleanEta(" 약 10분 "), "a stored value is cleaned");
        Check.eq(null, Announcement.cleanEta("곧"), "a stored value that is not a time is refused");
    }

    private static void destination() {
        Check.eq("창원역", Announcement.cleanDestination("창원역"), "a plain name");
        Check.eq("창원역", Announcement.cleanDestination("  [창원역]  "), "brackets are stripped");
        Check.eq("창원역", Announcement.cleanDestination("창원역까지"), "까지 is stripped");
        Check.eq("창원역", Announcement.cleanDestination("• 창원역"), "a bullet is stripped");
        Check.eq(null, Announcement.cleanDestination("목적지"), "a label alone is not a destination");
        Check.eq(null, Announcement.cleanDestination("남은 시간"), "a guidance label is not a destination");
        Check.eq(null, Announcement.cleanDestination("12345"), "digits alone are not a destination");
        Check.eq(null, Announcement.cleanDestination("목적지까지 안전하게 모시겠습니다"), "a sentence is not a destination");
        Check.eq(null, Announcement.cleanDestination("손님 위치"), "a pick-up label is not a destination");
        Check.eq(null, Announcement.cleanDestination(new String(new char[40]).replace('\0', '가')),
                "a name too long is refused");

        Check.eq("창원역", Announcement.extractDestination(Arrays.asList("목적지", "창원역")),
                "a value under the 목적지 label");
        Check.eq("창원역", Announcement.extractDestination(Arrays.asList("목적지: 창원역")),
                "a value on the 목적지 label line");
        Check.eq("창원역", Announcement.extractDestination(Arrays.asList("도착지", "창원역")),
                "a value under the 도착지 label");
        Check.eq("창원역", Announcement.extractDestination(Arrays.asList("도착: 창원역")),
                "the 도착: form");
        Check.eq("창원역", Announcement.extractDestination(Arrays.asList("창원역까지 안내합니다")),
                "the …까지 form");
        Check.eq("창원역", Announcement.extractDestination(Arrays.asList("창원역으로 안내 시작")),
                "the …으로 안내 form");
        Check.eq(null, Announcement.extractDestination(Arrays.asList("마산합포구청 방면")),
                "a … 방면 road sign is not a destination");
        Check.eq(null, Announcement.extractDestination(Arrays.asList("우회전 391m 현동4길 방면")),
                "a Kakao Navi turn banner is not a destination");
        Check.eq(null, Announcement.extractDestination(Arrays.asList("우회전 2.8km 중리공단 방면")),
                "a Kakao Navi turn banner is not a destination");
        Check.eq(null, Announcement.extractDestination(Arrays.asList(
                        "우회전 391m 현동4길 방면", "남은 시간", "23분")),
                "a road sign beside a guidance label is still not a destination");
        Check.eq("창원역", Announcement.extractDestination(Arrays.asList(
                        "우회전 391m 현동4길 방면", "목적지", "창원역")),
                "the 목적지 label still names the destination beside a road sign");
        Check.eq(null, Announcement.extractDestination(Arrays.asList("손님 위치까지")),
                "pick-up guidance is never a destination");
    }

    private static void analyze() {
        Announcement.Trip navi = Announcement.analyze(Arrays.asList(
                "창원역", "남은 시간", "23분", "남은 거리", "12.3km"));
        Check.that(navi.guidance, "a navigation screen is guidance");
        Check.that(!navi.pickup, "not pick-up guidance");
        Check.eq("창원역", navi.dest, "with the destination read");
        Check.eq("23분", navi.eta, "and the remaining time read");
        Check.eq("d:창원역", navi.key(), "keyed by destination");

        Announcement.Trip pickup = Announcement.analyze(Arrays.asList(
                "손님 위치로 이동", "출발지", "3분"));
        Check.that(pickup.pickup, "pick-up guidance is marked");
        Check.that(!pickup.guidance, "and is not announced");
        Check.eq(null, pickup.dest, "no destination is taken from pick-up guidance");
        Check.eq(null, pickup.eta, "no time is taken from pick-up guidance");

        Announcement.Trip departure = Announcement.analyze(Arrays.asList(
                "출발지", "창원시청", "남은 시간", "5분"));
        Check.that(departure.pickup, "an 출발지 screen is pick-up guidance");
        Check.that(!departure.guidance, "even when a time is showing");

        Announcement.Trip message = Announcement.analyze(Arrays.asList("카카오내비", "길 안내를 시작합니다"));
        Check.that(!message.guidance, "a label with no destination or time is not guidance");

        Announcement.Trip destOnly = Announcement.analyze(Arrays.asList("목적지", "창원역"));
        Check.that(destOnly.guidance, "a 목적지 screen with a name is guidance");
        Check.eq("창원역", destOnly.dest, "with the destination");
        Check.eq(null, destOnly.eta, "and no time");

        Announcement.Trip etaOnly = Announcement.analyze(Arrays.asList("남은 시간", "23분", "남은 거리 12.3km"));
        Check.that(etaOnly.guidance, "remaining time with distance is guidance");
        Check.eq(null, etaOnly.dest, "with no destination");
        Check.eq("", etaOnly.key(), "an unknown destination has no destination key");

        Announcement.Trip other = Announcement.analyze(Arrays.asList("목적지", "마산역"));
        Check.that(!navi.key().equals(other.key()), "another destination is another trip");

        Announcement.Trip empty = Announcement.analyze(Collections.<String>emptyList());
        Check.that(!empty.guidance && !empty.pickup, "an empty screen is nothing");
        Check.eq("", empty.key(), "and has no key");

        Announcement.Trip multiline = Announcement.analyze(Arrays.asList("목적지\n창원역\n남은 시간\n1시간 5분"));
        Check.that(multiline.guidance, "one node holding several lines is read too");
        Check.eq("창원역", multiline.dest, "destination from a multi-line node");
        Check.eq("1시간 5분", multiline.eta, "time from a multi-line node");

        Announcement.Trip kakaoNavi = Announcement.analyze(Arrays.asList(
                "우회전 391m 현동4길 방면", "오후 12:46 3.6km 6분 남음"));
        Check.that(kakaoNavi.guidance, "a Kakao Navi turn banner with the status line is guidance");
        Check.eq(null, kakaoNavi.dest, "the 방면 road sign is not read as the destination");
        Check.eq("6분", kakaoNavi.eta, "the remaining time is read from the status line");
        Check.that(!kakaoNavi.arriving, "6 minutes is not arriving");

        Announcement.Trip roadSignChange = Announcement.analyze(Arrays.asList(
                "우회전 2.8km 중리공단 방면", "오후 12:48 2.1km 5분 남음"));
        Check.that(roadSignChange.guidance, "a changed road sign keeps the guidance");
        Check.eq(null, roadSignChange.dest, "with no destination taken from the new road sign");
        Check.eq("5분", roadSignChange.eta, "and the remaining time still reads");
    }

    private static void arrival() {
        Check.that(Announcement.isNearArrivalEta("2분"), "2 minutes is near");
        Check.that(Announcement.isNearArrivalEta("1분"), "1 minute is near");
        Check.that(Announcement.isNearArrivalEta("0분"), "0 minutes is near");
        Check.that(Announcement.isNearArrivalEta("약 2분"), "약 2분 is near");
        Check.that(!Announcement.isNearArrivalEta("3분"), "3 minutes is not near");
        Check.that(!Announcement.isNearArrivalEta("1시간 5분"), "an hour is not near");
        Check.that(!Announcement.isNearArrivalEta(null), "nothing is not near");
        Check.eq(0, Announcement.etaMinutes("0분"), "0 minutes parses");
        Check.eq(2, Announcement.etaMinutes("약 2분"), "minutes parse");
        Check.eq(65, Announcement.etaMinutes("1시간 5분"), "hours and minutes parse");
        Check.eq(-1, Announcement.etaMinutes("곧"), "a word has no minutes");
        Check.eq(120, Announcement.ARRIVAL_MIN_AFTER_DEPARTURE_SECONDS, "arrival waits two minutes");
        Check.eq(2, Announcement.NEAR_ARRIVAL_MINUTES, "near is two minutes");

        for (String line : new String[]{"2분 남음", "1분 남음", "0분 남음",
                "오후 12:52 300m 2분 남음", "오후 12:52 3.6km 1분 남음", "오후 12:52 300m 0분 남음"}) {
            List<String> lines = Collections.singletonList(line);
            Check.that(Announcement.isArriving(lines, Announcement.extractEta(lines)),
                    "\"" + line + "\" counts as arriving");
            Check.that(Announcement.analyze(lines).arriving,
                    "\"" + line + "\" is arriving on its own");
            Check.that(Announcement.analyze(lines).guidance,
                    "\"" + line + "\" keeps the trip alive");
        }
        Check.that(Announcement.isArriving(Collections.singletonList("목적지 부근"), null),
                "목적지 부근 counts as arriving");
        Check.that(Announcement.analyze(Collections.singletonList("목적지 부근")).arriving,
                "목적지 부근 is arriving on its own");

        Announcement.Trip near = Announcement.analyze(Arrays.asList(
                "창원역", "남은 시간", "2분", "남은 거리", "300m"));
        Check.that(near.guidance, "a 2-minute guidance screen is guidance");
        Check.that(near.arriving, "and counts as arriving");
        Check.eq("2분", near.eta, "with the remaining time");
        Check.eq("창원역", near.dest, "and the destination");

        Announcement.Trip zero = Announcement.analyze(Arrays.asList(
                "창원역", "남은 시간", "0분", "남은 거리", "50m"));
        Check.that(zero.arriving, "0 minutes counts as arriving");
        Check.that(zero.guidance, "and is still guidance");
        Check.eq(null, zero.eta, "0 minutes is not a remaining time to announce");

        Announcement.Trip nearby = Announcement.analyze(Arrays.asList(
                "목적지 부근", "창원역", "남은 거리 200m"));
        Check.that(nearby.arriving, "목적지 부근 is an arrival cue");
        Check.eq("창원역", nearby.dest, "부근 is not taken as the destination");
        Check.eq(null, nearby.eta, "and no time is read");

        Announcement.Trip arrived = Announcement.analyze(Arrays.asList("목적지에 도착했습니다"));
        Check.that(arrived.arriving, "목적지에 도착했습니다 is an arrival cue");
        Check.that(arrived.guidance, "and keeps the trip alive");
        Check.eq(null, arrived.dest, "with no destination name");

        Announcement.Trip soon = Announcement.analyze(Arrays.asList("곧 도착", "창원역"));
        Check.that(soon.arriving, "곧 도착 is an arrival cue");

        Announcement.Trip far = Announcement.analyze(Arrays.asList(
                "창원역", "남은 시간", "23분", "남은 거리 12.3km"));
        Check.that(!far.arriving, "23 minutes is not arriving");

        Announcement.Trip pickupNear = Announcement.analyze(Arrays.asList(
                "손님 위치", "남은 시간", "2분"));
        Check.that(pickupNear.pickup, "pick-up guidance stays pick-up guidance");
        Check.that(!pickupNear.arriving, "and never counts as arriving at the destination");

        Check.that(Announcement.DEFAULT_ARRIVAL_TEMPLATE.contains("도착"),
                "the TTS arrival text talks about arriving");
    }

    private static void afterArrival() {
        Check.eq(3, Announcement.BEYOND_ARRIVAL_MINUTES, "3 minutes is the top of the red-light jitter range");

        Announcement.Trip next = Announcement.analyze(Arrays.asList(
                "마산역", "남은 시간", "15분", "남은 거리", "8.1km"));
        Check.that(Announcement.isClearlyBeyondArrival(next), "15 minutes is clearly a new trip after arrival");
        Announcement.Trip four = Announcement.analyze(Arrays.asList(
                "창원역", "남은 시간", "4분", "남은 거리", "1.2km"));
        Check.that(Announcement.isClearlyBeyondArrival(four), "4 minutes is beyond the arrival jitter range");
        Announcement.Trip three = Announcement.analyze(Arrays.asList(
                "창원역", "남은 시간", "3분", "남은 거리", "900m"));
        Check.that(!Announcement.isClearlyBeyondArrival(three), "3 minutes at a red light is not a new trip");
        Announcement.Trip two = Announcement.analyze(Arrays.asList(
                "창원역", "남은 시간", "2분", "남은 거리", "300m"));
        Check.that(!Announcement.isClearlyBeyondArrival(two), "an arriving screen is the same trip");
        Check.that(!Announcement.isClearlyBeyondArrival(Announcement.analyze(Arrays.asList("목적지 부근"))),
                "an arrival cue is the same trip");
        Check.that(!Announcement.isClearlyBeyondArrival(Announcement.analyze(Arrays.asList("창원역"))),
                "a screen with no remaining time decides nothing");
        Check.that(!Announcement.isClearlyBeyondArrival(null), "nothing decides nothing");

        Check.that(Announcement.looksLikeActiveGuidance(Arrays.asList(
                        "카카오내비", "창원역까지 15분 남음")),
                "a navigation notification with destination and time is active guidance");
        Check.that(Announcement.looksLikeActiveGuidance(Arrays.asList(
                        "카카오내비", "남은 시간 23분")),
                "a notification with only the remaining time is active guidance");
        Check.that(Announcement.looksLikeActiveGuidance(Arrays.asList(
                        "카카오내비", "경로 안내 중")),
                "a notification that only says guidance is running is active guidance");
        Check.that(!Announcement.looksLikeActiveGuidance(Collections.<String>emptyList()),
                "no notification is not active guidance");
        Check.that(!Announcement.looksLikeActiveGuidance(Arrays.asList(
                        "카카오내비", "새로운 기능을 만나보세요")),
                "an unrelated notification is not active guidance");
        Check.that(!Announcement.looksLikeActiveGuidance(Arrays.asList(
                        "손님 위치", "남은 시간", "3분")),
                "pick-up guidance is never active destination guidance");
    }

    private static void safeDriving() {
        Check.that(Announcement.looksLikeSafeDrivingOnly(Arrays.asList(
                        "안전운전 주행 중", "빠르고 즐거운 운전, 카카오내비")),
                "안전운전 주행 중 alone is the safe-driving notice");
        Check.that(!Announcement.looksLikeActiveGuidance(Arrays.asList(
                        "안전운전 주행 중", "빠르고 즐거운 운전, 카카오내비")),
                "the safe-driving notice is not active guidance");
        Check.that(!Announcement.looksLikeSafeDrivingOnly(Arrays.asList(
                        "길안내 주행 중", "빠르고 즐거운 운전, 카카오내비")),
                "길안내 주행 중 is not the safe-driving notice");
        Check.that(Announcement.looksLikeActiveGuidance(Arrays.asList(
                        "길안내 주행 중", "빠르고 즐거운 운전, 카카오내비")),
                "길안내 주행 중 is active guidance");
        Check.that(!Announcement.looksLikeSafeDrivingOnly(Arrays.asList(
                        "안전운전 주행 중", "남은 시간 23분")),
                "a notice with a remaining time is still active guidance");
        Check.that(!Announcement.looksLikeSafeDrivingOnly(Arrays.asList(
                        "안전운전 주행 중", "길안내 주행 중")),
                "safe driving beside 길안내 is not only safe driving");
        Check.that(Announcement.looksLikeActiveGuidance(Arrays.asList(
                        "안전운전 주행 중", "길안내 주행 중")),
                "safe driving beside 길안내 is still active guidance");
        Check.that(!Announcement.looksLikeSafeDrivingOnly(Collections.<String>emptyList()),
                "no notice is not the safe-driving notice");
    }

    private static void otherNavApps() {
        Announcement.Trip tmap = Announcement.analyze(Arrays.asList(
                "남은 시간", "23분", "남은 거리", "12.3 km", "도착 예정 오후 3:20"));
        Check.that(tmap.guidance, "a TMAP guidance screen is guidance");
        Check.eq("23분", tmap.eta, "the TMAP remaining time reads");
        Check.that(Announcement.analyze(Arrays.asList("목적지 도착", "남은 거리 200m")).arriving,
                "TMAP 목적지 도착 is arriving");
        Check.that(Announcement.looksLikeActiveGuidance(Arrays.asList("티맵", "주행 중")),
                "a TMAP notification saying 주행 중 is active guidance");

        Announcement.Trip naver = Announcement.analyze(Arrays.asList(
                "목적지", "창원역", "남은 시간 15분", "남은 거리 8.1km"));
        Check.that(naver.guidance, "a Naver Map guidance screen is guidance");
        Check.eq("창원역", naver.dest, "the Naver Map destination reads");
        Check.eq("15분", naver.eta, "the Naver Map remaining time reads");
        Check.that(Announcement.analyze(Arrays.asList("곧 도착", "창원역")).arriving,
                "Naver Map 곧 도착 is arriving");
        Check.that(Announcement.looksLikeActiveGuidance(Arrays.asList("네이버 지도", "경로 안내 중")),
                "a Naver Map notification saying 경로 안내 중 is active guidance");
        Check.eq(null, Announcement.extractDestination(Arrays.asList("네이버 지도", "남은 시간", "15분")),
                "the Naver Map app name is not a destination");
        Check.eq(null, Announcement.extractDestination(Arrays.asList("TMAP", "남은 시간", "15분")),
                "the TMAP app name is not a destination");
        Check.eq("23분", Announcement.extractEta(Arrays.asList("소요 시간", "23분")),
                "a 소요 시간 label reads the remaining time");
    }

    private static void uiLabelsAndReviewCards() {
        // Navigation buttons and menus are never a destination.
        String[] buttons = {
                "닫기", "저장", "확인", "취소", "취소하기", "안내종료", "경로취소", "전체경로",
                "상세경로", "교통상황", "계속 안내", "음성서비스", "주차권 이용 정보", "주변장소 탐색",
                "재검색", "설정", "더보기", "메뉴", "목록", "완료", "이전", "다음", "검색",
                "별로예요", "좋아요", "저장하기", "최소화하기", "전체보기", "최근 목적지",
                "안전운전", "뭐먹을까 주변검색", "전기차 주변검색", "LPG 주변검색", "주차장 주변검색",
                "방문한 이곳 주차 어땠나요?, 설문", "운전만 해도 최대 3,000P 적립"
        };
        for (String b : buttons) {
            Check.eq(null, Announcement.cleanDestination(b), "button label is not a destination: " + b);
        }
        Check.eq("함주공원", Announcement.cleanDestination("함주공원"), "a real place is still a destination");
        Check.eq("창원역", Announcement.cleanDestination("창원역"), "another real place is still a destination");

        // The 00:37 misread: a button beside a recent-destination / search line with 4분.
        Announcement.Trip recent = Announcement.analyze(Arrays.asList("최근 목적지", "닫기", "4분"));
        Check.that(!recent.guidance, "최근 목적지 + 닫기 + 4분 is not guidance");
        Check.eq(null, recent.dest, "닫기 is not a destination");
        Check.that(!Announcement.canStartTrip(recent), "and cannot start a trip");
        Announcement.Trip searchHome = Announcement.analyze(Arrays.asList("목적지를 검색하세요", "닫기", "4분"));
        Check.that(!searchHome.guidance, "the home search prompt with 닫기 and 4분 is not guidance");
        Check.eq(null, searchHome.dest, "the search prompt is not guidance wording");
        Check.that(!Announcement.canStartTrip(searchHome), "and cannot start a trip");

        // The 15:59 arrival-complete card.
        List<String> arrivalCard = Arrays.asList(
                "함주공원 | 경남 함안군 가야읍 함안대로 619-1 | 25km・31분 소요 | 이번 길안내는 어떠셨나요?",
                "저장", "안전운전 주행 중", "빠르고 즐거운 운전, 카카오내비");
        Announcement.Trip card = Announcement.analyze(arrivalCard);
        Check.that(Announcement.isReviewScreen(arrivalCard), "the arrival complete card is a review screen");
        Check.that(!card.guidance, "the arrival complete card is not guidance");
        Check.eq(null, card.dest, "저장 is not a destination");
        Check.eq(null, card.eta, "31분 소요 is a trip total, not a remaining time");
        Check.that(!card.arriving, "the review card is not an arrival cue");
        Check.that(!Announcement.canStartTrip(card), "and cannot start a trip");
        Check.that(!Announcement.looksLikeActiveGuidance(arrivalCard), "not active guidance");

        // The post-arrival home / review screen (the real nodes seen on the spare phone).
        List<String> reviewHome = Arrays.asList(
                "지난 길 안내는 어떠셨나요?", "함주공원", "12.25(금)・15:27 출발・26km",
                "별로예요", "좋아요", "닫기", "방문한 이곳 주차 어땠나요?, 설문",
                "운전만 해도 최대 3,000P 적립", "안전운전", "뭐먹을까 주변검색", "전기차 주변검색",
                "LPG 주변검색", "주차장 주변검색", "최근 목적지", "전체보기", "저장하기", "최소화하기");
        Announcement.Trip home = Announcement.analyze(reviewHome);
        Check.that(Announcement.isReviewScreen(reviewHome), "the post-arrival home card is a review screen");
        Check.that(!home.guidance, "지난 길 안내는 어떠셨나요? is not guidance");
        Check.eq(null, home.dest, "no button or place on the review card is a destination");
        Check.eq(null, home.eta, "no total time is read from the review card");
        Check.that(!home.arriving, "the review card is not an arrival cue");
        Check.that(!Announcement.canStartTrip(home), "the review card cannot start a trip");
        Check.that(!Announcement.looksLikeActiveGuidance(reviewHome), "the review card is not active guidance");
        Check.eq(null, Announcement.extractDestination(reviewHome), "nothing on the review card is a destination");
        Check.eq(null, Announcement.extractEta(reviewHome), "nothing on the review card is a remaining time");

        Announcement.Trip ended = Announcement.analyze(Arrays.asList("안내를 종료합니다"));
        Check.that(!ended.guidance, "안내를 종료합니다 is not guidance");
        Check.that(!Announcement.canStartTrip(ended), "and cannot start a trip");

        // Arrival wording is an arrival cue, never a new departure on its own.
        Announcement.Trip arrived = Announcement.analyze(Arrays.asList("목적지 도착", "함주공원"));
        Check.that(arrived.arriving, "목적지 도착 is an arrival cue");
        Check.that(!Announcement.canStartTrip(arrived), "an arrival cue cannot start a new trip");
        Announcement.Trip arrived2 = Announcement.analyze(Arrays.asList("도착했습니다"));
        Check.that(arrived2.arriving, "도착했습니다 is an arrival cue");
        Check.that(!Announcement.canStartTrip(arrived2), "도착했습니다 cannot start a new trip");

        // Real live guidance still starts a trip (second passenger and route changes included).
        Check.that(Announcement.canStartTrip(Announcement.analyze(Arrays.asList(
                        "마산역", "남은 시간", "15분", "남은 거리", "8.1km"))),
                "a new destination 15분 starts a trip");
        Check.that(Announcement.canStartTrip(Announcement.analyze(Arrays.asList(
                        "남은 시간", "23분", "남은 거리", "12.3 km"))),
                "TMAP-style remaining time without a name still starts a trip");
        Check.that(Announcement.canStartTrip(Announcement.analyze(Arrays.asList(
                        "우회전 391m 현동4길 방면", "오후 12:46 3.6km 6분 남음"))),
                "a road-sign banner with the status line still starts a trip");
        Check.that(Announcement.canStartTrip(Announcement.analyze(Arrays.asList(
                        "목적지", "창원역"))),
                "a 목적지 label with a name still starts a trip");
        Check.that(Announcement.canStartTrip(Announcement.analyze(Arrays.asList(
                        "창원역", "남은 시간", "23분", "남은 거리", "12.3km"))),
                "the usual Kakao Navi guidance screen starts a trip");
    }
}
