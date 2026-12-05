import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { apiRequest } from "@/api/apiClient";
import { useAuthStore } from "@/stores/authStore";

type FetchCall = [string, RequestInit];

function jsonResponse(status: number, body?: unknown): Response {
  return new Response(body === undefined ? null : JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

describe("apiClient", () => {
  const fetchMock = vi.fn<(url: string, init: RequestInit) => Promise<Response>>();

  beforeEach(() => {
    fetchMock.mockReset();
    vi.stubGlobal("fetch", fetchMock);
    useAuthStore.setState({
      user: null,
      tokens: { accessToken: "old-access", refreshToken: "refresh-1" },
      isAuthenticated: true,
      storeSession: { storeId: "7", storeName: "역삼점", accessToken: "store-access" },
      isStoreAuthenticated: true,
    });
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("401이면 리프레시 토큰을 JSON body의 refreshToken으로 보내 갱신하고 원 요청을 재시도한다", async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse(401, { code: "UNAUTHORIZED", message: "만료" }))
      .mockResolvedValueOnce(jsonResponse(200, { accessToken: "new-access" }))
      .mockResolvedValueOnce(jsonResponse(200, { ok: true }));

    const result = await apiRequest<{ ok: boolean }>("/members/me");

    expect(result).toEqual({ ok: true });
    const [refreshUrl, refreshInit] = fetchMock.mock.calls[1] as FetchCall;
    expect(refreshUrl).toMatch(/\/auth\/refresh$/);
    expect(JSON.parse(refreshInit.body as string)).toEqual({ refreshToken: "refresh-1" });
    expect((refreshInit.headers as Record<string, string>).Authorization).toBeUndefined();
    const [, retryInit] = fetchMock.mock.calls[2] as FetchCall;
    expect((retryInit.headers as Record<string, string>).Authorization).toBe("Bearer new-access");
    expect(useAuthStore.getState().tokens?.accessToken).toBe("new-access");
  });

  it("store 스코프는 매장 토큰을 쓰고, 401이면 리프레시 없이 매장 세션을 지운다", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse(401, { code: "UNAUTHORIZED", message: "만료" }));

    await expect(apiRequest("/orders/store/7", { scope: "store" })).rejects.toMatchObject({ status: 401 });

    const [, init] = fetchMock.mock.calls[0] as FetchCall;
    expect((init.headers as Record<string, string>).Authorization).toBe("Bearer store-access");
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(useAuthStore.getState().storeSession).toBeNull();
  });

  it("에러 응답 바디(code, message)를 ApiError로 넘긴다", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse(409, { code: "STORE_NOT_OPEN", message: "닫힘" }));

    await expect(apiRequest("/orders", { method: "POST", body: {} })).rejects.toMatchObject({
      status: 409,
      code: "STORE_NOT_OPEN",
    });
  });
});
