"use client";

import { useMutation } from "@tanstack/react-query";
import { useRouter } from "next/navigation";
import { authApi } from "@/api/authApi";
import { useAuthStore } from "@/stores/authStore";
import { ApiError } from "@/types/common.types";
import type { SocialProvider } from "@/types/auth.types";

/**
 * Kakao/Apple 소셜 로그인 버튼용 훅. 백엔드(/auth/social-login)는 토큰을 카카오·애플 서버에 검증하므로,
 * SDK 연동 전인 지금은 자리표시 토큰이라 401로 실패한다(README 알려진 한계). 로그인은 SMS 인증을 쓴다.
 */
export function useSocialLogin() {
  const router = useRouter();
  const setSession = useAuthStore((state) => state.setSession);

  const mutation = useMutation({
    mutationFn: (provider: SocialProvider) =>
      authApi.socialLogin({ provider, accessToken: `sdk-not-integrated-${provider}` }),
    onSuccess: ({ user, tokens }) => {
      setSession(user, tokens);
      router.push("/");
    },
  });

  const errorMessage =
    mutation.error instanceof ApiError ? mutation.error.message : mutation.error ? "로그인에 실패했습니다." : null;

  return {
    loginWith: mutation.mutate,
    isLoading: mutation.isPending,
    pendingProvider: mutation.variables,
    errorMessage,
  };
}
