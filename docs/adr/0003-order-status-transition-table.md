# 0003. 주문 상태 전이 규칙을 OrderStatus에 두고, 취소 시 쿠폰·스탬프를 되돌린다

- 상태: 채택 (결제 전 상태 `PAYMENT_PENDING`과 `EXPIRED`는 [ADR 0017](0017-unpaid-order-state-and-expiry.md)에서 더했어요)
- 날짜: 2026-12-04

## 맥락

`Order.updateStatus()`는 어떤 상태로든 바꿀 수 있었고, 스탬프 적립 조건은 "직전 상태가 PICKED_UP이 아님"뿐이었어요. PICKED_UP→READY→PICKED_UP을 반복하면 스탬프가 계속 쌓였고, CANCELLED로 바꿔도 쓴 쿠폰·스탬프가 돌아오지 않았어요([문제 해결 기록](../troubleshooting/order-status-transition-stamp-farming.md)).

프론트 매장 대시보드(`OrderQueueCard`)는 한 단계씩 진행하고 PENDING/ACCEPTED에서만 취소 버튼을 보여요. 프론트 mock은 잘못된 전이에 409 `INVALID_TRANSITION`을 써요.

## 결정

- `OrderStatus.canTransitionTo(next)`에 허용 전이를 둬요.

  | 현재 | 갈 수 있는 상태 |
  |---|---|
  | PENDING | ACCEPTED, CANCELLED |
  | ACCEPTED | PREPARING, CANCELLED |
  | PREPARING | READY, CANCELLED |
  | READY | PICKED_UP |
  | PICKED_UP, CANCELLED | (없음, 끝 상태) |

- 허용되지 않으면 409 `INVALID_TRANSITION`(프론트 mock과 같은 코드).
- 같은 상태로의 재요청은 아무것도 바꾸지 않고 현재 상태를 돌려줘요(재시도 안전).
- PICKED_UP에는 READY에서 한 번만 들어올 수 있으므로 적립도 주문당 한 번이에요.
- CANCELLED로 바뀌면 `CouponService.restore()`로 쿠폰 `usedAt`을 지우고, `MemberService.restoreStamp()`로 스탬프 목표치(10개)를 다시 더해요.
- 취소는 조리 중(PREPARING)까지 허용해요. 프론트 버튼보다 넓지만, 매장 사정으로 조리 중 취소가 필요할 수 있어 서버에서는 막지 않았어요.

## 검토한 대안

| 대안 | 장점 | 단점 | 고르지 않은 이유 |
|---|---|---|---|
| enum에 전이 표 (채택) | 규칙이 한곳에 있고 테스트하기 쉬워요 | 상태가 많아지면 표가 커져요 | - |
| Spring Statemachine | 이벤트·가드·액션 표현력 | 의존성과 설정이 커요 | 6개 상태에는 과해요 |
| 적립 여부 플래그(`stampEarned`)만 추가 | 스탬프 중복만 막을 수 있어요 | 상태 되돌리기·취소 후 재개 같은 이상 전이는 그대로 | 근본 문제(전이 규칙 없음)를 남겨요 |
| 쿠폰·스탬프 복원을 이벤트(`@TransactionalEventListener`)로 분리 | 결합도 낮아요 | 지금 코드에 이벤트 인프라가 없어요 | 같은 트랜잭션에서 바로 처리하는 게 단순해요 |

## 결과

- `OrderServiceTest`에 7건 추가: 되돌리기·건너뛰기·끝 상태 변경 거부, 정상 순서 허용과 적립 1회, 취소 시 복원 호출.
- 한계: `redeemStamp()`가 개수를 0으로 리셋하는 구조라, 목표치보다 많이 모은 상태(예: 12개)에서 사용 후 취소하면 10개만 돌아와요. 정확히 복원하려면 주문에 사용 전 개수를 저장해야 해요.
- 한계: 결제(PG) 취소·환불은 연동돼 있지 않아요. 결제가 끝난 주문을 취소해도 Payment는 그대로예요.
