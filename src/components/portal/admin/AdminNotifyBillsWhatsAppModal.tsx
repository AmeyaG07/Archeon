"use client";

import React, { useState, useEffect, useRef } from "react";
import { X, MessageSquare, Send, ExternalLink, CheckCircle2, AlertCircle, Receipt, Clock3, Copy, Check, Save, RotateCcw, Eye } from "lucide-react";
import { apiFetch } from "@/lib/api";

interface ClientOption {
  id: string;
  fullName: string;
  phone?: string;
  reference?: string;
}

interface AdminNotifyBillsWhatsAppModalProps {
  isOpen: boolean;
  onClose: () => void;
  clientsList: ClientOption[];
  selectedClientId?: string;
  selectedBillId?: string;
  selectedBillLabel?: string;
}

const DEFAULT_WHATSAPP_BILL_TEMPLATE = `Studio ArcheOn · Billing Update for {{organization}}

Dear {{name}},
Your project account has {{billCount}} pending bill(s) on record with a total outstanding balance of {{amount}}.

Bills: {{bills}}

Review and approve vouchers in your portal:
{{link}}

— MB's ArcheOn Design Studio (Ar. Mandar Bhalekar)`;

const TEMPLATE_VARIABLES = [
  { token: "{{name}}", label: "Client Name" },
  { token: "{{organization}}", label: "Organization" },
  { token: "{{billCount}}", label: "Bill Count" },
  { token: "{{amount}}", label: "Outstanding Amount" },
  { token: "{{bills}}", label: "Bills List" },
  { token: "{{link}}", label: "Portal Link" },
];

export function AdminNotifyBillsWhatsAppModal({
  isOpen,
  onClose,
  clientsList,
  selectedClientId,
  selectedBillId,
  selectedBillLabel,
}: AdminNotifyBillsWhatsAppModalProps) {
  const [clientId, setClientId] = useState<string>(selectedClientId || "all");
  const [submitting, setSubmitting] = useState(false);
  const [savingTemplate, setSavingTemplate] = useState(false);
  const [showLivePreview, setShowLivePreview] = useState(false);
  const [templateText, setTemplateText] = useState<string>(DEFAULT_WHATSAPP_BILL_TEMPLATE);
  const [error, setError] = useState<string | null>(null);
  const [successMessage, setSuccessMessage] = useState<string | null>(null);
  const [dispatchedItems, setDispatchedItems] = useState<any[]>([]);
  const [copiedIdx, setCopiedIdx] = useState<number | null>(null);
  const textareaRef = useRef<HTMLTextAreaElement | null>(null);

  useEffect(() => {
    if (!isOpen) return;

    let cancelled = false;
    setError(null);
    setSuccessMessage(null);
    setDispatchedItems([]);
    setClientId(selectedClientId || "all");

    const prepareClientPendingLinks = async (activeTemplate: string) => {
      if (!selectedClientId) return;
      setSubmitting(true);
      try {
        const payload: Record<string, string> = {
          clientId: selectedClientId,
          customTemplate: activeTemplate,
        };
        if (selectedBillId) {
          payload.billId = selectedBillId;
        }
        const res = await apiFetch("/api/billing/notify-whatsapp", {
          method: "POST",
          body: payload,
        });
        const data = await res.json();
        if (cancelled) return;
        if (Array.isArray(data)) {
          setDispatchedItems(data);
          if (data.length > 0) {
            setSuccessMessage(
              selectedBillLabel
                ? `Ready WhatsApp reminder link prepared for pending bill ${selectedBillLabel}.`
                : `Ready WhatsApp pending bill reminder prepared for ${data[0].clientName || "client"}.`
            );
          } else {
            setSuccessMessage("No pending bills found requiring client notification.");
          }
        }
      } catch (err) {
        if (!cancelled) {
          setError(err instanceof Error ? err.message : "Failed to prepare WhatsApp bill notification.");
        }
      } finally {
        if (!cancelled) setSubmitting(false);
      }
    };

    // Load saved custom bill template from backend automation settings if customized,
    // then immediately prepare the ready WhatsApp link when opened for a specific client/bill.
    apiFetch("/api/settings/automation")
      .then((res) => res.json())
      .then((data) => {
        const saved = typeof data?.newBillTemplate === "string" ? data.newBillTemplate.trim() : "";
        const legacyDefaultPrefix = "Hello {{name}}, A new contractor bill";
        const resolvedTemplate =
          saved && !saved.startsWith(legacyDefaultPrefix) ? saved : DEFAULT_WHATSAPP_BILL_TEMPLATE;
        if (!cancelled) {
          setTemplateText(resolvedTemplate);
          void prepareClientPendingLinks(resolvedTemplate);
        }
      })
      .catch(() => {
        if (!cancelled) {
          void prepareClientPendingLinks(DEFAULT_WHATSAPP_BILL_TEMPLATE);
        }
      });

    return () => {
      cancelled = true;
    };
  }, [isOpen, selectedClientId, selectedBillId, selectedBillLabel]);

  if (!isOpen) return null;

  const activeClient = clientsList.find((c) => c.id === clientId);
  const portalUrl =
    typeof window !== "undefined" ? `${window.location.origin}/client/invoices` : "http://localhost:3000/client/invoices";

  const renderedPreviewText = templateText
    .replaceAll("{{name}}", activeClient ? activeClient.fullName : "Client")
    .replaceAll("{{clientName}}", activeClient ? activeClient.fullName : "Client")
    .replaceAll("{{organization}}", activeClient ? activeClient.fullName : "Client Organization")
    .replaceAll("{{billCount}}", "1")
    .replaceAll("{{amount}}", "₹1,20,000.00")
    .replaceAll("{{bills}}", "VND-INV-102 (₹1,20,000)")
    .replaceAll("{{link}}", portalUrl)
    .replaceAll("{{days}}", "3");

  const handleInsertVariable = (token: string) => {
    const el = textareaRef.current;
    if (!el) {
      setTemplateText((prev) => `${prev}${prev.endsWith(" ") || prev.endsWith("\n") ? "" : " "}${token}`);
      return;
    }
    const start = el.selectionStart ?? templateText.length;
    const end = el.selectionEnd ?? templateText.length;
    const updated = templateText.slice(0, start) + token + templateText.slice(end);
    setTemplateText(updated);
    setTimeout(() => {
      el.focus();
      const cursor = start + token.length;
      el.setSelectionRange(cursor, cursor);
    }, 0);
  };

  const handleSaveDefaultTemplate = async () => {
    setSavingTemplate(true);
    setError(null);
    setSuccessMessage(null);
    try {
      const res = await apiFetch("/api/settings/automation", {
        method: "PUT",
        body: { newBillTemplate: templateText },
      });
      if (!res.ok) {
        const err = await res.json().catch(() => ({}));
        throw new Error(err?.error || err?.message || "Failed to save default template.");
      }
      setSuccessMessage("Default WhatsApp billing template saved.");
    } catch (err) {
      setError(err instanceof Error ? err.message : "Failed to save default template.");
    } finally {
      setSavingTemplate(false);
    }
  };

  const handleSendBroadcast = async () => {
    setSubmitting(true);
    setError(null);
    setSuccessMessage(null);
    try {
      const payload: Record<string, any> = {
        customTemplate: templateText,
      };
      if (clientId && clientId !== "all") {
        payload.clientId = clientId;
      }
      if (selectedBillId && clientId === selectedClientId) {
        payload.billId = selectedBillId;
      }

      const res = await apiFetch("/api/billing/notify-whatsapp", {
        method: "POST",
        body: payload,
      });

      const data = await res.json();
      if (Array.isArray(data)) {
        setDispatchedItems(data);
        if (data.length > 0) {
          setSuccessMessage(`WhatsApp bill notifications prepared & dispatched for ${data.length} client(s).`);
        } else {
          setSuccessMessage("No pending bills found requiring client notification.");
        }
      } else {
        setSuccessMessage("Notification dispatched successfully.");
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : "Failed to dispatch WhatsApp bill notification.");
    } finally {
      setSubmitting(false);
    }
  };

  const handleRunThreeDayReminders = async (force = false) => {
    setSubmitting(true);
    setError(null);
    setSuccessMessage(null);
    try {
      const res = await apiFetch(`/api/billing/reminders/run-3day?force=${force}`, {
        method: "POST",
        body: { customTemplate: templateText },
      });
      const data = await res.json();
      const dispatches = Array.isArray(data?.dispatches) ? data.dispatches : [];
      setDispatchedItems(dispatches);
      if (dispatches.length > 0) {
        setSuccessMessage(
          `Ready WhatsApp reminder links prepared for ${data.clientsNotified ?? dispatches.length} client(s) across ${data.remindersDispatched ?? dispatches.length} pending vendor bill(s). Click "Open WhatsApp" or "Copy" below.`
        );
      } else {
        setSuccessMessage(
          `3-day reminder schedule active (every ${data?.reminderIntervalDays ?? 3} days). No pending vendor bills are currently overdue for a reminder.`
        );
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : "Failed to prepare WhatsApp reminders.");
    } finally {
      setSubmitting(false);
    }
  };

  const handleCopyMessage = async (text: string, idx: number) => {
    try {
      await navigator.clipboard.writeText(text);
      setCopiedIdx(idx);
      setTimeout(() => setCopiedIdx(null), 2000);
    } catch {
      // Ignore clipboard errors
    }
  };

  return (
    <div
      data-lenis-prevent="true"
      role="dialog"
      aria-modal="true"
      className="fixed inset-0 z-50 flex items-center justify-center p-4 bg-black/60 backdrop-blur-sm animate-fade-in"
    >
      <div
        data-lenis-prevent="true"
        className="relative w-full max-w-2xl max-h-[90vh] overflow-y-auto overscroll-contain bg-[#FCFBF8] border border-[#D8D6D0] shadow-2xl p-6 sm:p-8 rounded-sm"
      >
        {/* Header */}
        <div className="flex items-center justify-between border-b border-[#E8E6E0] pb-4 mb-6">
          <div className="flex items-center gap-3">
            <span className="flex h-9 w-9 items-center justify-center rounded-full bg-[#E8F8EE] text-[#128C7E] border border-[#25D366]/40">
              <MessageSquare size={18} />
            </span>
            <div>
              <p className="font-mono text-[9px] uppercase tracking-widest text-[#128C7E] font-semibold">
                Studio Communications · WhatsApp Direct
              </p>
              <h2 className="font-serif text-xl sm:text-2xl text-[#171717]">
                Notify Clients About Bills
              </h2>
            </div>
          </div>
          <button
            onClick={onClose}
            type="button"
            className="p-2 text-[#77736C] hover:text-[#171717] hover:bg-[#F2F0EB] transition-colors rounded-sm"
          >
            <X size={18} />
          </button>
        </div>

        {/* Content Body */}
        <div className="space-y-5">
          {error && (
            <div className="flex items-start gap-2.5 p-3.5 bg-red-50 border border-red-200 text-red-700 text-xs rounded-sm">
              <AlertCircle size={15} className="shrink-0 mt-0.5" />
              <span>{error}</span>
            </div>
          )}

          {successMessage && (
            <div className="flex items-start gap-2.5 p-3.5 bg-[#E8F8EE] border border-[#25D366]/40 text-[#128C7E] text-xs rounded-sm">
              <CheckCircle2 size={15} className="shrink-0 mt-0.5" />
              <span>{successMessage}</span>
            </div>
          )}

          {/* Client Selector */}
          <div>
            <div className="flex flex-wrap items-center justify-between gap-2 mb-2">
              <label className="block font-mono text-[10px] uppercase tracking-wider text-[#55514A] font-medium">
                Target Client Recipient:
              </label>
              {selectedBillLabel && (
                <span className="border border-[#25D366]/40 bg-[#E8F8EE] px-2.5 py-0.5 font-mono text-[10px] text-[#128C7E]">
                  Pending Bill: {selectedBillLabel}
                </span>
              )}
            </div>
            <select
              value={clientId}
              onChange={(e) => setClientId(e.target.value)}
              className="w-full border border-[#D8D6D0] bg-white px-3.5 py-2.5 text-xs text-[#171717] focus:border-[#128C7E] focus:outline-none rounded-sm transition-colors"
            >
              <option value="all">★ All Clients with Pending / Outstanding Bills</option>
              {clientsList.map((c) => (
                <option key={c.id} value={c.id}>
                  {c.fullName} {c.reference ? `(${c.reference})` : ""} {c.phone ? `· ${c.phone}` : ""}
                </option>
              ))}
            </select>
          </div>

          {/* Editable WhatsApp Message Template Box */}
          <div className="rounded-sm border border-[#25D366]/30 bg-[#F4FBF6] p-4 text-xs space-y-2.5">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <span className="font-mono text-[9.5px] uppercase tracking-wider text-[#128C7E] font-semibold flex items-center gap-1.5">
                <Receipt size={13} />
                Automated WhatsApp Template (Editable)
              </span>
              <div className="flex flex-wrap items-center gap-1.5">
                <button
                  type="button"
                  onClick={() => setShowLivePreview((v) => !v)}
                  className="inline-flex items-center gap-1 px-2 py-1 border border-[#D8D6D0] bg-white text-[#55514A] hover:text-[#171717] rounded font-mono text-[9px] uppercase tracking-wider cursor-pointer"
                >
                  <Eye size={11} />
                  {showLivePreview ? "Hide Preview" : "Preview"}
                </button>
                <button
                  type="button"
                  onClick={() => setTemplateText(DEFAULT_WHATSAPP_BILL_TEMPLATE)}
                  className="inline-flex items-center gap-1 px-2 py-1 border border-[#D8D6D0] bg-white text-[#55514A] hover:text-[#171717] rounded font-mono text-[9px] uppercase tracking-wider cursor-pointer"
                >
                  <RotateCcw size={11} />
                  Reset
                </button>
                <button
                  type="button"
                  onClick={handleSaveDefaultTemplate}
                  disabled={savingTemplate}
                  className="inline-flex items-center gap-1 px-2.5 py-1 border border-[#128C7E] bg-white text-[#128C7E] hover:bg-[#E8F8EE] rounded font-mono text-[9px] uppercase tracking-wider disabled:opacity-50 cursor-pointer"
                >
                  <Save size={11} />
                  {savingTemplate ? "Saving..." : "Save Default"}
                </button>
              </div>
            </div>

            <div className="flex flex-wrap items-center gap-1.5">
              <span className="font-mono text-[9px] text-[#55514A] mr-1">Insert field:</span>
              {TEMPLATE_VARIABLES.map((v) => (
                <button
                  key={v.token}
                  type="button"
                  onClick={() => handleInsertVariable(v.token)}
                  title={`Insert ${v.label}`}
                  className="px-1.5 py-0.5 bg-white border border-[#25D366]/40 text-[#128C7E] hover:bg-[#E8F8EE] rounded font-mono text-[9.5px] transition-colors cursor-pointer"
                >
                  {v.token}
                </button>
              ))}
            </div>

            <textarea
              ref={textareaRef}
              value={templateText}
              onChange={(e) => setTemplateText(e.target.value)}
              rows={8}
              aria-label="Editable WhatsApp message template"
              className="w-full bg-white p-3 border border-[#E0EFE6] focus:border-[#128C7E] focus:outline-none rounded font-sans text-[#23211E] text-[11.5px] leading-relaxed shadow-2xs resize-y"
            />

            {showLivePreview && (
              <div className="bg-white p-3 border border-dashed border-[#25D366]/50 rounded font-sans text-[#55514A] text-[11px] leading-relaxed whitespace-pre-wrap">
                <p className="font-mono text-[9px] uppercase tracking-wider text-[#128C7E] mb-1 font-semibold">
                  Rendered Preview ({activeClient ? activeClient.fullName : "Sample Client"}):
                </p>
                {renderedPreviewText}
              </div>
            )}
          </div>

          {/* Dispatched Results / Direct Web Links */}
          {dispatchedItems.length > 0 && (
            <div className="space-y-2 pt-2 border-t border-[#E8E6E0]">
              <p className="font-mono text-[10px] uppercase tracking-wider text-[#128C7E] font-bold">
                Ready WhatsApp Messages ({dispatchedItems.length}) — Click to Send Directly:
              </p>
              <div className="max-h-60 overflow-y-auto space-y-2.5 pr-1">
                {dispatchedItems.map((item, idx) => {
                  const readyText = item.whatsappMessage || item.message || "";
                  return (
                    <div
                      key={idx}
                      className="p-3 bg-white border border-[#D8D6D0] rounded-sm text-xs space-y-2"
                    >
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <div>
                          <p className="font-medium text-[#171717]">{item.clientName}</p>
                          <p className="font-mono text-[10px] text-[#77736C]">
                            {item.phone} · ₹{Number(item.totalOutstanding || 0).toLocaleString("en-IN")} ({item.billCount} bills)
                          </p>
                        </div>
                        <div className="flex items-center gap-2">
                          {readyText && (
                            <button
                              type="button"
                              onClick={() => handleCopyMessage(readyText, idx)}
                              className="inline-flex items-center gap-1 px-2.5 py-1.5 border border-[#D8D6D0] bg-[#FAF9F6] text-[#55514A] hover:text-[#171717] rounded text-[11px] font-mono transition-colors cursor-pointer"
                            >
                              {copiedIdx === idx ? <Check size={12} className="text-[#128C7E]" /> : <Copy size={12} />}
                              {copiedIdx === idx ? "Copied" : "Copy"}
                            </button>
                          )}
                          {item.whatsappLink && (
                            <a
                              href={item.whatsappLink}
                              target="_blank"
                              rel="noopener noreferrer"
                              className="inline-flex items-center gap-1.5 px-3 py-1.5 bg-[#25D366] text-white rounded text-[11px] font-mono hover:bg-[#128C7E] transition-colors"
                            >
                              <ExternalLink size={12} />
                              Open WhatsApp
                            </a>
                          )}
                        </div>
                      </div>
                      {readyText && (
                        <pre className="whitespace-pre-wrap font-sans text-[11px] leading-relaxed text-[#55514A] bg-[#F7FCF9] border border-[#E0EFE6] p-2.5 rounded">
                          {readyText}
                        </pre>
                      )}
                    </div>
                  );
                })}
              </div>
            </div>
          )}

          {/* 3-Day Automated Schedule Info + On-Demand Trigger */}
          <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-3 rounded-sm border border-[#D8D6D0] bg-[#FAF9F6] p-3.5 text-xs">
            <div className="flex items-start gap-2.5">
              <Clock3 size={15} className="shrink-0 mt-0.5 text-[#A58A64]" />
              <div>
                <p className="font-mono text-[10px] uppercase tracking-wider text-[#171717] font-semibold">
                  3-Day Pending Bill Reminders · Ready WhatsApp Format
                </p>
                <p className="text-[11px] text-[#55514A] mt-0.5">
                  Prepare ready-to-send WhatsApp reminder messages for due bills (3+ days) or all pending bills without Meta Cloud API.
                </p>
              </div>
            </div>
            <div className="flex flex-wrap items-center gap-2 shrink-0">
              <button
                type="button"
                onClick={() => handleRunThreeDayReminders(false)}
                disabled={submitting}
                className="inline-flex items-center justify-center gap-1.5 px-3 py-2 border border-[#128C7E] bg-white text-[#128C7E] hover:bg-[#E8F8EE] font-mono text-[10px] uppercase tracking-wider rounded-sm transition-colors disabled:opacity-50 cursor-pointer"
              >
                <Clock3 size={12} />
                Due (3+ Days)
              </button>
              <button
                type="button"
                onClick={() => handleRunThreeDayReminders(true)}
                disabled={submitting}
                className="inline-flex items-center justify-center gap-1.5 px-3 py-2 border border-[#A58A64] bg-white text-[#8A6D43] hover:bg-[#FAF5EB] font-mono text-[10px] uppercase tracking-wider rounded-sm transition-colors disabled:opacity-50 cursor-pointer"
              >
                <MessageSquare size={12} />
                All Pending
              </button>
            </div>
          </div>

          {/* Action Buttons */}
          <div className="flex flex-col sm:flex-row items-center justify-end gap-3 pt-4 border-t border-[#E8E6E0]">
            <button
              type="button"
              onClick={onClose}
              className="w-full sm:w-auto px-5 py-2.5 border border-[#D8D6D0] text-[#55514A] hover:bg-[#F2F0EB] text-xs font-mono uppercase tracking-wider transition-colors rounded-sm"
            >
              Close
            </button>
            <button
              type="button"
              onClick={handleSendBroadcast}
              disabled={submitting}
              className="w-full sm:w-auto inline-flex items-center justify-center gap-2 px-6 py-2.5 bg-[#128C7E] hover:bg-[#25D366] text-white text-xs font-mono uppercase tracking-widest font-semibold transition-colors rounded-sm shadow-sm disabled:opacity-50 cursor-pointer"
            >
              <Send size={14} />
              {submitting ? "Preparing WhatsApp..." : "Prepare Ready WhatsApp Links"}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
