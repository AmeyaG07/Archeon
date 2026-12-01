"use client";

import React, { useState, useEffect } from "react";
import { X, Edit3, MapPin, IndianRupee, AlertCircle, CheckCircle2 } from "lucide-react";
import { apiFetch } from "@/lib/api";
import { OptionalField } from "@/components/ui/OptionalField";

interface ClientOption {
  id: string;
  fullName: string;
  clientReference: string;
}

const STANDARD_PROJECT_TYPES = [
  { value: "RESIDENTIAL_ARCHITECTURE", label: "Residential Architecture" },
  { value: "COMMERCIAL_INTERIOR", label: "Commercial Interior" },
  { value: "LANDSCAPE_DESIGN", label: "Landscape Architecture" },
  { value: "TURNKEY_EXECUTION", label: "Turnkey Execution" },
  { value: "RENOVATION_HERITAGE", label: "Renovation & Heritage" },
  { value: "HOSPITALITY_DEVELOPMENT", label: "Hospitality Development" },
];

const PROJECT_STATUSES = [
  { value: "PLANNING", label: "Planning" },
  { value: "IN_PROGRESS", label: "In Progress / Under Execution" },
  { value: "ON_HOLD", label: "On Hold" },
  { value: "COMPLETED", label: "Completed" },
  { value: "ARCHIVED", label: "Archived" },
];

interface AdminEditProjectModalProps {
  projectId: string | null;
  isOpen: boolean;
  onClose: () => void;
  onProjectUpdated: () => void;
}

export function AdminEditProjectModal({
  projectId,
  isOpen,
  onClose,
  onProjectUpdated,
}: AdminEditProjectModalProps) {
  const [projectReference, setProjectReference] = useState("");
  const [name, setName] = useState("");
  const [clientId, setClientId] = useState("");
  const [projectType, setProjectType] = useState("RESIDENTIAL_ARCHITECTURE");
  const [customProjectType, setCustomProjectType] = useState("");
  const [status, setStatus] = useState("PLANNING");
  const [siteAddress, setSiteAddress] = useState("");
  const [contractValue, setContractValue] = useState("");
  const [budgetAllocated, setBudgetAllocated] = useState("");
  const [startDate, setStartDate] = useState("");
  const [lastVisitDate, setLastVisitDate] = useState("");
  const [expectedCompletionDate, setExpectedCompletionDate] = useState("");
  const [notes, setNotes] = useState("");

  const [clients, setClients] = useState<ClientOption[]>([]);
  const [loading, setLoading] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [success, setSuccess] = useState(false);

  const handleSetDuration = (months: number) => {
    const base = startDate ? new Date(startDate) : new Date();
    base.setMonth(base.getMonth() + months);
    const yyyy = base.getFullYear();
    const mm = String(base.getMonth() + 1).padStart(2, "0");
    const dd = String(base.getDate()).padStart(2, "0");
    setExpectedCompletionDate(`${yyyy}-${mm}-${dd}`);
  };

  useEffect(() => {
    if (isOpen && projectId) {
      setError(null);
      setSuccess(false);
      setLoading(true);

      Promise.all([
        apiFetch(`/api/operational-projects/${projectId}`).then((res) => res.json()),
        apiFetch("/api/clients").then((res) => res.json()).catch(() => []),
      ])
        .then(([proj, clientList]) => {
          if (Array.isArray(clientList)) {
            setClients(clientList);
          }
          if (proj && !proj.error) {
            setProjectReference(proj.projectReference || "");
            setName(proj.name || "");
            setClientId(proj.clientId || "");
            const rawType = proj.projectType || "RESIDENTIAL_ARCHITECTURE";
            const matched = STANDARD_PROJECT_TYPES.some((t) => t.value === rawType);
            if (matched) {
              setProjectType(rawType);
              setCustomProjectType("");
            } else {
              setProjectType("OTHER");
              setCustomProjectType(rawType);
            }
            setStatus(proj.status || "PLANNING");
            setSiteAddress(proj.siteAddress || "");
            setContractValue(proj.contractValue != null ? String(proj.contractValue) : "");
            setBudgetAllocated(proj.budgetAllocated != null ? String(proj.budgetAllocated) : "");
            setStartDate(proj.startDate || "");
            setLastVisitDate(proj.lastVisitDate || "");
            setExpectedCompletionDate(proj.expectedCompletionDate || "");
            setNotes(proj.notes || "");
          } else {
            setError(proj?.error || "Failed to load project record");
          }
        })
        .catch(() => setError("Failed to load project details"))
        .finally(() => setLoading(false));
    }
  }, [isOpen, projectId]);

  if (!isOpen || !projectId) return null;

  async function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    setError(null);

    if (!name.trim()) {
      setError("Project name is required");
      return;
    }

    setSubmitting(true);
    try {
      const resolvedType =
        projectType === "OTHER"
          ? customProjectType.trim() || "OTHER"
          : projectType;

      const payload: Record<string, unknown> = {
        name: name.trim(),
        projectType: resolvedType,
        clientId: clientId || undefined,
        status,
        siteAddress: siteAddress.trim(),
        contractValue: contractValue !== "" ? parseFloat(contractValue) : undefined,
        budgetAllocated: budgetAllocated !== "" ? parseFloat(budgetAllocated) : undefined,
        startDate: startDate || undefined,
        lastVisitDate: lastVisitDate || undefined,
        expectedCompletionDate: expectedCompletionDate || undefined,
        notes: notes.trim(),
      };

      const res = await apiFetch(`/api/operational-projects/${projectId}`, {
        method: "PUT",
        body: payload,
      });

      if (!res.ok) {
        const errJson = await res.json().catch(() => ({}));
        throw new Error(errJson.error || `Failed to update project (HTTP ${res.status})`);
      }

      setSuccess(true);
      setTimeout(() => {
        onProjectUpdated();
        onClose();
        setSuccess(false);
      }, 800);
    } catch (err: unknown) {
      setError(err instanceof Error ? err.message : "Failed to update project");
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <div
      data-lenis-prevent="true"
      role="dialog"
      aria-modal="true"
      className="fixed inset-0 z-[80] flex items-center justify-center bg-black/60 p-4 backdrop-blur-xs"
    >
      <div
        data-lenis-prevent="true"
        className="relative w-full max-w-2xl max-h-[90vh] overflow-y-auto overscroll-contain border border-[#D8D6D0] bg-[#FAF9F6] p-6 shadow-2xl md:p-8"
      >
        <button
          type="button"
          onClick={onClose}
          disabled={submitting}
          className="absolute right-5 top-5 text-[#77736C] hover:text-[#171717] transition-colors"
          aria-label="Close edit project modal"
        >
          <X size={20} />
        </button>

        <div className="flex items-center gap-3 border-b border-[#D8D6D0] pb-4">
          <div className="flex h-10 w-10 items-center justify-center bg-[#171717] text-[#A58A64]">
            <Edit3 size={18} />
          </div>
          <div>
            <p className="font-mono text-[9px] uppercase tracking-widest text-[#A58A64]">
              Studio Administration {projectReference ? `• ${projectReference}` : ""}
            </p>
            <h2 className="font-serif text-2xl text-[#171717]">
              Edit Project Details
            </h2>
          </div>
        </div>

        {error && (
          <div className="mt-4 flex items-center gap-2 border border-red-200 bg-red-50 p-3 text-xs text-red-700">
            <AlertCircle size={15} className="shrink-0" />
            <span>{error}</span>
          </div>
        )}

        {success && (
          <div className="mt-4 flex items-center gap-2 border border-emerald-200 bg-emerald-50 p-3 text-xs text-emerald-700">
            <CheckCircle2 size={15} className="shrink-0" />
            <span>Project updated successfully!</span>
          </div>
        )}

        {loading ? (
          <div className="py-12 text-center font-mono text-xs uppercase tracking-widest text-[#99958D]">
            Loading project record...
          </div>
        ) : (
          <form onSubmit={handleSubmit} className="mt-6 space-y-4">
            <div className="grid grid-cols-1 md:grid-cols-3 gap-4">
              <div className="md:col-span-2">
                <label className="block font-mono text-[9px] uppercase tracking-widest text-[#77736C] mb-1">
                  Project Name *
                </label>
                <input
                  type="text"
                  required
                  value={name}
                  onChange={(e) => setName(e.target.value)}
                  className="w-full border border-[#D8D6D0] bg-white px-3 py-2 text-xs outline-none focus:border-[#A58A64]"
                />
              </div>

              <div>
                <label className="block font-mono text-[9px] uppercase tracking-widest text-[#77736C] mb-1">
                  Project Status *
                </label>
                <select
                  value={status}
                  onChange={(e) => setStatus(e.target.value)}
                  className="w-full border border-[#D8D6D0] bg-white px-3 py-2 text-xs outline-none focus:border-[#A58A64]"
                >
                  {PROJECT_STATUSES.map((s) => (
                    <option key={s.value} value={s.value}>
                      {s.label}
                    </option>
                  ))}
                </select>
              </div>
            </div>

            <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
              <div>
                <label className="block font-mono text-[9px] uppercase tracking-widest text-[#77736C] mb-1">
                  Client Organization / Owner *
                </label>
                <select
                  value={clientId}
                  onChange={(e) => setClientId(e.target.value)}
                  className="w-full border border-[#D8D6D0] bg-white px-3 py-2 text-xs outline-none focus:border-[#A58A64]"
                >
                  {clients.map((c) => (
                    <option key={c.id} value={c.id}>
                      {c.fullName} ({c.clientReference})
                    </option>
                  ))}
                </select>
              </div>

              <div>
                <label className="block font-mono text-[9px] uppercase tracking-widest text-[#77736C] mb-1">
                  Project Category *
                </label>
                <select
                  value={projectType}
                  onChange={(e) => setProjectType(e.target.value)}
                  className="w-full border border-[#D8D6D0] bg-white px-3 py-2 text-xs outline-none focus:border-[#A58A64]"
                >
                  {STANDARD_PROJECT_TYPES.map((t) => (
                    <option key={t.value} value={t.value}>
                      {t.label}
                    </option>
                  ))}
                  <option value="OTHER">Others (Custom Category)</option>
                </select>
                {projectType === "OTHER" && (
                  <input
                    type="text"
                    required
                    placeholder="Specify custom project category..."
                    value={customProjectType}
                    onChange={(e) => setCustomProjectType(e.target.value)}
                    className="mt-2 w-full border border-[#A58A64] bg-white px-3 py-2 text-xs outline-none focus:ring-1 focus:ring-[#A58A64]"
                  />
                )}
              </div>
            </div>

            <OptionalField label="Site Address / Location (Optional)">
              <div className="relative">
                <input
                  type="text"
                  placeholder="e.g. Plot 42, Civil Lines, Nagpur, Maharashtra"
                  value={siteAddress}
                  onChange={(e) => setSiteAddress(e.target.value)}
                  className="w-full border border-[#D8D6D0] bg-white pl-8 pr-3 py-2 text-xs outline-none focus:border-[#A58A64]"
                />
                <MapPin size={14} className="absolute left-2.5 top-2.5 text-[#99958D]" />
              </div>
            </OptionalField>

            <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
              <div>
                <label className="block font-mono text-[9px] uppercase tracking-widest text-[#77736C] mb-1">
                  Contract Value (₹)
                </label>
                <div className="relative">
                  <input
                    type="number"
                    min="0"
                    step="0.01"
                    placeholder="e.g. 8500000"
                    value={contractValue}
                    onChange={(e) => setContractValue(e.target.value)}
                    className="w-full border border-[#D8D6D0] bg-white pl-8 pr-3 py-2 text-xs outline-none focus:border-[#A58A64]"
                  />
                  <IndianRupee size={14} className="absolute left-2.5 top-2.5 text-[#99958D]" />
                </div>
              </div>

              <div>
                <label className="block font-mono text-[9px] uppercase tracking-widest text-[#77736C] mb-1">
                  Allocated Budget (₹)
                </label>
                <div className="relative">
                  <input
                    type="number"
                    min="0"
                    step="0.01"
                    placeholder="e.g. 7200000"
                    value={budgetAllocated}
                    onChange={(e) => setBudgetAllocated(e.target.value)}
                    className="w-full border border-[#D8D6D0] bg-white pl-8 pr-3 py-2 text-xs outline-none focus:border-[#A58A64]"
                  />
                  <IndianRupee size={14} className="absolute left-2.5 top-2.5 text-[#99958D]" />
                </div>
              </div>
            </div>

            <div className="grid grid-cols-1 md:grid-cols-3 gap-4">
              <div>
                <div className="flex items-center h-5 mb-1.5">
                  <label className="block font-mono text-[9px] uppercase tracking-widest text-[#77736C]">
                    Project Start Date
                  </label>
                </div>
                <input
                  type="date"
                  value={startDate}
                  onChange={(e) => setStartDate(e.target.value)}
                  className="w-full border border-[#D8D6D0] bg-white px-3 py-2 text-xs outline-none focus:border-[#A58A64]"
                />
              </div>

              <div>
                <div className="flex items-center h-5 mb-1.5">
                  <label className="block font-mono text-[9px] uppercase tracking-widest text-[#77736C]">
                    Last Site Visit Date
                  </label>
                </div>
                <input
                  type="date"
                  value={lastVisitDate}
                  onChange={(e) => setLastVisitDate(e.target.value)}
                  className="w-full border border-[#D8D6D0] bg-white px-3 py-2 text-xs outline-none focus:border-[#A58A64]"
                />
              </div>

              <div>
                <div className="flex items-center justify-between h-5 mb-1.5">
                  <label className="block font-mono text-[9px] uppercase tracking-widest text-[#77736C]">
                    Expected Completion
                  </label>
                  <div className="flex items-center gap-1 shrink-0">
                    <button
                      type="button"
                      onClick={() => handleSetDuration(3)}
                      className="rounded border border-[#D8D6D0] bg-[#FAF8F5] px-1.5 py-0.5 font-mono text-[8px] uppercase tracking-wider text-[#77736C] hover:border-[#A58A64] hover:bg-[#A58A64] hover:text-white transition-all cursor-pointer"
                    >
                      3M
                    </button>
                    <button
                      type="button"
                      onClick={() => handleSetDuration(6)}
                      className="rounded border border-[#D8D6D0] bg-[#FAF8F5] px-1.5 py-0.5 font-mono text-[8px] uppercase tracking-wider text-[#77736C] hover:border-[#A58A64] hover:bg-[#A58A64] hover:text-white transition-all cursor-pointer"
                    >
                      6M
                    </button>
                    <button
                      type="button"
                      onClick={() => handleSetDuration(12)}
                      className="rounded border border-[#D8D6D0] bg-[#FAF8F5] px-1.5 py-0.5 font-mono text-[8px] uppercase tracking-wider text-[#77736C] hover:border-[#A58A64] hover:bg-[#A58A64] hover:text-white transition-all cursor-pointer"
                    >
                      1Y
                    </button>
                  </div>
                </div>
                <input
                  type="date"
                  value={expectedCompletionDate}
                  onChange={(e) => setExpectedCompletionDate(e.target.value)}
                  className="w-full border border-[#D8D6D0] bg-white px-3 py-2 text-xs outline-none focus:border-[#A58A64]"
                />
              </div>
            </div>

            <OptionalField label="Project Brief / Architectural Notes (Optional)">
              <textarea
                rows={3}
                placeholder="Architectural scope, initial site condition, client expectations..."
                value={notes}
                onChange={(e) => setNotes(e.target.value)}
                className="w-full border border-[#D8D6D0] bg-white p-3 text-xs outline-none focus:border-[#A58A64]"
              />
            </OptionalField>

            <div className="flex justify-end gap-3 pt-3 border-t border-[#D8D6D0]">
              <button
                type="button"
                onClick={onClose}
                disabled={submitting}
                className="border border-[#D8D6D0] px-5 py-2.5 font-mono text-[10px] uppercase tracking-widest text-[#77736C] hover:bg-[#EAE8E3]"
              >
                Cancel
              </button>
              <button
                type="submit"
                disabled={submitting}
                className="inline-flex items-center gap-2 bg-[#171717] px-6 py-2.5 font-mono text-[10px] uppercase tracking-widest text-white hover:bg-[#A58A64] transition-colors disabled:opacity-50"
              >
                <Edit3 size={13} />
                {submitting ? "Saving Changes..." : "Save Project Changes"}
              </button>
            </div>
          </form>
        )}
      </div>
    </div>
  );
}
