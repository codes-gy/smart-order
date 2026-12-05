# 0012. 주문 취소 환불은 커밋 뒤 PG 어댑터 인터페이스로 요청하고, 실패는 결제 행에 상태로 남겨 재시도한다

- 상태: 채택
- 날짜: 2026-12-05

## 맥락

- 주문을 취소하면 쿠폰·스탬프는 돌려줬지만 결제는 그대로였어요(1차 이후 "알려진 한계").
- 실제 PG 연동은 아직 없고, 이 작업에서도 실제 PG를 부르면 안 돼요.
- PG 호출은 느리거나 실패할 수 있어요. DB 트랜잭션 안에서 부르면 PG 응답을 기다리는 동안 주문 행 잠금(4차 리뷰에서 넣은 `findByIdForUpdate`)을 쥐고 있게 돼요.
- 결제 승인과 취소가 동시에 오면, 취소가 결제를 못 본 채 끝나고 결제는 취소된 주문에 남을 수 있었어요.

## 결정

- 경계: `PaymentGateway.refund(RefundRequest(paymentKey, amount, reason, idempotencyKey)): RefundResult`(Success / Failure(code, message, retryable)). 구현은 네트워크를 쓰지 않는 `FakePaymentGateway`뿐이고 `payment.gateway=fake`(기본)일 때 등록돼요. 실제 어댑터는 이 인터페이스를 구현해 붙이면 돼요.
- 흐름(`RefundProcessor`)
  1. 취소 트랜잭션 안: 승인된 결제가 있으면 `REFUND_PENDING`으로 바꾸고 이벤트만 남겨요. PG는 부르지 않아요.
  2. 커밋 뒤(`@TransactionalEventListener(AFTER_COMMIT)`): 조건부 UPDATE로 작업을 가져가요(`REFUND_IN_PROGRESS`, 시도 횟수 +1, 임대 5분). PG에 요청하고 결과를 새 트랜잭션(`REQUIRES_NEW`)에 기록해요.
  3. 성공 `REFUNDED`. 실패 `REFUND_FAILED` + 다음 시도 시각(1분부터 두 배씩, 최대 5회). 재시도할 수 없는 실패이거나 5회를 넘으면 다음 시각 없이 멈춰요(수동 확인).
  4. 스케줄러(`payment.refund.retry-interval-ms`, 기본 60초)가 시각이 된 건을 50건씩 다시 가져가요. 임대가 끝난 `REFUND_IN_PROGRESS`(처리 중 서버가 죽은 경우)도 다시 가져가요.
- PG 멱등성 키는 결제마다 고정(`refund-{paymentId}`)이라, 응답을 못 받고 재시도해도 PG에서 두 번 환불되지 않아요(실제 PG가 멱등 키를 지원한다는 전제).
- 결제 승인(`PaymentService.confirmPayment`)도 주문 행을 잠그고, 취소된 주문이면 409 `ORDER_CANCELLED`. 취소와 승인이 한 줄로 서서 환불 누락이 없어요.
- 스키마: Flyway `V2__payment_refund_state.sql`(status, refund_attempts, last_refund_error, refunded_at, next_refund_attempt_at, 인덱스 `(status, next_refund_attempt_at)`).

## 검토한 대안

| 대안 | 장점 | 단점 | 고르지 않은 이유 |
|---|---|---|---|
| 커밋 뒤 호출 + 결제 행 상태·재시도 (채택) | 새 테이블 없이 결제 행이 곧 작업 큐. PG 지연이 DB 잠금에 안 묶여요 | 커밋 직후 호출은 요청 스레드에서 돌아 취소 응답이 PG 응답만큼 늦어요 | - |
| 취소 트랜잭션 안에서 PG 호출 | 단순 | PG 지연 동안 잠금 유지, PG 성공 뒤 커밋 실패 시 환불만 되고 주문은 그대로 | 정합성 위험 |
| 별도 아웃박스 테이블 + 워커 | 이벤트 종류가 늘어도 일반화 | 테이블·워커 추가 | 지금은 환불 하나라 결제 행으로 충분 |
| 메시지 큐(Kafka 등) | 비동기·확장 | 2차에서 Kafka 의존성을 제거했어요. 인프라 추가 | 규모에 비해 과해요 |

## 결과

- `RefundOnCancelTest`(H2, PostgreSQL 16 둘 다 통과, 어댑터는 mock): 취소 → 결제 금액 전액·`refund-{id}` 키로 1회 요청, `REFUNDED`. 실패 → `REFUND_FAILED`·다음 시각 기록, 재시도 때 같은 키로 다시 요청해 `REFUNDED`(시도 2회). 재시도 불가 실패는 멈춤. PG 예외에도 취소는 유지. 결제 없는 주문은 요청 없음. 취소된 주문 결제 승인 409(이 검사를 빼면 이 테스트만 실패하는 것을 확인).
- `FakePaymentGatewayTest`: 같은 멱등성 키 3번 → 처리 1번.
- 지표 `smartorder_refund_attempts_total{result}`([ADR 0014](0014-prometheus-metrics-behind-token-and-structured-logs.md)).
- 한계: 실제 PG 미연동. 부분 환불·환불 상태 조회 API·멈춘 건 알림은 없어요(로그 `refund failed ... willRetry=false`와 지표로만 보여요). 커밋 직후 시도가 요청 스레드에서 돌아요.
