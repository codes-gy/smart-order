import { ApiError, type ApiErrorBody } from "@/types/common.types";
import { useAuthStore } from "@/stores/authStore";

type HttpMethod = "GET" | "POST" | "PATCH" | "PUT" | "DELETE";

export interface RequestConfig<TBody = never> {
  method?: HttpMethod;
  body?: TBody;
  headers?: Record<string, string>;
  /** true면 X-Idempotency-Key를 자동 생성해 헤더에 포함한다 (예: 주문 생성 POST /orders) */
  idempotent?: boolean;
  /** true면 Authorization 헤더를 붙이지 않는다 (로그인/SMS 인증 등 인증 전 호출) */
  skipAuth?: boolean;
  /**
   * 어떤 세션의 토큰을 쓸지. "member"(기본)는 고객 토큰 + 401 시 Silent Refresh,
   * "store"는 매장(POS) 토큰을 쓰고 리프레시 토큰이 없어 401이면 매장 세션을 지운다.
   */
  scope?: "member" | "store";
  signal?: AbortSignal;
}

/** 백엔드 주소. 끝의 `/`는 떼어 경로와 이어 붙인다. 비우면 같은 오리진으로 요청한다. */
export const API_BASE_URL = (process.env.NEXT_PUBLIC_API_BASE_URL ?? "").replace(/\/+$/, "");

let refreshInFlight: Promise<string> | null = null;

async function parseJsonSafely<T>(response: Response): Promise<T | null> {
  const text = await response.text();
  if (!text) return null;
  return JSON.parse(text) as T;
}

/**
 * 여러 요청이 동시에 401을 맞아도 /auth/refresh는 한 번만 호출되도록
 * in-flight Promise를 공유한다 (Silent Refresh).
 */
async function refreshAccessToken(): Promise<string> {
  if (!refreshInFlight) {
    refreshInFlight = (async () => {
      const refreshToken = useAuthStore.getState().tokens?.refreshToken;
      if (!refreshToken) {
        throw new ApiError(401, { code: "NO_REFRESH_TOKEN", message: "세션이 만료되었습니다. 다시 로그인해주세요." });
      }

      // 백엔드 계약(AuthDto.RefreshTokenRequest): 리프레시 토큰은 헤더가 아니라 JSON body의 refreshToken으로 보낸다.
      const response = await fetch(`${API_BASE_URL}/auth/refresh`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ refreshToken }),
      });

      // 5xx(예: 503 AUTH_STATE_UNAVAILABLE — 백엔드가 Redis에서 로그아웃 여부를 확인하지 못함)는 토큰이 무효라는 뜻이
      // 아니므로 세션을 지우지 않고 에러만 넘긴다. 401(로그아웃·탈퇴로 무효화, 만료) 같은 4xx만 세션을 지운다.
      if (response.status >= 500) {
        const errorBody = await parseJsonSafely<ApiErrorBody>(response);
        throw new ApiError(response.status, errorBody ?? {
          code: "REFRESH_UNAVAILABLE",
          message: "잠시 후 다시 시도해 주세요.",
        });
      }

      if (!response.ok) {
        useAuthStore.getState().clearSession();
        throw new ApiError(response.status, {
          code: "REFRESH_FAILED",
          message: "세션이 만료되었습니다. 다시 로그인해주세요.",
        });
      }

      const data = await parseJsonSafely<{ accessToken: string }>(response);
      if (!data?.accessToken) {
        useAuthStore.getState().clearSession();
        throw new ApiError(response.status, {
          code: "REFRESH_FAILED",
          message: "세션이 만료되었습니다. 다시 로그인해주세요.",
        });
      }

      useAuthStore.getState().setAccessToken(data.accessToken);
      return data.accessToken;
    })().finally(() => {
      refreshInFlight = null;
    });
  }
  return refreshInFlight;
}

function buildHeaders<TBody>(config: RequestConfig<TBody>): Record<string, string> {
  const headers: Record<string, string> = {
    "Content-Type": "application/json",
    ...config.headers,
  };

  if (config.idempotent) {
    headers["X-Idempotency-Key"] = crypto.randomUUID();
  }

  if (!config.skipAuth) {
    const accessToken = currentAccessToken(config.scope);
    if (accessToken) headers.Authorization = `Bearer ${accessToken}`;
  }

  return headers;
}

/** scope에 맞는 현재 액세스 토큰. SSE(fetch 스트림)처럼 apiRequest를 거치지 않는 호출에서도 쓴다. */
export function currentAccessToken(scope: RequestConfig["scope"] = "member"): string | undefined {
  const state = useAuthStore.getState();
  return scope === "store" ? state.storeSession?.accessToken : state.tokens?.accessToken;
}

async function performFetch<TBody>(
  path: string,
  method: HttpMethod,
  headers: Record<string, string>,
  body: TBody | undefined,
  signal: AbortSignal | undefined,
): Promise<Response> {
  try {
    return await fetch(`${API_BASE_URL}${path}`, {
      method,
      headers,
      body: body !== undefined ? JSON.stringify(body) : undefined,
      signal,
    });
  } catch {
    // fetch 자체가 실패하는 경우 = 오프라인/네트워크 유실/타임아웃
    throw new ApiError(0, { code: "NETWORK_ERROR", message: "네트워크 연결을 확인해주세요." });
  }
}

/**
 * 백엔드(NEXT_PUBLIC_API_BASE_URL) 공통 fetch 래퍼. 모든 도메인 api 모듈이 이 함수로 실제 API를 호출한다.
 * 401이면 고객 세션은 /auth/refresh로 한 번 갱신 후 재시도하고, 매장 세션은 세션을 지우고 에러를 낸다.
 */
export async function apiRequest<TResponse, TBody = never>(
  path: string,
  config: RequestConfig<TBody> = {},
): Promise<TResponse> {
  const { method = "GET", body, signal, skipAuth, scope = "member" } = config;
  const headers = buildHeaders(config);

  let response = await performFetch(path, method, headers, body, signal);

  if (response.status === 401 && !skipAuth && scope === "store") {
    // 매장 세션은 리프레시 토큰이 없다(재로그인 방식) — 만료된 세션을 지워 로그인 화면으로 보낸다.
    useAuthStore.getState().clearStoreSession();
  } else if (response.status === 401 && !skipAuth) {
    const newAccessToken = await refreshAccessToken();
    const retryHeaders = { ...headers, Authorization: `Bearer ${newAccessToken}` };
    response = await performFetch(path, method, retryHeaders, body, signal);
  }

  if (!response.ok) {
    const errorBody = await parseJsonSafely<ApiErrorBody>(response);
    throw new ApiError(
      response.status,
      errorBody ?? { code: "UNKNOWN_ERROR", message: "요청을 처리하지 못했습니다." },
    );
  }

  if (response.status === 204) {
    return undefined as TResponse;
  }

  const data = await parseJsonSafely<TResponse>(response);
  return data as TResponse;
}
