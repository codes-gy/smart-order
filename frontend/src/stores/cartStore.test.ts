import { beforeEach, describe, expect, it } from "vitest";
import { restoreCart, useCartStore } from "@/stores/cartStore";
import type { CartLineItem } from "@/types/cart.types";

const line = (lineId: string, quantity = 1, storeId = "1"): CartLineItem => ({
  lineId,
  storeId,
  storeName: "매장",
  menuId: lineId,
  menuName: "라떼",
  unitPrice: 4500,
  quantity,
  selections: [],
  optionSummary: [],
});

const quantities = () => useCartStore.getState().items.map((item) => item.quantity);

describe("장바구니 상한", () => {
  beforeEach(() => useCartStore.setState({ items: [], couponId: null, useStamp: false }));

  it("상한 안에서는 같은 항목의 수량을 더한다", () => {
    const { addItem } = useCartStore.getState();
    addItem(line("a", 98));

    expect(addItem(line("a", 1))).toBeNull();
    expect(quantities()).toEqual([99]);
  });

  it("더한 수량이 99개를 넘으면 99개로 맞추고 알려 준다", () => {
    const { addItem } = useCartStore.getState();
    addItem(line("a", 60));

    expect(addItem(line("a", 60))).toBe("quantity");
    expect(quantities()).toEqual([99]);
  });

  it("항목이 50개면 새 항목은 담지 않지만 있던 항목의 수량은 늘릴 수 있다", () => {
    const { addItem } = useCartStore.getState();
    for (let i = 0; i < 50; i++) expect(addItem(line(`m${i}`))).toBeNull();

    expect(addItem(line("new"))).toBe("items");
    expect(useCartStore.getState().items).toHaveLength(50);
    expect(addItem(line("m0"))).toBeNull();
    expect(quantities()[0]).toBe(2);
  });

  it("항목이 50개여도 다른 매장 메뉴는 장바구니를 새로 시작하며 담는다", () => {
    const { addItem } = useCartStore.getState();
    for (let i = 0; i < 50; i++) addItem(line(`m${i}`));

    expect(addItem(line("other", 1, "2"))).toBeNull();
    expect(useCartStore.getState().items.map((item) => item.lineId)).toEqual(["other"]);
  });

  it("수량을 직접 바꿔도 99개를 넘지 않고, 0이면 항목을 뺀다", () => {
    const { addItem, setQuantity } = useCartStore.getState();
    addItem(line("a"));

    setQuantity("a", 100);
    expect(quantities()).toEqual([99]);
    setQuantity("a", 0);
    expect(quantities()).toEqual([]);
  });

  it("상한이 생기기 전에 저장된 장바구니를 불러오면 상한에 맞춘다", () => {
    const current = useCartStore.getState();
    const saved = { items: [line("a", 477_219), line("b", 2)], couponId: "7" };

    const restored = restoreCart(saved, current);
    expect(restored.items.map((item) => item.quantity)).toEqual([99, 2]);
    expect(restored.couponId).toBe("7");
    expect(restoreCart(undefined, current).items).toEqual([]);
  });
});
