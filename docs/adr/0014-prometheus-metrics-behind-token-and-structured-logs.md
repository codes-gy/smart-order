# 0014. Prometheus 지표는 지표 전용 토큰으로 보호해 같은 포트에 열고, prod 로그는 요청 ID가 붙은 ECS JSON으로 남긴다

- 상태: 채택
- 날짜: 2026-12-05

## 맥락

- actuator는 `health`만 공개였고 지표 엔드포인트가 없었어요. 환불 실패, Redis 장애로 인한 503(fail-closed) 같은 운영 신호를 볼 방법이 없었어요.
- 로그는 일반 텍스트였고 요청 단위로 묶을 ID가 없었어요. `GlobalExceptionHandler`는 처리하지 못한 예외를 로그에 남기지 않아 500의 원인이 어디에도 안 남았어요(4차에서 확인).
- `/actuator/prometheus`를 그냥 공개하면 내부 정보(경로별 요청 수, JVM 상태)가 밖으로 나가요. 회원 JWT는 1시간이면 만료돼 스크레이퍼에 맞지 않아요.

## 결정

- `micrometer-registry-prometheus` 추가, `management.endpoints.web.exposure.include: health,prometheus`.
- `/actuator/prometheus`는 `Authorization: Bearer <METRICS_TOKEN>`이 맞을 때만 허용(`MetricsTokenAuthorizationManager`, 상수 시간 비교). `METRICS_TOKEN`이 비어 있으면 아무도 못 읽어요. `health`는 그대로 공개.
- 서비스 지표(0이어도 보이게 미리 등록)
  - `smartorder_refund_attempts_total{result=success|failure|error}`
  - `smartorder_order_status_changes_total{status}` — 커밋된 변경만(AFTER_COMMIT 리스너)
  - `smartorder_auth_token_rejections_total{reason=revoked|unavailable}` — `unavailable` 증가는 Redis 장애 신호
  - 기본: `http_server_requests_seconds_*`, `jvm_*` 등
- `RequestIdFilter`(가장 먼저 도는 서블릿 필터): `X-Request-Id`가 `[A-Za-z0-9._-]{1,64}`면 이어 쓰고, 아니면 UUID. MDC `requestId`와 응답 헤더에 넣어요(형식 검사는 로그 주입 방지).
- prod 프로필: `logging.structured.format.console: ${LOG_FORMAT:ecs}` — 한 줄 JSON에 MDC(`requestId`)가 들어가요. local은 그대로 텍스트.
- `GlobalExceptionHandler.handleUnexpected`가 `log.error`로 스택을 남겨요.

## 검토한 대안

| 대안 | 장점 | 단점 | 고르지 않은 이유 |
|---|---|---|---|
| 같은 포트 + 지표 토큰 (채택) | health 경로·배포 구성 그대로, 기본 닫힘 | 토큰 관리 필요(스크레이퍼 설정 `authorization.credentials_file`) | - |
| `management.server.port`로 별도 포트 | 네트워크로 분리 | health도 그 포트로 옮겨가 기존 헬스 체크 경로가 바뀌어요. 포트를 막는 인프라 설정이 저장소에 없어요 | 확인할 수 없는 인프라에 기대야 해요 |
| 공개 | 설정 없음 | 내부 정보 노출 | 1차 "actuator는 health만" 결정과 충돌 |
| ADMIN JWT 요구 | 기존 인증 재사용 | 1시간 만료라 스크레이퍼가 갱신해야 해요 | 운영이 번거로워요 |
| logstash-logback-encoder | 세밀한 설정 | 의존성 추가 | Boot 내장 구조화 로그로 충분 |

## 결과

- `ObservabilityTest`: 토큰 없음·틀린 토큰 401, 맞는 토큰 200 + `jvm_memory_used_bytes`·`http_server_requests_seconds_count`·서비스 지표 3종 포함. 요청 ID 전달·생성·부적합 값 교체. 구현 전 4건 실패 → 통과.
- `StructuredLoggingTest`: ECS 형식에서 요청 처리 중 로그가 한 줄 JSON이고 `"requestId":"..."`가 들어 있어요(구현 전 실패 → 통과).
- 한계: Prometheus 서버·대시보드·알림 규칙은 저장소에 없어요(배포 쪽 설정). 트레이싱(분산 추적)은 하지 않았어요.
