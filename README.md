# ☕ 카페 실시간 선주문 & 픽업 플랫폼 (smart-order)

> 출근 시간 선주문·매장 주문 큐·SSE 주문 추적을 갖춘 Kotlin/Spring Boot 백엔드 + Next.js PWA 프론트. 1~4차에 걸쳐 권한·동시성·주문 검증·토큰 무효화·환불 흐름을 고치고, mock이던 프론트를 실제 API에 연결했어요. 백엔드 테스트 262건(Redis·PostgreSQL 필요 포함) 통과, 로컬 부하 테스트에서 초당 약 115건 주문 흐름을 오류 없이 처리(2026-12-05, 개발 PC 1대).

**바쁜 출근 시간, 기다림 없는 간편한 음료 주문!**
출근 시간대 주문을 받아 처리하고, 매장의 조리/픽업 상태를 실시간(SSE)으로 고객에게 알려 주는 스마트오더 플랫폼이에요.

<!-- TODO: 시연 GIF/스크린샷을 docs/images/ 에 추가하고 여기에 연결하세요 (현재 저장소에 이미지 없음) -->

---

## 맡은 부분

<!-- TODO: 본인이 맡은 범위를 적어 주세요. 커밋 기록상 기여자가 여러 명이라 자동으로 판단하지 않았어요. -->
확인 필요 — 저장소 커밋 작성자는 여러 명이에요(`git shortlog -sn`).

---

## 핵심 문제와 해결

| 문제 | 해결 (ADR) | 결과 (문제 해결 기록) |
|---|---|---|
| 매장 관리자(STORE_ADMIN) 토큰의 storeId가 회원 API에서 memberId로 쓰여, 같은 번호 회원의 정보 조회·탈퇴·주문·결제가 가능했어요 | 회원 전용 경로를 USER/ADMIN 역할로 제한 ([ADR 0001](docs/adr/0001-role-rules-for-member-and-admin-endpoints.md)) | STORE_ADMIN 403, 테스트 6건 중 5건 실패 → 전부 통과 ([기록](docs/troubleshooting/store-admin-token-used-as-member.md)) |
| 로그인한 누구나(SMS 게스트 포함) 매장과 매장 관리자 계정을 만들 수 있었어요 | `POST /stores`를 ADMIN 전용으로 ([ADR 0001](docs/adr/0001-role-rules-for-member-and-admin-endpoints.md)) | 게스트 토큰 `POST /stores` → 403 ([기록](docs/troubleshooting/store-creation-open-to-any-user.md)) |
| SMS 인증번호 4자리에 시도 횟수·요청 제한이 없어 대입 공격이 가능했어요 | Redis 고정 윈도 카운터로 코드당 5회, 번호·IP별 발송/검증 한도 ([ADR 0002](docs/adr/0002-sms-otp-attempt-and-rate-limits-in-redis.md)) | 로컬 실행: 6번째 발송 429, 6번째 검증 429 ([기록](docs/troubleshooting/sms-otp-brute-force.md)) |
| 주문 상태를 아무렇게나 바꿀 수 있어 PICKED_UP을 반복하면 스탬프가 계속 쌓였고, 취소해도 쿠폰·스탬프가 돌아오지 않았어요 | `OrderStatus` 전이 표 + 취소 시 리워드 복원 ([ADR 0003](docs/adr/0003-order-status-transition-table.md)) | 주문당 적립 1회, 테스트 5건 실패 → 전부 통과 ([기록](docs/troubleshooting/order-status-transition-stamp-farming.md)) |
| "커서 페이징" 매장 목록이 실제로는 전체 조회 + 메모리 정렬 + offset이었어요 | DB에서 거리 계산 + (거리, id) keyset 커서 ([ADR 0004](docs/adr/0004-db-keyset-cursor-for-store-list.md)) | 페이지 사이 매장 추가 시 중복 제거. 매장 3개 기준 p95 5.43ms(30회/초)·34.58ms(150회/초) ([기록](docs/troubleshooting/store-list-offset-disguised-as-cursor.md), [부하 테스트](docs/load-test.md)) |
| 쿠폰·스탬프를 읽고-검사하고-고치는 구조라 동시 주문에서 두 번 쓰이고, 동시 적립은 사라졌어요 | 조건부 UPDATE 한 문장(`... where used_at is null`, `stamp_count >= 10`) ([ADR 0005](docs/adr/0005-conditional-update-for-coupon-and-stamp.md)) | 16스레드: 쿠폰 사용 10회 → 1회, 적립 16건 중 2건 → 16건 (H2·PostgreSQL 16) ([기록](docs/troubleshooting/coupon-stamp-race.md)) |
| 같은 멱등성 키로 동시에 주문하면 진 요청이 500이었어요 | 경합 뒷처리를 주문 트랜잭션 밖으로 ([ADR 0006](docs/adr/0006-idempotent-order-recovery-outside-transaction.md)) | 8건 동시: 500 5건 → 모두 201, 주문 1건 ([기록](docs/troubleshooting/idempotency-key-race-500.md)) |
| 같은 멱등성 키로 다른 내용의 주문이 와도 처음 주문을 성공으로 돌려줬어요 | 요청 지문(정렬 후 SHA-256)을 주문에 저장해 비교하고, 다르면 409 `IDEMPOTENCY_KEY_REUSED` ([ADR 0015](docs/adr/0015-idempotency-request-fingerprint.md)) | 내용이 다른 8건 동시: 전에는 모두 201, 지금은 201 1건, 409 7건, 주문 1건 |
| 수량 상한이 없어 4,500원 메뉴를 477,219개 주문하면 금액이 넘쳐 0원 주문이 되고, 그대로 결제가 승인됐어요 | 항목 수량 99개, 주문 항목 50개 상한, Long 계산과 범위 확인, DB CHECK ([ADR 0016](docs/adr/0016-order-quantity-and-amount-limits.md)) | 같은 요청이 201(0원)에서 400으로. 금액이 넘치면 400 `ORDER_AMOUNT_OUT_OF_RANGE` |
| 결제에 실패하거나 화면을 떠나면 주문이 `PENDING`으로 남아 매장 큐에 보이고, 쿠폰과 스탬프는 쓴 채로 묶였어요 | 결제 전 상태(`PAYMENT_PENDING`)와 10분 결제 기한, 행 잠금으로 만료와 결제 승인을 한 줄로 ([ADR 0017](docs/adr/0017-unpaid-order-state-and-expiry.md)) | 결제와 만료와 취소를 동시에 보내도 하나만 성공하고 쿠폰과 스탬프는 한 번만 복원(PostgreSQL 16) |
| SSE가 커밋 전에 나가고, 서버가 여러 대면 다른 서버 구독자에게 가지 않았어요 | 커밋 뒤 Redis Pub/Sub으로 모든 서버에 전달 ([ADR 0007](docs/adr/0007-redis-pubsub-sse-relay-after-commit.md)) | 서버 두 대: B 변경 → A 구독자 0회 → 1회, 롤백 시 미전송 ([기록](docs/troubleshooting/sse-before-commit-and-single-instance.md)) |
| 프론트가 전부 mock이라 백엔드를 부른 적이 없고, 토큰 갱신·메뉴 필드·SSE 인증이 백엔드와 어긋났어요 | 실제 API 호출 + 계약 차이는 `mappers.ts` 한 곳에서 ([ADR 0008](docs/adr/0008-frontend-calls-backend-through-mappers.md)) | 프론트 api 모듈로 로컬 백엔드 주문→픽업 계약 테스트 통과, 단위 테스트 13건 ([기록](docs/troubleshooting/frontend-mock-contract-mismatch.md)) |
| 주문 시 매장 영업 상태·메뉴 소속·숨김 메뉴·옵션 구조를 보지 않았어요 | 409 `STORE_NOT_OPEN`/`ORDER_VALIDATION_FAILED`, 400 `INVALID_OPTIONS` | 테스트 9건 중 8건 실패 → 통과 ([기록](docs/troubleshooting/order-validation-store-menu-options.md)) |
| 카테고리 `order` 컬럼이 SQL 예약어라 카테고리·메뉴 API가 실제 DB에서 SQL 오류였어요 | 컬럼명 인용(마이그레이션과 일치) | PostgreSQL에 카테고리·메뉴 생성 성공 ([기록](docs/troubleshooting/category-order-reserved-word.md)) |
| 로그아웃·탈퇴 뒤에도 액세스 토큰이 최대 1시간 동안 통했어요 | 로그아웃·탈퇴 시각을 Redis에 두고 그 전에 발급된 회원 액세스·리프레시 토큰 거부, Redis 장애 시 거부(503) ([ADR 0009](docs/adr/0009-revoke-member-tokens-by-redis-timestamp-fail-closed.md)) | 로그아웃·탈퇴 뒤 `GET /members/me` 200 → 401, Redis 불가 시 503. 회원 요청당 Redis GET 1회(로컬 Docker 평균 0.62~0.74ms) ([기록](docs/troubleshooting/access-token-valid-after-logout.md)) |
| 휴대폰에서 로그아웃하면 태블릿까지 모든 기기가 끊겼어요 | 리프레시 토큰 jti를 기기 세션으로 Redis에 등록, 기기별 로그아웃은 그 세션만 삭제, `logout-all`은 기존 시각 블랙리스트 ([ADR 0010](docs/adr/0010-device-sessions-by-refresh-token-jti.md)) | 한 기기 로그아웃 뒤 그 기기 401·다른 기기 200, 요청당 Redis 왕복 1회 유지(MGET) |
| 매장 비밀번호를 바꿔도 이미 받은 매장 토큰이 1시간 동안 통했어요(바꾸는 API도 없었어요) | 매장 로그아웃·비밀번호 변경 시각 이전 매장 토큰 거부 ([ADR 0011](docs/adr/0011-revoke-store-admin-tokens-on-logout-and-password-change.md)) | 변경 뒤 기존 토큰 200 → 401, 옛 비밀번호 로그인 401 |
| 주문을 취소해도 결제는 그대로였어요 | 커밋 뒤 PG 어댑터 인터페이스로 환불, 실패는 결제 행 상태 + 지수 백오프 재시도(가짜 PG만, 실제 PG 미연동) ([ADR 0012](docs/adr/0012-refund-on-cancel-through-gateway-port-with-retry.md)) | 취소 → `REFUNDED`, 실패 → `REFUND_FAILED` → 재시도 성공, 같은 멱등성 키 |
| 매장에 줄 금액을 계산하지 않았고, 우리 결제 기록이 PG 기록과 같은지 볼 곳이 없었어요 | 매일 PG 거래와 맞는 결제만 매장별로 정산하고, 어긋난 거래는 이유를 남겨 다음 날 다시 맞춰요(Spring Batch, 정산일 행 잠금, 가짜 PG만) ([ADR 0018](docs/adr/0018-daily-settlement-and-pg-reconciliation.md)) | 서버 6대 동시 실행에도 거래마다 한 번 반영. 거래 10만 건 130.3초에서 9.6초(로컬, 각 1회) ([기록](docs/troubleshooting/settlement-batch-restart-and-insert.md)) |
| 거리순 매장 목록이 매 요청 매장 전체를 훑어 정렬했어요 | 위경도 사각형(기존 인덱스)으로 후보를 줄이고 반경을 넓혀 가며 검색 ([ADR 0013](docs/adr/0013-store-distance-search-with-lat-lng-bounding-box.md)) | 매장 1만 개 DB 실행 시간: 첫 페이지 4.3~4.6ms → 0.40~0.42ms, 5페이지 8.1~15.5ms → 0.82~0.85ms ([기록](docs/troubleshooting/store-distance-full-scan.md)) |
| prod Flyway 마이그레이션이 한 번도 돌지 않았어요(Boot 4 자동 구성 모듈 누락) | `spring-boot-starter-flyway` + 빈 DB에서 마이그레이션·`validate` 검사 테스트 | 빈 DB `missing table` → 통과 ([기록](docs/troubleshooting/flyway-not-running-on-boot4.md)) |
| 지표가 없고, 500 오류가 로그에 남지 않았어요 | Prometheus 지표(지표 토큰 보호)·서비스 지표·요청 ID·ECS JSON 로그 ([ADR 0014](docs/adr/0014-prometheus-metrics-behind-token-and-structured-logs.md)) | 토큰 없이 401, 토큰으로 `smartorder_*` 지표 확인. 로그 JSON에 `requestId` |
| 4차 리뷰에서 고친 것 | 같은 주문 동시 상태 변경 시 스탬프 중복(행 잠금), SMS 하이픈 표기로 발송 한도 우회, Redis 장애 중 로그아웃 204 | 동시 취소 8번 스탬프 +80 → +10 ([기록](docs/troubleshooting/order-status-transition-stamp-farming.md)), [ADR 0002](docs/adr/0002-sms-otp-attempt-and-rate-limits-in-redis.md), [ADR 0009](docs/adr/0009-revoke-member-tokens-by-redis-timestamp-fail-closed.md) |
| 그 밖의 2차 수정 | 감사(`@EnableJpaAuditing`), 중복 이름 409, 카카오 `app_id` 확인, JSON-LD 이스케이프, 안 쓰는 의존성 제거 | [감사](docs/troubleshooting/jpa-auditing-not-enabled.md) · [409](docs/troubleshooting/duplicate-name-returns-500.md) · [카카오](docs/troubleshooting/kakao-token-app-id-not-checked.md) · [JSON-LD](docs/troubleshooting/json-ld-script-injection.md) · [의존성(jar 164MB → 88MB)](docs/troubleshooting/unused-dependencies.md) |

---

## 주요 기능

### 1. Store (매장 관리 & 위치 기반 검색)
- 매장 등록(ADMIN 전용, 매장 관리자 계정 동시 발급), 정보 수정, 상세 조회 — 수정은 해당 매장 STORE_ADMIN만
- **Haversine 공식**으로 사용자 위치 기준 거리 계산
- **위치 기반 커서 페이징(Cursor Pagination)** 목록 조회: DB가 거리를 계산·정렬하고 (거리, id) keyset 커서 뒤에서부터 필요한 행만 읽어요. 거리식은 인덱스를 못 타므로 DB는 매 요청 매장 전체를 훑어요 — [알려진 한계](#알려진-한계와-다음-계획) 참고
- 매장 영업 상태(`OPEN`, `PAUSED`, `CLOSED`) 및 예상 조리 시간 관리

### 2. Category (메뉴 카테고리)
- 매장별 메뉴 카테고리(`에스프레소`, `논커피`, `디저트` 등) CRUD
- 복합 인덱스(`store_id`, `order`)로 매장별 카테고리 노출 순서 정렬
- 동일 매장 내 중복 카테고리명 검증(409 `DUPLICATE_CATEGORY_NAME`)

### 3. Menu (메뉴 관리)
- 카테고리별 메뉴 등록, 수정, 삭제 및 상세 조회, 옵션 그룹/선택지 관리
- 메뉴 상태 관리 (`ON_SALE` 판매중, `SOLD_OUT` 품절, `HIDDEN` 숨김), 옵션 선택지 품절

### 4. Order (주문 처리 및 이력 관리)
- 주문 생성 직전 재검증(매장 영업 상태, 메뉴 소속·숨김·품절, 필수/단일 선택 옵션), 메뉴·옵션 가격으로 총액 자동 계산
- 한 항목은 99개, 한 주문은 50개 항목까지. 넘치는 금액은 잘라 내지 않고 400으로 거절
- **멱등성 키**(`X-Idempotency-Key`, DB 유니크 제약)로 중복 주문 방지. 같은 키가 동시에 와도 주문 하나, 같은 응답. 같은 키로 내용이 다른 주문이 오면 409 `IDEMPOTENCY_KEY_REUSED`(항목 순서와 옵션 순서만 다르면 같은 주문)
- **주문 스냅샷(Snapshot)** 구조: 주문 당시의 메뉴명과 가격을 별도 저장해 메뉴가 바뀌어도 과거 주문 이력이 유지돼요
- 점주용 매장별/상태별 주문 목록 조회 (본인 매장만)
- **주문 상태 라이프사이클 관리**: `PENDING → ACCEPTED → PREPARING → READY → PICKED_UP`, 취소는 조리 중까지. 규칙 밖 전이는 409 `INVALID_TRANSITION`
- 낼 돈이 있는 주문은 `PAYMENT_PENDING`에서 시작하고 결제가 승인돼야 `PENDING`이 되어 매장에 보여요. 10분 안에 결제하지 않으면 `EXPIRED`가 되고 쿠폰과 스탬프를 돌려줘요. 0원 주문은 바로 `PENDING`이에요
- 고객은 주문 추적 화면에서 결제 대기 주문을 이어서 결제하거나 취소(`POST /orders/{id}/cancel`)할 수 있어요
- **SSE 주문 추적**: 상태 변경이 커밋된 뒤 Redis Pub/Sub으로 모든 서버에 전달해 구독자에게 이벤트, 15초 PING 하트비트
- 회원 본인 주문 내역 `GET /orders/me`

### 5. Auth / Member / Coupon / Payment
- 이메일·소셜(카카오 `app_id`/애플 `aud`까지 서버 검증)·SMS OTP 로그인, 매장 POS 로그인(STORE_ADMIN 토큰)
- JWT 액세스/리프레시 토큰, 로그아웃·탈퇴 시 그 전에 발급된 회원 액세스·리프레시 토큰 일괄 무효화(Redis, 회원 요청마다 GET 1회, Redis 장애 시 503)
- SMS 인증: 코드당 5회 시도, 번호·IP별 발송/검증 한도(Redis). 실제 SMS 벤더는 미연동(로그 mock)
- 웰컴 쿠폰, 픽업 완료 시 스탬프 적립(10개 = 4,500원 할인), 주문 취소 시 쿠폰·스탬프 복원. 사용·적립은 조건부 UPDATE라 동시 요청에도 한 번만 쓰여요
- 결제 승인 기록(멱등) — 실제 PG 승인 API 호출과 환불은 미연동
- 매장별 일 정산과 PG 거래 대사: 새벽 4시부터 어제까지 밀린 날을 차례로 마감. 매장은 `GET /settlements/store/{storeId}?from=&to=`, 플랫폼 관리자는 `GET /admin/reconciliation-issues`. `SETTLEMENT_START_DATE`를 넣어야 돌아요

---

## 기술 스택과 고른 이유

| 구분 | 기술 | 고른 이유 / 실제 쓰임 |
| :--- | :--- | :--- |
| **Language & Framework** | Kotlin 2.3.21, Spring Boot 4.1.0 (Java 25 toolchain), Spring Data JPA | null 안전성과 간결한 DTO(data class). JPA로 도메인 엔티티 중심 설계 |
| **Security** | Spring Security, JWT(jjwt 0.12.6) | 세션 없는(STATELESS) API, 회원/매장 두 종류 principal을 role 클레임으로 구분 |
| **Database** | PostgreSQL + Flyway(prod), H2(local/test, `MODE=PostgreSQL`) | 운영은 마이그레이션으로 스키마 관리, 테스트는 외부 DB 없이 실행 |
| **Batch** | Spring Batch 6 (`spring-boot-starter-batch-jdbc`) | 일 정산의 실행 이력과 멈춘 곳을 DB에 남겨 이어서 돌려요([ADR 0018](docs/adr/0018-daily-settlement-and-pg-reconciliation.md)) |
| **Cache** | Redis (`StringRedisTemplate`) | SMS 인증번호(3분 TTL), 로그아웃·탈퇴 시점과 기기 세션(회원 토큰 무효화), 매장 토큰 무효화 시점, SMS 요청 한도 카운터. 여러 인스턴스가 상태를 공유해야 하는 값만 둬요 |
| **Observability** | Spring Boot Actuator + Micrometer Prometheus, Boot 구조화 로그(ECS) | 지표는 지표 전용 토큰으로 보호, 로그에 요청 ID([ADR 0014](docs/adr/0014-prometheus-metrics-behind-token-and-structured-logs.md)) |
| **Realtime** | SSE (`SseEmitter`) + Redis Pub/Sub | 서버→클라이언트 단방향 상태 알림이라 WebSocket보다 단순. 구독은 서버 메모리, 서버 간 전달은 이미 쓰는 Redis로 ([ADR 0007](docs/adr/0007-redis-pubsub-sse-relay-after-commit.md)) |
| **API 문서** | springdoc-openapi 2.8.5 | `/swagger-ui.html`, `/docs` |
| **Frontend** | Next.js 16, React 19, TypeScript, Tailwind CSS 4, Zustand, TanStack Query, react-hook-form, Vitest | PWA(서비스 워커·매니페스트). 모든 API 함수가 백엔드를 불러요 |
| **Dev Tools** | Git, GitHub Actions(backend/frontend CI, CodeQL), Dependabot, Docker, k6, Claude Code | |

> 정정: 예전 README는 **Redisson**(동시성)과 **Apache Kafka**(메시징)를 썼다고 적었지만 코드에는 없었어요. 2차에서 쓰지 않던 Kafka·`firebase-admin` 의존성을 지웠어요. 동시성은 DB 유니크 제약(멱등성 키)과 조건부 UPDATE(쿠폰·스탬프)로 처리하고, Spring 이벤트는 주문 상태 SSE를 커밋 뒤에 보내는 데만 써요(`@TransactionalEventListener`).

---

## 구조

```
smart-order/
├── backend/                         # Kotlin Spring Boot API
│   ├── src/main/kotlin/com/gy/smartorder/
│   │   ├── auth/ (oauth/)           # 로그인·토큰·SMS OTP
│   │   ├── member/ coupon/          # 회원·스탬프·쿠폰
│   │   ├── store/ category/ menu/   # 매장·카테고리·메뉴/옵션
│   │   ├── order/ payment/          # 주문·SSE 추적·결제
│   │   ├── config/security          # SecurityFilterChain, 역할 규칙
│   │   ├── config/passport          # JWT 발급·검증 필터
│   │   └── common/                  # 예외 처리, 커서, 거리 계산
│   ├── src/main/resources/db/migration/  # Flyway (prod)
│   └── .env.example
├── frontend/                        # Next.js PWA (고객 화면 + 매장 관리자 화면)
│   └── src/{app,api,components,hooks,stores,types,e2e}   # api/mappers.ts: 백엔드 ↔ 화면 계약 변환
├── scripts/local/seed.mjs           # 로컬 시드(매장·메뉴·매장 계정)를 실제 API로 생성
├── load-test/rush-hour.js           # k6 출근 시간 시나리오
└── docs/
    ├── adr/                         # 설계 결정 기록
    ├── troubleshooting/             # 문제 해결 기록
    └── load-test.md                 # 부하 테스트 환경·결과
```

- 백엔드는 **Package by Feature**: 도메인 폴더 안에 Controller/Dto/Service/Entity/Repository가 함께 있어요.
- 인증 흐름: `JwtAuthenticationFilter`가 토큰의 subject(회원이면 memberId, 매장이면 storeId)와 role을 SecurityContext에 넣고, `SecurityConfig`가 경로별 역할을, 서비스가 소유권(본인 주문·본인 매장)을 검사해요.
- API 문서: 서버 실행 후 `http://localhost:8080/swagger-ui.html` (OpenAPI JSON은 `/docs`).

---

## 실행 방법

### 백엔드

필요: JDK 25(Gradle toolchain — 설치된 JDK 25를 자동으로 찾아요), Redis, PostgreSQL(또는 H2).

```bash
cd backend
cp .env.example .env          # 값 채우기 (JWT_SECRET은 32바이트 이상)

# 의존 서비스 (Docker)
docker run -d --name smartorder-pg -e POSTGRES_DB=smartorder -e POSTGRES_PASSWORD=changeme -p 5432:5432 postgres:16-alpine
docker run -d --name smartorder-redis -p 6379:6379 redis:7-alpine

./gradlew bootRun             # 기본 프로필 local (ddl-auto: update)
```

- Redis는 필수예요(SMS 인증, 요청 한도, 주문 SSE 서버 간 전달). 단일 서버에서 Redis 전달을 끄려면 `ORDER_EVENTS_RELAY=local`.
- 이미 쓰던 로컬 PostgreSQL이면 주문 상태 CHECK를 한 번 지워야 해요. `ddl-auto: update`는 enum에 값이 늘어도 기존 CHECK를 고치지 않아, `PAYMENT_PENDING` 저장이 실패해요: `ALTER TABLE orders DROP CONSTRAINT orders_status_check;` (Flyway를 쓰는 운영 DB에는 이 제약이 없어요)
- 카카오 로그인을 쓰려면 `KAKAO_APP_ID`(카카오 앱 ID 숫자)를 넣어야 해요. 비어 있으면 카카오 로그인이 실패해요.
- PostgreSQL 없이 빠르게 띄우려면 `.env`에서 `DB_DRIVER_CLASS_NAME=org.h2.Driver`, `DB_URL=jdbc:h2:mem:smartorder;MODE=PostgreSQL;DB_CLOSE_DELAY=-1`, `DB_USERNAME=sa`, `DB_PASSWORD=`로 바꾸면 돼요(2026-12-04 이 방식 + Redis 컨테이너로 기동 확인).
- 운영(`prod` 프로필)은 Flyway가 `db/migration`을 적용하고 `ddl-auto: validate`예요.
- 매장 생성(`POST /stores`)은 ADMIN 역할 토큰이 필요해요. ADMIN 회원을 만드는 API는 없어서 DB에서 role을 직접 바꿔야 해요. 로컬에서는 `node scripts/local/seed.mjs --api http://localhost:8080 --psql "docker exec smartorder-pg psql -U postgres -d smartorder"`가 이 과정을 포함해 매장·메뉴·매장 계정을 만들어 줘요.

### 프론트엔드

```bash
cd frontend
cp .env.example .env.local
npm install                   # lockfile이 플랫폼별 optional 의존성 때문에 npm ci와 어긋날 수 있어 CI도 npm install을 써요
npm run dev                   # http://localhost:3000
```

- `NEXT_PUBLIC_API_BASE_URL`(기본 `http://localhost:8080`)로 모든 API를 불러요. 백엔드 `CORS_ALLOWED_ORIGINS`에 프론트 주소가 있어야 해요.
- 로그인은 SMS 인증을 쓰세요. 인증번호는 실제로 발송되지 않고 백엔드 로그(`[SMS mock]`)와 Redis(`sms:auth:<번호>`)에 있어요. 카카오/애플 버튼은 SDK 미연동이라 실패해요.

---

## 테스트 실행 방법

```bash
cd backend
./gradlew test                                   # 전체 (H2, Redis 불필요)
./gradlew test --tests "*StoreServiceTest*"      # 단일 클래스

# 동시성·통합 테스트를 PostgreSQL로
SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/smartorder SPRING_DATASOURCE_DRIVER_CLASS_NAME=org.postgresql.Driver \
SPRING_DATASOURCE_USERNAME=postgres SPRING_DATASOURCE_PASSWORD=changeme \
./gradlew test --tests "*RewardConcurrencyTest" --tests "*UnpaidOrderConcurrencyTest" --tests "*DailySettlementTest" --tests "*OrderFlowIntegrationTest" --tests "*OrderEventAfterCommitTest"

# 서버 두 대 + Redis SSE 전달, 토큰 무효화·기기별 로그아웃·매장 토큰 (Redis 필요, 없으면 자동으로 건너뜀)
SMARTORDER_IT_REDIS_PORT=6379 ./gradlew test --tests "*MultiInstanceOrderEventTest" --tests "*TokenRevocationIntegrationTest" --tests "*SessionLogoutIntegrationTest"

# prod처럼 Flyway 마이그레이션 + Hibernate validate (빈 PostgreSQL DB 필요, 없으면 건너뜀)
SMARTORDER_IT_FLYWAY_URL=jdbc:postgresql://localhost:5432/smartorder_flyway ./gradlew test --tests "*FlywaySchemaValidationTest" --tests "*OrderMigrationTest"
```

- 2026-12-31 로컬 결과(일 정산): Redis와 Flyway DB 환경변수를 주고 전체 **343건, 실패 0, 건너뜀 0**(H2). `DailySettlementTest`를 포함한 동시성, 통합 테스트 96건은 PostgreSQL 16에서 서버 시간대를 UTC로 바꿔도 통과.
- 2026-12-27 로컬 결과(결제 전 주문): Redis와 Flyway DB 환경변수를 주고 전체 **299건, 실패 0, 건너뜀 0**(H2). `UnpaidOrderConcurrencyTest`를 포함한 동시성, 통합 테스트는 PostgreSQL 16에서도 통과. 프론트 단위 40건 통과, lint와 build 성공, 계약 테스트 1건 통과.
- 2026-12-27 로컬 결과(수량 상한): Redis와 Flyway DB 환경변수를 주고 전체 **267건, 실패 0, 건너뜀 0**(H2, 마이그레이션 검사는 PostgreSQL 16). 프론트 단위 35건 통과, lint와 build 성공.
- 2026-12-26 로컬 결과(멱등성 지문): Redis와 Flyway DB 환경변수를 주고 전체 **262건, 실패 0, 건너뜀 0**(H2). `OrderFlowIntegrationTest`, `OrderStatusConcurrencyTest`, `RewardConcurrencyTest`는 PostgreSQL 16에서도 통과. 프론트 단위 29건 통과, lint와 build 성공.
- 2026-12-05 로컬 결과(4차): Redis·Flyway DB 환경변수를 주면 전체 **252건, 실패 0, 건너뜀 0**(`redis:7-alpine`, PostgreSQL 16). 주문 동시성·환불·거리 검색 테스트는 PostgreSQL 16에서도 통과.

- 2026-12-05 로컬 결과(3차): 전체 **210건, 실패 0**. Redis 없이 5건 건너뜀(Redis 필요 테스트), `redis:7-alpine` 컨테이너를 `SMARTORDER_IT_REDIS_PORT`로 주면 건너뜀 0.

- 2026-12-05 로컬 결과(2차): 전체 190건 중 **188건 통과, 실패 0, 건너뜀 2**(Redis 필요 테스트, `build/test-results/test/*.xml` 집계). 건너뛴 2건은 Redis 7 컨테이너로 따로 돌려 통과했고, 동시성·통합 테스트 11건은 PostgreSQL 16 컨테이너에서도 통과했어요.
- 실제 DB로 보는 테스트: `RewardConcurrencyTest`(쿠폰·스탬프 경합), `OrderFlowIntegrationTest`(주문→픽업, 권한 경계 8가지, 멱등성 키 경합, 쿠폰 동시 사용 — 실제 JWT 필터 통과), `OrderEventAfterCommitTest`, `MultiInstanceOrderEventTest`.

```bash
cd frontend
npm test                                         # vitest 단위 테스트(매퍼, SSE 파서, apiClient, JSON-LD, 멱등성 키, 장바구니 상한, 결제 실패 처리)
npm run lint && npm run build

# 프론트 api 모듈 ↔ 실제 백엔드 계약 테스트 (백엔드·시드 필요, 없으면 건너뜀)
NEXT_PUBLIC_API_BASE_URL=http://localhost:8080 E2E_SEED_FILE=./seed.json \
E2E_SMS_CODE_CMD='docker exec smartorder-redis redis-cli GET sms:auth:{phone}' npx vitest run src/e2e
```

- 2026-12-05 로컬 결과(3차): 단위 16건 통과(e2e 1건 건너뜀), lint 통과. 2차: 단위 13건 통과, lint·build 성공, 계약 테스트 1건 통과(PostgreSQL 16 + Redis 7 + 백엔드 jar).
- 부하 테스트: [docs/load-test.md](docs/load-test.md) (k6, Docker).
- CI: `backend-ci.yml`(`./gradlew build` + PostgreSQL, Redis 서비스로 동시성, 통합, Flyway 검사), `frontend-ci.yml`(lint + `npm test`), `codeql.yml`(java-kotlin, javascript-typescript, 주 1회 + PR). 대상 브랜치 `develop`, `improve/**`와 `fix/**`(쌓인 PR). Dependabot(gradle, npm, github-actions, 주 1회, PR 5개 한도).

---

## 알려진 한계와 다음 계획

- **매장 목록 거리 정렬**([ADR 0013](docs/adr/0013-store-distance-search-with-lat-lng-bounding-box.md)): 위경도 사각형으로 후보를 줄여요. 매장이 아주 드문 곳은 반경을 넓히느라 쿼리가 여러 번(측정: 4번) 나가요. 앱 전체 응답 시간·동시 부하는 매장 1만 개로 다시 재지 않았어요(DB 실행 시간만).
- **principal 혼동의 근본 원인**: 회원·매장 토큰이 같은 Long principal을 써요. 지금은 경로별 역할 규칙으로 막았고, `MemberPrincipal`/`StorePrincipal` 타입 분리가 다음 단계예요.
- **SMS**: 실제 발송 벤더 미연동(로그 mock). 프록시 뒤 배포 시 클라이언트 IP 설정(`server.forward-headers-strategy`) 필요.
- **결제**([ADR 0012](docs/adr/0012-refund-on-cancel-through-gateway-port-with-retry.md)): 실제 PG 승인·환불 API는 미연동이에요. 취소 환불은 가짜 어댑터(`FakePaymentGateway`)로만 동작하고, 재시도가 멈춘 건(`REFUND_FAILED`, 다음 시각 없음)은 로그·지표로만 보여요. 부분 환불 없음.
- **정산**([ADR 0018](docs/adr/0018-daily-settlement-and-pg-reconciliation.md)): 가짜 PG 내역은 우리 결제 기록으로 만들어 원래 늘 맞아요. 송금, 음수 지급액 이월, 부분 환불, 어긋난 거래를 사람이 닫는 기능, 매장 화면은 없어요. 수수료 3%는 임의로 정한 값이에요.
- **결제 전 주문**([ADR 0017](docs/adr/0017-unpaid-order-state-and-expiry.md)): 이 상태가 생기기 전의 미결제 `PENDING` 주문은 자동으로 정리하지 않아 매장 큐에 남아요. 만료는 기한보다 최대 한 주기(기본 30초)쯤 늦을 수 있어요.
- **SSE**: Redis Pub/Sub은 메시지를 저장하지 않아, 구독 서버가 잠깐 끊긴 사이 이벤트는 REST 폴링 폴백으로만 메워져요. 동시 구독 수 한계는 미측정이에요. SSE 연결이 끊길 때 Spring Security 비동기 디스패치 `AccessDeniedException`이 ERROR 로그로 찍혀요(응답 영향 없음, 미수정).
- **waitingOrderCount**: 매장 목록 응답에서 항상 0이에요(집계 미구현).
- **토큰 무효화**([ADR 0009](docs/adr/0009-revoke-member-tokens-by-redis-timestamp-fail-closed.md)): Redis가 회원·매장 인증의 필수 의존성이에요 — Redis에 닿지 못하면 회원 API와 매장 API는 503이에요(공개 조회는 계속 동작). 기기별 로그아웃은 4차에 추가했지만([ADR 0010](docs/adr/0010-device-sessions-by-refresh-token-jti.md)) 4차 이전 발급 토큰은 만료(최대 14일)까지 기기별로 끊을 수 없어요. 매장 토큰도 이제 Redis를 확인해 Redis 장애 시 POS도 503이에요([ADR 0011](docs/adr/0011-revoke-store-admin-tokens-on-logout-and-password-change.md)). JWT `iat`가 초 단위라 로그아웃 직후 1초 안에 다시 로그인한 토큰도 거부될 수 있어요. 운영 네트워크에서의 Redis 조회 지연은 미측정이에요.
- **실패 뒤 같은 트랜잭션 재조회**: `AuthService.signup`의 중복 가입 처리도 유니크 제약 실패 뒤 같은 트랜잭션에서 다시 조회해요(주문과 같은 구조, [ADR 0006](docs/adr/0006-idempotent-order-recovery-outside-transaction.md)). 동시 가입 시 409 대신 500이 날 수 있어요(미검증).
- **프론트**: 브라우저로 화면을 눌러 본 확인은 결제 화면의 재시도와 키 재사용 거절(응답은 가짜)만 했어요(나머지는 계약 테스트로 대신). 카카오/애플 SDK 미연동이라 소셜 로그인은 실패해요. 결제는 PG 연동 전이라 화면에서 만든 결제 키를 보내요. 메뉴는 카테고리 수만큼 요청해요.
- **로컬 부하 수치**: 개발 PC 한 대에서 k6·백엔드·DB를 함께 돌린 값이라 운영 성능을 뜻하지 않아요. 병목 지점은 측정하지 않았어요.
- **문서**: `backend/CLAUDE.md`가 가리키는 `backend/PROGRESS.md`가 저장소에 없어요.

---

## 라이선스

[MIT](LICENSE) © 2026 codes-gy
