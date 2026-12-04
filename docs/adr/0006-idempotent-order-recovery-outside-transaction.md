# 0006. 멱등성 키 경합의 뒷처리는 주문 트랜잭션 밖에서 한다

- 상태: 채택
- 날짜: 2026-12-05

## 맥락

주문 생성은 `X-Idempotency-Key`(DB 유니크)로 중복을 막고, 같은 키의 동시 요청이 경합에서 지면(쿠폰 409, 유니크 제약 위반) **같은 트랜잭션 안에서** 키로 다시 조회해 먼저 만들어진 주문을 돌려주려 했어요. 실제 DB로 같은 키 8건을 동시에 보내자 5건이 500이었어요([문제 해결 기록](../troubleshooting/idempotency-key-race-500.md)).

- 유니크 제약 위반 뒤 같은 세션으로 조회 → Hibernate `HHH000099 AssertionFailure`(세션이 이미 깨짐).
- 쿠폰 409를 잡아 정상 반환해도, 그 예외가 `@Transactional`인 `CouponService.redeem`을 지나며 트랜잭션을 rollback-only로 표시해 커밋에서 `UnexpectedRollbackException`.

Mockito 단위 테스트는 트랜잭션·세션이 없어서 이 경로를 통과시켰어요.

## 결정

- `OrderService.createOrder(req, idempotencyKey, memberId)`(트랜잭션)는 경합 실패를 그대로 던지고 롤백만 해요.
- 트랜잭션이 없는 `OrderCreationService`가 키를 정하고(헤더 우선, 없으면 바디, 둘 다 없으면 400), `createOrder`가 `DataIntegrityViolationException` 또는 409 `COUPON_ALREADY_USED`/`STAMP_NOT_ENOUGH`로 실패하면 **롤백이 끝난 뒤** 새 읽기로 키를 조회해 먼저 만들어진 주문을 돌려줘요. 없으면 원래 예외를 던져요.
- 키는 전역 유니크라, 다른 회원이 같은 키로 만든 주문이면 돌려주지 않고 409 `IDEMPOTENCY_KEY_CONFLICT`(남의 주문 번호·금액 노출 방지).

## 검토한 대안

| 대안 | 장점 | 단점 | 고르지 않은 이유 |
|---|---|---|---|
| 트랜잭션 밖 재조회 (채택) | 실패한 트랜잭션과 완전히 분리돼요. 경합에서 진 쪽의 쿠폰 사용도 함께 롤백돼요 | 클래스가 하나 늘어요 | - |
| 같은 트랜잭션에서 `REQUIRES_NEW`로 재조회 | 서비스 하나로 끝나요 | 바깥 트랜잭션은 여전히 rollback-only라 커밋에서 실패해요 | 문제를 못 풀어요 |
| 주문 생성 전에 키를 먼저 INSERT(선점 테이블) | 경합을 첫 문장에서 갈라요 | 테이블·정리 작업 추가, 실패 시 선점 해제 처리 필요 | 지금 유니크 제약으로 충분해요 |
| Redis `SETNX`로 키 선점 | DB보다 먼저 막아요 | DB 커밋과 원자성이 없어 장애 시 키만 남거나 주문만 남아요 | 진실의 원천을 둘로 나누게 돼요 |

## 결과

- `OrderFlowIntegrationTest` "같은 멱등성 키로 동시에 여러 번 주문": 수정 전 8건 중 5건 500 → 수정 후 8건 모두 201, 주문 1건. H2·PostgreSQL 16 모두 통과.
- `OrderCreationServiceTest` 6건(키 선택, 경합 뒤 기존 주문 반환, 경합과 무관한 409는 그대로).
- 같은 구조(실패 뒤 같은 트랜잭션 재조회)가 `AuthService.signup`의 중복 가입 처리에도 있어요. 응답 코드(409)만 바꾸는 곳이라 이번에는 손대지 않았고 README 한계에 적었어요.
