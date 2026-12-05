# ☕ 카페 실시간 선주문 & 픽업 플랫폼 (smart-order)

> 출근 시간 선주문·매장 주문 큐·SSE 주문 추적을 갖춘 Kotlin/Spring Boot 백엔드 + Next.js PWA 프론트. 권한·인증 남용·상태 전이·페이징 문제 5건을 고치고 백엔드 테스트 152건 통과(2026-12-04 로컬 실행).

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
| "커서 페이징" 매장 목록이 실제로는 전체 조회 + 메모리 정렬 + offset이었어요 | DB에서 거리 계산 + (거리, id) keyset 커서 ([ADR 0004](docs/adr/0004-db-keyset-cursor-for-store-list.md)) | 페이지 사이 매장 추가 시 중복 제거, 응답 시간은 미측정 ([기록](docs/troubleshooting/store-list-offset-disguised-as-cursor.md)) |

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
- 동일 매장 내 중복 카테고리명 검증

### 3. Menu (메뉴 관리)
- 카테고리별 메뉴 등록, 수정, 삭제 및 상세 조회, 옵션 그룹/선택지 관리
- 메뉴 상태 관리 (`ON_SALE` 판매중, `SOLD_OUT` 품절, `HIDDEN` 숨김), 옵션 선택지 품절

### 4. Order (주문 처리 및 이력 관리)
- 주문 생성 직전 재검증(품절·옵션 품절), 메뉴·옵션 가격으로 총액 자동 계산
- **멱등성 키**(`X-Idempotency-Key`, DB 유니크 제약)로 중복 주문 방지
- **주문 스냅샷(Snapshot)** 구조: 주문 당시의 메뉴명과 가격을 별도 저장해 메뉴가 바뀌어도 과거 주문 이력이 유지돼요
- 점주용 매장별/상태별 주문 목록 조회 (본인 매장만)
- **주문 상태 라이프사이클 관리**: `PENDING → ACCEPTED → PREPARING → READY → PICKED_UP`, 취소는 조리 중까지. 규칙 밖 전이는 409 `INVALID_TRANSITION`
- **SSE 주문 추적**: 상태 변경 시 구독자에게 이벤트, 15초 PING 하트비트

### 5. Auth / Member / Coupon / Payment
- 이메일·소셜(카카오/애플 토큰 서버 검증)·SMS OTP 로그인, 매장 POS 로그인(STORE_ADMIN 토큰)
- JWT 액세스/리프레시 토큰, 로그아웃 시 리프레시 토큰 일괄 무효화(Redis)
- SMS 인증: 코드당 5회 시도, 번호·IP별 발송/검증 한도(Redis). 실제 SMS 벤더는 미연동(로그 mock)
- 웰컴 쿠폰, 픽업 완료 시 스탬프 적립(10개 = 4,500원 할인), 주문 취소 시 쿠폰·스탬프 복원
- 결제 승인 기록(멱등) — 실제 PG 승인 API 호출과 환불은 미연동

---

## 기술 스택과 고른 이유

| 구분 | 기술 | 고른 이유 / 실제 쓰임 |
| :--- | :--- | :--- |
| **Language & Framework** | Kotlin 2.3.21, Spring Boot 4.1.0 (Java 25 toolchain), Spring Data JPA | null 안전성과 간결한 DTO(data class). JPA로 도메인 엔티티 중심 설계 |
| **Security** | Spring Security, JWT(jjwt 0.12.6) | 세션 없는(STATELESS) API, 회원/매장 두 종류 principal을 role 클레임으로 구분 |
| **Database** | PostgreSQL + Flyway(prod), H2(local/test, `MODE=PostgreSQL`) | 운영은 마이그레이션으로 스키마 관리, 테스트는 외부 DB 없이 실행 |
| **Cache** | Redis (`StringRedisTemplate`) | SMS 인증번호(3분 TTL), 로그아웃 시점, SMS 요청 한도 카운터. 여러 인스턴스가 상태를 공유해야 하는 값만 둬요 |
| **Realtime** | SSE (`SseEmitter`) | 서버→클라이언트 단방향 상태 알림이라 WebSocket보다 단순. 구독 목록은 서버 메모리에 있어요 |
| **API 문서** | springdoc-openapi 2.8.5 | `/swagger-ui.html`, `/docs` |
| **Frontend** | Next.js 16, React 19, TypeScript, Tailwind CSS 4, Zustand, TanStack Query, react-hook-form | PWA(서비스 워커·매니페스트). API 함수는 대부분 아직 mock이에요 |
| **Dev Tools** | Git, GitHub Actions(backend/frontend CI), Docker, Claude Code | |

> 정정: 예전 README는 **Redisson**(동시성)과 **Apache Kafka / Spring Event**(이벤트·메시징)를 썼다고 적었지만 코드에는 없어요. Redisson은 의존성조차 없고, Kafka는 의존성(`spring-boot-starter-kafka`)과 `KAFKA_SERVER` 설정만 있을 뿐 프로듀서/컨슈머가 없으며, Spring `ApplicationEvent`도 쓰지 않아요. 동시성은 DB 유니크 제약(멱등성 키) + 재조회로 처리해요. `firebase-admin` 의존성도 코드에서 쓰이지 않아요.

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
│   └── src/{app,api,components,hooks,stores,types}
└── docs/
    ├── adr/                         # 설계 결정 기록
    └── troubleshooting/             # 문제 해결 기록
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

- `KAFKA_SERVER`는 설정 파일이 요구해서 값이 있어야 하지만, 코드가 Kafka를 쓰지 않아 브로커는 없어도 돼요.
- PostgreSQL 없이 빠르게 띄우려면 `.env`에서 `DB_DRIVER_CLASS_NAME=org.h2.Driver`, `DB_URL=jdbc:h2:mem:smartorder;MODE=PostgreSQL;DB_CLOSE_DELAY=-1`, `DB_USERNAME=sa`, `DB_PASSWORD=`로 바꾸면 돼요(2026-12-04 이 방식 + Redis 컨테이너로 기동 확인).
- 운영(`prod` 프로필)은 Flyway가 `db/migration`을 적용하고 `ddl-auto: validate`예요.
- 매장 생성(`POST /stores`)은 ADMIN 역할 토큰이 필요해요. ADMIN 회원을 만드는 API는 없어서 DB에서 role을 직접 바꿔야 해요.

### 프론트엔드

```bash
cd frontend
cp .env.example .env.local
npm install                   # lockfile이 플랫폼별 optional 의존성 때문에 npm ci와 어긋날 수 있어 CI도 npm install을 써요
npm run dev                   # http://localhost:3000
```

현재 프론트 API 함수(`src/api/*Api.ts`)는 대부분 `src/api/mock`에 위임해요. 백엔드와 실제로 연결하려면 각 함수를 `apiClient` 호출로 바꿔야 해요.

---

## 테스트 실행 방법

```bash
cd backend
./gradlew test                                   # 전체 (H2 + MockMvc, Redis/Kafka 불필요)
./gradlew test --tests "*StoreServiceTest*"      # 단일 클래스
```

- 2026-12-04 로컬 결과: **152건 통과, 실패 0** (`build/test-results/test/*.xml` 집계).
- 테스트는 `test` 프로필(H2 in-memory)과 Mockito 단위 테스트, `@WebMvcTest` + 실제 `SecurityConfig`로 권한 규칙을 검증해요.

```bash
cd frontend
npm run lint && npm run build                    # 프론트에는 단위 테스트가 없어요
```

- 2026-12-04 로컬 결과: lint·build 성공.
- CI: `.github/workflows/backend-ci.yml`(`./gradlew build`), `frontend-ci.yml`(`npm run lint`), 대상 브랜치 `develop`.

---

## 알려진 한계와 다음 계획

- **매장 목록 거리 정렬**: DB가 매 요청 매장 전체를 훑고 정렬해요(PostgreSQL 실행 계획 `Seq Scan → Sort → Limit`). 매장 수가 많아지면 PostGIS `geography` + KNN 인덱스나 반경 필터가 필요해요. 응답 시간·부하는 미측정이에요(부하 테스트 리포트 없음).
- **principal 혼동의 근본 원인**: 회원·매장 토큰이 같은 Long principal을 써요. 지금은 경로별 역할 규칙으로 막았고, `MemberPrincipal`/`StorePrincipal` 타입 분리가 다음 단계예요.
- **SMS**: 실제 발송 벤더 미연동(로그 mock). 프록시 뒤 배포 시 클라이언트 IP 설정(`server.forward-headers-strategy`) 필요.
- **결제**: PG 승인 API 호출·환불 미연동. 주문 취소 시 쿠폰·스탬프는 돌려주지만 결제는 그대로예요.
- **스탬프 복원**: 사용 시 0으로 리셋하는 구조라, 10개보다 많이 모은 뒤 사용하고 취소하면 10개만 돌아와요.
- **SSE**: 구독 목록이 서버 메모리에 있어 여러 인스턴스로 늘리면 다른 인스턴스의 상태 변경을 못 받아요(Redis Pub/Sub 등 필요).
- **waitingOrderCount**: 매장 목록 응답에서 항상 0이에요(집계 미구현).
- **쓰지 않는 의존성**: Kafka, firebase-admin — 쓸 계획이 없으면 제거 검토.
- **프론트**: 대부분 mock API, 단위 테스트 없음.
- **문서**: `backend/CLAUDE.md`가 가리키는 `backend/PROGRESS.md`가 저장소에 없어요.

---

## 라이선스

[MIT](LICENSE) © 2026 codes-gy
