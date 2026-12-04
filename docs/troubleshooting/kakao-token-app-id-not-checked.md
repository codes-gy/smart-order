# 카카오 토큰 검증에서 앱 ID를 확인하지 않았어요

## 문제 (왜 중요했나)

카카오 로그인은 클라이언트가 보낸 카카오 액세스 토큰을 카카오 서버(`/v1/user/access_token_info`)에 물어 회원 번호를 얻어요. 그런데 그 토큰이 **우리 앱**에서 발급된 것인지는 보지 않았어요. 다른 카카오 앱(악성 앱 포함)이 사용자에게서 받은 토큰을 우리 서버에 보내면 그 사용자로 로그인돼요(토큰 치환). 애플 검증기는 `aud`를 확인하는데 카카오만 빠져 있었어요.

## 분석

- 원인: `backend/src/main/kotlin/com/gy/smartorder/auth/oauth/KakaoTokenVerifier.kt:25-41` — 응답의 `id`만 읽어요.
- 재현: `KakaoTokenVerifierTest` — `MockRestServiceServer`로 카카오 응답을 흉내 내 `app_id`가 다른 응답을 줘요. 수정 전에는 앱 ID 설정 자체가 없어(생성자 인자 없음) 테스트가 컴파일되지 않았고, 코드상 어떤 `app_id`든 통과했어요.
- 선택: `oauth.kakao.app-id`(`KAKAO_APP_ID`)와 응답의 `app_id`를 비교. 설정이 비어 있으면 애플과 같이 검증을 거부해요(설정 누락을 조용히 통과시키지 않음).

## 조치

- `KakaoTokenVerifier`에 앱 ID 설정과 `app_id` 비교 추가. `application.yaml`, `.env.example`, 테스트 설정에 `KAKAO_APP_ID`.
- 테스트: `KakaoTokenVerifierTest` 4건(우리 앱 통과, 다른 앱 거부, `app_id` 없음 거부, 설정 비어 있음 실패).

## 결과

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| 다른 앱에서 발급된 토큰 | 로그인 성공 | 401 `INVALID_SOCIAL_TOKEN` |
| `KakaoTokenVerifierTest` | 컴파일 실패(앱 ID 개념 없음) | 4건 통과 |

측정 방법: `./gradlew test --tests "*KakaoTokenVerifierTest*"`. 실제 카카오 서버 호출은 하지 않았어요(앱 키 없음).

배포 시 확인: `KAKAO_APP_ID`를 넣지 않으면 카카오 로그인이 모두 실패해요.
