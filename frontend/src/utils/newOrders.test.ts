import { describe, expect, it } from "vitest";
import type { OrderHistoryItem, OrderStatus } from "@/types/order.types";
import { createNewOrderDetector } from "@/utils/newOrders";

const order = (orderId: string, status: OrderStatus = "PENDING") => ({ orderId, status }) as OrderHistoryItem;
const ids = (orders: OrderHistoryItem[]) => orders.map((item) => item.orderId);

describe("새 주문 찾기", () => {
  it("처음 읽은 목록은 알리지 않고, 그 뒤에 나타난 접수 대기 주문만 한 번 알린다", () => {
    const detect = createNewOrderDetector();

    expect(ids(detect([order("1"), order("2", "ACCEPTED")]))).toEqual([]);
    expect(ids(detect([order("3"), order("1"), order("2", "ACCEPTED")]))).toEqual(["3"]);
    expect(ids(detect([order("3"), order("1"), order("2", "PREPARING")]))).toEqual([]);
  });

  it("먼저 만들었지만 늦게 결제해 번호가 작은 주문도 알린다", () => {
    const detect = createNewOrderDetector();
    detect([order("11")]);

    expect(ids(detect([order("11"), order("10")]))).toEqual(["10"]);
  });

  it("처음에 주문이 없던 매장의 첫 주문도 알린다", () => {
    const detect = createNewOrderDetector();
    detect([]);

    expect(ids(detect([order("1")]))).toEqual(["1"]);
  });

  it("다른 기기에서 이미 받은 주문은 알리지 않는다", () => {
    const detect = createNewOrderDetector();
    detect([]);

    expect(ids(detect([order("1", "ACCEPTED")]))).toEqual([]);
  });
});
