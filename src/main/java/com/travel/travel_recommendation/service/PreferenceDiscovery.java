package com.travel.travel_recommendation.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.*;
import java.util.random.RandomGenerator;

/**
 * 선택형 여행 취향 탐색(SFR-02-05·06). 여행 장면이나 평소 모습을 고르는 질문과, 선택지에 붙인 태그의 단순 점수 규칙으로
 * 이번 여행의 취향을 도출한다. AI를 쓰지 않으므로 같은 선택에는 항상 같은 결과가 나온다.
 * 질문은 자유로운 소재로 묻되, 태그는 여행 취향(THEME) 키워드의 값(NATURE·SEA·REST·FOOD·CULTURE·ACTIVITY)만 쓴다.
 * 결과가 조건 입력의 '여행 취향'으로 그대로 들어가야 하기 때문이다.
 * 태그는 장면에 직접 드러난 취향만 붙인다(2026-11-30 정리). 예: 아쿠아리움은 문화·역사가 아니라 바다·체험, 디저트 가게는 휴식 없이 맛집만.
 * 장면에 없는 취향까지 붙이면 한 번 고른 답이 여러 취향에 1점씩 나눠 줘 결과가 흐려지기 때문이다.
 *
 * 여행 날짜(토요일)를 먼저 정하고, 스키·해수욕처럼 한 계절에만 할 수 있는 장면을 묻는 계절 질문은 그 계절 여행에만 묻는다(2026-12-01 사용자 결정).
 * 겨울·여름 여행이면 그 계절 낮에 하고 싶은 것을 첫 질문으로 묻고, 그 밖의 날짜면 시작 질문 중 하나를 무작위로 고른다(화면 담당).
 * 그 뒤 질문은 앞선 답으로 정해진다. 한 번에 최대 5개를 묻는다.
 */
public final class PreferenceDiscovery {
    private PreferenceDiscovery() {}

    public static final String NO_PREFERENCE = "ANY";
    public static final String SKIP = "SKIP";
    /** 한 번의 탐색에서 묻는 질문 수(요구분석서 3~5개). */
    public static final int MAX_QUESTIONS = 5;

    /** next는 이 선택지를 골랐을 때 이어서 물어볼 질문 ID이다. */
    public record Option(String id, String scene, List<String> tags, List<String> next) {}
    public record Question(String id, String prompt, List<Option> options) {}
    /** 도출된 취향 하나. reasons는 이 취향이 나온 선택 장면이다. */
    public record Preference(String tag, String name, int score, List<String> reasons) {}
    public record Result(List<Preference> preferences, int answered, int skipped) {
        public boolean empty() { return preferences.isEmpty(); }
    }
    /** 지난 답변 목록에 보여 줄 질문과 고른 답. step은 묻은 순서(0부터)이다. */
    public record AnswerSummary(int step, String prompt, String choice) {}

    /** 태그별 화면 이름. DB 키워드 이름과 같으며, 예시 목록(DB 없음)에서도 이 이름으로 찾는다. */
    public static final Map<String, String> TAG_NAMES = Map.of("NATURE", "자연", "SEA", "바다", "REST", "휴식",
        "FOOD", "맛집", "CULTURE", "문화·역사", "ACTIVITY", "체험·액티비티");
    private static final List<String> TAG_ORDER = List.of("SEA", "NATURE", "REST", "FOOD", "CULTURE", "ACTIVITY");

    private static Option option(String id, String scene, List<String> tags, String... next) {
        return new Option(id, scene, tags, List.of(next));
    }

    /** 계절 여행이 아닐 때 첫 질문으로 나올 수 있는 질문. 앞 답에서 이어갈 질문이 없을 때도 이 순서로 묻는다. */
    public static final List<String> START_IDS = List.of("PHOTO", "DAY_OFF", "MEMORY", "RAIN", "PLAYLIST");

    /**
     * 여행 날짜의 계절. 스키장이 여는 12~2월을 겨울로, 해수욕장이 여는 7~8월을 여름으로 본다. 그 밖의 달은 계절이 없다(null).
     * questions는 그 계절 여행에만 묻는 질문이며, 첫 번째(낮)를 첫 질문으로 묻는다. 예전의 '여름과 겨울 중' 질문은
     * 날짜가 먼저 정해져 고를 필요가 없어 뺐다.
     */
    public enum Season {
        SUMMER(List.of("SUMMER_DAY", "SUMMER_NIGHT"), 7, 8), WINTER(List.of("WINTER_DAY", "WINTER_NIGHT"), 12, 1, 2);
        private final List<String> questions; private final Set<Integer> months;
        Season(List<String> questions, Integer... months) { this.questions = questions; this.months = Set.of(months); }
        /** 출발일의 계절. 여름·겨울이 아니면 null이다. */
        public static Season of(LocalDate day) {
            return Arrays.stream(values()).filter(s -> s.months.contains(day.getMonthValue())).findFirst().orElse(null);
        }
    }

    /** 첫 질문 후보. 계절 여행이면 그 계절 낮 질문 하나, 아니면 시작 질문들이다. */
    public static List<String> startIds(Season season) {
        return season == null ? START_IDS : List.of(season.questions.getFirst());
    }

    /** 이번 여행에 물어도 되는 질문인지. 계절 질문은 그 계절 여행에만 묻는다. */
    private static boolean available(String questionId, Season season) {
        boolean seasonal = Arrays.stream(Season.values()).anyMatch(s -> s.questions.contains(questionId));
        return !seasonal || season != null && season.questions.contains(questionId);
    }

    public static final List<Question> QUESTIONS = List.of(
        // 시작 질문
        new Question("PHOTO", "여행 사진첩에 가장 많이 남는 사진은?", List.of(
            option("A", "탁 트인 풍경 사진", List.of("NATURE"), "VIEW_SPOT"),
            option("B", "그날 먹은 음식 사진", List.of("FOOD"), "MUST_EAT"))),
        new Question("DAY_OFF", "평소 쉬는 날엔 주로 뭘 하나요?", List.of(
            option("A", "밖에 나가 운동하거나 여기저기 돌아다니기", List.of("ACTIVITY"), "THRILL", "ANIMAL"),
            option("B", "집에서 영화 보며 푹 쉬기", List.of("REST"), "SECOND_MORNING", "INDOOR"))),
        new Question("MEMORY", "여행에서 오래 기억에 남는 순간은?", List.of(
            option("A", "처음 보는 풍경 앞에 섰을 때", List.of("NATURE"), "VIEW_SPOT", "WALK"),
            option("B", "그 동네 사람들이 사는 모습을 봤을 때", List.of("CULTURE"), "LOCAL_LIFE", "OLD_STREET"))),
        new Question("RAIN", "여행 중에 비가 온다면?", List.of(
            option("A", "우산 쓰고 비 오는 풍경 즐기기", List.of("NATURE", "REST"), "WALK", "NIGHT"),
            option("B", "박물관이나 실내 체험관으로 가기", List.of("CULTURE", "ACTIVITY"), "INDOOR", "ANIMAL"))),
        new Question("PLAYLIST", "여행길에 틀고 싶은 노래는?", List.of(
            option("A", "창문 열고 따라 부르는 신나는 노래", List.of("ACTIVITY"), "THRILL", "SUMMER_DAY"),
            option("B", "창밖을 보며 듣는 잔잔한 노래", List.of("REST"), "WALK", "SECOND_MORNING"))),

        // 계절 질문: 그 계절 여행에만 묻는다(Season)
        new Question("SUMMER_DAY", "여름 낮에 하고 싶은 건?", List.of(
            option("A", "해수욕장에서 물놀이나 서핑하기", List.of("SEA", "ACTIVITY"), "SEA_TIME"),
            option("B", "계곡 그늘에 발 담그고 쉬기", List.of("NATURE", "REST"), "WALK"))),
        new Question("SUMMER_NIGHT", "여름 저녁은 어떻게 보낼까요?", List.of(
            option("A", "야시장이나 해변 포차에서 먹거리 즐기기", List.of("FOOD", "SEA"), "MUST_EAT"),
            option("B", "선선한 강변을 산책하며 야경 보기", List.of("NATURE", "REST"), "NIGHT"))),
        new Question("WINTER_DAY", "겨울 낮에 하고 싶은 건?", List.of(
            option("A", "스키장이나 눈썰매장에서 신나게 놀기", List.of("ACTIVITY"), "THRILL"),
            option("B", "눈 쌓인 산사와 설경 명소를 천천히 걷기", List.of("NATURE", "CULTURE"), "MOUNTAIN"))),
        new Question("WINTER_NIGHT", "추운 겨울 저녁엔?", List.of(
            option("A", "온천이나 스파에서 몸 녹이기", List.of("REST"), "SECOND_MORNING"),
            option("B", "뜨끈한 국물 요리 맛집 찾아가기", List.of("FOOD"), "MUST_EAT"))),

        // 그 밖의 이어지는 질문
        new Question("VIEW_SPOT", "멋진 풍경을 본다면 어디가 좋아요?", List.of(
            option("A", "해 뜨는 바닷가", List.of("SEA"), "SEA_TIME"),
            option("B", "구름 걸린 산 정상", List.of("NATURE"), "MOUNTAIN"))),
        new Question("MUST_EAT", "여행지에서 꼭 먹어 보고 싶은 건?", List.of(
            option("A", "그 지역에서만 먹는 향토 음식", List.of("FOOD", "CULTURE"), "LOCAL_LIFE"),
            option("B", "줄 서서 먹는 빵과 디저트", List.of("FOOD"), "AFTERNOON"))),
        new Question("THRILL", "짜릿함은 어느 정도가 좋아요?", List.of(
            option("A", "짚라인이나 패러글라이딩처럼 심장 뛰는 체험", List.of("ACTIVITY"), "SEA_TIME"),
            option("B", "자전거나 레일바이크 정도면 충분", List.of("ACTIVITY", "NATURE"), "WALK"))),
        new Question("SECOND_MORNING", "여행 둘째 날 아침은?", List.of(
            option("A", "늦잠 자고 느지막이 브런치 먹기", List.of("REST", "FOOD"), "AFTERNOON"),
            option("B", "일출 보러 일찍 나가기", List.of("NATURE"), "VIEW_SPOT"))),
        new Question("LOCAL_LIFE", "여행지의 동네 분위기를 느끼려면?", List.of(
            option("A", "오일장이나 전통시장 구경하기", List.of("FOOD", "CULTURE"), "SOUVENIR"),
            option("B", "동네 작은 책방이나 공방 찾아가기", List.of("CULTURE", "REST"), "AFTERNOON"))),
        new Question("OLD_STREET", "옛 정취를 느낀다면?", List.of(
            option("A", "한옥마을이나 옛 거리 걸어 보기", List.of("CULTURE"), "SOUVENIR"),
            option("B", "고즈넉한 정원과 연못가에서 쉬기", List.of("CULTURE", "REST"), "WALK"))),
        new Question("INDOOR", "실내에서 시간을 보낸다면?", List.of(
            option("A", "박물관이나 미술관에서 전시 보기", List.of("CULTURE"), "OLD_STREET"),
            option("B", "방탈출이나 만들기 체험하기", List.of("ACTIVITY"), "SOUVENIR"))),
        new Question("WALK", "걷는 길을 고른다면?", List.of(
            option("A", "바다 옆 해안 산책로", List.of("SEA", "NATURE"), "SEA_TIME"),
            option("B", "숲속 휴양림 길", List.of("NATURE", "REST"), "MOUNTAIN"))),
        new Question("NIGHT", "해가 지면 무엇을 할까요?", List.of(
            option("A", "야경 명소 찾아가기", List.of("NATURE"), "VIEW_SPOT"),
            option("B", "동네 포차에서 한잔하기", List.of("FOOD"), "MUST_EAT"))),
        new Question("SEA_TIME", "바다에서 보내는 시간은?", List.of(
            option("A", "요트나 카약 같은 해양 체험하기", List.of("SEA", "ACTIVITY"), "ANIMAL"),
            option("B", "바다가 보이는 카페에서 느긋하게 쉬기", List.of("SEA", "REST"), "AFTERNOON"))),
        new Question("MOUNTAIN", "산에 간다면?", List.of(
            option("A", "케이블카를 타거나 정상에 올라 전망 보기", List.of("NATURE", "ACTIVITY"), "THRILL"),
            option("B", "오래된 산사와 문화재 둘러보기", List.of("NATURE", "CULTURE"), "OLD_STREET"))),
        new Question("AFTERNOON", "느긋한 오후를 보낸다면?", List.of(
            option("A", "전망 좋은 카페에서 책 읽기", List.of("REST"), "NIGHT"),
            option("B", "동네 빵집과 디저트 가게 찾아다니기", List.of("FOOD"), "LOCAL_LIFE"))),
        new Question("ANIMAL", "동물을 만날 수 있다면?", List.of(
            option("A", "아쿠아리움에서 바다 생물 보기", List.of("SEA", "ACTIVITY"), "INDOOR"),
            option("B", "목장에서 먹이 주기나 승마 체험하기", List.of("ACTIVITY", "NATURE"), "WALK"))),
        new Question("SOUVENIR", "기념품으로 챙기고 싶은 건?", List.of(
            option("A", "그 지역 특산 먹거리", List.of("FOOD"), "MUST_EAT"),
            option("B", "직접 만든 공예품", List.of("CULTURE", "ACTIVITY"), "INDOOR"))));

    /**
     * 지금까지의 답(묻는 순서대로)으로 다음 질문을 정한다. 가장 최근에 고른 선택지의 이어지는 질문을 먼저 보고,
     * 없으면 그 앞 답들, 그래도 없으면 아직 묻지 않은 시작 질문 순서로 고른다.
     * 상관없음·건너뛰기는 고른 선택지가 없으므로 이어지는 질문을 만들지 않는다. 다 물었으면 null이다.
     * 계절 여행이면 이어지는 질문이 없을 때 그 계절의 남은 질문을 먼저 묻고, 다른 계절의 질문은 묻지 않는다.
     */
    public static Question nextQuestion(SequencedMap<String, String> answers, Season season) {
        if (answers.size() >= MAX_QUESTIONS) return null;
        var candidates = new ArrayList<String>();
        for (var entry : answers.reversed().entrySet()) {
            var question = question(entry.getKey());
            if (question == null) continue;
            question.options().stream().filter(o -> o.id().equals(entry.getValue())).findFirst()
                .ifPresent(o -> candidates.addAll(o.next()));
        }
        if (season != null) candidates.addAll(season.questions);
        candidates.addAll(START_IDS);
        QUESTIONS.forEach(q -> candidates.add(q.id()));
        return candidates.stream().filter(id -> !answers.containsKey(id) && available(id, season)).findFirst()
            .map(PreferenceDiscovery::question).orElse(null);
    }

    /**
     * 답변은 묻는 순서대로 질문 ID → 선택지 ID(A·B), 상관없음(ANY), 건너뛰기(SKIP)이다.
     * 없는 질문·선택지와, 앞선 답으로는 나올 수 없는 질문은 거부한다.
     * 선택을 바꾸면 이전 점수를 누적하지 않도록 매번 답변 전체로 다시 계산한다.
     * season은 여행 날짜의 계절이다. 이번 여행에 묻지 않는 계절 질문의 답도 거부한다.
     */
    public static Result evaluate(SequencedMap<String, String> answers, Season season) {
        if (answers == null) answers = new LinkedHashMap<>();
        if (answers.size() > MAX_QUESTIONS) throw new IllegalArgumentException("Too many answers");
        var asked = new LinkedHashMap<String, String>();
        for (var entry : answers.entrySet()) {
            var question = question(entry.getKey());
            String value = entry.getValue();
            if (question == null || value == null || !(NO_PREFERENCE.equals(value) || SKIP.equals(value)
                    || question.options().stream().anyMatch(o -> o.id().equals(value))))
                throw new IllegalArgumentException("Unknown question or option");
            // 첫 질문은 이번 여행의 첫 질문 후보여야 하고, 그 뒤는 앞선 답으로 정해지는 질문이어야 한다.
            boolean reachable = asked.isEmpty() ? startIds(season).contains(question.id()) : question.equals(nextQuestion(asked, season));
            if (!reachable) throw new IllegalArgumentException("Question out of order");
            asked.put(entry.getKey(), value);
        }
        Map<String, Integer> scores = new HashMap<>(); Map<String, List<String>> reasons = new HashMap<>();
        int answered = 0;
        for (var entry : answers.entrySet()) {
            if (SKIP.equals(entry.getValue())) continue;
            answered++;
            // 상관없음은 답한 것으로 세되 어떤 취향에도 점수를 주지 않는다. 고르지 않은 쪽을 비선호로 보지 않는다.
            if (NO_PREFERENCE.equals(entry.getValue())) continue;
            var option = question(entry.getKey()).options().stream().filter(o -> o.id().equals(entry.getValue())).findFirst().orElseThrow();
            for (String tag : option.tags()) {
                scores.merge(tag, 1, Integer::sum);
                reasons.computeIfAbsent(tag, t -> new ArrayList<>()).add(option.scene());
            }
        }
        var preferences = scores.entrySet().stream()
            .sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
                .thenComparingInt(e -> TAG_ORDER.indexOf(e.getKey())))
            .map(e -> new Preference(e.getKey(), TAG_NAMES.get(e.getKey()), e.getValue(), List.copyOf(reasons.get(e.getKey()))))
            .toList();
        // 건너뛴 질문과 아직 묻지 않은 질문은 모두 건너뛴 것으로 센다.
        return new Result(preferences, answered, MAX_QUESTIONS - answered);
    }

    /** 지난 답변 목록. 해당 질문으로 돌아가 답을 고칠 수 있게 순서를 함께 준다. */
    public static List<AnswerSummary> summarize(SequencedMap<String, String> answers) {
        var summaries = new ArrayList<AnswerSummary>();
        for (var entry : answers.entrySet()) {
            var question = question(entry.getKey());
            String choice = switch (entry.getValue()) {
                case NO_PREFERENCE -> "상관없음";
                case SKIP -> "건너뛰기";
                default -> question.options().stream().filter(o -> o.id().equals(entry.getValue())).findFirst().orElseThrow().scene();
            };
            summaries.add(new AnswerSummary(summaries.size(), question.prompt(), choice));
        }
        return summaries;
    }

    /**
     * 취향 찾기를 시작할 때 여행 날짜로 오늘부터 7~30일 뒤 사이의 토요일 하나를 무작위로 고른다(토·일 1박 2일).
     * 이 날짜의 계절로 계절 질문을 고르므로, 고른 답에 따라 날짜를 옮기지 않는다(2026-12-01).
     */
    public static LocalDate pickWeekend(LocalDate today, RandomGenerator random) {
        var saturdays = saturdays(today.plusDays(7), today.plusDays(30));
        return saturdays.get(random.nextInt(saturdays.size()));
    }

    /** 세션에 둔 날짜를 계속 써도 되는지. 오래 열어 둔 세션이면 7~30일 뒤 범위를 벗어날 수 있다. */
    public static boolean weekendFits(LocalDate saturday, LocalDate today) {
        return !saturday.isBefore(today.plusDays(7)) && !saturday.isAfter(today.plusDays(30));
    }

    private static List<LocalDate> saturdays(LocalDate from, LocalDate to) {
        if (to.isBefore(from)) return List.of();
        return from.datesUntil(to.plusDays(1)).filter(day -> day.getDayOfWeek() == DayOfWeek.SATURDAY).toList();
    }

    /** 여행 문장에 넣을 장면: 점수가 높은 취향 3개의 근거 장면 중 2개까지. */
    private static List<String> sentenceScenes(Result result) {
        // 시작 질문(노래·쉬는 날 같은 평소 모습)보다 이어지는 질문의 장면이 실제 여행 활동에 가까우므로 먼저 넣는다.
        var startScenes = START_IDS.stream().flatMap(id -> question(id).options().stream()).map(Option::scene).toList();
        return result.preferences().stream().limit(3).flatMap(p -> p.reasons().stream()).distinct()
            .sorted(Comparator.comparing(startScenes::contains)).limit(2).toList();
    }

    /**
     * 탐색 결과와 고른 주말로 AI에게 보낼 여행 문장을 만든다. 점수가 높은 취향 3개와 그 근거 장면 2개까지 넣는다.
     * 지역은 묻지 않았으므로 넣지 않는다(전국에서 추천). 사용자가 화면에서 고쳐서 보낼 수 있다.
     */
    public static String tripSentence(Result result, LocalDate saturday) {
        var sentence = new StringBuilder(dateSentence(saturday));
        var top = result.preferences().stream().limit(3).toList();
        if (!top.isEmpty()) {
            sentence.append(' ').append(String.join(", ", top.stream().map(Preference::name).toList()))
                .append(" 위주로 즐길 수 있는 곳이면 좋겠어요.");
            var scenes = sentenceScenes(result).stream().map(s -> "'" + s + "'").toList();
            sentence.append(" 특히 ").append(String.join(", ", scenes)).append(" 같은 여행이 끌려요.");
        }
        return sentence.toString();
    }

    /** AI가 정리한 바람(request)에 날짜 문장을 붙인 추천 문장. 날짜는 AI가 아니라 서버가 고른 주말로 정한다. */
    public static String tripSentence(String request, LocalDate saturday) {
        return dateSentence(saturday) + " " + request;
    }

    private static String dateSentence(LocalDate saturday) {
        var sunday = saturday.plusDays(1);
        return "%d년 %d월 %d일 토요일부터 %d월 %d일 일요일까지 1박 2일로 국내 여행을 가고 싶어요.".formatted(
            saturday.getYear(), saturday.getMonthValue(), saturday.getDayOfMonth(), sunday.getMonthValue(), sunday.getDayOfMonth());
    }

    /**
     * AI에게 보낼 답변 글. 질문마다 두 보기와 고른 답을 한 줄로 적는다. 건너뛴 질문은 뺀다.
     * 고르지 않은 보기도 함께 보내야 AI가 '둘 중 이쪽을 골랐다'는 맥락을 안다.
     */
    public static String aiInput(SequencedMap<String, String> answers) {
        var lines = new ArrayList<String>();
        for (var entry : answers.entrySet()) {
            if (SKIP.equals(entry.getValue())) continue;
            var question = question(entry.getKey());
            String choice = NO_PREFERENCE.equals(entry.getValue()) ? "상관없음"
                : question.options().stream().filter(o -> o.id().equals(entry.getValue())).findFirst().orElseThrow().scene();
            lines.add("%d. %s (보기: %s / %s) → 고른 답: %s".formatted(lines.size() + 1, question.prompt(),
                question.options().get(0).scene(), question.options().get(1).scene(), choice));
        }
        return String.join("\n", lines);
    }

    public static Question question(String id) {
        return QUESTIONS.stream().filter(q -> q.id().equals(id)).findFirst().orElse(null);
    }
}
