# 0008. 프론트는 mock 대신 백엔드를 직접 부르고, 계약 차이는 매퍼 한 곳에서 맞춘다

- 상태: 채택
- 날짜: 2026-12-05

## 맥락

프론트의 모든 API 파사드(`src/api/*Api.ts`)가 `src/api/mock`에 위임해 백엔드를 한 번도 부르지 않았어요. 연결하면 바로 깨질 차이도 있었어요([문제 해결 기록](../troubleshooting/frontend-mock-contract-mismatch.md)).

- 리프레시 토큰을 `Authorization` 헤더로 보냈지만 백엔드는 JSON body `refreshToken`을 요구해요.
- 메뉴: 화면은 매장 단위 `{ categories, items }`에 `basePrice`/`isSoldOut`, 백엔드는 카테고리 단위 조회에 `price`/`status`.
- SSE: 브라우저 `EventSource`는 `Authorization` 헤더를 못 붙이는데 백엔드 SSE는 JWT 인증이 필요해요.
- 매장 관리자 호출은 고객 토큰이 아니라 매장(STORE_ADMIN) 토큰을 써야 해요.
- 내 주문 내역 API가 없었고, 메뉴 조회(`GET /menus`)는 로그인을 요구해 매장 상세(로그인 전)에서 메뉴를 못 봤어요.

## 결정

- mock 파일을 지우고 모든 파사드가 `apiClient.apiRequest`로 `NEXT_PUBLIC_API_BASE_URL`을 불러요.
- 화면 타입(`src/types`)은 그대로 두고, 백엔드 응답 원형(`backendTypes.ts`)을 화면 타입으로 바꾸는 순수 함수를 `mappers.ts`에 모아요(메뉴 합치기·숨김 제외·문자열 id, 추적 이벤트 문구, 다음 상태, 빠른 재주문).
- `apiClient`에 `scope: "store"`를 두어 매장 토큰을 쓰고, 401이면 리프레시 대신 매장 세션을 지워요. 고객 401은 body로 리프레시 후 재시도.
- SSE는 `fetch` 스트림 + `parseSseBuffer`로 읽어 `Authorization`을 붙여요. 재연결·폴링 폴백은 기존 `useOrderTracking` 그대로.
- 백엔드에 `GET /orders/me`(USER/ADMIN)를 더하고, `GET /menus/**`를 공개로 바꿨어요(매장 상세처럼 공개 정보).
- 요청 id는 화면에서 문자열이라 보낼 때 숫자로 바꿔요.

## 검토한 대안

| 대안 | 장점 | 단점 | 고르지 않은 이유 |
|---|---|---|---|
| 프론트 매퍼 + 백엔드 최소 보강 (채택) | 화면 코드는 거의 그대로, 계약 차이가 한 파일에 모여 테스트하기 쉬워요 | 메뉴는 카테고리 수만큼 요청이 늘어요(N+1 호출) | - (매장당 카테고리 수가 적어요) |
| 백엔드에 화면 전용 API(`GET /stores/{id}/menu`) 추가 | 요청 1번 | 백엔드 API가 화면 모양에 묶여요 | 기존 API로 충분하고 변경 범위가 커요 |
| 화면 타입을 백엔드 DTO 모양으로 전면 변경 | 변환 코드 없음 | 컴포넌트·훅 수십 곳 수정 | 위험 대비 이득이 작아요 |
| SSE 토큰을 쿼리스트링으로 | `EventSource` 그대로 사용 | 토큰이 접근 로그·프록시 로그에 남아요 | 보안상 피했어요 |
| mock을 환경변수로 남겨 두기 | 백엔드 없이 데모 가능 | 두 구현이 다시 어긋나요 | 이번 문제의 원인이 바로 그거였어요 |

## 결과

- 단위 테스트 13건(`npm test`, vitest): 매퍼·SSE 파서·apiClient(리프레시 body, 매장 스코프)·JSON-LD. apiClient 2건은 수정 전 코드에서 실패.
- 계약 테스트 `src/e2e/orderFlow.e2e.test.ts`: 프론트 api 모듈로 로컬 백엔드(PostgreSQL 16 + Redis 7)를 불러 매장 탐색→SMS 로그인→쿠폰 주문(같은 키 재시도)→결제→매장 처리→SSE 추적→내역·스탬프→품절·영업 상태→토큰 갱신까지 통과(1.4초).
- 브라우저로 화면을 눌러 보는 확인은 하지 않았어요. 대신 `next start`로 `/store/1`이 실제 백엔드 데이터로 렌더링되고, 없는 매장은 404인 것을 curl로 확인했어요.
- 한계: 카카오/애플 SDK가 없어 소셜 로그인은 자리표시 토큰이라 401이에요(로그인은 SMS 사용). 결제는 PG 연동 전이라 화면에서 만든 결제 키를 보내요.
