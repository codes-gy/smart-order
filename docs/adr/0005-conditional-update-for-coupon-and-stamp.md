# 0005. 쿠폰·스탬프 사용과 적립을 조건부 UPDATE 한 문장으로 처리한다

- 상태: 채택
- 날짜: 2026-12-05

## 맥락

쿠폰 사용(`CouponService.redeem`)과 스탬프 사용·적립(`MemberService.redeemStamp/earnStamp`)은 엔티티를 읽고(`usedAt == null`, `stampCount >= 10`) 검사한 뒤 필드를 고쳐 저장하는 check-then-act 구조였고, `@Version`이나 잠금이 없었어요. 같은 회원의 두 주문이 동시에 들어오면 둘 다 "미사용/10개 이상"을 읽고 둘 다 할인을 받았고, 동시 적립은 서로를 덮어써 사라졌어요(lost update). 16개 스레드 동시 실행에서 쿠폰 10번 사용, 스탬프 리워드 10번 사용, 적립 16건 중 2건만 남았어요([문제 해결 기록](../troubleshooting/coupon-stamp-race.md)).

## 결정

- 쿠폰 사용: `update Coupon set usedAt = :now where id = :id and memberId = :memberId and usedAt is null and expiresAt > :now`. 영향받은 행이 1이면 성공, 0이면 읽어 둔 값으로 이유를 골라 409 `COUPON_ALREADY_USED` 또는 400 `COUPON_EXPIRED`.
- 쿠폰 복원: `usedAt is not null`일 때만 `null`로.
- 스탬프 사용: `update Member set stampCount = stampCount - 10 where id = :id and stampCount >= 10`. 0행이면 409 `STAMP_NOT_ENOUGH`.
- 스탬프 적립·복원: `stampCount = stampCount + n` (DB에서 더하기).
- 스탬프 사용을 "0으로 리셋"에서 "10개 차감"으로 바꿔, 10개보다 많이 모은 회원의 초과분이 남고 주문 취소 복원(+10)이 정확해져요.
- 쓰던 엔티티 메서드(`Member.earnStamp/redeemStamp/restoreStamp`, `Coupon.markUsed/markUnused`)는 지워 다시 check-then-act로 돌아가지 않게 했어요.
- 실패는 기존과 같은 예외 타입이라, 같은 멱등성 키 경합 처리([ADR 0006](0006-idempotent-order-recovery-outside-transaction.md))가 그대로 동작해요.

## 검토한 대안

| 대안 | 장점 | 단점 | 고르지 않은 이유 |
|---|---|---|---|
| 조건부 UPDATE (채택) | 한 문장이라 DB가 원자적으로 판단해요. 재시도 루프가 필요 없어요 | JPQL 벌크 수정이라 영속성 컨텍스트의 엔티티와 값이 어긋날 수 있어요 | - (같은 트랜잭션에서 그 엔티티를 다시 쓰지 않아요) |
| `@Version` 낙관적 잠금 | JPA 표준, 엔티티 코드 유지 | 충돌 시 `OptimisticLockException`을 잡아 재시도해야 해요. 적립처럼 둘 다 성공해야 하는 경우 재시도 로직이 필수예요 | 실패를 재시도로 바꾸는 코드가 더 커요 |
| `SELECT ... FOR UPDATE` 비관적 잠금 | 검사 로직을 그대로 둘 수 있어요 | 회원 행을 트랜잭션 끝까지 잠가 주문 처리량이 줄어요. 잠금 순서에 따라 교착 위험 | 한 문장으로 끝나는 일에 잠금을 오래 잡을 이유가 없어요 |
| Redis 분산 락(Redisson) | 여러 자원을 묶어 잠글 수 있어요 | 의존성·장애 지점 추가, DB 트랜잭션과 원자성이 따로 놀아요 | DB 한 행의 일관성 문제라 DB로 푸는 게 맞아요 |

## 결과

- `RewardConcurrencyTest`(16스레드): 쿠폰·스탬프 리워드 사용 1번만 성공, 적립 16건 모두 반영. H2와 PostgreSQL 16 컨테이너에서 모두 통과.
- `OrderFlowIntegrationTest`: 같은 쿠폰으로 서로 다른 주문 8건 동시 → 1건 201(할인 반영), 7건 409.
- `CouponServiceTest`·`MemberServiceTest`는 쿼리 동작을 봐야 해서 Mockito 단위 테스트에서 `@DataJpaTest`(H2)로 바꿨어요.
- 바뀐 동작: 스탬프 13개에서 리워드를 쓰면 3개가 남아요(예전에는 0).
