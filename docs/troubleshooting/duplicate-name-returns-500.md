# 중복 이름 검증 실패가 409가 아니라 500으로 나갔어요

## 문제 (왜 중요했나)

README가 내세운 "중복 카테고리명 검증"이 클라이언트에게는 500 `INTERNAL_ERROR`("일시적인 오류")로 보였어요. 사용자는 이름을 바꾸면 된다는 걸 알 수 없고, 모니터링에서는 서버 오류로 잡혀요. 기존 테스트(`CategoryServiceTest.kt:89-97`)가 이 동작을 굳혀 두었어요.

## 분석

- 원인: 중복 카테고리명·메뉴명·옵션 그룹명·선택지명·사업자번호에 `IllegalArgumentException`을 던졌고(`CategoryService.kt:25-27`, `MenuService.kt:27-29`, `MenuOptionService.kt:24-26`·`:64-66`, `StoreService.kt:26-28`), `GlobalExceptionHandler`(`:49-52`)에는 이 타입 처리가 없어 `Exception` 핸들러(500)로 떨어졌어요.
- 재현: `IllegalArgumentException`을 기대하던 서비스 테스트 3건을 409 기대로 바꾸고 메뉴명·사업자번호 테스트 2건을 더하자 5건 모두 실패했어요.
- 대안: `IllegalArgumentException`을 전역 400으로 매핑 — 라이브러리 내부의 같은 예외까지 400이 돼 진짜 서버 버그를 가려요. 도메인 예외(`ConflictException`)로 바꾸는 쪽을 골랐어요.

## 조치

- 다섯 곳을 `ConflictException("DUPLICATE_*", ...)`로 변경.
- 검사 직후 동시 저장으로 DB 유니크 제약에 걸리는 경우를 위해 `DataIntegrityViolationException` → 409 `DATA_CONFLICT` 핸들러 추가.
- 테스트: 서비스 테스트 5건(기존 3건 기대값 수정 + 2건 추가), `GlobalExceptionHandlerTest` 2건.

## 결과

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| 중복 이름·사업자번호 응답 | 500 `INTERNAL_ERROR` | 409 `DUPLICATE_CATEGORY_NAME` 등 |
| 유니크 제약 위반 | 500 | 409 `DATA_CONFLICT` |
| 관련 서비스 테스트 5건 | 5건 실패 | 5건 통과 |

측정 방법: `./gradlew test --tests "*CategoryServiceTest" --tests "*MenuServiceTest" --tests "*MenuOptionServiceTest" --tests "*StoreServiceTest"` 수정 전후.
