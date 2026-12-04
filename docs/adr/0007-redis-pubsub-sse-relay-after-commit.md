# 0007. 주문 상태 SSE는 커밋 뒤에 Redis Pub/Sub으로 모든 서버에 전달한다

- 상태: 채택
- 날짜: 2026-12-05

## 맥락

- `OrderEventPublisher`는 SSE 구독(`SseEmitter`)을 서버 메모리에 들고 있어요. 서버를 두 대 이상 띄우면 고객이 A에 구독하고 매장의 상태 변경이 B로 가면 고객은 이벤트를 못 받아요(REST 폴링 폴백으로만 늦게 알게 돼요).
- `OrderService.updateOrderStatus`는 트랜잭션 안에서 바로 `publish()`를 불러, 이후 커밋이 실패해도 고객은 바뀌지 않은 상태를 먼저 받았어요.
- 이미 Redis를 SMS 인증·요청 한도·로그아웃에 쓰고 있어요.

## 결정

- 상태 변경 시 `OrderStatusChangedEvent`만 발행하고, `@TransactionalEventListener(AFTER_COMMIT)`인 `OrderStatusChangedListener`가 커밋 뒤에 `OrderEventRelay`로 넘겨요. 롤백되면 아무것도 보내지 않아요.
- `order.events.relay`(`ORDER_EVENTS_RELAY`)로 전달 방식을 골라요.
  - `redis`(기본): 이벤트 JSON을 Redis 채널 `smartorder:order-events`에 `PUBLISH`. 모든 서버의 `RedisMessageListenerContainer`가 받아 자기 메모리의 구독자에게 내보내요. 보낸 서버도 채널에서 받아 내보내므로 전달 경로는 하나예요(중복 전송 없음).
  - `local`: 이 서버 구독자에게만 바로(테스트·단일 서버용, `application-test.yaml`).
- Redis 발행이 실패해도 상태 변경은 이미 커밋됐으므로 로그만 남기고, 클라이언트의 REST 폴링 폴백(`GET /orders/{id}`)이 메워요.

## 검토한 대안

| 대안 | 장점 | 단점 | 고르지 않은 이유 |
|---|---|---|---|
| Redis Pub/Sub (채택) | 이미 쓰는 Redis로 끝나요. 지연이 작고 구현이 짧아요 | 메시지를 저장하지 않아 구독 서버가 잠깐 끊기면 그 사이 이벤트는 사라져요 | - (폴링 폴백과 SSE 첫 이벤트=현재 상태로 메워요) |
| Redis Streams | 메시지 보관·재전송 가능 | 소비자 그룹·ACK·정리 작업이 필요해요 | 알림 성격이라 보관까지는 필요 없어요 |
| Kafka | 내구성·순서 보장, 확장성 | 브로커 운영 부담. 이번 2차에서 쓰지 않는 Kafka 의존성을 지웠어요 | 이 규모에 과해요 |
| 로드밸런서 sticky session | 코드 변경 없음 | 고객과 매장이 같은 서버에 붙는다는 보장이 없어요 | 문제를 못 풀어요 |
| DB 폴링(클라이언트만) | 구현 없음 | 실시간성이 떨어지고 DB 부하 증가 | SSE를 쓰는 이유가 없어져요 |

## 결과

- `OrderEventAfterCommitTest`: 트랜잭션 안에서는 이벤트가 안 나가고 커밋 뒤에 나가며, 롤백되면 안 나가요(수정 전 2건 실패 → 통과).
- `MultiInstanceOrderEventTest`: 같은 JVM에 서버 두 대(A, B) + Redis 7 컨테이너. A에 SSE로 붙은 고객이 B로 들어간 ACCEPTED를 정확히 1번 받아요. `local`이면 0번(= 수정 전 동작). `SMARTORDER_IT_REDIS_PORT`가 있을 때만 돌고 CI `integration` 잡에서 돌려요.
- 로컬 실행: 별도 JVM 프로세스 두 대(PostgreSQL 16 + Redis 7)에서 A(25180) 구독, B(25182)로 ACCEPTED→PREPARING→READY 변경 → A 구독자가 `PENDING, ACCEPTED, PREPARING, READY`를 받았어요.
- 한계: Pub/Sub 유실 시 이벤트 재전송은 없어요. 구독자가 많아질 때 서버별 메모리·연결 수는 미측정이에요.
