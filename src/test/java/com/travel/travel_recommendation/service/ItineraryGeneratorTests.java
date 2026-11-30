package com.travel.travel_recommendation.service;

import com.travel.travel_recommendation.dto.*;
import com.travel.travel_recommendation.dto.ItineraryPlan.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ItineraryGeneratorTests {
    private final KakaoMapClient maps=mock(KakaoMapClient.class);
    private final ItineraryGenerator generator=new ItineraryGenerator(maps);
    private PlaceCandidate place(long id) {
        return new PlaceCandidate(id,"장소"+id,"강원 강릉시 경포로 "+id,"유형","소개","https://www.gn.go.kr/","https://map.kakao.com/",LocalDateTime.of(2026,9,1,0,0));
    }
    private Input input(int days,LocalTime end) {
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,days),days,null,2,days>1,false,List.of(),"");
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),days,days>1,
            List.of(place(1),place(2)),days>1?List.of(place(4)):List.of(),List.of(place(3)));
        return new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),end,KakaoMapClient.Transport.CAR,90);
    }
    @BeforeEach void setup() {
        when(maps.locate(anyString())).thenAnswer(invocation->{
            String address=invocation.getArgument(0); int id=Integer.parseInt(address.substring(address.lastIndexOf(' ')+1));
            return new KakaoMapClient.Location(address,128.8+id*0.001,37.7,Instant.now());
        });
        when(maps.travelTime(any(),any(),any())).thenAnswer(invocation->new KakaoMapClient.TravelTime(invocation.getArgument(2),601,3000,Instant.now()));
    }
    @Test void dayTripIncludesEveryAttractionMealAndTravelAllowance() {
        var input=input(1,LocalTime.of(18,0)); var result=generator.generate(input);
        var items=result.days().getFirst().items();
        assertThat(items.stream().filter(i->i.type().equals("VISIT")).map(Item::placeId)).containsExactly(1L,2L);
        assertThat(items.stream().filter(i->i.type().equals("TRANSIT"))).allSatisfy(i->assertThat(Duration.between(i.start(),i.end()).toMinutes()).isEqualTo(21));
        assertThat(items.stream().filter(i->i.type().equals("MEAL"))).hasSize(1);
        assertThat(items.stream().filter(i->i.type().equals("STAY"))).isEmpty();
        assertThat(result.days().getFirst().date()).isEqualTo(LocalDate.of(2026,10,1));
        generator.validate(input,result);
    }
    @Test void overnightEndsAtHotelAndNextDayStartsWithTransferFromHotel() {
        var input=input(2,LocalTime.of(18,0)); var result=generator.generate(input);
        assertThat(result.days()).hasSize(2);
        // 숙박하는 날은 숙소 도착 뒤 숙소 근처에서 저녁을 먹고 숙소로 돌아와 하루를 마친다.
        var first=result.days().getFirst().items();
        assertThat(first.get(ItineraryGenerator.stayIndex(first)).type()).isEqualTo("STAY");
        assertThat(first.get(first.size()-3).type()).isEqualTo("MEAL");
        assertThat(first.getLast().type()).isEqualTo("STAY");
        assertThat(result.days().get(1).items().getFirst().type()).isEqualTo("TRANSIT");
        assertThat(result.days().get(1).items().getFirst().name()).startsWith("장소4 →");
        assertThat(result.days().stream().flatMap(d->d.items().stream()).filter(i->i.type().equals("VISIT")).map(Item::placeId)).containsExactly(1L,2L);
    }
    // 숙소에서 가장 가까운 음식점까지 길찾기가 안 되면(2026-11-08 제주 품질 측정에서 일정 전체가 실패) 다음 음식점에서 저녁을 먹는다.
    @Test void unreachableDinnerRestaurantIsSkippedForTheNextOne() {
        when(maps.travelTime(any(),any(),any())).thenAnswer(invocation->{
            KakaoMapClient.Location from=invocation.getArgument(0), to=invocation.getArgument(1);
            if(from.address().endsWith(" 5") && to.address().endsWith(" 6")) throw new RecommendationException("MAP_NO_ROUTE","경로 없음");
            return new KakaoMapClient.TravelTime(invocation.getArgument(2),601,3000,Instant.now());
        });
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,List.of(),"");
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),2,true,
            List.of(place(1),place(2)),List.of(place(5)),List.of(place(3),place(6),place(7)));
        var result=generator.generate(new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,90));
        var first=result.days().getFirst().items();
        // 숙소(5) 뒤 저녁은 길이 없는 6이 아닌 다른 음식점이다.
        var dinner=first.stream().filter(i->i.type().equals("MEAL")).toList().getLast();
        assertThat(first.indexOf(dinner)).isGreaterThan(ItineraryGenerator.stayIndex(first));
        assertThat(dinner.placeId()).isNotEqualTo(6L);
        verify(maps,atLeastOnce()).travelTime(argThat(l->l!=null && l.address().endsWith(" 5")),argThat(l->l!=null && l.address().endsWith(" 6")),any());
    }
    // 오후 3시에 시작하는 날은 점심을 넣지 않고 관광부터 한다. 저녁은 평소처럼 넣는다(부산 오후 반나절 페르소나).
    @Test void dayStartingInTheAfternoonHasNoLunch() {
        var base=input(1,LocalTime.of(21,0));
        var input=new Input(base.places().jobId(),base.places(),base.conditions(),LocalTime.of(15,0),LocalTime.of(21,0),KakaoMapClient.Transport.CAR,60);
        var items=generator.generate(input).days().getFirst().items();
        assertThat(items.getFirst().type()).isNotEqualTo("MEAL");
        var meals=items.stream().filter(i->"MEAL".equals(i.type())).toList();
        assertThat(meals).hasSize(1);
        assertThat(meals.getFirst().start()).isAfterOrEqualTo(LocalTime.of(17,0));
        // 관광이 17시 전에 끝나도 저녁은 빠지지 않는다. 17시까지 자유시간을 두고 저녁을 먹는다(부산 오후 반나절에서 저녁이 빠졌던 경우).
        var oneSpot=new PlaceCandidateView(UUID.randomUUID(),base.places().destination(),1,false,List.of(place(1)),List.of(),List.of(place(3)));
        var shortDay=generator.generate(new Input(oneSpot.jobId(),oneSpot,base.conditions(),LocalTime.of(15,0),LocalTime.of(21,0),KakaoMapClient.Transport.CAR,60))
            .days().getFirst().items();
        assertThat(shortDay).anyMatch(i->"FREE".equals(i.type()));
        var dinner=shortDay.stream().filter(i->"MEAL".equals(i.type())).toList();
        assertThat(dinner).hasSize(1);
        assertThat(dinner.getFirst().start()).isAfterOrEqualTo(LocalTime.of(17,0));
        // 오후 1시에 시작하면 전처럼 점심부터 먹는다.
        var earlier=new Input(base.places().jobId(),base.places(),base.conditions(),LocalTime.of(13,0),LocalTime.of(21,0),KakaoMapClient.Transport.CAR,60);
        assertThat(generator.generate(earlier).days().getFirst().items().getFirst().type()).isEqualTo("MEAL");
    }
    // 숙소 건물 안 음식점은 숙소와 좌표가 몇 m만 달라 카카오가 경로를 주지 않는다(5m 이내, result_code 104).
    // 예전에는 점심 뒤 숙소로 가는 구간이 '경로 없음'이 되어 관광지가 모두 빠지고 일정이 실패했다(2026-11-09 제주 3세대 가족 페르소나).
    @Test void restaurantInsideTheHotelIsAFiveMinuteMoveWithoutRouting() {
        when(maps.travelTime(any(),any(),any())).thenAnswer(invocation->{
            KakaoMapClient.Location from=invocation.getArgument(0), to=invocation.getArgument(1);
            if(Math.abs(from.longitude()-to.longitude())<0.0001) throw new RecommendationException("MAP_NO_ROUTE","5m 이내");
            return new KakaoMapClient.TravelTime(invocation.getArgument(2),601,3000,Instant.now());
        });
        var hotel=new PlaceCandidate(5L,"리조트","제주특별자치도 제주시 명림로 575-107","숙박 > 리조트","소개","https://place.map.kakao.com/5",
            "https://map.kakao.com/",LocalDateTime.now(),128.81,37.7,"KAKAO");
        var hotelRestaurant=new PlaceCandidate(6L,"리조트 식당","제주특별자치도 제주시 명림로 575-107","음식점 > 한식","소개","https://place.map.kakao.com/6",
            "https://map.kakao.com/",LocalDateTime.now(),128.81002,37.70001,"KAKAO");
        var conditions=new ConfirmedTravelConditions("KEYWORD","","제주",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,List.of(),"");
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"제주","제주","소개","https://www.jeju.go.kr/",LocalDateTime.of(2026,9,1,0,0)),2,true,
            List.of(place(1),place(2)),List.of(hotel),List.of(hotelRestaurant));
        var result=generator.generate(new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,90));
        var first=result.days().getFirst().items();
        // 식당 → 숙소는 길찾기 없이 5분 여유로 넣는다.
        var toHotel=first.stream().filter(i->"TRANSIT".equals(i.type()) && Long.valueOf(5L).equals(i.placeId())).findFirst().orElseThrow();
        assertThat(java.time.Duration.between(toHotel.start(),toHotel.end()).toMinutes()).isEqualTo(5);
        assertThat(toHotel.travelSeconds()).isNull();
        assertThat(first.stream().filter(i->"VISIT".equals(i.type()))).isNotEmpty();
    }
    // 한라산은 카카오 좌표(산 한가운데)로는 길이 없어 예전에는 빠졌다. 어리목 입구 좌표로 길을 찾아 일정에 넣고, 탐방 기준을 적는다.
    @Test void hallasanIsReachedThroughItsTrailEntrance() {
        var center=new KakaoMapClient.Location("제주특별자치도 제주시 오등동 산 182",126.54218215526396,33.37668525552216,Instant.now());
        when(maps.travelTime(any(),any(),any())).thenAnswer(invocation->{
            KakaoMapClient.Location from=invocation.getArgument(0), to=invocation.getArgument(1);
            if(center.longitude()==to.longitude() || center.longitude()==from.longitude()) throw new RecommendationException("MAP_NO_ROUTE","도로 없음");
            return new KakaoMapClient.TravelTime(invocation.getArgument(2),601,3000,Instant.now());
        });
        var hallasan=new PlaceCandidate(50L,"한라산국립공원",center.address(),"여행 > 관광,명소 > 국립공원","소개","https://place.map.kakao.com/50",
            "https://map.kakao.com/",LocalDateTime.now(),center.longitude(),center.latitude(),"KAKAO");
        var conditions=new ConfirmedTravelConditions("KEYWORD","","제주",LocalDate.of(2026,10,1),LocalDate.of(2026,10,1),1,null,2,false,false,List.of(),"");
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"제주","제주","소개","https://www.jeju.go.kr/",LocalDateTime.of(2026,9,1,0,0)),1,false,
            List.of(hallasan,place(2)),List.of(),List.of(place(3),place(6)));
        var input=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,90);
        var result=generator.generate(input);
        var visit=result.days().getFirst().items().stream().filter(i->Long.valueOf(50L).equals(i.placeId())).findFirst().orElseThrow();
        assertThat(java.time.Duration.between(visit.start(),visit.end()).toMinutes()).isEqualTo(240);
        assertThat(visit.note()).contains("탐방: 한라산 어리목탐방안내소");
        generator.validate(input,result);
    }
    @Test void picksHotelNearestToAttractionsAndDoesNotRepeatRestaurants() {
        // 관광지 1·2 근처의 숙소 5와 멀리 있는 숙소 40. 목록의 첫 후보(40)가 아니라 가까운 5를 골라야 한다.
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,List.of(),"");
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),2,true,
            List.of(place(1),place(2)),List.of(place(40),place(5)),List.of(place(3),place(6),place(7)));
        var input=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,90);
        var result=generator.generate(input);
        assertThat(result.lodging().chosenPlaceId()).isEqualTo(5L);
        assertThat(result.lodging().options()).extracting(StayOption::placeId).containsExactly(5L,40L);
        // 숙소를 고른 이유는 일정 기준으로 적는다: 1일차 마지막 장소 → 숙소, 숙소 → 2일차 첫 장소 이동시간과 저녁 식당까지의 거리.
        assertThat(result.lodging().reason()).startsWith("1일차 마지막 장소(")
            .contains("에서 차로 약 11분, 숙소에서 2일차 첫 장소(장소2)까지 차로 약 11분이에요.").contains("저녁 식당(");
        var firstDay=result.days().getFirst().items();
        var stay=firstDay.get(ItineraryGenerator.stayIndex(firstDay));
        assertThat(stay.placeId()).isEqualTo(5L);
        // 숙소 후보와 확인 안내는 초안의 첫 숙박 항목에 한 번만 보여 주므로 항목마다 적지 않는다.
        assertThat(stay.note()).isEqualTo("숙소 도착·휴식");
        // 이틀 동안 식사 3번(1일차 점심·저녁, 2일차 점심)에 음식점 후보가 3곳이면 같은 곳을 반복하지 않는다.
        var meals=result.days().stream().flatMap(d->d.items().stream()).filter(i->i.type().equals("MEAL")).toList();
        assertThat(meals).extracting(Item::placeId).doesNotHaveDuplicates();
        // 식사 항목에 음식 분류·고른 이유를 적고, 지역 대표 음식은 첫 식사에만 적는다. 운영정보가 없으면 '확인 필요' 줄을 붙이지 않는다.
        assertThat(meals.getFirst().note()).startsWith("식사 · 유형").contains("위치: 장소").contains("초당두부").doesNotContain("확인 필요");
        assertThat(meals.subList(1,meals.size())).allSatisfy(m->assertThat(m.note()).doesNotContain("초당두부"));
        generator.validate(input,result);
        // 날마다 다른 숙소로 바꾼 결과는 받지 않는다.
        var days=new ArrayList<>(result.days());
        var firstItems=new ArrayList<>(days.getFirst().items());
        int stayAt=ItineraryGenerator.stayIndex(firstItems);
        var last=firstItems.get(stayAt);
        firstItems.set(stayAt,new Item(last.type(),40L,last.name(),last.start(),last.end(),last.note(),last.mapUrl(),last.sourceUrl(),null,null));
        days.set(0,new Day(1,days.getFirst().date(),firstItems));
        var changed=new Result(result.destination(),days,result.transport(),result.createdAt()).withLodging(result.lodging());
        assertThatThrownBy(()->generator.validate(input,changed)).isInstanceOf(RecommendationException.class);
    }
    private PlaceCandidate popularStay(long id) {
        return new PlaceCandidate(id,"숙소"+id,"강원 강릉시 경포로 "+id,"여행 > 숙박 > 호텔","소개","https://www.gn.go.kr/","https://map.kakao.com/",
            LocalDateTime.of(2026,9,1,0,0),null,null,"SYSTEM",null,true);
    }
    private Result overnightWithStays(List<PlaceCandidate> stays) {
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,List.of(),"");
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),2,true,
            List.of(place(1),place(2)),stays,List.of(place(3),place(6),place(7)));
        return generator.generate(new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,90));
    }
    // 가장 가까운 숙소(5, 관광지와 평균 약 0.3km)보다 2km 안쪽으로만 더 먼 관광공사 인기 숙소(20, 약 1.6km)가 있으면 그곳을 고르고 이유에 적는다.
    // 인기 숙소가 그보다 멀면(55, 약 4.7km) 가까운 숙소를 쓴다.
    @Test void prefersPopularStayWithinTwoKilometers() {
        var popular=overnightWithStays(List.of(place(5),popularStay(20)));
        assertThat(popular.lodging().chosenPlaceId()).isEqualTo(20L);
        assertThat(popular.lodging().options()).extracting(StayOption::placeId).containsExactly(20L,5L);
        assertThat(popular.lodging().reason()).endsWith(ItineraryGenerator.POPULAR_STAY);
        var firstDay=popular.days().getFirst().items();
        assertThat(firstDay.get(ItineraryGenerator.stayIndex(firstDay)).placeId()).isEqualTo(20L);

        var far=overnightWithStays(List.of(place(5),popularStay(55)));
        assertThat(far.lodging().chosenPlaceId()).isEqualTo(5L);
        assertThat(far.lodging().reason()).doesNotContain(ItineraryGenerator.POPULAR_STAY);
    }
    // 숙박이 이틀 이상이면 날마다 숙소를 오가는 시간 중 가장 긴 시간을 적는다. 이동시간을 읽지 못하면 평균 직선거리로 적는다.
    @Test void stayReasonSummarizesSeveralNightsAndFallsBackToDistance() {
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,3),3,null,2,true,false,List.of(),"");
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),3,true,
            List.of(place(1),place(2),place(8)),List.of(place(4)),List.of(place(3),place(6),place(7)));
        var result=generator.generate(new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,90));
        assertThat(result.lodging().reason()).startsWith("날마다 마지막 장소에서 숙소까지 최대 약 11분, 숙소에서 다음 날 첫 장소까지 최대 약 11분 걸려요.");
        var option=result.lodging().options().getFirst();
        assertThat(ItineraryGenerator.stayReason(List.of(result.days().getLast()),null,option,"",KakaoMapClient.Transport.CAR,Map.of()))
            .isEqualTo("방문할 관광지들과 평균 직선 약 "+option.averageKilometers()+"km 떨어져 있어요.");
    }
    // 09~18시 1박 2일: 1일차는 관광 → 숙소 도착·휴식 → 18시 숙소 근처 저녁(점심과 다른 곳), 2일차(마지막 날)는 저녁이 없다.
    @Test void stayDayAddsDinnerNearHotelAfterArrival() {
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,List.of(),"");
        // 숙소 5 바로 옆 음식점 7, 관광지 옆 음식점 3.
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),2,true,
            List.of(place(1),place(2)),List.of(place(5)),List.of(place(3),place(7)));
        var input=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,90);
        var result=generator.generate(input);
        var first=result.days().getFirst().items();
        int stayAt=ItineraryGenerator.stayIndex(first);
        var meals=first.stream().filter(i->i.type().equals("MEAL")).toList();
        assertThat(meals).hasSize(2);
        var dinner=meals.getLast();
        // 저녁 뒤에는 식당 → 숙소 이동과 숙소 복귀만 온다.
        assertThat(first.subList(first.indexOf(dinner)+1,first.size()).stream().map(Item::type).toList()).containsExactly("TRANSIT","STAY");
        assertThat(first.indexOf(dinner)).isGreaterThan(stayAt);
        assertThat(dinner.start()).isEqualTo(LocalTime.of(18,0));
        assertThat(dinner.note()).startsWith("저녁 식사").contains("위치: 장소5에서 직선 약");
        assertThat(dinner.placeId()).isNotEqualTo(meals.getFirst().placeId());
        // 숙소 휴식은 저녁 출발 전까지 이어진다. 관광은 하루 종료 시간(18시) 안이다.
        assertThat(first.get(stayAt).end()).isBefore(LocalTime.of(18,0));
        assertThat(first.stream().filter(i->i.type().equals("VISIT"))).allSatisfy(i->assertThat(i.end()).isBeforeOrEqualTo(LocalTime.of(18,0)));
        assertThat(result.days().get(1).items().stream().filter(i->i.type().equals("MEAL"))).hasSize(1);
        generator.validate(input,result);
        var report=ItineraryConditionReport.evaluate(input,result);
        assertThat(report.complete()).isTrue();
        assertThat(report.checks()).anySatisfy(c->{ assertThat(c.name()).isEqualTo("시간 충돌"); assertThat(c.detail()).contains("저녁 관광은 22:00까지"); });
        assertThat(report.checks()).anySatisfy(c->{ assertThat(c.name()).isEqualTo("숙박"); assertThat(c.detail()).contains("숙소 근처에서 저녁"); });
        // 저녁 뒤에 관광을 더 넣은 결과는 받지 않는다.
        var days=new ArrayList<>(result.days());
        var items=new ArrayList<>(first);
        var extra=items.get(stayAt);
        items.add(new Item("VISIT",2L,"장소2",first.getLast().end(),first.getLast().end().plusMinutes(90),"",extra.mapUrl(),extra.sourceUrl(),null,null));
        days.set(0,new Day(1,days.getFirst().date(),items));
        var changed=new Result(result.destination(),days,result.transport(),result.createdAt()).withLodging(result.lodging());
        assertThatThrownBy(()->generator.validate(input,changed)).isInstanceOf(RecommendationException.class);
    }
    // 1박 2일: 숙소 근처 저녁 뒤 가까운 저녁 관광 한 곳(60분)을 넣고 숙소로 돌아온다. 마지막 날에는 저녁 관광이 없다.
    @Test void stayDayAddsEveningSpotAfterDinnerAndReturnsToHotel() {
        var base=input(2,LocalTime.of(18,0));
        var tower=new PlaceCandidate(8L,"광장8","강원 강릉시 경포로 8","여행 > 관광,명소 > 광장","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var input=base.withEvening(List.of(tower));
        var result=generator.generate(input);
        var first=result.days().getFirst().items();
        int stayAt=ItineraryGenerator.stayIndex(first);
        var after=first.subList(stayAt+1,first.size()).stream().map(Item::type).filter(t->!t.equals("TRANSIT")).toList();
        assertThat(after).containsExactly("MEAL","VISIT","STAY");
        var evening=first.stream().filter(i->i.type().equals("VISIT") && i.placeId()==8L).findFirst().orElseThrow();
        assertThat(Duration.between(evening.start(),evening.end()).toMinutes()).isEqualTo(ItineraryGenerator.EVENING_MINUTES);
        assertThat(evening.start()).isAfter(LocalTime.of(19,0));
        assertThat(evening.note()).startsWith("저녁 관광").contains("밤에도 둘러볼 수 있는지");
        assertThat(first.getLast().type()).isEqualTo("STAY");
        assertThat(first.getLast().placeId()).isEqualTo(first.get(stayAt).placeId());
        assertThat(first.getLast().end()).isBeforeOrEqualTo(LocalTime.of(22,0));
        assertThat(result.days().get(1).items()).noneMatch(i->Long.valueOf(8L).equals(i.placeId()));
        generator.validate(input,result);
        var report=ItineraryConditionReport.evaluate(input,result);
        assertThat(report.complete()).isTrue();
        assertThat(report.checks()).anySatisfy(c->{ assertThat(c.name()).isEqualTo("숙박"); assertThat(c.detail()).contains("저녁 관광"); });
        // 저녁 관광 후보가 아닌 곳을 저녁에 넣은 결과는 받지 않는다.
        var items=new ArrayList<>(first);
        int at=items.indexOf(evening);
        items.set(at,new Item("VISIT",2L,"장소2",evening.start(),evening.end(),"",evening.mapUrl(),evening.sourceUrl(),null,null));
        var days=new ArrayList<>(result.days()); days.set(0,new Day(1,days.getFirst().date(),items));
        var forged=new Result(result.destination(),days,result.transport(),result.createdAt()).withLodging(result.lodging());
        assertThatThrownBy(()->generator.validate(input,forged)).isInstanceOf(RecommendationException.class);
    }
    // 하루 방문 수는 저녁 관광까지 센다. 하루 1곳(필수)을 낮 관광으로 채운 날은 저녁 관광을 넣지 않아 조건표도 충족이다.
    @Test void requiredDailyVisitsFilledByDayLeavesNoEveningSpot() {
        var base=input(2,LocalTime.of(18,0));
        var tower=new PlaceCandidate(8L,"광장8","강원 강릉시 경포로 8","여행 > 관광,명소 > 광장","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var input=new Input(base.recommendationId(),base.places(),base.conditions(),base.start(),base.end(),base.transport(),90,null,
            new Constraints(List.of(),1,true,null,List.of()),List.of()).withEvening(List.of(tower));
        var result=generator.generate(input);
        assertThat(result.days()).allSatisfy(d->assertThat(d.items().stream().filter(i->i.type().equals("VISIT"))).hasSize(1));
        assertThat(result.days().getFirst().items()).noneMatch(i->Long.valueOf(8L).equals(i.placeId()));
        generator.validate(input,result);
        var report=ItineraryConditionReport.evaluate(input,result);
        assertThat(report.complete()).isTrue();
        assertThat(report.checks()).anySatisfy(c->{ assertThat(c.name()).isEqualTo("하루 방문 수"); assertThat(c.status()).isEqualTo(ItineraryConditionReport.Status.MET); });
    }
    // 낮 관광이 정한 수보다 적은 숙박일은 저녁 관광 한 곳으로 채우고, 조건표도 저녁 관광을 포함해 센다.
    @Test void eveningSpotCountsTowardDailyVisits() {
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,List.of(),"");
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),2,true,
            List.of(place(1),place(2),place(5),place(6)),List.of(place(4)),List.of(place(3),place(7)));
        var tower=new PlaceCandidate(8L,"광장8","강원 강릉시 경포로 8","여행 > 관광,명소 > 광장","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var input=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,90,null,
            new Constraints(List.of(),3,false,null,List.of()),List.of()).withEvening(List.of(tower));
        var result=generator.generate(input);
        var first=result.days().getFirst().items();
        assertThat(first.stream().filter(i->i.type().equals("VISIT"))).hasSize(3);
        assertThat(first).anyMatch(i->Long.valueOf(8L).equals(i.placeId()));
        generator.validate(input,result);
        var report=ItineraryConditionReport.evaluate(input,result);
        assertThat(report.checks()).anySatisfy(c->{ assertThat(c.name()).isEqualTo("하루 방문 수"); assertThat(c.detail()).contains("1일차 3곳(저녁 관광 1곳 포함)"); });
    }
    // "여유롭게"라고 적은 여행은 위와 같은 조건(하루 3곳 선호, 낮 2곳)이어도 저녁 관광을 넣지 않고 저녁 식사 뒤 숙소로 돌아와 하루를 마친다.
    @Test void relaxedTripHasNoEveningSpot() {
        var conditions=new ConfirmedTravelConditions("TEXT","강릉으로 1박 2일 여유롭게 다녀오고 싶어요","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,List.of(),"");
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),2,true,
            List.of(place(1),place(2),place(5),place(6)),List.of(place(4)),List.of(place(3),place(7)));
        var tower=new PlaceCandidate(8L,"광장8","강원 강릉시 경포로 8","여행 > 관광,명소 > 광장","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var input=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,90,null,
            RelaxedPace.apply(null,conditions),List.of()).withEvening(List.of(tower));
        var result=generator.generate(input);
        var first=result.days().getFirst().items();
        assertThat(first.stream().filter(i->i.type().equals("VISIT"))).hasSize(2);
        assertThat(first).noneMatch(i->Long.valueOf(8L).equals(i.placeId()));
        // 저녁 관광이 없어도 식당에서 끝나지 않고 식당 → 숙소 이동과 숙소 복귀가 들어간다(2026-11-19).
        int stayAt=ItineraryGenerator.stayIndex(first);
        assertThat(first.subList(stayAt+1,first.size()).stream().map(Item::type).toList()).containsExactly("TRANSIT","MEAL","TRANSIT","STAY");
        assertThat(first.getLast().placeId()).isEqualTo(first.get(stayAt).placeId());
        assertThat(first.getLast().note()).startsWith("저녁 식사 뒤 숙소 복귀");
        assertThat(first.getLast().end()).isBeforeOrEqualTo(LocalTime.of(22,0));
        generator.validate(input,result);
        var report=ItineraryConditionReport.evaluate(input,result);
        assertThat(report.checks()).anySatisfy(c->{ assertThat(c.name()).isEqualTo("숙박"); assertThat(c.status()).isNotEqualTo(ItineraryConditionReport.Status.UNMET); });
        assertThat(report.checks()).anySatisfy(c->{ assertThat(c.name()).isEqualTo("하루 방문 수");
            assertThat(c.status()).isEqualTo(ItineraryConditionReport.Status.MET); assertThat(c.detail()).contains("여유 있는 일정"); });
    }
    // 하루 시간이 길고 체류가 짧아도 예비 관광지로 채우는 것은 하루 4곳까지다.
    @Test void spareFillStopsAtFourVisitsADay() {
        var base=input(1,LocalTime.of(21,0));
        var reserve=java.util.stream.LongStream.rangeClosed(10,17).mapToObj(this::place).toList();
        var input=new Input(base.recommendationId(),base.places(),base.conditions(),LocalTime.of(8,0),LocalTime.of(21,0),base.transport(),30,null,null,reserve);
        var result=generator.generate(input);
        assertThat(result.days().getFirst().items().stream().filter(i->i.type().equals("VISIT"))).hasSize(TripConstraints.MAX_AUTO_DAILY);
        generator.validate(input,result);
    }
    // 같은 하루라도 여행 속도로 '알차게'를 골랐으면 예비 관광지를 한 곳 더(5곳) 넣고, 조건 확인표에 그 이유를 적는다.
    @Test void packedPaceLetsSpareFillReachFiveVisits() {
        var base=input(1,LocalTime.of(21,0));
        var reserve=java.util.stream.LongStream.rangeClosed(10,17).mapToObj(this::place).toList();
        var packed=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,1),1,null,2,false,false,
            List.of(new TravelKeyword(1L,"PACE","알차게",null)),"");
        var input=new Input(base.recommendationId(),base.places(),packed,LocalTime.of(8,0),LocalTime.of(21,0),base.transport(),30,null,null,reserve);
        var result=generator.generate(input);
        assertThat(result.days().getFirst().items().stream().filter(i->i.type().equals("VISIT"))).hasSize(RelaxedPace.PACKED_DAILY_CAP);
        generator.validate(input,result);
        assertThat(ItineraryConditionReport.evaluate(input,result).checks()).anySatisfy(c->{
            assertThat(c.name()).isEqualTo("하루 방문 수"); assertThat(c.detail()).contains("알차게를 골라"); });
    }
    // 첫날은 집에서 출발(07:00, 편도 120분 + 여유 10분 → 09:10 도착)해 도착 뒤 관광하고, 마지막 날은 20:00까지 집에 도착하도록 마친다.
    @Test void homeDepartureAndReturnFrameTheTrip() {
        var home=new HomeTrip("서울 송파구",LocalTime.of(7,0),LocalTime.of(20,0),120,"자동차 · 카카오 길찾기",Instant.now());
        var input=input(2,LocalTime.of(18,0)).withHome(home);
        assertThat(input.dayStart(1)).isEqualTo(LocalTime.of(9,10));
        assertThat(input.dayEnd(2)).isEqualTo(LocalTime.of(17,50));
        assertThat(input.dayStart(2)).isEqualTo(LocalTime.of(9,0));
        var result=generator.generate(input);
        var first=result.days().getFirst().items();
        assertThat(first.getFirst().placeId()).isNull();
        assertThat(first.getFirst().type()).isEqualTo("TRANSIT");
        assertThat(first.getFirst().start()).isEqualTo(LocalTime.of(7,0));
        assertThat(first.getFirst().end()).isEqualTo(LocalTime.of(9,10));
        assertThat(first.getFirst().name()).isEqualTo("서울 송파구 → 강릉");
        assertThat(first.get(1).start()).isEqualTo(LocalTime.of(9,10));
        var last=result.days().get(1).items();
        assertThat(last.getLast().placeId()).isNull();
        assertThat(last.getLast().name()).endsWith("→ 서울 송파구");
        assertThat(Duration.between(last.getLast().start(),last.getLast().end()).toMinutes()).isEqualTo(130);
        assertThat(last.getLast().end()).isBeforeOrEqualTo(LocalTime.of(20,0));
        generator.validate(input,result);
        var report=ItineraryConditionReport.evaluate(input,result);
        assertThat(report.complete()).isTrue();
        // 집 이동은 같은 주소 안 이동으로 세지 않고, 편도 시간과 근거를 따로 적는다.
        assertThat(report.checks()).anySatisfy(c->{ assertThat(c.name()).isEqualTo("이동시간");
            assertThat(c.detail()).contains("모두 카카오 예상 이동시간").contains("집 → 여행지는 편도 약 2시간"); });
    }
    // 집에서 출발해 12:40에 도착하면 첫 관광지(13:30 넘어 끝남) 전에 그 근처에서 점심부터 먹는다.
    @Test void lateArrivalEatsLunchBeforeTheFirstVisit() {
        var home=new HomeTrip("청주",LocalTime.of(9,0),LocalTime.of(19,0),210,"직접 입력한 편도 시간",null);
        var input=input(2,LocalTime.of(18,0)).withHome(home);
        assertThat(input.dayStart(1)).isEqualTo(LocalTime.of(12,40));
        var result=generator.generate(input);
        var first=result.days().getFirst().items().stream().filter(i->i.placeId()!=null && !i.type().equals("TRANSIT")).toList();
        assertThat(first.getFirst().type()).isEqualTo("MEAL");
        assertThat(first.getFirst().start()).isEqualTo(LocalTime.of(12,40));
        assertThat(first.get(1).type()).isEqualTo("VISIT");
        generator.validate(input,result);
        // 11시 전에 시작하는 날은 지금처럼 관광부터 한다.
        var morning=generator.generate(input(2,LocalTime.of(18,0)));
        assertThat(morning.days().getFirst().items().getFirst().type()).isEqualTo("VISIT");
    }
    // 수정 요청으로 뺀 식당은 쓰지 않고, 가고 싶다고 한 식당은 가까우면 먼저 쓰며, 고른 숙소를 쓴다.
    @Test void revisionChoicesSteerRestaurantsAndStay() {
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,List.of(),"");
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),2,true,
            List.of(place(1),place(2)),List.of(place(5),place(40)),List.of(place(3),place(6),place(7),place(8)));
        var base=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,90);
        var input=base.withChoices(new Choices(List.of(3L),List.of(8L),40L));
        var result=generator.generate(input);
        var meals=result.days().stream().flatMap(d->d.items().stream()).filter(i->i.type().equals("MEAL")).toList();
        assertThat(meals).extracting(Item::placeId).doesNotContain(3L).contains(8L);
        assertThat(meals.stream().filter(m->m.placeId()==8L).findFirst().orElseThrow().note()).contains("고른 이유: 수정 요청에서 고른 식당");
        assertThat(result.lodging().chosenPlaceId()).isEqualTo(40L);
        assertThat(result.lodging().options().getFirst().placeId()).isEqualTo(40L);
        assertThat(result.lodging().reason()).endsWith("수정 요청에서 고른 숙소예요.");
        generator.validate(input,result);
    }
    // 돌아갈 곳이 출발지와 다르면 마지막 날 그곳까지의 시간(200분)으로 관광을 마치는 시각을 정하고, 마지막 이동도 그곳으로 간다.
    @Test void returnToAnotherPlaceUsesItsOwnTravelTime() {
        var home=new HomeTrip("서울 송파구",LocalTime.of(7,0),LocalTime.of(20,0),120,"직접 입력한 편도 시간",null,"대전 서구",200,"직접 입력한 편도 시간");
        var input=input(2,LocalTime.of(18,0)).withHome(home);
        assertThat(input.dayEnd(2)).isEqualTo(LocalTime.of(16,30));
        var result=generator.generate(input);
        var last=result.days().get(1).items().getLast();
        assertThat(last.name()).endsWith("→ 대전 서구");
        assertThat(Duration.between(last.start(),last.end()).toMinutes()).isEqualTo(210);
        assertThat(last.note()).contains("20:00까지 대전 서구에 도착");
        generator.validate(input,result);
        assertThat(ItineraryConditionReport.evaluate(input,result).checks()).anySatisfy(c->assertThat(c.detail()).contains("여행지 → 대전 서구는 약 3시간 20분"));
    }
    // 당일치기에서 집 오가는 시간을 빼면 4시간이 안 되면 만들지 않고 이유를 알린다.
    @Test void dayTripTooShortAfterHomeTravelIsRejected() {
        var home=new HomeTrip("서울",LocalTime.of(9,0),LocalTime.of(18,0),180,"직접 입력",null);
        var input=input(1,LocalTime.of(18,0)).withHome(home);
        assertThatThrownBy(()->generator.checkInput(input)).isInstanceOfSatisfying(RecommendationException.class,
            e->assertThat(e.getMessage()).contains("4시간보다 짧아요").contains("12:10~14:50"));
    }
    // 하루 종료를 늦게(20:50) 정해도 숙박하는 날 저녁은 한 번만 넣는다(점심 1 + 저녁 1). 마지막 날은 점심만 있다.
    @Test void stayDayDinnerIsAddedOnlyOnce() {
        var late=input(2,LocalTime.of(20,50));
        var result=generator.generate(late);
        var first=result.days().getFirst().items();
        assertThat(first.stream().filter(i->i.type().equals("MEAL"))).hasSize(2);
        assertThat(first.stream().filter(i->i.type().equals("MEAL") && i.note().startsWith("저녁 식사"))).hasSize(1);
        assertThat(result.days().get(1).items().stream().filter(i->i.type().equals("MEAL"))).hasSize(1);
        generator.validate(late,result);
    }
    // 내 기록 점수를 받은 관광지(picking.myTaste)에만 고른 이유 '즐겨찾기·높게 평가한 곳과 비슷한 종류'를 붙인다(2026-11-09).
    @Test void likedKindPlacesShowTheReason() {
        var plain=input(2,LocalTime.of(18,0));
        var visits=generator.generate(plain).days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).toList();
        long liked=visits.getFirst().placeId();
        var input=plain.withPicking(new Picking(List.of(),true,List.of(),null,List.of(),Map.of(),Map.of(),List.of(liked)));
        var day1=generator.generate(input).days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).toList();
        assertThat(day1.stream().filter(i->i.placeId()==liked).findFirst().orElseThrow().note())
            .contains("즐겨찾기·높게 평가한 곳과 비슷한 종류");
        assertThat(day1.stream().filter(i->i.placeId()!=liked)).allSatisfy(i->assertThat(i.note()).doesNotContain("즐겨찾기"));
    }
    // 중심 장소가 둘이면 날마다 하나씩 그날 첫 관광지로 넣고, 가까운 관광지는 그 중심 장소의 날에 넣는다.
    @Test void eachDayStartsAtItsCenterPlaceWithNearbyAttractions() {
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,List.of(),"");
        // 1·2·3은 서로 가깝고, 29·30·31은 그쪽과 멀리 떨어진 무리다(경도 0.001 = 약 90m).
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),2,true,
            List.of(place(2),place(29),place(3),place(31),place(1),place(30)),List.of(place(16)),List.of(place(4),place(28)));
        var input=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,60,
            null,new Constraints(List.of(),null,false,null,List.of(),null,List.of(30L,1L)),List.of());
        var result=generator.generate(input);
        var day1=result.days().get(0).items().stream().filter(i->i.type().equals("VISIT")).toList();
        var day2=result.days().get(1).items().stream().filter(i->i.type().equals("VISIT")).toList();
        assertThat(day1.getFirst().placeId()).isEqualTo(30L);
        assertThat(day1.getFirst().note()).contains("고른 이유: 일정의 중심");
        assertThat(day1).extracting(Item::placeId).containsExactlyInAnyOrder(30L,29L,31L);
        assertThat(day2.getFirst().placeId()).isEqualTo(1L);
        assertThat(day2).extracting(Item::placeId).containsExactlyInAnyOrder(1L,2L,3L);
        assertThat(day1.get(1).note()).doesNotContain("일정의 중심");
        generator.validate(input,result);
    }
    // 중심 장소가 하나뿐이고 필수 방문 장소가 멀리 있으면, 필수 장소와 그 주변 관광지를 다른 날로 함께 묶는다(2026-11-29).
    // 예전에는 필수 장소를 1일차에 먼저 넣어 가까운 곳끼리(30·29) 다른 날로 나뉘었다.
    @Test void farRequiredPlaceSharesADayWithItsNeighbours() {
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,List.of(),"");
        // 1·2는 서로 가깝고, 29·30은 그쪽과 약 2.5km 떨어진 무리다. 중심 장소는 1, 필수 장소는 30이다.
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),2,true,
            List.of(place(1),place(30),place(2),place(29)),List.of(place(16)),List.of(place(4),place(28)));
        var input=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,60,
            null,new Constraints(List.of(30L),null,false,null,List.of(),null,List.of(1L)),List.of());
        var result=generator.generate(input);
        var days=visitsByDay(result);
        assertThat(days.get(0)).containsExactlyInAnyOrder(1L,2L);
        assertThat(days.get(1)).containsExactlyInAnyOrder(30L,29L);
        generator.validate(input,result);
    }
    /** 장소 1과 60을 바로 잇는 구간만 자동차 2시간을 넘게 한다(양쪽 방향 모두). 다른 구간은 10분이다. */
    private void makeLegBetween1And60TooLong() {
        when(maps.travelTime(any(),any(),any())).thenAnswer(invocation->{
            KakaoMapClient.Location a=invocation.getArgument(0), b=invocation.getArgument(1);
            double west=Math.min(a.longitude(),b.longitude()), east=Math.max(a.longitude(),b.longitude());
            boolean between1And60=Math.abs(west-128.801)<0.0001 && Math.abs(east-128.860)<0.0001;
            return new KakaoMapClient.TravelTime(invocation.getArgument(2),between1And60?7300:601,3000,Instant.now());
        });
    }
    // 필수 장소(60)가 1일차 중심 장소(1)에서만 너무 멀면 일정 전체를 실패시키지 않고 다른 날에 넣는다(2026-11-30).
    // 부산 대중교통 1박 2일에서 1일차 중심 장소 감지해변 다음에 필수 장소 광안리해변테마거리를 넣으려다
    // "가는 길이 1시간 30분을 넘거나 경로를 찾지 못했어요"로 초안을 만들지 못했다(2일차 중심 장소에서는 갈 수 있었다).
    @Test void requiredPlaceTooFarFromTheFirstDayCenterGoesToAnotherDay() {
        makeLegBetween1And60TooLong();
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,List.of(),"");
        // 중심 장소는 1(1일차)·30(2일차)이고, 나머지 45·50·60은 모두 30 쪽에 더 가깝다.
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),2,true,
            List.of(place(1),place(30),place(60),place(45),place(50)),List.of(place(16)),List.of(place(4),place(28)));
        var input=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,60,
            null,new Constraints(List.of(60L),null,false,null,List.of(),null,List.of(1L,30L)),List.of());
        var result=generator.generate(input);
        var days=visitsByDay(result);
        // 하루 안의 순서는 더 짧은 길로 다시 잡힐 수 있어 날짜별 묶음만 본다.
        assertThat(days.get(0)).containsExactlyInAnyOrder(1L,45L,50L);
        assertThat(days.get(1)).containsExactlyInAnyOrder(30L,60L);
        assertThat(result.skipped()).isEmpty();
        generator.validate(input,result);
    }
    // 마지막 날에도 먼저 넣은 중심 장소(1)에서 필수 장소(60)로 갈 수 없으면, 필수 장소를 그날 맨 처음에 두고 그날을 다시 짠다.
    // 필수 장소가 먼저라, 필수 장소에서 갈 수 없는 중심 장소는 빼고 결과에 적는다(예전에는 일정 전체가 실패했다).
    @Test void requiredPlaceTooFarFromTheLastDayCenterStartsThatDayInstead() {
        makeLegBetween1And60TooLong();
        var base=input(1,LocalTime.of(18,0));
        var pool=new PlaceCandidateView(base.places().jobId(),base.places().destination(),1,false,
            List.of(place(1),place(60),place(2)),List.of(),base.places().restaurants());
        var input=new Input(base.recommendationId(),pool,base.conditions(),base.start(),base.end(),base.transport(),60,
            null,new Constraints(List.of(60L),null,false,null,List.of(),null,List.of(1L)),List.of());
        var result=generator.generate(input);
        assertThat(visitsByDay(result).getFirst()).containsExactly(60L,2L);
        assertThat(result.skipped()).extracting(PlaceRef::placeId).containsExactly(1L);
        generator.validate(input,result);
        // 필수 장소(60)가 어디서도 갈 수 없는 곳이면(60을 잇는 구간이 모두 2시간 초과) 예전처럼 일정을 만들지 않는다.
        doAnswer(invocation->{
            KakaoMapClient.Location a=invocation.getArgument(0), b=invocation.getArgument(1);
            boolean touches60=Math.abs(Math.max(a.longitude(),b.longitude())-128.860)<0.0001;
            return new KakaoMapClient.TravelTime(invocation.getArgument(2),touches60?7300:601,3000,Instant.now());
        }).when(maps).travelTime(any(),any(),any());
        assertThatThrownBy(()->generator.generate(input)).isInstanceOfSatisfying(RecommendationException.class,e->
            assertThat(e.getCode()).isEqualTo("TRAVEL_TIME_EXCEEDED"));
    }
    // 필수가 아닌 관광지(10)도 1일차에 있는 곳(1)에서만 너무 멀면 바로 빼지 않고 다른 날에 넣어 본다(2026-11-30).
    // 예전에는 한 번 상한을 넘으면 그대로 일정에서 빼서, 2일차에는 갈 수 있는 곳도 '넣지 않은 곳'이 됐다(부산 해동용궁사).
    @Test void placeTooFarFromTodayIsTriedOnAnotherDayBeforeBeingLeftOut() {
        // 장소 1과 10을 바로 잇는 구간만 자동차 2시간을 넘는다. 다른 구간은 10분이다.
        when(maps.travelTime(any(),any(),any())).thenAnswer(invocation->{
            KakaoMapClient.Location a=invocation.getArgument(0), b=invocation.getArgument(1);
            double west=Math.min(a.longitude(),b.longitude()), east=Math.max(a.longitude(),b.longitude());
            boolean between1And10=Math.abs(west-128.801)<0.0001 && Math.abs(east-128.810)<0.0001;
            return new KakaoMapClient.TravelTime(invocation.getArgument(2),between1And10?7300:601,3000,Instant.now());
        });
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,List.of(),"");
        // 중심 장소는 1(1일차)·40(2일차)이다. 10은 1 쪽에, 35는 40 쪽에 가깝다.
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),2,true,
            List.of(place(1),place(40),place(10),place(35)),List.of(place(16)),List.of(place(4),place(28)));
        var input=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,60,
            null,new Constraints(List.of(),null,false,null,List.of(),null,List.of(1L,40L)),List.of());
        var result=generator.generate(input);
        var days=visitsByDay(result);
        assertThat(days.get(0)).contains(1L).doesNotContain(10L);
        assertThat(days.get(1)).contains(40L,10L);
        assertThat(result.skipped()).isEmpty();
        generator.validate(input,result);
    }
    // 여행 범위가 넓으면 2km를 조금 넘는 두 중심 장소도 같은 동네로 보고 한 날에 넣는다(2026-11-30).
    // 부산 일정(관광지가 약 19km에 걸쳐 있음)에서 영도의 감지해변·국립해양박물관이 약 2.02km라 다른 날로 나뉘어 이틀 모두 영도에 갔다.
    @Test void centersThatAreCloseForAWideTripShareADay() {
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,List.of(),"");
        // 중심 장소 1·25는 약 2.1km 떨어져 있고, 필수 장소 200과 180·190·195는 그쪽에서 약 16~17.5km 떨어진 무리다(경도 0.001 = 약 88m).
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),2,true,
            List.of(place(200),place(1),place(25),place(190),place(195),place(180)),List.of(place(16)),List.of(place(4),place(28),place(185)));
        var input=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,60,
            null,new Constraints(List.of(200L),null,false,null,List.of(),null,List.of(1L,25L)),List.of());
        var result=generator.generate(input);
        var days=visitsByDay(result);
        // 두 중심 장소가 같은 날이고, 다른 날에는 먼 쪽 무리만 간다.
        assertThat(days.get(0)).contains(1L,25L);
        assertThat(days.get(1)).doesNotContain(1L,25L).contains(190L,195L,180L);
        generator.validate(input,result);
        // 같은 2.1km라도 여행 범위가 좁으면(관광지가 약 2.6km 안) 전처럼 날을 나눈다.
        var narrow=new PlaceCandidateView(UUID.randomUUID(),pool.destination(),2,true,
            List.of(place(1),place(25),place(2),place(3),place(29),place(30)),List.of(place(16)),List.of(place(4),place(28)));
        var narrowInput=new Input(narrow.jobId(),narrow,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,60,
            null,new Constraints(List.of(),null,false,null,List.of(),null,List.of(1L,25L)),List.of());
        var narrowDays=visitsByDay(generator.generate(narrowInput));
        assertThat(narrowDays.get(0)).contains(1L).doesNotContain(25L);
        assertThat(narrowDays.get(1)).contains(25L);
    }
    // 중심 장소 둘이 서로 가까우면(1·2는 약 90m) 날을 나누지 않고 1일차에 함께 넣는다. 다음 날 같은 곳으로 되돌아가지 않게 하기 위해서다.
    @Test void nearbyCenterPlacesShareTheFirstDay() {
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,List.of(),"");
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),2,true,
            List.of(place(2),place(29),place(3),place(31),place(1),place(30)),List.of(place(16)),List.of(place(4),place(28)));
        var input=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,60,
            null,new Constraints(List.of(),null,false,null,List.of(),null,List.of(1L,2L)),List.of());
        var result=generator.generate(input);
        var day1=result.days().get(0).items().stream().filter(i->i.type().equals("VISIT")).toList();
        assertThat(day1.getFirst().placeId()).isEqualTo(1L);
        assertThat(day1).extracting(Item::placeId).contains(1L,2L);
        assertThat(day1.stream().filter(i->i.placeId()==2L).findFirst().orElseThrow().note()).contains("고른 이유: 일정의 중심");
        generator.validate(input,result);
    }
    @Test void hotelWithoutLocationIsSkippedWhenAnotherCanBeUsed() {
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,List.of(),"");
        var noRoad=new PlaceCandidate(41L,"주소 없는 숙소","강원 강릉시 어딘가","호텔","소개","https://www.gn.go.kr/","https://map.kakao.com/",LocalDateTime.of(2026,9,1,0,0));
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),2,true,
            List.of(place(1),place(2)),List.of(noRoad,place(5)),List.of(place(3)));
        var input=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,90);
        var result=generator.generate(input);
        assertThat(result.lodging().chosenPlaceId()).isEqualTo(5L);
        assertThat(result.lodging().reason()).endsWith("확인된 숙소 후보가 1곳이에요.");
    }
    @Test void chosenStayTierComesFirstAndFallsBackWhenMissing() {
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,List.of(),"");
        // 가까운 호텔(5)과 먼 캠핑장(40). 절약형을 고르면 멀어도 캠핑장을 먼저 쓴다.
        var hotel=new PlaceCandidate(5L,"가까운 호텔","강원 강릉시 경포로 5","호텔","소개","https://www.gn.go.kr/","https://map.kakao.com/",LocalDateTime.of(2026,9,1,0,0));
        var camp=new PlaceCandidate(40L,"먼 캠핑장","강원 강릉시 경포로 40","여행 > 숙박 > 야영,캠핑장","소개","https://www.gn.go.kr/","https://map.kakao.com/",LocalDateTime.of(2026,9,1,0,0));
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),2,true,
            List.of(place(1),place(2)),List.of(hotel,camp),List.of(place(3)));
        var budget=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,90,null,
            new Constraints(List.of(),null,false,null,List.of(),"BUDGET"));
        var result=generator.generate(budget);
        assertThat(result.lodging().chosenPlaceId()).isEqualTo(40L);
        assertThat(result.lodging().options()).extracting(StayOption::placeId).containsExactly(40L,5L);
        assertThat(result.lodging().reason()).contains("절약형");
        generator.validate(budget,result);
        // 여유형 숙소가 없으면 전체 후보에서 가장 가까운 곳을 쓰고 그 사실을 알린다.
        var comfort=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,90,null,
            new Constraints(List.of(),null,false,null,List.of(),"COMFORT"));
        var fallback=generator.generate(comfort);
        assertThat(fallback.lodging().chosenPlaceId()).isEqualTo(5L);
        assertThat(fallback.lodging().reason()).contains("여유형").contains("후보에 없어");
    }
    @Test void unknownStayTierIsRejected() {
        var pool=List.of(place(1),place(2));
        assertThatThrownBy(()->TripConstraints.select(pool,1,LocalTime.of(9,0),LocalTime.of(18,0),90,
            new Constraints(List.of(),null,false,null,List.of(),"LUXURY"))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void rejectsNotEnoughPlacesWithoutExternalCalls() {
        assertThatThrownBy(()->generator.generate(input(3,LocalTime.of(18,0)))).isInstanceOfSatisfying(RecommendationException.class,e->assertThat(e.getCode()).isEqualTo("INSUFFICIENT_PLACES"));
        verifyNoInteractions(maps);
    }
    @Test void overflowLongRoutesAndMapFailuresDoNotProduceResult() {
        // 첫 관광지와 점심조차 하루 시간에 들어가지 않으면 일정을 만들지 않는다.
        assertThatThrownBy(()->generator.generate(withHours(LocalTime.of(9,0),LocalTime.of(13,0),180))).isInstanceOfSatisfying(RecommendationException.class,e->assertThat(e.getCode()).isEqualTo("TIME_OVERLAP"));
        when(maps.travelTime(any(),any(),any())).thenReturn(new KakaoMapClient.TravelTime(KakaoMapClient.Transport.CAR,7201,90000,Instant.now()));
        assertThatThrownBy(()->generator.generate(input(1,LocalTime.of(18,0)))).isInstanceOfSatisfying(RecommendationException.class,e->assertThat(e.getCode()).isEqualTo("TRAVEL_TIME_EXCEEDED"));
        doThrow(new RecommendationException("MAP_AUTH","설정 확인")).when(maps).locate(anyString());
        assertThatThrownBy(()->generator.generate(input(1,LocalTime.of(18,0)))).isInstanceOfSatisfying(RecommendationException.class,e->assertThat(e.getCode()).isEqualTo("MAP_AUTH"));
    }
    // 09:00~13:00이면 관광지 1곳과 점심만 들어간다. 남은 관광지는 실패 대신 빼고 결과에 적는다.
    @Test void dropsAttractionsThatDoNotFitAndRecordsThem() {
        var input=input(1,LocalTime.of(13,0)); var result=generator.generate(input);
        assertThat(result.days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).map(Item::placeId)).containsExactly(1L);
        assertThat(result.days().getFirst().items().stream().filter(i->i.type().equals("MEAL"))).hasSize(1);
        assertThat(result.skipped()).extracting(PlaceRef::placeId).containsExactly(2L);
        generator.validate(input,result);
        var report=ItineraryConditionReport.evaluate(input,result);
        assertThat(report.complete()).isTrue();
        assertThat(report.checks()).anySatisfy(c->assertThat(c.detail()).contains("장소2").contains("넣지 않았어요"));
        // 빠진 관광지를 skipped에 적지 않은 결과는 받지 않는다.
        var hidden=new Result(result.destination(),result.days(),result.transport(),result.createdAt());
        assertThatThrownBy(()->generator.validate(input,hidden)).isInstanceOf(RecommendationException.class);
    }
    // 섬처럼 한 곳만 2시간 넘게 걸리면 일정 전체를 실패시키지 않고 그곳만 뺀다. 필수 장소면 이름과 함께 알린다.
    @Test void unreachableAttractionIsLeftOutInsteadOfFailingTheSchedule() {
        // 장소 90은 멀리 있는 섬으로 본다(좌표 128.8+90×0.001). 그곳을 잇는 구간만 2시간을 넘는다.
        when(maps.travelTime(any(),any(),any())).thenAnswer(invocation->{
            KakaoMapClient.Location a=invocation.getArgument(0), b=invocation.getArgument(1);
            boolean island=Math.max(a.longitude(),b.longitude())>128.885;
            return new KakaoMapClient.TravelTime(invocation.getArgument(2),island?7300:601,3000,Instant.now());
        });
        var base=input(1,LocalTime.of(18,0));
        var pool=new PlaceCandidateView(base.places().jobId(),base.places().destination(),1,false,
            List.of(place(1),place(90),place(2)),List.of(),base.places().restaurants());
        var input=new Input(base.recommendationId(),pool,base.conditions(),base.start(),base.end(),base.transport(),60);
        var result=generator.generate(input);
        assertThat(result.days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).map(Item::placeId)).containsExactly(1L,2L);
        assertThat(result.skipped()).extracting(PlaceRef::placeId).containsExactly(90L);
        generator.validate(input,result);
        var required=new Input(base.recommendationId(),pool,base.conditions(),base.start(),base.end(),base.transport(),60,null,
            new Constraints(List.of(90L),null,false,null,List.of()));
        assertThatThrownBy(()->generator.generate(required)).isInstanceOfSatisfying(RecommendationException.class,e->{
            assertThat(e.getCode()).isEqualTo("TRAVEL_TIME_EXCEEDED"); assertThat(e.getMessage()).contains("장소90"); });
    }
    // 대중교통은 한 구간 1시간 30분까지만 넣는다. 100분 걸리는 곳은 대중교통이면 빼고, 자동차면 그대로 넣는다(여수 숙소 → 향일암 105분).
    @Test void longTransitLegIsLeftOutButTheSameLegByCarStays() {
        when(maps.travelTime(any(),any(),any())).thenAnswer(invocation->{
            KakaoMapClient.Location a=invocation.getArgument(0), b=invocation.getArgument(1);
            boolean far=Math.max(a.longitude(),b.longitude())>128.885;
            return new KakaoMapClient.TravelTime(invocation.getArgument(2),far?100*60:601,3000,Instant.now());
        });
        var base=input(1,LocalTime.of(18,0));
        var pool=new PlaceCandidateView(base.places().jobId(),base.places().destination(),1,false,
            List.of(place(1),place(90),place(2)),List.of(),base.places().restaurants());
        var transit=new Input(base.recommendationId(),pool,base.conditions(),base.start(),base.end(),KakaoMapClient.Transport.PUBLIC_TRANSIT,60);
        var byTransit=generator.generate(transit);
        assertThat(byTransit.skipped()).extracting(PlaceRef::placeId).containsExactly(90L);
        generator.validate(transit,byTransit);
        var car=new Input(base.recommendationId(),pool,base.conditions(),base.start(),base.end(),KakaoMapClient.Transport.CAR,60);
        assertThat(generator.generate(car).days().getFirst().items()).anyMatch(i->Long.valueOf(90L).equals(i.placeId()));
    }
    private PlaceCandidate restaurant(long id,String subtype) {
        return new PlaceCandidate(id,"식당"+id,"강원 강릉시 경포로 "+id,subtype,"소개","https://www.gn.go.kr/","https://map.kakao.com/",LocalDateTime.of(2026,9,1,0,0));
    }
    private Input dayTrip(List<PlaceCandidate> attractions,List<PlaceCandidate> restaurants,int visitMinutes,List<PlaceCandidate> reserve) {
        var base=input(1,LocalTime.of(18,0));
        var pool=new PlaceCandidateView(base.places().jobId(),base.places().destination(),1,false,attractions,List.of(),restaurants);
        return new Input(base.recommendationId(),pool,base.conditions(),base.start(),base.end(),base.transport(),visitMinutes,null,null,reserve);
    }
    // 감성적인 여행(하루 흐름, 2026-11-16): 그날 바다·전망 장소(1, 해변)를 하루 마지막으로 옮기고 이유를 적는다.
    // 분위기를 고르지 않은 같은 하루는 가까운 순서(1 → 2 → 3) 그대로다.
    @Test void emotionalTripEndsTheDayAtTheScenery() {
        var beach=new PlaceCandidate(1L,"해변1","강원 강릉시 경포로 1","여행 > 관광,명소 > 해수욕장,해변","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var plain=dayTrip(List.of(beach,place(2),place(5)),List.of(place(3)),60,List.of());
        assertThat(generator.generate(plain).days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).map(Item::placeId))
            .containsExactly(1L,2L,5L);
        var emotional=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,1),1,null,2,false,false,
            List.of(new TravelKeyword(1L,"MOOD","감성적인",null)),"");
        var input=new Input(plain.recommendationId(),plain.places(),emotional,plain.start(),plain.end(),plain.transport(),60,null,null,List.of());
        var result=generator.generate(input);
        var visits=result.days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).toList();
        assertThat(visits.stream().map(Item::placeId)).containsExactly(2L,5L,1L);
        assertThat(visits.getLast().note()).contains(MoodPlaces.ENDING_NOTE);
        generator.validate(input,result);
    }
    // 순서를 바꿔 다시 넣은 날(여기서는 감성적인 여행의 하루 마무리)에 먹은 저녁도 다음 날이 알아, 같은 식당을 다시 고르지 않는다.
    // 예전에는 다시 넣은 날의 식당 기록이 복사본에만 남아 1일차 저녁 식당이 2일차 점심에 또 나왔다(2026-11-13 속초·부산).
    @Test void mealsAfterReorderingAreRememberedTheNextDay() {
        var beach=new PlaceCandidate(1L,"해변1","강원 강릉시 경포로 1","여행 > 관광,명소 > 해수욕장,해변","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var emotional=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,
            List.of(new TravelKeyword(1L,"MOOD","감성적인",null)),"");
        var base=input(2,LocalTime.of(18,0));
        var pool=new PlaceCandidateView(base.places().jobId(),base.places().destination(),2,true,
            List.of(beach,place(2),place(5),place(6)),List.of(place(4)),List.of(restaurant(30,"음식점 > 한식"),restaurant(31,"음식점 > 한식"),restaurant(32,"음식점 > 한식")));
        var input=new Input(base.recommendationId(),pool,emotional,base.start(),base.end(),base.transport(),60,null,null,List.of());
        var result=generator.generate(input);
        var day1=result.days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).map(Item::placeId).toList();
        assertThat(day1.getLast()).isEqualTo(1L);
        var meals=result.days().stream().flatMap(d->d.items().stream()).filter(i->i.type().equals("MEAL")).map(Item::placeId).toList();
        assertThat(meals).hasSize(3).doesNotHaveDuplicates();
        generator.validate(input,result);
    }
    // 목적 음식(김밥, 2026-11-16): 날마다 한 끼는 김밥 음식점을 먼저 고르고 이유를 적는다. 같은 날 두 번은 고르지 않는다.
    // 목적 음식이 없으면 김밥 음식점을 골라도 '고른 음식' 이유를 적지 않는다.
    @Test void purposeFoodTakesOneMealADay() {
        var base=input(2,LocalTime.of(18,0));
        var restaurants=List.of(restaurant(3,"음식점 > 한식"),restaurant(30,"음식점 > 한식"),restaurant(31,"음식점 > 한식"),
            restaurant(40,"음식점 > 분식 > 김밥"),restaurant(41,"음식점 > 분식 > 김밥"));
        var pool=new PlaceCandidateView(base.places().jobId(),base.places().destination(),2,true,
            List.of(place(1),place(2),place(5),place(6)),List.of(place(4)),restaurants);
        var gimbap=new PurposeSearch("SKIPPED",List.of(),List.of(),"",Instant.now(),List.of("맛집")).withFood("김밥",false);
        var conditions=base.conditions().withPurpose("김밥 맛집 탐방").withPurposeSearch(gimbap);
        var input=new Input(base.recommendationId(),pool,conditions,base.start(),base.end(),base.transport(),60,null,null,List.of());
        var result=generator.generate(input);
        for(var day:result.days()) {
            var meals=day.items().stream().filter(i->i.type().equals("MEAL")).toList();
            assertThat(meals).filteredOn(i->i.placeId()==40L || i.placeId()==41L).hasSize(1)
                .allSatisfy(i->assertThat(i.note()).contains("고른 음식(김밥) 음식점"));
        }
        generator.validate(input,result);
        var plain=new Input(base.recommendationId(),pool,base.conditions(),base.start(),base.end(),base.transport(),60,null,null,List.of());
        assertThat(generator.generate(plain).days().stream().flatMap(d->d.items().stream()).filter(i->i.type().equals("MEAL")))
            .noneMatch(i->i.note().contains("고른 음식"));
    }
    // 가장 가까운 곳이 아이스크림 가게·술집이어도 끼니로는 일반 음식점을 고른다.
    @Test void mealsSkipSnackAndBarPlaces() {
        var input=dayTrip(List.of(place(1),place(2)),List.of(restaurant(3,"음식점 > 간식 > 아이스크림"),
            restaurant(4,"음식점 > 술집 > 호프,요리주점"),restaurant(30,"음식점 > 한식")),90,List.of());
        var result=generator.generate(input);
        assertThat(result.days().getFirst().items().stream().filter(i->i.type().equals("MEAL")).map(Item::placeId)).containsExactly(30L);
        generator.validate(input,result);
    }
    // 11시가 지나 다음 관광지를 마치면 13시 30분을 넘길 때는 점심을 먼저 먹는다(11:30에 첫 관광을 마치면 다음 관광은 14:21에 끝난다).
    @Test void lunchComesBeforeAVisitThatWouldEndTooLate() {
        var input=dayTrip(List.of(place(1),place(2),place(5)),List.of(place(3)),150,List.of());
        var items=generator.generate(input).days().getFirst().items();
        var meal=items.stream().filter(i->i.type().equals("MEAL")).findFirst().orElseThrow();
        assertThat(meal.start()).isEqualTo(LocalTime.NOON);
        assertThat(items.stream().filter(i->i.type().equals("VISIT")).filter(i->i.end().isBefore(meal.start()))).hasSize(1);
    }
    // 고른 관광지를 다 넣고도 시간이 남으면 예비 관광지로 채우되, 수정안의 교체 후보로 2곳은 남긴다(체류 30분이라 시간은 충분하다).
    @Test void spareTimeIsFilledFromReserveKeepingTwoForRevisions() {
        var input=dayTrip(List.of(place(1),place(2)),List.of(place(3)),30,List.of(place(5),place(6),place(7),place(8)));
        var result=generator.generate(input);
        var visits=result.days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).toList();
        assertThat(visits).extracting(Item::placeId).startsWith(1L,2L).hasSize(3);
        assertThat(visits.subList(2,3)).allSatisfy(i->assertThat(i.note()).contains("고른 이유: 시간이 남아 추가"));
        generator.validate(input,result);
        // 체류 90분이어도 하루 상한(3곳)까지 한 곳(14:03~15:33)만 더 들어간다.
        var longer=dayTrip(List.of(place(1),place(2)),List.of(place(3)),90,List.of(place(5),place(6),place(7),place(8)));
        var longVisits=generator.generate(longer).days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).toList();
        assertThat(longVisits).hasSize(3);
        assertThat(longVisits.getLast().end()).isEqualTo(LocalTime.of(15,33));
        // 하루 방문 수를 정했으면 채우지 않는다.
        var fixed=new Input(input.recommendationId(),input.places(),input.conditions(),input.start(),input.end(),input.transport(),90,null,
            new Constraints(List.of(),2,false,null,List.of()),input.reserve());
        assertThat(generator.generate(fixed).days().getFirst().items().stream().filter(i->i.type().equals("VISIT"))).hasSize(2);
    }
    private PlaceCandidate viewpoint(long id) {
        return new PlaceCandidate(id,"전망대"+id,"강원 강릉시 경포로 "+id,"여행 > 관광,명소 > 전망대","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
    }
    // 짧게 들르는 곳(전망대 40분)만으로 3곳을 채우면 체류시간 합이 120분이라 기본 체류시간 3곳분(270분)에 못 미친다.
    // 그래서 예비 관광지를 한 곳 더(4곳) 넣고 이유를 적는다. 5곳째는 넣지 않는다.
    @Test void shortVisitsLetTheDayTakeOneMorePlace() {
        var input=dayTrip(List.of(viewpoint(1),viewpoint(2),viewpoint(3)),List.of(place(30)),90,
            List.of(viewpoint(5),viewpoint(6),viewpoint(7),viewpoint(8),viewpoint(9)));
        var result=generator.generate(input);
        var visits=result.days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).toList();
        assertThat(visits).hasSize(TripConstraints.MAX_AUTO_DAILY+1);
        assertThat(visits).filteredOn(i->i.note().contains("시간이 남아"))
            .singleElement().satisfies(i->assertThat(i.note()).contains("고른 이유: 시간이 남아 한 곳 더"));
        generator.validate(input,result);
    }
    // 10km 안에 예비 관광지가 없어도 하루가 2시간 넘게 남으면, 20km 안이면서 40분 안에 갈 수 있는 곳까지 찾는다(장소150은 장소2에서 약 13km).
    // 가는 데 40분이 넘으면 넣지 않는다.
    @Test void spareTimeLooksFartherWhenNothingIsNearby() {
        var input=dayTrip(List.of(place(1),place(2)),List.of(place(3)),60,List.of(place(150),place(151),place(152)));
        var visits=generator.generate(input).days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).toList();
        assertThat(visits).extracting(Item::placeId).contains(150L);
        assertThat(visits.stream().filter(i->i.placeId()==150L).findFirst().orElseThrow().note())
            .contains("고른 이유: 시간이 남아 추가 · 장소2에서 직선 약 13.0km");
        // 멀리 떨어진 구간(경도 0.1도 넘게)은 50분이 걸리면 넣지 않는다.
        when(maps.travelTime(any(),any(),any())).thenAnswer(invocation->{
            KakaoMapClient.Location a=invocation.getArgument(0), b=invocation.getArgument(1);
            return new KakaoMapClient.TravelTime(invocation.getArgument(2),Math.abs(a.longitude()-b.longitude())>0.1?3000:601,3000,Instant.now());
        });
        var slow=generator.generate(input).days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).toList();
        assertThat(slow).extracting(Item::placeId).containsExactly(1L,2L);
    }
    // '다른 관광지로 다시 만들기'에서 직전 초안에 있던 예비 관광지(장소5)는 다른 예비 관광지가 있으면 쓰지 않고, 없을 때만 이유와 함께 넣는다.
    @Test void lastDraftPlacesFillSpareTimeOnlyWhenNothingElseFits() {
        var again=new Picking(List.of(),false,List.of(5L));
        var fresh=dayTrip(List.of(place(1),place(2)),List.of(place(3)),30,List.of(place(5),place(6),place(7),place(8))).withPicking(again);
        var visits=generator.generate(fresh).days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).map(Item::placeId).toList();
        assertThat(visits).containsExactlyInAnyOrder(1L,2L,6L);
        // 다른 예비 관광지가 모두 40km 넘게 떨어져 있으면 직전 초안의 장소5를 다시 넣는다.
        var onlyAgain=dayTrip(List.of(place(1),place(2)),List.of(place(3)),30,List.of(place(5),place(500),place(501))).withPicking(again);
        var result=generator.generate(onlyAgain);
        var reused=result.days().getFirst().items().stream().filter(i->i.type().equals("VISIT") && i.placeId()==5L).findFirst().orElseThrow();
        assertThat(reused.note()).contains(" · 직전 초안에도 있던 곳");
        generator.validate(onlyAgain,result);
    }
    // 저녁 관광은 AI가 밤 명소로 꼽은 곳(전망대9)을 식당에서 더 가까운 후보(전망대8)보다 먼저 넣고, AI의 판단이라고 밝힌다.
    @Test void eveningPrefersAiNightSpot() {
        var input=input(2,LocalTime.of(18,0)).withEvening(List.of(viewpoint(8),viewpoint(9)))
            .withPicking(new Picking(List.of(),true,List.of(),null,List.of(9L)));
        var result=generator.generate(input);
        var evening=result.days().getFirst().items().stream()
            .filter(i->i.type().equals("VISIT") && i.placeId()!=null && (i.placeId()==8L || i.placeId()==9L)).toList();
        assertThat(evening).singleElement().satisfies(i->{
            assertThat(i.placeId()).isEqualTo(9L);
            assertThat(i.note()).contains("고른 이유: AI가 꼽은 밤 명소 · 낮 대신 저녁 식사 뒤")
                .contains("밤에도 둘러볼 수 있는지");
        });
        generator.validate(input,result);
    }
    // 전망대처럼 입장 마감이 있을 수 있는 곳은 운영시간을 확인하지 못했고 AI가 밤 명소로 꼽지도 않았으면 저녁 관광에 넣지 않는다(2026-11-19).
    // 그런 날은 저녁 식사 뒤 숙소로 돌아와 마친다. 탁 트인 광장은 확인 없이도 넣는다.
    @Test void unconfirmedViewpointIsNotAnEveningSpot() {
        var input=input(2,LocalTime.of(18,0)).withEvening(List.of(viewpoint(8)));
        var result=generator.generate(input);
        var first=result.days().getFirst().items();
        assertThat(first).noneMatch(i->Long.valueOf(8L).equals(i.placeId()));
        assertThat(first.getLast().note()).startsWith("저녁 식사 뒤 숙소 복귀");
        generator.validate(input,result);
        var square=new PlaceCandidate(9L,"광장9","강원 강릉시 경포로 9","여행 > 관광,명소 > 광장","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var open=generator.generate(input.withEvening(List.of(viewpoint(8),square)));
        assertThat(open.days().getFirst().items()).anyMatch(i->i.type().equals("VISIT") && Long.valueOf(9L).equals(i.placeId()));
    }
    // 배를 타야 하는 관광지(장소 2)는 카카오가 짧은 시간을 줘도 일정에서 빼고 예비 관광지로 채운다(2026-11-19, 우도 26분).
    // 꼭 가겠다고 고른 곳이면 넣되, 오가는 이동 항목에 배 시간 확인 안내를 붙인다.
    @Test void ferryOnlyPlaceIsLeftOutUnlessItIsRequired() {
        when(maps.travelTime(any(),any(),any())).thenAnswer(invocation->{
            KakaoMapClient.Location a=invocation.getArgument(0), b=invocation.getArgument(1);
            boolean ferry=a.address().endsWith(" 2") || b.address().endsWith(" 2");
            return new KakaoMapClient.TravelTime(invocation.getArgument(2),601,3000,Instant.now(),null,false,ferry);
        });
        var base=input(1,LocalTime.of(18,0));
        var pool=new PlaceCandidateView(base.places().jobId(),base.places().destination(),1,false,
            List.of(place(1),place(2)),List.of(),base.places().restaurants());
        var input=new Input(base.recommendationId(),pool,base.conditions(),base.start(),base.end(),base.transport(),60,null,null,
            List.of(place(5),place(6)));
        var result=generator.generate(input);
        var items=result.days().getFirst().items();
        assertThat(items.stream().filter(i->i.type().equals("VISIT")).map(Item::placeId)).doesNotContain(2L);
        assertThat(result.skipped()).extracting(PlaceRef::placeId).containsExactly(2L);
        assertThat(items).noneMatch(i->i.note()!=null && i.note().contains("배를 타는 구간"));
        generator.validate(input,result);
        var required=new Input(base.recommendationId(),pool,base.conditions(),base.start(),base.end(),base.transport(),60,null,
            new Constraints(List.of(2L),null,false,null,List.of()),List.of(place(5),place(6)));
        var kept=generator.generate(required).days().getFirst().items();
        assertThat(kept.stream().filter(i->i.type().equals("VISIT")).map(Item::placeId)).contains(2L);
        // 장소2로 들어가거나 장소2에서 나오는 이동에만 안내가 붙는다.
        assertThat(kept.stream().filter(i->i.type().equals("TRANSIT") && i.name().contains("장소2")))
            .isNotEmpty().allSatisfy(i->assertThat(i.note()).contains("배를 타는 구간이에요"));
        assertThat(kept.stream().filter(i->i.type().equals("TRANSIT") && !i.name().contains("장소2")))
            .allSatisfy(i->assertThat(i.note()).doesNotContain("배를 타는 구간"));
    }
    // 장소 2를 오가는 구간은 100분씩 걸린다(한 구간 상한 2시간 안). 다른 곳을 들른 날에 넣으면 하루 이동이 3시간을 넘으므로
    // 그날에는 넣지 않고, 다음 날 첫 관광지로 간다(2026-11-19, 제주 하루 이동 253분). 그날 첫 관광지는 멀어도 넣는다.
    @Test void farPlaceIsNotAddedToADayThatWouldMoveOverThreeHours() {
        when(maps.travelTime(any(),any(),any())).thenAnswer(invocation->{
            KakaoMapClient.Location a=invocation.getArgument(0), b=invocation.getArgument(1);
            boolean far=a.address().endsWith(" 2") || b.address().endsWith(" 2");
            return new KakaoMapClient.TravelTime(invocation.getArgument(2),far?6000:601,3000,Instant.now());
        });
        var base=input(2,LocalTime.of(18,0));
        var pool=new PlaceCandidateView(base.places().jobId(),base.places().destination(),2,true,
            List.of(place(1),place(2),place(5),place(6)),List.of(place(4)),List.of(place(3),place(7)));
        var input=new Input(pool.jobId(),pool,base.conditions(),base.start(),base.end(),base.transport(),90);
        var result=generator.generate(input);
        var first=result.days().getFirst().items();
        assertThat(first.stream().filter(i->i.type().equals("VISIT")).map(Item::placeId)).contains(1L).doesNotContain(2L);
        assertThat(ItineraryGenerator.movedMinutes(first)).isLessThanOrEqualTo(ItineraryGenerator.DAILY_MOVE_LIMIT);
        var second=result.days().get(1).items().stream().filter(i->i.type().equals("VISIT")).map(Item::placeId).toList();
        assertThat(second.getFirst()).isEqualTo(2L);
        generator.validate(input,result);
    }
    // 장소1을 11:30에 마치고 장소2(90분)를 먼저 가면 13:20에 끝나지만, 장소2에서 식당까지 40분이 걸려 점심이 14:00에 시작한다.
    // 이럴 때는 점심을 먼저 먹고 장소2로 간다(2026-11-19, 부산 13:51·제주 13:45 점심).
    @Test void lunchMovesBeforeTheVisitWhenTheRestaurantLegMakesItLate() {
        when(maps.travelTime(any(),any(),any())).thenAnswer(invocation->{
            KakaoMapClient.Location a=invocation.getArgument(0), b=invocation.getArgument(1);
            boolean slow=(a.address().endsWith(" 2") && b.address().endsWith(" 3")) || (a.address().endsWith(" 3") && b.address().endsWith(" 2"));
            return new KakaoMapClient.TravelTime(invocation.getArgument(2),slow?1800:601,3000,Instant.now());
        });
        var base=input(1,LocalTime.of(18,0));
        var input=new Input(base.recommendationId(),base.places(),base.conditions(),LocalTime.of(10,0),base.end(),base.transport(),90);
        var result=generator.generate(input);
        var items=result.days().getFirst().items();
        var lunch=items.stream().filter(i->i.type().equals("MEAL")).findFirst().orElseThrow();
        var second=items.stream().filter(i->i.type().equals("VISIT") && i.placeId()==2L).findFirst().orElseThrow();
        assertThat(lunch.start()).isEqualTo(LocalTime.NOON);
        assertThat(items.indexOf(lunch)).isLessThan(items.indexOf(second));
        generator.validate(input,result);
    }
    // 낮에 해변을 다녀온 날은 식당에서 더 가까운 해변(8)보다 다른 분류의 저녁 후보(광장 9)를 먼저 넣는다(2026-11-19).
    @Test void eveningSpotAvoidsWhatTheDayAlreadyHad() {
        var base=input(2,LocalTime.of(18,0));
        java.util.function.BiFunction<Long,String,PlaceCandidate> spot=(id,kind)->new PlaceCandidate(id,kind+id,"강원 강릉시 경포로 "+id,
            "여행 > 관광,명소 > "+kind,"","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var pool=new PlaceCandidateView(base.places().jobId(),base.places().destination(),2,true,
            List.of(spot.apply(1L,"해수욕장,해변"),spot.apply(2L,"해수욕장,해변")),base.places().accommodations(),base.places().restaurants());
        var input=new Input(pool.jobId(),pool,base.conditions(),base.start(),base.end(),base.transport(),90)
            .withEvening(List.of(spot.apply(8L,"해수욕장,해변"),spot.apply(9L,"광장")));
        var result=generator.generate(input);
        var first=result.days().getFirst().items();
        int stayAt=ItineraryGenerator.stayIndex(first);
        assertThat(first.subList(stayAt+1,first.size()).stream().filter(i->i.type().equals("VISIT")).map(Item::placeId)).containsExactly(9L);
        generator.validate(input,result);
    }
    // 섬(장소 90)이 빠지면 그 자리를 예비 관광지로 채운다. 쓰지 않은 예비 관광지는 결과에 적지 않는다.
    @Test void reservePlaceFillsTheSlotOfAnUnreachableAttraction() {
        when(maps.travelTime(any(),any(),any())).thenAnswer(invocation->{
            KakaoMapClient.Location a=invocation.getArgument(0), b=invocation.getArgument(1);
            boolean island=Math.max(a.longitude(),b.longitude())>128.885;
            return new KakaoMapClient.TravelTime(invocation.getArgument(2),island?7300:601,3000,Instant.now());
        });
        var base=input(1,LocalTime.of(18,0));
        var pool=new PlaceCandidateView(base.places().jobId(),base.places().destination(),1,false,
            List.of(place(1),place(90),place(2)),List.of(),base.places().restaurants());
        var input=new Input(base.recommendationId(),pool,base.conditions(),base.start(),base.end(),base.transport(),60,null,null,
            List.of(place(5),place(6)));
        var result=generator.generate(input);
        assertThat(result.days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).map(Item::placeId)).containsExactly(1L,2L,5L);
        assertThat(result.skipped()).extracting(PlaceRef::placeId).containsExactly(90L);
        generator.validate(input,result);
        // 예비 관광지가 아닌 곳을 넣은 결과는 받지 않는다.
        var forged=new Input(base.recommendationId(),pool,base.conditions(),base.start(),base.end(),base.transport(),60);
        assertThatThrownBy(()->generator.validate(forged,result)).isInstanceOf(RecommendationException.class);
    }
    // 해수욕장 두 곳이 붙어 있어도 바로 이어서 가지 않고, 조금 먼 다른 종류(전망대)를 먼저 넣는다. 날이 바뀌어도 이어서 본다.
    @Test void sameKindIsNotVisitedBackToBackWhenAnotherKindIsNearby() {
        var beachA=new PlaceCandidate(1L,"해변A","강원 강릉시 경포로 1","여행 > 관광,명소 > 해수욕장,해변","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var beachB=new PlaceCandidate(3L,"해변B","강원 강릉시 경포로 3","여행 > 관광,명소 > 해수욕장,해변","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var view=new PlaceCandidate(4L,"전망대","강원 강릉시 경포로 4","여행 > 관광,명소 > 전망대","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var base=input(1,LocalTime.of(18,0));
        var pool=new PlaceCandidateView(base.places().jobId(),base.places().destination(),1,false,
            List.of(beachA,beachB,view),List.of(),List.of(place(30)));
        var input=new Input(base.recommendationId(),pool,base.conditions(),base.start(),base.end(),base.transport(),60);
        var result=generator.generate(input);
        // 해변B(해변A에서 2단위)가 전망대(3단위)보다 가깝지만, 같은 종류라 두 배(4단위)로 쳐서 전망대를 먼저 간다.
        assertThat(result.days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).map(Item::placeId)).containsExactly(1L,4L,3L);
        // 종류 섞기는 거의 모든 항목에 되풀이되는 배치 규칙이라 고른 이유에 적지 않는다(2026-10-31).
        assertThat(result.days().getFirst().items().stream().filter(i->i.placeId()!=null && i.placeId()==4L && i.type().equals("VISIT")).findFirst().orElseThrow().note())
            .doesNotContain("고른 이유");
        generator.validate(input,result);
    }
    // AI가 활동을 고른 일정은 분류 대신 활동으로 같은 종류를 본다(2026-11-03). 해변A와 전망대가 모두 '걷기·풍경'이면
    // 전망대가 다른 분류여도 이어서 가지 않고, 해변B를 '체험·놀이'로 본 경우 가까운 해변B를 먼저 간다.
    @Test void aiActivitiesDecideWhatCountsAsTheSameKind() {
        var beachA=new PlaceCandidate(1L,"해변A","강원 강릉시 경포로 1","여행 > 관광,명소 > 해수욕장,해변","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var beachB=new PlaceCandidate(3L,"해변B","강원 강릉시 경포로 3","여행 > 관광,명소 > 해수욕장,해변","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var view=new PlaceCandidate(4L,"전망대","강원 강릉시 경포로 4","여행 > 관광,명소 > 전망대","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var base=input(1,LocalTime.of(18,0));
        var pool=new PlaceCandidateView(base.places().jobId(),base.places().destination(),1,false,
            List.of(beachA,beachB,view),List.of(),List.of(place(30)));
        var input=new Input(base.recommendationId(),pool,base.conditions(),base.start(),base.end(),base.transport(),60)
            .withPicking(new Picking(List.of(),true,List.of(),null,List.of(),Map.of(1L,"걷기·풍경",4L,"걷기·풍경",3L,"체험·놀이")));
        var result=generator.generate(input);
        assertThat(result.days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).map(Item::placeId)).containsExactly(1L,3L,4L);
        // 그날 같은 활동을 2곳 넣었으면 그 활동은 다른 곳이 없을 때만 고른다.
        var two=Map.of("걷기·풍경",2L);
        assertThat(ItineraryGenerator.tooMany(input,two,Map.of(),view)).isTrue();
        assertThat(ItineraryGenerator.tooMany(input,two,Map.of(),beachB)).isFalse();
        // 활동을 고르지 않은 일정은 이 기준을 쓰지 않는다.
        assertThat(ItineraryGenerator.tooMany(new Input(base.recommendationId(),pool,base.conditions(),base.start(),base.end(),base.transport(),60),two,Map.of(),view)).isFalse();
        // 바다 취향을 고르면 걷기·풍경은 하루 3곳까지 넣는다(2026-11-05). 취향과 맞지 않는 활동은 그대로 2곳이다.
        var sea=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,1),1,null,2,false,false,
            List.of(new TravelKeyword(1L,"THEME","바다",null)),"");
        var seaInput=new Input(base.recommendationId(),pool,sea,base.start(),base.end(),base.transport(),60)
            .withPicking(new Picking(List.of(),true,List.of(),null,List.of(),Map.of(1L,"걷기·풍경",4L,"걷기·풍경",3L,"체험·놀이")));
        assertThat(ItineraryGenerator.tooMany(seaInput,two,Map.of(),view)).isFalse();
        assertThat(ItineraryGenerator.tooMany(seaInput,Map.of("걷기·풍경",3L),Map.of(),view)).isTrue();
        assertThat(ItineraryGenerator.tooMany(seaInput,Map.of("체험·놀이",2L),Map.of(),beachB)).isTrue();
        // 같은 분류는 고른 취향에 맞아도 하루 2곳까지다(2026-11-19). 해변을 2곳 넣었으면 세 번째 해변은 다른 곳이 없을 때만 고른다.
        // 이름에 해변이 있으면 분류가 광장이어도 해변으로 본다. 활동을 고르지 않은 일정에도 적용한다.
        var beaches=Map.of("해변",2L);
        assertThat(ItineraryGenerator.tooMany(seaInput,Map.of("걷기·풍경",2L),beaches,beachB)).isTrue();
        assertThat(ItineraryGenerator.tooMany(seaInput,Map.of("걷기·풍경",2L),beaches,view)).isFalse();
        assertThat(ItineraryGenerator.tooMany(new Input(base.recommendationId(),pool,base.conditions(),base.start(),base.end(),base.transport(),60),Map.of(),beaches,beachA)).isTrue();
        assertThat(ItineraryGenerator.scene(new PlaceCandidate(9L,"경포해변 중앙광장","강원 강릉시 경포로 9","여행 > 관광,명소 > 광장","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0)))).isEqualTo("해변");
    }
    // 다음 장소는 '이동 부담 − 가치'로 고른다(2026-11-05, 개선 계획 2단계). 해변 다음으로 가까운 유적(0점)보다
    // 조금 더 먼 박물관(80점 = 4km만큼)을 먼저 간다. 점수가 없는 작업은 예전처럼 가까운 유적부터 간다. 세 곳은 종류가 모두 다르다.
    @Test void nextPlaceWeighsValueAgainstDistance() {
        var beachA=new PlaceCandidate(1L,"해변","강원 강릉시 경포로 1","여행 > 관광,명소 > 해수욕장,해변","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var beachB=new PlaceCandidate(3L,"유적","강원 강릉시 경포로 3","여행 > 관광,명소 > 문화유적","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var view=new PlaceCandidate(4L,"박물관","강원 강릉시 경포로 4","문화시설 > 박물관","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var base=input(1,LocalTime.of(18,0));
        var pool=new PlaceCandidateView(base.places().jobId(),base.places().destination(),1,false,
            List.of(beachA,beachB,view),List.of(),List.of(place(30)));
        var plain=new Input(base.recommendationId(),pool,base.conditions(),base.start(),base.end(),base.transport(),60)
            .withPicking(new Picking(List.of(),true));
        assertThat(visits(generator.generate(plain))).containsExactly(1L,3L,4L);
        var valued=plain.withValues(Map.of(1L,50.0,3L,0.0,4L,80.0));
        assertThat(visits(generator.generate(valued))).containsExactly(1L,4L,3L);
        // 비용 = 직선거리(km) − 점수 × 0.05
        var locations=Map.of(1L,new KakaoMapClient.Location("강원 강릉시 경포로 1",128.80,37.7,Instant.now()),
            4L,new KakaoMapClient.Location("강원 강릉시 경포로 4",128.80,37.71,Instant.now()));
        assertThat(ItineraryGenerator.nextCost(valued,locations,beachA,view,"",true)).isCloseTo(1.11-4.0,within(0.01));
    }
    private static List<Long> visits(Result result) {
        return result.days().stream().flatMap(d->d.items().stream()).filter(i->i.type().equals("VISIT")).map(Item::placeId).toList();
    }
    // 필수 방문 장소는 시간이 부족해도 빼지 않고, 어느 장소 때문인지 알린다.
    @Test void requiredPlaceThatDoesNotFitFailsWithItsName() {
        var base=input(1,LocalTime.of(13,0));
        // 하루에 한 곳만 들어가면 필수 장소를 먼저 넣고, 필수가 아닌 곳을 뺀다.
        var one=new Input(base.recommendationId(),base.places(),base.conditions(),base.start(),base.end(),base.transport(),90,null,
            new Constraints(List.of(2L),null,false,null,List.of()));
        var result=generator.generate(one);
        assertThat(result.days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).map(Item::placeId)).containsExactly(2L);
        assertThat(result.skipped()).extracting(PlaceRef::placeId).containsExactly(1L);
        // 필수 장소끼리도 다 들어가지 않으면 빠진 필수 장소 이름과 함께 알린다.
        var both=new Input(base.recommendationId(),base.places(),base.conditions(),base.start(),base.end(),base.transport(),90,null,
            new Constraints(List.of(1L,2L),null,false,null,List.of()));
        assertThatThrownBy(()->generator.generate(both)).isInstanceOfSatisfying(RecommendationException.class,e->{
            assertThat(e.getCode()).isEqualTo("TIME_OVERLAP"); assertThat(e.getMessage()).containsAnyOf("장소1","장소2"); });
    }
    // 하루가 길고 체류시간이 짧으면 하루에 여러 곳을 넣고, 17시가 지나면 다른 음식점에서 저녁도 넣는다.
    @Test void longDayFitsMoreAttractionsAndAddsDinner() {
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,1),1,null,2,false,false,List.of(),"");
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),1,false,
            List.of(place(1),place(2),place(3),place(4),place(5),place(6)),List.of(),List.of(place(20),place(21)));
        var input=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(20,0),KakaoMapClient.Transport.CAR,60);
        var result=generator.generate(input);
        var items=result.days().getFirst().items();
        assertThat(items.stream().filter(i->i.type().equals("VISIT"))).hasSize(6);
        var meals=items.stream().filter(i->i.type().equals("MEAL")).toList();
        assertThat(meals).extracting(Item::placeId).containsExactly(20L,21L);
        assertThat(meals.get(1).start()).isAfterOrEqualTo(LocalTime.of(17,0));
        assertThat(meals.get(1).note()).startsWith("저녁 식사");
        assertThat(result.skipped()).isEmpty();
        generator.validate(input,result);
    }
    // 가장 가까운 음식점보다 2km 안쪽으로만 더 멀면, 이미 먹은 음식과 다른 분류를 먼저 고르고 그 점을 이유로 적는다.
    @Test void mealPrefersFoodNotEatenYetAndSaysWhy() {
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,1),1,null,2,false,false,List.of(),"");
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),1,false,
            List.of(place(1),place(2),place(3),place(4),place(5),place(6)),List.of(),
            List.of(restaurant(20,"음식점 > 한식"),restaurant(21,"음식점 > 한식"),restaurant(30,"음식점 > 중식")));
        var input=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(20,0),KakaoMapClient.Transport.CAR,60);
        var result=generator.generate(input);
        var meals=result.days().getFirst().items().stream().filter(i->i.type().equals("MEAL")).toList();
        // 저녁은 더 가까운 한식(21) 대신 약 0.8km 더 먼 중식(30)이다.
        assertThat(meals).extracting(Item::placeId).containsExactly(20L,30L);
        assertThat(meals.get(0).note()).startsWith("식사 · 한식").contains("위치: 장소").doesNotContain("고른 이유");
        assertThat(meals.get(1).note()).startsWith("저녁 식사 · 중식").contains("고른 이유: 앞 끼니(한식)와 다른 음식");
        generator.validate(input,result);
    }
    // 가장 가까운 음식점보다 2km 안쪽으로만 더 멀면 인기 음식점(관광공사 연관 관광지)을 먼저 고르고 그 점을 이유로 적는다.
    @Test void mealPrefersPopularRestaurantNearby() {
        var near=restaurant(3,"음식점 > 한식");
        var popular=new PlaceCandidate(15L,"식당15","강원 강릉시 경포로 15","음식점 > 한식","소개","https://www.gn.go.kr/","https://map.kakao.com/",
            LocalDateTime.of(2026,9,1,0,0),null,null,"SYSTEM",null,true);
        var meal=generator.generate(dayTrip(List.of(place(1),place(2)),List.of(near,popular),90,List.of())).days().getFirst().items().stream()
            .filter(i->i.type().equals("MEAL")).findFirst().orElseThrow();
        // 식당15는 식당3보다 약 1km 더 멀다.
        assertThat(meal.placeId()).isEqualTo(15L);
        assertThat(meal.note()).contains("고른 이유: 관광공사 인기 음식점");
    }
    // 지역 대표 음식이 상호에 들어간 곳을 먼저 고르고, 가까운 후보가 없어 먼 곳을 넣었으면 그렇다고 알린다.
    @Test void mealNotesRegionalFoodAndFarDistance() {
        var tofu=new PlaceCandidate(15L,"초당두부마을","강원 강릉시 경포로 15","음식점 > 한식","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var near=dayTrip(List.of(place(1),place(2)),List.of(restaurant(3,"음식점 > 한식"),tofu),90,List.of());
        var meal=generator.generate(near).days().getFirst().items().stream().filter(i->i.type().equals("MEAL")).findFirst().orElseThrow();
        assertThat(meal.placeId()).isEqualTo(15L);
        assertThat(meal.note()).contains("고른 이유: 지역 대표 음식(초당두부)");
        // 음식점 300은 관광지에서 약 26km 떨어져 있다.
        var far=dayTrip(List.of(place(1),place(2)),List.of(restaurant(300,"음식점 > 한식")),90,List.of());
        var farMeal=generator.generate(far).days().getFirst().items().stream().filter(i->i.type().equals("MEAL")).findFirst().orElseThrow();
        assertThat(farMeal.note()).contains("떨어져 있어요. 더 가까운 곳에 확인된 음식점 후보가 없었어요.");
    }
    // 취향에 맞는 관광지는 배치 규칙을 되풀이하지 않아 고른 이유가 없고, 취향에 맞지 않는 곳만 후보가 모자라 채운 곳이라는 꼬리표를 붙인다.
    @Test void visitNoteFlagsOnlyPlacesOutsideTheChosenTheme() {
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,1),1,null,2,false,false,
            List.of(new TravelKeyword(1L,"THEME","바다",null)),"");
        var beach=new PlaceCandidate(1L,"해변A","강원 강릉시 경포로 1","여행 > 관광,명소 > 해수욕장,해변","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var shop=new PlaceCandidate(2L,"시장","강원 강릉시 경포로 2","쇼핑 > 전통시장","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),1,false,
            List.of(beach,shop),List.of(),List.of(place(3)));
        var input=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(18,0),KakaoMapClient.Transport.CAR,90);
        var visits=generator.generate(input).days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).toList();
        assertThat(visits.get(0).note()).isEqualTo("관광·관람 · 해수욕장·해변");
        assertThat(visits.get(1).note()).isEqualTo("관광·관람 · 전통시장\n고른 이유: 취향 후보가 모자라 채운 곳");
    }
    // 여행 목적 관련 시설로 찾은 관광지는 '여행 목적(…) 관련', 필수 방문으로 고른 곳은 '필수 방문' 꼬리표를 단다.
    @Test void visitNoteTagsPurposePlaceAndRequiredVisit() {
        var purpose=new PurposeSearch("FOUND",List.of("케이블카"),List.of(new PurposeSearch.PurposePlace(2L,99L,"강릉","장소2","강원 강릉시 경포로 2",
            "관광지","https://www.gn.go.kr/")),null,Instant.now());
        var base=dayTrip(List.of(place(1),place(2)),List.of(place(3)),90,List.of());
        var conditions=base.conditions().withPurpose("케이블카 타기").withPurposeSearch(purpose);
        var input=new Input(base.recommendationId(),base.places(),conditions,base.start(),base.end(),base.transport(),90,null,
            new Constraints(List.of(1L),null,false,null,List.of()),List.of());
        var visits=generator.generate(input).days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).toList();
        assertThat(visits).filteredOn(i->i.placeId()==2L).singleElement().satisfies(i->assertThat(i.note()).contains("고른 이유: 여행 목적(케이블카 타기) 관련"));
        assertThat(visits).filteredOn(i->i.placeId()==1L).singleElement().satisfies(i->assertThat(i.note()).contains("고른 이유: 필수 방문"));
        // 목적 시설은 서비스가 필수 장소로 미리 골라 둔 곳일 수 있어, 필수 장소여도 '필수 방문' 대신 목적 꼬리표만 단다(2026-11-29).
        var preselected=new Input(base.recommendationId(),base.places(),conditions,base.start(),base.end(),base.transport(),90,null,
            new Constraints(List.of(2L),null,false,null,List.of()),List.of());
        assertThat(generator.generate(preselected).days().getFirst().items()).filteredOn(i->i.type().equals("VISIT") && i.placeId()==2L).singleElement()
            .satisfies(i->assertThat(i.note()).contains("고른 이유: 여행 목적(케이블카 타기) 관련").doesNotContain("필수 방문"));
    }
    // 체류시간은 기본 체류시간(90분)을 장소 종류에 맞춰 바꾼다: 전망대 40분, 아쿠아리움 150분, 분류가 넓은 곳은 90분 그대로.
    @Test void visitMinutesFollowPlaceKind() {
        var view=new PlaceCandidate(1L,"전망대1","강원 강릉시 경포로 1","여행 > 관광,명소 > 전망대","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var aquarium=new PlaceCandidate(2L,"아쿠아리움2","강원 강릉시 경포로 2","문화,예술 > 문화시설 > 아쿠아리움","","https://www.gn.go.kr/","",LocalDateTime.of(2026,9,1,0,0));
        var input=dayTrip(List.of(view,aquarium,place(5)),List.of(place(3)),90,List.of());
        var result=generator.generate(input);
        Map<Long,Long> minutes=new HashMap<>();
        result.days().getFirst().items().stream().filter(i->i.type().equals("VISIT"))
            .forEach(i->minutes.put(i.placeId(),Duration.between(i.start(),i.end()).toMinutes()));
        assertThat(minutes).containsEntry(1L,40L).containsEntry(2L,150L).containsEntry(5L,90L);
        generator.validate(input,result);
        // 다른 기본 체류시간(60분: 전망대 30분·아쿠아리움 100분)으로 계산해야 하는 입력에는 이 결과를 받지 않는다.
        var other=dayTrip(List.of(view,aquarium,place(5)),List.of(place(3)),60,List.of());
        assertThatThrownBy(()->generator.validate(other,result)).isInstanceOf(RecommendationException.class);
    }
    // 가까운 곳부터 이어 고르면 100 → 110 → 130 → 85로 동쪽 끝에 갔다가 서쪽 끝으로 되돌아온다(약 6.6km).
    // 같은 네 곳을 130 → 110 → 100 → 85로 한 방향으로 돌면 약 4km라 그 순서로 다시 배치한다.
    @Test void dayIsRearrangedWhenAShorterOrderExists() {
        var input=dayTrip(List.of(place(100),place(110),place(85),place(130)),List.of(place(105)),60,List.of());
        var result=generator.generate(input);
        assertThat(result.days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).map(Item::placeId)).containsExactly(130L,110L,100L,85L);
        generator.validate(input,result);
    }
    // 점심을 먹고 다음 관광지(장소140, 동쪽)로 갈 때는 가장 가까운 서쪽 식당(식당92)보다, 조금 멀어도 가는 길의 식당(식당112)을 고르고 이유를 적는다.
    @Test void lunchPrefersRestaurantOnTheWayToNextPlace() {
        var input=dayTrip(List.of(place(100),place(140)),List.of(restaurant(92,"음식점 > 한식"),restaurant(112,"음식점 > 한식")),150,List.of());
        var items=generator.generate(input).days().getFirst().items();
        var meal=items.stream().filter(i->i.type().equals("MEAL")).findFirst().orElseThrow();
        assertThat(meal.placeId()).isEqualTo(112L);
        assertThat(meal.note()).contains("고른 이유: 장소140 가는 길");
        assertThat(items.stream().filter(i->i.type().equals("VISIT")).map(Item::placeId)).containsExactly(100L,140L);
    }
    @Test void rejectsMissingTransferAndDuplicatedVisitDuringFinalValidation() {
        var input=input(1,LocalTime.of(18,0)); var good=generator.generate(input); var day=good.days().getFirst();
        var items=new ArrayList<>(day.items()); items.removeIf(i->i.type().equals("TRANSIT"));
        var bad=new Result(good.destination(),List.of(new Day(1,day.date(),items)),good.transport(),good.createdAt());
        assertThatThrownBy(()->generator.validate(input,bad)).isInstanceOf(RecommendationException.class);
        items=new ArrayList<>(day.items()); Item second=items.get(2);
        items.set(2,new Item(second.type(),1L,second.name(),second.start(),second.end(),second.note(),second.mapUrl(),second.sourceUrl(),second.travelSeconds(),second.checkedAt()));
        var duplicate=new Result(good.destination(),List.of(new Day(1,day.date(),items)),good.transport(),good.createdAt());
        assertThatThrownBy(()->generator.validate(input,duplicate)).isInstanceOf(RecommendationException.class);
    }
    // 잘못된 입력은 generate()가 지도 API를 부르기 전에 실패 사유별로 거른다.
    @Test void generateRejectsPeriodHoursAccommodationAndDateMismatchBeforeCallingMaps() {
        generator.checkInput(input(1,LocalTime.of(18,0)));
        assertRejected(withConditions(conditions(null,LocalDate.of(2026,10,1),false)),"PERIOD_REQUIRED");
        assertRejected(withConditions(conditions(8,LocalDate.of(2026,10,8),true)),"PERIOD_REQUIRED");
        assertRejected(withHours(LocalTime.of(7,0),LocalTime.of(18,0),90),"INVALID_HOURS");
        assertRejected(withHours(LocalTime.of(9,0),LocalTime.of(22,0),90),"INVALID_HOURS");
        assertRejected(withHours(LocalTime.of(9,0),LocalTime.of(12,0),90),"INVALID_HOURS");
        assertRejected(withHours(LocalTime.of(9,0),LocalTime.of(18,0),20),"INVALID_HOURS");
        assertRejected(withHours(LocalTime.of(9,0),LocalTime.of(18,0),200),"INVALID_HOURS");
        // 숙박 필요 여부를 확정하지 않은 2일 이상 일정은 생성하지 않는다.
        assertRejected(withConditions(conditions(2,LocalDate.of(2026,10,2),null)),"ACCOMMODATION_REQUIRED");
        assertRejected(withConditions(conditions(1,LocalDate.of(2026,10,5),false)),"INVALID_PERIOD");
        verifyNoInteractions(maps);
    }
    private ConfirmedTravelConditions conditions(Integer days,LocalDate end,Boolean accommodationNeeded) {
        return new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),end,days,null,2,accommodationNeeded,false,List.of(),"");
    }
    private Input withConditions(ConfirmedTravelConditions conditions) {
        var base=input(1,LocalTime.of(18,0));
        return new Input(base.recommendationId(),base.places(),conditions,base.start(),base.end(),base.transport(),base.visitMinutes());
    }
    private Input withHours(LocalTime start,LocalTime end,int visitMinutes) {
        var base=input(1,LocalTime.of(18,0));
        return new Input(base.recommendationId(),base.places(),base.conditions(),start,end,base.transport(),visitMinutes);
    }
    private void assertRejected(Input input,String code) {
        assertThatThrownBy(()->generator.generate(input)).isInstanceOfSatisfying(RecommendationException.class,e->assertThat(e.getCode()).isEqualTo(code));
    }
    @Test void nearbyOrderGroupsLocationsInsteadOfFollowingInputOrder() {
        var base=input(2,LocalTime.of(20,0));
        var pool=new PlaceCandidateView(base.places().jobId(),base.places().destination(),2,true,List.of(place(1),place(6),place(2),place(5)),base.places().accommodations(),base.places().restaurants());
        var input=new Input(base.recommendationId(),pool,base.conditions(),base.start(),base.end(),base.transport(),60);
        var result=generator.generate(input);
        assertThat(result.days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).map(Item::placeId)).containsExactly(1L,2L);
    }
    // 저장 직전 검증은 AI 보조 안내의 일차 수·번호와 문구 형식도 확인한다.
    @Test void finalValidationRejectsAssistThatDoesNotMatchTheServerPlan() {
        var input=input(1,LocalTime.of(18,0)); var result=generator.generate(input);
        var good=new Assist("하루 안내",List.of(new DayAdvice(1,"편한 신발을 준비해 주세요.")),Instant.now());
        generator.validate(input,result.withAssist(good));
        for(var bad:List.of(new Assist("안내",List.of(),Instant.now()),
                new Assist("안내",List.of(new DayAdvice(2,"다른 날 안내")),Instant.now()),
                new Assist("안내",List.of(new DayAdvice(1,"<b>안내</b>")),Instant.now()),
                new Assist(" ",List.of(new DayAdvice(1,"안내")),Instant.now()),
                new Assist("안내",List.of(new DayAdvice(1,"안내")),null)))
            assertThatThrownBy(()->generator.validate(input,result.withAssist(bad))).isInstanceOf(RecommendationException.class);
    }
    // 정기휴무일이 겹치는 관광지는 다른 날로 미루고, 피할 수 없는 충돌은 장소 이름과 함께 알린다.
    @Test void movesPlacesClosedOnADayInsteadOfFailingTheWholeSchedule() {
        var base=input(2,LocalTime.of(20,0)); var pool=base.places();
        var closed=withInfo(pool.attractions().getFirst(),new PlaceOperatingInfo("123","12","09:00~18:00","매주 목요일","","",Instant.now()));
        var input=new Input(base.recommendationId(),new PlaceCandidateView(pool.jobId(),pool.destination(),pool.durationDays(),
            pool.accommodationNeeded(),List.of(closed,pool.attractions().get(1)),pool.accommodations(),pool.restaurants()),
            base.conditions(),base.start(),base.end(),base.transport(),base.visitMinutes());
        // 첫날은 2026-10-01 목요일이므로 휴무인 장소1은 둘째 날로 미뤄야 한다.
        var result=generator.generate(input);
        assertThat(result.days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).map(Item::placeId)).containsExactly(2L);
        assertThat(result.days().get(1).items().stream().filter(i->i.type().equals("VISIT")).map(Item::placeId)).containsExactly(1L);
        generator.validate(input,result);
        // 미룰 날이 없으면 어느 장소 때문에 일정을 만들지 못했는지 이름으로 알린다.
        var blocked=new Input(base.recommendationId(),new PlaceCandidateView(pool.jobId(),pool.destination(),1,false,
            List.of(closed),List.of(),pool.restaurants()),conditions(1,LocalDate.of(2026,10,1),false),
            base.start(),base.end(),base.transport(),base.visitMinutes());
        assertThatThrownBy(()->generator.generate(blocked)).isInstanceOfSatisfying(RecommendationException.class,
            e->{ assertThat(e.getCode()).isEqualTo("OPERATING_CONFLICT"); assertThat(e.getMessage()).contains("장소1"); });
    }
    // 관광공사 원문처럼 '매주 ○요일' 뒤에 공휴일 예외가 붙어 있어도 그 요일은 피한다(2026-11-30, 부산박물관 실제 문구).
    @Test void avoidsWeeklyClosedDayEvenWhenTheNoticeHasHolidayExceptions() {
        var base=input(2,LocalTime.of(20,0)); var pool=base.places();
        var museum=withInfo(pool.attractions().getFirst(),new PlaceOperatingInfo("123","14","09:00~18:00 (입장 마감 17:00)",
            "매주 목요일 (단, 목요일이 공휴일인 경우 다음날 휴관) / 1월 1일","","",Instant.now()));
        var input=new Input(base.recommendationId(),new PlaceCandidateView(pool.jobId(),pool.destination(),pool.durationDays(),
            pool.accommodationNeeded(),List.of(museum,pool.attractions().get(1)),pool.accommodations(),pool.restaurants()),
            base.conditions(),base.start(),base.end(),base.transport(),base.visitMinutes());
        // 첫날은 2026-10-01 목요일이라 둘째 날(금요일)로 미룬다. 넣은 항목에는 요일만 확인했다는 것과 원문을 함께 적는다.
        var result=generator.generate(input);
        assertThat(result.days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).map(Item::placeId)).containsExactly(2L);
        var visit=result.days().get(1).items().stream().filter(i->i.type().equals("VISIT")).findFirst().orElseThrow();
        assertThat(visit.placeId()).isEqualTo(1L);
        assertThat(visit.note()).contains("정기휴무 요일 아님","공휴일 등 그 밖의 휴무","휴무: 매주 목요일 (단,");
    }
    // 꼭 가야 하는 곳이 여행하는 날 내내 정기휴무면 시간이 모자란다고 하지 않고 휴무일이라고 알린다.
    @Test void requiredPlaceClosedOnEveryTripDayIsReportedAsClosedNotAsLackOfTime() {
        var base=input(1,LocalTime.of(18,0)); var pool=base.places();
        var closed=withInfo(pool.attractions().getFirst(),new PlaceOperatingInfo("123","14","09:00~18:00","매주 목요일","","",Instant.now()));
        var input=new Input(base.recommendationId(),new PlaceCandidateView(pool.jobId(),pool.destination(),pool.durationDays(),
            pool.accommodationNeeded(),List.of(closed,pool.attractions().get(1)),pool.accommodations(),pool.restaurants()),
            base.conditions(),base.start(),base.end(),base.transport(),base.visitMinutes(),null,
            new Constraints(List.of(1L),null,false,null,List.of()),List.of());
        assertThatThrownBy(()->generator.generate(input)).isInstanceOfSatisfying(RecommendationException.class, e->{
            assertThat(e.getCode()).isEqualTo("OPERATING_CONFLICT");
            assertThat(e.getMessage()).contains("장소1","정기휴무일","여행 날짜를 바꾸거나");
        });
    }
    private PlaceCandidate withInfo(PlaceCandidate place,PlaceOperatingInfo info) {
        return new PlaceCandidate(place.placeId(),place.name(),place.address(),place.subtype(),place.description(),
            place.sourceUrl(),place.mapSearchUrl(),place.verifiedAt(),null,null,"SYSTEM",info);
    }
    @Test void checksOperatingRulesDuringGenerationAndFinalValidation() {
        var base=input(1,LocalTime.of(18,0)); var plain=generator.generate(base);
        var original=base.places().attractions().getFirst();
        var info=new PlaceOperatingInfo("123","12","10:00~18:00","연중무휴","","",Instant.now());
        var changed=new PlaceCandidate(original.placeId(),original.name(),original.address(),original.subtype(),original.description(),
            original.sourceUrl(),original.mapSearchUrl(),original.verifiedAt(),null,null,"SYSTEM",info);
        var pool=base.places();
        var withInfo=new PlaceCandidateView(pool.jobId(),pool.destination(),pool.durationDays(),pool.accommodationNeeded(),List.of(changed,pool.attractions().get(1)),pool.accommodations(),pool.restaurants());
        var input=new Input(base.recommendationId(),withInfo,base.conditions(),base.start(),base.end(),base.transport(),base.visitMinutes());
        // 09:00에 시작하는 날 10:00에 여는 곳은 첫 관광지로 넣지 못한다. 일정 전체를 실패시키지 않고 다른 곳을 먼저 넣은 뒤에 넣는다(2026-11-30).
        var visits=generator.generate(input).days().getFirst().items().stream().filter(i->i.type().equals("VISIT")).toList();
        assertThat(visits).extracting(Item::placeId).containsExactly(2L,1L);
        assertThat(visits.get(1).start()).isAfterOrEqualTo(LocalTime.of(10,0));
        // 갈 수 있는 곳이 모두 문 열기 전이면 어느 장소 때문인지 알린다.
        var onlyLate=new Input(base.recommendationId(),new PlaceCandidateView(pool.jobId(),pool.destination(),pool.durationDays(),pool.accommodationNeeded(),
            List.of(changed),pool.accommodations(),pool.restaurants()),base.conditions(),base.start(),base.end(),base.transport(),base.visitMinutes());
        assertThatThrownBy(()->generator.generate(onlyLate)).isInstanceOfSatisfying(RecommendationException.class,
            e->{ assertThat(e.getCode()).isEqualTo("OPERATING_CONFLICT"); assertThat(e.getMessage()).contains("장소1","10:00~18:00"); });
        assertThatThrownBy(()->generator.validate(input,plain)).isInstanceOfSatisfying(RecommendationException.class,e->assertThat(e.getCode()).isEqualTo("OPERATING_CONFLICT"));
        // 이전 작업 JSON에는 새 필드가 없어도 미확인 후보로 복원된다.
        var mapper=new tools.jackson.databind.json.JsonMapper();
        var tree=mapper.valueToTree(original);
        ((tools.jackson.databind.node.ObjectNode)tree).remove("operatingInfo");
        assertThat(mapper.treeToValue(tree,PlaceCandidate.class).operatingInfo()).isNull();
    }
    @Test void mapTimeoutFallsBackToMarkedStraightLineEstimate() {
        // 카카오 길찾기가 시간 초과면 초안을 실패시키지 않고 직선거리로 어림한 추정 이동시간을 넣는다.
        when(maps.travelTime(any(),any(),any())).thenThrow(new RecommendationException("MAP_TIMEOUT","카카오 응답이 늦어요."));
        var input=input(1,LocalTime.of(18,0)); var result=generator.generate(input);
        var moves=result.days().getFirst().items().stream().filter(i->i.type().equals("TRANSIT")).toList();
        assertThat(moves).isNotEmpty().allSatisfy(m->{
            // 조회 시각이 없고, 메모에 추정이라는 것과 확인이 필요하다는 것을 적는다.
            assertThat(m.checkedAt()).isNull();
            assertThat(m.note()).startsWith(ItineraryGenerator.ESTIMATE_NOTE_PREFIX).contains("추정, 이동시간 확인 필요");
            assertThat(ItineraryGenerator.estimated(m)).isTrue();
        });
        generator.validate(input,result);
        // 첫 실패 뒤에는 남은 구간마다 8초씩 기다리지 않도록 카카오를 다시 부르지 않는다.
        verify(maps,times(1)).travelTime(any(),any(),any());
        // 조건 확인에서는 이동시간을 '확인 필요'로 보여 주고, 추정 구간 수를 따로 센다.
        var report=ItineraryConditionReport.evaluate(input,result);
        assertThat(report.checks()).anySatisfy(c->{ assertThat(c.name()).isEqualTo("이동시간"); assertThat(c.status()).isEqualTo(ItineraryConditionReport.Status.NEEDS_CHECK); });
        assertThat(report.complete()).isTrue();
        assertThat(ItineraryConditionReport.estimatedMoves(result)).isEqualTo(moves.size());
    }
    @Test void missingMapSettingStillFailsInsteadOfGuessing() {
        // 설정 문제(키 없음)는 잠깐의 장애가 아니므로 추정으로 넘기지 않고 실패로 알린다.
        when(maps.travelTime(any(),any(),any())).thenThrow(new RecommendationException("MAP_NOT_CONFIGURED","지도 API 연결 설정이 필요해요."));
        assertThatThrownBy(()->generator.generate(input(1,LocalTime.of(18,0))))
            .isInstanceOfSatisfying(RecommendationException.class,e->assertThat(e.getCode()).isEqualTo("MAP_NOT_CONFIGURED"));
    }

    /** 날짜별 낮 관광지를 순서대로 모은다. */
    private static List<List<Long>> visitsByDay(Result result) {
        return result.days().stream().map(d->d.items().stream().filter(i->i.type().equals("VISIT")).map(Item::placeId).toList()).toList();
    }
    /**
     * 관광지 1·2(1일차), 30·31(2일차)인 1박 2일 일정에 32를 더한 수정안. 1·2와 30·31·32는 약 2.5km 떨어진 두 무리이고,
     * 중심 장소는 1(1일차)·30(2일차)이다. keptDays는 32를 끼워 넣은 날짜별 순서다.
     */
    private Input addRevision(LocalTime end,List<KeptDay> keptDays) {
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,List.of(),"");
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),2,true,
            List.of(place(1),place(2),place(30),place(31),place(32)),List.of(place(4)),List.of(place(3)));
        var kept=List.of(new PlaceRef(1L,"장소1"),new PlaceRef(2L,"장소2"),new PlaceRef(30L,"장소30"),new PlaceRef(31L,"장소31"));
        var revision=new Revision(UUID.randomUUID(),kept,List.of(),List.of(new PlaceRef(32L,"장소32")),"AI_REQUEST",Instant.now(),
            "장소32도 넣어 줘","장소32를 더했어요.",List.of(),List.of(),keptDays);
        return new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),end,KakaoMapClient.Transport.CAR,90,revision,
            new Constraints(List.of(),null,false,null,List.of(),null,List.of(1L,30L)));
    }
    // 관광지를 더한 수정안은 말한 날의 정한 자리에 넣고, 다른 관광지의 날짜·순서는 그대로 둔다(2026-11-29).
    @Test void addedPlaceGoesToItsDayAndOtherVisitsStay() {
        var result=generator.generate(addRevision(LocalTime.of(18,0),
            List.of(new KeptDay(List.of(1L,2L),List.of(),null),new KeptDay(List.of(30L,32L,31L),List.of(),null))));
        assertThat(visitsByDay(result)).containsExactly(List.of(1L,2L),List.of(30L,32L,31L));
        assertThat(result.skipped()).isEmpty();
    }
    // 더한 날에 시간이 모자라면 그날 가기로 한 곳들만 다시 고른다. 더한 곳이 다른 날 쪽에 더 가까워도(32는 2일차 무리 옆)
    // 말한 날(1일차)에 먼저 넣고, 그날의 기존 관광지 한 곳을 뺀다. 다른 날의 관광지는 당겨 오지 않는다.
    @Test void fullDayDropsOnlyItsOwnPlaceWhenAPlaceIsAdded() {
        var result=generator.generate(addRevision(LocalTime.of(15,0),
            List.of(new KeptDay(List.of(1L,2L,32L),List.of(),null),new KeptDay(List.of(30L,31L),List.of(),null))));
        var days=visitsByDay(result);
        assertThat(days.get(0)).containsExactlyInAnyOrder(1L,32L);
        assertThat(days.get(1)).containsExactly(30L,31L);
        assertThat(result.skipped()).extracting(PlaceRef::placeId).containsExactly(2L);
    }
    // 더한 곳(50)까지 오가는 길이 길어 네 곳이 다 들어가지 않을 때, 그날의 기존 관광지는 한 곳만 뺀다(2026-11-30).
    // 예전에는 그날을 처음부터 다시 골라 중심 장소(30) 다음에 더한 곳부터 넣었고, 먼 곳을 다녀오느라 시간이 모자라
    // 기존 관광지 두 곳이 빠졌다(부산 2일차에 태종대유원지를 더하자 부산박물관·송도해상케이블카가 함께 빠짐).
    @Test void addedPlaceThatIsFarLeavesOutOnlyOneExistingPlace() {
        // 장소 50을 잇는 구간만 60분이 걸린다(다른 구간은 10분).
        when(maps.travelTime(any(),any(),any())).thenAnswer(invocation->{
            KakaoMapClient.Location a=invocation.getArgument(0), b=invocation.getArgument(1);
            boolean touches50=Math.abs(a.longitude()-128.850)<0.0001 || Math.abs(b.longitude()-128.850)<0.0001;
            return new KakaoMapClient.TravelTime(invocation.getArgument(2),touches50?3600:601,3000,Instant.now());
        });
        var conditions=new ConfirmedTravelConditions("KEYWORD","","강릉",LocalDate.of(2026,10,1),LocalDate.of(2026,10,2),2,null,2,true,false,List.of(),"");
        // 1일차 1·2, 2일차 30·31·33(중심 장소 30)인 일정의 2일차에 50을 더했다. 50은 직선거리로 덜 돌아가는 자리(31과 33 사이)에 끼워져 있다.
        var pool=new PlaceCandidateView(UUID.randomUUID(),new DestinationCandidate(99L,"강릉","강원","소개","https://www.gn.go.kr/",LocalDateTime.of(2026,9,1,0,0)),2,true,
            List.of(place(1),place(2),place(30),place(31),place(33),place(50)),List.of(place(4)),List.of(place(3)));
        var kept=List.of(new PlaceRef(1L,"장소1"),new PlaceRef(2L,"장소2"),new PlaceRef(30L,"장소30"),new PlaceRef(31L,"장소31"),new PlaceRef(33L,"장소33"));
        var revision=new Revision(UUID.randomUUID(),kept,List.of(),List.of(new PlaceRef(50L,"장소50")),"AI_REQUEST",Instant.now(),
            "장소50도 넣어 줘","장소50을 더했어요.",List.of(),List.of(),
            List.of(new KeptDay(List.of(1L,2L),List.of(),null),new KeptDay(List.of(30L,31L,50L,33L),List.of(),null)));
        var input=new Input(pool.jobId(),pool,conditions,LocalTime.of(9,0),LocalTime.of(17,0),KakaoMapClient.Transport.CAR,90,revision,
            new Constraints(List.of(),null,false,null,List.of(),null,List.of(1L,30L)));
        var result=generator.generate(input);
        var days=visitsByDay(result);
        assertThat(days.get(0)).containsExactly(1L,2L);
        // 더한 곳에서 가장 먼 기존 관광지(31) 한 곳만 뺀다. 중심 장소(30)는 남긴다.
        // 순서 그대로(30 → 50 → 33)는 50을 다녀오느라 33이 들어가지 않아, 더한 곳을 맨 뒤로 옮긴 순서(30 → 33 → 50)를 쓴다.
        assertThat(days.get(1)).containsExactly(30L,33L,50L);
        assertThat(result.skipped()).extracting(PlaceRef::placeId).containsExactly(31L);
        generator.validate(input,result);
    }
}
