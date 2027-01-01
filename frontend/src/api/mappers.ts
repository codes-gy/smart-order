/**
 * 백엔드 응답(backendTypes.ts)을 화면 타입(src/types)으로 바꾸는 순수 함수 모음.
 * 계약이 어긋나는 지점(메뉴 price/status ↔ basePrice/isSoldOut, 카테고리 단위 메뉴 조회 ↔ 매장 단위 메뉴 등)을
 * 한곳에서 맞춘다. 네트워크와 무관해서 단위 테스트(mappers.test.ts)로 계약을 고정한다.
 */
import type { BackendCategory, BackendMenu, BackendOrder } from "@/api/backendTypes";
import type { MenuItem, StoreMenuResponse } from "@/types/menu.types";
import type { OrderHistoryItem, OrderStatus, OrderTrackingEvent } from "@/types/order.types";
import type { QuickReorderItem } from "@/types/store.types";

/** 백엔드 OrderDto.OrderTrackingEvent.STATUS_MESSAGE와 같은 문구 (REST 폴링 응답에는 message가 없어 여기서 채운다) */
export const ORDER_STATUS_MESSAGE: Record<OrderStatus, string> = {
  PAYMENT_PENDING: "결제를 기다리고 있어요",
  EXPIRED: "결제 시간이 지나 주문이 취소됐어요",
  PENDING: "주문을 접수하고 있어요",
  ACCEPTED: "매장에서 주문을 확인했어요",
  PREPARING: "음료를 제조하고 있어요",
  READY: "픽업 준비가 완료됐어요",
  PICKED_UP: "픽업이 완료됐어요",
  CANCELLED: "주문이 취소됐어요",
};

/** 백엔드 OrderTrackingEvent.NOT_ACCEPTED_MESSAGE와 같은 문구 */
export const NOT_ACCEPTED_MESSAGE = "매장이 주문을 확인하지 못해 자동으로 취소됐어요";

/** 매장 관리자가 "다음 단계" 버튼을 눌렀을 때 갈 상태. 백엔드 OrderStatus 전이 표와 같다 */
const NEXT_STATUS: Partial<Record<OrderStatus, OrderStatus>> = {
  PENDING: "ACCEPTED",
  ACCEPTED: "PREPARING",
  PREPARING: "READY",
  READY: "PICKED_UP",
};

export function nextOrderStatus(status: OrderStatus): OrderStatus | null {
  return NEXT_STATUS[status] ?? null;
}

export function toMenuItem(menu: BackendMenu): MenuItem {
  return {
    id: String(menu.id),
    categoryId: String(menu.categoryId),
    name: menu.name,
    description: menu.description ?? "",
    basePrice: menu.price,
    isSoldOut: menu.status === "SOLD_OUT",
    optionGroups: menu.optionGroups.map((group) => ({
      id: String(group.id),
      name: group.name,
      type: group.type,
      required: group.required,
      choices: group.choices.map((choice) => ({
        id: String(choice.id),
        label: choice.label,
        priceDelta: choice.priceDelta,
        isSoldOut: choice.isSoldOut,
      })),
    })),
  };
}

/**
 * 백엔드는 매장 → 카테고리 목록, 카테고리 → 메뉴 목록으로 나눠 준다. 화면은 매장 단위 { categories, items }를 쓴다.
 * 숨김(HIDDEN) 메뉴는 고객·관리자 화면 모두에서 뺀다(백엔드도 숨김 메뉴 주문을 막는다).
 */
export function toStoreMenu(categories: BackendCategory[], menusByCategory: BackendMenu[][]): StoreMenuResponse {
  const sorted = [...categories].sort((a, b) => a.order - b.order);
  const items = menusByCategory
    .flat()
    .filter((menu) => menu.status !== "HIDDEN")
    .sort((a, b) => a.displayOrder - b.displayOrder)
    .map(toMenuItem);
  return {
    categories: sorted.map((category) => ({ id: String(category.id), name: category.name })),
    items,
  };
}

export function toTrackingEvent(order: BackendOrder): OrderTrackingEvent {
  return {
    orderId: order.id,
    status: order.status,
    updatedAt: order.updatedAt,
    message: order.cancelReason === "NOT_ACCEPTED" ? NOT_ACCEPTED_MESSAGE : ORDER_STATUS_MESSAGE[order.status],
  };
}

const NOT_REORDERABLE: OrderStatus[] = ["CANCELLED", "PAYMENT_PENDING", "EXPIRED"];

/** 내 주문 내역에서 매장별 가장 최근 주문을 골라 "빠른 재주문" 카드로 만든다(취소, 결제되지 않은 주문 제외, 최근순). */
export function toQuickReorders(history: OrderHistoryItem[], limit = 3): QuickReorderItem[] {
  const latestByStore = new Map<string, OrderHistoryItem>();
  for (const order of history) {
    if (NOT_REORDERABLE.includes(order.status)) continue;
    const prev = latestByStore.get(order.storeId);
    if (!prev || prev.createdAt < order.createdAt) latestByStore.set(order.storeId, order);
  }
  return [...latestByStore.values()]
    .sort((a, b) => (a.createdAt < b.createdAt ? 1 : -1))
    .slice(0, limit)
    .map((order) => ({
      storeId: order.storeId,
      storeName: order.storeName,
      menuSummary: order.itemsSummary,
      lastOrderedAt: order.createdAt,
    }));
}
