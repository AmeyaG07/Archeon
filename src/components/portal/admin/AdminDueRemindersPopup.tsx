"use client";

import React, { useEffect, useState, useCallback } from "react";
import {
  BellRing,
  Check,
  CheckCircle2,
  Clock3,
  Copy,
  ExternalLink,
  MessageSquare,
  X,
} from "lucide-react";
import { apiFetch } from "@/lib/api";
import { useAuth } from "@/providers/AuthProvider";

interface DueClientReminder {
  clientId: string;
  clientName: string;
  phone: string;
  billCount: number;
  totalOutstanding: number;
  daysPending?: number;
  whatsappMessage: string;
  whatsappLink: string;
}

const SNOOZE_KEY = "archeon_due_reminders_snoozed";

export function AdminDueRemindersPopup() {
  const { isAuthenticated, isLoading: authLoading, user } = useAuth();
  const [open, setOpen] = useState(false);
  const [intervalDays, setIntervalDays] = useState(3);
  const [dueBillCount, setDueBillCount] = useState(0);
  const [clients, setClients] = useState<DueClientReminder[]>([]);
  const [copiedIdx, setCopiedIdx] = useState<number | null>(null);
  const [markingSent, setMarkingSent] = useState(false);

  const checkDueReminders = useCallback(async () => {
    try {
      if (sessionStorage.getItem(SNOOZE_KEY) === "true") return;
    } catch {
      // Ignore storage errors
    }

    try {
      const res = await apiFetch("/api/billing/reminders/due-3day");
      if (!res.ok) return;
      const data = await res.json();
      const list = Array.isArray(data?.dispatches) ? data.dispatches : [];
      if (list.length > 0) {
        setIntervalDays(Number(data?.reminderIntervalDays || 3));
        setDueBillCount(Number(data?.dueBillCount || list.length));
        setClients(list);
        setOpen(true);
      }
    } catch {
      // Silent: never disrupt admin navigation if reminder check fails
    }
  }, []);

  useEffect(() => {
    if (authLoading || !isAuthenticated || !user) return;
    const role = (user.role || "").toUpperCase();
    if (!role.includes("ADMIN") && !role.includes("FINANCE")) return;
    checkDueReminders();
  }, [authLoading, isAuthenticated, user, checkDueReminders]);

  const handleSnooze = () => {
    try {
      sessionStorage.setItem(SNOOZE_KEY, "true");
    } catch {
      // Ignore storage errors
    }
    setOpen(false);
  };

  const handleMarkAllReminded = async () => {
    setMarkingSent(true);
    try {
      const res = await apiFetch("/api/billing/reminders/run-3day", {
        method: "POST",
      });
      if (res.ok) {
        setOpen(false);
      }
    } finally {
      setMarkingSent(false);
    }
  };

  const handleCopy = async (text: string, idx: number) => {
    try {
      await navigator.clipboard.writeText(text);
      setCopiedIdx(idx);
      setTimeout(() => setCopiedIdx(null), 2000);
    } catch {
      // Ignore clipboard errors
    }
  };

  if (!open || clients.length === 0) return null;

  return (
    <div
      data-lenis-prevent="true"
      role="dialog"
      aria-modal="true"
      aria-labelledby="due-reminders-popup-title"
      className="fixed inset-0 z-[70] flex items-center justify-center bg-black/60 p-4 backdrop-blur-xs"
    >
      <div
        data-lenis-prevent="true"
        className="relative w-full max-w-2xl max-h-[88vh] overflow-y-auto overscroll-contain border border-[#D8D6D0] bg-[#FCFBF8] p-6 sm:p-8 shadow-2xl rounded-sm"
      >
        {/* Header */}
        <div className="flex items-start justify-between gap-4 border-b border-[#E8E6E0] pb-4">
          <div className="flex items-start gap-3">
            <span className="flex h-10 w-10 shrink-0 items-center justify-center rounded-full border border-[#D97724]/40 bg-[#FEF3C7] text-[#B45309]">
              <BellRing size={18} />
            </span>
            <div>
              <p className="font-mono text-[9.5px] uppercase tracking-[0.2em] text-[#B45309] font-semibold">
                {intervalDays}-Day Payment Follow-Up Alert
              </p>
              <h2
                id="due-reminders-popup-title"
                className="mt-1 font-serif text-xl sm:text-2xl text-[#171717]"
              >
                Unpaid Bills Pending {intervalDays}+ Days
              </h2>
              <p className="mt-1 text-xs text-[#66625B]">
                {dueBillCount} unpaid bill(s) across {clients.length} client(s) have not been settled. Send ready-formatted WhatsApp reminders below.
              </p>
            </div>
          </div>

          <button
            type="button"
            onClick={handleSnooze}
            aria-label="Close reminder alert"
            className="p-2 text-[#77736C] hover:bg-[#F2F0EB] hover:text-[#171717] transition-colors rounded-sm"
          >
            <X size={18} />
          </button>
        </div>

        {/* Client Reminder Cards */}
        <div className="mt-5 space-y-3 max-h-[46vh] overflow-y-auto pr-1">
          {clients.map((client, idx) => (
            <div
              key={client.clientId || idx}
              className="border border-[#D8D6D0] bg-white p-4 rounded-sm space-y-2.5"
            >
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <div className="flex items-center gap-2">
                    <p className="font-medium text-sm text-[#171717]">
                      {client.clientName}
                    </p>
                    {typeof client.daysPending === "number" && (
                      <span className="inline-flex items-center gap-1 rounded bg-[#FEF3C7] px-2 py-0.5 font-mono text-[9.5px] font-semibold text-[#B45309]">
                        <Clock3 size={10} />
                        {client.daysPending}d pending
                      </span>
                    )}
                  </div>
                  <p className="mt-0.5 font-mono text-[10.5px] text-[#77736C]">
                    {client.phone} · ₹{Number(client.totalOutstanding || 0).toLocaleString("en-IN")} ({client.billCount} unpaid bill{client.billCount === 1 ? "" : "s"})
                  </p>
                </div>

                <div className="flex items-center gap-2">
                  <button
                    type="button"
                    onClick={() => handleCopy(client.whatsappMessage, idx)}
                    className="inline-flex items-center gap-1 rounded border border-[#D8D6D0] bg-[#FAF9F6] px-2.5 py-1.5 font-mono text-[10.5px] text-[#55514A] hover:text-[#171717] transition-colors cursor-pointer"
                  >
                    {copiedIdx === idx ? (
                      <Check size={12} className="text-[#128C7E]" />
                    ) : (
                      <Copy size={12} />
                    )}
                    {copiedIdx === idx ? "Copied" : "Copy"}
                  </button>

                  <a
                    href={client.whatsappLink}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="inline-flex items-center gap-1.5 rounded bg-[#25D366] px-3 py-1.5 font-mono text-[10.5px] font-medium text-white hover:bg-[#128C7E] transition-colors"
                  >
                    <MessageSquare size={12} />
                    Send on WhatsApp
                    <ExternalLink size={11} />
                  </a>
                </div>
              </div>

              <pre className="whitespace-pre-wrap rounded border border-[#E0EFE6] bg-[#F7FCF9] p-2.5 font-sans text-[11px] leading-relaxed text-[#55514A]">
                {client.whatsappMessage}
              </pre>
            </div>
          ))}
        </div>

        {/* Footer Actions */}
        <div className="mt-6 flex flex-col-reverse sm:flex-row items-center justify-between gap-3 border-t border-[#E8E6E0] pt-4">
          <button
            type="button"
            onClick={handleSnooze}
            disabled={markingSent}
            className="w-full sm:w-auto px-4 py-2.5 border border-[#D8D6D0] bg-white font-mono text-[10.5px] uppercase tracking-wider text-[#55514A] hover:bg-[#F2F0EB] rounded-sm transition-colors cursor-pointer"
          >
            Remind Me Later
          </button>

          <button
            type="button"
            onClick={handleMarkAllReminded}
            disabled={markingSent}
            className="w-full sm:w-auto inline-flex items-center justify-center gap-2 bg-[#171717] hover:bg-[#128C7E] px-5 py-2.5 font-mono text-[10.5px] uppercase tracking-wider text-white rounded-sm transition-colors disabled:opacity-50 cursor-pointer"
          >
            <CheckCircle2 size={14} />
            {markingSent
              ? "Updating..."
              : `Mark Reminded (Reset ${intervalDays}-Day Timer)`}
          </button>
        </div>
      </div>
    </div>
  );
}
