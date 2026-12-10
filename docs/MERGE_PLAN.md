# merge 계획 (2026-12-05 기준)

우리 PR은 쌓여 있어요: #32(`improve/high-findings-docs`, base `develop`) → #33(`improve/phase2`) → #34(`improve/phase3`) → 4차 PR(`improve/phase4`).
아래 결과는 로컬 임시 브랜치에서 실제로 시험 merge한 결과예요(push 안 함).

## 권장 순서

| 순서 | PR | 결과 | 할 일 |
|---|---|---|---|
| 1 | #32 → develop | 충돌 없음 | merge 뒤 GitHub가 #33의 base를 develop으로 바꿔요 |
| 2 | #33 → develop | 충돌 없음 | |
| 3 | #34 → develop | 충돌 없음 | |
| 4 | 4차 PR(`improve/phase4`) → develop | 충돌 없음(예상) | 아래 "배포 전 설정" 확인. `.github/dependabot.yml`은 #22와 바이트까지 같아요 |
| 5 | #21 (next 16.4.6, npm audit fix) | 우리 스택 위에 충돌 없음 | |
| 6 | #30 (zod 4, base #21) | 충돌 없음 | 우리 스택 + #21 + #30 + #22 합친 상태에서 `npm ci`·`npm test`(16 통과, e2e 1 건너뜀)·`npm run lint`·`tsc --noEmit` 통과 확인 |
| 7 | #22 (dependabot.yml) | 충돌 없음 | 4차 PR이 같은 내용의 파일을 넣어요(바이트 동일 → add/add 충돌 없음). 4차 PR이 먼저 merge되면 #22는 닫아도 돼요 |
| - | #23~#29 (Dependabot 개별 업데이트) | 전부 `frontend/package-lock.json` 충돌(#28은 `package.json`도) | 닫고 Dependabot이 새 기준으로 다시 열게 두기. #28(next 16.4.5)은 #21(16.4.6)이, #24(zod 4.6.7)는 #30이 대체해요 |
| - | #20 (쿠폰·스탬프 경합, 멱등성, SSE 커밋 후 전송) | 우리 스택 위에서 14개 파일 충돌 | 아래 참고 |
| - | #31 (용어집·ADR, base #20) | #20과 같은 충돌 + ADR 번호 겹침 | 아래 참고 |

### 반대 순서(#20 먼저)는 권장하지 않아요
develop + #20 위에 #32만 올려도 `README.md`, `OrderService.kt`가 충돌하고, #33은 #20과 같은 문제를 다른 방식으로 고쳐 거의 모든 주문·쿠폰·스탬프 파일이 충돌해요.

## #20 / #31과 겹치는 부분

#20과 #33은 같은 문제를 고쳐요. 둘 다 merge하면 안 되고 하나를 골라야 해요.

| 문제 | #33(우리) | #20 |
|---|---|---|
| 쿠폰·스탬프 동시 사용 | 조건부 UPDATE (ADR 0005) | 조건부 UPDATE (같은 방식) |
| 멱등성 경합 500 | 트랜잭션 밖 `OrderCreationService`에서 재조회 (ADR 0006) | 트랜잭션 밖 `OrderCreator` 분리 (같은 생각) |
| 남의 멱등성 키 재사용 | 키는 전역 유니크 유지, 다른 회원 키면 409 `IDEMPOTENCY_KEY_CONFLICT` | `(member_id, idempotency_key)` 복합 유니크 + Flyway V2 |
| SSE 커밋 후 전송 | `@TransactionalEventListener(AFTER_COMMIT)` + Redis Pub/Sub 다중 서버 (ADR 0007) | AFTER_COMMIT, 단일 서버 |
| `Category.order` 예약어 | 백틱 인용 | 같은 수정 |

#20에만 있는 것(우리 스택 merge 뒤 따로 옮길 가치가 있어요):
- `OrderEventPublisher` 구독자 레지스트리 경합(`computeIfAbsent().add()` / 제거 후 빈 리스트 삭제가 원자적이지 않음) → `compute`/`computeIfPresent`.
- 멱등성 키 회원 단위 유니크(V2 마이그레이션). 우리 방식(409)으로도 남의 주문 노출은 막혀요. 다른 회원이 같은 키를 쓰면 409가 나는 점만 달라요.

#31의 ADR은 `0001`~`0006`이라 우리 `0001`~`0009`와 번호가 겹쳐요(파일 이름이 달라 git 충돌은 없지만 같은 번호가 두 개 생겨요). #31을 살린다면 우리 스택 merge 뒤 `0010`부터 다시 번호를 매기고, #33 ADR과 내용이 같은 것(조건부 UPDATE, 트랜잭션 밖 멱등성)은 빼는 게 좋아요. 다른 PR 브랜치는 이 작업에서 건드리지 않았어요.

## 배포 전 설정

| 설정 | 필요한 이유 | 출처 |
|---|---|---|
| `KAKAO_APP_ID` | 비어 있으면 카카오 로그인이 500(설정 누락을 숨기지 않으려는 fail-fast) | #33 |
| `REDIS_HOST`, `REDIS_PORT` | Redis에 닿지 못하면 회원 API·refresh·로그아웃·탈퇴가 503(fail-closed, ADR 0009). SMS 한도·SSE 전달도 Redis 사용 | #32~#34 |
| `REDIS_TIMEOUT`, `REDIS_CONNECT_TIMEOUT` (선택, 기본 2s) | Redis가 멈췄을 때 요청이 묶이는 시간 | #34 |
| `ORDER_EVENTS_RELAY` (선택, 기본 `redis`) | 서버 여러 대면 `redis` 유지 | #33 |
| `server.forward-headers-strategy` + 신뢰할 프록시 | 리버스 프록시 뒤에선 `remoteAddr`가 프록시 IP라 SMS IP 한도가 모든 사용자에게 함께 걸려요(ADR 0002) | #32 |
| 첫 ADMIN 계정 | `POST /stores`가 ADMIN 전용이 됐어요. ADMIN을 만드는 API는 없어 DB에서 role을 바꿔야 해요 | #32 |
| 프론트 `NEXT_PUBLIC_API_BASE_URL` | mock을 걷어내고 실제 백엔드를 불러요 | #33 |
| **Flyway가 이제 실제로 돌아요** | 4차 PR이 `spring-boot-starter-flyway`를 넣기 전까지 prod 마이그레이션은 실행되지 않았어요. 운영 DB가 이미 있고 `flyway_schema_history`가 없으면 첫 기동에서 V1을 다시 만들려다 실패해요 → 운영 DB 상태를 먼저 보고, 필요하면 `spring.flyway.baseline-on-migrate=true` + `baseline-version=1`로 V2부터 적용 | 4차 |
| Flyway `V2__payment_refund_state.sql` | 결제 환불 상태 컬럼. 엔티티와 같이 배포해야 `validate`가 통과해요 | 4차 |
| `METRICS_TOKEN` | 비어 있으면 `/actuator/prometheus`는 아무도 못 읽어요. 스크레이퍼에 같은 값을 Bearer로 설정 | 4차 |
| `PAYMENT_GATEWAY` (기본 `fake`) | 실제 PG 어댑터가 없어요. 운영에서 가짜 환불이 돈다는 뜻이라, 실제 PG 연동 전에는 결제·환불이 실제로 일어나지 않아요 | 4차 |
| `LOG_FORMAT` (선택, 기본 `ecs`) | prod 콘솔 로그가 한 줄 JSON으로 바뀌어요. 로그 수집 쪽 파서 확인 | 4차 |
| 매장 토큰도 Redis 확인 | Redis 장애 시 POS(매장 API)도 503. 4차 이전 발급 회원 토큰은 기기별 로그아웃이 안 돼요(최대 14일) | 4차 |
| CI | `pull_request` 트리거에 `improve/**` 추가(쌓인 PR에서도 실행). 배포 잡은 없어요. Vercel 미리보기 배포는 GitHub 앱 연동이라 워크플로와 별개예요 | 4차 리뷰 |
