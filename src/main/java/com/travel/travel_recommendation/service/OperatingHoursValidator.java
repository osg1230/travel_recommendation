package com.travel.travel_recommendation.service;

import com.travel.travel_recommendation.dto.PlaceOperatingInfo;
import java.time.*;
import java.util.Set;
import java.util.regex.Pattern;

/** 단순한 원문만 검사한다. 공휴일·입장 마감·부분 휴관 등을 추측해서 생략하지 않는다. */
public final class OperatingHoursValidator {
    private OperatingHoursValidator() {}
    private static final Pattern HOURS = Pattern.compile("^([01]\\d|2[0-3]):([0-5]\\d)\\s*[~～–-]\\s*([01]\\d|2[0-3]):([0-5]\\d)$");
    private static final Pattern CLOSED = Pattern.compile("^매주\\s*([월화수목금토일])요일$");
    /**
     * 휴무 안내문 안의 '매주 ○요일'. 관광공사 원문은 "매주 월요일 (단, 월요일이 공휴일인 경우 다음날 휴관) / 1월 1일"처럼
     * 뒤에 예외가 붙는 경우가 많아(2026-11-30 실제 조회), 문장 전체가 아니라 이 부분만 찾는다. "매주 월·화요일"처럼 이어 쓴 요일도 받는다.
     */
    private static final Pattern WEEKLY = Pattern.compile("매주\\s*([월화수목금토일](?:\\s*[·,/]\\s*[월화수목금토일])*)요일");
    /** 안내문에서 읽은 정기휴무 요일. '둘째 주 월요일'처럼 매주가 아닌 휴무와 날짜로 적힌 휴무(1월 1일, 명절)는 읽지 않는다. */
    static Set<DayOfWeek> weeklyClosedDays(String closedDays) {
        var days = java.util.EnumSet.noneOf(DayOfWeek.class);
        var weekly = WEEKLY.matcher(closedDays == null ? "" : closedDays);
        while (weekly.find()) {
            for (char letter : weekly.group(1).toCharArray()) {
                int index = "월화수목금토일".indexOf(letter);
                if (index >= 0) days.add(DayOfWeek.of(index + 1));
            }
        }
        return days;
    }
    public static boolean fresh(PlaceOperatingInfo info, Instant now) {
        return info != null && info.fetchedAt() != null && !info.fetchedAt().isAfter(now)
            && info.fetchedAt().isAfter(now.minus(Duration.ofHours(24)))
            && info.hours() != null && info.closedDays() != null && info.checkIn() != null && info.checkOut() != null;
    }

    /** 폐업 안내를 믿는 기간. 지나면 후보로 돌아와 운영정보를 다시 조회할 수 있다. */
    static final Duration CLOSED_DOWN_VALID = Duration.ofDays(30);

    /**
     * 관광공사 운영시간·휴무 안내문에 '폐업'이 적혀 있는지. 이런 장소는 일정 후보에서 뺀다(PlaceCandidateService.usable).
     * '영업종료 30분 전 주문 마감', '폐관 1시간 전 입장'처럼 평소 안내에도 쓰는 말은 폐업으로 보지 않는다.
     * 운영정보를 조회한 장소만 알 수 있고, 안내문에 적혀 있지 않은 폐업은 알 수 없다.
     */
    public static boolean closedDown(PlaceOperatingInfo info, Instant now) {
        if (info == null || info.fetchedAt() == null || info.fetchedAt().isBefore(now.minus(CLOSED_DOWN_VALID))) return false;
        return (info.hours() != null && info.hours().contains("폐업")) || (info.closedDays() != null && info.closedDays().contains("폐업"));
    }

    /** 안내된 정기휴무 요일과 방문 날짜가 겹치는지만 본다. 시간대·임시 휴무는 여기서 판단하지 않는다. */
    public static boolean closedOn(PlaceOperatingInfo info, LocalDate date) {
        if (date == null || !fresh(info, Instant.now()) || "32".equals(info.contentTypeId())) return false;
        return weeklyClosedDays(info.closedDays()).contains(date.getDayOfWeek());
    }

    /** 방문 날짜가 정기휴무 요일이 아닌 것까지만 확인한 결과의 머리말. 운영시간이나 공휴일 휴무는 확인하지 못했다는 뜻이다. */
    public static final String DAY_CHECKED = "정기휴무";

    /**
     * 결과는 세 가지다. ① "안내된 운영시간·정기휴무와 일치": 휴무와 운영시간이 단순해서 둘 다 확인한 경우.
     * ② "정기휴무 …": 방문 날짜가 정기휴무 요일이 아닌 것만 확인한 경우(공휴일 예외가 붙었거나 운영시간이 복잡함).
     * ③ "확인 필요 …": 정보가 없거나 휴무를 읽지 못한 경우. 정기휴무 요일이거나 운영시간을 벗어나면 일정에 넣지 못하게 오류를 낸다.
     */
    public static String check(String name, PlaceOperatingInfo info, LocalDate date, LocalTime start, LocalTime end) {
        if (!fresh(info, Instant.now())) return "확인 필요 · 운영정보가 없거나 조회 후 24시간이 지났어요.";
        if (date == null) return "확인 필요 · 여행 날짜를 정한 후 운영 여부를 확인해 주세요.";
        if ("32".equals(info.contentTypeId())) return "확인 필요 · 숙소 입실·퇴실 안내와 예약 조건을 확인해 주세요.";
        if (closedOn(info, date))
            throw conflict(place(name) + "방문 날짜가 안내된 정기휴무일이에요. 여행 날짜나 장소를 바꿔 주세요.");
        String closedText = info.closedDays().trim();
        boolean noClosedDay = Set.of("연중무휴", "없음").contains(closedText);
        // '매주 ○요일' 말고 다른 말이 더 있으면(공휴일이면 다음 날 휴관, 1월 1일 등) 그 예외까지는 판단하지 않는다.
        boolean hasExceptions = !noClosedDay && !CLOSED.matcher(closedText).matches();
        if (hasExceptions && weeklyClosedDays(closedText).isEmpty())
            return "확인 필요 · 휴무 예외 또는 정보 부족으로 자동 판단하지 않았어요.";
        String dayChecked = DAY_CHECKED + (noClosedDay ? " 없음" : " 요일 아님");
        String otherClosures = hasExceptions ? "공휴일 등 그 밖의 휴무와 " : "";
        var hours = HOURS.matcher(info.hours().trim());
        if (!hours.matches()) return dayChecked + " · " + otherClosures + "운영시간은 직접 확인해 주세요.";
        LocalTime open = LocalTime.of(Integer.parseInt(hours.group(1)), Integer.parseInt(hours.group(2)));
        LocalTime close = LocalTime.of(Integer.parseInt(hours.group(3)), Integer.parseInt(hours.group(4)));
        if (!close.isAfter(open)) return dayChecked + " · " + otherClosures + "자정을 넘기는 운영시간은 직접 확인해 주세요.";
        if (start.isBefore(open) || end.isAfter(close))
            throw conflict(place(name) + "방문 시간이 안내된 운영시간(" + info.hours().trim() + ")을 벗어나요. 하루 시작·종료 시간이나 체류시간을 조정해 주세요.");
        if (hasExceptions) return dayChecked + " · 운영시간 안 · 공휴일 등 그 밖의 휴무는 직접 확인해 주세요.";
        return "안내된 운영시간·정기휴무와 일치 · 임시 휴무와 방문 당일 운영 여부는 별도 확인해 주세요.";
    }

    /** 안내된 운영시간·정기휴무로 그 시간에 여는 것을 확인했는지. 정보가 없거나 자동 판단하지 못하면(확인 필요) false다. */
    public static boolean confirmedOpen(PlaceOperatingInfo info, LocalDate date, LocalTime start, LocalTime end) {
        try { return check("", info, date, start, end).startsWith("안내된 운영시간"); }
        catch (RecommendationException closed) { return false; }
    }

    public static String note(String name, PlaceOperatingInfo info, LocalDate date, LocalTime start, LocalTime end) {
        String status = check(name, info, date, start, end);
        if (info == null) return status;
        return status + "\n한국관광공사 TourAPI · 조회 " + info.fetchedAt()
            + "\n운영시간: " + value(info.hours()) + " / 휴무: " + value(info.closedDays())
            + "\n주차: " + value(info.parking())
            + ("32".equals(info.contentTypeId()) ? "\n입실: " + value(info.checkIn()) + " / 퇴실: " + value(info.checkOut()) : "");
    }
    private static String value(String text) { return text == null || text.isBlank() ? "정보 없음" : text; }
    // 어느 장소 때문에 일정을 만들지 못했는지 사용자가 알 수 있게 이름을 함께 알린다.
    private static String place(String name) { return name == null || name.isBlank() ? "" : "'" + name + "' "; }
    private static RecommendationException conflict(String message) { return new RecommendationException("OPERATING_CONFLICT", message); }
}
