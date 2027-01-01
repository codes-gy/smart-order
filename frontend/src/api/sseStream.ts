import { API_BASE_URL, currentAccessToken, type RequestConfig } from "@/api/apiClient";
import { parseSseBuffer } from "@/api/sse";

export interface SseStreamHandlers {
  onOpen?: () => void;
  /** `event: message`의 data. ping 하트비트는 넘기지 않는다 */
  onData: (data: string) => void;
  /** 연결에 실패했거나 끊겼을 때 한 번 부른다. 다시 붙는 일은 부른 쪽이 맡는다 */
  onError: () => void;
}

/**
 * SSE를 fetch 스트림으로 읽는다. 브라우저 EventSource는 Authorization 헤더를 붙일 수 없어서다.
 */
export function openSseStream(
  path: string,
  { onOpen, onData, onError }: SseStreamHandlers,
  scope: RequestConfig["scope"] = "member",
): { close: () => void } {
  const controller = new AbortController();
  let closed = false;
  const fail = () => {
    if (!closed) {
      closed = true;
      onError();
    }
  };

  (async () => {
    const token = currentAccessToken(scope);
    const response = await fetch(`${API_BASE_URL}${path}`, {
      headers: { Accept: "text/event-stream", ...(token ? { Authorization: `Bearer ${token}` } : {}) },
      signal: controller.signal,
    });
    if (closed) return;
    if (!response.ok || !response.body) {
      fail();
      return;
    }
    onOpen?.();

    const reader = response.body.getReader();
    const decoder = new TextDecoder();
    let buffer = "";
    for (;;) {
      const { done, value } = await reader.read();
      if (done || closed) break;
      buffer += decoder.decode(value, { stream: true });
      const { events, rest } = parseSseBuffer(buffer);
      buffer = rest;
      for (const event of events) {
        if (event.event === "message") onData(event.data);
      }
    }
    // 서버가 스트림을 닫았다(타임아웃, 배포 등).
    fail();
  })().catch(fail);

  return {
    close: () => {
      closed = true;
      controller.abort();
    },
  };
}
