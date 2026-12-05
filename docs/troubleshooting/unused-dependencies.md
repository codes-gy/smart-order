# 쓰지 않는 Kafka·firebase-admin 의존성과 빈 AuthRepository가 남아 있었어요

## 문제 (왜 중요했나)

코드에서 쓰지 않는 `spring-boot-starter-kafka`, `firebase-admin`이 실행 jar 크기를 키우고, Kafka 설정(`KAFKA_SERVER`)을 부팅 필수값으로 만들었어요. 아무것도 상속하지 않는 `AuthRepository` 인터페이스는 이전 코드리뷰 문서(`backend/docs/code-review-2026-08-23-auth.md` 8번)에서 지적된 채 남아 있었어요.

## 분석

- 근거: `backend/build.gradle.kts:28`, `:42`, `backend/src/main/kotlin/com/gy/smartorder/auth/AuthRepository.kt:3-4`. `grep`으로 Kafka·Firebase 사용 코드가 없음을 확인했어요.

## 조치

- 두 의존성(+ `spring-boot-starter-kafka-test`)과 `AuthRepository` 삭제, `application.yaml`·테스트 설정·`.env.example`에서 Kafka 설정 제거.

## 결과

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| `bootJar` 크기 | 163,552,100 바이트 | 87,537,967 바이트 |
| 부팅 필수 환경변수 `KAFKA_SERVER` | 필요 | 불필요 |
| 백엔드 테스트 | 통과 | 통과 |

측정 방법: `./gradlew bootJar` 후 `build/libs/smart-order-0.0.1-SNAPSHOT.jar` 크기를 변경 전(stash)·후로 비교.
