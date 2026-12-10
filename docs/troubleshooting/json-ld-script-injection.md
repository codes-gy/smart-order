# 매장 상세 JSON-LD를 이스케이프 없이 <script>에 넣었어요

## 문제 (왜 중요했나)

매장 상세 페이지는 검색 노출용 JSON-LD를 `JSON.stringify`만 해서 `dangerouslySetInnerHTML`로 `<script type="application/ld+json">`에 넣었어요. `JSON.stringify`는 `<`를 이스케이프하지 않아, 매장명·주소에 `</script>`가 들어 있으면 스크립트 태그가 닫히고 뒤 내용이 HTML로 해석돼요(저장형 XSS). mock 데이터일 때는 영향이 없었지만, 2차에서 실제 API로 매장 관리자가 입력한 값이 들어오게 됐어요.

## 분석

- 원인: `frontend/src/app/(customer)/store/[storeId]/page.tsx:45-48`, `frontend/src/utils/structuredData.ts:14-27`.
- 재현: `structuredData.test.ts` — 매장명 `카페</script><script>alert("x")</script>`를 직렬화하면 결과에 `</script>`가 남아요(수정 전 2건 실패).
- 선택: `<`·`>`·`&`·U+2028/2029를 `<` 같은 유니코드 이스케이프로 바꿔요. JSON 값은 그대로라 검색 엔진이 읽는 내용은 같아요.

## 조치

- `serializeJsonLd()` 추가, 페이지에서 사용.
- 테스트: `structuredData.test.ts` 3건.

## 결과

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| `structuredData.test.ts` | 2건 실패 | 3건 통과 |
| 로컬: 매장명을 `...</script><script>alert(1)</script>`로 바꾼 뒤 `/store/3` HTML의 `<script>alert(1)` 개수 | - | 0 (JSON-LD 안에 `</script>`로 들어감) |

측정 방법: `npx vitest run src/utils/structuredData.test.ts`를 수정 전후 코드로 실행. 로컬 백엔드에서 매장 토큰으로 `PATCH /stores/3` 후 `next start`(25181)의 `/store/3`을 curl로 받아 확인.
