# 프론트엔드가 전부 mock이라 백엔드를 한 번도 부르지 않았고, 계약도 어긋나 있었어요

## 문제 (왜 중요했나)

README의 "실시간 동기화", "주문 추적"은 프론트에서는 mock SSE·mock 타이머였어요. 모든 API 파사드가 `src/api/mock/*`에 위임해 백엔드와 실제로 맞물려 본 적이 없었고, 연결하는 순간 깨질 차이가 있었어요. 백엔드 보안·동시성 수정이 실제 사용 흐름에서 동작하는지도 확인할 길이 없었어요.

## 분석

- 원인과 어긋난 지점
  - `frontend/src/api/authApi.ts:34-58`, `orderApi.ts:18-26` 등 — 전부 mock 위임.
  - `frontend/src/api/apiClient.ts:39-42` — 리프레시 토큰을 `Authorization` 헤더로 보냄. 백엔드 `AuthController.kt:51-53`은 body `refreshToken`(`@NotBlank`)을 요구 → 실제로는 400이고 세션이 끊겨요.
  - `frontend/src/types/menu.types.ts:29-41`(`basePrice`, `isSoldOut`, 매장 단위) vs `backend/.../menu/MenuDto.kt:144-156`(`price`, `status`, 카테고리 단위 `GET /menus?categoryId=`).
  - SSE: 백엔드 `/orders/{id}/events`는 JWT 인증이 필요한데 브라우저 `EventSource`는 헤더를 못 붙여요.
  - 매장 관리자 화면 호출이 고객 토큰을 쓰게 돼 있었어요(매장 토큰은 따로 보관만).
  - 백엔드에 내 주문 내역 API가 없었고, `GET /menus`가 로그인을 요구해 매장 상세(로그인 전)에서 메뉴를 못 봤어요.
- 재현: `apiClient.test.ts`의 리프레시·매장 스코프 테스트 2건이 수정 전 코드에서 실패.
- 연결하다 드러난 백엔드 문제 2건: 카테고리 `order` 컬럼 SQL 오류([기록](category-order-reserved-word.md)), 같은 멱등성 키 동시 주문 500([기록](idempotency-key-race-500.md)).
- 대안 비교와 선택: [ADR 0008](../adr/0008-frontend-calls-backend-through-mappers.md).

## 조치

- mock 삭제, 모든 파사드를 `apiRequest`로. `mappers.ts`(메뉴 합치기·숨김 제외·문자열 id, 추적 이벤트, 다음 상태, 빠른 재주문), `sse.ts`(fetch 스트림 파서), `apiClient`의 body 리프레시와 `scope: "store"`.
- 주문 생성은 체크아웃마다 만든 키를 `X-Idempotency-Key`로 그대로 보내요(이전엔 apiClient가 요청마다 새 UUID를 만들도록 되어 있었어요).
- 쿠폰 할인 표시는 mock 표 대신 `GET /members/coupons` 결과.
- 백엔드: `GET /orders/me`, `GET /menus/**` 공개.
- 테스트: vitest 단위 13건(`npm test`, CI Test 단계 추가), 실제 백엔드 계약 테스트 `src/e2e/orderFlow.e2e.test.ts` 1건(9단계), 시드 스크립트 `scripts/local/seed.mjs`.

## 결과

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| 백엔드를 부르는 API 함수 | 0개(전부 mock) | 전부 |
| 프론트 테스트 | 없음(CI는 lint만) | 단위 13건 + 계약 1건, CI에 `npm test` |
| 토큰 갱신 | 헤더 전달(백엔드 계약 불일치) | body 전달, 테스트로 고정 |
| 주문→픽업 흐름(로컬 실제 백엔드) | 확인 불가 | 계약 테스트 통과(1.4초) |

측정 방법(2026-12-05 로컬): postgres:16-alpine·redis:7-alpine 컨테이너 + 백엔드 jar(local 프로필, 25180) → `node scripts/local/seed.mjs ...` → `NEXT_PUBLIC_API_BASE_URL=http://localhost:25180 E2E_SEED_FILE=... E2E_SMS_CODE_CMD='docker exec <redis> redis-cli GET sms:auth:{phone}' npx vitest run src/e2e`. `next start`(25181)로 `/store/1`이 실제 데이터로 렌더링되고 `/store/999`는 404, CORS 사전 요청이 `x-idempotency-key`를 허용하는 것도 curl로 확인했어요.

남은 점: 브라우저에서 화면을 직접 눌러 본 확인은 하지 않았어요(계약 테스트로 대신). 소셜 로그인은 SDK 미연동이라 401이에요.
