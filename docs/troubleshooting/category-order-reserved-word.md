# 카테고리 order 컬럼이 SQL 예약어라 카테고리·메뉴 API가 실제 DB에서 동작하지 않았어요

## 문제 (왜 중요했나)

카테고리를 만들거나 매장 카테고리를 조회하면 SQL 문법 오류가 났어요. 메뉴는 카테고리에 속하므로 메뉴 등록·조회도 실제 DB에서는 불가능했어요. 서비스 테스트가 리포지토리를 Mockito로 대체해 한 번도 드러나지 않았어요. 2차에서 프론트를 실제 백엔드에 연결하고 통합 테스트를 쓰다가 발견했어요(지시서에 없던 문제).

## 분석

- 원인: `backend/src/main/kotlin/com/gy/smartorder/category/Category.kt` — 필드 `order`가 따옴표 없는 컬럼 `order`로 매핑돼요. Hibernate가 `insert into category (..., order, ...)`, `order by c.order`를 만들어 H2·PostgreSQL 모두 문법 오류예요. 테이블 생성(DDL)도 실패해 `Table "CATEGORY" not found`가 났어요. prod 마이그레이션 `V1__init.sql`은 `"order"`로 따옴표를 쳐 두어 테이블은 있지만, 엔티티가 만드는 SQL은 여전히 따옴표가 없어요.
- 재현: `CategoryRepositoryTest`(`@DataJpaTest`) — 저장 시 `InvalidDataAccessResourceUsageException: Table "CATEGORY" not found`.
- 대안: 컬럼명을 `display_order`로 바꾸기 — 마이그레이션이 필요하고 prod 스키마가 바뀌어요. 인용으로 기존 스키마와 맞추는 쪽을 골랐어요.

## 조치

- ``@Column(name = "`order`")``(Hibernate 백틱 = 방언별 인용 부호), 인덱스 `columnList`도 같이 인용.
- 테스트: `CategoryRepositoryTest` 1건.

## 결과

| 지표 | 수정 전 | 수정 후 |
|---|---|---|
| 카테고리 저장·order 정렬 조회 | SQL 오류 | 동작 |
| `CategoryRepositoryTest` | 실패 | 통과 |
| 로컬 PostgreSQL 16에서 시드(매장 3개, 카테고리·메뉴·옵션) | - | API로 생성 성공 |

측정 방법: `./gradlew test --tests "*CategoryRepositoryTest*"` 수정 전후, `node scripts/local/seed.mjs`로 PostgreSQL에 실제 생성.
