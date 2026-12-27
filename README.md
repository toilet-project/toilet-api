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

`GET /api/v1/growth/ranking`은 현재 랭킹 공개에 동의한 활성 회원만 누적 경험치순으로 집계합니다. `range`는 `1-10`(기본), `11-50`, `51-100`을 지원합니다. 같은 경험치는 공동 등수로 한 구간에 표시하고 다음 순위는 인원 수만큼 건너뜁니다. 동점자가 많으면 각 구간을 회원 번호순으로 최대 100명까지 제한합니다. 참여 중인 로그인 회원이 응답 목록에 없을 때만 별도의 본인 행을 제공합니다. 닉네임·순위·레벨과 본인 여부만 반환하며 이메일, 연락처 형태의 이름 등은 ‘사용자’로 대체합니다. 원본 경험치와 회원 번호는 응답에 담지 않고 공유 캐시와 브라우저 저장을 금지합니다.

### 랭킹 공개 동의

- 기존 회원과 신규 회원 모두 설정 기본값은 ON이며 동의 기록은 생성하지 않습니다. 로그인과 필수 약관 동의는 공개 동의를 대신하지 않습니다.
- `GET /api/v1/auth/me`의 `rankingConsentPending`은 활성 회원이 필수 동의를 완료하고 랭킹 설정을 켠 상태에서 현재 선택 정책에 동의하지 않았을 때만 참입니다.
- `GET /api/v1/auth/consents/ranking`은 로그인한 회원의 `enabled`(설정), `agreed`(현재 정책 동의), `version`, `contentPath`를 반환합니다. 공개 여부는 설정과 동의가 모두 참일 때만 성립합니다.
- `PUT /api/v1/auth/consents/ranking`은 `{"enabled":true,"version":"1.0","expectedUserId":"7","expectedNickname":"토몽"}` 형식으로 보냅니다. 공개할 닉네임과 정책을 먼저 보여 주고 별도로 동의를 받습니다. 공개 제한 대상 이름의 경우 `expectedNickname`은 ‘사용자’입니다. 로그인 계정이나 정책 버전이 바뀌거나 동의 직전 공개 닉네임이 달라지면 409를 반환합니다. 화면을 새로 확인하고 다시 동의해야 합니다. 요청 본문을 로그에 남기지 않습니다.
- `enabled:false`는 참여 해제 및 공개 동의 철회입니다. 계정과 정책 버전이 맞으면 닉네임이 달라졌어도 처리합니다. 개인 경험치와 레벨은 유지합니다. 탈퇴 후 복구한 계정도 다시 동의해야 공개됩니다.
- 정책을 개정할 때는 기존 `RANKING_PUBLICATION` 문서를 비활성화하고 새 버전을 등록합니다. 유효한 선택 정책이 없거나 둘 이상이면 집계하지 않습니다. 정책 변경 후 과거 동의를 승계하지 않습니다.

#### 배포와 중단 순서

1. 운영 승인 후 임시 연결을 종료하고 V46을 적용합니다. 새 선택 문서는 비활성으로 등록됩니다. 기존 API에서 새 정책 키를 해석할 수 없으므로 이 단계에서는 활성화하지 않습니다.
2. 모든 API 인스턴스를 새 버전으로 교체하고 공개 고지와 웹 동의 화면을 확인합니다. Compose의 `.growth.env`를 보존하는 배포 경로를 사용합니다. 기존 일반 배포 경로는 이 설정을 보존하지 않습니다. 실제 실행 중인 모든 인스턴스에서 `GROWTH_ENABLED=true`와 현재 성장 정책 스냅샷을 확인합니다.
3. 공개 시행 승인 후 한국 시간 DB 세션에서 [활성화 SQL](scripts/activate-ranking-publication.sql)을 별도로 실행합니다. 현재 성장 스냅샷이 존재하고 다른 활성 버전이 없을 때만 선택 문서 1.0을 활성화하며 그날을 시행일로 기록합니다. 재실행해도 활성 문서의 시행일은 바뀌지 않습니다. 활성 문서가 정확히 한 건인지 확인합니다. 성장 기능이 꺼졌거나 스냅샷이 없으면 새 동의를 받지 않습니다.
4. 중단 시 해당 정책의 `active`를 먼저 `FALSE`로 전환하고 목록이 비어 있는지 확인합니다. 기존 참여자는 여전히 철회할 수 있습니다. 동의 기록이 생긴 이후에는 `RANKING_PUBLICATION`과 `RANKING_SETTINGS`를 모두 읽을 수 있는 호환 API 이미지를 유지합니다. 회원·동의 기록과 스키마는 삭제하지 않습니다. 같은 정책을 다시 활성화하면 미철회 동의가 다시 적용되므로 재동의가 필요할 때는 문서 버전을 올립니다.

배포 전 검수 전용 `homeRankLivePreviewJar`는 최대 2시간 동안 기존 마스킹 순위 10명과 지역 인기 목록만 허용합니다. 읽기 전용 트랜잭션과 SQL 허용 목록을 확인하며 로그인, 범위 변경, 본인 행과 동의 저장을 지원하지 않습니다. 운영 앱을 시작하거나 마이그레이션을 실행하지 않습니다. 신규 정책 등록 이후 이 프리뷰의 경험치 목록은 비어 있습니다.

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
