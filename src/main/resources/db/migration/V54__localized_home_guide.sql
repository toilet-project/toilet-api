-- Only update the original, unchanged guide. Preserve its date and all editorial changes.
UPDATE announcement
SET content = '이제 급똥을 열면 홈에서 가까운 화장실 3곳을 바로 볼 수 있어요. 우리 동네에서 사람들이 많이 찾은 화장실과 내가 모은 업적, 경험치 순위도 한곳에 모았어요.

휴대폰에서는 배너 아래에 내 위치와 가까운 화장실이 나와요. 아래로 내리면 경험치 랭킹, 인기 화장실, 공지사항, 지역별 화장실 지도가 차례로 보여요.

## 급할 땐 초록색 첫 줄을 눌러 보세요

위치 사용을 허용하면 ‘가까운 화장실’에 직선거리 순으로 최대 3곳이 나와요. 서울 노원구를 기준으로 한 예시에서는 30m 떨어진 국궁장이 가장 가까워요.

이름을 누르면 지도에서 위치와 개방시간을 확인할 수 있어요. 실제 걸어가는 거리는 표시된 거리와 다를 수 있어요.

![국궁장 30m, 노원구청(별관) 50m, 창동교 화장실 230m 순으로 표시된 가까운 화장실](/notices/home-20261228/nearest.png)

## 출발하기 전에 목적지 근처도 찾아보세요

지역명 옆 ‘직접 설정’을 누르고 주소나 장소를 검색하세요. 지도에서 원하는 곳에 핀을 찍고 ‘이 위치로 설정’을 누르면 두 화장실 목록이 그곳을 기준으로 바뀌어요.

다시 내 주변을 보고 싶을 땐 지역명 옆의 새로고침 아이콘을 누르세요.

![서울특별시 노원구 오른쪽의 새로고침 아이콘과 직접 설정 버튼](/notices/home-20261228/location.png)

## 처음 가는 동네라면 리뷰가 많은 곳부터

‘인기 화장실’ 오른쪽에서 지역을 확인하세요. 예시 화면의 ‘노원구’처럼 선택한 지역에서 조회수가 높은 곳이 먼저 보여요.

이용 후기를 읽고 싶다면 ‘리뷰 수’를, 사람들이 추천한 곳이 궁금하다면 ‘좋아요’를 눌러 보세요. 목록 아래 화살표를 누르면 다음 순위로 넘어가요.

![노원구 인기 화장실의 조회수, 리뷰 수, 좋아요 탭과 목록 아래 페이지 이동 화살표](/notices/home-20261228/popular.png)

## 내가 모은 배지와 경험치는 어디에 있나요?

홈 상단에서 ‘내 업적 보러가기’를 누르면 지금까지 모은 배지를 볼 수 있어요. 옆의 ‘업적 안내’에서는 아직 받지 못한 배지를 어떻게 얻는지 알아볼 수 있어요.

![홈 상단 업적 배너의 내 업적 보러가기와 업적 안내](/notices/home-20261228/achievements.png)

배너가 바뀌면 ‘내 경험치 보기’를 눌러 보세요. 출석과 리뷰로 경험치를 모아 레벨을 올리면 닉네임 옆 휴지 색도 달라져요.

![경험치로 레벨 올리기 배너의 내 경험치 보기와 경험치 안내](/notices/home-20261228/levels.png)

## 내 순위가 보이지 않으면 맨 아래를 보세요

‘경험치 랭킹’에서 1~10위, 11~50위, 51~100위를 나눠 볼 수 있어요. ‘등급 안내’를 누르면 휴지 색이 바뀌는 레벨도 알 수 있어요.

로그인하고 랭킹 공개에 동의했다면, 내 순위가 보고 있는 구간 밖에 있을 때 맨 아래에 ‘나’로 표시돼요. 예시 계정 ‘동네탐험가’는 27위라서 1~10위 탭에서도 내 순위를 바로 확인할 수 있어요.

![가상 닉네임으로 구성한 예시 랭킹. 1~10위 목록 아래 고정된 27위 동네탐험가](/notices/home-20261228/ranking.png)

## 기존 지도도 그대로 이용할 수 있어요

휴대폰에서는 맨 아래의 ‘홈’, ‘지도’, ‘지역별’을 눌러 화면을 오갈 수 있어요. 지도에서 화장실을 찾다가 홈으로 돌아올 때는 맨 왼쪽 집 모양 아이콘을 누르세요.

PC에서는 화면 상단에서 ‘지도’를 누르면 지도를 움직여 주변 화장실을 찾을 수 있어요. 다른 지역을 둘러보고 싶다면 ‘지역별 지도’에서 시·도와 시·군·구를 차례로 선택해 보세요.

![상단의 지도와 지역별 지도 버튼](/notices/home-20261228/nav.png)',
    version = version + 1, updated_at = CURRENT_TIMESTAMP(6)
WHERE announcement_id = 1 AND visible = TRUE AND version = 2 AND image_bytes IS NULL
  AND title = '[업데이트]26.12.28 급똥 홈이 생겼어요'
  AND REPLACE(content, CHAR(13), '') = REPLACE('이제 급똥을 열면 홈에서 가까운 화장실 3곳을 바로 볼 수 있어요. 우리 동네에서 사람들이 많이 찾은 화장실과 내가 모은 업적, 경험치 순위도 한곳에 모았어요.

## 급할 땐 초록색 첫 줄을 눌러 보세요

위치 사용을 허용하면 ‘가까운 화장실’에 직선거리 순으로 최대 3곳이 나와요. 서울 노원구를 기준으로 한 예시에서는 30m 떨어진 국궁장이 가장 가까워요.

이름을 누르면 지도에서 위치와 개방시간을 확인할 수 있어요. 실제 걸어가는 거리는 표시된 거리와 다를 수 있어요.

![국궁장 30m, 노원구청(별관) 50m, 창동교 화장실 230m 순으로 표시된 가까운 화장실](/notices/home-20261228/nearest.png)

## 출발하기 전에 목적지 근처도 찾아보세요

지역명 옆 ‘직접 설정’을 누르고 주소나 장소를 검색하세요. 지도에서 원하는 곳에 핀을 찍고 ‘이 위치로 설정’을 누르면 두 화장실 목록이 그곳을 기준으로 바뀌어요.

다시 내 주변을 보고 싶을 땐 지역명 옆의 새로고침 아이콘을 누르세요.

![서울특별시 노원구 오른쪽의 새로고침 아이콘과 직접 설정 버튼](/notices/home-20261228/location.png)

## 처음 가는 동네라면 리뷰가 많은 곳부터

‘인기 화장실’ 오른쪽에서 지역을 확인하세요. 예시 화면의 ‘노원구’처럼 선택한 지역에서 조회수가 높은 곳이 먼저 보여요.

이용 후기를 읽고 싶다면 ‘리뷰 수’를, 사람들이 추천한 곳이 궁금하다면 ‘좋아요’를 눌러 보세요. 목록 아래 화살표를 누르면 다음 순위로 넘어가요.

![노원구 인기 화장실의 조회수, 리뷰 수, 좋아요 탭과 목록 아래 페이지 이동 화살표](/notices/home-20261228/popular.png)

## 내가 모은 배지와 경험치는 어디에 있나요?

홈 상단에서 ‘내 업적 보러가기’를 누르면 지금까지 모은 배지를 볼 수 있어요. 옆의 ‘업적 안내’에서는 아직 받지 못한 배지를 어떻게 얻는지 알아볼 수 있어요.

![홈 상단 업적 배너의 내 업적 보러가기와 업적 안내](/notices/home-20261228/achievements.png)

배너가 바뀌면 ‘내 경험치 보기’를 눌러 보세요. 출석과 리뷰로 경험치를 모아 레벨을 올리면 닉네임 옆 휴지 색도 달라져요.

![경험치로 레벨 올리기 배너의 내 경험치 보기와 경험치 안내](/notices/home-20261228/levels.png)

## 내 순위가 보이지 않으면 맨 아래를 보세요

‘경험치 랭킹’에서 1~10위, 11~50위, 51~100위를 나눠 볼 수 있어요. ‘등급 안내’를 누르면 휴지 색이 바뀌는 레벨도 알 수 있어요.

로그인하고 랭킹 공개에 동의했다면, 내 순위가 보고 있는 구간 밖에 있을 때 맨 아래에 ‘나’로 표시돼요. 예시 계정 ‘동네탐험가’는 27위라서 1~10위 탭에서도 내 순위를 바로 확인할 수 있어요.

![가상 닉네임으로 구성한 예시 랭킹. 1~10위 목록 아래 고정된 27위 동네탐험가](/notices/home-20261228/ranking.png)

## 기존 지도도 그대로 이용할 수 있어요

화면 상단에서 ‘지도’를 누르면 지도를 움직여 주변 화장실을 찾을 수 있어요. 다른 지역을 둘러보고 싶다면 ‘지역별 지도’에서 시·도와 시·군·구를 차례로 선택해 보세요.

![상단의 지도와 지역별 지도 버튼](/notices/home-20261228/nav.png)', CHAR(13), '')
  AND NOT EXISTS (SELECT 1 FROM announcement_translation WHERE announcement_id = 1);

INSERT INTO announcement_translation (announcement_id, locale, title, content)
SELECT a.announcement_id, tr.locale, tr.title, tr.content
FROM announcement a
CROSS JOIN (
    SELECT 'en' AS locale, '[Update] Dec 28, 2026 · Meet the new Geupddong home page' AS title,
           'Open Geupddong to see the three closest restrooms at a glance. You can also find popular restrooms in your area, see the badges you’ve earned and check your XP ranking, all on the new home page.

On your phone, you’ll see your location and nearby restrooms first. Scroll down for the XP leaderboard, popular restrooms, notices and a map by region. The screenshots below show the Korean interface.

## In a hurry? Tap the first row in green

Allow location access and “Nearby restrooms” will show up to three options, sorted by straight-line distance. In this example from Nowon-gu, Seoul, the closest restroom is at the traditional archery range, just 30 m away.

Tap a name to see the location and opening hours on the map. Your walking distance may be longer.

![Archery range, 30 m. Nowon District Office annex, 50 m. Changdong Bridge restroom, 230 m.](/notices/home-20261228/nearest.png)

## Check what’s near your destination before you go

Choose “Set location” next to the area name and search for an address or place. Drop a pin on the map and tap “Set this location” to update both restroom lists for that spot.

To switch back to your current location, tap the refresh icon next to the area name.

![Refresh icon and Set location button to the right of Nowon-gu, Seoul](/notices/home-20261228/location.png)

## New to the area? Start with the most reviewed places

Check the area shown next to “Popular restrooms.” The list starts with the most viewed places in the selected area, here Nowon-gu.

Choose “Reviews” to find places with more feedback, or “Likes” to see which ones people recommend. Use the arrows below the list to see more results.

![Views, Reviews and Likes tabs for Nowon-gu, with page arrows below the list](/notices/home-20261228/popular.png)

## Where can I see my badges and XP?

On a computer, select “My achievements” in the banner at the top of the home page. You’ll see the badges you’ve earned. The “Badge guide” next to it shows you how to earn the rest.

![The achievements banner with My achievements and Badge guide](/notices/home-20261228/achievements.png)

When the banner switches to “Level up with XP,” select “My XP.” Daily visits and reviews earn you XP. As you level up, the toilet paper roll next to your nickname changes color.

![The Level up with XP banner with My XP and XP guide](/notices/home-20261228/levels.png)

## Can’t find your rank? Check the bottom of the list

The “XP leaderboard” has three tabs for ranks 1–10, 11–50 and 51–100. Open the “Rank guide” to see when your roll changes color.

If you’re signed in and have agreed to appear on the leaderboard, you’ll see a row marked “Me” at the bottom whenever your rank is outside the selected range. Our sample member, 동네탐험가, ranks 27th, so their row stays visible even on the 1–10 tab.

![Sample leaderboard with fictional nicknames and the 27th-place member pinned below the top 10](/notices/home-20261228/ranking.png)

## The map is still here

On a computer, select “Map” at the top and move the map to find restrooms nearby. To browse another area, choose “Explore regions,” select a city or province, then a city, county or district.

On your phone, use “Home,” “Map” and “Regions” at the bottom of the screen to switch views.

![Map and Explore regions in the desktop navigation bar](/notices/home-20261228/nav.png)' AS content
    UNION ALL
    SELECT 'ja' AS locale, '[アップデート] 2026年12月28日 Geupddongにホーム画面ができました' AS title,
           'Geupddongを開くと、近くのトイレが3か所まですぐにわかるようになりました。地域で人気のトイレや、これまでに獲得したバッジ、経験値の順位もホーム画面で確認できます。

スマートフォンでは、現在地と近くのトイレが最初に表示されます。下にスクロールすると、経験値ランキング、人気のトイレ、お知らせ、地域別マップの順に並んでいます。以下の画像は韓国語版の画面例です。

## お急ぎのときは、緑色の一番上の行をタップ

位置情報の利用を許可すると、「近くのトイレ」に直線距離が短い順で最大3か所が表示されます。ソウル市蘆原区（ノウォン区）の例では、30m先の弓道場が最寄りです。

施設名をタップすると、地図上で場所と利用時間を確認できます。実際に歩く距離は表示と異なる場合があります。

![近くのトイレの一覧。弓道場まで30m、蘆原区庁別館まで50m、倉洞橋のトイレまで230m](/notices/home-20261228/nearest.png)

## 出発前に目的地の近くも調べておきましょう

地域名の横の「手動設定」をタップして、住所や施設名を検索します。地図上の好きな場所にピンを置き、「この位置に設定」をタップすると、2つのトイレ一覧がその場所を基準に更新されます。

現在地の周辺に戻るには、地域名の横の更新アイコンをタップしてください。

![ソウル市蘆原区の右側にある更新アイコンと「手動設定」ボタン](/notices/home-20261228/location.png)

## 初めての街では、レビューの多い場所から

「人気のトイレ」の右側に地域名が表示されます。画面例の蘆原区のように、選んだ地域で閲覧数の多い施設が上から順に並びます。

利用者の感想を参考にしたいときは「レビュー数」、おすすめの場所を知りたいときは「いいね」を選びましょう。一覧の下の矢印で次の順位も確認できます。

![蘆原区の人気のトイレ。「閲覧数」「レビュー数」「いいね」のタブとページ送りの矢印](/notices/home-20261228/popular.png)

## 集めたバッジや経験値はどこで見られますか？

パソコンではホーム画面上部のバナーで「自分の実績を見る」を選ぶと、獲得したバッジが表示されます。隣の「実績ガイド」では、まだ持っていないバッジの獲得方法がわかります。

![実績バナーの「自分の実績を見る」と「実績ガイド」](/notices/home-20261228/achievements.png)

バナーが切り替わったら「自分の経験値」を選んでみてください。毎日のログインやレビューで経験値がたまり、レベルが上がるとニックネームの横のトイレットペーパーの色も変わります。

![「経験値でレベルアップ」バナーの「自分の経験値」と「経験値ガイド」](/notices/home-20261228/levels.png)

## 自分の順位が見つからないときは一覧の一番下へ

「経験値ランキング」は1〜10位、11〜50位、51〜100位の3つのタブに分かれています。「ランク案内」では、どのレベルでロールの色が変わるかも確認できます。

ログインしてランキングへの公開に同意すると、選択中の範囲に自分の順位が入っていない場合でも、一覧の一番下に「自分」と表示されます。例の「동네탐험가」は27位なので、1〜10位のタブでも自分の順位がわかります。

![架空のニックネームを使った例。1〜10位の一覧の下に27位の동네탐험가が固定表示されている](/notices/home-20261228/ranking.png)

## これまでの地図も引き続き使えます

パソコンでは画面上部の「地図」を選び、地図を動かして周辺のトイレを探せます。ほかの地域を調べるには「地域別マップ」で市・道を選び、続いて市・郡・区を選んでください。

スマートフォンでは画面下部の「ホーム」「地図」「地域別」で画面を切り替えられます。

![パソコンの画面上部にある「地図」と「地域別マップ」](/notices/home-20261228/nav.png)' AS content
    UNION ALL
    SELECT 'zh-CN' AS locale, '[更新] 2026年12月28日 Geupddong 首页上线了' AS title,
           '现在打开 Geupddong，就能在首页看到离你最近的 3 个卫生间。附近的热门卫生间、你收集的徽章和经验值排名，也都可以在这里查看。

在手机上，首页先显示你的位置和附近的卫生间。往下滑，依次可以看到经验值排行、热门卫生间、公告和地区地图。下方截图均以韩语界面为例。

## 急着找卫生间？点第一行绿色区域

允许定位后，“附近的卫生间”会按直线距离从近到远列出最多 3 个地点。以首尔市芦原区为例，最近的是 30 米外的传统射箭场。

点击名称，就能在地图上查看位置和开放时间。实际步行距离可能与显示的距离不同。

![附近的卫生间按距离排列，传统射箭场 30 米、芦原区政府附楼 50 米、仓洞桥卫生间 230 米](/notices/home-20261228/nearest.png)

## 出发前，先看看目的地附近有哪些卫生间

点击地区名称旁的“手动设置”，搜索地址或地点。在地图上点选想去的位置放置图钉，再点“设为当前位置”，两个卫生间列表都会按新位置更新。

想切换回自己所在的位置，点一下地区名称旁的刷新图标就可以了。

![首尔市芦原区右侧的刷新图标和“手动设置”按钮](/notices/home-20261228/location.png)

## 第一次来这个街区？先看看评论多的地方

“热门卫生间”右侧显示当前选择的地区，图中是芦原区。列表默认按该地区的浏览量从高到低排列。

想参考其他人的使用体验，点“评论数”。想知道大家更推荐哪里，点“点赞数”。点击列表下方的箭头还能查看后面的排名。

![芦原区热门卫生间的“浏览量”“评论数”“点赞数”选项卡和列表下方的翻页箭头](/notices/home-20261228/popular.png)

## 在哪里查看我的徽章和经验值？

在电脑上，点击首页顶部横幅中的“我的成就”，就能看到已获得的徽章。旁边的“成就说明”会告诉你如何获得其他徽章。

![成就横幅中的“我的成就”和“成就说明”](/notices/home-20261228/achievements.png)

等横幅切换后，点击“我的经验值”。每天登录和撰写评价都能积累经验值。等级提升后，昵称旁的卷纸图标也会变色。

![“累积经验值，提升等级”横幅中的“我的经验值”和“经验值说明”](/notices/home-20261228/levels.png)

## 找不到自己的排名？看看列表底部

“经验值排行”分为第 1–10 名、第 11–50 名和第 51–100 名。点击“等级说明”，还可以看到升到哪一级时卷纸会变色。

登录并同意公开排名后，如果你的名次不在当前区间内，列表底部就会固定显示标有“我”的一行。比如示例用户“동네탐험가”排在第 27 名，即使查看前 10 名，也能直接看到自己的排名。

![使用虚构昵称的示例排行榜，前 10 名下方固定显示第 27 名的 동네탐험가](/notices/home-20261228/ranking.png)

## 原来的地图依然可以使用

在电脑上，点击页面顶部的“地图”，拖动地图即可查找周边的卫生间。想看看其他地区，可以点击“按地区查找”，先选市或道，再选市、郡或区。

在手机上，可以通过屏幕底部的“首页”“地图”和“按地区”切换页面。

![电脑页面顶部的“地图”和“按地区查找”按钮](/notices/home-20261228/nav.png)' AS content
    UNION ALL
    SELECT 'zh-TW' AS locale, '[更新] 2026年12月28日 Geupddong 全新首頁上線' AS title,
           '現在打開 Geupddong，就能在首頁看到離你最近的 3 間洗手間。想知道附近哪些洗手間最熱門、自己收集了哪些徽章，或是經驗值排第幾名，也都能在這裡找到答案。

手機版會先顯示你的位置和附近的洗手間。往下滑，就能依序看到經驗值排行、熱門洗手間、公告和地區地圖。以下截圖皆以韓文版為例。

## 急著找洗手間？點一下第一列的綠色區塊

允許定位後，「附近的洗手間」會依直線距離由近到遠列出最多 3 個地點。以首爾市蘆原區為例，最近的是 30 公尺外的傳統射箭場。

點選名稱，即可在地圖上查看位置和開放時間。實際步行距離可能與畫面上顯示的距離不同。

![附近的洗手間依距離排列，傳統射箭場 30 公尺、蘆原區公所別館 50 公尺、倉洞橋洗手間 230 公尺](/notices/home-20261228/nearest.png)

## 出發前，先看看目的地附近有哪些洗手間

點選地區名稱旁的「手動設定」，輸入地址或地點名稱搜尋。在地圖上點選想去的地方放置圖釘，再按「設定為此位置」，兩份洗手間清單就會依照新位置更新。

想切換回目前所在的位置，點一下地區名稱旁的重新整理圖示就可以了。

![首爾市蘆原區右側的重新整理圖示與「手動設定」按鈕](/notices/home-20261228/location.png)

## 第一次來這裡？先看看評論多的地方

「熱門洗手間」右側會顯示你選擇的地區，圖中是蘆原區。清單預設會將當地瀏覽次數最多的地點排在最前面。

想參考其他人的使用心得，請點「評論數」。想知道大家推薦哪些地方，請點「按讚數」。點選清單下方的箭頭就能繼續查看後面的名次。

![蘆原區熱門洗手間的「瀏覽次數」「評論數」「按讚數」分頁和清單下方的換頁箭頭](/notices/home-20261228/popular.png)

## 在哪裡看我的徽章和經驗值？

在電腦上，點選首頁上方橫幅中的「我的成就」，就能查看已經收集的徽章。旁邊的「成就說明」會告訴你如何獲得其他徽章。

![成就橫幅中的「我的成就」與「成就說明」](/notices/home-20261228/achievements.png)

等橫幅切換後，點選「我的經驗值」。每天登入和撰寫評論都能累積經驗值。升級後，暱稱旁的衛生紙捲圖示也會變色。

![「累積經驗值，提升等級」橫幅中的「我的經驗值」與「經驗值說明」](/notices/home-20261228/levels.png)

## 找不到自己的排名？看看清單最下方

「經驗值排行」分成第 1–10 名、第 11–50 名和第 51–100 名。點選「等級說明」，還能看到升到哪一級時紙捲會變色。

登入並同意公開排名後，如果你的名次不在目前查看的範圍內，清單最下方就會固定顯示標有「我」的一列。以圖中的「동네탐험가」為例，這位會員排第 27 名，即使切換到前 10 名的分頁，也能看到自己的名次。

![使用虛構暱稱的排行榜範例，前 10 名下方固定顯示第 27 名的 동네탐험가](/notices/home-20261228/ranking.png)

## 原本的地圖一樣可以使用

在電腦上，點選畫面上方的「地圖」，拖曳地圖即可搜尋附近的洗手間。想看看其他地區，請點「依地區查找」，先選擇市或道，再選擇市、郡或區。

在手機上，點選畫面下方的「首頁」「地圖」或「依地區」就能切換頁面。

![電腦畫面上方的「地圖」和「依地區查找」按鈕](/notices/home-20261228/nav.png)' AS content
    UNION ALL
    SELECT 'zh-HK' AS locale, '[更新] 2026年12月28日 Geupddong 推出全新首頁' AS title,
           '現在開啟 Geupddong，即可在首頁看到最近的 3 個洗手間。你亦可以在同一頁查看區內熱門的洗手間、已收集的徽章和自己的經驗值排名。

手機版會先顯示你的位置和附近的洗手間。向下捲動，就會依次看到經驗值排行、熱門洗手間、公告和地區地圖。以下截圖均以韓文版為例。

## 急需洗手間？輕按綠色的第一行

允許定位後，「附近的洗手間」會按直線距離由近至遠列出最多 3 個地點。以首爾市蘆原區為例，最近的是 30 米外的傳統射箭場。

輕按名稱，即可在地圖上查看位置和開放時間。實際步行距離可能與畫面顯示的距離不同。

![附近的洗手間按距離排列，傳統射箭場 30 米、蘆原區廳別館 50 米、倉洞橋洗手間 230 米](/notices/home-20261228/nearest.png)

## 出發前，先找找目的地附近的洗手間

輕按地區名稱旁的「手動設定」，輸入地址或地點名稱搜尋。在地圖上點選目的地放下圖釘，再按「設定為此位置」，兩個洗手間列表都會按新位置更新。

想返回目前所在位置，只要輕按地區名稱旁的重新整理圖示即可。

![首爾市蘆原區右邊的重新整理圖示和「手動設定」按鈕](/notices/home-20261228/location.png)

## 第一次到訪這一區？先看看評論較多的地方

「熱門洗手間」右邊會顯示你選取的地區，圖中以蘆原區為例。列表預設會將區內瀏覽次數最多的地點排在最前。

想參考其他人的使用體驗，可以選擇「評論數」。想知道大家推薦哪些地方，請選擇「讚好數」。輕按列表下方的箭嘴，即可查看接下來的排名。

![蘆原區熱門洗手間的「瀏覽次數」「評論數」「讚好數」分頁和列表下方的翻頁箭嘴](/notices/home-20261228/popular.png)

## 在哪裏查看我的徽章和經驗值？

在電腦上，按首頁頂部橫額內的「我的成就」，即可查看已收集的徽章。旁邊的「成就說明」會介紹如何獲得其餘徽章。

![成就橫額內的「我的成就」和「成就說明」](/notices/home-20261228/achievements.png)

橫額切換後，請按「我的經驗值」。每日登入和撰寫評論都能累積經驗值。升級後，暱稱旁的廁紙卷圖示亦會轉色。

![「累積經驗值，提升等級」橫額內的「我的經驗值」和「經驗值說明」](/notices/home-20261228/levels.png)

## 找不到自己的排名？看看列表底部

「經驗值排行」分為第 1–10 名、第 11–50 名及第 51–100 名。輕按「等級說明」，亦可查看升至哪一級時廁紙卷會轉色。

登入並同意公開排名後，若你的名次不在所選範圍內，列表底部就會固定顯示標有「我」的一行。圖中的「동네탐험가」排第 27 名，即使查看前 10 名的分頁，亦能看到自己的排名。

![使用虛構暱稱的排行榜範例，前 10 名下方固定顯示第 27 名的 동네탐험가](/notices/home-20261228/ranking.png)

## 仍可使用原有地圖

在電腦上，按畫面頂部的「地圖」，拖動地圖即可尋找附近的洗手間。如想查看其他地區，請按「按地區尋找」，先選擇市或道，再選擇市、郡或區。

在手機上，輕按畫面底部的「首頁」、「地圖」或「依地區」即可切換頁面。

![電腦畫面頂部的「地圖」和「按地區尋找」按鈕](/notices/home-20261228/nav.png)' AS content
) tr
LEFT JOIN announcement_translation existing ON existing.announcement_id = a.announcement_id
WHERE a.announcement_id = 1 AND a.visible = TRUE AND a.version = 3 AND a.image_bytes IS NULL
  AND a.title = '[업데이트]26.12.28 급똥 홈이 생겼어요'
  AND REPLACE(a.content, CHAR(13), '') = REPLACE('이제 급똥을 열면 홈에서 가까운 화장실 3곳을 바로 볼 수 있어요. 우리 동네에서 사람들이 많이 찾은 화장실과 내가 모은 업적, 경험치 순위도 한곳에 모았어요.

휴대폰에서는 배너 아래에 내 위치와 가까운 화장실이 나와요. 아래로 내리면 경험치 랭킹, 인기 화장실, 공지사항, 지역별 화장실 지도가 차례로 보여요.

## 급할 땐 초록색 첫 줄을 눌러 보세요

위치 사용을 허용하면 ‘가까운 화장실’에 직선거리 순으로 최대 3곳이 나와요. 서울 노원구를 기준으로 한 예시에서는 30m 떨어진 국궁장이 가장 가까워요.

이름을 누르면 지도에서 위치와 개방시간을 확인할 수 있어요. 실제 걸어가는 거리는 표시된 거리와 다를 수 있어요.

![국궁장 30m, 노원구청(별관) 50m, 창동교 화장실 230m 순으로 표시된 가까운 화장실](/notices/home-20261228/nearest.png)

## 출발하기 전에 목적지 근처도 찾아보세요

지역명 옆 ‘직접 설정’을 누르고 주소나 장소를 검색하세요. 지도에서 원하는 곳에 핀을 찍고 ‘이 위치로 설정’을 누르면 두 화장실 목록이 그곳을 기준으로 바뀌어요.

다시 내 주변을 보고 싶을 땐 지역명 옆의 새로고침 아이콘을 누르세요.

![서울특별시 노원구 오른쪽의 새로고침 아이콘과 직접 설정 버튼](/notices/home-20261228/location.png)

## 처음 가는 동네라면 리뷰가 많은 곳부터

‘인기 화장실’ 오른쪽에서 지역을 확인하세요. 예시 화면의 ‘노원구’처럼 선택한 지역에서 조회수가 높은 곳이 먼저 보여요.

이용 후기를 읽고 싶다면 ‘리뷰 수’를, 사람들이 추천한 곳이 궁금하다면 ‘좋아요’를 눌러 보세요. 목록 아래 화살표를 누르면 다음 순위로 넘어가요.

![노원구 인기 화장실의 조회수, 리뷰 수, 좋아요 탭과 목록 아래 페이지 이동 화살표](/notices/home-20261228/popular.png)

## 내가 모은 배지와 경험치는 어디에 있나요?

홈 상단에서 ‘내 업적 보러가기’를 누르면 지금까지 모은 배지를 볼 수 있어요. 옆의 ‘업적 안내’에서는 아직 받지 못한 배지를 어떻게 얻는지 알아볼 수 있어요.

![홈 상단 업적 배너의 내 업적 보러가기와 업적 안내](/notices/home-20261228/achievements.png)

배너가 바뀌면 ‘내 경험치 보기’를 눌러 보세요. 출석과 리뷰로 경험치를 모아 레벨을 올리면 닉네임 옆 휴지 색도 달라져요.

![경험치로 레벨 올리기 배너의 내 경험치 보기와 경험치 안내](/notices/home-20261228/levels.png)

## 내 순위가 보이지 않으면 맨 아래를 보세요

‘경험치 랭킹’에서 1~10위, 11~50위, 51~100위를 나눠 볼 수 있어요. ‘등급 안내’를 누르면 휴지 색이 바뀌는 레벨도 알 수 있어요.

로그인하고 랭킹 공개에 동의했다면, 내 순위가 보고 있는 구간 밖에 있을 때 맨 아래에 ‘나’로 표시돼요. 예시 계정 ‘동네탐험가’는 27위라서 1~10위 탭에서도 내 순위를 바로 확인할 수 있어요.

![가상 닉네임으로 구성한 예시 랭킹. 1~10위 목록 아래 고정된 27위 동네탐험가](/notices/home-20261228/ranking.png)

## 기존 지도도 그대로 이용할 수 있어요

휴대폰에서는 맨 아래의 ‘홈’, ‘지도’, ‘지역별’을 눌러 화면을 오갈 수 있어요. 지도에서 화장실을 찾다가 홈으로 돌아올 때는 맨 왼쪽 집 모양 아이콘을 누르세요.

PC에서는 화면 상단에서 ‘지도’를 누르면 지도를 움직여 주변 화장실을 찾을 수 있어요. 다른 지역을 둘러보고 싶다면 ‘지역별 지도’에서 시·도와 시·군·구를 차례로 선택해 보세요.

![상단의 지도와 지역별 지도 버튼](/notices/home-20261228/nav.png)', CHAR(13), '')
  AND existing.announcement_id IS NULL;

UPDATE announcement_revision SET revision = revision + 1 WHERE singleton_id = 1;
