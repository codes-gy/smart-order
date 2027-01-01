import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { watchStoreOrders } from "@/api/storeOrderStream";
import { useAuthStore } from "@/stores/authStore";
import type { ConnectionStatus } from "@/types/common.types";

const encoder = new TextEncoder();

describe("매장 주문 실시간 구독", () => {
  const fetchMock = vi.fn<(url: string, init: RequestInit) => Promise<Response>>();
  const streams: ReadableStreamDefaultController<Uint8Array>[] = [];
  const statuses: ConnectionStatus[] = [];
  const onChange = vi.fn();
  let stop: () => void = () => undefined;

  const openStream = async () =>
    new Response(new ReadableStream<Uint8Array>({ start: (controller) => void streams.push(controller) }), { status: 200 });
  const start = async () => {
    stop = watchStoreOrders("7", { onChange, onStatus: (status) => statuses.push(status) });
    await vi.advanceTimersByTimeAsync(0);
  };

  beforeEach(() => {
    vi.useFakeTimers();
    fetchMock.mockReset().mockImplementation(openStream);
    onChange.mockReset();
    streams.length = 0;
    statuses.length = 0;
    vi.stubGlobal("fetch", fetchMock);
    useAuthStore.setState({ storeSession: { storeId: "7", storeName: "강남점", accessToken: "store-token" } });
  });

  afterEach(() => {
    stop();
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it("매장 토큰으로 구독하고, 주문 이벤트가 올 때만 알린다", async () => {
    await start();
    expect(fetchMock.mock.calls[0][0]).toMatch(/\/orders\/store\/7\/events$/);
    expect(fetchMock.mock.calls[0][1].headers).toMatchObject({ Authorization: "Bearer store-token" });
    expect(statuses).toEqual(["connecting", "open"]);
    // 연결되기 전에 들어온 주문을 놓치지 않게 열리면 한 번 다시 읽는다.
    expect(onChange).toHaveBeenCalledTimes(1);

    streams[0].enqueue(encoder.encode("event: ping\ndata: ping\n\n"));
    await vi.advanceTimersByTimeAsync(0);
    expect(onChange).toHaveBeenCalledTimes(1);

    streams[0].enqueue(encoder.encode('event: message\ndata: {"orderId":"1","status":"PENDING"}\n\n'));
    await vi.advanceTimersByTimeAsync(0);
    expect(onChange).toHaveBeenCalledTimes(2);
  });

  it("끊기면 간격을 늘리며 계속 다시 붙고, 다시 열리면 간격을 처음으로 되돌린다", async () => {
    fetchMock.mockImplementation(async () => new Response(null, { status: 503 }));
    await start();
    expect(statuses.at(-1)).toBe("reconnecting");

    // 1, 2, 4, 8초 뒤에 다시 붙고 그 뒤로는 8초마다 시도한다.
    for (const [index, delay] of [1000, 2000, 4000, 8000, 8000].entries()) {
      await vi.advanceTimersByTimeAsync(delay - 1);
      expect(fetchMock).toHaveBeenCalledTimes(index + 1);
      await vi.advanceTimersByTimeAsync(1);
      expect(fetchMock).toHaveBeenCalledTimes(index + 2);
    }

    fetchMock.mockImplementation(openStream);
    await vi.advanceTimersByTimeAsync(8000);
    expect(statuses.at(-1)).toBe("open");
    expect(onChange).toHaveBeenCalledTimes(1);

    streams[0].close();
    await vi.advanceTimersByTimeAsync(0);
    expect(statuses.at(-1)).toBe("reconnecting");
    await vi.advanceTimersByTimeAsync(1000);
    expect(statuses.at(-1)).toBe("open");
  });

  it("화면을 떠나면 다시 붙지 않는다", async () => {
    fetchMock.mockImplementation(async () => new Response(null, { status: 503 }));
    await start();
    stop();
    await vi.advanceTimersByTimeAsync(60_000);

    expect(fetchMock).toHaveBeenCalledTimes(1);
  });
});
