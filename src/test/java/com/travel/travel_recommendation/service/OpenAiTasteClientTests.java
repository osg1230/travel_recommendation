package com.travel.travel_recommendation.service;

import com.sun.net.httpserver.HttpServer;
import com.travel.travel_recommendation.config.OpenAiProperties;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

/** 취향 찾기 답변을 AI 취향 정리로 바꾸는 클라이언트. 로컬 응답 서버로 형식 검증과 실패 처리를 확인한다. */
class OpenAiTasteClientTests {
    private final JsonMapper mapper = new JsonMapper();
    private HttpServer server;
    private final AtomicInteger status = new AtomicInteger(200);
    private final AtomicReference<String> response = new AtomicReference<>(), request = new AtomicReference<>();

    @BeforeEach void setup() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/responses", e -> {
            request.set(new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = response.get().getBytes(StandardCharsets.UTF_8);
            e.sendResponseHeaders(status.get(), bytes.length); e.getResponseBody().write(bytes); e.close();
        });
        server.start();
    }
    @AfterEach void stop() { server.stop(0); }
    private OpenAiTasteClient client(String key) {
        return new OpenAiTasteClient(new OpenAiProperties(key, "gpt-6-luna", "none"), mapper,
            URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/responses"), Duration.ofSeconds(5));
    }
    private void answer(Map<String, Object> taste) {
        response.set(mapper.writeValueAsString(Map.of("status", "completed", "output",
            List.of(Map.of("type", "message", "content", List.of(Map.of("type", "output_text", "text", mapper.writeValueAsString(taste))))))));
    }

    @Test void tasteIsReadAndCleaned() {
        answer(Map.of("title", "고요한 낮, 소박한 저녁의 느린 여행",
            "summary", "걸음을 늦춰 풍경을 음미하는 여행이에요.\n조용히 걷다 쉬어 갈 곳 위주로 찾아볼게요.",
            "request", "숲속 휴양림 길을 걷고 산 위에서 탁 트인 전망을 보고 싶어요."));
        var taste = client("key").taste("1. 여행 중에 비가 온다면? → 고른 답: 우산 쓰고 비 오는 풍경 즐기기");
        // 줄바꿈은 공백으로 바꾼다. 고른 답과 함께, 고른 답을 늘어놓지 말고 테마로 묶으라는 지시를 보낸다.
        assertThat(taste.title()).isEqualTo("고요한 낮, 소박한 저녁의 느린 여행");
        assertThat(taste.summary()).isEqualTo("걸음을 늦춰 풍경을 음미하는 여행이에요. 조용히 걷다 쉬어 갈 곳 위주로 찾아볼게요.");
        assertThat(request.get()).contains("우산 쓰고 비 오는 풍경 즐기기", "travel_taste", "늘어놓지 말고");
    }

    @Test void badOrFailedReplyGivesNull() {
        // 추천 문장이 비었거나 너무 짧거나, 테마 제목이 너무 길면 쓰지 않는다.
        answer(Map.of("title", "바다 여행", "summary", "바다가 좋아요.", "request", "바다"));
        assertThat(client("key").taste("답")).isNull();
        answer(Map.of("title", "바다를 곁에 두고 느리게 흐르는 하루를 보내며 쉬어 가는 아주 긴 여행 테마", "summary", "바다가 좋아요.",
            "request", "해 뜨는 바닷가에서 일출을 보고 싶어요."));
        assertThat(client("key").taste("답")).isNull();
        // 서버 오류나 키가 없으면 AI 없이 이어 가도록 null이다.
        answer(Map.of("title", "바다 여행", "summary", "바다가 좋아요.", "request", "해 뜨는 바닷가에서 일출을 보고 싶어요."));
        status.set(500);
        assertThat(client("key").taste("답")).isNull();
        assertThat(client("").taste("답")).isNull();
    }
}
