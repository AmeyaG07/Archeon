package com.webui.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.webui.backend.storage.DocumentStorageService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.*;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Set;

@Slf4j
@Service
public class WhatsAppMediaService {

    @Value("${app.whatsapp.access-token:}")
    private String accessToken;

    @Value("${app.storage.max-file-size-mb:25}")
    private long maxFileSizeMb = 25;

    private Long maxFileSizeBytesOverride;

    public void setMaxFileSizeBytesOverride(Long maxFileSizeBytesOverride) {
        this.maxFileSizeBytesOverride = maxFileSizeBytesOverride;
    }

    protected long getEffectiveMaxBytes() {
        return maxFileSizeBytesOverride != null ? maxFileSizeBytesOverride : maxFileSizeMb * 1024 * 1024;
    }

    @Autowired(required = false)
    private DocumentStorageService documentStorageService;

    @Autowired
    private ObjectMapper objectMapper;

    public static final Set<String> ALLOWED_MIME_TYPES = Set.of(
            "image/jpeg",
            "image/png",
            "image/webp",
            "application/pdf"
    );

    public static final Set<String> ALLOWED_DOMAINS = Set.of(
            "lookaside.fbsbx.com",
            "facebook.com",
            "fbcdn.net"
    );

    private final HttpClient httpClient;

    public WhatsAppMediaService() {
        // Strict Security: NEVER follow redirects automatically without validating redirect destination and credentials
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public WhatsAppMediaService(DocumentStorageService documentStorageService, ObjectMapper objectMapper, String accessToken) {
        this();
        this.documentStorageService = documentStorageService;
        this.objectMapper = objectMapper;
        this.accessToken = accessToken;
    }

    public void setAccessToken(String accessToken) {
        this.accessToken = accessToken;
    }

    public void setDocumentStorageService(DocumentStorageService documentStorageService) {
        this.documentStorageService = documentStorageService;
    }

    public void setObjectMapper(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * Requirement 1, 2, 3: Securely download incoming media evidence from Meta, validate magic bytes,
     * enforce streaming size bounds, verify SHA-256 integrity, and store in private object storage.
     */
    public String downloadAndStoreMedia(String mediaId, String expectedMimeType, String caption) {
        if (mediaId == null || mediaId.isBlank()) {
            throw new IllegalArgumentException("Media ID cannot be null or blank");
        }
        String cleanMediaId = mediaId.trim();
        if (!cleanMediaId.matches("[A-Za-z0-9._-]+") || cleanMediaId.contains("..")) {
            throw new SecurityException("Invalid WhatsApp media ID format");
        }

        String extension = resolveExtension(expectedMimeType);
        String storageKey = "whatsapp-evidence/" + cleanMediaId + extension;

        // Idempotency: Avoid duplicate storage writes if already retrieved
        if (documentStorageService != null && documentStorageService.fileExists(storageKey)) {
            log.info("Media already stored in private storage for mediaId: {}, skipping duplicate download.", cleanMediaId);
            return storageKey;
        }

        if (accessToken == null || accessToken.isBlank()) {
            log.info("WhatsApp access token is not configured. Media download deferred for mediaId: {}", cleanMediaId);
            return storageKey;
        }

        if (documentStorageService == null) {
            log.warn("DocumentStorageService is not available; cannot store WhatsApp media: {}", cleanMediaId);
            return null;
        }

        Path tempFile = null;
        try {
            // Step 1: Query Meta Graph API for media download URL
            String graphUrl = "https://graph.facebook.com/v21.0/" + cleanMediaId;
            URI graphUri = URI.create(graphUrl);
            validateMetaDownloadUri(graphUri);

            HttpRequest metaRequest = HttpRequest.newBuilder()
                    .uri(graphUri)
                    .header("Authorization", "Bearer " + accessToken)
                    .timeout(Duration.ofSeconds(15))
                    .GET()
                    .build();

            HttpResponse<String> metaResponse = executeWithValidatedRedirects(metaRequest, graphUri, accessToken, 3);
            if (metaResponse.statusCode() != 200) {
                log.warn("Failed to retrieve media metadata from Meta for mediaId {}: HTTP {}",
                        cleanMediaId, metaResponse.statusCode());
                return null;
            }

            JsonNode metaJson = objectMapper.readTree(metaResponse.body());
            String downloadUrl = metaJson.path("url").asText(null);
            String verifiedMimeType = metaJson.path("mime_type").asText(expectedMimeType);
            String expectedSha256 = metaJson.path("sha256").asText(null);

            if (downloadUrl == null || downloadUrl.isBlank()) {
                log.warn("Meta media metadata missing download URL for mediaId {}", cleanMediaId);
                return null;
            }

            // Step 2: Validate download URL against SSRF and private-network access
            URI downloadUri = URI.create(downloadUrl);
            validateMetaDownloadUri(downloadUri);

            // Step 3: MIME Type format declaration check
            if (verifiedMimeType != null && !verifiedMimeType.isBlank() && !isPermittedMimeType(verifiedMimeType)) {
                log.warn("Rejected incoming WhatsApp media with prohibited MIME type: {}", verifiedMimeType);
                throw new SecurityException("Prohibited MIME type for WhatsApp media attachment: " + verifiedMimeType);
            }

            // Step 4: Stream download to a temporary file while enforcing max bytes and computing SHA-256
            tempFile = Files.createTempFile("wa_media_" + cleanMediaId, ".tmp");
            long maxBytes = getEffectiveMaxBytes();

            HttpRequest binaryRequest = HttpRequest.newBuilder()
                    .uri(downloadUri)
                    .header("Authorization", "Bearer " + accessToken)
                    .timeout(Duration.ofSeconds(30))
                    .GET()
                    .build();

            HttpResponse<InputStream> binaryResponse = executeStreamWithValidatedRedirects(binaryRequest, downloadUri, accessToken, 3);
            if (binaryResponse.statusCode() != 200) {
                log.warn("Failed to download media binary from Meta for mediaId {}: HTTP {}",
                        cleanMediaId, binaryResponse.statusCode());
                return null;
            }

            MessageDigest sha256Digest = MessageDigest.getInstance("SHA-256");
            long totalBytesRead = 0;
            byte[] magicHeader = new byte[16];
            int headerBytesRead = 0;

            try (InputStream netStream = binaryResponse.body();
                 DigestInputStream digestStream = new DigestInputStream(netStream, sha256Digest);
                 OutputStream fileOut = Files.newOutputStream(tempFile)) {

                byte[] buffer = new byte[8192];
                int read;
                while ((read = digestStream.read(buffer)) != -1) {
                    totalBytesRead += read;
                    if (totalBytesRead > maxBytes) {
                        throw new IllegalArgumentException("WhatsApp media exceeds maximum permitted size limit (" + maxBytes + " bytes)");
                    }

                    // Capture first 16 bytes for magic-bytes file signature validation
                    if (headerBytesRead < magicHeader.length) {
                        int needed = Math.min(read, magicHeader.length - headerBytesRead);
                        System.arraycopy(buffer, 0, magicHeader, headerBytesRead, needed);
                        headerBytesRead += needed;
                    }

                    fileOut.write(buffer, 0, read);
                }
            }

            if (totalBytesRead == 0) {
                throw new IllegalArgumentException("Downloaded WhatsApp media is empty (0 bytes)");
            }

            // Step 5: Magic Bytes Validation against actual binary signatures & declared MIME consistency
            String detectedMimeType = detectMimeTypeFromMagicBytes(magicHeader, headerBytesRead);
            if (detectedMimeType == null) {
                throw new SecurityException("File signature (magic bytes) does not match permitted evidence formats (JPEG, PNG, WebP, PDF)");
            }
            if (verifiedMimeType != null && !verifiedMimeType.isBlank()) {
                String normalizedDeclared = verifiedMimeType.toLowerCase().split(";")[0].trim();
                if (!normalizedDeclared.equals(detectedMimeType)) {
                    throw new SecurityException("MIME type mismatch: declared '" + normalizedDeclared +
                            "' does not match detected file signature '" + detectedMimeType + "'");
                }
            }

            // Step 6: Verify SHA-256 integrity against Meta's provided checksum (if present)
            String computedSha256 = HexFormat.of().formatHex(sha256Digest.digest());
            if (expectedSha256 != null && !expectedSha256.isBlank()) {
                if (!expectedSha256.equalsIgnoreCase(computedSha256)) {
                    throw new SecurityException("SHA-256 integrity verification failed for media " + cleanMediaId +
                            ": expected " + expectedSha256 + " but computed " + computedSha256);
                }
            }

            // Update storageKey extension if detected MIME type is more specific
            String correctExtension = resolveExtension(detectedMimeType);
            String finalStorageKey = "whatsapp-evidence/" + cleanMediaId + correctExtension;

            // Step 7: Store file stream into the private object storage subsystem
            try (InputStream is = Files.newInputStream(tempFile)) {
                documentStorageService.storeFile(is, totalBytesRead, detectedMimeType, finalStorageKey);
                log.info("Stored validated WhatsApp media in private storage: key={}, size={} bytes, sha256={}",
                        finalStorageKey, totalBytesRead, computedSha256);
            }

            return finalStorageKey;

        } catch (SecurityException | IllegalArgumentException e) {
            log.error("Security/Validation rejection for WhatsApp media {}: {}", cleanMediaId, e.getMessage());
            throw e;
        } catch (Exception e) {
            log.warn("Failed to download or store WhatsApp media for mediaId {}: {}", cleanMediaId, e.getMessage());
            return null;
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (Exception ignored) {}
            }
        }
    }

    /**
     * Executes an HTTP request with manual validation of redirect destinations.
     * Prevents SSRF and ensures Meta access tokens are never forwarded to untrusted hosts.
     */
    private HttpResponse<String> executeWithValidatedRedirects(
            HttpRequest request, URI currentUri, String bearerToken, int maxRedirects) throws Exception {

        URI uri = currentUri;
        HttpRequest currentRequest = request;

        for (int hop = 0; hop <= maxRedirects; hop++) {
            HttpResponse<String> response = sendStringRequest(currentRequest);
            int code = response.statusCode();

            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = response.headers().firstValue("Location").orElse(null);
                if (location == null || location.isBlank()) {
                    throw new SecurityException("Redirect response missing Location header");
                }

                URI nextUri = uri.resolve(location);
                // Strict SSRF guard: Validate target redirect destination
                validateMetaDownloadUri(nextUri);

                HttpRequest.Builder nextReqBuilder = HttpRequest.newBuilder()
                        .uri(nextUri)
                        .timeout(Duration.ofSeconds(15))
                        .GET();

                // Only forward Meta Authorization header if the redirect target is an approved Meta domain
                if (isTrustedMetaHost(nextUri.getHost())) {
                    nextReqBuilder.header("Authorization", "Bearer " + bearerToken);
                }

                currentRequest = nextReqBuilder.build();
                uri = nextUri;
            } else {
                return response;
            }
        }

        throw new SecurityException("Exceeded maximum redirect hops while communicating with Meta");
    }

    /**
     * Streams HTTP response with manual validation of redirect destinations.
     */
    private HttpResponse<InputStream> executeStreamWithValidatedRedirects(
            HttpRequest request, URI currentUri, String bearerToken, int maxRedirects) throws Exception {

        URI uri = currentUri;
        HttpRequest currentRequest = request;

        for (int hop = 0; hop <= maxRedirects; hop++) {
            HttpResponse<InputStream> response = sendStreamRequest(currentRequest);
            int code = response.statusCode();

            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                // Close discarded stream
                try {
                    if (response.body() != null) response.body().close();
                } catch (Exception ignored) {}

                String location = response.headers().firstValue("Location").orElse(null);
                if (location == null || location.isBlank()) {
                    throw new SecurityException("Redirect response missing Location header");
                }

                URI nextUri = uri.resolve(location);
                validateMetaDownloadUri(nextUri);

                HttpRequest.Builder nextReqBuilder = HttpRequest.newBuilder()
                        .uri(nextUri)
                        .timeout(Duration.ofSeconds(30))
                        .GET();

                if (isTrustedMetaHost(nextUri.getHost())) {
                    nextReqBuilder.header("Authorization", "Bearer " + bearerToken);
                }

                currentRequest = nextReqBuilder.build();
                uri = nextUri;
            } else {
                return response;
            }
        }

        throw new SecurityException("Exceeded maximum redirect hops while downloading media from Meta");
    }

    protected HttpResponse<String> sendStringRequest(HttpRequest request) throws IOException, InterruptedException {
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    protected HttpResponse<InputStream> sendStreamRequest(HttpRequest request) throws IOException, InterruptedException {
        return httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
    }

    /**
     * Strict SSRF guard: Validates scheme, domain allowlist, and disallows private/loopback/metadata IP ranges.
     */
    public void validateMetaDownloadUrl(String url) {
        if (url == null || url.isBlank()) {
            throw new SecurityException("Download URL cannot be null or blank");
        }
        validateMetaDownloadUri(URI.create(url.trim()));
    }

    public void validateMetaDownloadUri(URI uri) {
        if (uri == null) {
            throw new SecurityException("URI cannot be null");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw new SecurityException("Insecure download protocol: " + uri.getScheme() + "; HTTPS is strictly required.");
        }
        if (uri.getUserInfo() != null) {
            throw new SecurityException("SSRF Guard: Credentials/userinfo in download URI are prohibited");
        }
        int port = uri.getPort();
        if (port != -1 && port != 443) {
            throw new SecurityException("SSRF Guard: Non-HTTPS port " + port + " is prohibited");
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new SecurityException("Missing host in media download URL");
        }

        String lowerHost = host.toLowerCase().trim();

        // 1. Strict Domain Allowlist
        if (!isTrustedMetaHost(lowerHost)) {
            throw new SecurityException("SSRF Guard: Untrusted host '" + host + "'. Only Meta domains are permitted.");
        }

        // 2. DNS Resolution & Private IP / Cloud Metadata Prevention
        try {
            InetAddress[] addresses = resolveHostAddresses(lowerHost);
            for (InetAddress addr : addresses) {
                if (addr.isLoopbackAddress() ||
                    addr.isSiteLocalAddress() ||
                    addr.isLinkLocalAddress() ||
                    addr.isAnyLocalAddress() ||
                    addr.isMulticastAddress() ||
                    isCloudMetadataOrInternalAddress(addr)) {
                    throw new SecurityException("SSRF Guard: Host '" + host + "' resolves to prohibited network address: " + addr.getHostAddress());
                }
            }
        } catch (UnknownHostException e) {
            throw new SecurityException("SSRF Guard: Unable to resolve host '" + host + "': " + e.getMessage());
        }
    }

    protected InetAddress[] resolveHostAddresses(String host) throws UnknownHostException {
        return InetAddress.getAllByName(host);
    }

    public boolean isTrustedMetaHost(String host) {
        if (host == null) return false;
        String lowerHost = host.toLowerCase().trim();
        return ALLOWED_DOMAINS.stream().anyMatch(allowed ->
                lowerHost.equals(allowed) || lowerHost.endsWith("." + allowed)
        );
    }

    private boolean isCloudMetadataOrInternalAddress(InetAddress addr) {
        byte[] ip = addr.getAddress();
        if (ip.length == 4) {
            int b0 = ip[0] & 0xFF;
            int b1 = ip[1] & 0xFF;
            // 169.254.0.0/16 (Link-local / Cloud metadata endpoint 169.254.169.254) or 0.0.0.0/8
            return (b0 == 169 && b1 == 254) || b0 == 0;
        }
        if (ip.length == 16) {
            // IPv6 Unique Local Address fc00::/7
            return (ip[0] & 0xFE) == 0xFC;
        }
        return false;
    }

    /**
     * Inspects magic bytes (first 4-16 bytes of binary content) to verify actual file format.
     */
    public static String detectMimeTypeFromMagicBytes(byte[] header, int length) {
        if (header == null || length < 4) {
            return null;
        }

        // JPEG: FF D8 FF
        if (length >= 3 &&
            (header[0] & 0xFF) == 0xFF &&
            (header[1] & 0xFF) == 0xD8 &&
            (header[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }

        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if (length >= 8 &&
            (header[0] & 0xFF) == 0x89 &&
            (header[1] & 0xFF) == 0x50 &&
            (header[2] & 0xFF) == 0x4E &&
            (header[3] & 0xFF) == 0x47 &&
            (header[4] & 0xFF) == 0x0D &&
            (header[5] & 0xFF) == 0x0A &&
            (header[6] & 0xFF) == 0x1A &&
            (header[7] & 0xFF) == 0x0A) {
            return "image/png";
        }

        // PDF: %PDF (25 50 44 46)
        if (length >= 4 &&
            (header[0] & 0xFF) == 0x25 &&
            (header[1] & 0xFF) == 0x50 &&
            (header[2] & 0xFF) == 0x44 &&
            (header[3] & 0xFF) == 0x46) {
            return "application/pdf";
        }

        // WebP: RIFF (52 49 46 46) .... WEBP (57 45 42 50 at offset 8)
        if (length >= 12 &&
            (header[0] & 0xFF) == 0x52 &&
            (header[1] & 0xFF) == 0x49 &&
            (header[2] & 0xFF) == 0x46 &&
            (header[3] & 0xFF) == 0x46 &&
            (header[8] & 0xFF) == 0x57 &&
            (header[9] & 0xFF) == 0x45 &&
            (header[10] & 0xFF) == 0x42 &&
            (header[11] & 0xFF) == 0x50) {
            return "image/webp";
        }

        return null;
    }

    public boolean isPermittedMimeType(String mimeType) {
        if (mimeType == null) return false;
        String normalized = mimeType.toLowerCase().split(";")[0].trim();
        return ALLOWED_MIME_TYPES.contains(normalized);
    }

    public static String resolveExtension(String mimeType) {
        if (mimeType == null) return ".bin";
        return switch (mimeType.toLowerCase().split(";")[0].trim()) {
            case "image/jpeg" -> ".jpg";
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            case "application/pdf" -> ".pdf";
            default -> ".bin";
        };
    }
}
