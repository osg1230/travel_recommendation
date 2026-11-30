-- 020 적용 후 실행한다. DB 정의서 16절 virtual_reservations에 nights(숙박 일수)를 추가한다(2026-12-01).
-- 같은 숙소에 여러 박을 묵으면 예약 1건으로 입실일부터 퇴실 전날까지의 객실 수량을 함께 잡는다.
-- stock_id는 입실일의 객실 수량 행이고, 2박째부터는 같은 숙소·같은 객실 종류의 다음 날짜 수량 행을 쓴다.
-- 관광시설(인원 단위) 예약은 늘 1이다. 기존 예약은 모두 1박(또는 하루 이용)이라 기본값 1로 채워지고, 다른 데이터는 바꾸지 않는다.
-- 새 컬럼을 쓰는 문장은 같은 배치에서 컴파일되지 않으므로 EXEC로 실행한다.
SET XACT_ABORT ON;
BEGIN TRANSACTION;
IF COL_LENGTH('dbo.virtual_reservations', 'nights') IS NOT NULL
    THROW 50000, 'virtual_reservations.nights already exists. Review migration before proceeding.', 1;

ALTER TABLE dbo.virtual_reservations ADD nights INT NOT NULL
    CONSTRAINT DF_virtual_reservations_nights DEFAULT 1;

EXEC(N'ALTER TABLE dbo.virtual_reservations ADD CONSTRAINT CK_virtual_reservations_nights
    CHECK (nights BETWEEN 1 AND 30)');

COMMIT TRANSACTION;
