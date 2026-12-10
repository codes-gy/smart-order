import { apiRequest } from "@/api/apiClient";
import { useAuthStore } from "@/stores/authStore";
import type {
  AuthTokens,
  AuthUser,
  Coupon,
  FavoriteStore,
  MeResponse,
  RewardsSummary,
  SmsSendRequest,
  SmsVerifyRequest,
  SocialLoginRequest,
  StoreLoginRequest,
  StoreSession,
} from "@/types/auth.types";

type LoginResult = { user: AuthUser; tokens: AuthTokens };

/** 인증·회원 도메인 API 파사드. 백엔드 AuthController(/auth/**), MemberController(/members/**)를 호출한다. */
export const authApi = {
  socialLogin: (request: SocialLoginRequest): Promise<LoginResult> =>
    apiRequest<LoginResult, SocialLoginRequest>("/auth/social-login", { method: "POST", body: request, skipAuth: true }),

  sendSms: (request: SmsSendRequest): Promise<{ success: true }> =>
    apiRequest<{ success: true }, SmsSendRequest>("/auth/sms/send", { method: "POST", body: request, skipAuth: true }),

  verifySms: (request: SmsVerifyRequest): Promise<LoginResult> =>
    apiRequest<LoginResult, SmsVerifyRequest>("/auth/sms/verify", { method: "POST", body: request, skipAuth: true }),

  /** 보통은 apiClient가 401에서 자동으로 부른다. 리프레시 토큰은 body로 보낸다(백엔드 RefreshTokenRequest). */
  refresh: (refreshToken: string): Promise<{ accessToken: string }> =>
    apiRequest<{ accessToken: string }, { refreshToken: string }>("/auth/refresh", {
      method: "POST",
      body: { refreshToken },
      skipAuth: true,
    }),

  /**
   * 이 기기만 로그아웃한다. 리프레시 토큰을 body로 보내면 백엔드가 그 기기 세션(jti)만 끊는다(docs/adr/0010).
   * 리프레시 토큰이 없으면 body 없이 보내고, 백엔드는 예전처럼 액세스 토큰의 회원 전체를 로그아웃한다.
   */
  logout: (): Promise<void> => {
    const refreshToken = useAuthStore.getState().tokens?.refreshToken;
    return refreshToken
      ? apiRequest<void, { refreshToken: string }>("/auth/logout", { method: "POST", body: { refreshToken } })
      : apiRequest<void>("/auth/logout", { method: "POST" });
  },

  /** 모든 기기에서 로그아웃(이 회원의 지금까지 발급된 토큰 전부). */
  logoutAll: (): Promise<void> => apiRequest<void>("/auth/logout-all", { method: "POST" }),

  /** 매장 관리자 로그아웃. 그 매장의 기존 매장 토큰을 모두 끊는다(docs/adr/0011). */
  storeLogout: (): Promise<void> => apiRequest<void>("/auth/store-logout", { method: "POST", scope: "store" }),

  /** 매장 비밀번호 변경. 성공하면 기존 매장 토큰이 끊겨 다시 로그인해야 한다. */
  changeStorePassword: (request: { currentPassword: string; newPassword: string }): Promise<void> =>
    apiRequest<void, { currentPassword: string; newPassword: string }>("/auth/store-password", {
      method: "PATCH",
      body: request,
      scope: "store",
    }),

  storeLogin: (request: StoreLoginRequest): Promise<StoreSession> =>
    apiRequest<StoreSession, StoreLoginRequest>("/auth/store-login", { method: "POST", body: request, skipAuth: true }),

  me: (): Promise<MeResponse> => apiRequest<MeResponse>("/members/me"),

  rewards: (): Promise<RewardsSummary> => apiRequest<RewardsSummary>("/members/rewards"),

  favorites: (): Promise<FavoriteStore[]> => apiRequest<FavoriteStore[]>("/members/favorites"),

  deleteAccount: (): Promise<void> => apiRequest<void>("/members/me", { method: "DELETE" }),

  coupons: (): Promise<Coupon[]> => apiRequest<Coupon[]>("/members/coupons"),
};
