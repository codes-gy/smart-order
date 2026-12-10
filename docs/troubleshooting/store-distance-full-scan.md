# 거리순 매장 목록이 매 요청 매장 전체를 훑어 정렬했어요

## 문제

`GET /stores?lat&lng`는 첫 화면에서 가장 많이 불리는 API예요. 1차에서 정렬을 DB로 옮겼지만 거리 식은 인덱스를 못 타서, 매장이 늘수록 매 요청 비용이 매장 수에 비례해 늘어나는 구조였어요(README "알려진 한계").

## 분석

- 원인: `StoreRepository`의 거리 서브쿼리가 `FROM store s`에 조건이 없어 모든 행에 하버사인을 계산하고 정렬했어요. `idx_store_lat_lng`는 V1에 있었지만 조건이 없으니 쓰일 수 없었어요.
- 재현: 매장 10,000개(PostgreSQL 16)에서 `EXPLAIN (ANALYZE)` → `Seq Scan on store (rows=10000) → Sort (top-N heapsort)`, 실행 4.2~4.6ms(첫 페이지), 5페이지 8.1~15.5ms.
- 대안 비교와 선택: [ADR 0013](../adr/0013-store-distance-search-with-lat-lng-bounding-box.md) — PostGIS KNN 대신 기존 인덱스로 위경도 사각형 + 반경 확장.

## 조치

- `GeoUtils.boundingBox`, `StoreRepository.findNearestWithin`(사각형 + 반경 + keyset), `StoreService.findNearestRows`(3km에서 시작해 4배씩 확장). 4차 PR.
- 정확성 테스트 `StoreDistanceSearchTest`, `GeoBoundingBoxTest`.

## 결과

| 지표(매장 10,000개, 실행 시간 중앙값, 2회) | 수정 전 | 수정 후 |
|---|---|---|
| 강남역 첫 페이지 | 4.34 / 4.58 ms | 0.40 / 0.42 ms |
| 대구 첫 페이지 | 4.45 / 4.21 ms | 0.32 / 0.28 ms (쿼리 2번 합) |
| 희소 지역 첫 페이지 | 4.93 / 4.81 ms | 1.62 / 1.65 ms (쿼리 4번 합) |
| 강남역 5페이지 | 8.12 / 15.47 ms | 0.82 / 0.85 ms |
| 읽은 행(강남역) | 10,000 (Seq Scan) | 171 (Bitmap Index Scan) |

측정 방법: `load-test/store-distance/seed-10k-stores.sql`(고정 시드)을 Flyway 스키마에 넣고 `python load-test/store-distance/bench.py`. 각 쿼리를 `EXPLAIN (ANALYZE)` 21번, 첫 회 제외 중앙값. 환경: 개발 PC 1대, Docker Desktop(12 CPU), PostgreSQL 16.4. 전후 결과 순서가 같은지 함께 확인했어요. 앱 전체 응답 시간·동시 부하는 다시 재지 않았어요.
