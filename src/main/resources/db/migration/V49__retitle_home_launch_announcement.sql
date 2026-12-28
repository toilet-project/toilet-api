-- V48 is the first row in the new table. Skip any edits, even if an admin
-- subsequently restored the original title. Preserve the first publication date.
UPDATE announcement
SET title = '[업데이트]26.12.28 신규 기능 추가',
    version = version + 1,
    updated_at = CURRENT_TIMESTAMP(6)
WHERE announcement_id = 1
  AND version = 0
  AND visible = TRUE
  AND published_at = updated_at
  AND title = '가까운 화장실 3곳을 홈에서 바로 확인하세요'
  AND REPLACE(content, CHAR(13), '') = REPLACE('급할 땐 홈에서 가장 가까운 화장실을 눌러 보세요. 위치를 허용하면 직선거리 순으로 3곳이 표시돼요.

위치가 다르게 나오나요?
‘직접 설정’에서 주소나 장소를 검색하거나 카카오맵에 핀을 찍고 ‘이 위치로 설정’을 눌러 주세요.

우리 동네에서 어디를 많이 찾나요?
‘인기 화장실’에서 조회수, 리뷰 수, 좋아요 순으로 살펴볼 수 있어요.

출석과 리뷰로 경험치를 모아 보세요. 홈 배너에서 내 업적과 경험치를, ‘경험치 랭킹’에서 순위와 등급을 확인할 수 있어요.', CHAR(13), '');
