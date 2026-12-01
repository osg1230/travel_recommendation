package com.travel.travel_recommendation;

import com.travel.travel_recommendation.controller.PreferenceDiscoveryController;
import com.travel.travel_recommendation.dto.TravelConditionForm;
import com.travel.travel_recommendation.service.OpenAiTasteClient;
import com.travel.travel_recommendation.service.PreferenceDiscovery;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 선택형 취향 탐색 화면(SFR-02-05·06). DB 없는 기본 프로필의 예시 선택지(이름 값)로 확인한다. */
@SpringBootTest
@AutoConfigureMockMvc
class PreferenceDiscoveryControllerTests {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    @Autowired MockMvc mvc;
    // 기본은 키가 없는 상태(configured=false)처럼 동작한다. AI 테마를 쓰는 테스트에서만 값을 정한다.
    @MockitoBean OpenAiTasteClient tasteClient;
    // 오늘 날짜를 정해 여행 날짜의 계절을 고정한다. 테스트를 돌리는 달에 따라 질문이 달라지지 않게 한다.
    @MockitoBean Clock clock;

    /** 기본은 9월 29일. 여행 날짜가 10월이라 계절 질문을 묻지 않는다. */
    @BeforeEach void setToday() { today(LocalDate.of(2026, 9, 29)); }
    private void today(LocalDate day) {
        when(clock.instant()).thenReturn(day.atStartOfDay(SEOUL).toInstant());
        when(clock.getZone()).thenReturn(SEOUL);
    }

    /** 첫 질문을 정한 세션. 실제로는 시작 질문 중 무작위로 고른다. */
    private static MockHttpSession startingWith(String first) {
        var session = new MockHttpSession();
        session.setAttribute(PreferenceDiscoveryController.FIRST_KEY, first);
        return session;
    }

    private void answer(MockHttpSession session, int step, String question, String answer) throws Exception {
        mvc.perform(post("/travel/conditions/discover").session(session).with(csrf())
            .param("question", question).param("answer", answer).param("step", String.valueOf(step)))
            .andExpect(status().is3xxRedirection());
    }

    @Test void firstQuestionIsRandomStartQuestionWithSkipAndNoPreferenceChoices() throws Exception {
        var session = new MockHttpSession();
        mvc.perform(get("/travel/conditions/discover").session(session)).andExpect(status().isOk())
            .andExpect(content().string(containsString("상관없음")))
            .andExpect(content().string(containsString("건너뛰기")));
        // 첫 질문을 고르기 전에 여행 날짜(7~30일 뒤 토요일)를 먼저 정한다. 10월 여행이라 계절 질문은 첫 질문이 아니다.
        var saturday = (LocalDate) session.getAttribute(PreferenceDiscoveryController.WEEKEND_KEY);
        assertThat(saturday.getDayOfWeek()).isEqualTo(DayOfWeek.SATURDAY);
        assertThat(saturday).isBetween(LocalDate.of(2026, 10, 6), LocalDate.of(2026, 10, 29));
        var first = (String) session.getAttribute(PreferenceDiscoveryController.FIRST_KEY);
        assertThat(PreferenceDiscovery.START_IDS).contains(first);
        // 새로고침해도 같은 첫 질문이 나온다.
        mvc.perform(get("/travel/conditions/discover").session(session))
            .andExpect(model().attribute("question", PreferenceDiscovery.question(first)));
        mvc.perform(get("/travel/conditions")).andExpect(content().string(containsString("/travel/conditions/discover")));
    }

    // 스키처럼 겨울에만 하는 장면은 겨울 여행에만 묻는다(2026-12-01 사용자 결정).
    @Test void winterTripAsksWinterQuestionFirstAndNeverSummerOnes() throws Exception {
        today(LocalDate.of(2026, 11, 30));
        var session = new MockHttpSession();
        // 예전 '여름과 겨울 중' 질문에 답해 둔 세션은 답을 버리고 처음부터 묻는다.
        var old = new LinkedHashMap<String, String>();
        old.put("SEASON", "B");
        session.setAttribute(PreferenceDiscoveryController.ANSWERS_KEY, old);
        mvc.perform(get("/travel/conditions/discover").session(session)).andExpect(status().isOk())
            .andExpect(model().attribute("question", PreferenceDiscovery.question("WINTER_DAY")))
            .andExpect(model().attribute("step", 0))
            .andExpect(content().string(containsString("스키장이나 눈썰매장에서 신나게 놀기")))
            .andExpect(content().string(not(containsString("여름과 겨울 중"))));
        assertThat(session.getAttribute(PreferenceDiscoveryController.ANSWERS_KEY)).isNull();
        assertThat((LocalDate) session.getAttribute(PreferenceDiscoveryController.WEEKEND_KEY)).isBetween(LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 30));
        // 여름 질문을 끼워 넣으면 거부한다.
        mvc.perform(post("/travel/conditions/discover").session(session).with(csrf())
            .param("question", "SUMMER_DAY").param("answer", "A").param("step", "0")).andExpect(status().isBadRequest());
        answer(session, 0, "WINTER_DAY", "A");
        mvc.perform(get("/travel/conditions/discover").session(session))
            .andExpect(model().attribute("question", PreferenceDiscovery.question("THRILL")));
    }

    @Test void nextQuestionFollowsChosenAnswer() throws Exception {
        var session = startingWith("PHOTO");
        mvc.perform(get("/travel/conditions/discover").session(session))
            // 정적 파일 이름에는 내용 해시가 붙는다(photo-a-<해시>.jpg).
            .andExpect(content().string(containsString("/images/discover/photo-a-")));
        // 비회원도 그림을 받을 수 있다.
        mvc.perform(get("/images/discover/photo-a.jpg")).andExpect(status().isOk());
        answer(session, 0, "PHOTO", "A");
        mvc.perform(get("/travel/conditions/discover").session(session))
            .andExpect(content().string(containsString("멋진 풍경을 본다면 어디가 좋아요?")))
            .andExpect(content().string(containsString("여행 사진첩에 가장 많이 남는 사진은? → 탁 트인 풍경 사진")));
        // 앞 답을 바꾸면 그 뒤 답은 지우고 바뀐 답에 맞는 질문이 이어진다.
        answer(session, 1, "VIEW_SPOT", "A");
        answer(session, 0, "PHOTO", "B");
        mvc.perform(get("/travel/conditions/discover").session(session))
            .andExpect(model().attribute("question", PreferenceDiscovery.question("MUST_EAT")))
            .andExpect(model().attribute("step", 1));
    }

    @Test void resultAfterFiveAnswersExplainsScores() throws Exception {
        var session = startingWith("MEMORY");
        answer(session, 0, "MEMORY", "A");
        answer(session, 1, "VIEW_SPOT", "A");
        answer(session, 2, "SEA_TIME", "B");
        answer(session, 3, "AFTERNOON", "A");
        mvc.perform(post("/travel/conditions/discover").session(session).with(csrf())
            .param("question", "NIGHT").param("answer", "SKIP").param("step", "4"))
            .andExpect(redirectedUrl("/travel/conditions/discover/result"));
        mvc.perform(get("/travel/conditions/discover/result/detail").session(session)).andExpect(status().isOk())
            .andExpect(content().string(containsString("바다 · 2점")))
            .andExpect(content().string(containsString("고른 장면: 해 뜨는 바닷가")))
            .andExpect(model().attribute("preselected", contains("바다", "휴식", "자연")));
    }

    @Test void resultAsksBeforeSendingTheSentenceToRecommendation() throws Exception {
        var session = startingWith("PHOTO");
        answer(session, 0, "PHOTO", "A");
        // 테스트 설정에는 AI 키가 없으므로 규칙으로 만든 문장을 쓴다. 바로 보내지 않고 '좋아요'를 눌러야 보낸다.
        var page = mvc.perform(get("/travel/conditions/discover/result").session(session)).andExpect(status().isOk())
            .andExpect(view().name("travel/discover-go"))
            .andExpect(content().string(containsString("action=\"/travel/conditions/recommend\"")))
            .andExpect(content().string(not(containsString("data-auto-submit"))))
            .andExpect(content().string(containsString("좋아요, 이 취향으로 추천받기")))
            .andExpect(content().string(containsString("아니에요")))
            .andExpect(content().string(not(containsString("처음부터 다시 고르기"))))
            .andExpect(model().attribute("taste", nullValue()))
            .andExpect(model().attribute("tripSentence", containsString("1박 2일로 국내 여행을 가고 싶어요. 자연 위주로")))
            .andReturn();
        // 추천 요청이 받아들이도록 조건 입력과 같은 입력 토큰을 발급하고, 처음에 정한 여행 날짜를 알려 준다.
        var html = page.getResponse().getContentAsString();
        assertThat(html).contains((String) session.getAttribute("travelInputToken"));
        var saturday = (LocalDate) session.getAttribute(PreferenceDiscoveryController.WEEKEND_KEY);
        assertThat(html).contains(saturday.getMonthValue() + "월 " + saturday.getDayOfMonth() + "일(토)부터 1박 2일");
        // '아니에요'를 누르면 같은 화면에서 처음부터 다시 고를지, 조건을 직접 고를지 고르게 한다.
        mvc.perform(get("/travel/conditions/discover/result").param("retry", "true").session(session)).andExpect(status().isOk())
            .andExpect(content().string(containsString("처음부터 다시 고르기")))
            .andExpect(content().string(containsString("action=\"/travel/conditions/discover/reset\"")))
            .andExpect(content().string(containsString("조건 직접 고르기")));
        assertThat(session.getAttribute(PreferenceDiscoveryController.WEEKEND_KEY)).isEqualTo(saturday);
        // 문장을 고치는 화면은 따로 열 수 있다.
        mvc.perform(get("/travel/conditions/discover/result/detail").session(session)).andExpect(status().isOk())
            .andExpect(content().string(containsString("이 문장으로 바로 추천받기")));
    }

    @Test void aiThemeIsShownWithoutRepeatingAnswersAndBecomesTheSentence() throws Exception {
        today(LocalDate.of(2026, 11, 30));
        when(tasteClient.configured()).thenReturn(true);
        when(tasteClient.taste(anyString())).thenReturn(new OpenAiTasteClient.Taste("활기찬 낮, 느긋한 저녁의 겨울 여행",
            "낮에는 겨울다운 활동으로 기분 전환을 하는 여행이에요. 눈과 바다를 가까이 둘 수 있는 곳 위주로 찾아볼게요.",
            "스키를 신나게 타고 저녁에는 따뜻한 곳에서 쉬고 싶어요."));
        var session = new MockHttpSession();
        mvc.perform(get("/travel/conditions/discover").session(session));
        answer(session, 0, "WINTER_DAY", "A");
        mvc.perform(get("/travel/conditions/discover/result").session(session)).andExpect(status().isOk())
            .andExpect(content().string(containsString("이번 여행, 이런 테마는 어때요?")))
            .andExpect(content().string(containsString("활기찬 낮, 느긋한 저녁의 겨울 여행")))
            .andExpect(content().string(containsString("눈과 바다를 가까이 둘 수 있는 곳 위주로 찾아볼게요.")))
            .andExpect(content().string(containsString("좋아요, 이 테마로 추천받기")))
            // 고른 답(선택지 문구)은 화면에 다시 늘어놓지 않는다.
            .andExpect(content().string(not(containsString("스키장이나 눈썰매장에서 신나게 놀기"))))
            .andExpect(model().attribute("tripSentence", allOf(containsString("1박 2일로 국내 여행을 가고 싶어요."),
                org.hamcrest.Matchers.endsWith("스키를 신나게 타고 저녁에는 따뜻한 곳에서 쉬고 싶어요."))));
        // AI에는 질문·두 보기·고른 답만 보낸다. '아니에요'로 같은 답의 화면을 다시 열면 AI를 다시 부르지 않는다.
        verify(tasteClient).taste("1. 겨울 낮에 하고 싶은 건? (보기: 스키장이나 눈썰매장에서 신나게 놀기 / 눈 쌓인 산사와 설경 명소를 천천히 걷기) → 고른 답: 스키장이나 눈썰매장에서 신나게 놀기");
        mvc.perform(get("/travel/conditions/discover/result").param("retry", "true").session(session))
            .andExpect(content().string(containsString("테마를 다시 찾아볼까요?")));
        verify(tasteClient, times(1)).taste(anyString());
    }

    @Test void forgedQuestionOptionOrOrderIsRejected() throws Exception {
        var session = startingWith("PHOTO");
        mvc.perform(post("/travel/conditions/discover").session(session).with(csrf())
            .param("question", "PHOTO").param("answer", "Z").param("step", "0")).andExpect(status().isBadRequest());
        mvc.perform(post("/travel/conditions/discover").session(session).with(csrf())
            .param("question", "SUMMER_DAY").param("answer", "A").param("step", "0")).andExpect(status().isBadRequest())
            .andExpect(content().string(containsString("화면에 없는 질문")));
        // 예전 '여름과 겨울 중' 질문은 더 이상 받지 않는다.
        mvc.perform(post("/travel/conditions/discover").session(session).with(csrf())
            .param("question", "SEASON").param("answer", "A").param("step", "0")).andExpect(status().isBadRequest());
        mvc.perform(post("/travel/conditions/discover").session(session).with(csrf())
            .param("question", "PHOTO").param("answer", "A").param("step", "3")).andExpect(status().isBadRequest());
        mvc.perform(post("/travel/conditions/discover").session(session)
            .param("question", "PHOTO").param("answer", "A").param("step", "0")).andExpect(status().isForbidden());
    }

    @Test void allSkippedDoesNotInventPreferences() throws Exception {
        var session = startingWith("PHOTO");
        answer(session, 0, "PHOTO", "SKIP");
        answer(session, 1, "DAY_OFF", "ANY");
        // 취향이 없으면 테마를 묻지 않고 결과 화면에서 안내한다.
        mvc.perform(get("/travel/conditions/discover/result").session(session)).andExpect(status().isOk())
            .andExpect(view().name("travel/discover-result"))
            .andExpect(content().string(containsString("도출된 취향이 없어요")))
            .andExpect(model().attribute("preselected", empty()));
        mvc.perform(post("/travel/conditions/discover/apply").session(session).with(csrf()))
            .andExpect(redirectedUrl("/travel/conditions"))
            .andExpect(flash().attribute("discoveryMessage", containsString("고른 취향 없이")));
    }

    @Test void resetStartsOverWithNewFirstQuestionButKeepsTheTripDate() throws Exception {
        var session = startingWith("PHOTO");
        answer(session, 0, "PHOTO", "A");
        var saturday = session.getAttribute(PreferenceDiscoveryController.WEEKEND_KEY);
        mvc.perform(post("/travel/conditions/discover/reset").session(session).with(csrf()))
            .andExpect(redirectedUrl("/travel/conditions/discover"));
        assertThat(session.getAttribute(PreferenceDiscoveryController.ANSWERS_KEY)).isNull();
        assertThat(session.getAttribute(PreferenceDiscoveryController.FIRST_KEY)).isNull();
        // 날짜는 답과 상관없이 정한 것이라, 다시 해도 같은 계절의 질문이 나오도록 그대로 둔다.
        assertThat(session.getAttribute(PreferenceDiscoveryController.WEEKEND_KEY)).isEqualTo(saturday);
    }

    @Test void appliedPreferencesPrefillFormAndAreValidatedOnSubmit() throws Exception {
        var session = startingWith("PHOTO");
        answer(session, 0, "PHOTO", "A");
        mvc.perform(post("/travel/conditions/discover/apply").session(session).with(csrf()).param("themes", "바다", "휴식"))
            .andExpect(redirectedUrl("/travel/conditions"));
        // 미리 채운 값은 검증 전이라 초안이 아니다.
        assertThat(session.getAttribute("travelConditionDraft")).isNull();
        mvc.perform(get("/travel/conditions").session(session))
            .andExpect(model().attribute("travelForm", hasProperty("themes", contains("바다", "휴식"))));
        mvc.perform(post("/travel/conditions").session(session).with(csrf()).param("inputMode", "KEYWORD").param("themes", "바다", "휴식"))
            .andExpect(redirectedUrl("/travel/conditions/check"));
        assertThat(session.getAttribute("travelConditionPrefill")).isNull();
        mvc.perform(get("/travel/conditions/check").session(session))
            .andExpect(content().string(containsString("취향 찾기에서 고른 취향: 바다, 휴식")));
        mvc.perform(post("/travel/conditions/discover/apply").session(session).with(csrf()).param("themes", "없는취향"))
            .andExpect(status().isBadRequest());
    }

    @Test void conflictWithDirectlyChosenThemesAsksHowToApply() throws Exception {
        var session = startingWith("PHOTO");
        answer(session, 0, "PHOTO", "A");
        mvc.perform(post("/travel/conditions").session(session).with(csrf()).param("inputMode", "KEYWORD").param("themes", "맛집")
                .param("moods", "한적한").param("pace", "느긋하게"))
            .andExpect(redirectedUrl("/travel/conditions/check"));
        mvc.perform(post("/travel/conditions/discover/apply").session(session).with(csrf()).param("themes", "바다"))
            .andExpect(status().isOk()).andExpect(content().string(containsString("어떻게 반영할까요")))
            .andExpect(content().string(containsString("둘 다 반영하기")));
        var draft = (TravelConditionForm) session.getAttribute("travelConditionDraft");
        assertThat(draft.getThemes()).containsExactly("맛집");
        mvc.perform(post("/travel/conditions/discover/apply").session(session).with(csrf()).param("themes", "바다").param("resolve", "merge"))
            .andExpect(redirectedUrl("/travel/conditions"));
        var prefill = (TravelConditionForm) session.getAttribute("travelConditionPrefill");
        assertThat(prefill.getThemes()).containsExactly("맛집", "바다");
        // 취향만 바꾸므로 앞서 고른 분위기와 여행 속도는 그대로 남아야 한다.
        assertThat(prefill.getMoods()).containsExactly("한적한");
        assertThat(prefill.getPace()).isEqualTo("느긋하게");
        mvc.perform(post("/travel/conditions/discover/apply").session(session).with(csrf()).param("themes", "바다").param("resolve", "bad"))
            .andExpect(status().isBadRequest());
    }
}
