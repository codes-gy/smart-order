# 부하 테스트: 출근 시간 시나리오

> 2026-12-05 로컬 Docker 환경에서 한 번씩 실행한 결과예요. 운영 환경 성능을 뜻하지 않아요.

## 시나리오

`load-test/rush-hour.js` (k6). 한 번의 반복(iteration)이 고객 한 명의 주문이에요.

1. 매장 목록 `GET /stores?lat&lng&limit=10` (비로그인)
2. 메뉴 `GET /stores/{id}/categories` → `GET /menus?categoryId=` (비로그인)
3. 주문 생성 `POST /orders` (회원 토큰, 매번 새 `X-Idempotency-Key`, 아메리카노 + 아이스 옵션)
4. 결제 `POST /payments/confirm` (2026-12-27 추가. 결제된 주문만 매장에 보여서 넣었고, 아래 측정값은 이 단계가 없던 때의 결과예요)
5. 매장 수락 `PATCH /orders/{id}/status`, `ACCEPTED`로 변경 (매장 토큰)

부하 모양(`ramping-arrival-rate`): 초당 5회에서 30초 동안 피크(`PEAK_RPS`)까지 올리고, 60초 유지, 15초 동안 0으로. 매장 3개 중 무작위, 회원 50명을 돌려 써요(`setup()`에서 `/auth/signup`으로 생성).

## 환경

| 항목 | 값 |
|---|---|
| PC | AMD Ryzen 5 7600 (6코어 12스레드), RAM 64GB, Windows 11 Pro |
| Docker | Docker Desktop, 12 CPU / 메모리 한도 약 31GB |
| 백엔드 | 호스트에서 jar 직접 실행, Amazon Corretto 25, `local` 프로필(ddl-auto update), SQL 로그 끔, 인스턴스 1대, 기본 설정(Tomcat·HikariCP 기본값) |
| DB | `postgres:16-alpine` 컨테이너(기본 설정) |
| Redis | `redis:7-alpine` 컨테이너, SSE 전달 방식 `redis` |
| k6 | `grafana/k6:1.0.0` 컨테이너, `host.docker.internal`로 백엔드 호출 |
| 데이터 | 매장 3개(카테고리 1, 메뉴 2, 옵션 그룹 1). 아래 두 실행 전에 같은 시나리오를 한 번씩 더 돌려 주문이 누적돼 있었어요(30회 실행 시작 시 약 15,000건, 150회 실행 시작 시 약 17,500건, 끝난 뒤 29,981건) |

k6와 백엔드·DB가 같은 PC에서 CPU를 나눠 쓰므로 수치는 낙관적이지도 비관적이지도 않은 "개발 PC 기준"이에요.

## 실행 방법

```bash
# 1) 의존 서비스와 백엔드
docker run -d --name so-pg -e POSTGRES_PASSWORD=pw -e POSTGRES_DB=smartorder_e2e -p 25132:5432 postgres:16-alpine
docker run -d --name so-redis -p 25179:6379 redis:7-alpine
cd backend && ./gradlew bootJar
SPRING_PROFILES_ACTIVE=local DB_DRIVER_CLASS_NAME=org.postgresql.Driver \
DB_URL=jdbc:postgresql://localhost:25132/smartorder_e2e DB_USERNAME=postgres DB_PASSWORD=pw \
REDIS_HOST=localhost REDIS_PORT=25179 JWT_SECRET=<32바이트 이상> SERVER_PORT=25180 \
SPRING_JPA_SHOW_SQL=false LOGGING_LEVEL_ORG_HIBERNATE_SQL=info LOGGING_LEVEL_ORG_HIBERNATE_ORM_JDBC_BIND=info \
java -jar build/libs/smart-order-0.0.1-SNAPSHOT.jar

# 2) 시드(매장·메뉴·매장 계정). ADMIN 승격에 psql을 써요.
node scripts/local/seed.mjs --api http://localhost:25180 \
  --psql "docker exec so-pg psql -U postgres -d smartorder_e2e" --stores 3 > /tmp/seed/seed.json

# 3) k6
docker run --rm -i -v "$PWD/load-test:/scripts" -v "/tmp/seed:/seed" grafana/k6:1.0.0 run \
  -e BASE_URL=http://host.docker.internal:25180 -e SEED=/seed/seed.json -e PEAK_RPS=150 \
  --summary-trend-stats="avg,med,p(95),p(99),max" /scripts/rush-hour.js
```

## 결과

### 피크 초당 30회 (`PEAK_RPS=30`)

| 지표 | 값 |
|---|---|
| 완료한 주문 흐름(반복) | 2,549 (평균 23.8회/초) |
| HTTP 요청 | 12,798 (평균 119.6건/초), 실패 0% |
| 체크 | 12,745 / 12,745 통과 |

| 단계 | 평균 | 중앙값 | p95 | p99 | 최대 |
|---|---|---|---|---|---|
| 매장 목록 | 4.08ms | 3.8ms | 5.43ms | 10.14ms | 28.38ms |
| 카테고리 | 2.74ms | 2.52ms | 3.76ms | 7.1ms | 13.49ms |
| 메뉴 | 4.02ms | 3.74ms | 5.51ms | 9.06ms | 26.46ms |
| 주문 생성 | 10.24ms | 9.61ms | 13.25ms | 21.52ms | 51.78ms |
| 매장 수락 | 8.63ms | 8.05ms | 11.56ms | 19.44ms | 45.31ms |

### 피크 초당 150회 (`PEAK_RPS=150`)

| 지표 | 값 |
|---|---|
| 완료한 주문 흐름(반복) | 12,443 (평균 115.2회/초), 버려진 반복 6 |
| HTTP 요청 | 62,268 (평균 576.6건/초), 실패 0% |
| 체크 | 62,215 / 62,215 통과 |

| 단계 | 평균 | 중앙값 | p95 | p99 | 최대 |
|---|---|---|---|---|---|
| 매장 목록 | 9.7ms | 4.72ms | 34.58ms | 57.13ms | 203.98ms |
| 카테고리 | 8.07ms | 3.47ms | 31.08ms | 53.67ms | 137.75ms |
| 메뉴 | 10.38ms | 5.51ms | 34.99ms | 58.45ms | 124.76ms |
| 주문 생성 | 21.2ms | 14.76ms | 55ms | 77.79ms | 173.9ms |
| 매장 수락 | 18.25ms | 12.65ms | 48.24ms | 68.69ms | 127ms |

반복 시간(4단계 합계, k6 측) p95 195.92ms, 최대 19.72s. 최대값이 튄 반복이 몇 건 있었지만 응답 시간 최대값(203.98ms)과 맞지 않아, k6 쪽 VU 대기나 Docker 네트워크 지연으로 보여요(원인 미확인).

### 참고: 같은 조건 이전 실행

단계별 임계값을 넣기 전 같은 `PEAK_RPS=150` 실행에서 HTTP 62,243건 중 5건(모두 매장 목록)이 실패로 집계됐어요. 그 시간대 백엔드 로그에는 에러가 없었고, 반복 최대 시간이 30.02s여서 k6 쪽 연결 시간 초과로 보이지만 원인은 확인하지 못했어요. 다시 실행한 위 결과에서는 실패 0건이었어요.

## 해석과 한계

- 이 PC에서 초당 약 115건의 주문 흐름(요청 약 576건/초)까지 오류 없이 처리했어요. 피크를 5배로 올리자 p95가 주문 생성 13ms → 55ms, 조회 5ms → 35ms로 늘었어요. 어디가 먼저 병목인지(DB 커넥션 풀 10개, Tomcat 스레드, CPU)는 측정하지 않았어요.
- 매장이 3개뿐이라 매장 목록의 거리 정렬(매 요청 전체 스캔, [ADR 0004](adr/0004-db-keyset-cursor-for-store-list.md))의 비용이 거의 드러나지 않아요. 매장 수를 늘린 측정은 하지 않았어요.
- SSE 구독자는 부하에 넣지 않았어요. 동시 구독 수에 따른 메모리·연결 한계는 미측정이에요.
- 백엔드 1대만 측정했어요. 두 대 + Redis 전달은 기능 테스트만 했어요([ADR 0007](adr/0007-redis-pubsub-sse-relay-after-commit.md)).
