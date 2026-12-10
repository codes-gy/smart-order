# 매장 관리자 토큰으로 같은 번호 회원의 API를 쓸 수 있었어요

## 문제 (왜 중요했나)

STORE_ADMIN 토큰의 subject는 storeId예요. 그런데 `/members/**`, `POST /orders`, `/payments/confirm`은 역할 확인 없이 principal을 memberId로 그대로 썼어요. storeId=5 매장 관리자가 회원 5번의 정보 조회, 프로필 수정, **회원 탈퇴**, 그 회원의 쿠폰·스탬프를 쓰는 주문과 결제 승인까지 할 수 있었어요. 매장 관리자는 매장 코드/비밀번호만 있으면 되는 계정이라, 매장 하나가 유출되면 무관한 회원 계정이 피해를 봐요.

## 분석

- 원인
  - `backend/src/main/kotlin/com/gy/smartorder/config/passport/JwtAuthenticationFilter.kt:33-36` — role과 관계없이 subject를 principal(Long)로 넣어요.
  - `backend/src/main/kotlin/com/gy/smartorder/config/security/SecurityConfig.kt:91` — 위 경로들은 `anyRequest authenticated`에만 걸려요.
  - `backend/src/main/kotlin/com/gy/smartorder/member/MemberController.kt:21-53`, `order/OrderController.kt:40-47`, `payment/PaymentController.kt:19-25` — `@AuthenticationPrincipal memberId: Long`.
  - `AuthController.logout()`만 STORE_ADMIN이면 건너뛰도록 막혀 있었어요.
- 재현: `UsernamePasswordAuthenticationToken(5L, null, [ROLE_STORE_ADMIN])`으로 `GET /members/me`, `DELETE /members/me`, `POST /orders`, `POST /payments/confirm`을 호출 → 수정 전에는 403이 아니라 서비스가 memberId=5로 호출됐어요(`MemberOnlyEndpointSecurityTest`).
- 대안 비교와 선택: [ADR 0001](../adr/0001-role-rules-for-member-and-admin-endpoints.md). SecurityConfig 경로 규칙을 골랐어요(기존 STORE_ADMIN 규칙과 같은 방식, 컨트롤러 변경 없음).

## 조치

- `SecurityConfig`: `/members/**`, `POST /orders`, `/payments/**` → `hasAnyRole("USER", "ADMIN")`.
- 테스트: `backend/src/test/kotlin/com/gy/smartorder/config/MemberOnlyEndpointSecurityTest.kt`(6건).
- PR: `improve/high-findings-docs` 브랜치 PR의 커밋 "fix: 매장 관리자 토큰으로 회원 전용 API를 쓰지 못하게 막기".

## 결과

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| `MemberOnlyEndpointSecurityTest` (STORE_ADMIN 403 5건 + USER 정상 1건) | 6건 중 5건 실패 | 6건 모두 통과 |
| 백엔드 전체 테스트 | 123건 통과 | 152건 통과(이번 PR 전체 기준) |
| 로컬 실행: SMS 게스트(USER) 토큰 `GET /members/me` | - | 200 (회원 토큰은 그대로 동작) |

측정 방법: `cd backend && ./gradlew test --tests "*MemberOnlyEndpointSecurityTest*"`를 수정 전·후에 실행하고 `build/test-results/test/*.xml`의 tests/failures를 읽었어요. 로컬 실행은 H2 + Redis 컨테이너로 `./gradlew bootRun` 후 curl로 확인했어요.
