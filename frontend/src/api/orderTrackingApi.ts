import { API_BASE_URL, apiRequest, currentAccessToken } from "@/api/apiClient";
import type { BackendOrder } from "@/api/backendTypes";
import { toTrackingEvent } from "@/api/mappers";
import { parseSseBuffer } from "@/api/sse";
import type { OrderTrackingEvent } from "@/types/order.types";

export interface OrderTrackingEventSourceHandlers {
  onOpen?: () => void;
  onMessage: (event: OrderTrackingEvent) => void;
  onError: () => void;
}

/**
 * 주문 추적 도메인 API 파사드 (PRD 4.4, 6.B).
 * openEventSource는 GET /orders/{id}/events(SSE)를 fetch 스트림으로 읽는다 — 브라우저 EventSource는
 * Authorization 헤더를 붙일 수 없어서다. 끊기거나 실패하면 onError를 한 번 부르고, 재연결·폴링 폴백은
 * useOrderTracking 훅이 맡는다. `event: ping` 하트비트는 무시한다.
 */
export const orderTrackingApi = {
  fetchStatus: async (orderId: string): Promise<OrderTrackingEvent> =>
    toTrackingEvent(await apiRequest<BackendOrder>(`/orders/${orderId}`)),

  openEventSource: (orderId: string, handlers: OrderTrackingEventSourceHandlers): { close: () => void } => {
    const controller = new AbortController();
    let closed = false;
    const fail = () => {
      if (!closed) {
        closed = true;
        handlers.onError();
      }
    };

    (async () => {
      const token = currentAccessToken();
      const response = await fetch(`${API_BASE_URL}/orders/${orderId}/events`, {
        headers: { Accept: "text/event-stream", ...(token ? { Authorization: `Bearer ${token}` } : {}) },
        signal: controller.signal,
      });
      if (!response.ok || !response.body) {
        fail();
        return;
      }
      handlers.onOpen?.();

      const reader = response.body.getReader();
      const decoder = new TextDecoder();
      let buffer = "";
      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        buffer += decoder.decode(value, { stream: true });
        const { events, rest } = parseSseBuffer(buffer);
        buffer = rest;
        for (const event of events) {
          if (event.event !== "message") continue;
          handlers.onMessage(JSON.parse(event.data) as OrderTrackingEvent);
        }
      }
      // 서버가 스트림을 닫았다(타임아웃 등) — 훅이 재연결한다.
      fail();
    })().catch(() => {
      if (!controller.signal.aborted) fail();
    });

    return {
      close: () => {
        closed = true;
        controller.abort();
      },
    };
  },
};
