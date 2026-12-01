package com.travel.travel_recommendation.service;

import com.travel.travel_recommendation.service.PreferenceDiscovery.Preference;
import com.travel.travel_recommendation.service.PreferenceDiscovery.Season;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class PreferenceDiscoveryTests {
    /** 여름·겨울이 아닌 날짜의 여행(계절 질문을 묻지 않는다). */
    private static final Season NO_SEASON = null;
    private static final List<String> SEASON_QUESTIONS = List.of("SUMMER_DAY", "SUMMER_NIGHT", "WINTER_DAY", "WINTER_NIGHT");

    /** 질문 ID, 답을 번갈아 받아 묻는 순서대로 담는다. */
    private static LinkedHashMap<String, String> answers(String... pairs) {
        var answers = new LinkedHashMap<String, String>();
        for (int i = 0; i < pairs.length; i += 2) answers.put(pairs[i], pairs[i + 1]);
        return answers;
    }

    /** 이 계절 여행에서 실제로 나올 수 있는 질문 전부. 첫 질문부터 A·B(첫 질문은 상관없음까지)를 모두 골라 본다. */
    private static Set<String> askableQuestions(Season season) {
        var asked = new HashSet<String>();
        var paths = new ArrayDeque<LinkedHashMap<String, String>>();
        for (String first : PreferenceDiscovery.startIds(season))
            for (String choice : List.of("A", "B", "ANY")) paths.add(answers(first, choice));
        while (!paths.isEmpty()) {
            var path = paths.poll();
            PreferenceDiscovery.evaluate(path, season);
            asked.addAll(path.keySet());
            var next = PreferenceDiscovery.nextQuestion(path, season);
            if (next == null) continue;
            for (String choice : List.of("A", "B")) {
                var more = new LinkedHashMap<>(path);
                more.put(next.id(), choice);
                paths.add(more);
            }
        }
        return asked;
    }

    @Test void followUpQuestionsDependOnChosenAnswer() {
        // 가장 최근 답의 이어지는 질문이 먼저이고, 그다음 앞 답의 남은 질문을 묻는다.
        assertThat(PreferenceDiscovery.nextQuestion(answers("SUMMER_DAY", "A"), Season.SUMMER).id()).isEqualTo("SEA_TIME");
        assertThat(PreferenceDiscovery.nextQuestion(answers("SUMMER_DAY", "A", "SEA_TIME", "B", "AFTERNOON", "A"), Season.SUMMER).id())
            .isEqualTo("NIGHT");
        // 상관없음·건너뛰기는 이어지는 질문이 없어, 계절 여행이면 그 계절의 남은 질문을, 아니면 다른 시작 질문을 묻는다.
        assertThat(PreferenceDiscovery.nextQuestion(answers("WINTER_DAY", "SKIP"), Season.WINTER).id()).isEqualTo("WINTER_NIGHT");
        assertThat(PreferenceDiscovery.nextQuestion(answers("PHOTO", "ANY"), NO_SEASON).id()).isEqualTo("DAY_OFF");
    }

    // 스키·해수욕처럼 한 계절에만 하는 장면은 그 계절 여행에만 묻는다(2026-12-01 사용자 결정).
    @Test void seasonQuestionsAreAskedOnlyOnTripsInThatSeason() {
        assertThat(Season.of(LocalDate.of(2026, 12, 12))).isEqualTo(Season.WINTER);
        assertThat(Season.of(LocalDate.of(2027, 2, 27))).isEqualTo(Season.WINTER);
        assertThat(Season.of(LocalDate.of(2026, 7, 4))).isEqualTo(Season.SUMMER);
        assertThat(Season.of(LocalDate.of(2026, 6, 27))).isNull();
        assertThat(Season.of(LocalDate.of(2026, 10, 10))).isNull();
        // 계절 여행은 그 계절 낮 질문부터 묻는다. '여름과 겨울 중' 질문은 없다.
        assertThat(PreferenceDiscovery.startIds(Season.WINTER)).containsExactly("WINTER_DAY");
        assertThat(PreferenceDiscovery.startIds(Season.SUMMER)).containsExactly("SUMMER_DAY");
        assertThat(PreferenceDiscovery.startIds(NO_SEASON)).doesNotContainAnyElementsOf(SEASON_QUESTIONS).doesNotContain("SEASON");
        // 어떤 답을 골라도 다른 계절의 질문은 나오지 않는다.
        assertThat(askableQuestions(NO_SEASON)).doesNotContainAnyElementsOf(SEASON_QUESTIONS);
        assertThat(askableQuestions(Season.WINTER)).contains("WINTER_DAY", "WINTER_NIGHT").doesNotContain("SUMMER_DAY", "SUMMER_NIGHT");
        assertThat(askableQuestions(Season.SUMMER)).contains("SUMMER_DAY", "SUMMER_NIGHT").doesNotContain("WINTER_DAY", "WINTER_NIGHT");
        // 계절이 맞지 않는 답은 거부한다.
        assertThatThrownBy(() -> PreferenceDiscovery.evaluate(answers("WINTER_DAY", "A"), NO_SEASON)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PreferenceDiscovery.evaluate(answers("WINTER_DAY", "A"), Season.SUMMER)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PreferenceDiscovery.evaluate(answers("PHOTO", "A"), Season.WINTER)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PreferenceDiscovery.evaluate(answers("PLAYLIST", "A", "THRILL", "SKIP", "SUMMER_DAY", "A"), NO_SEASON))
            .isInstanceOf(IllegalArgumentException.class);
        // 겨울 여행에서 스키를 고르는 흐름(시연 흐름)은 그대로 이어진다.
        assertThat(PreferenceDiscovery.evaluate(answers("WINTER_DAY", "A", "THRILL", "B", "WALK", "A", "SEA_TIME", "B", "AFTERNOON", "A"),
            Season.WINTER).answered()).isEqualTo(5);
    }

    @Test void asksAtMostFiveQuestions() {
        var full = answers("SUMMER_DAY", "A", "SEA_TIME", "B", "AFTERNOON", "A", "NIGHT", "B", "MUST_EAT", "A");
        assertThat(PreferenceDiscovery.nextQuestion(full, Season.SUMMER)).isNull();
        var result = PreferenceDiscovery.evaluate(full, Season.SUMMER);
        assertThat(result.answered()).isEqualTo(5);
        assertThat(result.skipped()).isZero();
    }

    @Test void scoresTagsOfChosenScenesAndExplainsWhy() {
        var result = PreferenceDiscovery.evaluate(answers("SUMMER_DAY", "A", "SEA_TIME", "B"), Season.SUMMER);
        assertThat(result.answered()).isEqualTo(2);
        // 묻지 않은 질문도 건너뛴 것으로 센다.
        assertThat(result.skipped()).isEqualTo(3);
        assertThat(result.preferences()).extracting(Preference::tag, Preference::score)
            .containsExactly(tuple("SEA", 2), tuple("REST", 1), tuple("ACTIVITY", 1));
        assertThat(result.preferences().getFirst().reasons()).containsExactly(
            "해수욕장에서 물놀이나 서핑하기", "바다가 보이는 카페에서 느긋하게 쉬기");
    }

    @Test void sameAnswersGiveSameResultAndChangedAnswersAreRecalculated() {
        var answers = answers("PHOTO", "B", "MUST_EAT", "A");
        assertThat(PreferenceDiscovery.evaluate(answers, NO_SEASON)).isEqualTo(PreferenceDiscovery.evaluate(new LinkedHashMap<>(answers), NO_SEASON));
        assertThat(PreferenceDiscovery.evaluate(answers, NO_SEASON).preferences()).extracting(Preference::tag, Preference::score)
            .containsExactly(tuple("FOOD", 2), tuple("CULTURE", 1));
        // 선택을 바꾸면 이전 점수가 남지 않는다(디저트는 맛집만 2026-11-30).
        assertThat(PreferenceDiscovery.evaluate(answers("PHOTO", "B", "MUST_EAT", "B"), NO_SEASON).preferences())
            .extracting(Preference::tag, Preference::score).containsExactly(tuple("FOOD", 2));
    }

    // 태그는 장면에 드러난 취향만 붙인다(2026-11-30). 아쿠아리움·방탈출은 문화·역사로 세지 않는다.
    @Test void sceneTagsMatchWhatTheSceneShows() {
        var result = PreferenceDiscovery.evaluate(answers("DAY_OFF", "A", "THRILL", "A", "SEA_TIME", "A", "ANIMAL", "A", "INDOOR", "B"), NO_SEASON);
        assertThat(result.preferences()).extracting(Preference::tag, Preference::score)
            .containsExactly(tuple("ACTIVITY", 5), tuple("SEA", 2));
    }

    @Test void skippingOrNoPreferenceDoesNotInventPreferences() {
        assertThat(PreferenceDiscovery.evaluate(answers(), NO_SEASON).empty()).isTrue();
        var none = PreferenceDiscovery.evaluate(answers("PHOTO", "ANY", "DAY_OFF", "ANY", "MEMORY", "SKIP"), NO_SEASON);
        assertThat(none.empty()).isTrue();
        assertThat(none.answered()).isEqualTo(2);
        assertThat(none.skipped()).isEqualTo(3);
    }

    @Test void rejectsForgedQuestionOptionOrOrder() {
        assertThatThrownBy(() -> PreferenceDiscovery.evaluate(answers("NOPE", "A"), NO_SEASON)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PreferenceDiscovery.evaluate(answers("PHOTO", "C"), NO_SEASON)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PreferenceDiscovery.evaluate(answers("PHOTO", null), NO_SEASON)).isInstanceOf(IllegalArgumentException.class);
        // 예전 '여름과 겨울 중' 질문의 답은 더 이상 받지 않는다.
        assertThatThrownBy(() -> PreferenceDiscovery.evaluate(answers("SEASON", "B"), Season.WINTER)).isInstanceOf(IllegalArgumentException.class);
        // 이어지는 질문으로 시작하거나, 앞 답으로는 나올 수 없는 질문을 끼워 넣으면 거부한다.
        assertThatThrownBy(() -> PreferenceDiscovery.evaluate(answers("MUST_EAT", "A"), NO_SEASON)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PreferenceDiscovery.evaluate(answers("PHOTO", "B", "WALK", "A"), NO_SEASON)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void pickedWeekendIsASaturdayOneWeekToOneMonthAhead() {
        var today = LocalDate.of(2026, 9, 29); // 화요일
        var seen = new HashSet<LocalDate>();
        var random = new java.util.Random(1);
        for (int i = 0; i < 200; i++) {
            var saturday = PreferenceDiscovery.pickWeekend(today, random);
            assertThat(saturday.getDayOfWeek()).isEqualTo(java.time.DayOfWeek.SATURDAY);
            assertThat(saturday).isBetween(today.plusDays(7), today.plusDays(30));
            assertThat(PreferenceDiscovery.weekendFits(saturday, today)).isTrue();
            seen.add(saturday);
        }
        // 10월 10·17·24일 중에서 고른다(10월 3일은 7일 안이라 제외).
        assertThat(seen).containsExactlyInAnyOrder(LocalDate.of(2026, 10, 10), LocalDate.of(2026, 10, 17), LocalDate.of(2026, 10, 24));
        // 오래 열어 둔 세션의 날짜가 7~30일 범위를 벗어났으면 다시 고른다.
        assertThat(PreferenceDiscovery.weekendFits(LocalDate.of(2026, 10, 3), today)).isFalse();
        assertThat(PreferenceDiscovery.weekendFits(LocalDate.of(2026, 11, 7), today)).isFalse();
    }

    @Test void tripSentenceHasDatesTopPreferencesAndScenes() {
        var saturday = LocalDate.of(2026, 8, 1);
        var result = PreferenceDiscovery.evaluate(answers("SUMMER_DAY", "A", "SEA_TIME", "B"), Season.SUMMER);
        assertThat(PreferenceDiscovery.tripSentence(result, saturday)).isEqualTo(
            "2026년 8월 1일 토요일부터 8월 2일 일요일까지 1박 2일로 국내 여행을 가고 싶어요. 바다, 휴식, 체험·액티비티 위주로 즐길 수 있는 곳이면 좋겠어요."
            + " 특히 '해수욕장에서 물놀이나 서핑하기', '바다가 보이는 카페에서 느긋하게 쉬기' 같은 여행이 끌려요.");
        // 이어지는 질문의 장면이 없으면 시작 질문 장면을 쓴다.
        assertThat(PreferenceDiscovery.tripSentence(PreferenceDiscovery.evaluate(answers("PHOTO", "A"), NO_SEASON), saturday))
            .endsWith("특히 '탁 트인 풍경 사진' 같은 여행이 끌려요.");
        // 취향이 없으면 날짜만 넣고 취향을 지어내지 않는다.
        assertThat(PreferenceDiscovery.tripSentence(PreferenceDiscovery.evaluate(answers("PHOTO", "SKIP"), NO_SEASON), saturday))
            .isEqualTo("2026년 8월 1일 토요일부터 8월 2일 일요일까지 1박 2일로 국내 여행을 가고 싶어요.");
    }

    @Test void everyQuestionIsWellFormed() {
        var ids = PreferenceDiscovery.QUESTIONS.stream().map(PreferenceDiscovery.Question::id).toList();
        assertThat(ids).doesNotHaveDuplicates().containsAll(PreferenceDiscovery.START_IDS).containsAll(SEASON_QUESTIONS);
        PreferenceDiscovery.QUESTIONS.forEach(q -> {
            assertThat(q.options()).hasSize(2);
            q.options().forEach(o -> {
                assertThat(PreferenceDiscovery.TAG_NAMES).containsKeys(o.tags().toArray(String[]::new));
                assertThat(ids).containsAll(o.next());
                // 화면은 질문·선택지 ID로 그림을 찾으므로 선택지마다 그림 파일이 있어야 한다.
                String image = "/static/images/discover/" + (q.id() + "-" + o.id()).toLowerCase() + ".jpg";
                assertThat(getClass().getResource(image)).as(image).isNotNull();
            });
        });
        // 시작 질문과 계절 질문(계절 여행에서 바로 묻는다)이 아닌 질문은 모두 어떤 선택지에서 이어진다.
        var linked = new HashSet<String>();
        PreferenceDiscovery.QUESTIONS.forEach(q -> q.options().forEach(o -> linked.addAll(o.next())));
        ids.stream().filter(id -> !PreferenceDiscovery.START_IDS.contains(id) && !SEASON_QUESTIONS.contains(id))
            .forEach(id -> assertThat(linked).contains(id));
    }
}
