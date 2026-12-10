# 주문 상태 전이를 검증하지 않아 스탬프를 여러 번 쌓을 수 있었어요

## 문제 (왜 중요했나)

스탬프 10개면 4,500원 할인이에요. 주문 상태를 어떤 상태로든 바꿀 수 있었고, 적립 조건은 "직전 상태가 PICKED_UP이 아님"뿐이라 PICKED_UP→READY→PICKED_UP을 반복하면 주문 하나로 스탬프를 무한히 쌓을 수 있었어요. 또 CANCELLED로 바꿔도 그 주문에 쓴 쿠폰·스탬프가 돌아오지 않아 고객이 손해를 봤어요. README의 "주문 상태 라이프사이클 관리"와 달리 전이 규칙이 없었어요.

## 분석

- 원인
  - `backend/src/main/kotlin/com/gy/smartorder/order/OrderService.kt:140-154` — 적립 조건이 직전 상태만 봐요. 취소 처리 없음.
  - `backend/src/main/kotlin/com/gy/smartorder/order/Order.kt:108-110` — `updateStatus()`가 검증 없이 대입해요.
- 재현: READY 주문을 PICKED_UP → READY → PICKED_UP으로 바꾸면 `earnStamp()`가 두 번 호출돼요. 수정 전 `OrderServiceTest`의 "PICKED_UP에서 READY로 되돌릴 수 없다" 테스트가 실패했어요.
- 프론트 기준: 대시보드는 한 단계씩 진행, PENDING/ACCEPTED에서만 취소 버튼. mock은 409 `INVALID_TRANSITION`.
- 대안 비교와 선택: [ADR 0003](../adr/0003-order-status-transition-table.md).

## 조치

- `OrderStatus.canTransitionTo()` 전이 표 추가(PENDING→ACCEPTED→PREPARING→READY→PICKED_UP, 취소는 PREPARING까지, PICKED_UP·CANCELLED는 끝 상태). 어기면 409 `INVALID_TRANSITION`.
- 같은 상태 재요청은 변경 없이 현재 상태 반환.
- CANCELLED 시 `CouponService.restore()`, `MemberService.restoreStamp()` 호출.
- 테스트: `OrderServiceTest` 7건, `CouponServiceTest` 1건, `MemberServiceTest` 1건 추가.

## 결과

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| 주문 하나로 받을 수 있는 스탬프 | 제한 없음 | 1개 |
| 새 테스트 포함 3개 클래스(30건) | 5건 실패(전이 거부 4건 + 취소 복원 1건) | 30건 모두 통과 |
| 취소 시 쿠폰·스탬프 복원 | 없음 | 쿠폰 `usedAt` 초기화, 스탬프 +10 |

측정 방법: `./gradlew test --tests "*OrderServiceTest*" --tests "*CouponServiceTest*" --tests "*MemberServiceTest*"`를 복원 메서드만 추가한 상태(전이 규칙 전)와 수정 후에 실행.

남은 점: 스탬프를 10개보다 많이 모은 상태에서 사용 후 취소하면 10개만 돌아와요. 결제(PG) 취소·환불은 미연동이에요.

## 추가: 동시 상태 변경 (4차 리뷰)

전이 규칙은 주문을 잠그지 않고 읽은 상태로 판단해서, 같은 주문의 상태 변경이 동시에 오면(POS 두 대, 더블 클릭) 두 요청이 같은 이전 상태를 보고 둘 다 통과했어요. 2차에서 스탬프 증감을 조건부 UPDATE로 바꾼 뒤에는 그 중복이 그대로 쌓였어요.

- 재현: `OrderStatusConcurrencyTest` — 스레드 8개가 같은 주문을 동시에 바꿈(H2).
- 조치: `OrderRepository.findByIdForUpdate`(`PESSIMISTIC_WRITE`, `SELECT ... FOR UPDATE`)로 읽어 같은 주문의 상태 변경을 한 줄로 세웠어요. 뒤 요청은 앞 트랜잭션 커밋 뒤의 상태를 보고 "같은 상태 재요청" 또는 전이 거부로 끝나요.

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| 동시 취소 8번 후 스탬프(사용 후 0개에서 시작) | 80 | 10 |
| 동시 픽업 완료 8번 후 스탬프 | 8 | 1 |

측정 방법: `./gradlew test --tests '*OrderStatusConcurrencyTest'`(H2). 수정 후는 PostgreSQL 16(`SPRING_DATASOURCE_*`)에서도 통과.
