package com.travel.travel_recommendation.service;

import com.travel.travel_recommendation.dto.ItineraryPlan.Input;
import com.travel.travel_recommendation.dto.PlaceCandidate;
import com.travel.travel_recommendation.dto.PlaceOperatingInfo;
import com.travel.travel_recommendation.repository.AiJobRepository;
import com.travel.travel_recommendation.repository.PlaceRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * 일정 작업이 시작되기 전에, 일정에 넣을 관광지의 관광공사 운영시간·휴무 정보를 찾아 요청에 붙인다(2026-11-30).
 * 예전에는 장소 목록에서 장소마다 '관광공사 운영정보 확인'을 눌러야만 조회해서, 바로 일정을 만들면 출발일을 받아도
 * 방문 날짜가 정기휴무일인지 알 수 없었다. 주변 음식점 찾기(NearbyRestaurantService)처럼 읽기 → 조회(DB 연결 없음) → 저장으로 나누고,
 * 조회가 실패해도 일정은 그대로 만든다.
 */
@Service
@Profile({"sqlserver", "sqlserver-windows"})
@RequiredArgsConstructor
public class ItineraryOperatingService {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ItineraryOperatingService.class);
    /** 한 초안에서 새로 조회하는 관광지 수의 상한. 처음 찾는 곳은 검색 1회·소개정보 1회를 부르므로 관광공사 하루 한도를 아낀다. */
    static final int MAX_LOOKUPS = 12;
    /** 조회에 쓰는 시간의 상한. 넘기면 나머지 관광지는 조회하지 않고 '확인 필요'로 둔다. */
    static final Duration TIME_LIMIT = Duration.ofSeconds(12);
    private final AiJobRepository jobs;
    private final PlaceRepository places;
    private final TourApiClient tour;
    private final ObjectMapper mapper;
    private final ObjectProvider<ItineraryOperatingService> self;

    /** stored는 관광지 ID별로 장소에 저장돼 있던 운영정보(없으면 빠짐), skip은 얼마 전에 관광공사에서 찾지 못해 다시 찾지 않을 관광지다. */
    public record Task(UUID jobId, String requestJson, Input input, Map<Long, PlaceOperatingInfo> stored, Set<Long> skip) {}
    /** found는 관광지 ID별 운영정보, missed는 관광공사에서 하나로 찾지 못한 관광지다. */
    public record Lookup(Map<Long, PlaceOperatingInfo> found, Set<Long> missed) {}

    /** 대기 중인 일정 작업의 관광지에 운영정보를 붙인다. 여행 날짜가 없으면 휴무일을 따질 수 없으므로 조회하지 않는다. */
    public void enrich(UUID jobId) {
        if (!tour.configured()) return;
        var task = self.getObject().task(jobId);
        if (task == null) return;
        var lookup = lookup(task, Instant.now().plus(TIME_LIMIT));
        if (!lookup.found().isEmpty() || !lookup.missed().isEmpty()) self.getObject().save(task, lookup);
    }

    @Transactional(readOnly = true, timeout = 10)
    public Task task(UUID jobId) {
        var job = jobs.findById(jobId).orElse(null);
        if (job == null || !"ITINERARY".equals(job.getJobType()) || !"QUEUED".equals(job.getStatus()) || RecommendationJobService.abandoned(job)) return null;
        var input = mapper.readValue(job.getRequestJson(), Input.class);
        if (input.conditions().startDate() == null) return null;
        Map<Long, PlaceOperatingInfo> stored = new HashMap<>();
        Set<Long> skip = new HashSet<>();
        var now = Instant.now();
        var ids = input.attractionsWithReserve().stream().map(PlaceCandidate::placeId).toList();
        for (var place : places.findAllById(ids)) {
            var info = PlaceOperatingDetails.read(place, mapper);
            if (info != null) stored.put(place.getId(), info);
            if (PlaceOperatingDetails.missedRecently(place, now, mapper)) skip.add(place.getId());
        }
        return new Task(jobId, job.getRequestJson(), input, stored, skip);
    }

    /**
     * 외부 호출만 하는 단계라 트랜잭션을 두지 않는다. 일정에 넣기로 고른 관광지부터 예비·저녁 관광 후보 순서로 본다.
     * 24시간 안에 조회한 정보가 있으면 그대로 쓰고, 한도 초과·인증 실패면 다른 곳도 실패하므로 거기서 멈춘다.
     */
    Lookup lookup(Task task, Instant until) {
        Map<Long, PlaceOperatingInfo> found = new LinkedHashMap<>();
        Set<Long> missed = new LinkedHashSet<>();
        String city = task.input().places().destination().name();
        int calls = 0;
        for (var candidate : task.input().attractionsWithReserve()) {
            var now = Instant.now();
            if (OperatingHoursValidator.fresh(candidate.operatingInfo(), now) || task.skip().contains(candidate.placeId())) continue;
            var stored = task.stored().get(candidate.placeId());
            // 요청을 만든 뒤 다른 초안이 먼저 조회해 둔 정보가 있으면 다시 부르지 않고 그 정보를 붙인다.
            if (OperatingHoursValidator.fresh(stored, now)) { found.put(candidate.placeId(), stored); continue; }
            if (calls == MAX_LOOKUPS || now.isAfter(until)) break;
            calls++;
            try {
                var info = fetch(candidate, stored, city);
                if (info == null) missed.add(candidate.placeId()); else found.put(candidate.placeId(), info);
            } catch (RecommendationException error) {
                log.warn("운영정보 조회를 건너뜀 place={} ({})", candidate.placeId(), error.getCode());
                if (Set.of("TOUR_QUOTA", "TOUR_AUTH").contains(error.getCode())) break;
            }
        }
        return new Lookup(found, missed);
    }

    /**
     * 관광지 한 곳의 운영정보. 전에 연결해 둔 관광공사 장소가 있으면 검색 없이 그 ID로 다시 조회한다(호출 1번).
     * 처음이면 이름으로 검색해, 이름이 같고 위치가 맞는 곳(사진 연결과 같은 기준)이 딱 한 곳일 때만 연결한다. 찾지 못하면 null이다.
     */
    private PlaceOperatingInfo fetch(PlaceCandidate candidate, PlaceOperatingInfo stored, String city) {
        if (stored != null && stored.contentId() != null && stored.contentTypeId() != null)
            return tour.findOperatingInfo(stored.contentId(), stored.contentTypeId()).orElse(null);
        var matches = tour.searchAttractions(candidate.name()).stream()
            .filter(found -> PlacePhotoService.samePlace(candidate, city, found)).toList();
        if (matches.size() != 1) return null;
        return tour.findOperatingInfo(matches.getFirst().id(), matches.getFirst().type()).orElse(null);
    }

    /**
     * 조회한 운영정보를 장소에 저장하고(다른 초안이 24시간 동안 다시 쓰도록), 요청이 그대로일 때만 요청의 관광지 후보에 붙인다.
     * 장소 상세정보의 다른 값(사진·가격 등)은 보존한다. 운영정보가 달라져도 다른 작업의 '장소 정보 변경' 검사에는 걸리지 않는다(ItineraryJobService.unchanged).
     */
    @Transactional(timeout = 10)
    public void save(Task task, Lookup lookup) {
        var byId = new HashMap<Long, PlaceCandidate>();
        task.input().attractionsWithReserve().forEach(p -> byId.put(p.placeId(), p));
        var now = Instant.now();
        for (Long id : lookup.missed()) places.lockById(id).filter(p -> samePlace(p, byId.get(id)))
            .ifPresent(p -> p.updateDetails(PlaceOperatingDetails.writeMiss(p, now, mapper)));
        Map<Long, PlaceOperatingInfo> attached = new HashMap<>();
        for (var entry : lookup.found().entrySet()) {
            var place = places.lockById(entry.getKey()).filter(p -> samePlace(p, byId.get(entry.getKey()))).orElse(null);
            // 조회하는 사이 장소 이름·주소가 바뀌었으면 다른 장소의 정보일 수 있어 쓰지 않는다.
            if (place == null) continue;
            if (!entry.getValue().equals(PlaceOperatingDetails.read(place, mapper)))
                place.updateDetails(PlaceOperatingDetails.write(place, entry.getValue(), mapper));
            attached.put(entry.getKey(), entry.getValue());
        }
        places.flush();
        if (attached.isEmpty()) return;
        var job = jobs.lockById(task.jobId()).orElse(null);
        if (job == null || !"QUEUED".equals(job.getStatus()) || !task.requestJson().equals(job.getRequestJson())) return;
        job.attachItineraryRequest(mapper.writeValueAsString(task.input().withOperatingInfo(attached)));
        jobs.flush();
    }

    private static boolean samePlace(com.travel.travel_recommendation.entity.Place place, PlaceCandidate candidate) {
        return candidate != null && candidate.name().equals(place.getName()) && candidate.address().equals(place.getAddress());
    }
}
