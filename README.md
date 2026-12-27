# 급똥 API

급똥 서비스의 공중화장실 조회 REST API입니다.

- 서비스: <https://geupddong.com>
- 운영 API: <https://api.geupddong.com>
- 상태 확인: <https://api.geupddong.com/api/health>
- API 명세: [docs 저장소](https://github.com/toilet-project/docs/blob/main/api_spec.md)

## 제공 기능

- 지도 Bounding Box·줌 레벨 기반 화장실 마커 및 클러스터 조회
- 화장실 상세 정보 조회
- 표준 성공/오류 응답

### 홈 인기 화장실과 경험치 랭킹

`GET /api/v1/toilets/popular?sigunguCode=11110`은 현행 시군구 코드 5자리를 받습니다. 공개 시설 중 오늘을 포함한 한국 시간 30일 조회수, 공개 리뷰 수, 활성 회원의 좋아요 수를 기준으로 각각 최대 10곳을 반환합니다. 리뷰 수가 같으면 평균 평점순입니다. 활동이 없는 시설은 제외하고, 비활성 지표는 빈 배열로 반환합니다.

`GET /api/v1/growth/ranking`은 활성 회원의 누적 경험치 상위 10명에 대해 공동 순위, 레벨, 마스킹한 닉네임과 본인 여부를 반환합니다. 로그인한 회원이 목록에 없을 때만 별도 본인 행을 제공합니다. 공개 응답에서 회원 번호, 원본 닉네임, 이메일과 경험치는 제외합니다. 두 경로는 읽기 전용이고 응답은 공유 캐시에 저장하지 않습니다.

프리뷰 검수 전용 `homeRankLivePreviewJar`는 최대 2시간 동안 공개 목록만 허용합니다. 서버에서 읽기 전용 트랜잭션과 SQL 허용 목록을 확인합니다. 사용자 인증과 본인 행은 지원하지 않으며 운영 앱을 시작하거나 마이그레이션을 실행하지 않습니다.

### 지도 좌표 조회

`GET /api/v1/toilets/map-cell-points?southLat=37.5&northLat=37.6&westLng=126.9&eastLng=127.05`

위도 32~40도, 경도 124~132도 안에서 0.05도 격자에 맞춘 직사각형을 조회합니다. 가로와 세로는 각각 1~4칸이며 경계 위의 시설도 포함합니다. 범위가 잘못되면 400을 반환합니다.

응답은 공개 시설의 `[시설 ID, 위도, 경도, 필터 비트]` 배열입니다. 회원 정보나 번역을 조회하지 않습니다. 클라이언트는 `X-Map-Filter-Schema`가 `3`이고 `X-Map-Point-Count`가 배열 길이와 일치할 때만 결과를 사용합니다. 빈 영역은 `[]`와 개수 `0`으로 반환합니다. 이웃 영역을 합칠 때는 경계에 걸친 시설을 ID 기준으로 한 번만 표시합니다.

### 이름이 필요한 지도 마커 묶음 조회

`GET /api/v1/toilets/map-cell?batch=true&southLat=37.5&northLat=37.6&westLng=126.9&eastLng=127.05`

`batch=true`를 지정하면 위와 같은 격자에서 최대 6칸을 한 번에 조회합니다. 가로와 세로는 각각 4칸 이하이며 3×2, 2×3, 4×1 등이 가능합니다. 응답에는 공개 마커, 필터 비트, 표시 그룹과 번역 이름만 포함합니다. `translations`의 각 언어에는 `name`만 있습니다. `meta.total_count`와 `meta.result_count`는 모두 `toilets` 배열 길이와 일치합니다.

옵션을 생략하면 기존 단일 영역 조회를 사용합니다. 이때 위도와 경도의 폭은 각각 최대 0.05도이며 격자 정렬은 필요하지 않습니다.

### 공개 지도와 평점의 실데이터 비교

`./gradlew -I scripts/map-live-preview.init.gradle mapLivePreviewJar`로 별도 검증용 실행 파일을 만듭니다. 이 실행기는 위의 좌표와 이름 묶음 조회 및 `GET /api/v1/toilets/reviews/summaries?ids=1,2`만 제공합니다. 리뷰 공개가 활성화된 환경에서만 사용합니다. 운영 애플리케이션과 마이그레이션, 스케줄러를 시작하지 않습니다.

- `127.0.0.1`에서만 수신합니다. `MAP_PREVIEW_PORT`, `MAP_PREVIEW_EXPIRES_AT`(최대 2시간 이내의 UTC 시각), `MAP_PREVIEW_TOKEN`(임의의 64자리 소문자 16진수)을 프로세스 환경으로 전달합니다. 요청 헤더 `X-Map-Preview-Key`로 키를 확인합니다.
- DB 접속에는 `TOILET_READER_HOST`, `TOILET_READER_PORT`, `TOILET_READER_DATABASE`, `TOILET_READER_USERNAME`, `TOILET_READER_PASSWORD`를 사용합니다. 연결마다 MySQL의 읽기 전용 상태를 검사하고 허용된 공개 조회문만 실행합니다. 키와 접속 정보를 파일이나 로그에 남기지 않습니다.
- 실데이터를 외부 프리뷰에 연결하려면 대상과 공개 범위를 확인하고 별도 승인을 받습니다. 내부 응답 시간은 실제 브라우저나 Worker 속도와 구분합니다.

## 기술 및 실행 환경

- Java 21 (Eclipse Temurin), Spring Boot, MySQL, Docker
- 운영 환경은 Mini PC의 Docker Compose에서 Nginx 뒤 내부 포트로 실행됩니다.
- 데이터베이스 및 외부 API 설정은 환경 변수로만 주입하며 `.env`는 커밋하지 않습니다.

## 배포

`main` 반영 시 GitHub Actions가 Docker 이미지를 빌드·배포하고 Mini PC에서 컨테이너를 갱신합니다.
배포 구성과 환경 변수 이름은 [운영 문서](https://github.com/toilet-project/docs/blob/main/operations.md)를 참고하세요.
