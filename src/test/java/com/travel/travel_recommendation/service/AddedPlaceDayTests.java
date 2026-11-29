package com.travel.travel_recommendation.service;

import com.travel.travel_recommendation.dto.ItineraryPlan.KeptDay;
import com.travel.travel_recommendation.dto.PlaceCandidate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

/** 관광지를 더하는 수정안에서 새 곳을 어느 날 몇 번째로 넣는지(ItineraryJobService.withAdded)와 남은 후보를 예비 관광지로 두는 것(spareAfter)을 확인한다. */
class AddedPlaceDayTests {
    /** 경도만 다른 관광지. 경도 0.01도는 약 880m다. */
    private static PlaceCandidate place(long id,Double longitude) {
        return new PlaceCandidate(id,"장소"+id,"부산 중구 "+id,"관광,명소","소개","https://www.busan.go.kr/","https://map.kakao.com/",
            LocalDateTime.of(2026,11,1,0,0),longitude,longitude==null?null:35.1,"KAKAO");
    }
    // 1일차는 서쪽(1·2), 2일차는 동쪽(5·6)에 있다.
    private final List<PlaceCandidate> kept=List.of(place(1,129.00),place(2,129.01),place(5,129.10),place(6,129.12));
    private final List<KeptDay> days=List.of(new KeptDay(List.of(1L,2L),List.of(11L),null),new KeptDay(List.of(5L,6L),List.of(12L),8L));

    // 날을 말하지 않으면 가장 가까운 날에, 그날 안에서는 덜 돌아가는 자리에 넣는다. 식당·저녁 관광은 그대로다.
    @Test void placeGoesToTheNearestDayBetweenItsNeighbours() {
        var result=ItineraryJobService.withAdded(days,List.of(place(7,129.11)),null,kept);
        assertThat(result.get(0)).isEqualTo(days.get(0));
        assertThat(result.get(1).visits()).containsExactly(5L,7L,6L);
        assertThat(result.get(1).meals()).containsExactly(12L);
        assertThat(result.get(1).evening()).isEqualTo(8L);
    }

    // "1일차에 넣어 줘"처럼 날을 말하면 더 가까운 날이 있어도 말한 날에 넣는다.
    @Test void placeGoesToTheDayTheUserNamed() {
        var result=ItineraryJobService.withAdded(days,List.of(place(7,129.11)),1,kept);
        assertThat(result.get(0).visits()).containsExactly(1L,2L,7L);
        assertThat(result.get(1)).isEqualTo(days.get(1));
    }

    // 좌표를 모르는 곳이 있으면 거리를 잴 수 없으므로 관광지가 가장 적은 날의 맨 뒤에 넣는다.
    @Test void withoutCoordinatesThePlaceGoesToTheDayWithFewestVisits() {
        var uneven=List.of(new KeptDay(List.of(1L,2L),List.of(),null),new KeptDay(List.of(5L),List.of(),null));
        var result=ItineraryJobService.withAdded(uneven,List.of(place(7,null)),null,kept);
        assertThat(result.get(0).visits()).containsExactly(1L,2L);
        assertThat(result.get(1).visits()).containsExactly(5L,7L);
    }

    // 그날의 저녁 관광으로 남길 곳(8)은 예비 관광지로 돌리지 않는다(2026-11-30). 예비 관광지가 되면 저녁 관광 후보에서 빠져
    // 2일차에 관광지를 더했을 뿐인데 1일차 저녁 관광이 사라졌다. 맨 앞의 한 곳(7)은 이번에 새로 넣는 관광지다.
    @Test void keptEveningPlaceIsNotMovedToTheSparePlaces() {
        var spare=List.of(place(7,129.11),place(8,129.13),place(9,129.14));
        assertThat(ItineraryJobService.spareAfter(spare,1,days)).extracting(PlaceCandidate::placeId).containsExactly(9L);
        // 일정을 처음부터 다시 배치하는 수정안(keptDays 없음)은 전처럼 남은 후보를 모두 예비 관광지로 둔다.
        assertThat(ItineraryJobService.spareAfter(spare,1,null)).extracting(PlaceCandidate::placeId).containsExactly(8L,9L);
    }
}
