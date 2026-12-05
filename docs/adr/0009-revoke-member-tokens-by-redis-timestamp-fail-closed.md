# 0009. 로그아웃·탈퇴 시각을 Redis에 두고 그 전에 발급된 회원 토큰을 거부하며, Redis 장애 시에는 거부(fail-closed)한다

- 상태: 채택 (매장 토큰 부분은 [ADR 0011](0011-revoke-store-admin-tokens-on-logout-and-password-change.md), 기기별 로그아웃은 [ADR 0010](0010-device-sessions-by-refresh-token-jti.md)이 보완)
- 날짜: 2026-12-05

## 맥락

- 2차까지 로그아웃은 `auth:logout:{memberId}`에 로그아웃 시각을 적고 `AuthService.refresh`에서만 확인했어요. `JwtAuthenticationFilter`는 서명·만료·토큰 종류만 봐서, 로그아웃하거나 탈퇴(`DELETE /members/me` → `INACTIVE`)한 뒤에도 이미 받은 액세스 토큰으로 최대 1시간(`jwt.access-token-expiration` 3,600,000ms) 동안 회원 API를 쓸 수 있었어요.
- 액세스 토큰을 끊는 방법으로 "블랙리스트"와 "TTL 단축"이 있었고, 사용자가 블랙리스트를 골랐어요.
- 앱 전체가 이미 Redis에 의존해요(SMS 인증·요청 한도, SSE 전달 `ORDER_EVENTS_RELAY=redis` 기본값).
- 회원 토큰과 매장(STORE_ADMIN) 토큰은 같은 Long subject를 써요. 회원 토큰의 subject는 memberId, 매장 토큰은 storeId예요.

## 결정

- **저장**: 기존 `auth:logout:{memberId}` 키를 그대로 써요(값 = 무효화 시각 epoch ms). 새 `TokenRevocationStore`가 이 키를 읽고 쓰는 유일한 곳이에요.
  - 로그아웃(`AuthService.logout`)과 탈퇴(`MemberService.deleteAccount`) 때 기록해요.
  - TTL = 액세스·리프레시 토큰 최대 수명 중 긴 쪽(현재 리프레시 14일). 같은 키로 리프레시 토큰도 거부해야 해서 액세스 토큰 수명(1시간)만 두면 리프레시 토큰이 다시 살아나요. TTL이 지나면 그 전에 발급된 토큰은 전부 만료돼 키가 필요 없어요.
- **거부 기준**: 토큰 `iat` ≤ 무효화 시각이면 거부. 액세스 토큰은 `JwtAuthenticationFilter`, 리프레시 토큰은 `AuthService.refresh`가 같은 `TokenRevocationStore.check`를 불러요.
  - 액세스 토큰 거부: 인증 정보를 채우지 않고, 보호 경로에서 `JwtAuthenticationEntryPoint`가 **401 `TOKEN_REVOKED`**를 내요. 공개 경로(`GET /stores` 등)는 익명으로 그대로 동작해요.
  - 리프레시 토큰 거부: 401 `INVALID_REFRESH_TOKEN`(기존과 같음).
- **탈퇴 회원**: 탈퇴 때 무효화 시각을 적어 그 전에 발급된 토큰을 모두 거부해요. 새 토큰은 로그인·소셜·SMS·리프레시가 이미 `status != ACTIVE`를 막아서 발급되지 않아요. Redis 기록이 실패하면 예외로 탈퇴 트랜잭션이 롤백돼 "탈퇴했는데 토큰은 살아 있는" 상태를 만들지 않아요.
- **STORE_ADMIN 토큰은 확인하지 않아요.** subject가 storeId라 회원 키로 보면 같은 번호 회원의 로그아웃에 매장 토큰이 끊겨요. 매장 토큰 무효화는 이번 범위 밖이에요.
- **Redis 장애 정책: 거부(fail-closed)**.
  - 필터: Redis 조회가 실패하면(`DataAccessException`: 연결 실패·타임아웃) 인증하지 않고, 보호 경로는 **503 `AUTH_STATE_UNAVAILABLE`**. 401이 아니라 503이라 클라이언트가 토큰을 버리지 않고 다시 시도해요(프론트 `apiClient`도 리프레시가 5xx면 세션을 지우지 않게 바꿨어요).
  - 리프레시: 503 `AUTH_STATE_UNAVAILABLE`, 새 액세스 토큰을 발급하지 않아요.
  - 로그아웃·탈퇴: Redis에 쓰지 못하면 503, 탈퇴는 롤백. 로그아웃은 필터의 Redis 조회가 먼저 실패해 인증 정보가 비므로, `AuthController.logout`이 요청 속성(`UNAVAILABLE`)을 보고 503을 내요(4차 리뷰 전에는 이 경우 아무것도 기록하지 않고 204를 돌려줬어요 — `TokenRevocationRedisDownTest`로 재현).
  - 이유: (1) 이 기능의 목적이 "끊었다고 한 토큰이 실제로 끊기는 것"인데, fail-open이면 Redis가 내려간 동안 탈취·분실 토큰이 다시 통해요. 장애 상황이 공격자에게 유리해지면 안 돼요. (2) Redis는 이미 주문 SSE 전달·SMS의 필수 의존성이라, 인증만 열어 둬도 서비스가 정상인 것도 아니에요. (3) 영향 범위를 줄였어요 — 공개 조회(매장·메뉴)는 익명으로 계속 되고, 매장(STORE_ADMIN) 토큰은 Redis를 보지 않아 POS 주문 처리는 계속돼요.
  - Redis가 응답 없이 멈추면 기본 60초 타임아웃 동안 요청이 묶여서, `spring.data.redis.timeout`·`connect-timeout`을 2초(`REDIS_TIMEOUT`, `REDIS_CONNECT_TIMEOUT`)로 줄였어요. Redis를 쓰는 다른 기능(SMS·SSE 발행)에도 같은 값이 적용돼요.

## 검토한 대안

| 대안 | 장점 | 단점 | 고르지 않은 이유 |
|---|---|---|---|
| 회원별 무효화 시각(채택) | 회원당 키 1개, 토큰 문자열을 저장하지 않아요. 기존 키·로그아웃 계약 그대로 | 회원 요청마다 Redis GET 1회. 한 기기만 로그아웃하는 건 안 돼요(전체 로그아웃) | - |
| 토큰별 블랙리스트(jti 저장) | 기기별 로그아웃 가능 | 토큰에 jti가 없고, 프론트 `logout()`이 어떤 토큰인지 보내지 않아요. 탈퇴 시 그 회원의 모든 토큰을 알 방법이 없어요 | 탈퇴 요구를 못 풀어요 |
| 액세스 토큰 TTL 단축(예: 5분) | 요청당 조회 없음 | 최대 5분은 여전히 통해요. 리프레시 호출이 12배 늘어요 | 사용자가 블랙리스트를 골랐어요 |
| 요청마다 DB에서 회원 상태 조회 | Redis 불필요, 탈퇴·차단 즉시 반영 | 매 요청 DB 왕복. 로그아웃은 상태가 아니라서 못 막아요 | 로그아웃을 못 풀어요 |
| Redis 장애 시 허용(fail-open) | Redis 장애에도 회원 API 계속 동작 | 장애 동안 무효화한 토큰이 다시 통해요 | 위 "이유" 참고 |
| 서버 메모리 캐시로 조회 줄이기 | Redis 왕복 감소 | 서버가 여러 대면 다른 서버의 로그아웃이 캐시 만료까지 안 보여요 | 즉시성이 목적이라 이번엔 안 했어요(필요하면 짧은 TTL 캐시를 측정 후 검토) |

## 결과

- 요청당 비용: 회원(USER/ADMIN) 토큰 요청마다 Redis `GET` 1회가 더해져요. 매장 토큰·토큰 없는 요청은 0회.
  - 측정(2026-12-05, 개발 PC 1대 AMD Ryzen 5 7600, Windows 11 + Docker Desktop 29.8.0, `redis:7-alpine` 컨테이너, 호스트 JVM에서 `StringRedisTemplate` GET 5,000회 × 3번): 평균 623~741µs, p50 595~632µs, p99 0.99~2.50ms. 같은 컨테이너 안 `redis-cli --latency`는 평균 0.08~0.11ms라, 대부분 Docker Desktop 포트 포워딩 비용으로 보여요. 운영 네트워크 값은 미측정이에요.
  - 측정 방법: `SMARTORDER_IT_REDIS_PORT=25601 ./gradlew test --tests '*TokenRevocationIntegrationTest'`의 `[revocation-lookup]` 출력.
- 컨트롤러 테스트 영향: 필터 생성자에 `TokenRevocationStore`가 추가돼, 필터를 함께 띄우는 `@WebMvcTest` 3개(`AuthControllerTest`, `StoreControllerTest`, `MemberOnlyEndpointSecurityTest`)에 `@MockitoBean` 한 줄씩, Redis 없이 실제 JWT를 쓰는 `OrderFlowIntegrationTest`에 mock + VALID 고정만 더했어요. 기존 테스트 본문은 바꾸지 않았어요.
- 한계
  - JWT `iat`는 초 단위라, 무효화와 **같은 초**에 발급된 토큰도 거부돼요(로그아웃 직후 1초 안에 다시 로그인하면 그 토큰도 401 → 다시 로그인). 반대 방향(무효화 전 토큰이 살아남는 것)은 없어요.
  - 관리자 차단(`BLOCKED`) 경로는 코드에 없어요. 생기면 같은 `revokeAllIssuedBefore`를 불러야 해요.
  - 매장 토큰은 무효화 수단이 없어요(만료까지 유효).
