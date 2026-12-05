#!/usr/bin/env node
/**
 * 로컬 실행(Docker Postgres/Redis + 백엔드)용 시드 데이터를 실제 API로 만든다.
 * 플랫폼 관리자(ADMIN)를 만드는 API가 없어서, 가입한 계정의 role만 psql로 ADMIN으로 바꾼다.
 *
 *   node scripts/local/seed.mjs --api http://localhost:25180 --psql "docker exec so-phase2-pg psql -U postgres -d smartorder_e2e" --stores 3
 *
 * 결과(매장 id, 매장 코드/비밀번호, 메뉴·옵션 id)를 JSON으로 stdout에 출력한다.
 */
import { execSync } from "node:child_process";

const args = Object.fromEntries(
  process.argv.slice(2).reduce((acc, cur, i, arr) => (cur.startsWith("--") ? [...acc, [cur.slice(2), arr[i + 1]]] : acc), []),
);
const API = (args.api ?? "http://localhost:8080").replace(/\/+$/, "");
const PSQL = args.psql;
const STORE_COUNT = Number(args.stores ?? 1);
const RUN = Date.now().toString(36);

async function call(method, path, { token, body } = {}) {
  const res = await fetch(`${API}${path}`, {
    method,
    headers: { "Content-Type": "application/json", ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await res.text();
  if (!res.ok) throw new Error(`${method} ${path} -> ${res.status} ${text}`);
  return text ? JSON.parse(text) : null;
}

if (!PSQL) throw new Error("--psql 가 필요해요 (ADMIN 승격용)");

const adminEmail = `admin-${RUN}@example.com`;
await call("POST", "/auth/signup", { body: { email: adminEmail, password: "admin-pass-1", nickname: "플랫폼관리자" } });
execSync(`${PSQL} -c "update member set role='ADMIN' where email='${adminEmail}'"`, { stdio: "ignore" });
const { accessToken: adminToken } = await call("POST", "/auth/login", { body: { email: adminEmail, password: "admin-pass-1" } });

const stores = [];
for (let i = 0; i < STORE_COUNT; i++) {
  const storeCode = `STORE-${RUN}-${i}`;
  const password = "store-pass-1";
  const store = await call("POST", "/stores", {
    token: adminToken,
    body: {
      name: `스마트오더 ${i + 1}호점`,
      address: `서울특별시 강남구 테헤란로 ${100 + i}`,
      phone: "02-0000-0000",
      businessNumber: `${RUN}-${i}`,
      latitude: 37.5006 + i * 0.001,
      longitude: 127.0364 + i * 0.001,
      openTime: "07:00:00",
      closeTime: "22:00:00",
      description: "로컬 시드 매장",
      storeCode,
      storeAccountPassword: password,
    },
  });
  const { accessToken: storeToken } = await call("POST", "/auth/store-login", { body: { storeCode, password } });
  const category = await call("POST", `/stores/${store.id}/categories`, { token: storeToken, body: { name: "커피", order: 0 } });
  const americano = await call("POST", "/menus", {
    token: storeToken,
    body: { categoryId: category.id, name: "아메리카노", price: 4000, displayOrder: 0 },
  });
  const temp = await call("POST", `/menus/${americano.id}/option-groups`, {
    token: storeToken,
    body: { name: "온도", type: "single", required: true, displayOrder: 0 },
  });
  const ice = await call("POST", `/option-groups/${temp.id}/choices`, { token: storeToken, body: { label: "아이스", priceDelta: 500, displayOrder: 0 } });
  const hot = await call("POST", `/option-groups/${temp.id}/choices`, { token: storeToken, body: { label: "핫", priceDelta: 0, displayOrder: 1 } });
  const latte = await call("POST", "/menus", {
    token: storeToken,
    body: { categoryId: category.id, name: "카페라떼", price: 4500, displayOrder: 1 },
  });
  await call("PATCH", `/stores/${store.id}/status`, { token: storeToken, body: { status: "OPEN" } });
  stores.push({
    storeId: store.id,
    storeCode,
    password,
    menus: { americano: americano.id, latte: latte.id },
    options: { ice: ice.id, hot: hot.id },
  });
}

console.log(JSON.stringify({ api: API, stores }, null, 2));
