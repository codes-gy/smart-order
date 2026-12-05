# 로그인한 누구나 매장과 매장 관리자 계정을 만들 수 있었어요

## 문제 (왜 중요했나)

`POST /stores`는 매장을 만들면서 그 매장의 STORE_ADMIN 계정(storeCode/비밀번호)도 함께 발급해요. 이 경로에 역할 규칙이 없어, SMS 인증만 거친 게스트 회원도 매장을 만들고 매장 관리자 토큰을 받을 수 있었어요. 받은 STORE_ADMIN 토큰은 [회원 API 오용 문제](store-admin-token-used-as-member.md)와 겹치면 다른 회원 계정까지 건드릴 수 있었어요. 코드 주석은 "매장 생성(POST)은 범위 밖"이라고 했지만 실제로는 열려 있었어요.

## 분석

- 원인
  - `backend/src/main/kotlin/com/gy/smartorder/config/security/SecurityConfig.kt:62-91` — `POST /stores` 규칙이 없어 `anyRequest authenticated`에 걸려요.
  - `backend/src/main/kotlin/com/gy/smartorder/store/StoreController.kt:22-28`, `store/StoreService.kt:23-58` — 매장 + StoreAccount를 같은 트랜잭션에서 생성해요.
- 재현: USER 또는 STORE_ADMIN 인증으로 `POST /stores`에 올바른 본문을 보내면 수정 전에는 201이었어요(`StoreControllerTest`).
- 프론트는 `POST /stores`를 호출하지 않아요(`frontend/src` 검색 결과 없음). 막아도 화면 영향은 없어요.
- 대안 비교와 선택: [ADR 0001](../adr/0001-role-rules-for-member-and-admin-endpoints.md).

## 조치

- `SecurityConfig`: `authorize(HttpMethod.POST, "/stores", hasRole("ADMIN"))` 추가, 잘못된 주석 정정.
- `AuthService.storeLogin()`의 "계정을 만드는 API가 없음" 주석도 실제 동작에 맞게 고쳤어요.
- 테스트: `StoreControllerTest`에 USER 403, STORE_ADMIN 403, ADMIN 201 추가.

## 결과

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| `StoreControllerTest` 새 테스트 3건 | 2건 실패(USER·STORE_ADMIN이 201을 받음) | 13건 모두 통과 |
| 로컬 실행: SMS 게스트 토큰으로 `POST /stores` | - | 403 `{"code":"FORBIDDEN"}` |

측정 방법: `./gradlew test --tests "*StoreControllerTest*"`를 수정 전·후에 실행. 로컬 실행은 H2 + Redis 컨테이너에서 bootRun 후 SMS 인증으로 받은 토큰으로 curl 호출.

참고: ADMIN 역할 회원을 만드는 API는 없어요. 매장 생성이 필요하면 DB에서 회원 role을 ADMIN으로 바꾼 계정을 써야 해요(운영 절차 확인 필요).
