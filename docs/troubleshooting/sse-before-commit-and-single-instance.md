# 주문 상태 SSE가 커밋 전에 나가고, 서버가 여러 대면 다른 서버 구독자에게 가지 않았어요

## 문제 (왜 중요했나)

- 커밋 전 전송: 상태 변경 트랜잭션 안에서 SSE를 보내, 이후 커밋이 실패해도 고객은 바뀌지 않은 상태("픽업 준비 완료")를 먼저 받았어요.
- 단일 서버 가정: SSE 구독은 그 연결을 받은 서버 메모리에만 있어요. 출근 시간 대비로 서버를 늘리면 고객이 A에 붙고 매장 변경이 B로 가는 순간 실시간 알림이 끊겨요(폴링 폴백으로만 늦게 반영).

## 분석

- 원인: `backend/src/main/kotlin/com/gy/smartorder/order/OrderService.kt:140-154` — `@Transactional updateOrderStatus` 안에서 `orderEventPublisher.publish()`. `OrderEventPublisher`는 `ConcurrentHashMap`에 emitter를 들고 있고 서버 간 전달이 없어요.
- 재현
  - `OrderEventAfterCommitTest` — 트랜잭션 안에서 이미 `publish`가 호출됨(`NeverWantedButInvoked`), 롤백돼도 호출됨. 수정 전 2건 실패.
  - `MultiInstanceOrderEventTest` — 서버 두 대 중 A 구독, B 변경. `local`(= 수정 전 방식)이면 A 구독자가 ACCEPTED를 0번 받아요.
- 대안 비교와 선택: [ADR 0007](../adr/0007-redis-pubsub-sse-relay-after-commit.md).

## 조치

- `OrderStatusChangedEvent` 발행 → `@TransactionalEventListener(AFTER_COMMIT)` → `OrderEventRelay`.
- `order.events.relay=redis`(기본): Redis 채널 `smartorder:order-events`로 발행, 모든 서버가 받아 자기 구독자에게 전송. 테스트 프로필은 `local`.
- CI `integration` 잡에서 Redis 서비스로 두 서버 테스트 실행.

## 결과

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| 롤백된 상태 변경의 SSE | 나감 | 안 나감 |
| `OrderEventAfterCommitTest` 2건 | 실패 | 통과 |
| 서버 B 변경 → 서버 A 구독자 수신(같은 JVM 두 서버, Redis 7) | 0번 | 1번(중복 없음) |
| 별도 JVM 두 대(PostgreSQL 16 + Redis 7), A 구독·B에서 3단계 변경 | - | A가 `PENDING, ACCEPTED, PREPARING, READY` 수신 |

측정 방법: `./gradlew test --tests "*OrderEventAfterCommitTest*"`, `SMARTORDER_IT_REDIS_PORT=25179 ./gradlew test --tests "*MultiInstanceOrderEventTest*"`(redis:7-alpine 컨테이너), 로컬 jar 두 개(25180, 25182)에 Node 스크립트로 SSE 구독 후 상태 변경.

남은 점: Redis Pub/Sub은 메시지를 저장하지 않아, 구독 서버가 잠깐 끊긴 사이의 이벤트는 폴링 폴백으로만 메워져요. SSE 연결이 끊길 때 비동기 디스패치에서 Spring Security `AccessDeniedException`이 ERROR 로그로 찍히는 것을 로컬에서 봤어요(응답에는 영향 없음, 미수정).
