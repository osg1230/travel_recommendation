package com.travel.travel_recommendation.service;

import com.travel.travel_recommendation.dto.*;
import com.travel.travel_recommendation.dto.ItineraryPlan.*;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class ItineraryGenerator {
    private final KakaoMapClient maps;
    /** 도보로 추정한 이동 항목 메모의 시작 문구. 조건 확인 결과에서 추정 구간을 구분하는 데 쓴다. */
    static final String WALK_NOTE_PREFIX="도보 추정 ";
    private static final Pattern ROAD=Pattern.compile("^(.+?(?:로|길)\\s+\\d+(?:-\\d+)?)(?:\\s+.*)?$");
    /** 같은 종류 관광지를 연달아 고르지 않도록 거리(km)에 곱하는 수. 예전 제곱 거리 4배와 같은 실제 거리 두 배다. */
    private static final double SAME_KIND_FACTOR=2;
    /** 가치 점수 1점을 거리 몇 km로 볼지(경험값). 100점 차이가 5km다. */
    static final double KM_PER_VALUE_POINT=0.05;
    /** 하루에 같은 활동(예: 걷기·풍경)을 넣는 수. 넘기면 그 활동은 다른 곳이 없을 때만 고른다(2026-11-03). */
    static final int MAX_SAME_ACTIVITY_DAILY=2;
    /** 사용자가 고른 취향에 맞는 활동(예: 바다 → 걷기·풍경)은 하루에 이만큼 넣는다. 2곳에서 막혀 바다 취향 일정의 걷기·풍경이 40%에 머물렀다(2026-11-05). */
    static final int MAX_THEME_ACTIVITY_DAILY=3;
    /**
     * 같은 분류(해변·시장·사찰 등)의 관광지를 하루에 넣는 수. 다른 곳이 없을 때만 넘긴다.
     * 바다 취향이면 걷기·풍경 활동을 하루 3곳까지 넣는데, 그 3곳이 모두 해변이고 저녁 관광도 해변이던 날이 있었다(2026-11-19 강릉).
     * 해변은 2곳까지만 넣고 나머지는 해안산책로·등대·항구처럼 같은 취향의 다른 분류로 채운다.
     */
    static final int MAX_SAME_SCENE_DAILY=2;
    /** 저녁 식사는 이 시각 이후에만 넣는다. */
    private static final LocalTime DINNER_FROM=LocalTime.of(17,0);
    /** 이 시각이 지났는데 다음 관광지를 마치면 LUNCH_UNTIL을 넘기면 관광지보다 점심을 먼저 넣는다. */
    private static final LocalTime LUNCH_FROM=LocalTime.of(11,0), LUNCH_UNTIL=LocalTime.of(13,30);
    /** 이 시각이 지났을 때만, 넣어 본 점심이 LUNCH_UNTIL보다 늦게 시작하면 점심을 관광지 앞으로 옮긴다. 더 이르면 식사 전 기다림이 길어진다. */
    private static final LocalTime LUNCH_SWAP_FROM=LocalTime.of(11,30);
    /**
     * 그날 관광을 이 시각 이후에 시작하면 점심때가 지났으므로 점심을 넣지 않는다(2026-11-10).
     * 예전에는 15:00에 시작해도 점심부터 먹고 3시간 뒤 저녁을 또 넣었다(부산 오후 반나절 페르소나).
     */
    static final LocalTime NO_LUNCH_FROM=LocalTime.of(14,0);
    /** 남는 시간을 예비 관광지로 채울 때도 수정안의 교체 후보로 남겨 둘 예비 관광지 수. */
    private static final int SPARE_KEPT=2;
    /**
     * 남는 시간을 채우는 예비 관광지는 직전 방문지에서 이 직선거리(km) 안에 있는 곳만 넣는다(자동차로 대략 20분).
     * 시간이 남았다는 이유만으로 먼 곳까지 다녀오게 하지 않고, 가까운 곳이 없으면 그 시간은 비워 둔다.
     */
    private static final double SPARE_MAX_KM=10.0;
    /**
     * 가까운(SPARE_MAX_KM) 예비 관광지가 없어도 그날 관광을 마칠 때까지 SPARE_WIDE_LEFT분 넘게 남으면, 직선 SPARE_WIDE_KM 안이면서
     * 가는 데 SPARE_WIDE_MOVE분(이동 여유 10분 포함, 자동차로 대략 30분) 안인 곳까지 찾는다(2026-10-31).
     * 그보다 오래 가는 곳은 남는 시간을 채우려고 일부러 다녀올 거리가 아니라고 본다(2026-10-05 40분 거리 절 사례).
     */
    private static final double SPARE_WIDE_KM=20.0;
    private static final int SPARE_WIDE_LEFT=120, SPARE_WIDE_MOVE=40;
    /** 하루에 시간이 모자라 넣지 못한 관광지가 이만큼 나오면 그날은 마친다(이동시간 조회를 무한히 늘리지 않게). */
    private static final int MAX_MISSES=3;
    /**
     * 중심 장소끼리 이 직선거리(km) 안이면 같은 날 함께 들를 곳으로 보고 날을 나누지 않는다.
     * 예) 불국사·석굴암 약 1.8km, 경기전·전주한옥마을 약 0.4km는 묶고, 2km보다 떨어진 곳은 날마다 따로 둔다.
     */
    private static final double SAME_DAY_CENTER_KM=2.0;
    /**
     * 관광지가 넓게 퍼진 여행은 '같은 날 함께 들를 곳'으로 보는 거리도 넓힌다(2026-11-30). 고른 관광지 중 가장 먼 두 곳 사이
     * 직선거리의 이 비율까지 묶되, SAME_DAY_MAX_KM을 넘기지 않는다(멀리 떨어진 섬 하나 때문에 지나치게 넓어지지 않게).
     * 부산 일정(감지해변~해동용궁사 약 19km)에서 영도의 감지해변·국립해양박물관이 약 2.02km라 2km 기준으로는 다른 날로 나뉘어
     * 이틀 모두 영도에 갔다. 19km의 15%는 약 2.9km라 이제 한 날로 묶인다.
     */
    private static final double SAME_DAY_SPAN_RATE=0.15, SAME_DAY_MAX_KM=5.0;
    /**
     * 하루 순서를 다시 짤 때, 직선거리로 이만큼(km) 그리고 이 비율 이상 짧아질 때만 바꾼다.
     * 순서를 바꾸면 카카오 길찾기를 더 부르므로, 한 동네 안에서 몇백 m 줄어드는 정도로는 바꾸지 않는다.
     */
    private static final double REORDER_MIN_KM=1.0, REORDER_MIN_RATE=0.1;
    /** 관광지를 더 넣어 볼 때 이 오류가 나면 실패가 아니라 '오늘은 더 들어가지 않음'으로 본다. */
    private static final Set<String> DAY_FULL_CODES=Set.of("TIME_OVERLAP","OPERATING_CONFLICT","DAY_MOVE_FULL");
    /**
     * 하루에 이동만 하는 시간(구간마다 더하는 여유 10분은 빼고, 숙소로 돌아가는 구간은 포함)의 상한(분)이다.
     * 2026-11-19 실사용 일정 6개(16일)를 재 보니 보통 날은 154분 이하였고, 제주시 숙소에서 성산·서귀포를 하루에 돈 날만 253분이었다.
     * 한 구간 상한만으로는 이런 날을 막지 못해, 둘째 관광지부터는 이 시간을 넘기는 곳을 그날에 넣지 않고 다른 곳을 본다.
     */
    static final int DAILY_MOVE_LIMIT=180;
    /** 저녁 관광 한 곳의 체류시간(분). 야경·산책·야시장을 둘러보는 시간이다. */
    static final int EVENING_MINUTES=60;
    /** 저녁 관광지까지 이 시간(분, 여유 10분 포함)보다 오래 걸리면 고르지 않는다. 밤에 멀리 오가지 않게 한다(자동차 약 30분 거리). */
    private static final int EVENING_MAX_MOVE=45;
    /** 저녁 관광을 마치고 숙소로 돌아와 쉬는 항목의 길이(분). */
    static final int RETURN_REST_MINUTES=30;
    /** 한 구간 이동 상한(분, 여유 10분 제외). 자동차는 2시간, 대중교통은 1시간 30분이다. */
    static final int CAR_LEG_LIMIT=120, TRANSIT_LEG_LIMIT=90;
    static String legLimitText(KakaoMapClient.Transport transport) {
        return transport==KakaoMapClient.Transport.PUBLIC_TRANSIT?"1시간 30분":"2시간";
    }
    /** 이 오류가 나면 그 관광지만 뺀다. 한 구간 이동 상한 초과(섬 등), 경로 없음, 배를 타야 하는 구간이다. */
    private static final Set<String> UNREACHABLE_CODES=Set.of("TRAVEL_TIME_EXCEEDED","MAP_NO_ROUTE","FERRY_ROUTE");
    /** 꼭 가겠다고 고른 곳이라 배를 타는 구간을 넣었을 때 이동 항목에 붙이는 안내. */
    static final String FERRY_NOTE="\n배를 타는 구간이에요. 이 시간에는 배 시간표·승선 대기가 들어 있지 않아 실제로는 더 걸려요. 배 시간과 마지막 배를 꼭 확인해 주세요.";
    /**
     * 카카오 길찾기가 잠시 안 될 때(응답 시간 초과·사용량 제한·연결 실패)의 오류. 이때는 초안 전체를 실패시키지 않고
     * 그 구간을 직선거리로 추정한다(SFR-04-04). 키가 없거나(MAP_NOT_CONFIGURED) 인증 오류는 설정 문제라 그대로 알린다.
     */
    private static final Set<String> MAP_DOWN_CODES=Set.of("MAP_TIMEOUT","MAP_RATE_LIMIT","MAP_UNAVAILABLE");
    /** 직선거리로 추정한 이동 항목 메모의 시작 문구. 조회 시각이 없는 추정 구간을 검증·조건 확인에서 구분하는 데 쓴다. */
    static final String ESTIMATE_NOTE_PREFIX="직선거리 추정 ";
    /** 직선거리 추정에서 실제 길이 돌아가는 만큼 더하는 비율과 평균 속도(km/h). 짧게 잡지 않도록 느린 쪽으로 정했다. */
    private static final double DETOUR=1.4, CAR_KMH=30, TRANSIT_KMH=15;

    public Result generate(Input input) {
        checkInput(input);
        Instant deadline=Instant.now().plusSeconds(110);
        Map<Long,KakaoMapClient.Location> locations=new HashMap<>();
        Map<String,KakaoMapClient.Location> addresses=new HashMap<>();
        var places=input.places();
        var used=new ArrayList<>(places.attractions()); used.addAll(places.restaurants());
        for(var place:used) {
            checkDeadline(deadline);
            locations.put(place.placeId(),locate(place,addresses));
        }
        // 숙소는 후보마다 위치를 확인해 관광지와 가까운 순서로 고른다(SFR-05-02). 위치를 못 찾은 후보만 뺀다.
        Lodging lodging=null; PlaceCandidate hotel=null;
        if(places.accommodationNeeded()) {
            RecommendationException lastError=null;
            for(var stay:places.accommodations()) {
                checkDeadline(deadline);
                try { locations.put(stay.placeId(),locate(stay,addresses)); }
                catch(RecommendationException error) { if("SCHEDULE_TIMEOUT".equals(error.getCode())) throw error; lastError=error; }
            }
            lodging=rankLodging(places,locations,input.constraints()==null?null:input.constraints().stayTier());
            // 수정 요청으로 숙소를 정했으면(확인된 숙소 후보 중) 그곳을 쓴다. 다른 후보 안내는 거리 순서 그대로 둔다.
            // 화면은 options의 첫 숙소를 일정의 숙소로 보여 주므로, 가까운 3곳 밖의 숙소를 골랐어도 맨 앞에 둔다.
            Long chosenStay=input.choices().stayPlaceId();
            if(lodging!=null && chosenStay!=null && locations.containsKey(chosenStay)) {
                var options=new ArrayList<StayOption>(lodging.options());
                options.removeIf(o->o.placeId().equals(chosenStay));
                rankByDistance(places,locations,Integer.MAX_VALUE).stream().filter(o->o.placeId().equals(chosenStay)).findFirst().ifPresent(o->options.addFirst(o));
                lodging=new Lodging(chosenStay,"수정 요청에서 고른 숙소예요.",options.subList(0,Math.min(3,options.size())));
            }
            if(lodging==null) throw lastError!=null?lastError:failure("INSUFFICIENT_PLACES","숙소 후보의 위치를 확인하지 못했어요. 다른 지역을 선택해 주세요.");
            Long chosen=lodging.chosenPlaceId();
            hotel=places.accommodations().stream().filter(p->p.placeId().equals(chosen)).findFirst().orElseThrow();
        }
        // 여러 날이면 같은 음식점이 반복되지 않도록 이미 고른 곳을 기억한다(SFR-17-01).
        Set<Long> usedRestaurants=new HashSet<>();
        var foods=RegionalFoods.of(places.destination().name());
        var remaining=new ArrayList<>(places.attractions());
        List<Day> days=new ArrayList<>();
        var routes=new RouteBook();
        PlaceCandidate previous=null;
        int dayCount=input.conditions().durationDays();
        var constraints=input.constraints();
        var mustVisit=mustVisit(input);
        // 섬처럼 차·대중교통으로 2시간 안에 갈 수 없거나 경로가 없는 관광지. 그곳만 빼고 일정을 만든다.
        List<PlaceCandidate> unreachable=new ArrayList<>();
        RecommendationException routeError=null;
        // 뺀 관광지 자리를 채울 예비 관광지. 쓸 때 위치를 확인한다.
        var reserve=new ArrayList<>(input.reserve());
        // '다른 관광지로 다시 만들기'에서 직전 초안에 넣었던 관광지. 예비 관광지에 있어도 다른 곳이 없을 때만 쓴다.
        Set<Long> lastDraft=input.picking()==null?Set.of():Set.copyOf(input.picking().previous());
        // 직전에 간 관광지 종류(예: 해변). 날이 바뀌어도 이어서 본다.
        String lastKind="";
        // 일정의 중심 장소: 1일차부터 하루에 한 곳씩 그날 첫 관광지로 넣는다. 나머지 관광지는 가장 가까운 중심 장소의 날에 먼저 넣는다.
        // 서로 가까운 중심 장소(예: 불국사·석굴암)는 날을 나누면 다음 날 같은 곳으로 되돌아가게 되므로 앞의 곳 하루에 묶는다.
        // '서로 가깝다'는 기준은 기본 2km이고, 관광지가 넓게 퍼진 여행은 그 범위에 맞춰 넓힌다(sameDayKm).
        var chosenCenters=centerPlaces(input,dayCount);
        double sameDayKm=sameDayKm(places.attractions(),locations);
        var centers=separateCenters(chosenCenters,locations,sameDayKm);
        // 하루 방문 수를 정했으면 정한 수만 넣고, 남는 시간을 예비 관광지로 채우지 않는다.
        boolean fillSpareTime=constraints==null || constraints.dailyVisits()==null;
        // 중심 장소가 없는 날은 중심 장소들과 멀리 떨어진 필수 방문 장소를 그날의 기준점으로 삼아 주변 관광지를 같은 날로 묶는다(2026-11-29).
        // 예전에는 필수 장소를 1일차에 먼저 넣어서, 부산에서 영도의 필수 장소(1일차)와 같은 영도의 박물관(2일차)이 다른 날로 나뉘고
        // 대중교통 70분대 이동이 두 번 생겼다.
        var anchors=dayAnchors(centers,places.attractions(),constraints,locations,dayCount,sameDayKm);
        Map<Long,Integer> dayOf=new HashMap<>();
        for(var place:places.attractions()) {
            int best=-1; double bestDistance=Double.MAX_VALUE;
            for(int i=0;i<anchors.size();i++) {
                double d=distance(locations.get(anchors.get(i).placeId()),locations.get(place.placeId()));
                if(d<bestDistance) { bestDistance=d; best=i; }
            }
            if(best>=0) dayOf.put(place.placeId(),best+1);
        }
        // 마지막 날에 먼저 넣은 곳에서 너무 멀어 넣지 못한 필수 장소(날 번호 → 장소). 그날은 이 장소부터 넣고 다시 짠다(아래 catch 설명).
        Map<Integer,PlaceCandidate> startWith=new HashMap<>();
        for(int day=1;day<=dayCount;day++) {
            // 그날 관광지를 다른 순서로 다시 넣어 볼 때 되돌릴 수 있게, 그날 전까지 쓴 음식점을 기억해 둔다.
            var restaurantsBefore=Set.copyOf(usedRestaurants);
            // 그날을 처음부터 다시 짜게 되면 되돌릴 값들(남은 관광지·예비 관광지·갈 수 없어 뺀 곳·직전 종류)도 기억해 둔다.
            var remainingBefore=List.copyOf(remaining); var reserveBefore=List.copyOf(reserve);
            var unreachableBefore=List.copyOf(unreachable); var routeErrorBefore=routeError; String lastKindBefore=lastKind;
            PlaceCandidate retryFirst=null;
            var builder=new DayBuilder(input,locations,routes,deadline,previous,day,usedRestaurants,foods);
            PlaceCandidate stay=hotel!=null && day<dayCount?hotel:null;
            boolean dinnerDay=TripConstraints.includesDinner(builder.end);
            // 첫날 집에서 출발하면 집 → 여행지 이동을 맨 앞에 넣는다. 관광은 도착한 뒤부터다.
            if(day==1 && input.home()!=null) builder.homeDeparture();
            // 남은 관광지를 남은 날짜에 고르게 나눈 수가 오늘의 최대치다. 시간이 모자라면 그보다 적게 넣고 다음 날로 넘긴다.
            int target=(remaining.size()+dayCount-day)/(dayCount-day+1);
            // 하루 방문 수를 정했으면 낮 관광도 그 수를 넘기지 않는다(저녁 관광으로 채운 날의 남은 관광지가 다음 날로 몰리지 않게).
            if(!fillSpareTime) target=Math.min(target,constraints.dailyVisits());
            PlaceCandidate last=null; int visits=0;
            // 오늘 넣은 낮 관광지(넣은 순서)와 그중 남는 시간을 채운 예비 관광지의 이유.
            List<PlaceCandidate> placed=new ArrayList<>(); Map<Long,String> spareNotes=new HashMap<>();
            final int today=day;
            PlaceCandidate dayCenter=day<=centers.size()?centers.get(day-1):null;
            boolean centerTried=false; Set<Long> skipToday=new HashSet<>(); int misses=0;
            // 오늘 첫 관광지로 넣으려다 정기휴무·운영시간 때문에 넣지 못한 이유. 끝내 한 곳도 넣지 못하면 이 이유를 알린다.
            RecommendationException closedError=null;
            // 문 여는 시각이 늦어 첫 관광지로는 넣지 못한 곳. 첫 관광지를 넣은 뒤 오늘 후보로 되돌린다.
            Set<Long> retryLater=new HashSet<>();
            // 일정을 그대로 두는 수정안(빼기, 식당·숙소만 바꾸기, 더하기)은 그날 가기로 했던 곳을 같은 순서로 다시 넣는다.
            // 시간·운영시간이 맞지 않으면 아래에서 그날 가기로 했던 곳들만 가지고 평소처럼 다시 고른다.
            var keptVisits=keptVisits(input,day,remaining);
            final boolean keepsDay=keptDay(input,day)!=null;
            if(keepsDay) {
                // 다른 날에 두기로 한 곳을 오늘로 당겨 오지 않고, 오늘 가기로 한 곳은 모두 넣어 본다.
                Set<Long> keptToday=Set.copyOf(keptDay(input,day).visits());
                remaining.stream().filter(p->!keptToday.contains(p.placeId())).forEach(p->skipToday.add(p.placeId()));
                target=keptVisits.size();
            }
            boolean keptOrder=false;
            if(!keptVisits.isEmpty()) {
                var mark=builder.mark();
                keptOrder=placeInOrder(builder,keptVisits,stay,dinnerDay,p->visitNote(input,p,null,centers.contains(p),chosenCenters.contains(p),null));
                if(keptOrder) {
                    remaining.removeAll(keptVisits); placed.addAll(keptVisits);
                    visits=keptVisits.size(); last=keptVisits.getLast(); lastKind=TripConstraints.kind(last);
                } else builder.reset(mark);
            }
            while(!keptOrder && misses<MAX_MISSES) {
                // 오늘 몫을 다 넣었거나 남은 관광지가 오늘 시간에 들어가지 않으면, 하루 시간이 남는 한 예비 관광지 중 가까운 곳을 더 넣는다.
                boolean spare=visits>=target || remaining.stream().allMatch(p->skipToday.contains(p.placeId()));
                // 일정을 그대로 두는 날은 남는 시간을 다른 예비 관광지로 채우지 않는다.
                if(spare && (!fillSpareTime || visits==0 || keepsDay)) break;
                // 예비 관광지로 더 채워도 하루 관광지는 TripConstraints.MAX_AUTO_DAILY곳까지다. 3곳은 한 곳 90분(기본 체류시간) 기준이라,
                // 짧게 들르는 곳이 많아 그날 체류시간 합이 기본 체류시간 3곳분에 못 미치면 그 안에 들어가는 곳을 한 곳 더 넣는다(2026-10-31).
                // 남는 시간은 쉬거나 저녁 관광에 쓴다.
                // '알차게'를 고른 여행은 이 상한이 한 곳 많다(RelaxedPace.dailyCap, 2026-11-16).
                final int dailyCap=RelaxedPace.dailyCap(input.conditions());
                if(spare && visits>dailyCap) break;
                final int room=visits<dailyCap?Integer.MAX_VALUE
                    :dailyCap*input.visitMinutes()-placed.stream().mapToInt(p->RelaxedPace.visitMinutes(input.conditions(),p,input.visitMinutes())).sum();
                PlaceCandidate anchor=builder.previous; String previousKind=lastKind;
                List<PlaceCandidate> pool;
                if(spare) {
                    // 예비 관광지는 수정안에서 바꿔 넣을 후보로도 쓰이므로 SPARE_KEPT곳은 남겨 둔다.
                    var located=locatedReserve(reserve,locations,addresses,deadline);
                    if(located.size()<=SPARE_KEPT) break;
                    pool=sparePool(builder,located.stream().filter(p->!skipToday.contains(p.placeId())
                        && RelaxedPace.visitMinutes(input.conditions(),p,input.visitMinutes())<=room).toList(),lastDraft);
                    if(pool.isEmpty()) break;
                } else {
                    // 오늘 고를 수 있는 곳: 다른 날의 중심 장소는 빼고, 가장 가까운 중심 장소가 오늘인 곳을 먼저 본다.
                    var choices=remaining.stream().filter(p->!skipToday.contains(p.placeId()) && !(centers.contains(p) && !p.equals(dayCenter))).toList();
                    if(choices.isEmpty()) choices=remaining.stream().filter(p->!skipToday.contains(p.placeId())).toList();
                    if(choices.isEmpty()) break;
                    // 앞의 날에 넣지 못하고 남은 필수 장소(그날 휴무 등)도 오늘 먼저 본다.
                    var own=choices.stream().filter(p->{
                        int placeDay=dayOf.getOrDefault(p.placeId(),today);
                        return placeDay==today || (placeDay<today && mustVisit.contains(p.placeId()));
                    }).toList();
                    // 일정을 그대로 두는 날은 오늘 가기로 한 곳만 남겨 두었으므로(위의 skipToday) 가까운 날을 다시 따지지 않는다.
                    // 따지면 "1일차에 넣어 줘"라고 한 곳이 2일차 쪽에 가깝다는 이유로 맨 뒤로 밀려 들어가지 못했다.
                    pool=own.isEmpty() || keepsDay?choices:own;
                }
                // 하루의 첫 관광지는 그날의 중심 장소다. 그 뒤로는 가까운 관광지를 이어서 고른다. 최단 경로 보장은 아니다.
                // 직전 관광지와 종류가 같으면(예: 해수욕장 다음 해수욕장) 거리를 두 배로 쳐서, 조금 멀어도 다른 종류를 먼저 고른다.
                // 종류는 AI가 고른 주된 활동(예: 해변·해안길·숲길은 모두 걷기·풍경)이 있으면 그것으로 본다(2026-11-03).
                // 그날 맨 처음에 두기로 한 필수 장소(startWith)가 있으면 중심 장소보다 먼저 넣고, 중심 장소는 그다음에 넣어 본다.
                var firstToday=startWith.get(today);
                boolean forceFirst=!spare && visits==0 && firstToday!=null && remaining.contains(firstToday) && !skipToday.contains(firstToday.placeId());
                boolean forceCenter=!forceFirst && !spare && !centerTried && dayCenter!=null && remaining.contains(dayCenter) && !skipToday.contains(dayCenter.placeId());
                if(!forceFirst) centerTried=true;
                // 그날 같은 활동을 MAX_SAME_ACTIVITY_DAILY곳 넣었으면 그 활동은 다른 곳이 없을 때만 고른다.
                Map<String,Long> activityCount=new HashMap<>();
                placed.forEach(p->activityCount.merge(input.activityOf(p),1L,Long::sum));
                // 활동이 같아도(해변·해안길·숲길은 모두 걷기·풍경) 분류까지 같은 곳이 하루에 몰리지 않게 분류별로도 센다.
                Map<String,Long> sceneCount=new HashMap<>();
                placed.forEach(p->sceneCount.merge(scene(p),1L,Long::sum));
                // 빠지면 안 되는 곳(필수·수정 요청으로 더한 곳)을 그날 먼저 넣고, 그 안에서는 '이동 부담 − 가치'가 가장 작은 곳을 고른다(nextCost).
                var next=forceFirst?firstToday:forceCenter?dayCenter:pool.stream().min(Comparator.<PlaceCandidate>comparingInt(p->mustVisit.contains(p.placeId())?0:1)
                    .thenComparingInt(p->tooMany(input,activityCount,sceneCount,p)?1:0)
                    .thenComparing(order(builder.date,p->anchor==null?remaining.indexOf(p)
                        :nextCost(input,locations,anchor,p,previousKind,true)))).orElseThrow();
                // 종류를 보지 않았다면 직전과 같은 종류를 골랐을 때만 "다른 종류로 골랐다"고 이유에 적는다.
                boolean variedKind=!forceFirst && !forceCenter && anchor!=null && !previousKind.isEmpty() && pool.stream()
                    .min(order(builder.date,p->nextCost(input,locations,anchor,p,previousKind,false)))
                    .filter(p->!p.equals(next) && previousKind.equals(input.activityOf(p))).isPresent();
                var mark=builder.mark();
                boolean hadLunch=builder.lunch;
                String spareReason=spare?spareNote(locations,next,anchor,lastDraft,visits):null;
                try {
                    // 가까운 곳부터 고르는 단계라 다음에 갈 곳은 아직 모른다(null).
                    placeVisit(builder,next,null,stay,visitNote(input,next,spareReason,centers.contains(next),
                        chosenCenters.contains(next),variedKind?previousKind:null));
                } catch(RecommendationException error) {
                    // 더 넣어 보던 예비 관광지가 멀면 그곳만 빼고 다른 예비 관광지를 본다.
                    if(spare && UNREACHABLE_CODES.contains(error.getCode())) { builder.reset(mark); reserve.remove(next); continue; }
                    // 이 관광지를 넣으려다 한 구간이 이동 상한(자동차 2시간·대중교통 1시간 30분)을 넘거나 경로가 없는 경우다.
                    if(UNREACHABLE_CODES.contains(error.getCode())) {
                        // '지금 있는 곳'에서만 먼 것일 수 있다(2026-11-30). 그래서 다른 날이 남았으면 필수든 아니든 오늘만 넘기고 그날 다시 넣어 본다.
                        // 예전에는 필수 장소면 일정 전체를 실패시켰고(부산 1일차 감지해변 → 광안리해변테마거리, 대중교통 1시간 30분 초과),
                        // 필수가 아니면 그대로 일정에서 빼서 2일차에는 갈 수 있는 곳도 '넣지 않은 곳'이 됐다(부산 해동용궁사).
                        // 일정을 그대로 두는 수정안의 날은 다른 날로 옮기지 않으므로 예전과 같다.
                        if(!keepsDay && day<dayCount) { builder.reset(mark); skipToday.add(next.placeId()); routeError=error; continue; }
                        if(mustVisit.contains(next.placeId())) {
                            // 마지막 날이면 이 필수 장소를 그날 맨 처음에 두고 그날을 다시 짠다(필수 장소가 중심 장소보다 먼저다).
                            // 맨 처음에 둬도 갈 수 없으면 예전처럼 이름과 함께 알린다.
                            if(!keepsDay && visits>0 && !startWith.containsKey(day)) { retryFirst=next; break; }
                            throw failure(error.getCode(),"'"+next.name()+"'까지 가는 길이 "+legLimitText(input.transport())+"을 넘거나 경로를 찾지 못했어요. 필수 방문 장소에서 빼거나 이동수단을 바꿔 주세요.");
                        }
                        // 마지막 날에도 갈 수 없는 곳(섬 등)은 이 곳만 빼고 다음 후보를 본다.
                        builder.reset(mark); remaining.remove(next); unreachable.add(next); routeError=error;
                        // 빠진 자리는 예비 관광지로 채운다. 이미 일정에 있는 종류와 다른 곳을 먼저 쓴다.
                        var replacement=takeReserve(reserve,remaining,days,builder,locations,addresses,deadline,lastDraft);
                        if(replacement!=null) remaining.add(replacement);
                        continue;
                    }
                    // 첫 관광지가 오늘 정기휴무이거나 운영시간에 맞지 않으면 이 곳만 미루고 다른 곳부터 본다(2026-11-30).
                    // 운영정보를 초안마다 자동으로 조회하게 되면서, 예전처럼 여기서 실패시키면 한 곳 때문에 초안 전체가 만들어지지 않는다.
                    // 문 여는 시각이 늦어서 안 된 곳(휴무일은 아님)은 첫 관광지를 넣은 뒤 오늘 다시 넣어 본다.
                    if(visits==0 && "OPERATING_CONFLICT".equals(error.getCode())) {
                        builder.reset(mark); skipToday.add(next.placeId()); closedError=error;
                        if(!OperatingHoursValidator.closedOn(next.operatingInfo(),builder.date)) retryLater.add(next.placeId());
                        continue;
                    }
                    // 중심 장소가 시간이 모자라 들어가지 않으면 오늘은 다른 곳부터 시작한다.
                    if((forceCenter || forceFirst) && DAY_FULL_CODES.contains(error.getCode())) { builder.reset(mark); skipToday.add(next.placeId()); continue; }
                    // 첫 관광지부터 시간이 모자라 들어가지 않으면 그대로 실패를 알린다. 그 뒤라면 이 곳은 다음 날로 넘기고 오늘 들어갈 다른 곳을 본다.
                    if(visits==0 || !DAY_FULL_CODES.contains(error.getCode())) throw error;
                    builder.reset(mark); skipToday.add(next.placeId()); misses++; continue;
                }
                if(spare) reserve.remove(next); else remaining.remove(next);
                last=next; visits++; lastKind=input.activityOf(next);
                skipToday.removeAll(retryLater); retryLater.clear();
                placed.add(next); if(spare) spareNotes.put(next.placeId(),spareReason);
                dineIfLate(builder,next,null,stay,dinnerDay,hadLunch);
            }
            // 필수 장소를 맨 처음에 두고 그날을 다시 짜기로 했으면, 그날 시작 때의 값으로 되돌리고 같은 날을 한 번 더 돈다.
            if(retryFirst!=null) {
                startWith.put(day,retryFirst);
                remaining.clear(); remaining.addAll(remainingBefore); reserve.clear(); reserve.addAll(reserveBefore);
                unreachable.clear(); unreachable.addAll(unreachableBefore); routeError=routeErrorBefore; lastKind=lastKindBefore;
                usedRestaurants.clear(); usedRestaurants.addAll(restaurantsBefore);
                day--; continue;
            }
            // 관광지를 더한 수정안에서 그날을 다시 골랐는데 그날 가기로 한 곳이 두 곳 이상 빠졌거나 더한 곳이 들어가지 못했으면,
            // 기존 관광지를 한 곳만 뺀 순서들(정해 둔 순서 그대로, 그리고 더한 곳을 맨 뒤로 옮긴 순서)을 넣어 보고, 들어가는 순서가 있으면 그것을 쓴다(2026-11-30).
            // 다시 고를 때는 중심 장소 다음에 더한 곳부터 넣는데, 더한 곳이 멀면 다녀오느라 시간이 모자라 기존 관광지가 여러 곳 빠졌다
            // (부산 2일차에 태종대유원지를 더하자 부산박물관·송도해상케이블카가 함께 빠지고 일정은 16:27에 끝났다).
            if(keepsDay && !keptOrder && addOnly(input.revision())) {
                long leftOut=keptVisits.stream().filter(p->!placed.contains(p)).count();
                boolean addedLeftOut=keptVisits.stream().anyMatch(p->mustVisit.contains(p.placeId()) && !placed.contains(p));
                if(leftOut>=2 || addedLeftOut) {
                    for(var order:oneLessOrders(keptVisits,input.revision().added(),mustVisit,chosenCenters,locations)) {
                        boolean mapWasDown=routes.mapDown;
                        var other=new DayBuilder(input,locations,routes,deadline,previous,day,new HashSet<>(restaurantsBefore),foods);
                        if(day==1 && input.home()!=null) other.homeDeparture();
                        // 길찾기가 도중에 안 돼 직선거리 추정이 섞인 순서는 쓰지 않는다(위의 다시 고른 결과를 그대로 둔다).
                        if(!placeInOrder(other,order,stay,dinnerDay,p->visitNote(input,p,null,centers.contains(p),chosenCenters.contains(p),null))
                                || routes.mapDown!=mapWasDown) continue;
                        // 그날 시작 때의 값으로 되돌린 뒤 이 순서를 그날 일정으로 삼는다. 뺀 한 곳은 남은 관광지에 그대로 있어 '넣지 않은 곳'으로 적힌다.
                        builder=other; usedRestaurants.clear(); usedRestaurants.addAll(other.usedRestaurants);
                        remaining.clear(); remaining.addAll(remainingBefore); remaining.removeAll(order);
                        reserve.clear(); reserve.addAll(reserveBefore);
                        unreachable.clear(); unreachable.addAll(unreachableBefore); routeError=routeErrorBefore;
                        placed.clear(); placed.addAll(order);
                        visits=order.size(); last=order.getLast(); lastKind=TripConstraints.kind(last);
                        keptOrder=true;
                        break;
                    }
                }
            }
            // 갈 수 있는 관광지가 남지 않아 하루를 비워 두게 되면 일정을 만들지 않는다.
            if(visits==0) throw routeError!=null?routeError:closedError!=null?closedError:failure("INSUFFICIENT_PLACES",day+"일차에 넣을 관광지가 부족해요. 여행 기간을 줄이거나 장소 목록에서 후보를 더 찾아 주세요.");
            // 그날 넣을 관광지를 정한 뒤, 같은 곳들을 더 짧게 도는 순서가 있으면 그 순서로 다시 넣어 본다(2026-10-31).
            // 가까운 곳부터 이어 고르면 남쪽 → 북쪽 → 다시 남쪽처럼 오갈 수 있기 때문이다. 시간·운영시간이 맞지 않으면 처음 순서를 쓴다.
            var shorter=keptOrder?null:shorterOrder(placed,previous,stay,locations);
            List<PlaceCandidate> dayOrder=placed;
            if(shorter!=null) {
                boolean mapWasDown=routes.mapDown;
                var other=new DayBuilder(input,locations,routes,deadline,previous,day,new HashSet<>(restaurantsBefore),foods);
                if(day==1 && input.home()!=null) other.homeDeparture();
                // 순서를 바꾸면 '바로 앞 방문지와 같은 종류가 이어지지 않게 골랐다'는 이유가 맞지 않으므로 적지 않는다.
                boolean placedAll=placeInOrder(other,shorter,stay,dinnerDay,p->visitNote(input,p,spareNotes.get(p.placeId()),
                    centers.contains(p),chosenCenters.contains(p),null));
                // 길찾기가 도중에 안 돼 직선거리 추정이 섞이면, 이미 길찾기로 확인한 처음 순서를 쓴다.
                if(placedAll && routes.mapDown==mapWasDown) {
                    builder=other; usedRestaurants.clear(); usedRestaurants.addAll(other.usedRestaurants);
                    last=shorter.getLast(); lastKind=input.activityOf(last); dayOrder=shorter;
                }
            }
            // 감성적인 여행은 그날 바다·전망 장소를 하루 마지막으로 옮겨 다시 넣어 본다(하루 흐름, 2026-11-16).
            // 직선거리가 MoodPlaces.ENDING_EXTRA_KM보다 늘거나 시간·운영시간이 맞지 않으면 지금 순서를 그대로 쓴다.
            final PlaceCandidate dayStart=previous;
            var ending=keptOrder || !MoodPlaces.chosen(input.conditions()).contains(MoodPlaces.EMOTIONAL)?null
                :MoodPlaces.sceneryLast(dayOrder,o->DayRoute.length(o,dayStart,stay,(a,b)->kilometers(locations.get(a.placeId()),locations.get(b.placeId()))));
            if(ending!=null) {
                boolean mapWasDown=routes.mapDown;
                var other=new DayBuilder(input,locations,routes,deadline,previous,day,new HashSet<>(restaurantsBefore),foods);
                if(day==1 && input.home()!=null) other.homeDeparture();
                var moved=ending.getLast();
                boolean placedAll=placeInOrder(other,ending,stay,dinnerDay,p->{
                    String note=spareNotes.get(p.placeId());
                    if(p.equals(moved)) note=note==null?MoodPlaces.ENDING_NOTE:note+" · "+MoodPlaces.ENDING_NOTE;
                    return visitNote(input,p,note,centers.contains(p),chosenCenters.contains(p),null);
                });
                if(placedAll && routes.mapDown==mapWasDown) {
                    builder=other; usedRestaurants.clear(); usedRestaurants.addAll(other.usedRestaurants);
                    last=moved; lastKind=input.activityOf(last);
                }
            }
            // 점심을 아직 넣지 못했으면 마지막 관광지 뒤에 넣는다(숙박하는 날은 숙소 쪽 식당). 들어가는지는 위에서 확인했다.
            if(!builder.lunch) eat(builder,last,stay,false);
            // 오후 2시 이후에 시작해 점심을 넣지 않은 날은 숙박하지 않으면 저녁을 따로 챙긴다(2026-11-10).
            // 관광이 17시 전에 끝나면 그때까지 자유시간을 두고 마지막 관광지 근처에서 저녁을 먹는다. 시간이 안 되면 저녁 없이 마친다.
            if(!input.dayStart(day).isBefore(NO_LUNCH_FROM) && stay==null && dinnerDay && !builder.dinner) {
                var beforeDinner=builder.mark();
                try {
                    if(builder.time.isBefore(DINNER_FROM))
                        builder.add("FREE",last,"저녁 전 자유시간",(int)Duration.between(builder.time,DINNER_FROM).toMinutes(),"주변 산책·자유시간",null,null);
                    eat(builder,last,null,true);
                } catch(RecommendationException error) {
                    if(!DAY_FULL_CODES.contains(error.getCode()) && !UNREACHABLE_CODES.contains(error.getCode())) throw error;
                    builder.reset(beforeDinner);
                }
            }
            // 숙소를 고른 이유는 따로 적지 않고, 다른 후보와 체크인 확인 안내는 초안의 첫 숙박 항목에 한 번만 보여 준다.
            // 하루 방문 수를 정했으면 저녁 관광도 그 수에 센다(예: 하루 5곳 = 낮 4곳 + 저녁 1곳).
            // 낮 관광으로 이미 정한 수를 채웠으면 저녁 관광은 넣지 않고 숙소에서 쉰다.
            int eveningVisits=0;
            if(stay!=null) {
                arriveAndDine(builder,stay,"숙소 도착·휴식");
                // 여유 일정은 저녁을 먹은 뒤 다시 나가지 않고 숙소에서 쉰다(2026-11-11).
                if((fillSpareTime || visits<constraints.dailyVisits()) && !RelaxedPace.wanted(input.conditions()))
                    eveningVisits=addEvening(builder,stay,days,addresses)?1:0;
                // 저녁 관광이 없는 날도 식당에서 끝내지 않고 숙소로 돌아온다(2026-11-19).
                returnAfterDinner(builder,stay);
            }
            // 마지막 날 귀가 시각을 정했으면 마지막 장소 → 집 이동을 맨 뒤에 넣는다.
            if(day==dayCount && input.home()!=null) builder.homeReturn();
            // 하루 방문 수가 필수 조건이면 시간 때문에 줄어든 날을 그대로 두지 않고 이유를 알린다.
            if(constraints!=null && constraints.dailyVisitsRequired() && visits+eveningVisits!=constraints.dailyVisits())
                throw failure("TIME_OVERLAP",day+"일차에 관광지 "+constraints.dailyVisits()+"곳을 하루 시간 안에 넣지 못했어요. 하루 시간을 늘리거나 체류시간·하루 방문 수를 줄여 주세요.");
            days.add(new Day(day,builder.date,List.copyOf(builder.items)));
            // 순서를 바꿔 다시 넣은 날은 builder가 식당 기록의 복사본을 쓴다. 그 뒤에 넣은 끼니(숙소 근처 저녁 등)도
            // 다음 날이 알도록 하루를 마칠 때 모은다. 빠뜨리면 다음 날 같은 저녁 식당을 다시 골랐다(2026-11-13 속초·부산, 2026-11-16 수정).
            usedRestaurants.addAll(builder.usedRestaurants);
            previous=hotel!=null?hotel:null;
        }
        // 끝까지 넣지 못한 관광지는 일정에서 빼고 결과에 적는다. 필수·유지 장소가 남았으면 일정을 만들지 않는다.
        // 여행하는 날이 모두 정기휴무일이라 넣지 못한 필수 장소는 시간이 모자란 것이 아니므로 이유를 따로 알린다.
        var closedAllDays=remaining.stream().filter(p->mustVisit.contains(p.placeId())
            && days.stream().allMatch(d->OperatingHoursValidator.closedOn(p.operatingInfo(),d.date()))).map(PlaceCandidate::name).toList();
        if(!closedAllDays.isEmpty())
            throw failure("OPERATING_CONFLICT","'"+String.join("', '",closedAllDays)+"'"+ReadableText.particle(String.join("",closedAllDays),"은")
                +" 여행하는 날이 모두 안내된 정기휴무일이에요. 여행 날짜를 바꾸거나 꼭 가야 하는 곳에서 빼 주세요.");
        var missed=remaining.stream().filter(p->mustVisit.contains(p.placeId())).map(PlaceCandidate::name).toList();
        if(!missed.isEmpty())
            throw failure("TIME_OVERLAP","하루 시간 안에 '"+String.join("', '",missed)+"'"+ReadableText.particle(String.join("",missed),"을")+" 넣지 못했어요. 하루 시간을 늘리거나 관광지 체류시간을 줄여 주세요.");
        var skipped=new ArrayList<>(unreachable); skipped.addAll(remaining);
        // 숙소를 고른 이유는 일정이 정해진 뒤, 날마다 숙소를 오가는 시간으로 적는다(2026-10-31).
        if(lodging!=null) {
            Long stayId=lodging.chosenPlaceId();
            var option=lodging.options().stream().filter(o->o.placeId().equals(stayId)).findFirst().orElse(lodging.options().getFirst());
            lodging=new Lodging(stayId,stayReason(days,hotel,option,lodging.reason(),input.transport(),locations),lodging.options());
        }
        var result=new Result(places.destination().name(),List.copyOf(days),input.transport(),Instant.now()).withLodging(lodging)
            .withSkipped(skipped.stream().map(p->new PlaceRef(p.placeId(),p.name())).toList());
        validate(input,result);
        return result;
    }

    /**
     * 관광지 항목의 설명. 분류와 함께, 사용자 조건과 직접 이어지는 고른 이유만 짧은 꼬리표로 적는다(2026-10-31):
     * 필수 방문, 수정 요청으로 추가, 축제 장소, 여행 목적 관련 시설, 일정의 중심, 남는 시간을 채운 곳.
     * 고른 취향에 맞는 분류·종류 섞기 같은 배치 규칙은 거의 모든 항목에 되풀이돼 적지 않는다(취향 반영은 조건 확인표에 있다).
     * 이 장소에서 무엇을 할지는 AI 추천 활동 줄이 따로 붙는다(PlaceReasons). spareNote는 남는 시간을 채운 예비 관광지의 꼬리표이고, 아니면 null이다.
     */
    /**
     * 그날 이 장소의 활동을 이미 MAX_SAME_ACTIVITY_DAILY곳(고른 취향에 맞는 활동은 MAX_THEME_ACTIVITY_DAILY곳) 넣었는지. AI가 활동을 고른 일정에서만 본다.
     * 분류 이름만 있는 일정은 종류가 잘게 나뉘어(해변·숲·공원) 이 기준을 쓰지 않고, 전처럼 직전 종류만 본다.
     */
    static boolean tooMany(Input input,Map<String,Long> activityCount,Map<String,Long> sceneCount,PlaceCandidate place) {
        // 같은 분류(해변·시장·사찰 등)는 고른 취향에 맞아도 하루 MAX_SAME_SCENE_DAILY곳까지다(2026-11-19).
        String scene=scene(place);
        if(!scene.isEmpty() && sceneCount.getOrDefault(scene,0L)>=MAX_SAME_SCENE_DAILY) return true;
        if(input.picking()==null || !input.picking().activities().containsKey(place.placeId())) return false;
        String activity=input.activityOf(place);
        int limit=themeActivity(input,activity)?MAX_THEME_ACTIVITY_DAILY:MAX_SAME_ACTIVITY_DAILY;
        return activityCount.getOrDefault(activity,0L)>=limit;
    }

    /**
     * 다음 장소를 고르는 비용(2026-11-05, 일정 품질 개선 계획 2단계). 작을수록 먼저 고른다.
     * 이동 부담은 직전 장소에서의 직선거리(km)이고, 직전과 같은 종류면 SAME_KIND_FACTOR배로 친다(kindPenalty가 true일 때).
     * 가치는 관광지 가치 점수(0~100)에 KM_PER_VALUE_POINT를 곱해 거리로 바꿔 뺀다. 예) 점수가 40점 높으면 2km 더 먼 곳까지 같게 본다.
     * 점수가 없는 작업(이전 작업·AI 순서 실패)은 예전처럼 거리만 본다. 시간·운영시간·2시간 이동 제한 검사는 넣을 때 그대로 한다.
     */
    static double nextCost(Input input,Map<Long,KakaoMapClient.Location> locations,PlaceCandidate from,PlaceCandidate to,
                           String previousKind,boolean kindPenalty) {
        double km=kilometers(locations.get(from.placeId()),locations.get(to.placeId()));
        if(kindPenalty && !previousKind.isEmpty() && previousKind.equals(input.activityOf(to))) km*=SAME_KIND_FACTOR;
        return km-input.valueOf(to)*KM_PER_VALUE_POINT;
    }

    /**
     * 비슷한 경험으로 보는 묶음. 카카오 분류의 마지막 단계(해변·시장·절,사찰 등)이고, 이름에 해변·해수욕장이 있으면 분류와 관계없이 해변이다
     * (예: 분류가 광장인 '경포해변 중앙광장'). 분류가 '관광,명소'뿐이거나 없으면 묶지 않는다(빈 글자).
     */
    static String scene(PlaceCandidate place) {
        if(place.name().contains("해변") || place.name().contains("해수욕장")) return "해변";
        String kind=TripConstraints.kind(place);
        return kind.equals("관광,명소")?"":kind;
    }

    /** 이 활동이 사용자가 고른 여행 취향에 맞는지. */
    static boolean themeActivity(Input input,String activity) {
        return input.conditions().themeNames().stream()
            .anyMatch(theme->OpenAiPlacePickClient.THEME_ACTIVITIES.getOrDefault(theme,Set.of()).contains(activity));
    }

    private static String visitNote(Input input,PlaceCandidate place,String spareNote,boolean dayCenter,boolean chosenCenter,String avoidedKind) {
        var tags=new ArrayList<String>();
        var conditions=input.conditions();
        // 여행 목적(또는 AI가 제안한 여행 방향)에 맞는 시설인지. 이런 곳은 일정을 만들 때 서비스가 필수 장소로 미리 골라 둔다.
        boolean purposePlace=conditions.purposeSearch()!=null && conditions.travelPurpose()!=null && !conditions.travelPurpose().isBlank()
            && conditions.purposeSearch().places().stream().anyMatch(p->place.placeId().equals(p.placeId()));
        // 목적 시설은 사용자가 직접 고른 곳이 아닐 수 있어 '필수 방문'(화면에는 "꼭 가 보고 싶다고 고른 곳")으로 적지 않고,
        // 아래의 목적 꼬리표만 적는다(2026-11-29). 빼지 않고 꼭 넣는 것은 그대로다.
        if(!purposePlace && input.constraints()!=null && input.constraints().requiredPlaceIds().contains(place.placeId())) tags.add("필수 방문");
        if(input.revision()!=null && input.revision().added().stream().anyMatch(p->p.placeId().equals(place.placeId()))) tags.add("수정 요청으로 추가");
        var festival=input.constraints()==null?null:input.constraints().festival();
        boolean festivalPlace=festival!=null && place.placeId().equals(festival.placeId());
        if(festivalPlace) tags.add("축제 장소");
        if(purposePlace) tags.add(conditions.purposeLabel()+"("+shortText(conditions.travelPurpose().strip(),20)+") 관련");
        if(dayCenter || chosenCenter) tags.add("일정의 중심");
        // 내 기록 점수(즐겨찾기·4점 이상 평가한 관광지와 같은 종류)를 받은 곳. 점수가 오른 이유를 사용자가 알 수 있게 한다.
        if(input.likedKind(place)) tags.add("즐겨찾기·높게 평가한 곳과 비슷한 종류");
        // 고른 여행 분위기와 어울리는 종류(MoodPlaces). 실제 분위기는 확인하지 않았으므로 '어울리는 종류'라고만 적는다.
        String mood=MoodPlaces.matched(place,MoodPlaces.chosen(conditions));
        if(mood!=null) tags.add("고른 분위기("+mood+")와 어울리는 종류");
        if(spareNote!=null) tags.add(spareNote);
        // 취향을 골랐는데 어느 기준에도 해당하지 않고 고른 취향과도 맞지 않으면, 취향에 맞는 후보가 모자라 다른 종류로 채운 곳이다.
        // AI가 순서를 정한 일정에서는 분류 글자와 상관없이 갈 만한 곳으로 고른 것이라 이 안내를 붙이지 않는다.
        else if(tags.isEmpty() && avoidedKind==null && !input.pickedByAi() && !ThemePlaces.placeThemes(conditions.themeNames()).isEmpty()
                && ThemePlaces.matched(place.name(),place.subtype(),conditions.themeNames()).isEmpty())
            tags.add("취향 후보가 모자라 채운 곳");
        return "관광·관람"+(place.subtypeLabel().isEmpty()?"":" · "+place.subtypeLabel())
            +(tags.isEmpty()?"":"\n고른 이유: "+String.join(" · ",tags))
            +(festivalPlace?"\n축제: 여행 기간에 이곳이나 바로 근처에서 "+festival.title()+"("+festival.period()
                +") 행사가 열려요. 정확한 행사 장소와 일정은 출발 전에 확인해 주세요.":"")
            +(place.religiousSite()?"\n종교 시설이라 미사·예불 등 행사 중에는 관람이 제한될 수 있어요. 방문 전 관람 가능 시간을 확인해 주세요.":"")
            // 산 한가운데 대신 탐방로 입구로 오가므로, 이동시간과 머무는 시간의 기준을 알려 준다.
            +TrailEntrances.of(place).map(e->"\n탐방: "+e.name()+"에서 오르내리는 기준(약 "+e.visitMinutes()/60
                +"시간)으로 잡았어요. 입산 통제와 날씨는 출발 전에 확인해 주세요.").orElse("");
    }

    /** 꼬리표에 넣을 짧은 글. max자보다 길면 잘라 '…'을 붙인다. */
    private static String shortText(String text,int max) {
        return text.length()<=max?text:text.substring(0,max)+"…";
    }

    /**
     * 관광지 하나를 넣는다. 점심때가 됐는데 이 관광지를 마치면 너무 늦어지면(예: 12:06~13:36) 점심을 먼저 먹고,
     * 하루의 첫 관광지 전(예: 집에서 출발해 12:40 도착)이면 그 관광지 근처에서 먹는다. 관광을 마쳤을 때 12시가 지났으면 점심을 넣는다.
     * 그렇게 넣은 점심이 식당까지의 이동 때문에 13시 30분 넘어 시작하면 점심을 관광지 앞으로 옮겨 다시 넣는다(2026-11-19).
     * following은 이 관광지 다음에 갈 곳(모르면 null)으로, 점심을 그쪽으로 덜 돌아가는 식당에서 먹기 위해 쓴다.
     * 넣은 뒤에도 남은 점심·숙소 도착까지 하루 종료 시간 안에 끝나는지 미리 확인하고, 들어가지 않으면 예외가 난다.
     */
    private void placeVisit(DayBuilder builder,PlaceCandidate next,PlaceCandidate following,PlaceCandidate stay,String note) {
        var before=builder.mark(); var from=builder.previous;
        // 관광지를 먼저 넣으면 점심이 늦어질 수 있는 때: 점심 전이고 11시 30분이 지났으며 앞 장소가 있다. 빼기 수정안이 그대로 두는 날은 순서를 바꾸지 않는다.
        boolean maySwap=!builder.lunch && from!=null && !builder.time.isBefore(LUNCH_SWAP_FROM) && keptDay(builder.input,builder.day)==null;
        boolean lunchBefore=!builder.lunch && lunchFirst(builder,next);
        visitAndLunch(builder,next,following,note,lunchBefore);
        // 관광 뒤 식당까지 가는 길이 길면 관광을 13시 30분 전에 마쳐도 점심이 늦게 시작한다(2026-11-19 부산 13:51, 제주 13:45).
        // 실제로 넣어 본 점심이 13시 30분 넘어 시작하면 점심을 먼저 먹는 순서로 다시 넣는다. 그 순서가 안 들어가면 처음 순서를 쓴다.
        if(maySwap && !lunchBefore && lunchStart(builder,before.size()).filter(t->t.isAfter(LUNCH_UNTIL)).isPresent()) {
            builder.reset(before);
            try { visitAndLunch(builder,next,following,note,true); }
            catch(RecommendationException error) {
                if(!DAY_FULL_CODES.contains(error.getCode()) && !UNREACHABLE_CODES.contains(error.getCode())) throw error;
                builder.reset(before);
                visitAndLunch(builder,next,following,note,false);
            }
        }
        int moved=checkClosing(builder,next,stay);
        // 그날 첫 관광지와 꼭 가겠다고 고른 곳은 멀어도 넣는다. 그 밖의 곳은 하루 이동이 상한을 넘으면 오늘은 넣지 않는다.
        boolean firstVisit=builder.items.stream().filter(i->"VISIT".equals(i.type())).count()<=1;
        if(moved>DAILY_MOVE_LIMIT && !firstVisit && !builder.chosenPlaces.contains(next.placeId()))
            throw failure("DAY_MOVE_FULL","'"+next.name()+"'"+ReadableText.particle(next.name(),"을")+" 넣으면 하루 이동시간이 "+DAILY_MOVE_LIMIT/60+"시간을 넘어요.");
    }

    /** 관광지 하나와 그 앞뒤 점심을 넣는다. lunchBefore면 점심을 먼저 먹고, 아니면 관광을 마쳤을 때 12시가 지났으면 점심을 넣는다. */
    private void visitAndLunch(DayBuilder builder,PlaceCandidate next,PlaceCandidate following,String note,boolean lunchBefore) {
        if(lunchBefore) eat(builder,builder.previous==null?next:builder.previous,next,false);
        // 체류시간은 사용자가 정한 기본 체류시간을 장소 종류에 맞춰 늘리거나 줄인 값이다(VisitMinutes).
        // 여유 일정에서 바다 취향을 골랐으면 해변은 더 길게 머문다(RelaxedPace).
        builder.visit(next,"VISIT",RelaxedPace.visitMinutes(builder.input.conditions(),next,builder.input.visitMinutes()),note);
        if(!builder.lunch && !builder.time.isBefore(LocalTime.NOON)) eat(builder,next,following,false);
    }

    /** from번째 항목부터 넣은 식사의 시작 시각. 식사를 넣지 않았으면 비어 있다. */
    private static Optional<LocalTime> lunchStart(DayBuilder builder,int from) {
        return builder.items.subList(from,builder.items.size()).stream().filter(i->"MEAL".equals(i.type())).map(Item::start).findFirst();
    }

    /** 점심 뒤에 관광을 이어 가 17시가 지났으면 저녁 식사도 넣어 본다. 시간이 안 되면 저녁 없이 마친다. */
    private void dineIfLate(DayBuilder builder,PlaceCandidate after,PlaceCandidate following,PlaceCandidate stay,boolean dinnerDay,boolean hadLunch) {
        if(!dinnerDay || !hadLunch || builder.dinner || builder.time.isBefore(DINNER_FROM)) return;
        var beforeDinner=builder.mark();
        try { eat(builder,after,following,true); checkClosing(builder,after,stay); }
        catch(RecommendationException error) {
            if(!DAY_FULL_CODES.contains(error.getCode())) throw error;
            builder.reset(beforeDinner);
        }
    }

    /** 일정을 그대로 두는 수정안(빼기·더하기, 식당·숙소만 바꾸기)에서 n일차에 그대로 둘 일정. 다른 초안이면 null이다. */
    private static KeptDay keptDay(Input input,int day) {
        return input.revision()==null?null:input.revision().keptDay(day);
    }

    /** 일정을 그대로 두는 수정안에서 그날 그대로 둘 낮 관광지 중 아직 넣지 않은 곳을 정해 둔 순서대로 돌려준다. 더하기 수정안은 새로 더한 곳도 들어 있다. */
    private static List<PlaceCandidate> keptVisits(Input input,int day,List<PlaceCandidate> remaining) {
        var kept=keptDay(input,day);
        if(kept==null) return List.of();
        return kept.visits().stream().flatMap(id->remaining.stream().filter(p->p.placeId().equals(id))).toList();
    }

    /**
     * 그날 가기로 한 순서(order)에서 기존 관광지를 한 곳만 뺀 순서들. 새로 더한 곳과 꼭 가야 하는 곳(mustVisit)은 빼지 않는다.
     * 먼저 넣어 볼 순서가 앞에 온다: 중심 장소가 아닌 곳을 먼저 빼 보고, 그 안에서는 더한 곳에서 직선거리로 가장 먼 곳을 먼저 빼 본다
     * (더한 곳과 함께 돌기 가장 어려운 곳이다).
     * 뺄 곳마다 순서를 둘 만든다: 정해 둔 순서 그대로, 그리고 더한 곳을 그날 맨 뒤로 옮긴 순서. 더한 곳은 직선거리로 덜 돌아가는 자리에
     * 끼워 두었는데, 실제 길로는 다녀오는 데 오래 걸리는 곳(부산 태종대유원지, 대중교통 65분)이면 중간에 들렀다가 뒤의 곳에 갈 시간이 없다.
     */
    static List<List<PlaceCandidate>> oneLessOrders(List<PlaceCandidate> order,List<PlaceRef> added,Set<Long> mustVisit,
                                                    List<PlaceCandidate> centers,Map<Long,KakaoMapClient.Location> locations) {
        Set<Long> addedIds=new HashSet<>(); added.forEach(p->addedIds.add(p.placeId()));
        var addedPlaces=order.stream().filter(p->addedIds.contains(p.placeId())).toList();
        // 더한 곳(여러 곳이면 가장 가까운 곳)까지의 직선거리.
        java.util.function.ToDoubleFunction<PlaceCandidate> fromAdded=p->addedPlaces.stream()
            .mapToDouble(a->kilometers(locations.get(a.placeId()),locations.get(p.placeId()))).min().orElse(0);
        var droppable=order.stream().filter(p->!mustVisit.contains(p.placeId()))
            .sorted(Comparator.<PlaceCandidate>comparingInt(p->centers.contains(p)?1:0)
                .thenComparing(Comparator.comparingDouble(fromAdded).reversed())).toList();
        var orders=new ArrayList<List<PlaceCandidate>>();
        for(var drop:droppable) {
            var asIs=order.stream().filter(p->!p.equals(drop)).toList();
            orders.add(asIs);
            var addedLast=new ArrayList<>(asIs.stream().filter(p->!addedIds.contains(p.placeId())).toList());
            asIs.stream().filter(p->addedIds.contains(p.placeId())).forEach(addedLast::add);
            if(!addedLast.equals(asIs)) orders.add(addedLast);
        }
        return orders;
    }

    /**
     * 그날 넣은 관광지를 직선거리로 더 짧게 도는 순서(DayRoute). 하루는 시작점(전날 숙소)에서 출발하고, 숙박하는 날은 숙소에서 끝난다.
     * 같은 종류가 바로 이어지는 구간은 두 배로 쳐서, 가까운 곳을 고를 때의 '종류 섞기'(SAME_KIND_FACTOR)와 맞춘다.
     * REORDER_MIN_KM·REORDER_MIN_RATE만큼 짧아지지 않으면 null이다.
     */
    private static List<PlaceCandidate> shorterOrder(List<PlaceCandidate> placed,PlaceCandidate start,PlaceCandidate end,
                                                     Map<Long,KakaoMapClient.Location> locations) {
        if(placed.size()<2) return null;
        java.util.function.ToDoubleBiFunction<PlaceCandidate,PlaceCandidate> leg=(a,b)->{
            double km=kilometers(locations.get(a.placeId()),locations.get(b.placeId()));
            String kind=TripConstraints.kind(a);
            return placed.contains(a) && placed.contains(b) && !kind.isEmpty() && kind.equals(TripConstraints.kind(b))?km*2:km;
        };
        var best=DayRoute.shortest(placed,start,end,leg);
        double before=DayRoute.length(placed,start,end,leg), after=DayRoute.length(best,start,end,leg);
        return before-after>=REORDER_MIN_KM && after<=before*(1-REORDER_MIN_RATE)?best:null;
    }

    /**
     * 정한 순서대로 관광지를 넣어 본다. 점심은 앞뒤 관광지 사이(마지막이면 숙소 쪽)에서 덜 돌아가는 식당을 고른다.
     * 하루 시간·운영시간이 맞지 않거나 갈 수 없는 구간이 있으면 false다(그러면 처음 순서를 그대로 쓴다).
     */
    private boolean placeInOrder(DayBuilder builder,List<PlaceCandidate> order,PlaceCandidate stay,boolean dinnerDay,
                                 java.util.function.Function<PlaceCandidate,String> notes) {
        try {
            for(int i=0;i<order.size();i++) {
                var next=order.get(i);
                var following=i+1<order.size()?order.get(i+1):stay;
                boolean hadLunch=builder.lunch;
                placeVisit(builder,next,following,stay,notes.apply(next));
                dineIfLate(builder,next,following,stay,dinnerDay,hadLunch);
            }
            return true;
        } catch(RecommendationException error) {
            // 처리 시간 초과는 처음 순서로 돌아가도 이어 갈 수 없으므로 그대로 알린다.
            if("SCHEDULE_TIMEOUT".equals(error.getCode())) throw error;
            return false;
        }
    }

    /**
     * 방금 방문한 곳(after)에서 가까운 음식점으로 식사를 넣는다. 다음에 갈 곳(toward)을 알면 그쪽으로 덜 돌아가는 음식점을 고른다.
     * 점심은 12시 전에 도착하면 12시까지 자유시간을 두고, 저녁은 17시 이후에만 넣는다.
     */
    private void eat(DayBuilder builder,PlaceCandidate after,PlaceCandidate toward,boolean dinner) {
        var restaurant=pickRestaurant(builder,after,toward);
        // 다음 장소 방향을 보지 않았다면 다른 곳을 골랐을 때만, 그쪽으로 덜 돌아가는 곳이라 골랐다고 이유에 적는다.
        boolean onTheWay=toward!=null && !toward.equals(after) && !restaurant.equals(pickRestaurant(builder,after,null));
        eatAt(builder,after,dinner,restaurant,onTheWay?toward:null);
    }

    /**
     * after 주변의 음식점. 다음에 갈 곳(toward)을 알면 거리 대신 '들르느라 더 가는 거리'(after → 식당 → toward가 after → toward보다
     * 긴 만큼)로 비교한다. 그 값이 가장 작은 곳에서 MEAL_CHOICE_KM 안쪽은 이동 부담이 비슷하다고 보고, 그중
     * ① 이번 여행에서 아직 먹지 않은 음식 분류 ② 인기 음식점(관광공사 연관 관광지에서 여행자들이 함께 많이 간 곳)
     * ③ 지역 대표 음식이 상호·분류에 들어간 곳 ④ 덜 가는 곳 순서로 고른다.
     * 이미 간 곳은 후보가 모자랄 때만 다시 고른다. 간식·술집·카페는 끼니로 어울리지 않아, 다른 음식점이 하나도 없을 때만 고른다.
     * 푸드코트·구내식당도 다른 음식점이 하나도 없을 때만 고른다.
     */
    private PlaceCandidate pickRestaurant(DayBuilder builder,PlaceCandidate after,PlaceCandidate toward) {
        var choices=builder.input.choices();
        // 수정 요청에서 빼 달라고 한 식당은 쓰지 않는다. 모두 빼면 식사를 넣을 수 없으므로 그때만 다시 쓴다.
        var allowed=builder.input.places().restaurants().stream().filter(p->!choices.avoidRestaurants().contains(p.placeId())).toList();
        var all=allowed.isEmpty()?builder.input.places().restaurants():allowed;
        var meals=all.stream().filter(p->!PlaceCandidate.notForMeals(p.subtype())).toList();
        // 푸드코트·구내식당은 다른 음식점이 있으면 쓰지 않는다.
        var proper=meals.stream().filter(p->!PlaceCandidate.plainMeal(p.name(),p.subtype())).toList();
        var restaurants=!proper.isEmpty()?proper:meals.isEmpty()?all:meals;
        // 일정을 그대로 두는 수정안(관광지 빼기, 식당·숙소만 바꾸기)은 그날 먹기로 했던 식당을 같은 끼니 자리에 쓴다.
        // 빼 달라고 했거나 지금 확인되지 않는 식당의 자리만 새로 고른다. 그때 다른 끼니에 그대로 둘 식당은 고르지 않는다
        // (점심만 바꿨는데 저녁 식당이 점심으로 당겨지지 않게, 2026-11-29).
        var kept=keptDay(builder.input,builder.day);
        Set<Long> keptMeals=new HashSet<>();
        if(kept!=null) {
            builder.input.revision().keptDays().forEach(d->keptMeals.addAll(d.meals()));
            int mealsToday=(int)builder.items.stream().filter(i->"MEAL".equals(i.type())).count();
            if(mealsToday<kept.meals().size()) {
                Long id=kept.meals().get(mealsToday);
                var same=all.stream().filter(p->p.placeId().equals(id)).findFirst();
                if(same.isPresent()) return same.get();
            }
        }
        var fresh=restaurants.stream().filter(p->!builder.usedRestaurants.contains(p.placeId()) && !keptMeals.contains(p.placeId())).toList();
        var from=builder.locations.get(after.placeId());
        var to=toward==null || toward.equals(after)?null:builder.locations.get(toward.placeId());
        // 식당까지 가는 부담(km). 다음에 갈 곳을 모르면 after에서의 직선거리, 알면 들르느라 더 가는 직선거리다.
        java.util.function.ToDoubleFunction<PlaceCandidate> away=p->{
            var at=builder.locations.get(p.placeId());
            return to==null?kilometers(from,at):kilometers(from,at)+kilometers(at,to)-kilometers(from,to);
        };
        // 수정 요청에서 가고 싶다고 한 식당은 아직 가지 않았고 PREFERRED_MEAL_KM 안이면 먼저 쓴다.
        var preferred=all.stream().filter(p->choices.preferRestaurants().contains(p.placeId()) && !builder.usedRestaurants.contains(p.placeId())
                && kilometers(from,builder.locations.get(p.placeId()))<=PREFERRED_MEAL_KM)
            .min(Comparator.comparingDouble(p->distance(from,builder.locations.get(p.placeId()))));
        if(preferred.isPresent()) return preferred.get();
        // 여행 목적의 음식(예: 김밥)이 있으면 그날 아직 그 음식을 먹지 않았을 때 그 음식 음식점을 먼저 쓴다(하루 한 끼, 2026-11-16 결정).
        // 수정 요청 식당과 같은 거리 기준(PREFERRED_MEAL_KM) 안에서 덜 가는 곳이다. 멀면 평소처럼 고른다.
        String food=builder.input.conditions().purposeFood();
        if(!food.isEmpty() && !ateFoodToday(builder,food)) {
            var foodMeal=fresh.stream().filter(p->PlaceCandidateService.servesFood(p.name(),p.subtype(),food)
                    && kilometers(from,builder.locations.get(p.placeId()))<=PREFERRED_MEAL_KM)
                .min(Comparator.comparingDouble(away));
            if(foodMeal.isPresent()) return foodMeal.get();
        }
        var sorted=(fresh.isEmpty()?restaurants:fresh).stream().sorted(order(builder.date,away)).toList();
        var nearest=sorted.getFirst();
        boolean nearestClosed=OperatingHoursValidator.closedOn(nearest.operatingInfo(),builder.date);
        double limit=away.applyAsDouble(nearest)+MEAL_CHOICE_KM;
        var eaten=eatenKinds(builder);
        // sorted가 덜 가는 순서라 min은 우선순위가 같으면 덜 가는 곳을 고른다.
        return sorted.stream()
            .filter(p->OperatingHoursValidator.closedOn(p.operatingInfo(),builder.date)==nearestClosed
                && away.applyAsDouble(p)<=limit)
            .min(Comparator.<PlaceCandidate>comparingInt(p->eaten.contains(p.subtypeLabel())?1:0)
                .thenComparingInt(p->p.popular()?0:1)
                .thenComparingInt(p->regionalFood(builder,p).isPresent()?0:1)).orElse(nearest);
    }

    /** 수정 요청에서 가고 싶다고 한 식당은 식사 직전 장소에서 이 거리(km) 안이면 먼저 고른다. 더 멀면 동선이 크게 꼬이므로 쓰지 않는다. */
    static final double PREFERRED_MEAL_KM=10.0;
    /** 가장 가까운 음식점보다 이 거리(km)까지 더 멀어도, 아직 먹지 않은 음식이나 지역 대표 음식이면 먼저 고른다. */
    static final double MEAL_CHOICE_KM=2.0;
    /** 이보다 먼 음식점은 가까운 후보가 없어 넣었다고 안내한다. */
    static final double FAR_MEAL_KM=10.0;

    /** 오늘 이미 목적 음식(예: 김밥) 음식점에서 먹었는지. 하루 한 끼만 그 음식으로 고르기 위해 본다. */
    private static boolean ateFoodToday(DayBuilder builder,String food) {
        var today=builder.items.stream().filter(i->"MEAL".equals(i.type())).map(Item::placeId).toList();
        return builder.input.places().restaurants().stream()
            .anyMatch(p->today.contains(p.placeId()) && PlaceCandidateService.servesFood(p.name(),p.subtype(),food));
    }

    /** 이번 여행에서 이미 먹은 음식 분류(예: 한식·국수). */
    private static Set<String> eatenKinds(DayBuilder builder) {
        var kinds=new LinkedHashSet<String>();
        builder.input.places().restaurants().stream().filter(p->builder.usedRestaurants.contains(p.placeId()))
            .map(PlaceCandidate::subtypeLabel).filter(k->!k.isEmpty()).forEach(kinds::add);
        return kinds;
    }

    /** 상호나 분류에 들어 있는 지역 대표 음식(예: 부산 "밀면"). 메뉴를 확인한 것은 아니다. */
    private static Optional<String> regionalFood(DayBuilder builder,PlaceCandidate restaurant) {
        String text=restaurant.name()+" "+(restaurant.subtype()==null?"":restaurant.subtype());
        return builder.foods.flatMap(g->g.foods().stream().filter(text::contains).findFirst());
    }

    /** restaurant에서 식사한다. onTheWayTo는 다음에 갈 곳 쪽으로 덜 돌아가는 식당이라 고른 경우 그곳이고, 아니면 null이다. */
    private void eatAt(DayBuilder builder,PlaceCandidate after,boolean dinner,PlaceCandidate restaurant,PlaceCandidate onTheWayTo) {
        boolean fresh=!builder.usedRestaurants.contains(restaurant.placeId());
        var eaten=eatenKinds(builder);
        builder.usedRestaurants.add(restaurant.placeId());
        builder.move(restaurant);
        if(!dinner && builder.time.isBefore(LocalTime.NOON) && !builder.end.isBefore(LocalTime.of(13,0)))
            builder.add("FREE",restaurant,"식사 전 자유시간",(int)Duration.between(builder.time,LocalTime.NOON).toMinutes(),"주변 휴식·자유시간",null,null);
        // 음식 분류와 고른 이유를 짧은 꼬리표로 적는다(SFR-17-01, 2026-10-31부터 꼬리표). 이유는 pickRestaurant가 실제로 쓴 기준
        // (아직 먹지 않은 음식·인기 음식점·지역 대표 음식·다음 장소 방향)만 적고, 거리는 이유가 아니라 위치 정보로 함께 보여 준다.
        // 지역 대표 음식 안내(SFR-17-02)는 끼니마다 반복하지 않고 여행의 첫 식사에만 적는다.
        boolean firstMeal=builder.usedRestaurants.size()==1 && fresh;
        String kind=restaurant.subtypeLabel();
        var reasons=new ArrayList<String>();
        if(builder.input.choices().preferRestaurants().contains(restaurant.placeId())) reasons.add("수정 요청에서 고른 식당");
        String wantedFood=builder.input.conditions().purposeFood();
        if(PlaceCandidateService.servesFood(restaurant.name(),restaurant.subtype(),wantedFood)) reasons.add("고른 음식("+wantedFood+") 음식점");
        if(restaurant.popular()) reasons.add("관광공사 인기 음식점");
        regionalFood(builder,restaurant).ifPresent(food->reasons.add("지역 대표 음식("+food+")"));
        if(fresh && !kind.isEmpty() && !eaten.isEmpty() && !eaten.contains(kind))
            reasons.add("앞 끼니("+String.join("·",eaten)+")와 다른 음식");
        if(onTheWayTo!=null) reasons.add(onTheWayTo.name()+" 가는 길");
        var from=builder.locations.get(after.placeId()); var to=builder.locations.get(restaurant.placeId());
        String where=kilometers(from,to)>FAR_MEAL_KM
            ?after.name()+"에서 직선 약 "+kilometersText(from,to)+" 떨어져 있어요. 더 가까운 곳에 확인된 음식점 후보가 없었어요."
            :after.name()+"에서 직선 약 "+kilometersText(from,to)+"예요.";
        String mealNote=(dinner?"저녁 식사":"식사")
            +(kind.isEmpty()?"":" · "+kind)
            +(reasons.isEmpty()?"":"\n고른 이유: "+String.join(" · ",reasons))
            +"\n위치: "+where
            +(firstMeal?builder.foods.map(g->"\n이 지역 대표 "+(g.snack()?"간식":"음식")+": "+g.joined()+" (음식점마다 메뉴는 달라요)").orElse(""):"")
            // 확인된 음식점이 모자라 이미 들른 곳을 다시 넣었다면 숨기지 않고 알린다.
            +(!fresh?"\n확인된 음식점 후보가 적어 앞에서 들른 곳을 다시 넣었어요. 장소 목록에서 후보를 더 찾은 뒤 다시 만들 수 있어요.":"");
        builder.visit(restaurant,"MEAL",60,mealNote);
        if(dinner) builder.dinner=true; else builder.lunch=true;
    }

    /**
     * 숙박하는 날의 마무리. 숙소에 도착해 쉬었다가 18시 무렵 숙소에서 가까운 음식점에서 저녁을 먹는다.
     * 관광이 늦게 끝나 이미 저녁을 넣었거나, 저녁이 저녁 한도(22시, 더 늦게 정했으면 그 시간)까지 끝나지 않으면 저녁은 넣지 않는다.
     * 숙소 도착과 저녁은 하루 종료 시간(관광을 마치는 시간) 뒤에 올 수 있다.
     */
    private void arriveAndDine(DayBuilder builder,PlaceCandidate stay,String note) {
        // 관광은 하루 종료 시간 안에 마치고, 숙소로 가는 이동부터는 저녁 한도까지 둘 수 있다.
        builder.limit=TripConstraints.eveningLimit(builder.end);
        builder.move(stay);
        PlaceCandidate restaurant=null; int rest=30;
        if(!builder.dinner) {
            // 숙소에서 길찾기가 안 되는 음식점(도로에서 먼 좌표 등)은 건너뛰고 다음으로 가까운 곳을 3곳까지 본다.
            // 모두 안 되면 저녁 없이 숙소 휴식으로 마친다(예전에는 일정 전체가 실패했다).
            PlaceCandidate candidate=null; int toDinner=0; var skipped=new ArrayList<Long>();
            for(int tries=0;tries<3 && candidate==null;tries++) {
                var picked=pickRestaurant(builder,stay,null);
                try { toDinner=builder.travelMinutes(stay,picked); candidate=picked; }
                catch(RecommendationException error) {
                    if(!UNREACHABLE_CODES.contains(error.getCode())) throw error;
                    // 잠시 '이미 쓴 식당'으로 두어 다음 고르기에서 빠지게 한다. 다 고른 뒤 되돌린다.
                    if(builder.usedRestaurants.add(picked.placeId())) skipped.add(picked.placeId());
                }
            }
            skipped.forEach(builder.usedRestaurants::remove);
            if(candidate!=null) {
                var dinnerStart=builder.time.plusMinutes(rest+toDinner);
                if(dinnerStart.isBefore(TripConstraints.STAY_DINNER_AT)) dinnerStart=TripConstraints.STAY_DINNER_AT;
                // 저녁이 자정을 넘기거나 저녁 한도보다 늦게 끝나면 넣지 않는다.
                var dinnerEnd=dinnerStart.plusMinutes(60);
                if(dinnerEnd.isAfter(dinnerStart) && !dinnerEnd.isAfter(builder.limit)) {
                    restaurant=candidate;
                    rest=(int)Duration.between(builder.time,dinnerStart).toMinutes()-toDinner;
                }
            }
        }
        builder.add("STAY",stay,stay.name(),rest,note,null,null);
        if(restaurant==null) return;
        var beforeDinner=builder.mark();
        try { eatAt(builder,stay,true,restaurant,null); }
        catch(RecommendationException error) {
            // 운영시간이 맞지 않거나 길이 없는 등으로 저녁이 들어가지 않으면 숙소 휴식으로 마친다.
            if(!DAY_FULL_CODES.contains(error.getCode()) && !UNREACHABLE_CODES.contains(error.getCode())) throw error;
            builder.reset(beforeDinner);
        }
    }

    /**
     * 지금 상태에서 하루를 마무리(점심이 아직이면 점심, 숙박이면 숙소 도착)해 보고 되돌린다.
     * 종료 시간을 넘거나 운영시간과 맞지 않으면 예외가 나므로, 관광지를 더 넣어도 되는지 판단하는 데 쓴다.
     * 이때 조회한 이동시간은 routes에 남아 실제로 마무리할 때 다시 조회하지 않는다.
     */
    private int checkClosing(DayBuilder builder,PlaceCandidate last,PlaceCandidate stay) {
        var mark=builder.mark();
        try {
            if(!builder.lunch) eat(builder,last,stay,false);
            // 숙소 도착은 하루 종료 시간이 아니라 저녁 한도까지면 된다(arriveAndDine과 같은 규칙).
            if(stay!=null) { builder.limit=TripConstraints.eveningLimit(builder.end); builder.visit(stay,"STAY",30,""); }
            return movedMinutes(builder.items);
        } finally { builder.reset(mark); builder.limit=builder.end; }
    }

    /** 하루 항목에서 장소 사이를 이동만 한 시간(분). 구간마다 더한 여유 10분은 빼고, 집 출발·귀가 이동은 세지 않는다. */
    static int movedMinutes(List<Item> items) {
        int total=0;
        for(var item:items) {
            if(!"TRANSIT".equals(item.type()) || item.placeId()==null) continue;
            // 바로 옆이라 길찾기 없이 넣은 구간(이동시간 없음)은 5분이다.
            total+=item.travelSeconds()==null?5:(item.travelSeconds()+59)/60;
        }
        return total;
    }

    /**
     * 숙박하는 날 숙소 근처에서 저녁을 먹은 뒤 저녁 관광 한 곳(야경·산책·야시장 등)을 넣고 숙소로 돌아온다.
     * 한국관광공사 야간관광 실태조사(2022)에서 많이 한 활동이 야간 산책·식도락·도시야경·야시장이라 그런 분류의 후보만 쓴다.
     * 식당에서 가까운 곳부터 세 곳까지 넣어 보고, 오가는 시간이 길거나 운영시간·저녁 한도와 맞지 않으면 넣지 않는다.
     */
    private boolean addEvening(DayBuilder builder,PlaceCandidate stay,List<Day> days,Map<String,KakaoMapClient.Location> addresses) {
        // 숙소 근처 저녁을 먹은 날만 넣는다. 관광 중에 저녁을 먹었거나 저녁이 들어가지 않은 날은 숙소에서 쉬며 마친다.
        if(builder.items.isEmpty() || !"MEAL".equals(builder.items.getLast().type())) return false;
        Set<Long> visited=new HashSet<>();
        days.forEach(d->d.items().forEach(i->{ if("VISIT".equals(i.type())) visited.add(i.placeId()); }));
        builder.items.forEach(i->{ if("VISIT".equals(i.type())) visited.add(i.placeId()); });
        var from=builder.previous;
        var fromAt=builder.locations.get(from.placeId());
        var choices=new ArrayList<PlaceCandidate>();
        for(var place:builder.input.evening()) {
            if(visited.contains(place.placeId())) continue;
            checkDeadline(builder.deadline);
            try { builder.locations.computeIfAbsent(place.placeId(),id->locate(place,addresses)); choices.add(place); }
            catch(RecommendationException error) { if("SCHEDULE_TIMEOUT".equals(error.getCode())) throw error; }
        }
        // 빼기 수정안은 그날의 저녁 관광을 그대로 둔다. 원래 저녁 관광이 없던 날에 새로 넣지 않는다.
        var kept=keptDay(builder.input,builder.day);
        if(kept!=null) choices.removeIf(p->!p.placeId().equals(kept.evening()));
        // AI가 밤에 둘러보기 좋다고 꼽아 낮 일정에서 뺀 곳(2026-10-31)을 먼저 보고, 그다음 가까운 곳을 본다. 오가는 시간이 길면 다음 후보로 넘어간다.
        var night=Set.copyOf(builder.input.nightPlaceIds());
        // 낮에 이미 간 분류(예: 해변)와 같은 곳은 다른 저녁 후보가 있으면 뒤로 미룬다(2026-11-19, 낮 해변 3곳 뒤 저녁도 해변).
        Set<String> seenToday=new HashSet<>();
        builder.items.stream().filter(i->"VISIT".equals(i.type())).forEach(i->builder.input.attractionsWithReserve().stream()
            .filter(p->p.placeId().equals(i.placeId())).findFirst().ifPresent(p->seenToday.add(scene(p))));
        choices.sort(Comparator.<PlaceCandidate>comparingInt(p->night.contains(p.placeId())?0:1)
            .thenComparingInt(p->!scene(p).isEmpty() && seenToday.contains(scene(p))?1:0)
            .thenComparing(order(builder.date,p->distance(fromAt,builder.locations.get(p.placeId())))));
        for(var place:choices.stream().limit(3).toList()) {
            var mark=builder.mark();
            try {
                int toPlace=builder.travelMinutes(from,place);
                if(toPlace>EVENING_MAX_MOVE || builder.travelMinutes(place,stay)>EVENING_MAX_MOVE) continue;
                // 전망대·케이블카처럼 입장 마감이 있을 수 있는 곳은 그 시간 운영을 확인했거나 AI가 밤 명소로 꼽은 곳만 넣는다(2026-11-19).
                // 확인하지 못한 곳을 시간표에 넣으면 닫힌 곳으로 안내할 수 있다. 빼기 수정안에서 그대로 두는 저녁 관광은 다시 따지지 않는다.
                if(TripConstraints.nightHoursNeeded(place) && !night.contains(place.placeId()) && kept==null) {
                    var arrive=builder.time.plusMinutes(toPlace);
                    if(!OperatingHoursValidator.confirmedOpen(place.operatingInfo(),builder.date,arrive,arrive.plusMinutes(EVENING_MINUTES))) continue;
                }
                builder.visit(place,"VISIT",EVENING_MINUTES,eveningNote(place,from,night.contains(place.placeId())));
                builder.visit(stay,"STAY",RETURN_REST_MINUTES,"저녁 관광 뒤 숙소 복귀·휴식");
                return true;
            } catch(RecommendationException error) {
                if(!DAY_FULL_CODES.contains(error.getCode()) && !UNREACHABLE_CODES.contains(error.getCode())
                    && !"MAP_SAME_LOCATION".equals(error.getCode())) throw error;
                builder.reset(mark);
            }
        }
        return false;
    }

    /**
     * 숙박하는 날이 숙소 근처 저녁 식사로 끝났으면 식당 → 숙소 이동과 숙소 복귀를 넣는다.
     * 예전에는 저녁 관광을 넣은 날만 숙소로 돌아와, 저녁 관광이 없는 날은 일정이 식당에서 끝났다(2026-11-19 실사용 점검, 숙박일 10일 중 6일).
     * 저녁 한도를 넘거나 길을 찾지 못하면 넣지 않고 예전처럼 저녁 식사로 마친다.
     */
    private void returnAfterDinner(DayBuilder builder,PlaceCandidate stay) {
        if(builder.items.isEmpty() || !"MEAL".equals(builder.items.getLast().type())) return;
        var mark=builder.mark();
        try { builder.visit(stay,"STAY",RETURN_REST_MINUTES,"저녁 식사 뒤 숙소 복귀·휴식"); }
        catch(RecommendationException error) {
            if(!DAY_FULL_CODES.contains(error.getCode()) && !UNREACHABLE_CODES.contains(error.getCode())
                && !"MAP_SAME_LOCATION".equals(error.getCode())) throw error;
            builder.reset(mark);
        }
    }

    /** night면 AI가 밤에 둘러보기 좋다고 꼽아 낮 일정 대신 저녁에 넣은 곳이다. AI의 판단이라 그렇다고 밝힌다. */
    private static String eveningNote(PlaceCandidate place,PlaceCandidate from,boolean night) {
        return "저녁 관광"+(place.subtypeLabel().isEmpty()?"":" · "+place.subtypeLabel())
            +(night?"\n고른 이유: AI가 꼽은 밤 명소 · 낮 대신 저녁 식사 뒤"
                :"\n고른 이유: 저녁 산책·야경 · "+from.name()+"에서 가까운 곳")
            +"\n밤에도 둘러볼 수 있는지(개방 시간·조명)는 방문 전 확인해 주세요."
            +(place.religiousSite()?"\n종교 시설이라 행사 중에는 관람이 제한될 수 있어요.":"");
    }

    /**
     * 11시가 지났고, 다음 관광지까지 가서 체류를 마치면 13시 30분을 넘기면 true다.
     * 하루를 11시 넘어 시작해 첫 관광지를 마치면 13시 30분이 넘는 경우(첫날 늦게 도착)도 점심을 먼저 먹는다.
     */
    private boolean lunchFirst(DayBuilder builder,PlaceCandidate next) {
        if(builder.time.isBefore(LUNCH_FROM)) return false;
        int visit=RelaxedPace.visitMinutes(builder.input.conditions(),next,builder.input.visitMinutes());
        if(builder.previous==null) return builder.time.plusMinutes(visit).isAfter(LUNCH_UNTIL);
        var end=builder.time.plusMinutes(builder.travelMinutes(builder.previous,next)+visit);
        return end.isBefore(builder.time) || end.isAfter(LUNCH_UNTIL);
    }

    /** 위치를 확인한 예비 관광지. 위치를 찾지 못한 곳은 예비에서 뺀다. */
    private List<PlaceCandidate> locatedReserve(List<PlaceCandidate> reserve,Map<Long,KakaoMapClient.Location> locations,
                                                Map<String,KakaoMapClient.Location> addresses,Instant deadline) {
        for(var place:List.copyOf(reserve)) {
            if(locations.containsKey(place.placeId())) continue;
            checkDeadline(deadline);
            try { locations.put(place.placeId(),locate(place,addresses)); }
            catch(RecommendationException error) { if("SCHEDULE_TIMEOUT".equals(error.getCode())) throw error; reserve.remove(place); }
        }
        return List.copyOf(reserve);
    }

    /**
     * 남는 시간을 채울 예비 관광지 후보(2026-10-31). 직전 방문지에서 SPARE_MAX_KM 안의 곳을 먼저 쓰고, 그런 곳이 없으면
     * 그날 관광을 마칠 때까지 SPARE_WIDE_LEFT분 넘게 남았을 때만 SPARE_WIDE_KM 안이면서 SPARE_WIDE_MOVE분 안에 갈 수 있는 곳까지 본다.
     * '다른 관광지로 다시 만들기'에서 직전 초안에 넣었던 곳(lastDraft)은 이렇게 찾아도 다른 곳이 없을 때만 쓴다. 없으면 빈 목록이다.
     */
    private List<PlaceCandidate> sparePool(DayBuilder builder,List<PlaceCandidate> candidates,Set<Long> lastDraft) {
        var anchor=builder.previous;
        if(anchor==null) return candidates;
        var fresh=candidates.stream().filter(p->!lastDraft.contains(p.placeId())).toList();
        var at=builder.locations.get(anchor.placeId());
        for(var group:fresh.size()==candidates.size()?List.of(candidates):List.of(fresh,candidates)) {
            var near=group.stream().filter(p->kilometers(at,builder.locations.get(p.placeId()))<=SPARE_MAX_KM).toList();
            if(!near.isEmpty()) return near;
            if(Duration.between(builder.time,builder.end).toMinutes()<SPARE_WIDE_LEFT) continue;
            var wide=group.stream().filter(p->kilometers(at,builder.locations.get(p.placeId()))<=SPARE_WIDE_KM
                && reachableWithin(builder,anchor,p,SPARE_WIDE_MOVE)).toList();
            if(!wide.isEmpty()) return wide;
        }
        return List.of();
    }

    /** from에서 to까지 이동 여유를 포함해 minutes분 안에 갈 수 있는지. 경로가 없거나 2시간을 넘는 곳은 갈 수 없다고 본다. */
    private static boolean reachableWithin(DayBuilder builder,PlaceCandidate from,PlaceCandidate to,int minutes) {
        try { return builder.travelMinutes(from,to)<=minutes; }
        catch(RecommendationException error) {
            if(UNREACHABLE_CODES.contains(error.getCode())) return false;
            throw error;
        }
    }

    /**
     * 남는 시간을 채운 예비 관광지의 꼬리표. 가까운 곳이 없어 조금 먼 곳까지 찾았거나, 직전 초안에 있던 곳을 다시 넣었으면 그 사정을 덧붙인다.
     * visits는 이 곳을 넣기 전 그날 관광지 수로, 하루 상한보다 한 곳 더 넣은 경우를 구분하는 데 쓴다.
     */
    private static String spareNote(Map<Long,KakaoMapClient.Location> locations,PlaceCandidate place,PlaceCandidate anchor,Set<Long> lastDraft,int visits) {
        var note=new StringBuilder(visits>=TripConstraints.MAX_AUTO_DAILY?"시간이 남아 한 곳 더":"시간이 남아 추가");
        if(anchor!=null && kilometers(locations.get(anchor.placeId()),locations.get(place.placeId()))>SPARE_MAX_KM)
            note.append(" · ").append(anchor.name()).append("에서 직선 약 ")
                .append(kilometersText(locations.get(anchor.placeId()),locations.get(place.placeId())));
        if(lastDraft.contains(place.placeId())) note.append(" · 직전 초안에도 있던 곳");
        return note.toString();
    }

    /**
     * 예비 관광지 하나를 꺼내 위치를 확인한다. 남은 관광지·이미 넣은 관광지와 종류가 다른 곳을 먼저 고르고,
     * 직전 초안에 있던 곳(lastDraft)은 다른 예비 관광지가 없을 때만 고른다.
     * 위치를 확인하지 못한 예비 관광지는 건너뛴다. 쓸 수 있는 예비 관광지가 없으면 null이다.
     */
    private PlaceCandidate takeReserve(List<PlaceCandidate> reserve,List<PlaceCandidate> remaining,List<Day> days,DayBuilder today,
                                       Map<Long,KakaoMapClient.Location> locations,Map<String,KakaoMapClient.Location> addresses,Instant deadline,
                                       Set<Long> lastDraft) {
        Set<String> kinds=new HashSet<>();
        remaining.forEach(p->kinds.add(TripConstraints.kind(p)));
        var visits=new ArrayList<Long>();
        days.forEach(d->d.items().forEach(i->{ if("VISIT".equals(i.type())) visits.add(i.placeId()); }));
        today.items.forEach(i->{ if("VISIT".equals(i.type())) visits.add(i.placeId()); });
        today.input.attractionsWithReserve().stream().filter(p->visits.contains(p.placeId())).forEach(p->kinds.add(TripConstraints.kind(p)));
        while(!reserve.isEmpty()) {
            // 그다음은 가치 점수가 높은 곳이고(2026-11-05), 그것도 같으면 예비 관광지 순서에서 앞의 곳을 고른다.
            var pick=reserve.stream().min(Comparator.<PlaceCandidate>comparingInt(p->lastDraft.contains(p.placeId())?1:0)
                .thenComparingInt(p->kinds.contains(TripConstraints.kind(p))?1:0)
                .thenComparingDouble(p->-today.input.valueOf(p))).orElseThrow();
            reserve.remove(pick);
            checkDeadline(deadline);
            try { locations.put(pick.placeId(),locate(pick,addresses)); return pick; }
            catch(RecommendationException error) { if("SCHEDULE_TIMEOUT".equals(error.getCode())) throw error; }
        }
        return null;
    }

    /** 시간이 부족해도 빼면 안 되는 관광지: 필수 방문 장소와 수정안에서 유지·새로 넣은 장소. */
    private static Set<Long> mustVisit(Input input) {
        Set<Long> ids=new HashSet<>();
        if(input.constraints()!=null) ids.addAll(input.constraints().requiredPlaceIds());
        if(input.revision()!=null) {
            // "○○도 넣어 줘"처럼 더하기만 한 수정안은 더한 곳이 먼저이고, 시간이 모자라면 기존 관광지 일부를 뺄 수 있다.
            if(!addOnly(input.revision())) input.revision().kept().forEach(p->ids.add(p.placeId()));
            input.revision().added().forEach(p->ids.add(p.placeId()));
        }
        return ids;
    }
    /** 기존 관광지를 바꾸지 않고 더하기만 한 수정안인지. */
    static boolean addOnly(Revision revision) {
        return revision.replaced().isEmpty() && !revision.added().isEmpty();
    }

    // 카카오 후보는 조회해 둔 좌표를, 그 밖에는 도로명 주소로 좌표를 찾는다. 같은 건물 주소는 한 번만 조회한다.
    // 좌표가 산 한가운데라 길찾기가 안 되는 산(한라산)은 탐방로 입구 좌표를 쓴다(TrailEntrances).
    private KakaoMapClient.Location locate(PlaceCandidate place,Map<String,KakaoMapClient.Location> addresses) {
        if("KAKAO".equals(place.sourceProvider()) && place.longitude()!=null && place.latitude()!=null) {
            if(place.verifiedAt()==null || place.verifiedAt().isBefore(KoreaTime.now().minusHours(24)))
                throw failure("PLACE_STALE","장소 조회 결과가 오래됐어요. 장소 목록에서 다시 조회해 주세요.");
            var checkedAt=place.verifiedAt().atZone(KoreaTime.ZONE).toInstant();
            var entrance=TrailEntrances.of(place);
            if(entrance.isPresent())
                return new KakaoMapClient.Location(entrance.get().address(),entrance.get().longitude(),entrance.get().latitude(),checkedAt);
            return new KakaoMapClient.Location(place.address(),place.longitude(),place.latitude(),checkedAt);
        }
        var matcher=ROAD.matcher(place.address());
        if(!matcher.matches()) throw failure("ADDRESS_REQUIRED","장소의 도로명 주소를 확인해야 해요.");
        return addresses.computeIfAbsent(matcher.group(1),maps::locate);
    }

    /**
     * 숙소 후보를 이번 여행 관광지들과의 평균 직선거리가 짧은 순서로 정렬한다(SFR-05-02·03).
     * 거리가 같으면 후보 목록 순서를 따르고, 가장 가까운 곳과 STAY_CHOICE_KM 안쪽 차이의 인기 숙소는 맨 앞에 둔다.
     * 위치를 확인한 후보가 없으면 null이다.
     */
    static Lodging rankLodging(PlaceCandidateView places,Map<Long,KakaoMapClient.Location> locations) {
        return rankLodging(places,locations,null);
    }

    /**
     * stayTier(숙소 예산대, SFR-03-03)를 골랐으면 그 유형의 숙소를 먼저 두고, 없으면 전체 후보에서 고른다.
     * 예산대는 숙소 유형 기준이며 요금을 비교한 것이 아니다.
     * 여기서 정하는 reason은 고른 기준(예산대·관광공사 인기 숙소)만 담고, 일정이 정해진 뒤 stayReason이 일정 기준 설명을 앞에 붙인다.
     */
    static Lodging rankLodging(PlaceCandidateView places,Map<Long,KakaoMapClient.Location> locations,String stayTier) {
        var ranked=rankByDistance(places,locations);
        if(ranked==null || stayTier==null) return ranked;
        var tier=BudgetGuide.StayTier.valueOf(stayTier);
        Set<Long> matching=new HashSet<>();
        for(var stay:places.accommodations())
            if(BudgetGuide.StayTier.of(stay.subtype(),stay.name()).filter(tier::equals).isPresent()) matching.add(stay.placeId());
        // 전체 순위를 다시 계산하지 않고, 같은 거리 순서 안에서 예산대에 맞는 숙소를 앞으로 옮긴다.
        var all=rankByDistance(places,locations,Integer.MAX_VALUE);
        var preferred=all.stream().filter(o->matching.contains(o.placeId())).toList();
        if(preferred.isEmpty())
            return new Lodging(ranked.chosenPlaceId(),("고른 숙소 예산대("+tier.getLabel()+")의 숙소가 후보에 없어 전체 후보에서 골랐어요. "+ranked.reason()).strip(),ranked.options());
        var popular=popularStays(places);
        List<StayOption> ordered=new ArrayList<>(popularFirst(preferred,popular));
        all.stream().filter(o->!matching.contains(o.placeId())).forEach(ordered::add);
        var best=ordered.getFirst();
        String reason="고른 숙소 예산대("+tier.getLabel()+")의 숙소예요."+(popular.contains(best.placeId())?" "+POPULAR_STAY:"");
        return new Lodging(best.placeId(),reason,ordered.subList(0,Math.min(3,ordered.size())));
    }

    /** 가장 가까운 숙소보다 관광지들과의 평균 직선거리가 이만큼(km)까지 더 멀어도, 관광공사 인기 숙소면 먼저 고른다(음식점 MEAL_CHOICE_KM와 같은 방식). */
    static final double STAY_CHOICE_KM=2.0;
    static final String POPULAR_STAY="관광공사 연관 관광지 정보에서 이 지역 여행자들이 많이 찾은 숙소예요.";

    /** 관광공사 연관 관광지 정보로 확인한 인기 숙소 ID. */
    private static Set<Long> popularStays(PlaceCandidateView places) {
        Set<Long> ids=new HashSet<>();
        places.accommodations().stream().filter(PlaceCandidate::popular).forEach(p->ids.add(p.placeId()));
        return ids;
    }

    /** 가까운 순서(ordered)에서 가장 가까운 곳보다 STAY_CHOICE_KM 안쪽에 인기 숙소가 있으면 그중 가장 가까운 곳을 맨 앞으로 옮긴다. */
    static List<StayOption> popularFirst(List<StayOption> ordered,Set<Long> popular) {
        if(ordered.isEmpty()) return ordered;
        double limit=ordered.getFirst().averageKilometers()+STAY_CHOICE_KM;
        var pick=ordered.stream().filter(o->popular.contains(o.placeId()) && o.averageKilometers()<=limit).findFirst();
        if(pick.isEmpty()) return ordered;
        var result=new ArrayList<StayOption>(); result.add(pick.get());
        ordered.stream().filter(o->!o.equals(pick.get())).forEach(result::add);
        return result;
    }

    private static List<StayOption> rankByDistance(PlaceCandidateView places,Map<Long,KakaoMapClient.Location> locations,int limit) {
        List<StayOption> options=new ArrayList<>();
        for(var stay:places.accommodations()) {
            var at=locations.get(stay.placeId());
            if(at==null) continue;
            double total=0;
            for(var attraction:places.attractions()) total+=kilometers(at,locations.get(attraction.placeId()));
            double average=Math.round(total/places.attractions().size()*10)/10.0;
            options.add(new StayOption(stay.placeId(),stay.name(),stay.subtype(),stay.address(),average,stay.sourceUrl(),stay.mapSearchUrl()));
        }
        options.sort(Comparator.comparingDouble(StayOption::averageKilometers));
        return options.subList(0,Math.min(limit,options.size()));
    }

    // 예산대를 고르지 않았을 때: 가까운 순서에서 가까운 인기 숙소가 있으면 그곳, 없으면 첫 숙소를 쓴다. 위치를 확인한 후보가 없으면 null이다.
    private static Lodging rankByDistance(PlaceCandidateView places,Map<Long,KakaoMapClient.Location> locations) {
        var popular=popularStays(places);
        var options=popularFirst(rankByDistance(places,locations,Integer.MAX_VALUE),popular);
        if(options.isEmpty()) return null;
        var best=options.getFirst();
        String reason=popular.contains(best.placeId())?POPULAR_STAY:options.size()==1?"확인된 숙소 후보가 1곳이에요.":"";
        return new Lodging(best.placeId(),reason,options.subList(0,Math.min(3,options.size())));
    }

    /**
     * 숙소를 고른 이유를 일정 기준으로 적는다(2026-10-31). 관광지들과의 평균 직선거리만으로는 여행자에게 의미가 약해,
     * 날마다 마지막 장소에서 숙소까지와 숙소에서 다음 날 첫 관광지까지 걸리는 시간, 저녁 식당까지의 거리를 적고
     * 고른 기준(basis: 수정 요청·예산대·관광공사 인기 숙소)을 덧붙인다. 일정에서 시간을 읽지 못하면 평균 직선거리를 쓴다.
     */
    static String stayReason(List<Day> days,PlaceCandidate hotel,StayOption chosen,String basis,KakaoMapClient.Transport transport,
                             Map<Long,KakaoMapClient.Location> locations) {
        String by=transport==KakaoMapClient.Transport.CAR?"차로":"대중교통으로";
        int nights=0, maxIn=0, maxOut=0; String first=null, dinner=null;
        for(int d=0;d+1<days.size();d++) {
            // 숙소로 가는 이동과 다음 날 숙소에서 나서는 이동이 모두 이동시간을 확인한 구간인 밤만 센다.
            var items=days.get(d).items(); int stayAt=stayIndex(items); var next=days.get(d+1).items();
            if(stayAt<2 || !timedMove(items.get(stayAt-1)) || next.size()<2 || !timedMove(next.getFirst())) continue;
            var in=items.get(stayAt-1); var out=next.getFirst();
            if(nights==0) {
                first=(d+1)+"일차 마지막 장소("+items.get(stayAt-2).name()+")에서 "+travelText(in,by)
                    +", 숙소에서 "+(d+2)+"일차 첫 장소("+next.get(1).name()+")까지 "+travelText(out,by)+"이에요.";
                // 숙소 도착 뒤 저녁 식사를 넣었으면 그 식당까지의 거리도 적는다.
                var meal=items.subList(stayAt+1,items.size()).stream().filter(i->"MEAL".equals(i.type())).findFirst();
                if(meal.isPresent() && locations.containsKey(meal.get().placeId()))
                    dinner="저녁 식당("+meal.get().name()+")까지 직선 약 "+kilometersText(locations.get(hotel.placeId()),locations.get(meal.get().placeId()))+"예요.";
            }
            nights++; maxIn=Math.max(maxIn,(in.travelSeconds()+59)/60); maxOut=Math.max(maxOut,(out.travelSeconds()+59)/60);
        }
        String where=nights==0?"방문할 관광지들과 평균 직선 약 "+chosen.averageKilometers()+"km 떨어져 있어요."
            :nights==1?first
            :"날마다 마지막 장소에서 숙소까지 최대 약 "+ReadableText.duration(maxIn)+", 숙소에서 다음 날 첫 장소까지 최대 약 "+ReadableText.duration(maxOut)+" 걸려요.";
        // 저녁 식당은 밤마다 달라 하룻밤일 때만 적는다.
        return String.join(" ",java.util.stream.Stream.of(where,nights==1?dinner:null,basis).filter(t->t!=null && !t.isBlank()).toList());
    }

    /** 길찾기나 직선거리 추정으로 이동시간을 정한 이동 항목인지. 같은 주소 안 이동(5분 여유)과 집 출발·귀가는 빼고 본다. */
    private static boolean timedMove(Item item) {
        return "TRANSIT".equals(item.type()) && item.placeId()!=null && item.travelSeconds()!=null;
    }

    /** 이동 항목의 이동 방법과 시간. 가까워 도보로 어림한 구간은 '걸어서', 직선거리로 어림한 구간은 '(추정)'을 붙인다. */
    private static String travelText(Item move,String by) {
        String note=move.note()==null?"":move.note();
        return (note.startsWith(WALK_NOTE_PREFIX)?"걸어서":by)+" 약 "+(move.travelSeconds()+59)/60+"분"
            +(note.startsWith(ESTIMATE_NOTE_PREFIX)?"(추정)":"");
    }

    public void checkInput(Input input) {
        var c=input.conditions(); var p=input.places();
        if(c.durationDays()==null || c.durationDays()<1 || c.durationDays()>7)
            throw failure("PERIOD_REQUIRED","여행 조건에서 1~7일의 기간을 먼저 확정해 주세요.");
        if(c.durationDays()>p.attractions().size() || p.attractions().isEmpty() || p.attractions().size()>TripConstraints.MAX_TOTAL)
            throw failure("INSUFFICIENT_PLACES","현재 관광지 후보로 이 기간을 채울 수 없어요. 여행 기간을 줄이거나 다른 지역을 선택해 주세요.");
        if(input.start()==null || input.end()==null || input.start().getSecond()!=0 || input.end().getSecond()!=0
            || input.start().isBefore(LocalTime.of(8,0)) || input.end().isAfter(LocalTime.of(21,0))
            || Duration.between(input.start(),input.end()).toMinutes()<240 || input.transport()==null
            || input.visitMinutes()<30 || input.visitMinutes()>180)
            throw failure("INVALID_HOURS","하루 시간은 08:00~21:00 사이 4시간 이상, 관광지 체류는 30~180분으로 정해 주세요.");
        if(c.durationDays()>1 && c.accommodationNeeded()==null)
            throw failure("ACCOMMODATION_REQUIRED","여행 조건에서 숙박 필요 여부를 먼저 확정해 주세요.");
        if(p.restaurants().isEmpty() || (p.accommodationNeeded() && p.accommodations().isEmpty()))
            throw failure("INSUFFICIENT_PLACES","식사 또는 숙소 후보가 부족해요. 다른 지역을 선택해 주세요.");
        if(c.endDate()!=null && c.startDate()!=null && !c.endDate().equals(c.startDate().plusDays(c.durationDays()-1)))
            throw failure("INVALID_PERIOD","여행 날짜와 기간을 다시 확인해 주세요.");
        checkHome(input);
    }

    /** 집에서 오가는 시간을 빼고도 첫날·마지막 날 관광 시간이 남는지 본다. 당일치기는 4시간, 여러 날이면 첫날·마지막 날 각 2시간 이상이다. */
    private static void checkHome(Input input) {
        var home=input.home();
        if(home==null) return;
        if(home.departAt()==null || home.arriveBy()==null || home.minutes()<1 || home.minutes()>600 || home.returnMinutes()<1 || home.returnMinutes()>600
                || home.origin()==null || home.origin().isBlank() || home.origin().length()>40 || home.returnPlace().length()>40 || home.basis()==null)
            throw failure("HOME_REQUIRED","집 출발 시각·귀가 시각과 여행지까지의 이동시간을 다시 확인해 주세요.");
        int days=input.conditions().durationDays();
        long first=Duration.between(input.dayStart(1),input.dayEnd(1)).toMinutes();
        long last=Duration.between(input.dayStart(days),input.dayEnd(days)).toMinutes();
        if(!input.dayStart(1).isBefore(input.dayEnd(1)) || !input.dayStart(days).isBefore(input.dayEnd(days)))
            first=last=0;
        if(days==1 && first<240)
            throw failure("HOME_HOURS","집에서 오가는 시간(가는 길 약 "+ReadableText.duration(home.minutes())+", 오는 길 약 "+ReadableText.duration(home.returnMinutes())+")을 빼면 여행지에서 보낼 시간이 4시간보다 짧아요("
                +input.dayStart(1)+"~"+input.dayEnd(1)+"). 집 출발을 앞당기거나 귀가 시각을 늦춰 주세요.");
        if(days>1 && first<120)
            throw failure("HOME_HOURS","첫날 여행지 도착("+input.dayStart(1)+") 뒤 관광을 마칠 시간("+input.dayEnd(1)+")까지 2시간이 안 돼요. 집 출발을 앞당기거나 하루 종료 시간을 늦춰 주세요.");
        if(days>1 && last<120)
            throw failure("HOME_HOURS","마지막 날 "+home.arriveBy()+"까지 집에 도착하려면 "+input.dayEnd(days)+"에 여행지를 떠나야 해서 관광할 시간이 2시간이 안 돼요. 귀가 시각을 늦춰 주세요.");
    }

    // 저장 직전에도 기간·장소·중복·겹침·이동시간과 AI 보조 안내를 검사한다.
    public void validate(Input input,Result result) {
        checkInput(input);
        if(result.days().size()!=input.conditions().durationDays() || result.transport()!=input.transport()) throw invalid();
        checkAssist(result);
        Set<Long> expected=new HashSet<>(); input.places().attractions().forEach(p->expected.add(p.placeId()));
        // 수정안은 유지한 관광지와 새 관광지가 모두 배치 대상에 있어야 한다. 유지 장소를 빼거나 바꾼 결과는 받지 않는다.
        if(input.revision()!=null && (input.revision().kept().isEmpty()
                || !expected.containsAll(input.revision().kept().stream().map(PlaceRef::placeId).toList())
                || !expected.containsAll(input.revision().added().stream().map(PlaceRef::placeId).toList()))) throw invalid();
        // 필수 방문 장소는 배치 대상에 모두 있어야 한다(SFR-02-07).
        var constraints=input.constraints();
        if(constraints!=null && !expected.containsAll(constraints.requiredPlaceIds())) throw invalid();
        Set<Long> seen=new HashSet<>(); Set<Long> allowed=new HashSet<>(expected);
        // 예비 관광지는 빠진 자리를 채울 때만 방문으로 들어간다.
        Set<Long> reserveIds=new HashSet<>(); input.reserve().forEach(p->reserveIds.add(p.placeId()));
        allowed.addAll(reserveIds);
        input.places().restaurants().forEach(p->allowed.add(p.placeId()));
        input.places().accommodations().forEach(p->allowed.add(p.placeId()));
        // 저녁 관광 후보는 숙박하는 날 숙소 도착 뒤에만 방문으로 들어간다.
        Set<Long> eveningIds=new HashSet<>(); input.evening().forEach(p->eveningIds.add(p.placeId()));
        allowed.addAll(eveningIds);
        // 숙소는 첫 후보로 고정하지 않고 동선에 맞춰 고르므로, 첫날 마지막 숙소를 기준으로 모든 날이 같은 숙소인지 본다.
        Long hotelId=null;
        if(input.places().accommodationNeeded() && result.days().size()>1) {
            var firstDay=result.days().getFirst().items();
            int stayAt=stayIndex(firstDay);
            if(stayAt<0) throw invalid();
            hotelId=firstDay.get(stayAt).placeId();
            if(result.lodging()!=null && !hotelId.equals(result.lodging().chosenPlaceId())) throw invalid();
            // 수정 요청으로 숙소를 정했으면 그 숙소여야 한다(위치를 확인하지 못한 경우만 다른 숙소가 될 수 있다).
            var chosenStay=input.choices().stayPlaceId();
            if(chosenStay!=null && !chosenStay.equals(hotelId) && result.lodging()!=null && result.lodging().options().stream().anyMatch(o->o.placeId().equals(chosenStay)))
                throw invalid();
        }
        int dayNumber=0;
        for(var day:result.days()) {
            if(day.number()!=++dayNumber || day.items().isEmpty()) throw invalid();
            LocalDate date=input.conditions().startDate()==null?null:input.conditions().startDate().plusDays(dayNumber-1);
            if(!Objects.equals(date,day.date())) throw invalid();
            LocalTime end=input.dayStart(dayNumber), dayEnd=input.dayEnd(dayNumber);
            Long previous=dayNumber>1?hotelId:null;
            Long transferDestination=null; boolean transferred=false; int meals=0, visits=0, eveningVisits=0;
            boolean stayDay=input.places().accommodationNeeded() && dayNumber<result.days().size();
            boolean lastDay=dayNumber==result.days().size();
            var items=new ArrayList<>(day.items());
            // 집 이동(첫날 맨 앞, 마지막 날 맨 뒤)은 장소 없는 이동 항목이다. 시각만 확인하고 장소 순서 검사에서는 뺀다.
            if(input.home()!=null && dayNumber==1) {
                var leg=items.isEmpty()?null:items.removeFirst();
                if(leg==null || !homeLeg(leg) || !leg.start().equals(input.home().departAt()) || !leg.end().equals(end)) throw invalid();
            }
            if(input.home()!=null && lastDay) {
                var leg=items.isEmpty()?null:items.removeLast();
                if(leg==null || !homeLeg(leg) || leg.start().isAfter(dayEnd) || leg.end().isAfter(input.home().arriveBy())
                    || Duration.between(leg.start(),leg.end()).toMinutes()!=input.home().returnMinutes()+HomeTrip.SPARE_MINUTES) throw invalid();
            }
            if(items.isEmpty()) throw invalid();
            // 숙박하는 날은 숙소로 가는 이동부터 저녁 한도(22시)를 쓴다. 관광은 그날 관광을 마치는 시각 안이어야 한다.
            int stayAt=stayDay?stayIndex(items):-1;
            int eveningFrom=eveningFrom(items,stayAt);
            int index=0;
            for(var item:items) {
                boolean evening=stayAt>=0 && index>=eveningFrom;
                LocalTime limit=evening?TripConstraints.eveningLimit(dayEnd):dayEnd;
                boolean afterStay=stayAt>=0 && index>stayAt;
                index++;
                if(item.start()==null || item.end()==null || !item.start().equals(end) || !item.end().isAfter(item.start())
                        || item.end().isAfter(limit) || item.placeId()==null || !allowed.contains(item.placeId())) throw invalid();
                long minutes=Duration.between(item.start(),item.end()).toMinutes();
                if("TRANSIT".equals(item.type())) {
                    if(transferred || (previous!=null && previous.equals(item.placeId()))) throw invalid();
                    // 조회 시각이 없는 이동은 길찾기에 연결하지 못해 직선거리로 추정한 구간만 허용한다.
                    if(item.travelSeconds()!=null && (item.travelSeconds()<=0 || item.travelSeconds()>7200
                            || minutes!=(item.travelSeconds()+59)/60+10 || (item.checkedAt()==null && !estimated(item)))) throw invalid();
                    if(item.travelSeconds()==null && minutes!=5) throw invalid();
                    transferred=true; transferDestination=item.placeId();
                } else {
                    if(previous!=null && !previous.equals(item.placeId()) && !transferred) throw invalid();
                    if(transferred && !item.placeId().equals(transferDestination)) throw invalid();
                    previous=item.placeId(); transferred=false;
                    switch(item.type()) {
                        case "VISIT" -> {
                            // 숙소 도착 뒤의 방문은 저녁 관광이다. 저녁 관광 후보에서만, 정해진 시간만큼 들른다.
                            if(afterStay) { if(!eveningIds.contains(item.placeId()) || !seen.add(item.placeId()) || minutes!=EVENING_MINUTES) throw invalid(); eveningVisits++; }
                            else {
                                if(!(expected.contains(item.placeId()) || reserveIds.contains(item.placeId())) || !seen.add(item.placeId())) throw invalid();
                                // 낮 관광은 그 장소 종류의 체류시간만큼 머문다(VisitMinutes, 일정을 만들 때와 같은 계산).
                                var visited=input.attractionsWithReserve().stream().filter(p->p.placeId().equals(item.placeId())).findFirst().orElseThrow(ItineraryGenerator::invalid);
                                if(minutes!=RelaxedPace.visitMinutes(input.conditions(),visited,input.visitMinutes())) throw invalid();
                                visits++;
                            }
                        }
                        case "MEAL" -> {
                            if(input.places().restaurants().stream().noneMatch(p->p.placeId().equals(item.placeId()))) throw invalid();
                            // 빼 달라고 한 식당은 다른 식당 후보가 하나라도 있으면 쓰지 않는다.
                            if(input.choices().avoidRestaurants().contains(item.placeId())
                                && input.places().restaurants().stream().anyMatch(p->!input.choices().avoidRestaurants().contains(p.placeId()))) throw invalid();
                            meals++;
                        }
                        case "STAY" -> { if(input.places().accommodations().stream().noneMatch(p->p.placeId().equals(item.placeId()))
                            || (hotelId!=null && !hotelId.equals(item.placeId()))) throw invalid(); }
                        case "FREE" -> { }
                        default -> throw invalid();
                    }
                    if(Set.of("VISIT","MEAL","STAY").contains(item.type())) {
                        var pool=new ArrayList<>(input.attractionsWithReserve()); pool.addAll(input.places().restaurants()); pool.addAll(input.places().accommodations());
                        var place=pool.stream().filter(p->p.placeId().equals(item.placeId())).findFirst().orElseThrow(ItineraryGenerator::invalid);
                        OperatingHoursValidator.check(place.name(),place.operatingInfo(),date,item.start(),item.end());
                    }
                }
                end=item.end();
            }
            // 식사는 하루 점심 1번, 종료 시간이 늦은 날이나 숙박하는 날은 저녁까지 최대 2번이다.
            // 관광을 오후 2시 이후에 시작하는 날은 점심이 없어 식사가 0번일 수 있다.
            boolean noLunchDay=!input.dayStart(dayNumber).isBefore(NO_LUNCH_FROM);
            if(meals<(noLunchDay?0:1) || meals>(TripConstraints.includesDinner(dayEnd) || stayDay?2:1) || visits==0 || transferred) throw invalid();
            // 하루 방문 수는 저녁 관광까지 센다. 정한 수를 넘으면 안 되고, 필수 조건이면 매일 그 수를 지켜야 한다.
            if(constraints!=null && constraints.dailyVisits()!=null && visits+eveningVisits>constraints.dailyVisits()) throw invalid();
            if(constraints!=null && constraints.dailyVisitsRequired() && visits+eveningVisits!=constraints.dailyVisits()) throw invalid();
            // 숙박하는 날은 숙소 도착이 있어야 하고, 그 뒤에는 숙소 근처 저녁과 숙소 복귀, 저녁 관광 한 곳(다녀와 숙소 복귀)만 올 수 있다.
            if(stayDay && (stayAt<0 || !Objects.equals(hotelId,items.get(stayAt).placeId())
                    || !afterStayIsEveningOnly(items,stayAt))) throw invalid();
        }
        // 배치하지 못한 관광지는 결과의 skipped와 정확히 같아야 하고, 필수·유지 장소는 빠지면 안 된다.
        // 고른 관광지 중 넣지 못한 곳은 모두 skipped에 있어야 하고, skipped에는 방문하지 않은 관광지(예비 포함)만 있어야 한다.
        Set<Long> skipped=new HashSet<>(); result.skipped().forEach(p->skipped.add(p.placeId()));
        Set<Long> missing=new HashSet<>(expected); missing.removeAll(seen);
        Set<Long> notVisited=new HashSet<>(expected); notVisited.addAll(reserveIds); notVisited.removeAll(seen);
        // 저녁 관광으로 들른 곳이 고른 관광지나 예비 관광지와 겹치면 방문한 것으로 본다(seen에 이미 들어 있다).
        if(!skipped.containsAll(missing) || !notVisited.containsAll(skipped) || skipped.stream().anyMatch(mustVisit(input)::contains)) throw invalid();
    }

    /** 일정 조건의 중심 장소 중 배치 대상에 있는 곳. 여행 일수만큼만 쓴다(수정안에서 바꾼 중심 장소는 빠진다). */
    private static List<PlaceCandidate> centerPlaces(Input input,int dayCount) {
        if(input.constraints()==null) return List.of();
        return input.constraints().centerPlaceIds().stream()
            .map(id->input.places().attractions().stream().filter(p->p.placeId().equals(id)).findFirst().orElse(null))
            .filter(Objects::nonNull).limit(dayCount).toList();
    }

    /**
     * 이 일정에서 '같은 날 함께 들를 곳'으로 보는 직선거리(km). 기본은 SAME_DAY_CENTER_KM이고, 고른 관광지가 넓게 퍼져 있으면
     * 가장 먼 두 관광지 사이 거리의 SAME_DAY_SPAN_RATE만큼으로 넓힌다(SAME_DAY_MAX_KM까지).
     * 예) 관광지가 19km에 걸친 부산 일정은 약 2.9km, 13km보다 좁게 모인 일정은 전처럼 2km다.
     */
    static double sameDayKm(List<PlaceCandidate> attractions,Map<Long,KakaoMapClient.Location> locations) {
        double span=0;
        for(var a:attractions) for(var b:attractions)
            span=Math.max(span,kilometers(locations.get(a.placeId()),locations.get(b.placeId())));
        return Math.min(SAME_DAY_MAX_KM,Math.max(SAME_DAY_CENTER_KM,span*SAME_DAY_SPAN_RATE));
    }

    /**
     * 중심 장소 중 앞에서 이미 날을 받은 곳과 sameDayKm 안에 있는 곳은 따로 날을 주지 않는다.
     * 그런 곳은 일반 관광지로 남아 가장 가까운 중심 장소의 날에 먼저 들어간다.
     */
    private static List<PlaceCandidate> separateCenters(List<PlaceCandidate> centers,Map<Long,KakaoMapClient.Location> locations,double sameDayKm) {
        var kept=new ArrayList<PlaceCandidate>();
        for(var center:centers)
            if(kept.stream().noneMatch(k->kilometers(locations.get(k.placeId()),locations.get(center.placeId()))<sameDayKm))
                kept.add(center);
        return kept;
    }

    /**
     * 날마다 관광지를 묶는 기준점. 중심 장소가 1일차부터 차례로 기준점이고, 중심 장소가 없는 날에는 앞의 기준점들과
     * sameDayKm 넘게 떨어진 필수 방문 장소를 기준점으로 둔다. 관광지는 가장 가까운 기준점의 날에 먼저 들어간다.
     * 필수 장소 기준점은 날을 나누는 데만 쓰고, 중심 장소처럼 그날의 첫 관광지로 고정하지는 않는다.
     */
    private static List<PlaceCandidate> dayAnchors(List<PlaceCandidate> centers,List<PlaceCandidate> attractions,Constraints constraints,
                                                   Map<Long,KakaoMapClient.Location> locations,int dayCount,double sameDayKm) {
        var anchors=new ArrayList<>(centers);
        if(constraints==null) return anchors;
        for(var place:attractions) {
            if(anchors.size()>=dayCount) break;
            if(constraints.requiredPlaceIds().contains(place.placeId()) && anchors.stream()
                    .noneMatch(a->kilometers(locations.get(a.placeId()),locations.get(place.placeId()))<sameDayKm))
                anchors.add(place);
        }
        return anchors;
    }

    /** 하루 항목 중 첫 숙소 도착의 위치. 없으면 -1이다. 저녁 관광 뒤 숙소 복귀는 두 번째 숙소 항목이다. */
    static int stayIndex(List<Item> items) {
        for(int i=0;i<items.size();i++) if("STAY".equals(items.get(i).type())) return i;
        return -1;
    }

    /** 저녁 한도를 쓰기 시작하는 항목 위치: 숙소 도착 바로 앞의 이동(없으면 숙소 도착)이다. 숙소 도착이 없으면 -1이다. */
    static int eveningFrom(List<Item> items,int stayAt) {
        if(stayAt<0) return -1;
        return stayAt>0 && "TRANSIT".equals(items.get(stayAt-1).type())?stayAt-1:stayAt;
    }

    /** 카카오 길찾기 대신 직선거리로 추정한 장소 사이 이동 항목인지 본다(조회 시각 없음). */
    static boolean estimated(Item item) {
        return "TRANSIT".equals(item.type()) && item.placeId()!=null && item.checkedAt()==null
            && item.note()!=null && item.note().startsWith(ESTIMATE_NOTE_PREFIX);
    }

    /** 첫날 집 출발·마지막 날 귀가 이동 항목(장소 없음)인지 본다. */
    static boolean homeLeg(Item item) {
        return "TRANSIT".equals(item.type()) && item.placeId()==null && item.start()!=null && item.end()!=null && item.end().isAfter(item.start());
    }

    /**
     * 숙소 도착 뒤에는 이동을 빼고 [저녁 식사] 다음 [숙소 복귀] 또는 [저녁 관광 → 숙소 복귀]만 올 수 있다(없어도 된다).
     * 저녁 관광은 숙소 근처에서 저녁을 먹은 날에만 넣는다. 저녁 식사로 끝나는 날은 예전 초안과 복귀를 넣지 못한 날이다.
     */
    static boolean afterStayIsEveningOnly(List<Item> items,int stayAt) {
        var after=items.subList(stayAt+1,items.size());
        if(!after.isEmpty() && "TRANSIT".equals(after.getLast().type())) return false;
        var kinds=after.stream().map(Item::type).filter(t->!"TRANSIT".equals(t)).toList();
        return kinds.isEmpty() || kinds.equals(List.of("MEAL")) || kinds.equals(List.of("MEAL","STAY"))
            || kinds.equals(List.of("MEAL","VISIT","STAY"));
    }

    /**
     * 일정 하나를 만드는 동안 조회한 구간 이동시간. 같은 구간은 다시 조회하지 않는다.
     * mapDown은 카카오 길찾기가 한 번 안 된 뒤라는 뜻이다. 남은 구간도 실패할 가능성이 커서 다시 부르지 않고 직선거리로 추정한다
     * (응답 시간 초과면 구간마다 8초씩 기다리다 일정 처리 시간을 넘길 수 있다).
     */
    private static final class RouteBook {
        final Map<String,KakaoMapClient.TravelTime> times=new HashMap<>();
        boolean mapDown;
    }

    /**
     * 카카오 길찾기를 쓸 수 없을 때의 구간 이동 추정. 직선거리에 돌아가는 길 40%를 더해 자동차 시속 30km, 대중교통 시속 15km(기다림 포함)로
     * 계산한다. 실제 경로를 조회한 값이 아니라 조회 시각(checkedAt)은 비워 두고, 메모에 추정임을 적는다.
     */
    static KakaoMapClient.TravelTime straightEstimate(KakaoMapClient.Location a,KakaoMapClient.Location b,KakaoMapClient.Transport transport) {
        double km=kilometers(a,b)*DETOUR;
        int seconds=Math.max(60,(int)Math.ceil(km/(transport==KakaoMapClient.Transport.CAR?CAR_KMH:TRANSIT_KMH)*3600));
        return new KakaoMapClient.TravelTime(transport,seconds,Math.max(1,(int)Math.ceil(km*1000)),null,null,false);
    }

    private class DayBuilder {
        final Input input; final Map<Long,KakaoMapClient.Location> locations;
        final RouteBook routes; final Instant deadline;
        final List<Item> items=new ArrayList<>(); LocalTime time; PlaceCandidate previous; boolean lunch, dinner;
        /** 항목이 끝나야 하는 시각. 보통은 그날 관광을 마치는 시각(end)이고, 숙박하는 날 숙소로 가는 이동부터는 저녁 한도(22시)다. */
        LocalTime limit;
        /** 그날 관광을 마치는 시각. 마지막 날 귀가 시각을 정했으면 집에 제때 도착하도록 앞당겨진다. */
        final LocalTime end;
        final int day; final LocalDate date; final Set<Long> usedRestaurants; final Optional<RegionalFoods.Guide> foods;
        /** 사용자가 꼭 가겠다고 고른 곳(필수·수정안에서 유지한 곳). 배를 타는 구간이어도, 하루 이동 상한을 넘어도 넣는다. */
        final Set<Long> chosenPlaces;
        DayBuilder(Input input,Map<Long,KakaoMapClient.Location> locations,RouteBook routes,Instant deadline,
                   PlaceCandidate previous,int day,Set<Long> usedRestaurants,Optional<RegionalFoods.Guide> foods) {
            this.input=input; this.locations=locations; this.routes=routes; this.deadline=deadline; this.previous=previous; this.day=day;
            time=input.dayStart(day); end=input.dayEnd(day); limit=end;
            // 관광을 오후 2시 이후에 시작하는 날은 점심을 이미 먹은 것으로 보고 넣지 않는다. 저녁은 평소 규칙대로 넣는다.
            lunch=!time.isBefore(NO_LUNCH_FROM);
            date=input.conditions().startDate()==null?null:input.conditions().startDate().plusDays(day-1);
            this.usedRestaurants=usedRestaurants; this.foods=foods; chosenPlaces=mustVisit(input);
        }
        /** 관광지나 식사를 시험 삼아 넣어 보기 전의 상태. 들어가지 않으면 reset으로 되돌린다. */
        record Mark(int size,LocalTime time,PlaceCandidate previous,boolean lunch,boolean dinner,Set<Long> usedRestaurants) {}
        Mark mark() { return new Mark(items.size(),time,previous,lunch,dinner,Set.copyOf(usedRestaurants)); }
        void reset(Mark mark) {
            items.subList(mark.size(),items.size()).clear();
            time=mark.time(); previous=mark.previous(); lunch=mark.lunch(); dinner=mark.dinner();
            usedRestaurants.clear(); usedRestaurants.addAll(mark.usedRestaurants());
        }
        /** 첫날 맨 앞: 집 → 여행지 이동. 편도 이동시간과 여유 10분을 더해 10분 단위로 올린 도착 시각까지다. */
        void homeDeparture() {
            var home=input.home();
            time=home.departAt();
            addHome(home.origin()+" → "+input.places().destination().name(),home.arrivalAtDestination(),
                "편도 약 "+ReadableText.duration(home.minutes())+" + 이동 여유 "+HomeTrip.SPARE_MINUTES+"분 ("+home.basis()+")"
                    +"\n도착한 뒤 첫 관광지로 바로 가요. 여행지 안 첫 장소까지의 이동은 차이가 있을 수 있어요.");
        }
        /** 마지막 날 맨 뒤: 마지막 장소 → 돌아갈 곳 이동. 편도 이동시간과 여유 10분이다. */
        void homeReturn() {
            var home=input.home();
            limit=home.arriveBy();
            addHome((previous==null?input.places().destination().name():previous.name())+" → "+home.returnPlace(),
                time.plusMinutes(home.returnMinutes()+HomeTrip.SPARE_MINUTES),
                "편도 약 "+ReadableText.duration(home.returnMinutes())+" + 이동 여유 "+HomeTrip.SPARE_MINUTES+"분 ("+home.returnBasis()+")"
                    +"\n"+home.arriveBy()+"까지 "+home.returnPlace()+"에 도착하도록 관광을 마쳤어요.");
        }
        // 집은 장소 후보가 아니라 place_id 없이 이동 항목으로만 둔다. 출발지 좌표는 저장하지 않아 지도 링크도 없다.
        private void addHome(String name,LocalTime until,String note) {
            int minutes=(int)Duration.between(time,until).toMinutes();
            if(minutes<=0 || until.isAfter(limit))
                throw failure("TIME_OVERLAP",previous==null
                    ?"집에서 출발해 여행지에 도착하면 첫날 관광을 마칠 시간이 지나요. 집 출발 시각을 앞당겨 주세요."
                    :"정한 귀가 시각까지 집에 돌아갈 시간이 모자라요. 귀가 시각을 늦춰 주세요.");
            items.add(new Item("TRANSIT",null,name,time,until,note,null,null,null,input.home().checkedAt()));
            time=until;
        }
        void visit(PlaceCandidate place,String type,int minutes,String note) {
            move(place); add(type,place,place.name(),minutes,note,null,null);
        }
        void move(PlaceCandidate next) {
            if(previous!=null && !previous.placeId().equals(next.placeId())) {
                checkDeadline(deadline);
                var a=locations.get(previous.placeId()); var b=locations.get(next.placeId());
                if(samePlace(a,b)) {
                    add("TRANSIT",next,previous.name()+" → "+next.name(),5,"같은 주소 안이거나 바로 옆이라 이동 여유 5분 · 실제 내부 동선 확인 필요",null,null);
                } else {
                    var route=route(previous,next);
                    // 한 구간 상한: 자동차 2시간, 대중교통 1시간 30분(2026-11-10). 대중교통은 갈아타기·배차 대기까지 겹쳐 같은 시간이라도 부담이 커서 더 낮게 둔다.
                    // 예전에는 대중교통도 2시간까지 넣어 여수 숙소 → 향일암 105분 같은 구간이 들어갔다. 넘으면 그 관광지만 빼고 다른 곳을 본다.
                    int limit=input.transport()==KakaoMapClient.Transport.PUBLIC_TRANSIT?TRANSIT_LEG_LIMIT:CAR_LEG_LIMIT;
                    if(route.minutes()>limit) throw failure("TRAVEL_TIME_EXCEEDED","한 구간의 이동시간이 "+legLimitText(input.transport())+"을 넘어요. 다른 지역이나 이동수단을 선택해 주세요.");
                    // 카카오 길찾기에 연결하지 못해 직선거리로 추정한 구간은 조회 시각 없이 추정임을 적는다.
                    if(route.checkedAt()==null) {
                        add("TRANSIT",next,previous.name()+" → "+next.name(),route.minutes()+10,
                            ESTIMATE_NOTE_PREFIX+route.minutes()+"분 + 이동 여유 10분"
                                +"\n카카오 길찾기에 연결하지 못해 직선 약 "+kilometersText(a,b)+" 거리로 어림했어요(추정, 이동시간 확인 필요).",
                            route.seconds(),null);
                    } else {
                        // 대중교통이면 탈 노선·환승·요금 요약을 함께 적는다(SFR-06-04). 요약을 못 읽으면 시간만 적는다.
                        // 가까워서 도보로 추정한 구간은 카카오 예상값이 아니므로 따로 표시한다.
                        add("TRANSIT",next,previous.name()+" → "+next.name(),route.minutes()+10,
                            (route.walkingEstimate()?WALK_NOTE_PREFIX:"카카오 예상 ")+route.minutes()+"분 + 이동 여유 10분"
                                +(route.summary()==null?"":"\n"+route.summary()
                                    +(route.walkingEstimate()?"":" (조회 시점 기준, 배차·요금은 이용 전 확인)"))
                                +(route.ferry()?FERRY_NOTE:""),
                            route.seconds(),route.checkedAt());
                    }
                }
            }
            previous=next;
        }
        /** move와 같은 규칙으로 계산한 이동 분(여유 10분 포함). 조회 결과는 routes에 남아 실제 이동 때 다시 조회하지 않는다. */
        int travelMinutes(PlaceCandidate from,PlaceCandidate to) {
            if(from.placeId().equals(to.placeId())) return 0;
            var a=locations.get(from.placeId()); var b=locations.get(to.placeId());
            if(samePlace(a,b)) return 5;
            return route(from,to).minutes()+10;
        }
        /**
         * 두 장소 사이 이동시간. 처음 보는 구간만 카카오 길찾기로 조회하고, 길찾기가 잠시 안 되면 직선거리로 추정한다(SFR-04-04).
         * 한 번 안 된 뒤에는 남은 구간도 다시 부르지 않고 추정한다.
         */
        KakaoMapClient.TravelTime route(PlaceCandidate from,PlaceCandidate to) {
            var time=lookedUp(from,to);
            // 배를 타는 구간은 카카오 시간에 배 시간표·승선 대기가 빠져 있어 자동으로 넣지 않는다(2026-11-19, 우도 26분).
            // 사용자가 꼭 가겠다고 고른 곳(필수·수정안에서 유지한 곳)을 오가는 구간만 안내를 붙여 넣는다.
            if(time.ferry() && !chosenPlaces.contains(from.placeId()) && !chosenPlaces.contains(to.placeId()))
                throw failure("FERRY_ROUTE","'"+from.name()+"' → '"+to.name()+"' 구간은 배를 타야 해서 일정에 자동으로 넣지 않았어요.");
            return time;
        }
        private KakaoMapClient.TravelTime lookedUp(PlaceCandidate from,PlaceCandidate to) {
            String key=from.placeId()+":"+to.placeId();
            var found=routes.times.get(key);
            if(found!=null) return found;
            var a=locations.get(from.placeId()); var b=locations.get(to.placeId());
            KakaoMapClient.TravelTime time;
            if(routes.mapDown) time=straightEstimate(a,b,input.transport());
            else {
                try { time=maps.travelTime(a,b,input.transport()); }
                catch(RecommendationException error) {
                    if(!MAP_DOWN_CODES.contains(error.getCode())) throw error;
                    routes.mapDown=true;
                    time=straightEstimate(a,b,input.transport());
                }
            }
            routes.times.put(key,time);
            return time;
        }
        void add(String type,PlaceCandidate place,String name,int minutes,String note,Integer seconds,Instant checkedAt) {
            if(minutes<=0 || time.toSecondOfDay()+minutes*60>limit.toSecondOfDay())
                throw failure("TIME_OVERLAP","방문·식사·이동 시간이 하루 종료 시간을 넘어요. 이용 시간을 늘리거나 관광지 체류시간을 줄여 주세요.");
            var location=locations.get(place.placeId());
            // 운영정보를 조회한 곳만 항목에 판단 결과를 적는다. 정보가 없는 곳은 조건 확인 결과에 모아서 한 번 알린다.
            if(Set.of("VISIT","MEAL","STAY").contains(type) && place.operatingInfo()!=null) note += "\n" + OperatingHoursValidator.note(place.name(),place.operatingInfo(),date,time,time.plusMinutes(minutes));
            String map="https://map.kakao.com/link/map/"+URLEncoder.encode(place.name(),StandardCharsets.UTF_8).replace("+","%20")+","+location.latitude()+","+location.longitude();
            items.add(new Item(type,place.placeId(),name,time,time.plusMinutes(minutes),note,map,place.sourceUrl(),seconds,checkedAt));
            time=time.plusMinutes(minutes);
        }
    }
    // AI 보조 안내는 저장 직전에도 일차 수·번호와 문구 형식만 확인한다. 안내 내용은 검증된 사실이 아니다.
    private static void checkAssist(Result result) {
        var assist=result.assist();
        if(assist==null) return;
        if(assist.days()==null || assist.days().size()!=result.days().size() || assist.createdAt()==null) throw invalid();
        var numbers=new ArrayList<>(result.days().stream().map(Day::number).toList());
        for(var advice:assist.days()) {
            if(!numbers.remove((Integer)advice.number())) throw invalid();
            checkAssistText(advice.advice());
        }
        checkAssistText(assist.summary());
    }
    private static void checkAssistText(String text) {
        if(text==null || text.isBlank() || text.length()>600 || text.contains("<") || text.contains(">")) throw invalid();
    }
    // 안내된 정기휴무일이 겹치는 장소는 그날 선택에서 뒤로 미룬다. 휴무 정보가 없으면 기존 근거리 순서를 그대로 쓴다.
    private static Comparator<PlaceCandidate> order(LocalDate date,java.util.function.ToDoubleFunction<PlaceCandidate> nearest) {
        return Comparator.<PlaceCandidate>comparingInt(p->OperatingHoursValidator.closedOn(p.operatingInfo(),date)?1:0)
            .thenComparingDouble(nearest);
    }
    private static double distance(KakaoMapClient.Location a,KakaoMapClient.Location b) {
        double x=(a.longitude()-b.longitude())*Math.cos(Math.toRadians(a.latitude()));
        double y=a.latitude()-b.latitude(); return x*x+y*y;
    }
    /** 화면에 보여 줄 직선거리(km). 위도 1도를 약 111km로 보는 근사값이다. */
    static double kilometers(KakaoMapClient.Location a,KakaoMapClient.Location b) {
        return Math.sqrt(distance(a,b))*111.0;
    }
    /** 이 직선거리(km, 50m) 안의 두 장소는 같은 곳으로 보고 길찾기를 부르지 않는다. */
    static final double SAME_PLACE_KM=0.05;
    /**
     * 같은 건물이나 바로 옆이라 길찾기 없이 5분 여유만 두는 구간인지(2026-11-10).
     * 카카오 자동차 길찾기는 출발지와 도착지가 5m 안이면 경로를 주지 않아(result_code 104) '경로 없음'이 된다.
     * 숙소 건물 안 음식점(예: 리조트 식당)에서 점심을 먹고 숙소로 가는 구간이 그래서, 좌표가 조금 달라도 같은 곳으로 본다.
     */
    static boolean samePlace(KakaoMapClient.Location a,KakaoMapClient.Location b) {
        return kilometers(a,b)<=SAME_PLACE_KM;
    }
    private static String kilometersText(KakaoMapClient.Location a,KakaoMapClient.Location b) {
        double km=kilometers(a,b);
        return km<1?Math.max(100,Math.round(km*10)*100)+"m":(Math.round(km*10)/10.0)+"km";
    }
    private static void checkDeadline(Instant deadline) { if(Instant.now().isAfter(deadline)) throw failure("SCHEDULE_TIMEOUT","일정 처리 시간이 초과됐어요. 다시 요청해 주세요."); }
    private static RecommendationException invalid() { return failure("INVALID_SCHEDULE","일정의 시간과 장소를 검증하지 못했어요. 조건을 확인해 주세요."); }
    private static RecommendationException failure(String code,String message) { return new RecommendationException(code,message); }
}
