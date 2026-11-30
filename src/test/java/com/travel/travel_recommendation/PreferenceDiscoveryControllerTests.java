package com.travel.travel_recommendation;

import com.travel.travel_recommendation.controller.PreferenceDiscoveryController;
import com.travel.travel_recommendation.dto.TravelConditionForm;
import com.travel.travel_recommendation.service.OpenAiTasteClient;
import com.travel.travel_recommendation.service.PreferenceDiscovery;
import java.util.List;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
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
    @Autowired MockMvc mvc;
    // 기본은 키가 없는 상태(configured=false)처럼 동작한다. AI 취향을 쓰는 테스트에서만 값을 정한다.
    @MockitoBean OpenAiTasteClient tasteClient;

    /** 첫 질문을 SEASON으로 고정한 세션. 실제로는 시작 질문 중 무작위로 고른다. */
    private static MockHttpSession startingWithSeason() {
        var session = new MockHttpSession();
        session.setAttribute(PreferenceDiscoveryController.FIRST_KEY, "SEASON");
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
        var first = (String) session.getAttribute(PreferenceDiscoveryController.FIRST_KEY);
        assertThat(PreferenceDiscovery.START_IDS).contains(first);
        // 새로고침해도 같은 첫 질문이 나온다.
        mvc.perform(get("/travel/conditions/discover").session(session))
            .andExpect(model().attribute("question", PreferenceDiscovery.question(first)));
        mvc.perform(get("/travel/conditions")).andExpect(content().string(containsString("/travel/conditions/discover")));
    }

    @Test void nextQuestionFollowsChosenAnswer() throws Exception {
        var session = startingWithSeason();
        mvc.perform(get("/travel/conditions/discover").session(session))
            // 정적 파일 이름에는 내용 해시가 붙는다(season-a-<해시>.jpg).
            .andExpect(content().string(containsString("/images/discover/season-a-")));
        // 비회원도 그림을 받을 수 있다.
        mvc.perform(get("/images/discover/season-a.jpg")).andExpect(status().isOk());
        answer(session, 0, "SEASON", "A");
        mvc.perform(get("/travel/conditions/discover").session(session))
            .andExpect(content().string(containsString("여름 낮에 하고 싶은 건?")))
            .andExpect(content().string(containsString("여름과 겨울 중 어느 쪽이 더 좋아요? → 여름, 시원한 물가에서 신나게 놀기")));
        // 앞 답을 바꾸면 그 뒤 답은 지우고 바뀐 답에 맞는 질문이 이어진다.
        answer(session, 1, "SUMMER_DAY", "A");
        answer(session, 0, "SEASON", "B");
        mvc.perform(get("/travel/conditions/discover").session(session))
            .andExpect(model().attribute("question", PreferenceDiscovery.question("WINTER_DAY")))
            .andExpect(model().attribute("step", 1));
    }

    @Test void resultAfterFiveAnswersExplainsScores() throws Exception {
        var session = startingWithSeason();
        answer(session, 0, "SEASON", "A");
        answer(session, 1, "SUMMER_DAY", "A");
        answer(session, 2, "SEA_TIME", "B");
        answer(session, 3, "AFTERNOON", "A");
        mvc.perform(post("/travel/conditions/discover").session(session).with(csrf())
            .param("question", "NIGHT").param("answer", "SKIP").param("step", "4"))
            .andExpect(redirectedUrl("/travel/conditions/discover/result"));
        mvc.perform(get("/travel/conditions/discover/result/detail").session(session)).andExpect(status().isOk())
            .andExpect(content().string(containsString("바다 · 3점")))
            .andExpect(content().string(containsString("고른 장면: 해수욕장에서 물놀이나 서핑하기")))
            .andExpect(model().attribute("preselected", contains("바다", "휴식", "체험·액티비티")));
    }

    @Test void resultSendsGeneratedSentenceStraightToRecommendationOnce() throws Exception {
        var session = startingWithSeason();
        answer(session, 0, "SEASON", "A");
        // 테스트 설정에는 AI 키가 없으므로 규칙으로 만든 문장을 바로 추천 요청으로 보낸다.
        var page = mvc.perform(get("/travel/conditions/discover/result").session(session)).andExpect(status().isOk())
            .andExpect(view().name("travel/discover-go"))
            .andExpect(content().string(containsString("action=\"/travel/conditions/recommend\"")))
            .andExpect(content().string(containsString("data-auto-submit=\"true\"")))
            .andExpect(model().attribute("taste", nullValue()))
            .andExpect(model().attribute("tripSentence", containsString("1박 2일로 국내 여행을 가고 싶어요. 바다, 체험·액티비티 위주로")))
            .andReturn();
        // 추천 요청이 받아들이도록 조건 입력과 같은 입력 토큰을 발급한다.
        assertThat(page.getResponse().getContentAsString()).contains((String) session.getAttribute("travelInputToken"));
        var saturday = (java.time.LocalDate) session.getAttribute(PreferenceDiscoveryController.WEEKEND_KEY);
        assertThat(saturday.getDayOfWeek()).isEqualTo(java.time.DayOfWeek.SATURDAY);
        // 새로고침(추천 화면에서 뒤로 가기)하면 같은 날짜를 쓰고, 추천을 다시 자동으로 보내지 않는다.
        mvc.perform(get("/travel/conditions/discover/result").session(session))
            .andExpect(content().string(not(containsString("data-auto-submit=\""))));
        assertThat(session.getAttribute(PreferenceDiscoveryController.WEEKEND_KEY)).isEqualTo(saturday);
        // 문장을 고치거나 조건을 직접 고르는 화면은 따로 연다.
        mvc.perform(get("/travel/conditions/discover/result/detail").session(session)).andExpect(status().isOk())
            .andExpect(content().string(containsString("이 문장으로 바로 추천받기")));
    }

    @Test void aiTasteIsShownAndBecomesTheSentenceWithServerChosenDate() throws Exception {
        when(tasteClient.configured()).thenReturn(true);
        when(tasteClient.taste(anyString())).thenReturn(new OpenAiTasteClient.Taste("물가에서 신나게 노는 여름 여행",
            "시원한 물가에서 놀고 싶어요.", List.of("해수욕장 물놀이"), "해수욕장에서 물놀이하며 신나게 놀고 싶어요."));
        var session = startingWithSeason();
        answer(session, 0, "SEASON", "A");
        mvc.perform(get("/travel/conditions/discover/result").session(session)).andExpect(status().isOk())
            .andExpect(content().string(containsString("물가에서 신나게 노는 여름 여행")))
            .andExpect(content().string(containsString("해수욕장 물놀이")))
            .andExpect(model().attribute("tripSentence", allOf(containsString("1박 2일로 국내 여행을 가고 싶어요."),
                org.hamcrest.Matchers.endsWith("해수욕장에서 물놀이하며 신나게 놀고 싶어요."))));
        // AI에는 질문·두 보기·고른 답만 보낸다. 같은 답으로 다시 열면 AI를 다시 부르지 않는다.
        verify(tasteClient).taste("1. 여름과 겨울 중 어느 쪽이 더 좋아요? (보기: 여름, 시원한 물가에서 신나게 놀기 / 겨울, 찬 공기 속에서 따뜻하게 쉬기) → 고른 답: 여름, 시원한 물가에서 신나게 놀기");
        mvc.perform(get("/travel/conditions/discover/result").session(session));
        verify(tasteClient, times(1)).taste(anyString());
    }

    @Test void forgedQuestionOptionOrOrderIsRejected() throws Exception {
        var session = startingWithSeason();
        mvc.perform(post("/travel/conditions/discover").session(session).with(csrf())
            .param("question", "SEASON").param("answer", "Z").param("step", "0")).andExpect(status().isBadRequest());
        mvc.perform(post("/travel/conditions/discover").session(session).with(csrf())
            .param("question", "SUMMER_DAY").param("answer", "A").param("step", "0")).andExpect(status().isBadRequest())
            .andExpect(content().string(containsString("화면에 없는 질문")));
        mvc.perform(post("/travel/conditions/discover").session(session).with(csrf())
            .param("question", "SEASON").param("answer", "A").param("step", "3")).andExpect(status().isBadRequest());
        mvc.perform(post("/travel/conditions/discover").session(session)
            .param("question", "SEASON").param("answer", "A").param("step", "0")).andExpect(status().isForbidden());
    }

    @Test void allSkippedDoesNotInventPreferences() throws Exception {
        var session = startingWithSeason();
        answer(session, 0, "SEASON", "SKIP");
        answer(session, 1, "PHOTO", "ANY");
        // 취향이 없으면 바로 추천하지 않고 결과 화면에서 안내한다.
        mvc.perform(get("/travel/conditions/discover/result").session(session)).andExpect(status().isOk())
            .andExpect(view().name("travel/discover-result"))
            .andExpect(content().string(containsString("도출된 취향이 없어요")))
            .andExpect(model().attribute("preselected", empty()));
        mvc.perform(post("/travel/conditions/discover/apply").session(session).with(csrf()))
            .andExpect(redirectedUrl("/travel/conditions"))
            .andExpect(flash().attribute("discoveryMessage", containsString("고른 취향 없이")));
    }

    @Test void resetStartsOverWithNewFirstQuestion() throws Exception {
        var session = startingWithSeason();
        answer(session, 0, "SEASON", "A");
        mvc.perform(post("/travel/conditions/discover/reset").session(session).with(csrf()))
            .andExpect(redirectedUrl("/travel/conditions/discover"));
        assertThat(session.getAttribute(PreferenceDiscoveryController.ANSWERS_KEY)).isNull();
        assertThat(session.getAttribute(PreferenceDiscoveryController.FIRST_KEY)).isNull();
    }

    @Test void appliedPreferencesPrefillFormAndAreValidatedOnSubmit() throws Exception {
        var session = startingWithSeason();
        answer(session, 0, "SEASON", "A");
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
        var session = startingWithSeason();
        answer(session, 0, "SEASON", "A");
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
