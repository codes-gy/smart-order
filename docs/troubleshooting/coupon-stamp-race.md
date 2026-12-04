# 쿠폰·스탬프 사용과 적립이 동시 요청에 안전하지 않았어요

## 문제 (왜 중요했나)

쿠폰 한 장(2,000원), 스탬프 리워드(10개 = 4,500원)는 한 번만 써야 하는 돈이에요. 두 주문이 동시에 들어오면 둘 다 할인을 받을 수 있었고, 픽업 완료 적립이 동시에 일어나면 적립이 사라졌어요(lost update).

## 분석

- 원인: `MemberService.kt:40-59`, `Member.kt:89-123`, `CouponService.redeem` — 엔티티를 읽어 `usedAt == null`/`stampCount >= 10`을 확인하고 필드를 고쳐 저장하는 check-then-act. `@Version`도 잠금도 없었어요.
- 재현: `RewardConcurrencyTest` — 시작 래치로 16개 스레드를 동시에 출발시켜요.

  | 시나리오 | H2 | PostgreSQL 16 |
  |---|---|---|
  | 같은 쿠폰 16번 사용 | 10번 성공 | 10번 성공 |
  | 스탬프 10개로 리워드 16번 사용 | 10번 성공 | 10번 성공 |
  | 동시 적립 16건 | 2개 남음 | 2개 남음 |

  (성공 횟수가 10에서 멈춘 건 HikariCP 기본 커넥션 풀 10개 때문이에요.)
- 대안 비교와 선택: [ADR 0005](../adr/0005-conditional-update-for-coupon-and-stamp.md) — 조건부 UPDATE 한 문장.

## 조치

- `CouponRepository.markUsedIfAvailable/markUnusedIfUsed`, `MemberRepository.useStampsIfEnough/addStamps`(JPQL 조건부 UPDATE).
- 스탬프 사용을 0 리셋 → 10개 차감으로(취소 복원이 정확해짐).
- 테스트: `RewardConcurrencyTest` 3건, `CouponServiceTest`·`MemberServiceTest`를 `@DataJpaTest`로 다시 작성(쿠폰 8건, 회원 7건), `OrderFlowIntegrationTest`의 쿠폰 동시 주문 1건.

## 결과

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| 같은 쿠폰 동시 16번 사용 성공 | 10 | 1 |
| 스탬프 리워드 동시 16번 사용 성공 | 10 | 1 |
| 동시 적립 16건 반영 | 2 | 16 |
| 같은 쿠폰으로 다른 주문 8건 동시(HTTP) | - | 201 1건(할인 반영), 409 7건 |
| 스탬프 13개에서 리워드 사용 후 남는 개수 | 0 | 3 |

측정 방법: `./gradlew test --tests "*RewardConcurrencyTest*"`를 기본(H2)과 `SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:25132/smartorder`(postgres:16-alpine 컨테이너) 환경변수로 각각 실행, 수정 전후 비교.
