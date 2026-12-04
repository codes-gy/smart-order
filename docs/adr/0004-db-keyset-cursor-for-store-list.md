# 0004. 거리순 매장 목록은 DB에서 거리를 계산하고 (거리, id) keyset 커서로 페이징한다

- 상태: 채택
- 날짜: 2026-12-04

## 맥락

`GET /stores?lat&lng&cursor&limit`는 README에서 "대용량 대비 위치 기반 커서 페이징"이라고 소개했지만, 실제로는 매 요청 `storeRepository.findAll()`로 모든 매장을 읽어 메모리에서 거리 정렬한 뒤, offset을 Base64로 감싼 커서로 잘랐어요. 사실상 offset 페이징이라 매장 수에 비례해 요청마다 엔티티를 전부 로드하고, 페이지 사이에 매장이 추가되면 중복·누락이 생겼어요([문제 해결 기록](../troubleshooting/store-list-offset-disguised-as-cursor.md)).

local/test는 H2(MODE=PostgreSQL), prod는 PostgreSQL + Flyway라서 두 DB에서 같은 SQL이 돌아야 해요. PostGIS는 설치돼 있지 않아요. 프론트는 아직 매장 API를 mock으로 쓰고 커서를 불투명한 문자열로만 다뤄요.

## 결정

- `StoreRepository`에 native 쿼리 두 개를 둬요(첫 페이지, 다음 페이지). 하버사인 거리를 SQL(`SIN`, `COS`, `ASIN`, `SQRT`, `POWER`, `RADIANS`, `LEAST`)로 계산하고 `ORDER BY distance, id LIMIT pageSize+1`로 필요한 만큼만 읽어요.
- 다음 페이지는 `WHERE distance > :d OR (distance = :d AND id > :id)`로 직전 페이지 마지막 행 바로 뒤부터 읽어요.
- 거리는 `CAST(... AS DOUBLE PRECISION)`으로 고정해요. H2는 리터럴과의 곱을 더 정밀한 숫자 타입으로 계산해, 커서로 돌려받은 Double과 다시 비교할 때 같은 행이 "더 큰 값"이 되어 중복이 생겼어요(테스트로 확인).
- 커서는 `{"d":<거리>,"id":<id>}`를 URL-safe Base64로 인코딩해요. 깨진 커서나 예전 offset 커서는 첫 페이지로 취급해요.
- 엔티티는 해당 페이지 id만 `findAllById`로 읽어요.

## 검토한 대안

| 대안 | 장점 | 단점 | 고르지 않은 이유 |
|---|---|---|---|
| DB 계산 + keyset 커서 (채택) | 전체 엔티티를 메모리로 올리지 않음, 페이지 사이 변경에도 중복·누락 없음, 추가 확장 불필요 | 거리식이 인덱스를 못 타서 DB는 store 전체를 훑고 top-N 정렬해요 | - |
| PostGIS `geography` + KNN(`<->`) 인덱스 | 진짜로 인덱스를 타는 최근접 검색 | 확장 설치·마이그레이션 필요, H2 테스트와 호환 안 됨 | 테스트 환경(Testcontainers 등)부터 바꿔야 해 범위가 커요 |
| 반경(bounding box) 필터 + 기존 `idx_store_lat_lng` | 인덱스로 후보를 줄여요 | "가까운 순 전체 목록"이 아니라 반경 밖 매장이 안 보여요 — API 의미가 바뀜 | 프론트 계약을 바꿔야 해요. 다음 계획으로 남겨요 |
| offset 페이징을 DB로(`OFFSET`) | 구현이 가장 쉬움 | 중복·누락 문제는 그대로, 뒤 페이지일수록 느려요 | "커서 페이징"이라는 주장과 맞지 않아요 |
| 지금 구조 유지 + README만 정정 | 코드 변경 없음 | 문제(전체 로드, 중복)가 남아요 | 구현이 충분히 작아서 고쳤어요 |

## 결과

- `StoreServiceTest`에 3건 추가: 페이지 사이에 더 가까운 매장이 생겨도 중복·누락 없음(수정 전 실패), 같은 거리는 id 순으로 한 번씩, 깨진 커서는 첫 페이지.
- PostgreSQL 16 컨테이너에서 같은 SQL을 실행해 첫 페이지·다음 페이지 결과가 이어지는 것과, 실행 계획이 `Seq Scan on store` → `Sort` → `Limit`인 것을 확인했어요(psql 직접 실행, JDBC 바인딩 경로는 H2에서만 테스트).
- 응답 지연·DB 부하 수치는 미측정이에요. 매장 수가 많아지면 PostGIS KNN이나 반경 필터가 필요해요.
