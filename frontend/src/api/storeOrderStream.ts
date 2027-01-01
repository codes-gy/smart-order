import { openSseStream } from "@/api/sseStream";
import type { ConnectionStatus } from "@/types/common.types";
import { SSE_RECONNECT_DELAYS_MS } from "@/utils/constants";

export interface StoreOrderStreamHandlers {
  /** 새 주문이나 상태 변경이 왔거나, (다시) 연결돼 그동안 놓친 것이 있을 수 있을 때. 목록을 다시 읽으면 된다 */
  onChange: () => void;
  onStatus: (status: ConnectionStatus) => void;
}

/**
 * 매장의 주문 변화를 실시간으로 받는다. 매장 화면은 하루 종일 켜 두므로 끊겨도 포기하지 않고,
 * 간격을 1, 2, 4, 8초로 늘린 뒤 8초마다 계속 다시 붙는다. 돌려준 함수를 부르면 멈춘다.
 */
export function watchStoreOrders(storeId: string, { onChange, onStatus }: StoreOrderStreamHandlers): () => void {
  let attempt = 0;
  let source: { close: () => void } | undefined;
  let timer: ReturnType<typeof setTimeout> | undefined;

  const connect = () => {
    source = openSseStream(
      `/orders/store/${storeId}/events`,
      {
        onOpen: () => {
          attempt = 0;
          onStatus("open");
          onChange();
        },
        onData: onChange,
        onError: () => {
          onStatus("reconnecting");
          timer = setTimeout(connect, SSE_RECONNECT_DELAYS_MS[Math.min(attempt, SSE_RECONNECT_DELAYS_MS.length - 1)]);
          attempt += 1;
        },
      },
      "store",
    );
  };

  onStatus("connecting");
  connect();

  return () => {
    clearTimeout(timer);
    source?.close();
  };
}
