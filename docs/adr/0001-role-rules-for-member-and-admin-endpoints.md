# 0001. 회원 전용·플랫폼 관리자 전용 API는 SecurityConfig의 역할 규칙으로 막는다

- 상태: 채택
- 날짜: 2026-12-04

## 맥락

JWT 하나의 프로바이더가 두 종류의 principal을 발급해요. 회원 토큰은 subject가 memberId이고 role이 `USER`/`ADMIN`, 매장 토큰은 subject가 storeId이고 role이 `STORE_ADMIN`이에요. `JwtAuthenticationFilter`는 subject를 그대로 principal(Long)로 넣기 때문에, 컨트롤러가 `@AuthenticationPrincipal memberId: Long`으로 받으면 매장 토큰의 storeId가 memberId로 쓰여요.

`/members/**`, `POST /orders`, `/payments/**`, `POST /stores`에는 역할 규칙이 없어 `anyRequest authenticated`로만 보호됐어요. 그래서 storeId=5 매장 관리자가 회원 5번으로 동작하거나, SMS 게스트 회원이 매장과 매장 관리자 계정을 만들 수 있었어요([문제 해결 기록 1](../troubleshooting/store-admin-token-used-as-member.md), [2](../troubleshooting/store-creation-open-to-any-user.md)).

## 결정

- `SecurityConfig.authorizeHttpRequests`에 경로·메서드별 역할 규칙을 추가해요.
  - `/members/**`, `POST /orders`, `/payments/**` → `hasAnyRole("USER", "ADMIN")`
  - `POST /stores` → `hasRole("ADMIN")`
- 역할이 맞지 않으면 기존 `JwtAccessDeniedHandler`가 `{"code":"FORBIDDEN"}` 403을 내려요.
- 매장 소유권(다른 매장 주문·정보 접근)은 지금처럼 서비스 계층에서 principal과 비교해요. 역할 규칙은 "이 종류의 토큰이 이 API를 써도 되는가"만 판단해요.

## 검토한 대안

| 대안 | 장점 | 단점 | 고르지 않은 이유 |
|---|---|---|---|
| SecurityConfig 경로 규칙 (채택) | 기존 STORE_ADMIN 규칙과 같은 위치·방식이라 한눈에 보여요. 컨트롤러 코드 변경 없음 | 새 회원 API를 다른 경로에 만들면 규칙을 같이 추가해야 해요 | - |
| `@PreAuthorize` 메서드 보안 | 엔드포인트 옆에 규칙이 붙어요 | `@EnableMethodSecurity` 추가와 컨트롤러 전반 수정이 필요하고, 지금 규칙 방식과 섞여요 | 변경 범위가 커져요 |
| principal을 `MemberPrincipal`/`StorePrincipal` 타입으로 분리 | 타입 수준에서 혼동을 막아요(가장 근본적) | 필터·모든 컨트롤러·테스트를 바꿔야 해요 | 이번 수정 범위를 넘어요. 다음 계획으로 남겨요 |
| 서비스에서 role 확인 | 세밀한 제어 | 서비스마다 같은 검사를 반복해야 하고 빠뜨리기 쉬워요 | 지금 문제는 "토큰 종류" 문제라 보안 필터에서 막는 게 맞아요 |

## 결과

- STORE_ADMIN 토큰으로 회원 전용 API를 부르면 403이고 서비스는 호출되지 않아요(`MemberOnlyEndpointSecurityTest`).
- USER/STORE_ADMIN 토큰으로 매장을 만들 수 없어요(`StoreControllerTest`). 로컬 실행에서도 SMS 게스트 토큰의 `POST /stores`가 403이었어요.
- ADMIN 역할 회원을 만드는 API는 없어서, 매장 생성은 DB에서 직접 role을 ADMIN으로 바꾼 계정으로만 할 수 있어요(운영 절차 확인 필요).
