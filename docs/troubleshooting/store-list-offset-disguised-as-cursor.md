# '대용량 대비 커서 페이징'이 실제로는 전체 조회 후 메모리 정렬이었어요

## 문제 (왜 중요했나)

README는 매장 목록을 "대용량 트래픽에 대비한 위치 기반 커서 페이징"이라고 소개했어요. 실제로는 매 요청 모든 매장을 메모리로 읽어 정렬한 뒤 offset으로 잘랐어요. 매장 수가 늘면 요청마다 비용이 커지고, 페이지 사이에 매장이 추가·삭제되면 같은 매장이 두 번 나오거나 빠졌어요. 문서와 코드가 다르면 리뷰어·면접관이 가장 먼저 의심하는 부분이에요.

## 분석

- 원인
  - `README.md:26` — 커서 페이징 주장.
  - `backend/src/main/kotlin/com/gy/smartorder/store/StoreService.kt:65-81` — `storeRepository.findAll()` → 하버사인 계산 → `sortedBy` → `drop(offset).take(pageSize)`.
  - `backend/src/main/kotlin/com/gy/smartorder/common/CursorUtils.kt:5-25` — 커서는 `{"offset":N}`의 Base64.
- 재현: 3개 매장 중 첫 페이지(2개)를 받은 뒤 사용자 바로 옆에 매장을 하나 추가하고 다음 페이지를 요청 → 수정 전에는 2번 매장이 다시 나왔어요(`StoreServiceTest` "페이지 사이에 더 가까운 매장이 생겨도…" 실패).
- 대안 비교와 선택: [ADR 0004](../adr/0004-db-keyset-cursor-for-store-list.md). PostGIS 없이 H2/PostgreSQL 양쪽에서 도는 SQL로 거리 계산 + (거리, id) keyset 커서를 골랐어요.
- 진행 중 발견: 처음엔 거리 식을 캐스팅하지 않아 H2에서 다음 페이지에 직전 마지막 행이 다시 나왔어요(3건 실패). H2가 `6371000.0` 리터럴과의 곱을 Double보다 정밀한 타입으로 계산해서, 커서로 돌아온 Double 값과 비교하면 같은 행이 "더 큰 값"이 됐어요. `CAST(... AS DOUBLE PRECISION)`으로 고정해 해결했어요.

## 조치

- `StoreRepository.findNearestFirstPage` / `findNearestAfter`(native SQL, `ORDER BY distance, id LIMIT pageSize+1`).
- `CursorUtils`: `StoreCursor(lastDistance, lastId)`를 URL-safe Base64로 인코딩. 깨진·예전 커서는 첫 페이지.
- `StoreService.getStores`: 페이지 id만 `findAllById`로 로드. 응답 형식(`result`/`meta.nextCursor`/`meta.hasNext`)은 그대로.
- 테스트: `StoreServiceTest` 3건 추가, `CursorUtilsTest`를 새 커서 형식으로 교체(5건).

## 결과

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| 요청당 JVM으로 읽는 매장 엔티티 | 전체 매장(코드 근거) | 페이지 크기만큼(코드 근거) |
| 페이지 사이 매장 추가 시 중복 테스트 | 실패(2번 매장 중복) | 통과 |
| `StoreServiceTest` | 17건 중 1건 실패 | 17건 모두 통과 |
| PostgreSQL 16에서 같은 SQL 실행 | - | 첫 페이지 → 다음 페이지가 중복 없이 이어짐, 계획은 `Seq Scan` → `Sort` → `Limit` |
| 응답 시간·DB 부하 | 미측정 | 미측정 |

측정 방법: `./gradlew test --tests "*StoreServiceTest*" --tests "*CursorUtilsTest*"`. PostgreSQL은 `postgres:16-alpine` 컨테이너에 `V1__init.sql`을 적용하고 매장 12개를 넣은 뒤 psql로 쿼리와 `EXPLAIN`을 실행했어요. 성능을 재려면 매장 1만/10만 개를 넣고 k6 등으로 `GET /stores`의 p95를 수정 전·후 비교하면 돼요.

남은 한계: 거리식은 인덱스를 못 타서 DB는 여전히 매장 전체를 훑어요. 매장 수가 많아지면 PostGIS KNN 인덱스나 반경 필터가 필요해요.
