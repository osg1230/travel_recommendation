package com.travel.travel_recommendation.repository;
import com.travel.travel_recommendation.entity.ItineraryItem;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ItineraryItemRepository extends JpaRepository<ItineraryItem,Long> {
    List<ItineraryItem> findByItineraryIdOrderByDayNoAscSequenceNoAsc(Long itineraryId);
    void deleteByItineraryId(Long itineraryId);
    List<ItineraryItem> findByItineraryIdInAndItemType(java.util.Collection<Long> itineraryIds, String itemType);
    /** 회원의 저장 일정 중 이미 지난(시작 시각이 now 이전인) 관광·식사·숙박 항목의 장소. 장소 평가는 이 장소만 받는다(2026-12-01). */
    @org.springframework.data.jpa.repository.Query("select distinct i.placeId from ItineraryItem i, Itinerary t where t.id=i.itineraryId "
        + "and t.userId=:userId and i.placeId is not null and i.itemType in ('VISIT','MEAL','STAY') and i.startAt<=:now")
    List<Long> findVisitedPlaceIds(Long userId, java.time.LocalDateTime now);
}
