package com.travel.travel_recommendation;

import com.travel.travel_recommendation.controller.PreferenceDiscoveryController;
import com.travel.travel_recommendation.dto.TravelKeyword;
import com.travel.travel_recommendation.service.TravelConditionOptions;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.mockito.Mockito.when;
import static org.hamcrest.Matchers.contains;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** DB 키워드(ID 값)와 탐색 태그(value_json)가 맞게 연결되는지 실제 SQL Server에서 확인한다. */
@EnabledIfEnvironmentVariable(named="RUN_SQLSERVER_TESTS",matches="true")
@SpringBootTest(properties={"spring.jpa.hibernate.ddl-auto=validate","travel.jobs.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("sqlserver-windows")
class PreferenceDiscoveryIntegrationTests {
    @Autowired MockMvc mvc;
    @Autowired TravelConditionOptions options;
    // 여행 날짜가 10월이 되도록 오늘을 9월 29일로 정한다. 계절 질문 없이 시작 질문으로 확인한다.
    @MockitoBean Clock clock;

    @BeforeEach void setToday() {
        when(clock.instant()).thenReturn(LocalDate.of(2026, 9, 29).atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant());
        when(clock.getZone()).thenReturn(ZoneId.of("Asia/Seoul"));
    }

    private String id(String name) {
        return options.getChoices().get("themes").stream().filter(k -> k.name().equals(name))
            .map(TravelKeyword::getSelectionValue).findFirst().orElseThrow();
    }

    @Test void derivedTagsMapToThemeKeywordIdsAndPassValidation() throws Exception {
        var session = new MockHttpSession();
        session.setAttribute(PreferenceDiscoveryController.FIRST_KEY, "PLAYLIST");
        mvc.perform(post("/travel/conditions/discover").session(session).with(csrf()).param("question", "PLAYLIST").param("answer", "B").param("step", "0"))
            .andExpect(redirectedUrl("/travel/conditions/discover"));
        mvc.perform(post("/travel/conditions/discover").session(session).with(csrf()).param("question", "WALK").param("answer", "A").param("step", "1"))
            .andExpect(redirectedUrl("/travel/conditions/discover"));
        // 잔잔한 노래(휴식) + 해안 산책로(바다·자연): 모두 1점이라 바다·자연·휴식 순서로 미리 고른다.
        mvc.perform(get("/travel/conditions/discover/result/detail").session(session))
            .andExpect(model().attribute("preselected", contains(id("바다"), id("자연"), id("휴식"))));
        mvc.perform(post("/travel/conditions/discover/apply").session(session).with(csrf()).param("themes", id("바다"), id("휴식")))
            .andExpect(redirectedUrl("/travel/conditions"));
        mvc.perform(post("/travel/conditions").session(session).with(csrf()).param("inputMode", "KEYWORD").param("themes", id("바다"), id("휴식")))
            .andExpect(redirectedUrl("/travel/conditions/check"));
        mvc.perform(get("/travel/conditions/check").session(session))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("바다, 휴식")));
    }
}
