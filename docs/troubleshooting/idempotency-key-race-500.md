# 같은 멱등성 키로 동시에 주문하면 500이 났어요

## 문제 (왜 중요했나)

결제 버튼 연타나 네트워크 재시도로 같은 `X-Idempotency-Key` 요청이 겹치는 건 흔해요. 멱등성 키의 목적이 바로 그때 "주문 하나, 같은 응답"인데, 실제 DB에서는 진 요청들이 500을 받아 고객은 주문이 됐는지 알 수 없었어요. Mockito 단위 테스트만 있어 드러나지 않았어요(M7에서 실제 DB 통합 테스트를 쓰다가 발견).

## 분석

- 재현: `OrderFlowIntegrationTest` "같은 멱등성 키로 동시에 여러 번 주문" — 8건 동시 → `[500, 500, 201, 500, 500, 201, 500, 201]`(201 3건은 주문을 만든 요청과, 그 커밋 뒤에 시작해 첫 조회에서 기존 주문을 찾은 요청으로 보여요).
- 원인(`OrderService.createOrder`, 2차 수정 전)
  - 유니크 제약 위반(`DataIntegrityViolationException`) 뒤 **같은 세션**으로 키를 다시 조회 → `HHH000099 ... AssertionFailure`(세션이 깨짐) 로그 5건.
  - 쿠폰·스탬프 409를 잡아 기존 주문을 반환하는 경로도, 예외가 `@Transactional` 서비스 메서드를 지나며 트랜잭션을 rollback-only로 만들어 커밋에서 실패해요.
- 대안 비교와 선택: [ADR 0006](../adr/0006-idempotent-order-recovery-outside-transaction.md) — 뒷처리를 트랜잭션 밖(`OrderCreationService`)으로.

## 조치

- `OrderService.createOrder`는 경합 실패를 그대로 던지고 롤백만. `OrderCreationService`가 롤백 뒤 새 읽기로 기존 주문을 반환.
- 다른 회원이 같은 키로 만든 주문은 409 `IDEMPOTENCY_KEY_CONFLICT`.
- 테스트: `OrderCreationServiceTest` 6건, `OrderFlowIntegrationTest` 5건(흐름·권한 경계·멱등성 경합·쿠폰 경합·공개 메뉴).

## 결과

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| 같은 키 8건 동시 응답 | 201 3건, 500 5건 | 201 8건(같은 주문) |
| 만들어진 주문 수 | 1 | 1 |
| 실행 DB | H2 | H2, PostgreSQL 16 |

측정 방법: `./gradlew test --tests "*OrderFlowIntegrationTest*"`(H2), 같은 명령을 `SPRING_DATASOURCE_URL` 등으로 PostgreSQL 컨테이너에 대해 실행.
