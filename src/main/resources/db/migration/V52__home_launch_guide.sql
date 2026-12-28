-- Only revise the untouched launch notice. Preserve any admin edits and its publication date.
UPDATE announcement
SET content = '급할 땐 주소부터 검색하기 번거롭죠. 이제 급똥 홈을 열면 가까운 화장실 3곳과 우리 동네에서 사람들이 많이 찾은 곳을 한눈에 볼 수 있어요.

![화장실 위치 핀이 표시된 동네 지도](/home-map.svg)

## 가까운 화장실, 첫 번째 줄부터 확인하세요

위치 사용을 허용하면 직선거리 순으로 최대 3곳이 나와요. 가장 가까운 곳은 연한 초록색으로 표시했어요. 이름을 누르면 지도에서 위치와 개방시간을 확인할 수 있어요.

## 지금 있는 곳과 다르게 나오나요?

지역명 옆 ‘직접 설정’을 눌러 주소나 장소를 검색하세요. 카카오맵에서 원하는 지점을 누른 뒤 ‘이 위치로 설정’을 선택하면 그곳을 기준으로 목록이 바뀌어요. 다시 내 위치로 돌아가려면 지역명 옆 새로고침 아이콘을 눌러 주세요.

## 우리 동네에서 인기 있는 곳은 어디일까요?

‘인기 화장실’에서 조회수, 리뷰 수, 좋아요를 눌러 비교해 보세요. 처음 가는 동네라면 리뷰가 많은 곳부터 살펴보는 것도 좋아요.

## 내 활동이 쌓이면 휴지 색도 달라져요

출석하고 리뷰를 남기면 경험치가 쌓여요. 홈 배너의 ‘내 업적 보러가기’와 ‘내 경험치 보기’에서 모은 배지와 다음 레벨까지 남은 경험치를 확인해 보세요.',
    version = version + 1,
    updated_at = CURRENT_TIMESTAMP(6)
WHERE announcement_id = 1
  AND version = 1
  AND visible = TRUE
  AND image_bytes IS NULL
  AND title = '[업데이트]26.12.28 신규 기능 추가'
  AND REPLACE(content, CHAR(13), '') = REPLACE('급할 땐 홈에서 가장 가까운 화장실을 눌러 보세요. 위치를 허용하면 직선거리 순으로 3곳이 표시돼요.

위치가 다르게 나오나요?
‘직접 설정’에서 주소나 장소를 검색하거나 카카오맵에 핀을 찍고 ‘이 위치로 설정’을 눌러 주세요.

우리 동네에서 어디를 많이 찾나요?
‘인기 화장실’에서 조회수, 리뷰 수, 좋아요 순으로 살펴볼 수 있어요.

출석과 리뷰로 경험치를 모아 보세요. 홈 배너에서 내 업적과 경험치를, ‘경험치 랭킹’에서 순위와 등급을 확인할 수 있어요.', CHAR(13), '');

-- Invalidate once on rollout, even if an admin already replaced the seed.
-- This stays correct when the migration runner issues its own queries between statements.
UPDATE announcement_revision SET revision = revision + 1 WHERE singleton_id = 1;
