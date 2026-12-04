import { apiRequest } from "@/api/apiClient";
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

  logout: (): Promise<void> => apiRequest<void>("/auth/logout", { method: "POST" }),

  storeLogin: (request: StoreLoginRequest): Promise<StoreSession> =>
    apiRequest<StoreSession, StoreLoginRequest>("/auth/store-login", { method: "POST", body: request, skipAuth: true }),

  me: (): Promise<MeResponse> => apiRequest<MeResponse>("/members/me"),

  rewards: (): Promise<RewardsSummary> => apiRequest<RewardsSummary>("/members/rewards"),

  favorites: (): Promise<FavoriteStore[]> => apiRequest<FavoriteStore[]>("/members/favorites"),

  deleteAccount: (): Promise<void> => apiRequest<void>("/members/me", { method: "DELETE" }),

  coupons: (): Promise<Coupon[]> => apiRequest<Coupon[]>("/members/coupons"),
};
