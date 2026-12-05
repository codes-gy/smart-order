import { apiRequest } from "@/api/apiClient";
import type { BackendCategory, BackendMenu } from "@/api/backendTypes";
import { toStoreMenu } from "@/api/mappers";
import type { StoreMenuResponse } from "@/types/menu.types";

/**
 * 메뉴 도메인 API 파사드 (PRD 6.B).
 * 백엔드는 매장 → 카테고리(GET /stores/{id}/categories), 카테고리 → 메뉴(GET /menus?categoryId=)로 나눠 주므로
 * 카테고리별 메뉴를 병렬로 받아 화면용 매장 단위 메뉴로 합친다(mappers.toStoreMenu).
 */
export const menuApi = {
  getStoreMenu: async (storeId: string): Promise<StoreMenuResponse> => {
    const categories = await apiRequest<BackendCategory[]>(`/stores/${storeId}/categories`, { skipAuth: true });
    const menusByCategory = await Promise.all(
      categories.map((category) =>
        apiRequest<BackendMenu[]>(`/menus?categoryId=${category.id}`, { skipAuth: true }),
      ),
    );
    return toStoreMenu(categories, menusByCategory);
  },

  /** 매장 관리자 전용(STORE_ADMIN 토큰). 품절 해제는 판매중(ON_SALE)으로 돌린다 */
  setSoldOut: async (_storeId: string, menuId: string, isSoldOut: boolean): Promise<void> => {
    await apiRequest<unknown, { status: string }>(`/menus/${menuId}/status`, {
      method: "PATCH",
      body: { status: isSoldOut ? "SOLD_OUT" : "ON_SALE" },
      scope: "store",
    });
  },
};
