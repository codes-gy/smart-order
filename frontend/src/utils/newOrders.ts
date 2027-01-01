import type { OrderHistoryItem } from "@/types/order.types";

/**
 * 매장 큐를 다시 읽을 때마다 부르면 새로 들어온 접수 대기 주문만 돌려준다. 처음 읽은 목록은 기준으로만 쓴다.
 * 결제한 순서가 주문한 순서와 다를 수 있어 번호 크기가 아니라 본 적이 있는지로 가린다.
 */
export function createNewOrderDetector(): (orders: OrderHistoryItem[]) => OrderHistoryItem[] {
  let seen: Set<string> | null = null;

  return (orders) => {
    const known = seen;
    seen = new Set([...(known ?? []), ...orders.map((order) => order.orderId)]);
    return known ? orders.filter((order) => order.status === "PENDING" && !known.has(order.orderId)) : [];
  };
}
