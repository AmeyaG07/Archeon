"use client";

import { usePathname, useRouter } from "next/navigation";
import {
  AdminPortalLayout,
  type AdminPortalSection,
} from "@/components/portal/admin/AdminPortalLayout";
import { AdminDueRemindersPopup } from "@/components/portal/admin/AdminDueRemindersPopup";
import { PortalAuthGuard } from "@/components/portal/shared/PortalAuthGuard";
import { useAuth } from "@/providers/AuthProvider";

const ADMIN_PORTAL_ROLES = [
  "ADMIN",
  "STAFF",
  "ARCHITECT",
  "FINANCE_MANAGER",
  "PROJECT_MANAGER",
];

const routes: Record<AdminPortalSection, string> = {
  dashboard: "/admin",
  projects: "/admin/projects",
  "website-projects": "/admin/website-projects",
  leads: "/admin/leads",
  clients: "/admin/clients",
  vendors: "/admin/vendors",
  team: "/admin/team",
  invoices: "/admin/invoices",
  notifications: "/admin/notifications",
  "cash-settlements": "/admin/cash-settlements",
  "finance-reports": "/admin/finance-reports",
  settings: "/admin/settings",
};

function getActiveSection(pathname: string): AdminPortalSection {
  if (pathname.includes("/website-projects")) return "website-projects";
  if (pathname.includes("/projects")) return "projects";
  if (pathname.includes("/leads")) return "leads";
  if (pathname.includes("/clients")) return "clients";
  if (pathname.includes("/vendors")) return "vendors";
  if (pathname.includes("/team")) return "team";
  if (pathname.includes("/notifications")) return "notifications";
  if (pathname.includes("/invoices")) return "invoices";
  if (pathname.includes("/approvals")) return "invoices";
  if (pathname.includes("/cash")) return "cash-settlements";
  if (pathname.includes("/finance")) return "finance-reports";
  if (pathname.includes("/settings")) return "settings";
  return "dashboard";
}

export function AdminPortalShell({ children }: { children: React.ReactNode }) {
  const pathname = usePathname();
  const router = useRouter();
  const { user, logout } = useAuth();

  return (
    <PortalAuthGuard allowedRoles={ADMIN_PORTAL_ROLES}>
      <AdminPortalLayout
        activeSection={getActiveSection(pathname)}
        adminName={user?.username || "Studio Principal"}
        adminRole={user?.role ? user.role.replace("ROLE_", "") : "Administration"}
        adminReference="ARCHEON-STUDIO"
        onNavigate={(section) => router.push(routes[section])}
        onLogout={async () => {
          await logout();
          router.push("/login");
        }}
      >
        <AdminDueRemindersPopup />
        {children}
      </AdminPortalLayout>
    </PortalAuthGuard>
  );
}
