"use client";

import { OptionalField } from "@/components/ui/OptionalField";

import React, { useState, useRef } from "react";
import { X, UserPlus, Mail, Phone, Building2, MapPin, CreditCard, ShieldCheck, AlertCircle, CheckCircle2, QrCode, Image as ImageIcon, Trash2, UploadCloud, KeyRound, Copy, Check } from "lucide-react";
import { apiFetch } from "@/lib/api";

const TRADE_CATEGORIES = [
  { value: "CIVIL_WORK", label: "Civil & Structural" },
  { value: "CARPENTRY", label: "Carpentry & Architectural Millwork" },
  { value: "ELECTRICAL", label: "Electrical Systems & Automation" },
  { value: "PLUMBING", label: "Plumbing & Sanitary" },
  { value: "HVAC", label: "HVAC & Climate Systems" },
  { value: "MASONRY", label: "Stone, Marble & Masonry" },
  { value: "FABRICATION", label: "Structural Glass & Metal Fabrication" },
  { value: "FINISHING", label: "Finishing & Decorative Hardware" },
  { value: "OTHER", label: "Others (Custom Trade)" },
];

export interface CreatedVendorSummary {
  id?: string;
  businessName?: string;
  contactPerson?: string;
  email?: string;
  phone?: string;
  defaultUsername?: string | null;
  defaultPassword?: string | null;
}

interface AdminCreateVendorModalProps {
  isOpen: boolean;
  onClose: () => void;
  onVendorCreated: (createdVendor?: CreatedVendorSummary) => void;
}

export function AdminCreateVendorModal({
  isOpen,
  onClose,
  onVendorCreated,
}: AdminCreateVendorModalProps) {
  const qrInputRef = useRef<HTMLInputElement>(null);
  const [businessName, setBusinessName] = useState("");
  const [contactPerson, setContactPerson] = useState("");
  const [email, setEmail] = useState("");
  const [phone, setPhone] = useState("");
  const [category, setCategory] = useState("CIVIL_WORK");
  const [customCategory, setCustomCategory] = useState("");
  const [location, setLocation] = useState("");

  // Payment details (optional initial setup)
  const [accountHolderName, setAccountHolderName] = useState("");
  const [bankName, setBankName] = useState("");
  const [accountNumber, setAccountNumber] = useState("");
  const [ifscCode, setIfscCode] = useState("");
  const [upiId, setUpiId] = useState("");
  const [qrPhotoPreview, setQrPhotoPreview] = useState<string | null>(null);
  const [qrFileName, setQrFileName] = useState<string | null>(null);

  const [sendInvite, setSendInvite] = useState(true);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [createdCredentials, setCreatedCredentials] = useState<{
    username: string;
    password: string;
    businessName: string;
    inviteSent: boolean;
  } | null>(null);
  const [copiedCredentials, setCopiedCredentials] = useState(false);

  if (!isOpen) return null;

  const resetAndClose = () => {
    setBusinessName("");
    setContactPerson("");
    setEmail("");
    setPhone("");
    setLocation("");
    setAccountHolderName("");
    setBankName("");
    setAccountNumber("");
    setIfscCode("");
    setUpiId("");
    setQrPhotoPreview(null);
    setQrFileName(null);
    setError(null);
    setCreatedCredentials(null);
    setCopiedCredentials(false);
    onClose();
  };

  const handleQrPhotoChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (file) {
      setQrFileName(file.name);
      const reader = new FileReader();
      reader.onload = () => {
        setQrPhotoPreview(reader.result as string);
      };
      reader.readAsDataURL(file);
    }
  };

  const handleRemoveQrPhoto = () => {
    setQrPhotoPreview(null);
    setQrFileName(null);
    if (qrInputRef.current) {
      qrInputRef.current.value = "";
    }
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setError(null);

    if (!businessName.trim() || !contactPerson.trim() || !phone.trim()) {
      setError("Business name, contact person, and phone number are mandatory.");
      return;
    }

    setSubmitting(true);
    try {
      const resolvedCategory =
        category === "OTHER"
          ? (customCategory.trim() || "OTHER")
          : category;

      const cleanEmail = email.trim().toLowerCase();

      // 1. Create vendor record (without GSTIN as requested)
      const res = await apiFetch("/api/vendors", {
        method: "POST",
        body: {
          businessName: businessName.trim(),
          contactPerson: contactPerson.trim(),
          email: cleanEmail || undefined,
          phone: phone.trim(),
          category: resolvedCategory,
          location: location.trim() || undefined,
        },
      });

      if (!res.ok) {
        const errData = await res.json().catch(() => ({}));
        throw new Error(errData.error || `Vendor creation failed (HTTP ${res.status})`);
      }

      const vendor: CreatedVendorSummary = await res.json();

      // 2. If banking details or QR provided, save payment method for vendor
      if (vendor.id && (accountNumber.trim() || upiId.trim() || qrPhotoPreview)) {
        try {
          await apiFetch(`/api/vendor-payment-methods/vendor/${vendor.id}`, {
            method: "PUT",
            body: {
              accountHolderName: accountHolderName.trim() || businessName.trim(),
              bankName: bankName.trim() || undefined,
              accountNumber: accountNumber.trim() || undefined,
              ifscCode: ifscCode.trim() || undefined,
              upiId: upiId.trim() || undefined,
              qrCodeUrl: qrPhotoPreview || undefined,
            },
          });
        } catch {
          // Non-fatal
        }
      }

      // 3. Optionally dispatch vendor invitation (only when email is provided)
      let inviteSent = false;
      if (sendInvite && cleanEmail && vendor.id) {
        try {
          const invRes = await apiFetch(`/api/vendors/${vendor.id}/invite`, {
            method: "POST",
          });
          inviteSent = invRes.ok;
        } catch {
          // Non-fatal
        }
      }

      onVendorCreated(vendor);

      if (vendor.defaultUsername && vendor.defaultPassword) {
        setCreatedCredentials({
          username: vendor.defaultUsername,
          password: vendor.defaultPassword,
          businessName: vendor.businessName || businessName.trim(),
          inviteSent,
        });
      } else {
        resetAndClose();
      }
    } catch (err: unknown) {
      setError(err instanceof Error ? err.message : "Failed to register vendor");
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div
      data-lenis-prevent="true"
      role="dialog"
      aria-modal="true"
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/60 p-4 backdrop-blur-xs"
    >
      <div
        data-lenis-prevent="true"
        className="relative w-full max-w-2xl max-h-[90vh] overflow-y-auto overscroll-contain rounded-sm border border-[#D8D6D0] bg-[#FAF9F5] p-6 sm:p-8 shadow-2xl"
      >
        <button
          onClick={resetAndClose}
          disabled={submitting}
          className="absolute top-5 right-5 p-1 text-[#77736C] hover:text-[#171717] transition-colors"
        >
          <X size={20} />
        </button>

        <div className="border-b border-[#D8D6D0] pb-4">
          <div className="flex items-center gap-2 font-mono text-[10px] uppercase tracking-[0.2em] text-[#A58A64]">
            <UserPlus size={14} /> Trade Partner Registration
          </div>
          <h2 className="mt-1 font-serif text-2xl text-[#171717]">
            Register New Vendor
          </h2>
          <p className="mt-1 font-mono text-xs text-[#77736C]">
            Register a contractor or trade specialist and configure their settlement and portal permissions.
          </p>
        </div>

        {error && (
          <div className="mt-4 flex items-center gap-2 rounded-sm border border-red-300 bg-red-50 p-3 font-mono text-xs text-red-800">
            <AlertCircle size={15} className="shrink-0 text-red-600" />
            <span>{error}</span>
          </div>
        )}

        {createdCredentials ? (
          <div className="mt-5 space-y-4">
            <div className="flex items-start gap-2.5 rounded-sm border border-emerald-300 bg-emerald-50 p-3.5 font-mono text-xs text-emerald-900">
              <CheckCircle2 size={16} className="mt-0.5 shrink-0 text-emerald-600" />
              <div>
                <p className="font-semibold">
                  {createdCredentials.businessName} registered with active vendor portal credentials.
                </p>
                {createdCredentials.inviteSent && (
                  <p className="mt-1 text-[11px] text-emerald-800">
                    Portal invitation email/SMS was also dispatched.
                  </p>
                )}
              </div>
            </div>

            <div className="rounded-sm border border-[#D8D6D0] bg-white p-4 space-y-3">
              <div className="flex items-center gap-2 font-mono text-[10px] uppercase tracking-widest text-[#A58A64]">
                <KeyRound size={13} /> Default Vendor Portal Credentials
              </div>
              <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                <div className="border border-[#EAE8E2] bg-[#FAF9F5] p-3">
                  <p className="font-mono text-[9px] uppercase tracking-widest text-[#8E8A83]">
                    Username
                  </p>
                  <p className="mt-1 font-mono text-sm font-semibold text-[#171717] select-all">
                    {createdCredentials.username}
                  </p>
                </div>
                <div className="border border-[#EAE8E2] bg-[#FAF9F5] p-3">
                  <p className="font-mono text-[9px] uppercase tracking-widest text-[#8E8A83]">
                    Default Password
                  </p>
                  <p className="mt-1 font-mono text-sm font-semibold text-[#171717] select-all">
                    {createdCredentials.password}
                  </p>
                </div>
              </div>
              <p className="font-mono text-[11px] text-[#77736C]">
                The vendor can sign in immediately at /login under the Vendor portal tab, or update their password later.
              </p>
            </div>

            <div className="flex items-center justify-end gap-3 border-t border-[#D8D6D0] pt-4">
              <button
                type="button"
                onClick={() => {
                  navigator.clipboard.writeText(
                    `Vendor Portal Login\nUsername: ${createdCredentials.username}\nPassword: ${createdCredentials.password}`
                  );
                  setCopiedCredentials(true);
                }}
                className="inline-flex items-center gap-1.5 rounded-sm border border-[#D8D6D0] bg-white px-4 py-2 font-mono text-xs uppercase tracking-wider text-[#171717] hover:border-[#A58A64] transition-colors"
              >
                {copiedCredentials ? <Check size={14} className="text-emerald-600" /> : <Copy size={14} />}
                {copiedCredentials ? "Copied" : "Copy Credentials"}
              </button>
              <button
                type="button"
                onClick={resetAndClose}
                className="rounded-sm bg-[#171717] px-6 py-2 font-mono text-xs uppercase tracking-wider text-white hover:bg-[#A58A64] transition-colors"
              >
                Done
              </button>
            </div>
          </div>
        ) : (
        <form onSubmit={handleSubmit} className="mt-6 space-y-4">
          {/* Business Name & Trade Category */}
          <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
            <div>
              <label className="block font-mono text-[10px] uppercase tracking-wider text-[#77736C]">
                Business / Enterprise Name *
              </label>
              <input
                type="text"
                required
                value={businessName}
                onChange={(e) => setBusinessName(e.target.value)}
                placeholder="e.g. Paramount Millwork & Joinery"
                className="mt-1 w-full rounded-sm border border-[#D8D6D0] bg-white px-3 py-2 font-mono text-xs text-[#171717] focus:border-[#A58A64] focus:outline-none"
              />
            </div>
            <div>
              <label className="block font-mono text-[10px] uppercase tracking-wider text-[#77736C]">
                Trade Category *
              </label>
              <select
                value={category}
                onChange={(e) => setCategory(e.target.value)}
                className="mt-1 w-full rounded-sm border border-[#D8D6D0] bg-white px-3 py-2 font-mono text-xs text-[#171717] focus:border-[#A58A64] focus:outline-none"
              >
                {TRADE_CATEGORIES.map((c) => (
                  <option key={c.value} value={c.value}>
                    {c.label}
                  </option>
                ))}
              </select>
              {category === "OTHER" && (
                <input
                  type="text"
                  required
                  placeholder="Specify custom trade discipline (e.g. Glass Inlay, Copper Flashing)..."
                  value={customCategory}
                  onChange={(e) => setCustomCategory(e.target.value)}
                  className="mt-2 w-full rounded-sm border border-[#A58A64] bg-white px-3 py-2 font-mono text-xs text-[#171717] focus:ring-1 focus:ring-[#A58A64] focus:outline-none"
                />
              )}
            </div>
          </div>

          {/* Contact Person & Location */}
          <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
            <div>
              <label className="block font-mono text-[10px] uppercase tracking-wider text-[#77736C]">
                Contact Person Name *
              </label>
              <input
                type="text"
                required
                value={contactPerson}
                onChange={(e) => setContactPerson(e.target.value)}
                placeholder="e.g. Rajesh S. Parmar"
                className="mt-1 w-full rounded-sm border border-[#D8D6D0] bg-white px-3 py-2 font-mono text-xs text-[#171717] focus:border-[#A58A64] focus:outline-none"
              />
            </div>
            <OptionalField
              label={
                <span className="inline-flex items-center gap-1">
                  <MapPin size={12} /> Workshop / Base City (Optional)
                </span>
              }
            >
              <input
                type="text"
                value={location}
                onChange={(e) => setLocation(e.target.value)}
                placeholder="Mumbai, Maharashtra"
                className="w-full rounded-sm border border-[#D8D6D0] bg-white px-3 py-2 font-mono text-xs text-[#171717] focus:border-[#A58A64] focus:outline-none"
              />
            </OptionalField>
          </div>

          {/* Email & Phone (GSTIN / Tax ID removed as requested) */}
          <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
            <div>
              <label className="flex items-center gap-1 font-mono text-[10px] uppercase tracking-wider text-[#77736C]">
                <Mail size={12} /> Email Address (Optional)
              </label>
              <input
                type="email"
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                placeholder="vendor@example.com (leave blank to use default username)"
                className="mt-1 w-full rounded-sm border border-[#D8D6D0] bg-white px-3 py-2 font-mono text-xs text-[#171717] focus:border-[#A58A64] focus:outline-none"
              />
            </div>
            <div>
              <label className="flex items-center gap-1 font-mono text-[10px] uppercase tracking-wider text-[#77736C]">
                <Phone size={12} /> Phone Number *
              </label>
              <input
                type="tel"
                required
                value={phone}
                onChange={(e) => setPhone(e.target.value)}
                placeholder="+91 98200 55443"
                className="mt-1 w-full rounded-sm border border-[#D8D6D0] bg-white px-3 py-2 font-mono text-xs text-[#171717] focus:border-[#A58A64] focus:outline-none"
              />
            </div>
          </div>

          {/* Initial Banking, UPI & Payment QR Section */}
          <div className="rounded-sm border border-[#D8D6D0] bg-white p-4">
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2 font-mono text-[10px] uppercase tracking-wider text-[#A58A64]">
                <CreditCard size={13} /> Direct Settlement & Payment Settings (Optional)
              </div>
              
              {/* Option to Add QR Photo */}
              <button
                type="button"
                onClick={() => qrInputRef.current?.click()}
                className="inline-flex items-center gap-1 font-mono text-[9.5px] uppercase tracking-wider text-[#A58A64] hover:text-[#171717] transition-colors cursor-pointer"
              >
                <QrCode size={13} />
                <span>{qrPhotoPreview ? "Change QR Photo" : "+ Add QR Photo"}</span>
              </button>
              <input
                ref={qrInputRef}
                type="file"
                accept="image/*"
                onChange={handleQrPhotoChange}
                className="hidden"
              />
            </div>

            {/* QR Photo Preview Card */}
            {qrPhotoPreview && (
              <div className="mt-3 flex items-center justify-between rounded-sm border border-[#C6A779]/40 bg-[#FAF8F5] p-3">
                <div className="flex items-center gap-3">
                  <div className="relative h-14 w-14 shrink-0 overflow-hidden rounded-xs border border-[#D8D6D0] bg-white p-1">
                    <img
                      src={qrPhotoPreview}
                      alt="Vendor Payment QR Preview"
                      className="h-full w-full object-contain"
                    />
                  </div>
                  <div>
                    <div className="flex items-center gap-1.5 font-mono text-xs font-semibold text-[#171717]">
                      <QrCode size={13} className="text-[#A58A64]" />
                      <span>{qrFileName || "Vendor Payment QR Code"}</span>
                    </div>
                    <p className="font-mono text-[9px] uppercase tracking-wider text-[#A58A64] mt-0.5">
                      Ready for Direct UPI / Escrow Disbursements
                    </p>
                  </div>
                </div>

                <button
                  type="button"
                  onClick={handleRemoveQrPhoto}
                  className="rounded-xs p-1.5 text-stone-400 hover:text-red-600 hover:bg-red-50 transition-colors"
                  title="Remove QR code"
                >
                  <Trash2 size={15} />
                </button>
              </div>
            )}

            <div className="mt-3 grid grid-cols-1 sm:grid-cols-2 gap-3">
              <div>
                <label className="block font-mono text-[9px] uppercase tracking-wider text-[#77736C]">
                  Account Holder Name
                </label>
                <input
                  type="text"
                  value={accountHolderName}
                  onChange={(e) => setAccountHolderName(e.target.value)}
                  placeholder="Paramount Millwork LLP"
                  className="mt-1 w-full rounded-sm border border-[#E5E2DC] bg-[#FAF9F5] px-3 py-1.5 font-mono text-xs text-[#171717]"
                />
              </div>
              <div>
                <label className="block font-mono text-[9px] uppercase tracking-wider text-[#77736C]">
                  Bank Name
                </label>
                <input
                  type="text"
                  value={bankName}
                  onChange={(e) => setBankName(e.target.value)}
                  placeholder="HDFC Bank"
                  className="mt-1 w-full rounded-sm border border-[#E5E2DC] bg-[#FAF9F5] px-3 py-1.5 font-mono text-xs text-[#171717]"
                />
              </div>
              <div>
                <label className="block font-mono text-[9px] uppercase tracking-wider text-[#77736C]">
                  Account Number
                </label>
                <input
                  type="text"
                  value={accountNumber}
                  onChange={(e) => setAccountNumber(e.target.value)}
                  placeholder="50200012345678"
                  className="mt-1 w-full rounded-sm border border-[#E5E2DC] bg-[#FAF9F5] px-3 py-1.5 font-mono text-xs text-[#171717]"
                />
              </div>
              <div>
                <label className="block font-mono text-[9px] uppercase tracking-wider text-[#77736C]">
                  IFSC Code
                </label>
                <input
                  type="text"
                  value={ifscCode}
                  onChange={(e) => setIfscCode(e.target.value.toUpperCase())}
                  placeholder="HDFC0000123"
                  className="mt-1 w-full rounded-sm border border-[#E5E2DC] bg-[#FAF9F5] px-3 py-1.5 font-mono text-xs text-[#171717]"
                />
              </div>
            </div>
            <div className="mt-3">
              <label className="block font-mono text-[9px] uppercase tracking-wider text-[#77736C]">
                UPI ID (Virtual Payment Address)
              </label>
              <input
                type="text"
                value={upiId}
                onChange={(e) => setUpiId(e.target.value)}
                placeholder="vendor@okhdfcbank"
                className="mt-1 w-full rounded-sm border border-[#E5E2DC] bg-[#FAF9F5] px-3 py-1.5 font-mono text-xs text-[#171717]"
              />
            </div>
          </div>

          {/* Default Account Notice + Instant Portal Invitation */}
          <div className="rounded-sm border border-[#D8D6D0] bg-white p-3 space-y-2.5">
            <div className="flex items-start gap-2 border-b border-[#EAE8E2] pb-2.5">
              <KeyRound size={14} className="mt-0.5 shrink-0 text-[#A58A64]" />
              <p className="font-mono text-[11px] text-[#55514A]">
                A default vendor username (derived from email, or from business name if email is omitted) and password (<span className="font-semibold text-[#171717]">Password123!</span>) are automatically provisioned on registration.
              </p>
            </div>
            <label className={`flex items-center gap-2 ${email.trim() ? "cursor-pointer" : "opacity-60 cursor-not-allowed"}`}>
              <input
                type="checkbox"
                checked={sendInvite && Boolean(email.trim())}
                disabled={!email.trim()}
                onChange={(e) => setSendInvite(e.target.checked)}
                className="rounded border-[#D8D6D0] text-[#A58A64] focus:ring-[#A58A64]"
              />
              <span className="font-mono text-xs font-semibold text-[#171717]">
                Dispatch Secure Vendor Portal Invitation Immediately
              </span>
            </label>
            <p className="ml-5 font-mono text-[11px] text-[#77736C]">
              {email.trim()
                ? "Generates an onboarding token and delivers invitation credentials for vendor bill submissions and payment tracking."
                : "Email is blank — invitation email is skipped and the vendor can sign in immediately using the generated default username."}
            </p>
          </div>

          {/* Form Actions */}
          <div className="mt-6 flex items-center justify-end gap-3 border-t border-[#D8D6D0] pt-4">
            <button
              type="button"
              onClick={resetAndClose}
              disabled={submitting}
              className="rounded-sm border border-[#D8D6D0] px-4 py-2 font-mono text-xs uppercase tracking-wider text-[#77736C] hover:bg-[#FAF9F5] transition-colors"
            >
              Cancel
            </button>
            <button
              type="submit"
              disabled={submitting}
              className="inline-flex items-center gap-2 rounded-sm bg-[#171717] px-6 py-2 font-mono text-xs uppercase tracking-wider text-white hover:bg-[#A58A64] disabled:opacity-50 transition-colors shadow-xs"
            >
              <UserPlus size={14} />
              {submitting ? "Registering Vendor..." : "Register Vendor"}
            </button>
          </div>
        </form>
        )}
      </div>
    </div>
  );
}
