# @EnableJpaAuditing이 없어 수정 시각(updatedAt)이 갱신되지 않았어요

## 문제 (왜 중요했나)

엔티티마다 `@CreatedDate`/`@LastModifiedDate`를 달았지만 감사 기능이 꺼져 있어 값이 채워지지 않았어요. `updatedAt`은 객체를 만든 시각에 머물렀고, `OrderService`의 "flush로 updatedAt을 반영한다"는 주석과 달리 주문 상태 SSE 이벤트의 `updatedAt`이 항상 주문 생성 시각으로 나갔어요. 고객 화면의 "언제 바뀌었나"가 틀렸어요.

## 분석

- 원인: `backend/src/main/kotlin/com/gy/smartorder/SmartOrderApplication.kt:8-10`에 `@EnableJpaAuditing`이 없고, 프로젝트 어디에도 없었어요. `Order.kt`의 `@LastModifiedDate`는 `AuditingEntityListener`만 달려 있어 아무 일도 하지 않았어요.
- 재현: `JpaAuditingTest` — 엔티티를 만든 뒤 30ms 쉬고 저장하면 `createdAt`이 저장 시각이 아니라 생성자 기본값과 같아요(수정 전 `2026-12-05T00:30:20.535092`가 두 값에 똑같이 찍힘).
- 선택: 메인 클래스가 아니라 별도 `@Configuration`(`config/jpa/JpaAuditingConfig.kt`)에 둬요. 메인 클래스에 붙이면 JPA 없이 뜨는 `@WebMvcTest` 슬라이스 테스트들이 감사 빈을 요구해 깨져요.

## 조치

- `JpaAuditingConfig` 추가(`@EnableJpaAuditing`).
- 테스트: `JpaAuditingTest`(전체 컨텍스트, H2).

## 결과

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| `JpaAuditingTest` | 실패(`createdAt` = 생성자 시각) | 통과(저장·수정 시각으로 채워짐) |
| SSE 이벤트 `updatedAt` | 항상 주문 생성 시각 | 상태를 바꾼 시각 |
| 기존 `@WebMvcTest` | 통과 | 통과(슬라이스 영향 없음) |

측정 방법: `./gradlew test --tests "*JpaAuditingTest*"`를 설정 추가 전후로 실행, 이후 전체 `./gradlew test`.
