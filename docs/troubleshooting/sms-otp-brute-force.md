# SMS 인증번호 4자리에 시도 횟수 제한이 없었어요

## 문제 (왜 중요했나)

SMS 인증은 비회원 주문용 로그인이에요. 인증번호가 1000~9999(9천 가지)이고 3분 동안 유효한데, 틀려도 코드를 지우거나 실패 횟수를 세지 않았고, 발송·검증 모두 요청 제한이 없었어요. 자동화로 3분 안에 9천 번을 시도하면 남의 휴대폰 번호 계정(쿠폰·스탬프·주문 내역 포함)에 로그인할 수 있었어요. 발송 제한이 없어 SMS 비용 폭탄(실제 벤더 연동 시)에도 열려 있었어요.

## 분석

- 원인: `backend/src/main/kotlin/com/gy/smartorder/auth/AuthService.kt:176-196` — `sendSms()`는 매번 새 코드를 저장만 하고, `verifySms()`는 저장된 코드와 비교만 해요. 실패해도 아무 상태도 남기지 않아요.
- 재현(코드 근거): 같은 번호로 `POST /auth/sms/verify`에 0000~9999를 순서대로 보내면 어느 순간 200과 토큰을 받아요. 수정 전 서버에서 실제 대입 공격을 돌려 보지는 않았어요.
- 대안 비교와 선택: [ADR 0002](../adr/0002-sms-otp-attempt-and-rate-limits-in-redis.md). 이미 쓰는 Redis에 고정 윈도 카운터를 두는 방식을 골랐어요.

## 조치

- 검증: 비교 **전에** 번호별 시도 횟수를 `INCR`(3분 만료). 5번을 넘으면 코드를 지우고 429 `OTP_ATTEMPTS_EXCEEDED`. IP별 검증 요청 1시간 30번.
- 발송: 번호별 1시간 5번, IP별 1시간 20번을 넘으면 429 `SMS_RATE_LIMITED`. 새 코드 발송 시 시도 횟수 초기화.
- `TooManyRequestsException`(429) 추가, `AuthController`가 `remoteAddr`를 넘겨요.
- 테스트: `AuthServiceTest` 6건, `AuthControllerTest` 1건(429 응답 형식).

## 결과

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| 코드 하나당 비교 가능 횟수 | 제한 없음(코드 근거) | 5번 |
| 한 번호에 대해 1시간에 맞혀 볼 수 있는 횟수 | 제한 없음(코드 근거) | 최대 25번(발송 5번 × 5번) |
| 새 단위 테스트 6건 | 컴파일 실패(기능 없음) | `AuthServiceTest` 26건 모두 통과 |
| 로컬 실행: 같은 번호로 발송 6번 | - | `200 200 200 200 200 429` |
| 로컬 실행: 틀린 코드 6번 | - | 400 ×5, 6번째 429 `OTP_ATTEMPTS_EXCEEDED` |
| 로컬 실행: 잠긴 뒤 맞는 코드 | - | 429 (코드가 지워져 로그인 불가) |

측정 방법: `./gradlew test --tests "*AuthServiceTest*" --tests "*AuthControllerTest*"`. 로컬 실행은 `redis:7-alpine` 컨테이너 + H2로 `./gradlew bootRun` 후 curl로 호출하고, mock 발송 로그(`[SMS mock] ... code=`)에서 코드를 읽었어요.

남은 점: 프록시 뒤 배포 시 실제 클라이언트 IP 설정(`server.forward-headers-strategy`) 확인 필요. 한도 값의 적정성은 미측정.
