import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { authApi } from "@/api/authApi";
import { useAuthStore } from "@/stores/authStore";

type FetchCall = [string, RequestInit];

describe("authApi 로그아웃", () => {
  const fetchMock = vi.fn<(url: string, init: RequestInit) => Promise<Response>>();

  beforeEach(() => {
    fetchMock.mockReset();
    fetchMock.mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal("fetch", fetchMock);
    useAuthStore.setState({
      user: null,
      tokens: { accessToken: "access-1", refreshToken: "refresh-1" },
      isAuthenticated: true,
      storeSession: { storeId: "7", storeName: "역삼점", accessToken: "store-access" },
      isStoreAuthenticated: true,
    });
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("logout은 이 기기의 리프레시 토큰을 body로 보내 이 기기만 로그아웃한다", async () => {
    await authApi.logout();

    const [url, init] = fetchMock.mock.calls[0] as FetchCall;
    expect(url).toMatch(/\/auth\/logout$/);
    expect(JSON.parse(init.body as string)).toEqual({ refreshToken: "refresh-1" });
  });

  it("logoutAll은 모든 기기 로그아웃 엔드포인트를 회원 토큰으로 부른다", async () => {
    await authApi.logoutAll();

    const [url, init] = fetchMock.mock.calls[0] as FetchCall;
    expect(url).toMatch(/\/auth\/logout-all$/);
    expect((init.headers as Record<string, string>).Authorization).toBe("Bearer access-1");
  });

  it("storeLogout은 매장 토큰으로 매장 로그아웃을 부른다", async () => {
    await authApi.storeLogout();

    const [url, init] = fetchMock.mock.calls[0] as FetchCall;
    expect(url).toMatch(/\/auth\/store-logout$/);
    expect((init.headers as Record<string, string>).Authorization).toBe("Bearer store-access");
  });
});
