/**
 * 출근 시간 시나리오: 고객이 매장 목록과 메뉴를 보고 주문하고 결제하면, 매장이 그 주문을 수락(ACCEPTED)한다.
 * 실행 방법·환경·결과는 docs/load-test.md.
 *
 *   docker run --rm -i --name so-k6 -v "$PWD/load-test:/scripts" -v "<seed 폴더>:/seed" grafana/k6:1.0.0 run \
 *     -e BASE_URL=http://host.docker.internal:25180 -e SEED=/seed/seed.json /scripts/rush-hour.js
 *
 * SEED는 scripts/local/seed.mjs 출력(JSON) 경로. 회원은 setup()에서 /auth/signup으로 만든다.
 */
import http from "k6/http";
import { check, group } from "k6";
import { Counter } from "k6/metrics";

const BASE_URL = __ENV.BASE_URL || "http://host.docker.internal:8080";
const MEMBERS = Number(__ENV.MEMBERS || 50);
const seed = JSON.parse(open(__ENV.SEED || "/seed/seed.json"));

const orderCreated = new Counter("orders_created");
const orderAccepted = new Counter("orders_accepted");

export const options = {
  scenarios: {
    rush_hour: {
      executor: "ramping-arrival-rate",
      startRate: 5,
      timeUnit: "1s",
      preAllocatedVUs: 50,
      maxVUs: 200,
      stages: [
        { duration: "30s", target: Number(__ENV.PEAK_RPS || 30) }, // 출근 직전 몰림
        { duration: "60s", target: Number(__ENV.PEAK_RPS || 30) }, // 피크 유지
        { duration: "15s", target: 0 },
      ],
    },
  },
  thresholds: {
    http_req_failed: ["rate<0.01"],
    // 단계별 응답 시간을 요약에 따로 보이게 하려고 이름별 기준을 둔다(값은 넉넉한 상한).
    "http_req_duration{name:list_stores}": ["p(95)<800"],
    "http_req_duration{name:list_categories}": ["p(95)<800"],
    "http_req_duration{name:list_menus}": ["p(95)<800"],
    "http_req_duration{name:create_order}": ["p(95)<800"],
    "http_req_duration{name:pay_order}": ["p(95)<800"],
    "http_req_duration{name:accept_order}": ["p(95)<800"],
  },
};

const json = (token, extra = {}) => ({
  headers: { "Content-Type": "application/json", ...(token ? { Authorization: `Bearer ${token}` } : {}), ...extra },
});

export function setup() {
  const run = Date.now().toString(36);
  const members = [];
  for (let i = 0; i < MEMBERS; i++) {
    const res = http.post(
      `${BASE_URL}/auth/signup`,
      JSON.stringify({ email: `k6-${run}-${i}@example.com`, password: "member-pass-1", nickname: `k6회원${i}` }),
      json(),
    );
    members.push(res.json("accessToken"));
  }
  const stores = seed.stores.map((s) => {
    const res = http.post(`${BASE_URL}/auth/store-login`, JSON.stringify({ storeCode: s.storeCode, password: s.password }), json());
    return { ...s, token: res.json("accessToken") };
  });
  return { members, stores };
}

export default function (data) {
  const member = data.members[__ITER % data.members.length];
  const store = data.stores[Math.floor(Math.random() * data.stores.length)];

  group("1. 매장 목록", () => {
    const res = http.get(`${BASE_URL}/stores?lat=37.5006&lng=127.0364&limit=10`, { tags: { name: "list_stores" } });
    check(res, { "매장 목록 200": (r) => r.status === 200 });
  });

  group("2. 메뉴", () => {
    const categories = http.get(`${BASE_URL}/stores/${store.storeId}/categories`, { tags: { name: "list_categories" } });
    check(categories, { "카테고리 200": (r) => r.status === 200 });
    const categoryId = categories.json("0.id");
    const menus = http.get(`${BASE_URL}/menus?categoryId=${categoryId}`, { tags: { name: "list_menus" } });
    check(menus, { "메뉴 200": (r) => r.status === 200 });
  });

  let orderId = null;
  let amount = 0;
  group("3. 주문 생성", () => {
    const body = {
      storeId: store.storeId,
      items: [{ menuId: store.menus.americano, quantity: 1, optionChoiceIds: [store.options.ice] }],
      packagingType: "TAKE_OUT",
      useStamp: false,
    };
    const res = http.post(
      `${BASE_URL}/orders`,
      JSON.stringify(body),
      { ...json(member, { "X-Idempotency-Key": `${__VU}-${__ITER}-${Date.now()}` }), tags: { name: "create_order" } },
    );
    if (check(res, { "주문 201": (r) => r.status === 201 })) {
      orderId = res.json("orderId");
      amount = res.json("totalAmount");
      orderCreated.add(1);
    }
  });

  if (!orderId) return;
  group("4. 결제", () => {
    const res = http.post(
      `${BASE_URL}/payments/confirm`,
      JSON.stringify({ orderId: Number(orderId), paymentKey: `k6-${orderId}`, amount }),
      { ...json(member), tags: { name: "pay_order" } },
    );
    check(res, { "결제 201": (r) => r.status === 201 });
  });

  group("5. 매장 수락", () => {
    const res = http.patch(
      `${BASE_URL}/orders/${orderId}/status`,
      JSON.stringify({ status: "ACCEPTED" }),
      { ...json(store.token), tags: { name: "accept_order" } },
    );
    if (check(res, { "수락 200": (r) => r.status === 200 })) orderAccepted.add(1);
  });
}
