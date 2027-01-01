import { apiRequest } from "@/api/apiClient";
import type { BackendOrder } from "@/api/backendTypes";
import { toTrackingEvent } from "@/api/mappers";
import { openSseStream } from "@/api/sseStream";
import type { OrderTrackingEvent } from "@/types/order.types";

export interface OrderTrackingEventSourceHandlers {
  onOpen?: () => void;
  onMessage: (event: OrderTrackingEvent) => void;
  onError: () => void;
}

/**
 * 주문 추적 도메인 API 파사드 (PRD 4.4, 6.B).
 * openEventSource는 GET /orders/{id}/events(SSE)를 읽는다. 끊기거나 실패하면 onError를 한 번 부르고,
 * 재연결과 폴링 폴백은 useOrderTracking 훅이 맡는다.
 */
export const orderTrackingApi = {
  fetchStatus: async (orderId: string): Promise<OrderTrackingEvent> =>
    toTrackingEvent(await apiRequest<BackendOrder>(`/orders/${orderId}`)),

  openEventSource: (orderId: string, handlers: OrderTrackingEventSourceHandlers): { close: () => void } =>
    openSseStream(`/orders/${orderId}/events`, {
      onOpen: handlers.onOpen,
      onData: (data) => handlers.onMessage(JSON.parse(data) as OrderTrackingEvent),
      onError: handlers.onError,
    }),
};
