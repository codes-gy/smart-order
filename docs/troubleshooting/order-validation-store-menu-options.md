# 주문할 때 매장 영업 상태·메뉴 소속·숨김 메뉴·옵션 구조를 확인하지 않았어요

## 문제 (왜 중요했나)

주문 생성(`POST /orders`)과 사전 검증(`POST /orders/validate`)은 매장 id가 있는지만 봤어요. 그래서 다음이 모두 통과했어요.

- 다른 매장의 메뉴 id로 이 매장에 주문(다른 매장 가격으로 주문이 들어감)
- 영업 종료(CLOSED)·일시정지(PAUSED) 매장에 주문
- 숨김(HIDDEN) 메뉴 주문
- 필수 옵션(예: 온도) 누락, 단일 선택 그룹에서 여러 개 선택, 메뉴에 없는 옵션 id(가격 계산에서 조용히 무시), 같은 옵션 중복

매장은 받을 수 없는 주문을, 고객은 잘못된 금액을 받게 돼요.

## 분석

- 원인: `backend/src/main/kotlin/com/gy/smartorder/order/OrderService.kt:54-90`(생성), `:174-217`(`validateItems`) — 품절(SOLD_OUT)과 옵션 품절만 확인했어요.
- 재현: `OrderValidationTest` 9건 중 8건이 수정 전 실패(정상 주문 1건만 통과).
- 선택
  - 매장이 OPEN이 아니면 409 `STORE_NOT_OPEN`(사전 검증도 같음) — 화면 상태가 바뀐 경우라 409.
  - 다른 매장·숨김 메뉴는 기존 "문제 목록"(`issues`, reason `SOLD_OUT`, "이 매장에서 판매하지 않는 메뉴예요")으로 알리고, 생성은 409 `ORDER_VALIDATION_FAILED` — 프론트가 이미 이 형식으로 장바구니를 고치게 안내해요.
  - 옵션 구조 오류는 화면 상태가 아니라 요청 자체가 잘못된 것이라 400 `INVALID_OPTIONS`.

## 조치

- `findOpenStoreOrThrow`, `validateItems(storeId, items)`, `validateOptionStructure` 추가.
- 테스트: `OrderValidationTest` 9건.

## 결과

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| `OrderValidationTest` 9건 | 8건 실패 | 9건 통과 |
| 다른 매장 메뉴·숨김 메뉴 주문 | 201 | 409 `ORDER_VALIDATION_FAILED` |
| 닫힌 매장 주문 | 201 | 409 `STORE_NOT_OPEN` |
| 필수 옵션 누락·단일 그룹 다중 선택·없는 옵션 | 201 | 400 `INVALID_OPTIONS` |

측정 방법: `./gradlew test --tests "*OrderValidationTest*"` 수정 전후. 로컬 실행(프론트 계약 테스트)에서도 매장을 일시정지하면 주문이 409 `STORE_NOT_OPEN`인 것을 확인했어요.
