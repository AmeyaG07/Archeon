import { apiFetch } from "@/lib/api";

/**
 * Fetches an authenticated binary file endpoint and triggers a browser download.
 */
export async function downloadApiFile(path: string, fallbackFilename: string): Promise<string> {
  const res = await apiFetch(path);
  if (!res.ok) {
    let errMsg = `Export failed (HTTP ${res.status})`;
    try {
      const body = await res.json();
      if (body?.error || body?.message) {
        errMsg = body.error || body.message;
      }
    } catch {
      // Response wasn't JSON
    }
    throw new Error(errMsg);
  }

  const disposition = res.headers.get("Content-Disposition") || "";
  const match = disposition.match(/filename="?([^";\n]+)"?/i);
  const filename = match?.[1]?.trim() || fallbackFilename;

  const blob = await res.blob();
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = filename;
  document.body.appendChild(link);
  link.click();
  document.body.removeChild(link);
  setTimeout(() => URL.revokeObjectURL(url), 1000);
  return filename;
}
