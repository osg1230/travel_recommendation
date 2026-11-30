package com.travel.travel_recommendation.service;

import com.travel.travel_recommendation.dto.*;
import com.travel.travel_recommendation.dto.ItineraryPlan.Input;
import com.travel.travel_recommendation.dto.ItineraryPlan.Picking;
import com.travel.travel_recommendation.entity.Place;
import com.travel.travel_recommendation.repository.AiJobRepository;
import com.travel.travel_recommendation.repository.PlaceRepository;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 일정을 만들기 전에 관광지의 관광공사 운영정보를 자동으로 조회하는 단계(외부 호출 부분)를 확인한다. */
class ItineraryOperatingServiceTests {
    private final JsonMapper mapper = new JsonMapper();
    private final TourApiClient tour = mock(TourApiClient.class);
    @SuppressWarnings("unchecked")
    private final ItineraryOperatingService service = new ItineraryOperatingService(mock(AiJobRepository.class), mock(PlaceRepository.class),
        tour, mapper, mock(ObjectProvider.class));

    private static PlaceCandidate place(long id, String name) {
        return new PlaceCandidate(id, name, "부산 남구 유엔평화로 " + id, "문화시설", "", "https://place.map.kakao.com/" + id, "",
            LocalDateTime.of(2026, 11, 30, 0, 0), 129.09 + id * 0.01, 35.12, "KAKAO");
    }
    private static TourApiClient.SearchPlace tourPlace(PlaceCandidate place, String contentId) {
        return new TourApiClient.SearchPlace(contentId, "14", place.name(), place.address(), place.longitude(), place.latitude());
    }
    private static PlaceOperatingInfo info(String contentId, Instant fetchedAt) {
        return new PlaceOperatingInfo(contentId, "14", "09:00~18:00 (입장 마감 17:00)", "매주 월요일 (단, 월요일이 공휴일인 경우 다음날 휴관)", "", "", fetchedAt);
    }
    private static Input input(List<PlaceCandidate> attractions, List<PlaceCandidate> reserve) {
        var conditions = new ConfirmedTravelConditions("TEXT", "부산 박물관", "부산", LocalDate.of(2026, 12, 12), LocalDate.of(2026, 12, 13), 2, null, 2, true, false, List.of(), "");
        var places = new PlaceCandidateView(UUID.randomUUID(), new DestinationCandidate(9L, "부산", "부산광역시", "", "", LocalDateTime.now()),
            2, true, attractions, List.of(), List.of());
        return new Input(places.jobId(), places, conditions, LocalTime.of(9, 0), LocalTime.of(18, 0), KakaoMapClient.Transport.CAR, 90, null, null, reserve);
    }
    private ItineraryOperatingService.Task task(Input input, Map<Long, PlaceOperatingInfo> stored, Set<Long> skip) {
        return new ItineraryOperatingService.Task(UUID.randomUUID(), "{}", input, stored, skip);
    }

    // 이름과 위치가 하나로 맞는 관광지만 연결한다. 못 찾은 곳은 따로 모으고, 이미 조회한 곳과 얼마 전에 못 찾은 곳은 부르지 않는다.
    @Test void looksUpOnlyPlacesThatNeedItAndSeparatesMisses() {
        var museum = place(1, "부산박물관"); var beach = place(2, "감지해변");
        var fresh = place(3, "국립해양박물관").withOperatingInfo(info("300", Instant.now()));
        var missedBefore = place(4, "이름없는전망대");
        when(tour.searchAttractions("부산박물관")).thenReturn(List.of(tourPlace(museum, "100")));
        when(tour.searchAttractions("감지해변")).thenReturn(List.of());
        var found = info("100", Instant.now());
        when(tour.findOperatingInfo("100", "14")).thenReturn(Optional.of(found));

        var lookup = service.lookup(task(input(List.of(museum, beach, fresh), List.of(missedBefore)), Map.of(), Set.of(4L)), Instant.now().plusSeconds(30));
        assertThat(lookup.found()).containsOnly(Map.entry(1L, found));
        assertThat(lookup.missed()).containsExactly(2L);
        verify(tour, never()).searchAttractions("국립해양박물관");
        verify(tour, never()).searchAttractions("이름없는전망대");
    }

    // 하루가 지난 정보는 전에 연결한 관광공사 ID로 다시 조회한다(검색 없이 1번). 다른 초안이 방금 조회한 정보는 부르지 않고 쓴다.
    @Test void reusesTheLinkedContentIdAndFreshStoredInfo() {
        var museum = place(1, "부산박물관"); var temple = place(2, "해동용궁사");
        var stale = info("100", Instant.now().minus(Duration.ofHours(30)));
        var updated = info("100", Instant.now());
        var storedFresh = info("200", Instant.now().minus(Duration.ofHours(2)));
        when(tour.findOperatingInfo("100", "14")).thenReturn(Optional.of(updated));

        var lookup = service.lookup(task(input(List.of(museum.withOperatingInfo(stale), temple), List.of()), Map.of(1L, stale, 2L, storedFresh), Set.of()),
            Instant.now().plusSeconds(30));
        assertThat(lookup.found()).containsOnly(Map.entry(1L, updated), Map.entry(2L, storedFresh));
        verify(tour, never()).searchAttractions(anyString());
        verify(tour, times(1)).findOperatingInfo(anyString(), anyString());
    }

    // 하루 한도를 넘었으면 다른 곳도 실패하므로 더 부르지 않는다. 한 초안에서 새로 조회하는 곳은 MAX_LOOKUPS곳까지다.
    @Test void stopsOnQuotaAndLimitsLookupsPerDraft() {
        List<PlaceCandidate> many = new ArrayList<>();
        for (long id = 1; id <= ItineraryOperatingService.MAX_LOOKUPS + 3; id++) many.add(place(id, "박물관" + id));
        when(tour.searchAttractions(anyString())).thenReturn(List.of());
        var lookup = service.lookup(task(input(many, List.of()), Map.of(), Set.of()), Instant.now().plusSeconds(30));
        assertThat(lookup.missed()).hasSize(ItineraryOperatingService.MAX_LOOKUPS);
        verify(tour, times(ItineraryOperatingService.MAX_LOOKUPS)).searchAttractions(anyString());

        reset(tour);
        when(tour.searchAttractions(anyString())).thenThrow(new RecommendationException("TOUR_QUOTA", "한도"));
        var blocked = service.lookup(task(input(many, List.of()), Map.of(), Set.of()), Instant.now().plusSeconds(30));
        assertThat(blocked.found()).isEmpty();
        // 한도 때문에 못 부른 곳을 '관광공사에 없는 곳'으로 기록하면 7일 동안 다시 찾지 않게 되므로 기록하지 않는다.
        assertThat(blocked.missed()).isEmpty();
        verify(tour, times(1)).searchAttractions(anyString());
    }

    // 같은 관광지가 고른 곳·예비·저녁 관광·고르기 전 후보에 함께 들어 있으므로 모두 같은 운영정보로 바뀌어야 한다.
    @Test void attachesInfoToEveryListThatHoldsThePlace() {
        var museum = place(1, "부산박물관"); var other = place(2, "감지해변"); var spare = place(3, "해동용궁사");
        var base = input(List.of(museum, other), List.of(spare));
        var input = base.withEvening(List.of(museum, spare)).withPicking(new Picking(List.of(museum, other, spare), true));
        var museumInfo = info("100", Instant.now()); var spareInfo = info("300", Instant.now());
        var attached = input.withOperatingInfo(Map.of(1L, museumInfo, 3L, spareInfo));
        var expected = museum.withOperatingInfo(museumInfo); var expectedSpare = spare.withOperatingInfo(spareInfo);
        assertThat(attached.places().attractions()).containsExactly(expected, other);
        assertThat(attached.reserve()).containsExactly(expectedSpare);
        assertThat(attached.evening()).containsExactly(expected, expectedSpare);
        assertThat(attached.picking().pool()).containsExactly(expected, other, expectedSpare);
        // 저녁 관광 후보가 고른 관광지·예비 관광지와 같은 값이라 전체 목록에 두 번 들어가지 않는다.
        assertThat(attached.attractionsWithReserve()).containsExactly(expected, other, expectedSpare);
        // 요청 JSON으로 저장했다가 다시 읽어도 같다(작업을 마칠 때 요청이 그대로인지 비교한다).
        assertThat(mapper.readValue(mapper.writeValueAsString(attached), Input.class)).isEqualTo(attached);
    }

    // 관광공사에서 찾지 못한 기록은 7일 동안만 쓰고, 장소 이름이 바뀌면 다시 찾는다. 다른 상세정보는 보존한다.
    @Test void missRecordExpiresAndKeepsOtherDetails() {
        var place = Place.fromKakao(new KakaoPlace("k1", "ATTRACTION", "감지해변", "부산광역시 영도구", "부산 영도구 동삼동 1", "", 129.08, 35.06,
            "https://place.map.kakao.com/1", LocalDateTime.now()));
        place.updateDetails("{\"tourApiPhoto\":{\"url\":\"x\"}}");
        var now = Instant.now();
        assertThat(PlaceOperatingDetails.missedRecently(place, now, mapper)).isFalse();
        place.updateDetails(PlaceOperatingDetails.writeMiss(place, now, mapper));
        assertThat(place.getDetailsJson()).contains("tourApiPhoto", "tourApiOperatingMiss");
        assertThat(PlaceOperatingDetails.missedRecently(place, now.plusSeconds(60), mapper)).isTrue();
        assertThat(PlaceOperatingDetails.missedRecently(place, now.plus(Duration.ofDays(8)), mapper)).isFalse();
    }
}
