"use client";

import React, { Suspense, useEffect, useState } from "react";
import { useRouter, useSearchParams } from "next/navigation";
import { ArrowLeft, ArrowRight, CheckCircle2, Eye, EyeOff, KeyRound, Loader2, ShieldAlert } from "lucide-react";
import { resetPasswordApi, validateResetTokenApi } from "@/lib/api";

function ResetPasswordContent() {
  const router = useRouter();
  const searchParams = useSearchParams();

  const [token, setToken] = useState<string | null>(null);
  const [validating, setValidating] = useState(true);
  const [tokenValid, setTokenValid] = useState(false);
  const [username, setUsername] = useState<string | null>(null);

  const [newPassword, setNewPassword] = useState("");
  const [confirmPassword, setConfirmPassword] = useState("");
  const [showPassword, setShowPassword] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [resetDone, setResetDone] = useState(false);

  useEffect(() => {
    let capturedToken = searchParams?.get("token");
    if (!capturedToken && typeof window !== "undefined") {
      const urlParams = new URLSearchParams(window.location.search);
      capturedToken = urlParams.get("token");
    }

    if (!capturedToken) {
      setValidating(false);
      setTokenValid(false);
      setError("Password reset token is missing. Please request a new reset link from the login page.");
      return;
    }

    setToken(capturedToken);

    // Scrub raw token from browser history bar immediately
    if (typeof window !== "undefined") {
      try {
        const currentUrl = new URL(window.location.href);
        if (currentUrl.searchParams.has("token")) {
          currentUrl.searchParams.delete("token");
          const cleanSearch = currentUrl.searchParams.toString();
          const cleanUrl = currentUrl.pathname + (cleanSearch ? `?${cleanSearch}` : "") + currentUrl.hash;
          window.history.replaceState({}, document.title, cleanUrl);
        }
      } catch {
        // Ignore History API restrictions
      }
    }

    validateResetTokenApi(capturedToken)
      .then((res) => {
        if (res.valid) {
          setTokenValid(true);
          setUsername(res.username || null);
        } else {
          setTokenValid(false);
          setError(res.message || "This password reset link is invalid, expired, or has already been used.");
        }
      })
      .catch(() => {
        setTokenValid(false);
        setError("Unable to verify reset link with the studio server. Please try again.");
      })
      .finally(() => {
        setValidating(false);
      });
  }, [searchParams]);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!token) return;

    if (newPassword.length < 8) {
      setError("New password must be at least 8 characters long.");
      return;
    }
    if (newPassword !== confirmPassword) {
      setError("Passwords do not match.");
      return;
    }

    setSubmitting(true);
    setError(null);

    try {
      await resetPasswordApi(token, newPassword);
      setResetDone(true);
      setTimeout(() => {
        router.push("/login");
      }, 2200);
    } catch (err: unknown) {
      setError(err instanceof Error ? err.message : "Failed to reset password. Please request a new link.");
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="min-h-screen bg-[#F2F0EB] text-[#111111] flex flex-col justify-between p-4 sm:px-8 sm:py-5 font-sans selection:bg-[#A58A64] selection:text-white">
      <header className="flex items-center justify-start max-w-6xl w-full mx-auto">
        <button
          type="button"
          onClick={() => router.push("/login")}
          className="inline-flex items-center gap-2 rounded-lg border border-[#E5DEC9]/80 bg-white px-4 py-2 text-xs font-medium text-[#111111] shadow-[0_4px_14px_rgba(0,0,0,0.08)] hover:bg-[#FAF8F5] transition-all cursor-pointer"
        >
          <ArrowLeft className="w-3.5 h-3.5" /> Back to Sign In
        </button>
      </header>

      <div className="max-w-[410px] w-full mx-auto my-3 rounded-2xl p-[1.5px] bg-gradient-to-br from-[#F59E0B] via-[#06B6D4] to-[#8B5CF6] shadow-[0_25px_55px_-10px_rgba(17,17,17,0.32),0_10px_28px_-5px_rgba(182,138,74,0.25)]">
        <main className="rounded-[14.5px] bg-gradient-to-br from-[#FFFFFF] via-[#FBF6EC] to-[#F4EBD9] p-5 sm:p-7">
          <div className="mb-4 flex justify-center">
            <img
              src="/brand-assets/logo-light.png"
              alt="ArcheOn Design Studio"
              className="w-44 sm:w-48 h-auto object-contain"
            />
          </div>

          <div className="mb-4">
            <h1 className="text-xl font-semibold text-[#111111]">Set New Password</h1>
            <p className="text-xs text-[#4A4843] mt-1 leading-relaxed">
              {username
                ? `Establish a new password for account @${username}. All active sessions will be signed out.`
                : "Establish a new password for your ArcheOn Design Studio workspace."}
            </p>
          </div>

          {validating ? (
            <div className="py-10 flex flex-col items-center justify-center gap-3 text-xs font-mono uppercase tracking-wider text-[#52504B]">
              <Loader2 className="w-5 h-5 animate-spin text-[#B68A4A]" />
              <span>Verifying Reset Link...</span>
            </div>
          ) : resetDone ? (
            <div className="space-y-4">
              <div className="p-4 rounded-xl bg-emerald-50/95 border border-emerald-200 text-emerald-800 text-xs flex items-start gap-2.5">
                <CheckCircle2 className="w-4 h-4 shrink-0 mt-0.5 text-emerald-600" />
                <div className="leading-relaxed">
                  Your password has been updated and previous sessions were revoked. Redirecting you to Sign In...
                </div>
              </div>
              <button
                type="button"
                onClick={() => router.push("/login")}
                className="w-full rounded-xl inline-flex items-center justify-center gap-2 px-5 py-3 bg-[#111111] hover:bg-[#25221D] text-white text-xs font-mono uppercase tracking-widest transition-all shadow-md cursor-pointer"
              >
                Continue to Sign In <ArrowRight className="w-3.5 h-3.5" />
              </button>
            </div>
          ) : !tokenValid ? (
            <div className="space-y-4">
              {error && (
                <div className="p-3 rounded-xl bg-red-50/90 border border-red-200 text-red-700 text-xs flex items-start gap-2.5">
                  <ShieldAlert className="w-4 h-4 shrink-0 mt-0.5" />
                  <div className="leading-relaxed">{error}</div>
                </div>
              )}
              <button
                type="button"
                onClick={() => router.push("/login")}
                className="w-full rounded-xl inline-flex items-center justify-center gap-2 px-5 py-3 bg-[#111111] hover:bg-[#25221D] text-white text-xs font-mono uppercase tracking-widest transition-all shadow-md cursor-pointer"
              >
                Request a New Link <ArrowRight className="w-3.5 h-3.5" />
              </button>
            </div>
          ) : (
            <>
              {error && (
                <div className="mb-4 p-3 rounded-xl bg-red-50/90 border border-red-200 text-red-700 text-xs flex items-start gap-2.5">
                  <ShieldAlert className="w-4 h-4 shrink-0 mt-0.5" />
                  <div className="leading-relaxed">{error}</div>
                </div>
              )}

              <form onSubmit={handleSubmit} className="space-y-3.5">
                <div>
                  <label className="block text-[10px] font-mono font-medium uppercase tracking-widest text-[#111111] mb-2">
                    New Password (min 8 chars)
                  </label>
                  <div className="relative">
                    <input
                      type={showPassword ? "text" : "password"}
                      required
                      minLength={8}
                      autoComplete="new-password"
                      value={newPassword}
                      onChange={(e) => setNewPassword(e.target.value)}
                      placeholder="Enter new password"
                      className="w-full px-3.5 py-2.5 rounded-xl border border-[#D8D6D0]/90 bg-white/80 backdrop-blur-md text-sm text-[#111111] placeholder:text-[#52504B] focus:outline-none focus:border-[#B68A4A] pr-10 transition-colors"
                    />
                    <button
                      type="button"
                      onClick={() => setShowPassword(!showPassword)}
                      className="absolute right-3 top-1/2 -translate-y-1/2 text-[#4A4843] hover:text-[#111111]"
                    >
                      {showPassword ? <EyeOff className="w-4 h-4" /> : <Eye className="w-4 h-4" />}
                    </button>
                  </div>
                </div>

                <div>
                  <label className="block text-[10px] font-mono font-medium uppercase tracking-widest text-[#111111] mb-2">
                    Confirm New Password
                  </label>
                  <input
                    type={showPassword ? "text" : "password"}
                    required
                    minLength={8}
                    autoComplete="new-password"
                    value={confirmPassword}
                    onChange={(e) => setConfirmPassword(e.target.value)}
                    placeholder="Re-enter new password"
                    className="w-full px-3.5 py-2.5 rounded-xl border border-[#D8D6D0]/90 bg-white/80 backdrop-blur-md text-sm text-[#111111] placeholder:text-[#52504B] focus:outline-none focus:border-[#B68A4A] transition-colors"
                  />
                </div>

                <button
                  type="submit"
                  disabled={submitting}
                  className="w-full mt-2 rounded-xl inline-flex items-center justify-center gap-2 px-5 py-3 bg-[#111111] hover:bg-[#25221D] text-white text-xs font-mono uppercase tracking-widest transition-all disabled:opacity-50 disabled:cursor-not-allowed shadow-md cursor-pointer"
                >
                  {submitting ? (
                    <span>Updating Password...</span>
                  ) : (
                    <>
                      <KeyRound className="w-3.5 h-3.5" /> Update Password <ArrowRight className="w-3.5 h-3.5" />
                    </>
                  )}
                </button>
              </form>
            </>
          )}
        </main>
      </div>

      <footer className="text-center text-[11px] text-[#4A4843] font-mono uppercase tracking-wider">
        © 2026 ArcheOn Design Studio · Ar. Mandar Bhalekar
      </footer>
    </div>
  );
}

export default function ResetPasswordPage() {
  return (
    <Suspense
      fallback={
        <div className="min-h-screen bg-[#F2F0EB] flex items-center justify-center font-mono text-xs uppercase tracking-widest text-[#52504B]">
          Loading Recovery Portal...
        </div>
      }
    >
      <ResetPasswordContent />
    </Suspense>
  );
}
