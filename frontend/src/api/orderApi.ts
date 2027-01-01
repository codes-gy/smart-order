import { apiRequest } from "@/api/apiClient";
import type { BackendOrder } from "@/api/backendTypes";
import { nextOrderStatus } from "@/api/mappers";
import { ApiError, type CursorResponse } from "@/types/common.types";
import type {
  CreateOrderRequest,
  CreateOrderResponse,
  OrderHistoryItem,
  OrderLineItemInput,
  OrderStatus,
  ValidateOrderRequest,
  ValidateOrderResponse,
} from "@/types/order.types";

/** 매장이 처리해야 하는 주문 상태. 끝난 주문은 큐에서 부르지 않는다 */
const ACTIVE_STATUSES: OrderStatus[] = ["PENDING", "ACCEPTED", "PREPARING", "READY"];

export interface OrderPageParams {
  /** 앞 쪽의 meta.nextCursor. 없으면 첫 쪽 */
  cursor?: string | null;
  /** 한 쪽 건수. 서버가 50건까지만 준다 */
  limit?: number;
}

function pageQuery({ cursor, limit }: OrderPageParams, statuses: OrderStatus[] = []): string {
  const query = new URLSearchParams(statuses.map((status) => ["status", status]));
  if (cursor) query.set("cursor", cursor);
  if (limit) query.set("limit", String(limit));
  return query.size > 0 ? `?${query.toString()}` : "";
}

/** 화면은 id를 문자열로 다루고 백엔드는 Long을 받는다 — 요청을 보낼 때 숫자로 바꾼다 */
function toBackendItems(items: OrderLineItemInput[]) {
  return items.map((item) => ({
    menuId: Number(item.menuId),
    quantity: item.quantity,
    optionChoiceIds: item.optionChoiceIds.map(Number),
  }));
}

/** 주문 도메인 API 파사드 (PRD 6.B, 4.2). 백엔드 OrderController(/orders/**)를 호출한다. */
export const orderApi = {
  validate: (request: ValidateOrderRequest): Promise<ValidateOrderResponse> =>
    apiRequest<ValidateOrderResponse, unknown>("/orders/validate", {
      method: "POST",
      body: { storeId: Number(request.storeId), items: toBackendItems(request.items) },
    }),

  /**
   * 주문 생성. 체크아웃 1회 시도에 발급한 idempotencyKey를 X-Idempotency-Key 헤더로 그대로 보낸다
   * (재시도 때마다 새 키를 만들면 서버가 중복 주문을 막을 수 없다).
   */
  create: (request: CreateOrderRequest): Promise<CreateOrderResponse> =>
    apiRequest<CreateOrderResponse, unknown>("/orders", {
      method: "POST",
      headers: { "X-Idempotency-Key": request.idempotencyKey },
      body: {
        storeId: Number(request.storeId),
        items: toBackendItems(request.items),
        packagingType: request.packagingType,
        couponId: request.couponId === null ? null : Number(request.couponId),
        useStamp: request.useStamp,
      },
    }),

  /** 내 주문 내역 한 쪽(최신순) */
  history: (params: OrderPageParams = {}): Promise<CursorResponse<OrderHistoryItem>> =>
    apiRequest<CursorResponse<OrderHistoryItem>>(`/orders/me${pageQuery(params)}`),

  detail: (orderId: string): Promise<BackendOrder> => apiRequest<BackendOrder>(`/orders/${orderId}`),

  /** 고객이 결제하지 않은 자기 주문을 취소한다. 이미 결제된 주문이면 서버가 409로 거절한다 */
  cancelUnpaid: (orderId: string): Promise<BackendOrder> =>
    apiRequest<BackendOrder>(`/orders/${orderId}/cancel`, { method: "POST" }),

  /** 매장 관리자 대시보드(F-05)의 진행 중인 주문 한 쪽(최신순). STORE_ADMIN 토큰 */
  storeQueue: (storeId: string, params: OrderPageParams = {}): Promise<CursorResponse<OrderHistoryItem>> =>
    apiRequest<CursorResponse<OrderHistoryItem>>(`/orders/store/${storeId}${pageQuery(params, ACTIVE_STATUSES)}`, {
      scope: "store",
    }),

  /** 현재 상태의 다음 단계로 바꾼다. 서버가 전이 표로 다시 검증한다(잘못된 전이는 409). */
  advance: async (orderId: string, currentStatus: OrderStatus): Promise<void> => {
    const next = nextOrderStatus(currentStatus);
    if (!next) {
      throw new ApiError(409, { code: "INVALID_TRANSITION", message: "더 진행할 수 없는 주문이에요." });
    }
    await changeStatus(orderId, next);
  },

  /** 매장이 접수된 주문을 취소한다 */
  cancel: async (orderId: string): Promise<void> => {
    await changeStatus(orderId, "CANCELLED");
  },
};

function changeStatus(orderId: string, status: OrderStatus): Promise<unknown> {
  return apiRequest<unknown, { status: OrderStatus }>(`/orders/${orderId}/status`, {
    method: "PATCH",
    body: { status },
    scope: "store",
  });
}
