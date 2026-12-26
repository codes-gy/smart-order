import { describe, expect, it } from "vitest";
import { idempotencyKeyFor, type OrderAttempt } from "@/utils/idempotency";

const content = {
  storeId: "1",
  items: [
    { menuId: "1", quantity: 2, optionChoiceIds: ["10", "11"] },
    { menuId: "2", quantity: 1, optionChoiceIds: [] },
  ],
  packagingType: "TAKE_OUT" as const,
  couponId: null,
  useStamp: false,
};

describe("idempotencyKeyFor", () => {
  it("첫 시도에는 새 키를 만든다", () => {
    expect(idempotencyKeyFor(null, content).key).toMatch(/^[0-9a-f-]{36}$/);
  });

  it("내용이 그대로인 재시도는 같은 키를 쓴다", () => {
    const first = idempotencyKeyFor(null, content);
    expect(idempotencyKeyFor(first, structuredClone(content)).key).toBe(first.key);
  });

  it("항목 순서나 옵션 순서만 바뀌면 같은 키를 쓴다", () => {
    const first = idempotencyKeyFor(null, content);
    const reordered = {
      ...content,
      items: [content.items[1], { ...content.items[0], optionChoiceIds: ["11", "10"] }],
    };
    expect(idempotencyKeyFor(first, reordered).key).toBe(first.key);
  });

  it.each([
    ["매장", { storeId: "2" }],
    ["수량", { items: [{ ...content.items[0], quantity: 3 }, content.items[1]] }],
    ["옵션", { items: [{ ...content.items[0], optionChoiceIds: ["10"] }, content.items[1]] }],
    ["항목 삭제", { items: [content.items[0]] }],
    ["포장 방식", { packagingType: "DINE_IN" as const }],
    ["쿠폰", { couponId: "7" }],
    ["스탬프", { useStamp: true }],
  ])("%s이(가) 바뀌면 새 키를 쓴다", (_, change) => {
    const first: OrderAttempt = idempotencyKeyFor(null, content);
    expect(idempotencyKeyFor(first, { ...content, ...change }).key).not.toBe(first.key);
  });
});
