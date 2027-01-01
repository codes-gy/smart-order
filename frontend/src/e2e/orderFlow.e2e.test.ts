/**
 * 프론트엔드 api 모듈(실제 코드)로 로컬 백엔드를 호출해 주문→픽업 흐름 계약을 확인한다.
 * 브라우저 대신 이 테스트로 "화면이 부르는 함수가 백엔드와 실제로 맞물리는지"를 본다.
 *
 * 필요 조건: Docker Postgres/Redis + 백엔드 실행, scripts/local/seed.mjs로 시드.
 *   NEXT_PUBLIC_API_BASE_URL=http://localhost:25180 \
 *   E2E_SEED_FILE=/path/seed.json \
 *   E2E_SMS_CODE_CMD='docker exec so-phase2-redis redis-cli GET sms:auth:{phone}' \
 *   npx vitest run src/e2e
 * 환경변수가 없으면 건너뛴다(일반 `npm test`에서는 돌지 않음).
 */
import { execSync } from "node:child_process";
import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { authApi } from "@/api/authApi";
import { menuApi } from "@/api/menuApi";
import { orderApi } from "@/api/orderApi";
import { orderTrackingApi } from "@/api/orderTrackingApi";
import { paymentApi } from "@/api/paymentApi";
import { storeApi } from "@/api/storeApi";
import { useAuthStore } from "@/stores/authStore";
import type { OrderStatus, OrderTrackingEvent } from "@/types/order.types";

const seedFile = process.env.E2E_SEED_FILE;
const smsCodeCmd = process.env.E2E_SMS_CODE_CMD;
const enabled = Boolean(seedFile && smsCodeCmd && process.env.NEXT_PUBLIC_API_BASE_URL);

const waitFor = async (predicate: () => boolean, timeoutMs = 10_000) => {
  const start = Date.now();
  while (!predicate()) {
    if (Date.now() - start > timeoutMs) throw new Error("timeout");
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
};

describe.skipIf(!enabled)("프론트 api 모듈 ↔ 실제 백엔드: 주문부터 픽업까지", () => {
  it("매장 탐색 → SMS 로그인 → 쿠폰 주문(멱등) → 결제 → 매장 처리 → SSE 추적 → 내역·스탬프", async () => {
    const seed = JSON.parse(readFileSync(seedFile as string, "utf-8"));
    const s = seed.stores[0];
    const storeId = String(s.storeId);

    // 1) 매장 목록·상세(로그인 전)
    const list = await storeApi.list({ lat: 37.5006, lng: 127.0364, limit: 10 });
    expect(list.result.map((store) => store.id)).toContain(storeId);
    const detail = await storeApi.detail(storeId);
    expect(detail.isOpen).toBe(true);

    // 2) 메뉴(로그인 전) — 카테고리별 메뉴를 합치고 price→basePrice로 바뀌었는지
    const menu = await menuApi.getStoreMenu(storeId);
    const americano = menu.items.find((item) => item.id === String(s.menus.americano));
    expect(americano).toMatchObject({ basePrice: 4000, isSoldOut: false });
    expect(americano?.optionGroups[0]).toMatchObject({ name: "온도", required: true, type: "single" });

    // 3) SMS 로그인(인증번호는 백엔드 mock 발송이라 Redis에서 읽는다)
    const phone = `010${String(Date.now()).slice(-8)}`;
    await authApi.sendSms({ phoneNumber: phone });
    const code = execSync((smsCodeCmd as string).replace("{phone}", phone)).toString().trim();
    const login = await authApi.verifySms({ phoneNumber: phone, code });
    useAuthStore.getState().setSession(login.user, login.tokens);
    expect(login.user.isGuest).toBe(true);

    const coupons = await authApi.coupons();
    expect(coupons).toHaveLength(1);
    const coupon = coupons[0];

    // 4) 사전 검증 → 주문(같은 키 재시도는 같은 주문) → 결제
    const items = [{ menuId: String(s.menus.americano), quantity: 1, optionChoiceIds: [String(s.options.ice)] }];
    expect(await orderApi.validate({ storeId, items })).toEqual({ isValid: true, issues: [] });
    const request = {
      storeId,
      items,
      packagingType: "TAKE_OUT" as const,
      couponId: coupon.id,
      useStamp: false,
      idempotencyKey: crypto.randomUUID(),
    };
    const created = await orderApi.create(request);
    expect(created.totalAmount).toBe(4000 + 500 - coupon.discountAmount);
    expect((await orderApi.create(request)).orderId).toBe(created.orderId);
    // 결제 전에는 매장 큐에 없고, 새로고침 뒤처럼 새 키로 같은 쿠폰을 쓰면 결제 대기 주문을 알려 준다
    expect((await orderTrackingApi.fetchStatus(created.orderId)).status).toBe("PAYMENT_PENDING");
    useAuthStore.getState().setStoreSession(await authApi.storeLogin({ storeCode: s.storeCode, password: s.password }));
    expect((await orderApi.storeQueue(storeId)).result.map((order) => order.orderId)).not.toContain(created.orderId);
    await expect(orderApi.create({ ...request, idempotencyKey: crypto.randomUUID() })).rejects.toMatchObject({
      code: "REWARD_HELD_BY_UNPAID_ORDER",
      details: { orderId: [created.orderId] },
    });

    const paid = await paymentApi.confirm({ orderId: created.orderId, paymentKey: `e2e-${phone}`, amount: created.totalAmount });
    expect(paid.orderId).toBe(created.orderId);

    // 5) 고객은 SSE로 추적(fetch 스트림 + Authorization 헤더)
    const events: OrderTrackingEvent[] = [];
    let opened = false;
    const source = orderTrackingApi.openEventSource(created.orderId, {
      onOpen: () => {
        opened = true;
      },
      onMessage: (event) => events.push(event),
      onError: () => undefined,
    });
    await waitFor(() => opened && events.length >= 1);
    expect(events[0].status).toBe("PENDING");

    // 6) 매장 관리자 주문 큐에서 다음 단계로 네 번
    const queue = (await orderApi.storeQueue(storeId)).result;
    expect(queue.map((order) => order.orderId)).toContain(created.orderId);
    let status: OrderStatus = "PENDING";
    for (const next of ["ACCEPTED", "PREPARING", "READY", "PICKED_UP"] as OrderStatus[]) {
      await orderApi.advance(created.orderId, status);
      status = next;
    }
    await waitFor(() => events.at(-1)?.status === "PICKED_UP");
    source.close();
    expect(events.map((event) => event.status)).toEqual(["PENDING", "ACCEPTED", "PREPARING", "READY", "PICKED_UP"]);

    // 7) REST 폴링 폴백, 내 주문 내역, 빠른 재주문, 스탬프 적립
    expect((await orderTrackingApi.fetchStatus(created.orderId)).status).toBe("PICKED_UP");
    expect((await orderApi.history()).result[0]).toMatchObject({ orderId: created.orderId, status: "PICKED_UP" });
    expect((await storeApi.quickReorders())[0]).toMatchObject({ storeId });
    expect((await authApi.rewards()).stampCount).toBe(1);
    expect(await authApi.coupons()).toHaveLength(0);

    // 8) 품절·영업 상태 토글이 주문 검증에 반영된다
    await menuApi.setSoldOut(storeId, String(s.menus.americano), true);
    expect((await orderApi.validate({ storeId, items })).issues[0]).toMatchObject({ reason: "SOLD_OUT" });
    await menuApi.setSoldOut(storeId, String(s.menus.americano), false);
    await storeApi.setOpen(storeId, false);
    await expect(orderApi.create({ ...request, couponId: null, idempotencyKey: crypto.randomUUID() })).rejects.toMatchObject({
      status: 409,
      code: "STORE_NOT_OPEN",
    });
    await storeApi.setOpen(storeId, true);

    // 9) 액세스 토큰이 망가져도 리프레시(body 전달)로 다시 받아 호출한다
    useAuthStore.getState().setAccessToken("broken-token");
    expect((await authApi.me()).user.id).toBe(login.user.id);
  }, 60_000);
});
