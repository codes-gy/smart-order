import { apiRequest } from "@/api/apiClient";
import { toQuickReorders } from "@/api/mappers";
import { orderApi } from "@/api/orderApi";
import { useAuthStore } from "@/stores/authStore";
import type { CursorResponse } from "@/types/common.types";
import type { QuickReorderItem, StoreDetail, StoreListParams, StoreSummary } from "@/types/store.types";

/** 매장 도메인 API 파사드 (PRD 6.B). 목록·상세는 로그인 없이 볼 수 있다 */
export const storeApi = {
  list: (params: StoreListParams): Promise<CursorResponse<StoreSummary>> => {
    const query = new URLSearchParams({ lat: String(params.lat), lng: String(params.lng) });
    if (params.cursor) query.set("cursor", params.cursor);
    if (params.limit) query.set("limit", String(params.limit));
    return apiRequest<CursorResponse<StoreSummary>>(`/stores?${query.toString()}`, { skipAuth: true });
  },

  detail: (storeId: string): Promise<StoreDetail> =>
    apiRequest<StoreDetail>(`/stores/${storeId}`, { skipAuth: true }),

  /** 별도 API 없이 내 최근 주문 50건(GET /orders/me)에서 매장별 최근 주문을 뽑는다. 로그인 전이면 빈 목록 */
  quickReorders: async (): Promise<QuickReorderItem[]> => {
    if (!useAuthStore.getState().isAuthenticated) return [];
    return toQuickReorders((await orderApi.history({ limit: 50 })).result);
  },

  /** 매장 관리자 "주문 받기/일시정지" 스위치 — STORE_ADMIN 토큰 */
  setOpen: async (storeId: string, isOpen: boolean): Promise<void> => {
    await apiRequest<unknown, { status: string }>(`/stores/${storeId}/status`, {
      method: "PATCH",
      body: { status: isOpen ? "OPEN" : "PAUSED" },
      scope: "store",
    });
  },
};
