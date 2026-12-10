# 로그아웃·탈퇴 뒤에도 액세스 토큰이 최대 1시간 동안 통했어요

## 문제 (왜 중요했나)

로그아웃·탈퇴는 사용자가 "이 기기(또는 계정)의 접근을 끊는다"고 믿는 동작이에요. 그런데 끊긴 건 리프레시 토큰뿐이라, 공용 PC에 남은 토큰이나 탈취된 토큰으로 로그아웃 뒤에도 내 정보 조회·주문·결제 승인을 최대 1시간 할 수 있었어요. 탈퇴한 회원의 토큰도 같았어요. 2차에서는 정책 결정(블랙리스트 vs TTL 단축)이 필요해 한계로만 남겼고, 3차에서 사용자가 블랙리스트를 골랐어요.

## 분석

- 원인
  - `JwtAuthenticationFilter.doFilterInternal`(3차 수정 전 `config/passport/JwtAuthenticationFilter.kt:29-38`)은 `validateToken`(서명·만료)과 토큰 종류만 확인하고 바로 인증 정보를 채웠어요. 로그아웃 시각도 회원 상태도 보지 않았어요.
  - 로그아웃 시각(`auth:logout:{memberId}`)은 `AuthService.refresh`(수정 전 `auth/AuthService.kt:179-182`)에서만 읽었어요.
  - 탈퇴(`MemberService.deleteAccount`)는 상태만 `INACTIVE`로 바꾸고 토큰은 건드리지 않았어요.
- 재현(수정 전 코드 = `improve/phase2`에 새 테스트만 넣어 실행)
  - `TokenRevocationIntegrationTest`(Redis 7 컨테이너): 가입 → 로그아웃 → 같은 액세스 토큰으로 `GET /members/me` → **200**(기대 401). 탈퇴 뒤에도 **200**. 2건 실패.
  - `TokenRevocationRedisDownTest`: Redis에 닿지 못해도 회원 토큰이 그대로 인증돼 컨트롤러까지 들어갔어요(회원이 없어 404, 기대 503). 1건 실패.
- 대안 비교와 선택: [ADR 0009](../adr/0009-revoke-member-tokens-by-redis-timestamp-fail-closed.md) — 기존 키를 그대로 쓰는 회원별 무효화 시각 + Redis 장애 시 거부.

## 조치

- `TokenRevocationStore`(새): `revokeAllIssuedBefore(memberId)`(TTL = 액세스·리프레시 최대 수명 중 긴 쪽), `check(memberId, iat)` → `VALID`/`REVOKED`/`UNAVAILABLE`.
- `JwtAuthenticationFilter`: 회원 토큰이면 `check` — `REVOKED`/`UNAVAILABLE`이면 인증하지 않고 사유를 요청 속성에 남겨요. STORE_ADMIN 토큰은 확인하지 않아요.
- `JwtAuthenticationEntryPoint`: 사유에 따라 401 `TOKEN_REVOKED` / 503 `AUTH_STATE_UNAVAILABLE` / 401 `UNAUTHORIZED`.
- `AuthService.logout`·`refresh`가 같은 저장소를 쓰고, refresh는 Redis 장애 시 503. `MemberService.deleteAccount`도 무효화 시각을 기록(실패 시 롤백).
- `application.yaml`: Redis 명령·연결 타임아웃 2초(기본 60초면 Redis가 멈출 때 요청이 60초씩 묶여요).
- 프론트 `apiClient`: 리프레시가 5xx면 세션을 지우지 않아요(503 동안 강제 로그아웃 방지). 401이면 기존처럼 지워요.
- CI `integration` 잡에 `TokenRevocationIntegrationTest` 단계 추가.
- 테스트: `JwtAuthenticationFilterRevocationTest` 5건, `JwtAuthenticationEntryPointTest` 3건, `TokenRevocationStoreTest` 5건, `AuthServiceTest` 1건 추가(Redis 장애 리프레시 503), `MemberServiceTest` 1건 추가(탈퇴 → 무효화), `TokenRevocationIntegrationTest` 3건(실제 Redis), `TokenRevocationRedisDownTest` 2건, 프론트 `apiClient.test.ts` 3건.

## 결과

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| 로그아웃 뒤 이전 액세스 토큰으로 `GET /members/me` | 200 | 401 `TOKEN_REVOKED` |
| 탈퇴 뒤 이전 액세스 토큰으로 `GET /members/me` | 200 | 401 `TOKEN_REVOKED` |
| 로그아웃·탈퇴 뒤 이전 리프레시 토큰으로 `POST /auth/refresh` | 401(로그아웃) / 401(탈퇴, DB 상태) | 401 / 401 |
| Redis 연결 불가 시 회원 토큰으로 `GET /members/me` | Redis를 보지 않음(인증 통과) | 503 `AUTH_STATE_UNAVAILABLE` |
| Redis 연결 불가 시 토큰을 붙인 `GET /stores` | 200 | 200(익명 처리) |
| 회원 요청당 Redis 조회 | 0회 | GET 1회(로컬 Docker 평균 0.62~0.74ms, ADR 0009 측정) |
| 백엔드 테스트 | 190건(2차 기록) | 210건, 실패 0 (Redis 없이 5건 건너뜀, Redis 7 컨테이너로 0건 건너뜀) |

측정 방법
- 수정 전: `git worktree add ... improve/phase2` 후 새 통합 테스트 두 파일만 복사 → `SMARTORDER_IT_REDIS_PORT=25601 ./gradlew test --tests '*TokenRevocation*'` → 5건 중 4건 실패(로그아웃·탈퇴 401 기대 → 200 2건, Redis 불가 503 기대 → 404 1건, 공개 API 1건은 처음에 쿼리 파라미터를 빠뜨려 400). 공개 API 테스트는 고친 뒤 수정 전 코드에서도 통과(회귀 방지용)했어요. 측정 테스트 1건은 단정이 없어요.
- 수정 후: `./gradlew cleanTest test`(210건, 건너뜀 5), `SMARTORDER_IT_REDIS_PORT=25601 ./gradlew cleanTest test`(210건, 건너뜀 0). `build/test-results/test/*.xml` 집계. 프론트 `npm test` 16건 통과(e2e 1건 건너뜀), `npm run lint` 통과.
- 환경: 개발 PC 1대(AMD Ryzen 5 7600, Windows 11, Docker Desktop 29.8.0), `redis:7-alpine`.
