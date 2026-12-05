# 0011. 매장 관리자 로그아웃·비밀번호 변경 시각을 Redis에 두고 그 전에 발급된 매장 토큰을 거부한다

- 상태: 채택 ([ADR 0009](0009-revoke-member-tokens-by-redis-timestamp-fail-closed.md)의 "매장 토큰은 Redis를 보지 않는다"를 대체)
- 날짜: 2026-12-05

## 맥락

- 매장(STORE_ADMIN) 토큰은 액세스 토큰뿐(1시간)이고 무효화 수단이 없었어요. 매장 비밀번호를 바꿔도 유출된 비밀번호로 이미 받은 토큰은 만료까지 주문 상태 변경·메뉴 수정이 됐어요.
- 매장 비밀번호를 바꾸는 API도 없었어요.
- 매장 토큰 subject는 storeId라 회원 키(`auth:logout:{memberId}`)를 쓰면 같은 번호 회원과 섞여요.

## 결정

- 키 `auth:store-logout:{storeId}` = 무효화 시각(epoch ms), TTL = 액세스 토큰 수명. 그 이전(`iat <=`)에 발급된 매장 토큰은 401 `TOKEN_REVOKED`.
- `POST /auth/store-logout`(STORE_ADMIN): 그 매장의 기존 매장 토큰을 모두 끊어요. 매장 토큰은 기기 구분이 없어 매장 단위예요.
- `PATCH /auth/store-password`(STORE_ADMIN, `currentPassword`·`newPassword` 8~20자): 현재 비밀번호를 확인하고 바꾼 뒤 같은 무효화를 해요. Redis 기록이 실패하면 트랜잭션이 롤백돼 비밀번호도 안 바뀌어요(503).
- 필터는 매장 토큰도 매 요청 Redis GET 1번으로 확인하고, Redis에 닿지 못하면 거부(503)해요. 3차에는 매장 토큰이 Redis를 보지 않아 Redis 장애에도 POS가 동작했는데, 이제는 같이 멈춰요.
  - 이유: 비밀번호를 바꿨는데 장애 동안 옛 토큰이 다시 통하면 이 기능의 목적이 사라져요. Redis는 이미 SSE 전달·SMS·회원 인증의 필수 의존성이에요.
- 프론트 매장 대시보드 로그아웃 버튼이 `POST /auth/store-logout`을 불러요(실패해도 이 기기 세션은 지워요). 비밀번호 변경 화면은 아직 없고 API 함수(`authApi.changeStorePassword`)만 있어요.

## 검토한 대안

| 대안 | 장점 | 단점 | 고르지 않은 이유 |
|---|---|---|---|
| 매장별 무효화 시각, fail-closed (채택) | 회원과 같은 구조, 키 1개 | Redis 장애 시 POS도 503 | 위 이유 |
| 매장 토큰은 fail-open | Redis 장애에도 POS 동작 | 장애 동안 끊은 토큰이 다시 통함 | 비밀번호 유출 대응이 목적이라 |
| `store_account`에 토큰 버전 컬럼 | Redis 불필요 | 매 요청 DB 조회 | 회원 인증과 저장소가 갈라져요 |
| 매장 토큰 수명 단축(예: 10분) | 조회 없음 | POS 재로그인이 잦아지고 여전히 10분은 통함 | 즉시 차단이 아니에요 |

## 결과

- `SessionLogoutIntegrationTest`(실제 Redis 7): 매장 로그아웃 뒤 같은 토큰으로 `GET /orders/store/{id}` 200 → 401 `TOKEN_REVOKED`. 비밀번호 변경 뒤 기존 토큰 401, 옛 비밀번호 로그인 401, 새 비밀번호 로그인 200. 현재 비밀번호가 틀리면 401이고 기존 토큰은 그대로 200. 구현 전 모두 실패(엔드포인트 없음) → 통과.
- 한계: `iat`가 초 단위라 무효화와 같은 초에 다시 로그인한 매장 토큰도 거부될 수 있어요. 관리자(ADMIN)가 매장 토큰을 대신 끊는 API는 없어요.
