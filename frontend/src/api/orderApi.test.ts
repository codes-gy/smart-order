import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { orderApi } from "@/api/orderApi";
import { storeApi } from "@/api/storeApi";
import { useAuthStore } from "@/stores/authStore";

const page = { result: [], meta: { nextCursor: null, hasNext: false } };

describe("주문 목록 나눠 읽기", () => {
  const fetchMock = vi.fn<(url: string, init: RequestInit) => Promise<Response>>();
  const requestedUrl = () => new URL(fetchMock.mock.calls[0][0], "http://localhost");

  beforeEach(() => {
    fetchMock.mockReset();
    fetchMock.mockImplementation(async () => new Response(JSON.stringify(page), { status: 200 }));
    vi.stubGlobal("fetch", fetchMock);
    useAuthStore.setState({ tokens: { accessToken: "a", refreshToken: "r" }, isAuthenticated: true });
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("첫 쪽은 커서 없이, 다음 쪽은 앞 쪽의 커서로 내 주문을 부른다", async () => {
    await orderApi.history();
    expect(requestedUrl().pathname).toBe("/orders/me");
    expect(requestedUrl().searchParams.has("cursor")).toBe(false);

    fetchMock.mockClear();
    await orderApi.history({ cursor: "120" });
    expect(requestedUrl().searchParams.get("cursor")).toBe("120");
  });

  it("매장 큐는 끝난 주문을 빼고 진행 중인 상태만 부른다", async () => {
    await orderApi.storeQueue("7", { cursor: "55" });

    expect(requestedUrl().pathname).toBe("/orders/store/7");
    expect(requestedUrl().searchParams.getAll("status")).toEqual(["PENDING", "ACCEPTED", "PREPARING", "READY"]);
    expect(requestedUrl().searchParams.get("cursor")).toBe("55");
  });

  it("빠른 재주문은 최근 50건에서 고른다", async () => {
    await storeApi.quickReorders();

    expect(requestedUrl().searchParams.get("limit")).toBe("50");
  });
});
