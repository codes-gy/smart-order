# Spring Boot 4에서 prod Flyway 마이그레이션이 한 번도 돌지 않았어요

## 문제

prod 프로필은 `spring.flyway.enabled: true`, `ddl-auto: validate`예요. 스키마는 Flyway만 바꾼다는 전제(PR #14)인데, 4차에서 환불 컬럼용 `V2__payment_refund_state.sql`을 더하고 검증해 보니 마이그레이션 자체가 실행되지 않았어요. 빈 DB면 앱이 뜨지 않고, 손으로 만든 DB면 V2 이후 변경이 영영 적용되지 않아요.

## 분석

- 재현: `FlywaySchemaValidationTest`(prod처럼 Flyway on + `validate`, 빈 PostgreSQL 16) → `Schema validation: missing table [category]`. Flyway가 V1조차 적용하지 않았어요.
- 원인: Spring Boot 4는 자동 구성을 기술별 모듈로 나눴어요. `backend/build.gradle.kts`에는 `org.flywaydb:flyway-core`만 있고 `FlywayAutoConfiguration`이 든 `spring-boot-flyway` 모듈이 없었어요(`./gradlew dependencies --configuration runtimeClasspath`에 없음). 그래서 `spring.flyway.*` 설정을 읽는 빈이 없었어요.
- 대안: 앱 시작 시 `Flyway.configure()...migrate()`를 직접 호출 / 스타터 추가. 스타터가 설정(`spring.flyway.*`)을 그대로 쓰고 코드가 없어 골랐어요.

## 조치

- `implementation("org.springframework.boot:spring-boot-starter-flyway")` 추가(4차 PR).
- `FlywaySchemaValidationTest`를 CI integration 잡에 추가(빈 DB `smartorder_flyway`를 만들어 실행).

## 결과

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| `FlywaySchemaValidationTest`(빈 DB) | 실패: missing table [category] | 통과(V1, V2 적용, 대기 0) |
| V2를 뺀 채 실행 | (Flyway 미실행이라 의미 없음) | 실패: missing column [last_refund_error] — 마이그레이션 누락을 잡아요 |

측정 방법: `docker exec <pg> psql -U postgres -c "CREATE DATABASE smartorder_flyway"` 후 `SMARTORDER_IT_FLYWAY_URL=jdbc:postgresql://localhost:<port>/smartorder_flyway ./gradlew test --tests '*FlywaySchemaValidationTest'`. 매 측정 전 DB를 지우고 다시 만들었어요.

운영 DB가 이미 있다면(누가 손으로 V1을 적용했다면) `flyway_schema_history`가 없을 수 있어요. 그 경우 baseline 설정(`spring.flyway.baseline-on-migrate`)이 필요해요 — 운영 DB 상태는 확인하지 못했어요.
