import { describe, expect, it } from "vitest";
import type { BackendCategory, BackendMenu, BackendOrder } from "@/api/backendTypes";
import { nextOrderStatus, toQuickReorders, toStoreMenu, toTrackingEvent } from "@/api/mappers";
import type { OrderHistoryItem } from "@/types/order.types";

const menu = (overrides: Partial<BackendMenu>): BackendMenu => ({
  id: 1,
  categoryId: 10,
  name: "아메리카노",
  price: 4000,
  description: null,
  imageUrl: null,
  status: "ON_SALE",
  isPopular: false,
  displayOrder: 0,
  optionGroups: [],
  ...overrides,
});

describe("toStoreMenu — 백엔드 메뉴 계약(price/status, 카테고리 단위)을 화면 계약(basePrice/isSoldOut, 매장 단위)으로", () => {
  const categories: BackendCategory[] = [
    { id: 20, storeId: 1, name: "디저트", order: 2 },
    { id: 10, storeId: 1, name: "커피", order: 1 },
  ];

  it("price→basePrice, SOLD_OUT→isSoldOut, 숫자 id→문자열 id로 바꾸고 카테고리는 order 순이다", () => {
    const result = toStoreMenu(categories, [
      [
        menu({
          id: 1,
          status: "SOLD_OUT",
          optionGroups: [
            { id: 5, name: "온도", type: "single", required: true, choices: [{ id: 7, label: "아이스", priceDelta: 500, isSoldOut: false }] },
          ],
        }),
      ],
      [menu({ id: 2, categoryId: 20, name: "치즈케이크", price: 6000 })],
    ]);

    expect(result.categories).toEqual([
      { id: "10", name: "커피" },
      { id: "20", name: "디저트" },
    ]);
    expect(result.items[0]).toMatchObject({ id: "1", categoryId: "10", basePrice: 4000, isSoldOut: true, description: "" });
    expect(result.items[0].optionGroups[0]).toEqual({
      id: "5",
      name: "온도",
      type: "single",
      required: true,
      choices: [{ id: "7", label: "아이스", priceDelta: 500, isSoldOut: false }],
    });
    expect(result.items[1]).toMatchObject({ id: "2", basePrice: 6000, isSoldOut: false });
  });

  it("숨김(HIDDEN) 메뉴는 뺀다", () => {
    const result = toStoreMenu(categories, [[menu({ id: 1 }), menu({ id: 3, status: "HIDDEN" })]]);

    expect(result.items.map((item) => item.id)).toEqual(["1"]);
  });
});

describe("주문 상태", () => {
  it("다음 단계는 백엔드 전이 표와 같고 끝 상태는 없다", () => {
    expect(nextOrderStatus("PENDING")).toBe("ACCEPTED");
    expect(nextOrderStatus("READY")).toBe("PICKED_UP");
    expect(nextOrderStatus("PICKED_UP")).toBeNull();
    expect(nextOrderStatus("CANCELLED")).toBeNull();
    expect(nextOrderStatus("PAYMENT_PENDING")).toBeNull();
    expect(nextOrderStatus("EXPIRED")).toBeNull();
  });

  it("매장이 받지 않아 취소된 주문은 취소 이유를 알려 준다", () => {
    const order = { id: "42", status: "CANCELLED", cancelReason: "NOT_ACCEPTED" } as BackendOrder;

    expect(toTrackingEvent(order).message).toBe("매장이 주문을 확인하지 못해 자동으로 취소됐어요");
    expect(toTrackingEvent({ ...order, cancelReason: "STORE" }).message).toBe("주문이 취소됐어요");
  });

  it("REST 폴링 응답(OrderResponse)을 추적 이벤트로 바꾸며 상태 문구를 채운다", () => {
    const order = { id: "42", status: "READY", updatedAt: "2026-12-05T10:00:00" } as BackendOrder;

    expect(toTrackingEvent(order)).toEqual({
      orderId: "42",
      status: "READY",
      updatedAt: "2026-12-05T10:00:00",
      message: "픽업 준비가 완료됐어요",
    });
  });
});

describe("toQuickReorders", () => {
  const order = (orderId: string, storeId: string, createdAt: string, status: OrderHistoryItem["status"] = "PICKED_UP") =>
    ({ orderId, storeId, storeName: `매장${storeId}`, status, totalAmount: 0, itemsSummary: `요약${orderId}`, createdAt }) as OrderHistoryItem;

  it("매장별 최근 주문 하나씩, 최근순, 취소와 결제되지 않은 주문 제외", () => {
    const result = toQuickReorders([
      order("1", "A", "2026-12-01T10:00:00"),
      order("2", "A", "2026-12-03T10:00:00"),
      order("3", "B", "2026-12-04T10:00:00", "CANCELLED"),
      order("4", "C", "2026-12-02T10:00:00"),
      order("5", "D", "2026-12-05T10:00:00", "PAYMENT_PENDING"),
      order("6", "C", "2026-12-05T10:00:00", "EXPIRED"),
    ]);

    expect(result.map((item) => [item.storeId, item.menuSummary])).toEqual([
      ["A", "요약2"],
      ["C", "요약4"],
    ]);
  });
});
