"use client";

import React, { useEffect } from "react";
import { useRouter } from "next/navigation";
import { useAuth } from "@/providers/AuthProvider";

interface PortalAuthGuardProps {
  /** Normalized role names (without ROLE_ prefix), e.g. ["ADMIN", "STAFF"] */
  allowedRoles: string[];
  children: React.ReactNode;
}

function normalizeRole(role?: string | null): string {
  return (role || "").replace(/^ROLE_/, "").toUpperCase();
}

function getDefaultPortalForRole(role: string): string {
  if (role === "CLIENT") return "/client";
  if (role === "VENDOR") return "/vendor";
  if (
    role === "ADMIN" ||
    role === "STAFF" ||
    role === "ARCHITECT" ||
    role === "FINANCE_MANAGER" ||
    role === "PROJECT_MANAGER"
  ) {
    return "/admin";
  }
  return "/login";
}

/**
 * Blocks unauthenticated or wrong-role access to any portal shell before
 * rendering portal layout or child pages.
 */
export function PortalAuthGuard({ allowedRoles, children }: PortalAuthGuardProps) {
  const router = useRouter();
  const { isAuthenticated, isLoading, user } = useAuth();

  const normalizedRole = normalizeRole(user?.role);
  const isAuthorized =
    !isLoading &&
    isAuthenticated &&
    Boolean(user) &&
    allowedRoles.includes(normalizedRole);

  useEffect(() => {
    if (isLoading) return;
    if (!isAuthenticated || !user) {
      router.replace("/login");
      return;
    }
    if (!allowedRoles.includes(normalizedRole)) {
      router.replace(getDefaultPortalForRole(normalizedRole));
    }
  }, [isLoading, isAuthenticated, user, normalizedRole, allowedRoles, router]);

  if (isLoading || !isAuthorized) {
    return (
      <div className="min-h-screen flex items-center justify-center bg-[#F2F0EB] text-[#171717]">
        <div className="flex flex-col items-center gap-3 text-center px-6">
          <div className="h-6 w-6 animate-spin rounded-full border-2 border-[#D8D6D0] border-t-[#A58A64]" />
          <p className="font-mono text-[10px] uppercase tracking-[0.22em] text-[#77736C]">
            {isLoading ? "Verifying workspace session..." : "Redirecting to sign in..."}
          </p>
        </div>
      </div>
    );
  }

  return <>{children}</>;
}
