package com.travel.travel_recommendation.service;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
@Profile({"sqlserver","sqlserver-windows"})
@ConditionalOnProperty(name="travel.jobs.enabled",havingValue="true",matchIfMissing=true)
@EnableScheduling
@RequiredArgsConstructor
public class RecommendationJobWorker {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(RecommendationJobWorker.class);
    private final RecommendationJobService service;
    private final DestinationRecommendationService recommendations;
    private final ItineraryJobService itineraries;
    private final PurposePlaceService purposes;
    private final RegionSuggestionService regions;
    private final DestinationPickService picks;
    private final FestivalPlaceService festivalPlaces;
    private final PlacePhotoService photos;
    private final NearbyRestaurantService restaurants;
    private final ItineraryOperatingService operatingInfos;
    private final PlacePickService placePicks;
    private final DestinationLandmarkService landmarks;
    private final DestinationProfileService profiles;
    private final WithdrawalService withdrawals;
    private final VirtualReservationService reservations;
    private volatile boolean ready;

    @EventListener(ApplicationReadyEvent.class)
    public void start() { service.recover(); service.cleanup(); ready=true; }

    // 추천(후보 조회·순위)과 일정 만들기를 각자의 실행기에서 처리한다. 한쪽이 오래 걸려도 다른 쪽 요청이 기다리지 않게
    // 두 메서드로 나누고, 동시에 돌 수 있도록 spring.task.scheduling.pool.size를 늘려 두었다(application.properties).
    // 각 실행기 안에서는 요청을 차례로 처리한다. 작업 생성 응답은 이 처리를 기다리지 않는다.
    @Scheduled(fixedDelay=1000)
    public void runRecommendations() {
        if(!ready) return;
        for(UUID id:service.queued()) {
            // 앞선 요청 때문에 너무 오래 기다린 요청은 여기서 끝낸다. 시작한 요청은 이때부터 처리 시간을 잰다.
            try { if(!service.begin(id)) continue; }
            catch(RuntimeException e) { log.warn("후보 찾기 시작을 기록하지 못함 job={} ({})",id,e.toString()); continue; }
            // 지역을 정하지 않고 원하는 여행을 말했으면 그 여행을 할 수 있는 여행지를 먼저 확인해 둔다(새 시·군은 여행지로 추가).
            // 그다음 구체적 목적의 시설을 찾아 둔다. 새로 추가한 여행지도 시설 검색 대상이 된다. 실패해도 추천은 그대로 진행한다.
            try { regions.enrich(id); } catch(RuntimeException e) { log.warn("지역 제안을 건너뜀 job={} ({})",id,e.toString()); }
            try { purposes.enrich(id); } catch(RuntimeException e) { log.warn("목적 시설 검색을 건너뜀 job={} ({})",id,e.toString()); }
            // 문장으로 입력했고 여행지가 5곳보다 많으면 AI가 여행지별 근거를 보고 후보 5곳을 고른다. 실패하면 기존 기준으로 고른다.
            try { picks.enrich(id); } catch(RuntimeException e) { log.warn("후보 고르기를 건너뜀 job={} ({})",id,e.toString()); }
            try { service.prepare(id); }
            catch(RuntimeException e) { recordFailure(id,()->service.fail(id)); }
        }
        for(UUID id:recommendations.queued()) {
            DestinationRecommendationService.Work work;
            try { work=recommendations.claim(id); }
            catch(RuntimeException e) { claimFailed(id,e,()->recommendations.failClaim(id)); continue; }
            if(work==null) continue;
            try {
                var ranked=recommendations.generate(work);
                recommendations.complete(work,ranked);
                // 추천에 붙은 축제가 열리는 곳을 카카오 장소로 확인해 둔다. 일정에 축제를 넣을 때 쓰며, 실패해도 추천은 그대로다.
                try { festivalPlaces.attach(id,ranked); }
                catch(RuntimeException e) { log.warn("축제 장소 확인을 건너뜀 job={} ({})",id,e.toString()); }
                // 추천 이유에 나온 중심 장소의 관광공사 사진을 여행지 카드 사진으로 찾아 둔다(최대 10초). 한 번 찾은 사진은 30일 동안 다시 쓰고, 실패해도 추천은 그대로다.
                try { photos.findForDestinations(ranked,java.time.Instant.now().plusSeconds(10)); }
                catch(RuntimeException e) { log.warn("여행지 사진 찾기를 건너뜀 job={} ({})",id,e.toString()); }
                // 추천된 여행지의 대표 관광지 목록(관광공사 인기 순서 + GPT 제안)을 미리 만들어 둔다. 서울처럼 구가 많은 곳은
                // 관광공사를 수십 번 불러 오래 걸리므로, 다른 작업을 처리하는 이 실행기를 붙잡지 않게 별도 스레드에서 돌린다.
                var destinationIds=ranked.stream().map(r->r.destination().placeId()).toList();
                Thread.ofVirtual().name("destination-landmarks").start(()->landmarks.prepare(destinationIds));
                // 여행지마다 "할 수 있는 것" 목록(관광공사 분류별 장소 수)이 없거나 오래됐으면 같은 이유로 별도 스레드에서 채운다.
                // 처음 한 번은 28곳을 모두 채워 몇 분 걸리고, 이미 채우는 중이면 바로 돌아간다.
                Thread.ofVirtual().name("destination-profiles").start(profiles::prepareMissing);
            }
            catch(RecommendationException e) { recordFailure(id,()->recommendations.fail(work,e.getCode(),e.getMessage())); }
            catch(RuntimeException e) { recordFailure(id,()->recommendations.fail(work,"RECOMMENDATION_FAILED","추천 결과를 저장하지 못했어요. 잠시 후 다시 시도해 주세요.")); }
        }
    }

    @Scheduled(fixedDelay=1000)
    public void runItineraries() {
        if(!ready) return;
        for(UUID id:itineraries.queued()) {
            // 관광지 후보를 AI가 갈 만한 순서로 정하면 그 순서로 다시 고른다. 실패해도 서버 규칙으로 고른 관광지로 일정을 만든다.
            try { placePicks.enrich(id); } catch(RuntimeException e) { log.warn("AI 관광지 순서 정하기를 건너뜀 job={} ({})",id,e.toString()); }
            // 고른 관광지·숙소 주변의 음식점을 먼저 찾아 요청에 더한다. 실패해도 기존 음식점 후보로 일정을 만든다.
            try { restaurants.enrich(id); } catch(RuntimeException e) { log.warn("주변 음식점 찾기를 건너뜀 job={} ({})",id,e.toString()); }
            // 일정에 넣을 관광지의 관광공사 운영시간·휴무를 찾아 요청에 붙인다. 그래야 여행 날짜가 정기휴무일인 곳을 피할 수 있다.
            // AI가 관광지를 고른 뒤에 불러 고른 곳만 조회하고, 실패해도 일정은 그대로 만든다.
            try { operatingInfos.enrich(id); } catch(RuntimeException e) { log.warn("운영정보 조회를 건너뜀 job={} ({})",id,e.toString()); }
            ItineraryJobService.Work work;
            try { work=itineraries.claim(id); }
            catch(RuntimeException e) { claimFailed(id,e,()->itineraries.failClaim(id)); continue; }
            if(work==null) continue;
            var started=java.time.Instant.now();
            try {
                var result=itineraries.generate(work);
                // 일정에 들어간 관광지의 사진을 찾아 둔다. 작업 제한(2분) 안에서 최대 15초만 쓰고, 실패해도 일정은 그대로 완료한다.
                var until=java.time.Instant.now().plusSeconds(15);
                if(until.isAfter(started.plusSeconds(100))) until=started.plusSeconds(100);
                try { photos.findForItinerary(work.input(),result,until); } catch(RuntimeException e) { log.warn("장소 사진 찾기를 건너뜀 job={} ({})",id,e.toString()); }
                itineraries.complete(work,result);
            }
            catch(RecommendationException e) {
                // 어느 단계에서 실패했는지 로그로 남긴다(장소 이름만 들어가고 사용자 정보는 없다).
                log.warn("일정 생성 실패 job={} code={} ({})",id,e.getCode(),e.getMessage(),e);
                recordFailure(id,()->itineraries.fail(work,e.getCode(),e.getMessage()));
            }
            catch(RuntimeException e) {
                log.warn("일정 생성 오류 job={}",id,e);
                recordFailure(id,()->itineraries.fail(work,"SCHEDULE_FAILED","일정을 만들지 못했어요. 잠시 후 다시 요청해 주세요."));
            }
        }
    }
    /**
     * 작업을 시작하지 못했을 때. DB 문제는 잠시 뒤 나아질 수 있어 작업을 그대로 두고 다음 차례에 다시 시도한다.
     * 그 밖의 오류(저장된 요청을 읽지 못함 등)는 다시 해도 같으므로 실패로 끝내, 뒤에 있는 작업을 막지 않게 한다.
     */
    private void claimFailed(UUID id,RuntimeException error,Runnable fail) {
        log.warn("작업을 시작하지 못함 job={} ({})",id,error.toString());
        if(error instanceof DataAccessException || error instanceof TransactionException) return;
        recordFailure(id,fail);
    }
    /** 실패 표시가 안 되어도 실행기는 다음 작업을 이어 간다. 남은 작업은 cleanup이 시간이 지나면 마감한다. */
    private void recordFailure(UUID id,Runnable fail) {
        try { fail.run(); }
        catch(RuntimeException e) { log.warn("실패를 기록하지 못함 job={} ({})",id,e.toString()); }
    }
    @Scheduled(fixedDelay=60000)
    public void cleanup() { if(ready) service.cleanup(); }

    // 결제하지 않고 오래 둔 결제 대기 예약을 취소해 수량을 되돌린다. 실패해도 1분 뒤 다시 시도한다.
    @Scheduled(initialDelay=30000,fixedDelay=60000)
    public void expirePendingReservations() {
        if(!ready) return;
        try { int count=reservations.expirePending(); if(count>0) log.info("결제 대기 예약 자동 취소 {}건",count); }
        catch(DataAccessException|TransactionException e) { log.warn("결제 대기 예약 정리 실패 ({})",e.toString()); }
    }

    // 하루 한 번이면 충분하다. 서버를 자주 껐다 켜도 빠지지 않게 시작 1분 뒤에도 한 번 돌린다.
    @Scheduled(initialDelay=60000,fixedDelay=24*60*60*1000)
    public void anonymizeWithdrawn() { if(ready) withdrawals.anonymizeExpired(); }
}
