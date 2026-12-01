"use client";

import React, { useState, useEffect, useRef, useCallback } from "react";
import {
  X,
  UserPlus,
  Edit3,
  AlertCircle,
  CheckCircle2,
  MessageSquare,
  Image as ImageIcon,
  Trash2,
  Plus,
} from "lucide-react";
import { apiFetch } from "@/lib/api";
import { OptionalField } from "@/components/ui/OptionalField";

interface VendorOption {
  id: string;
  businessName: string;
  vendorReference?: string;
  category?: string;
  contactPerson?: string;
  phone?: string;
}

export interface ProjectVendorAssignmentRecord {
  id: string;
  vendorId: string;
  vendorReference?: string;
  vendorBusinessName?: string;
  vendorCategory?: string;
  scopeOfWork?: string;
  status: string;
  contractAmount?: number | null;
  notes?: string;
}

interface AdminAssignVendorModalProps {
  projectId: string;
  projectName: string;
  isOpen: boolean;
  initialEditingVendorId?: string | null;
  onClose: () => void;
  onVendorAssigned: () => void;
}

export function AdminAssignVendorModal({
  projectId,
  projectName,
  isOpen,
  initialEditingVendorId = null,
  onClose,
  onVendorAssigned,
}: AdminAssignVendorModalProps) {
  const fileInputRef = useRef<HTMLInputElement>(null);

  const [vendorId, setVendorId] = useState("");
  const [scopeOfWork, setScopeOfWork] = useState("");
  const [contractAmount, setContractAmount] = useState("");
  const [assignmentStatus, setAssignmentStatus] = useState("ACTIVE");
  const [notes, setNotes] = useState("");
  const [sendWhatsApp, setSendWhatsApp] = useState(true);
  const [photoPreview, setPhotoPreview] = useState<string | null>(null);
  const [photoFileName, setPhotoFileName] = useState<string | null>(null);

  const [vendors, setVendors] = useState<VendorOption[]>([]);
  const [assignments, setAssignments] = useState<ProjectVendorAssignmentRecord[]>([]);
  const [editingOriginalVendorId, setEditingOriginalVendorId] = useState<string | null>(null);
  const [confirmRemoveVendorId, setConfirmRemoveVendorId] = useState<string | null>(null);
  const [removingVendorId, setRemovingVendorId] = useState<string | null>(null);

  const [loadingVendors, setLoadingVendors] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [successMsg, setSuccessMsg] = useState<string | null>(null);

  const applyEditAssignment = useCallback((a: ProjectVendorAssignmentRecord) => {
    setEditingOriginalVendorId(a.vendorId);
    setVendorId(a.vendorId);
    setScopeOfWork(a.scopeOfWork || "");
    setContractAmount(a.contractAmount != null ? String(a.contractAmount) : "");
    setAssignmentStatus(a.status || "ACTIVE");
    setNotes(a.notes || "");
    setSendWhatsApp(false);
    setPhotoPreview(null);
    setPhotoFileName(null);
    setError(null);
    setSuccessMsg(null);
  }, []);

  const resetToCreateMode = useCallback(
    (allVendorsList: VendorOption[], currentList: ProjectVendorAssignmentRecord[]) => {
      const assignedIds = new Set(currentList.map((a) => a.vendorId));
      const firstUnassigned = allVendorsList.find((v) => !assignedIds.has(v.id));
      setEditingOriginalVendorId(null);
      setVendorId(firstUnassigned ? firstUnassigned.id : allVendorsList[0]?.id || "");
      setScopeOfWork("");
      setContractAmount("");
      setAssignmentStatus("ACTIVE");
      setNotes("");
      setSendWhatsApp(true);
      setPhotoPreview(null);
      setPhotoFileName(null);
      setError(null);
    },
    []
  );

  const loadModalData = useCallback(async () => {
    setError(null);
    setSuccessMsg(null);
    setConfirmRemoveVendorId(null);
    setLoadingVendors(true);
    try {
      const [allVendors, currentAssignments] = await Promise.all([
        apiFetch("/api/vendors").then((res) => res.json()).catch(() => []),
        apiFetch(`/api/operational-projects/${projectId}/vendors`).then((res) => res.json()).catch(() => []),
      ]);

      const vendorList: VendorOption[] = Array.isArray(allVendors) ? allVendors : [];
      const assignmentList: ProjectVendorAssignmentRecord[] = Array.isArray(currentAssignments)
        ? currentAssignments
        : [];

      setVendors(vendorList);
      setAssignments(assignmentList);

      if (initialEditingVendorId) {
        const match = assignmentList.find((a) => a.vendorId === initialEditingVendorId);
        if (match) {
          applyEditAssignment(match);
          return;
        }
      }
      resetToCreateMode(vendorList, assignmentList);
    } catch {
      setError("Failed to load registered trade vendors");
    } finally {
      setLoadingVendors(false);
    }
  }, [projectId, initialEditingVendorId, applyEditAssignment, resetToCreateMode]);

  useEffect(() => {
    if (isOpen) {
      void loadModalData();
    }
  }, [isOpen, loadModalData]);

  if (!isOpen) return null;

  const isEditing = Boolean(editingOriginalVendorId);
  const assignedVendorIds = new Set(assignments.map((a) => a.vendorId));
  const allVendorsAlreadyAssigned =
    !isEditing && vendors.length > 0 && vendors.every((v) => assignedVendorIds.has(v.id));

  const handlePhotoChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (file) {
      setPhotoFileName(file.name);
      const reader = new FileReader();
      reader.onload = () => {
        setPhotoPreview(reader.result as string);
      };
      reader.readAsDataURL(file);
    }
  };

  const handleRemovePhoto = () => {
    setPhotoPreview(null);
    setPhotoFileName(null);
    if (fileInputRef.current) {
      fileInputRef.current.value = "";
    }
  };

  const handleRemoveAssignment = async (targetVendorId: string) => {
    setError(null);
    setRemovingVendorId(targetVendorId);
    try {
      const res = await apiFetch(`/api/operational-projects/${projectId}/vendors/${targetVendorId}`, {
        method: "DELETE",
      });
      if (!res.ok) {
        const errData = await res.json().catch(() => ({}));
        throw new Error(errData.error || `Failed to remove vendor assignment (HTTP ${res.status})`);
      }

      const updatedAssignments = assignments.filter((a) => a.vendorId !== targetVendorId);
      setAssignments(updatedAssignments);
      setConfirmRemoveVendorId(null);
      if (editingOriginalVendorId === targetVendorId) {
        resetToCreateMode(vendors, updatedAssignments);
      }
      setSuccessMsg("Vendor assignment removed from project.");
      onVendorAssigned();
    } catch (err: unknown) {
      setError(err instanceof Error ? err.message : "Failed to remove vendor assignment");
    } finally {
      setRemovingVendorId(null);
    }
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setError(null);

    if (!vendorId) {
      setError("Please select a vendor to assign.");
      return;
    }

    setSubmitting(true);
    try {
      const selectedVendor = vendors.find((v) => v.id === vendorId);
      const enrichedNotes = photoFileName
        ? `${notes.trim() ? notes.trim() + "\n\n" : ""}[Attached Site Reference Photo: ${photoFileName}]`
        : notes.trim();

      const res = isEditing
        ? await apiFetch(`/api/operational-projects/${projectId}/vendors/${editingOriginalVendorId}`, {
            method: "PUT",
            body: {
              vendorId,
              scopeOfWork: scopeOfWork.trim(),
              contractAmount: contractAmount !== "" ? Number(contractAmount) : null,
              status: assignmentStatus,
              notes: enrichedNotes || null,
            },
          })
        : await apiFetch(`/api/operational-projects/${projectId}/vendors`, {
            method: "POST",
            body: {
              vendorId,
              scopeOfWork: scopeOfWork.trim() || undefined,
              contractAmount: contractAmount ? Number(contractAmount) : undefined,
              notes: enrichedNotes || undefined,
            },
          });

      if (!res.ok) {
        const errData = await res.json().catch(() => ({}));
        const msg =
          errData.error ||
          errData.message ||
          (typeof errData === "string" ? errData : null) ||
          `Failed to ${isEditing ? "update vendor assignment" : "assign vendor"} (HTTP ${res.status})`;
        throw new Error(msg);
      }

      if (sendWhatsApp && selectedVendor) {
        const targetPhone = selectedVendor.phone ? selectedVendor.phone.replace(/[^0-9]/g, "") : "";
        const waMessage =
          `*ArcheOn Design Studio — Project Assignment ${isEditing ? "Update" : "Notice"}*\n\n` +
          `Hello ${selectedVendor.contactPerson || selectedVendor.businessName},\n` +
          `Your assignment for project *${projectName}* has been ${isEditing ? "updated" : "confirmed"}.\n\n` +
          (scopeOfWork.trim() ? `*Scope of Work:* ${scopeOfWork.trim()}\n` : "") +
          (contractAmount ? `*Allocated Budget:* ₹${Number(contractAmount).toLocaleString("en-IN")}\n` : "") +
          (notes.trim() ? `*Instructions & Site Conditions:* ${notes.trim()}\n\n` : "\n") +
          (photoFileName ? `*Attachment:* ${photoFileName}\n\n` : "") +
          `Please access your ArcheOn Vendor Portal to view project files, progress logs, and submit invoices.`;

        const waUrl = targetPhone
          ? `https://wa.me/${targetPhone}?text=${encodeURIComponent(waMessage)}`
          : `https://wa.me/?text=${encodeURIComponent(waMessage)}`;

        window.open(waUrl, "_blank", "noopener,noreferrer");
      }

      setSuccessMsg(
        isEditing
          ? "Vendor assignment updated successfully!"
          : "Vendor successfully assigned to project!"
      );
      setTimeout(() => {
        onVendorAssigned();
        onClose();
        resetToCreateMode(vendors, assignments);
        setSuccessMsg(null);
      }, 900);
    } catch (err: unknown) {
      setError(
        err instanceof Error
          ? err.message
          : `Failed to ${isEditing ? "update vendor assignment" : "assign vendor to project"}`
      );
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div
      data-lenis-prevent="true"
      role="dialog"
      aria-modal="true"
      className="fixed inset-0 z-[80] flex items-center justify-center bg-black/60 p-4 backdrop-blur-xs"
    >
      <div
        data-lenis-prevent="true"
        className="relative w-full max-w-xl max-h-[90vh] overflow-y-auto overscroll-contain rounded-sm border border-[#D8D6D0] bg-[#FAF9F5] p-6 sm:p-8 shadow-2xl"
      >
        <button
          type="button"
          onClick={onClose}
          disabled={submitting}
          className="absolute top-5 right-5 p-1 text-[#77736C] hover:text-[#171717] transition-colors"
          aria-label="Close vendor assignment modal"
        >
          <X size={20} />
        </button>

        <div className="border-b border-[#D8D6D0] pb-4">
          <div className="flex items-center gap-2 font-mono text-[10px] uppercase tracking-[0.2em] text-[#A58A64]">
            {isEditing ? <Edit3 size={14} /> : <UserPlus size={14} />}
            {isEditing ? "Edit Assigned Vendor" : "Project Vendor Onboarding"}
          </div>
          <h2 className="mt-1 font-serif text-2xl text-[#171717]">
            {isEditing ? "Update Trade Partner Assignment" : "Assign & Manage Trade Partners"}
          </h2>
          <p className="mt-1 font-mono text-xs text-[#77736C]">
            Project: <span className="font-semibold text-[#171717]">{projectName}</span>
          </p>
        </div>

        {/* Assigned Vendors Switcher / Quick Edit List */}
        {!loadingVendors && assignments.length > 0 && (
          <div className="mt-4 border border-[#D8D6D0] bg-white p-3.5">
            <div className="flex items-center justify-between gap-2 pb-2 border-b border-[#E5E2DC]">
              <span className="font-mono text-[10px] uppercase tracking-wider text-[#77736C]">
                Assigned Trade Partners ({assignments.length})
              </span>
              {isEditing && !allVendorsAlreadyAssigned && (
                <button
                  type="button"
                  onClick={() => resetToCreateMode(vendors, assignments)}
                  className="inline-flex items-center gap-1 font-mono text-[10px] uppercase tracking-wider text-[#987543] hover:text-[#171717] cursor-pointer"
                >
                  <Plus size={11} /> Assign New Vendor
                </button>
              )}
            </div>

            <div className="mt-2 divide-y divide-[#E5E2DC]">
              {assignments.map((a) => {
                const isCurrentEdit = editingOriginalVendorId === a.vendorId;
                const isConfirmingRemove = confirmRemoveVendorId === a.vendorId;
                return (
                  <div
                    key={a.id || a.vendorId}
                    className={`py-2 flex flex-wrap items-center justify-between gap-2 text-xs ${
                      isCurrentEdit ? "bg-[#FAF6EE] px-2 -mx-2" : ""
                    }`}
                  >
                    <div className="min-w-0 flex-1">
                      <div className="flex items-center gap-2">
                        <span className="font-semibold text-[#171717] truncate">
                          {a.vendorBusinessName || a.vendorReference || "Trade Partner"}
                        </span>
                        <span className="px-1.5 py-0.5 font-mono text-[9px] uppercase tracking-wider bg-[#F0EEE9] text-[#55514A]">
                          {a.status}
                        </span>
                      </div>
                      <p className="font-mono text-[10px] text-[#77736C] truncate">
                        {a.scopeOfWork || a.vendorCategory || "General Scope"}
                        {a.contractAmount != null
                          ? ` · ₹${Number(a.contractAmount).toLocaleString("en-IN")}`
                          : ""}
                      </p>
                    </div>

                    <div className="flex items-center gap-1.5 shrink-0">
                      <button
                        type="button"
                        onClick={() => applyEditAssignment(a)}
                        disabled={submitting || removingVendorId === a.vendorId}
                        className={`inline-flex items-center gap-1 border px-2 py-1 font-mono text-[9px] uppercase tracking-wider transition-colors cursor-pointer ${
                          isCurrentEdit
                            ? "border-[#171717] bg-[#171717] text-white"
                            : "border-[#D8D6D0] bg-[#FAF9F6] text-[#171717] hover:border-[#A58A64]"
                        }`}
                      >
                        <Edit3 size={10} />
                        {isCurrentEdit ? "Editing" : "Edit"}
                      </button>

                      {isConfirmingRemove ? (
                        <div className="flex items-center gap-1">
                          <button
                            type="button"
                            disabled={removingVendorId === a.vendorId}
                            onClick={() => void handleRemoveAssignment(a.vendorId)}
                            className="bg-[#9A5147] px-2 py-1 font-mono text-[9px] uppercase tracking-wider text-white hover:bg-[#7D3E35] disabled:opacity-50 cursor-pointer"
                          >
                            {removingVendorId === a.vendorId ? "..." : "Confirm"}
                          </button>
                          <button
                            type="button"
                            disabled={removingVendorId === a.vendorId}
                            onClick={() => setConfirmRemoveVendorId(null)}
                            className="border border-[#D8D6D0] bg-white px-2 py-1 font-mono text-[9px] uppercase tracking-wider text-[#77736C] cursor-pointer"
                          >
                            Cancel
                          </button>
                        </div>
                      ) : (
                        <button
                          type="button"
                          onClick={() => setConfirmRemoveVendorId(a.vendorId)}
                          disabled={submitting || removingVendorId === a.vendorId}
                          className="inline-flex items-center gap-1 border border-[#E3C9C5] bg-[#FAF3F1] px-2 py-1 font-mono text-[9px] uppercase tracking-wider text-[#9A5147] hover:bg-[#9A5147] hover:text-white transition-colors cursor-pointer"
                          title="Remove vendor assignment"
                        >
                          <Trash2 size={10} />
                          Remove
                        </button>
                      )}
                    </div>
                  </div>
                );
              })}
            </div>
          </div>
        )}

        {error && (
          <div className="mt-4 flex items-center gap-2 rounded-sm border border-red-300 bg-red-50 p-3 font-mono text-xs text-red-800">
            <AlertCircle size={15} className="shrink-0 text-red-600" />
            <span>{error}</span>
          </div>
        )}

        {successMsg && (
          <div className="mt-4 flex items-center gap-2 rounded-sm border border-emerald-300 bg-emerald-50 p-3 font-mono text-xs text-emerald-800">
            <CheckCircle2 size={15} className="shrink-0 text-emerald-600" />
            <span>{successMsg}</span>
          </div>
        )}

        <form onSubmit={handleSubmit} className="mt-5 space-y-4">
          {/* Vendor Selector */}
          <div>
            <label className="block font-mono text-[10px] uppercase tracking-wider text-[#77736C]">
              {isEditing ? "Assigned Trade Partner *" : "Select Registered Trade Partner *"}
            </label>
            {loadingVendors ? (
              <div className="py-2 text-xs font-mono text-[#A58A64]">Loading vendor directory...</div>
            ) : vendors.length === 0 ? (
              <div className="p-3 bg-amber-50 border border-amber-200 rounded-sm text-xs font-mono text-amber-800">
                No registered vendors found. Please register a vendor first in the Vendor Management directory.
              </div>
            ) : allVendorsAlreadyAssigned ? (
              <div className="p-3 bg-amber-50 border border-amber-200 rounded-sm text-xs font-mono text-amber-800">
                All registered trade partners are already assigned above. Click <strong>Edit</strong> on any partner above to update or reassign them.
              </div>
            ) : (
              <select
                value={vendorId}
                onChange={(e) => setVendorId(e.target.value)}
                required
                className="mt-1 w-full rounded-sm border border-[#D8D6D0] bg-white px-3 py-2 font-mono text-xs text-[#171717] focus:border-[#A58A64] focus:outline-none"
              >
                {vendors.map((v) => {
                  const isOtherAssigned =
                    assignedVendorIds.has(v.id) && v.id !== editingOriginalVendorId;
                  return (
                    <option key={v.id} value={v.id} disabled={isOtherAssigned}>
                      {v.businessName} ({v.category || "General"} — {v.contactPerson || "Partner"})
                      {isOtherAssigned ? " [Already Assigned]" : ""}
                    </option>
                  );
                })}
              </select>
            )}
          </div>

          {!allVendorsAlreadyAssigned && (
            <>
              {/* Scope of Work */}
              <OptionalField
                label="Scope of Work / Trade Deliverables (Optional)"
                labelClassName="font-mono text-[10px] uppercase tracking-wider text-[#77736C]"
              >
                <textarea
                  rows={3}
                  value={scopeOfWork}
                  onChange={(e) => setScopeOfWork(e.target.value)}
                  placeholder="e.g. Bespoke teakwood wardrobes, master suite wall panelling, and solid oak vanity fabrication."
                  className="w-full rounded-sm border border-[#D8D6D0] bg-white px-3 py-2 font-mono text-xs text-[#171717] focus:border-[#A58A64] focus:outline-none"
                />
              </OptionalField>

              {/* Contract Amount & Assignment Status */}
              <div className={`grid grid-cols-1 gap-4 ${isEditing ? "sm:grid-cols-2" : ""}`}>
                <OptionalField
                  label="Allocated Contract Value (₹ INR) (Optional)"
                  labelClassName="font-mono text-[10px] uppercase tracking-wider text-[#77736C]"
                >
                  <div>
                    <input
                      type="number"
                      min="0"
                      step="1000"
                      value={contractAmount}
                      onChange={(e) => setContractAmount(e.target.value)}
                      placeholder="e.g. 500000"
                      className="w-full rounded-sm border border-[#D8D6D0] bg-white px-3 py-2 font-mono text-xs text-[#171717] focus:border-[#A58A64] focus:outline-none"
                    />
                  </div>
                </OptionalField>

                {isEditing && (
                  <div>
                    <label className="block font-mono text-[10px] uppercase tracking-wider text-[#77736C] mb-1">
                      Assignment Status
                    </label>
                    <select
                      value={assignmentStatus}
                      onChange={(e) => setAssignmentStatus(e.target.value)}
                      className="w-full rounded-sm border border-[#D8D6D0] bg-white px-3 py-2 font-mono text-xs text-[#171717] focus:border-[#A58A64] focus:outline-none"
                    >
                      <option value="ACTIVE">Active</option>
                      <option value="COMPLETED">Completed</option>
                      <option value="TERMINATED">Terminated</option>
                    </select>
                  </div>
                )}
              </div>

              {/* Specific Instructions or Site Conditions */}
              <OptionalField
                label="Specific Instructions or Site Conditions (Optional)"
                labelClassName="font-mono text-[10px] uppercase tracking-wider text-[#77736C]"
              >
                <div>
                  <div className="flex items-center justify-end mb-1.5">
                    <button
                      type="button"
                      onClick={() => fileInputRef.current?.click()}
                      className="inline-flex items-center gap-1 text-[10px] font-mono uppercase tracking-wider text-[#A58A64] hover:text-[#171717] transition-colors cursor-pointer"
                    >
                      <ImageIcon size={12} />
                      <span>{photoPreview ? "Change Photo" : "+ Add Photo"}</span>
                    </button>
                    <input
                      ref={fileInputRef}
                      type="file"
                      accept="image/*"
                      onChange={handlePhotoChange}
                      className="hidden"
                    />
                  </div>

                  <textarea
                    rows={2}
                    value={notes}
                    onChange={(e) => setNotes(e.target.value)}
                    placeholder="e.g. Material staging permitted only on Ground Floor west terrace."
                    className="w-full rounded-sm border border-[#D8D6D0] bg-white px-3 py-2 font-mono text-xs text-[#171717] focus:border-[#A58A64] focus:outline-none"
                  />

                  {photoPreview && (
                    <div className="mt-2.5 flex items-center justify-between rounded-sm border border-[#C6A779]/40 bg-[#FAF8F5] p-2.5">
                      <div className="flex items-center gap-3">
                        <div className="relative h-12 w-12 shrink-0 overflow-hidden rounded-xs border border-[#D8D6D0] bg-white">
                          <img
                            src={photoPreview}
                            alt="Site condition thumbnail"
                            className="h-full w-full object-cover"
                          />
                        </div>
                        <div className="min-w-0">
                          <p className="font-mono text-xs font-semibold text-[#171717] truncate max-w-[240px]">
                            {photoFileName}
                          </p>
                          <p className="font-mono text-[9px] uppercase tracking-wider text-[#A58A64]">
                            Attached to Vendor Instructions
                          </p>
                        </div>
                      </div>

                      <button
                        type="button"
                        onClick={handleRemovePhoto}
                        className="rounded-xs p-1.5 text-stone-400 hover:text-red-600 hover:bg-red-50 transition-colors"
                        title="Remove photo"
                      >
                        <Trash2 size={14} />
                      </button>
                    </div>
                  )}
                </div>
              </OptionalField>

              {/* Send Update to Vendor via WhatsApp */}
              <div className="rounded-sm border border-[#25D366]/30 bg-[#25D366]/5 p-3.5 transition-all">
                <label className="flex items-start gap-2.5 cursor-pointer select-none">
                  <input
                    type="checkbox"
                    checked={sendWhatsApp}
                    onChange={(e) => setSendWhatsApp(e.target.checked)}
                    className="mt-0.5 rounded border-[#25D366] text-[#25D366] focus:ring-[#25D366]"
                  />
                  <div>
                    <div className="flex items-center gap-1.5">
                      <span className="flex h-4 w-4 items-center justify-center rounded-full bg-[#25D366] text-white">
                        <MessageSquare size={10} />
                      </span>
                      <span className="font-mono text-xs font-semibold text-[#171717]">
                        Send this update to the vendor (WhatsApp message)
                      </span>
                    </div>
                    <p className="mt-1 font-mono text-[10.5px] text-[#55514A] leading-relaxed">
                      Prepares a verified WhatsApp message to the trade partner with the project scope, budget, and site instructions.
                    </p>
                  </div>
                </label>
              </div>
            </>
          )}

          <div className="mt-6 flex items-center justify-end gap-3 border-t border-[#D8D6D0] pt-4">
            <button
              type="button"
              onClick={onClose}
              disabled={submitting}
              className="rounded-sm border border-[#D8D6D0] px-4 py-2 font-mono text-xs uppercase tracking-wider text-[#77736C] hover:bg-[#FAF9F5] transition-colors"
            >
              {allVendorsAlreadyAssigned ? "Close" : "Cancel"}
            </button>
            {!allVendorsAlreadyAssigned && (
              <button
                type="submit"
                disabled={submitting || vendors.length === 0}
                className="inline-flex items-center gap-2 rounded-sm bg-[#171717] px-6 py-2 font-mono text-xs uppercase tracking-wider text-white hover:bg-[#A58A64] disabled:opacity-50 transition-colors shadow-xs"
              >
                {isEditing ? <Edit3 size={14} /> : <UserPlus size={14} />}
                {submitting
                  ? isEditing
                    ? "Saving Changes..."
                    : "Assigning Vendor..."
                  : isEditing
                  ? "Save Vendor Assignment"
                  : "Confirm Vendor Assignment"}
              </button>
            )}
          </div>
        </form>
      </div>
    </div>
  );
}
