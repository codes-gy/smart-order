"use client";

import { useQuery } from "@tanstack/react-query";
import { authApi } from "@/api/authApi";
import { useAuthStore } from "@/stores/authStore";

/** 로그인한 회원의 사용 가능 쿠폰 목록(GET /members/coupons). 로그인 전에는 부르지 않는다 */
export function useCoupons() {
  const isAuthenticated = useAuthStore((state) => state.isAuthenticated);
  return useQuery({
    queryKey: ["auth", "coupons"],
    queryFn: () => authApi.coupons(),
    enabled: isAuthenticated,
  });
}

/** 고른 쿠폰의 할인액. 쿠폰을 고르지 않았거나 목록에 없으면 0 (최종 금액은 서버가 다시 계산한다) */
export function useCouponDiscount(couponId: string | null): number {
  const couponsQuery = useCoupons();
  if (!couponId) return 0;
  return couponsQuery.data?.find((coupon) => coupon.id === couponId)?.discountAmount ?? 0;
}
