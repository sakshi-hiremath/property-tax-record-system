package com.propertytax;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/**
 * Embedded Java HTTP Server serving the multi-page web UI and JDBC-backed REST API.
 */
public class AppServer {
    private static final Path WEB_ROOT = Paths.get("web").toAbsolutePath().normalize();
    private static final Path UPLOAD_ROOT = Paths.get("uploads").toAbsolutePath().normalize();
    private static final Map<String, Map<String, Object>> SESSIONS = new ConcurrentHashMap<>();

    private static final List<String> ALLOWED_EXTENSIONS = List.of(".pdf", ".png", ".jpg", ".jpeg", ".webp", ".docx");
    private static final List<String> BLOCKED_KEYWORDS = List.of(
            "resume", "cv", "biodata", "curriculum", "homework", "assignment",
            "syllabus", "song", "music", "movie", "video", "game", "meme", "wallpaper",
            "selfie", "snapchat", "instagram", "avatar"
    );
    private static final List<String> PROPERTY_KEYWORDS = List.of(
            "deed", "sale", "tax", "property", "parcel", "tx-", "tx_", "assessment", "receipt",
            "aadhar", "aadhaar", "pan_card", "pancard", "passport", "owner_id", "id_proof",
            "voter_id", "survey", "lease", "title", "registry", "mutation", "khata",
            "noc", "solar", "rebate", "blueprint", "floorplan", "site_plan", "permit",
            "ownership", "bill", "statement", "encumbrance", "certificate", "agreement",
            "land", "house", "plot", "flat"
    );

    public static void main(String[] args) throws Exception {
        Files.createDirectories(UPLOAD_ROOT);
        DatabaseManager db = new DatabaseManager("config/db.properties");
        System.out.println("Connecting to MySQL and initializing Property Tax Record System...");
        db.initializeDatabase();
        PropertyTaxDAO dao = new PropertyTaxDAO(db);
        ChatAssistant chat = new ChatAssistant(dao);

        int port = db.getServerPort();
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.setExecutor(Executors.newFixedThreadPool(8));

        server.createContext("/api/health", ex -> sendJson(ex, 200, Map.of("status", "ok", "database", "MySQL + JDBC")));
        server.createContext("/api/auth", ex -> handleAuth(ex, dao));
        server.createContext("/api/chat", ex -> handleChat(ex, chat));
        server.createContext("/api/dashboard", ex -> handleDashboard(ex, dao));
        server.createContext("/api/properties", ex -> handleProperties(ex, dao));
        server.createContext("/api/payments", ex -> handlePayments(ex, dao));
        server.createContext("/api/documents", ex -> handleDocuments(ex, dao));
        server.createContext("/api/analytics", ex -> handleAnalytics(ex, dao));
        server.createContext("/api/audit-logs", ex -> handleAuditLogs(ex, dao));
        server.createContext("/", AppServer::handleStatic);

        server.start();
        System.out.println("====================================================");
        System.out.println("Property Tax Record System is LIVE!");
        System.out.println("Open in browser: http://localhost:" + port);
        System.out.println("====================================================");
    }

    private static void handleChat(HttpExchange ex, ChatAssistant chat) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendError(ex, 405, "Method not allowed");
            return;
        }
        try {
            Map<String, String> body = JsonUtil.parseFlatObject(readBody(ex));
            sendJson(ex, 200, chat.reply(body.get("message")));
        } catch (SQLException e) {
            sendError(ex, 500, "Database error: " + e.getMessage());
        }
    }

    private static void handleAuth(HttpExchange ex, PropertyTaxDAO dao) throws IOException {
        String method = ex.getRequestMethod().toUpperCase();
        String path = ex.getRequestURI().getPath();
        try {
            if ("POST".equals(method) && "/api/auth/login".equals(path)) {
                Map<String, String> body = JsonUtil.parseFlatObject(readBody(ex));
                Map<String, Object> user = dao.authenticateUser(body.get("email"), body.get("password"));
                if (user == null) {
                    sendError(ex, 401, "Invalid email or password");
                    return;
                }
                String token = UUID.randomUUID().toString();
                SESSIONS.put(token, user);
                ex.getResponseHeaders().add("Set-Cookie", "PROPTAX_SESSION=" + token + "; Path=/; HttpOnly; SameSite=Lax");
                sendJson(ex, 200, user);
            } else if ("POST".equals(method) && "/api/auth/register".equals(path)) {
                Map<String, String> body = JsonUtil.parseFlatObject(readBody(ex));
                Map<String, Object> user = dao.registerUser(
                        body.get("fullName"),
                        body.get("email"),
                        body.get("password"),
                        body.get("role")
                );
                String token = UUID.randomUUID().toString();
                SESSIONS.put(token, user);
                ex.getResponseHeaders().add("Set-Cookie", "PROPTAX_SESSION=" + token + "; Path=/; HttpOnly; SameSite=Lax");
                sendJson(ex, 201, user);
            } else if ("POST".equals(method) && "/api/auth/logout".equals(path)) {
                String token = getSessionToken(ex);
                if (token != null) SESSIONS.remove(token);
                ex.getResponseHeaders().add("Set-Cookie", "PROPTAX_SESSION=; Path=/; Max-Age=0; HttpOnly");
                sendJson(ex, 200, Map.of("loggedOut", true));
            } else if ("GET".equals(method) && "/api/auth/me".equals(path)) {
                String token = getSessionToken(ex);
                Map<String, Object> user = (token != null) ? SESSIONS.get(token) : null;
                if (user == null) {
                    sendError(ex, 401, "Not signed in");
                } else {
                    sendJson(ex, 200, user);
                }
            } else {
                sendError(ex, 405, "Method not allowed");
            }
        } catch (IllegalArgumentException e) {
            sendError(ex, 400, e.getMessage());
        } catch (SQLException e) {
            sendError(ex, 500, "Database error: " + e.getMessage());
        }
    }

    private static Map<String, Object> getCurrentUser(HttpExchange ex) {
        String token = getSessionToken(ex);
        return (token != null) ? SESSIONS.get(token) : null;
    }

    private static boolean isOwnerRole(Map<String, Object> user) {
        return user != null && "Property Owner".equalsIgnoreCase(String.valueOf(user.get("role")));
    }

    private static boolean ownsProperty(Map<String, Object> user, Map<String, Object> prop) {
        if (user == null || prop == null) return false;
        String uName = String.valueOf(user.get("fullName")).trim().toLowerCase(Locale.ROOT);
        String uEmail = String.valueOf(user.get("email")).trim().toLowerCase(Locale.ROOT);
        String pOwner = String.valueOf(prop.get("ownerName")).trim().toLowerCase(Locale.ROOT);
        String pContact = String.valueOf(prop.get("ownerContact")).trim().toLowerCase(Locale.ROOT);
        return (!uName.isEmpty() && uName.equals(pOwner)) || (!uEmail.isEmpty() && uEmail.equals(pContact));
    }

    private static String getSessionToken(HttpExchange ex) {
        List<String> cookies = ex.getRequestHeaders().get("Cookie");
        if (cookies == null) return null;
        for (String header : cookies) {
            for (String part : header.split(";")) {
                String trimmed = part.trim();
                if (trimmed.startsWith("PROPTAX_SESSION=")) {
                    return trimmed.substring("PROPTAX_SESSION=".length());
                }
            }
        }
        return null;
    }

    private static void handleDashboard(HttpExchange ex, PropertyTaxDAO dao) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            sendError(ex, 405, "Method not allowed");
            return;
        }
        try {
            sendJson(ex, 200, dao.getDashboardStats());
        } catch (SQLException e) {
            sendError(ex, 500, "Database error: " + e.getMessage());
        }
    }

    private static void handleProperties(HttpExchange ex, PropertyTaxDAO dao) throws IOException {
        String method = ex.getRequestMethod().toUpperCase();
        String path = ex.getRequestURI().getPath();
        Map<String, String> query = parseQuery(ex.getRequestURI().getRawQuery());
        Map<String, Object> user = getCurrentUser(ex);

        try {
            if ("GET".equals(method)) {
                String idStr = extractTrailingId(path, "/api/properties");
                if (idStr != null) {
                    Map<String, Object> prop = dao.getPropertyById(Integer.parseInt(idStr));
                    if (prop == null) {
                        sendError(ex, 404, "Property not found");
                    } else if (isOwnerRole(user) && !ownsProperty(user, prop)) {
                        sendError(ex, 403, "Access denied to this property");
                    } else {
                        sendJson(ex, 200, prop);
                    }
                } else {
                    List<Map<String, Object>> props = dao.listProperties(
                            query.get("search"),
                            query.get("status"),
                            query.get("type"),
                            query.get("ward")
                    );
                    if (isOwnerRole(user)) {
                        props = props.stream().filter(p -> ownsProperty(user, p)).toList();
                    }
                    sendJson(ex, 200, props);
                }
            } else if ("POST".equals(method)) {
                Map<String, String> body = JsonUtil.parseFlatObject(readBody(ex));
                if (isOwnerRole(user)) {
                    body.put("status", "Pending");
                }
                sendJson(ex, 201, dao.createProperty(body));
            } else if ("PUT".equals(method)) {
                String idStr = extractTrailingId(path, "/api/properties");
                if (idStr == null) {
                    sendError(ex, 400, "Property ID required");
                    return;
                }
                int propId = Integer.parseInt(idStr);
                Map<String, Object> existing = dao.getPropertyById(propId);
                if (existing == null) {
                    sendError(ex, 404, "Property not found");
                    return;
                }
                if (isOwnerRole(user) && !ownsProperty(user, existing)) {
                    sendError(ex, 403, "You can only edit your own properties");
                    return;
                }
                Map<String, String> body = JsonUtil.parseFlatObject(readBody(ex));
                if (isOwnerRole(user)) {
                    body.put("status", String.valueOf(existing.get("status")));
                }
                Map<String, Object> updated = dao.updateProperty(propId, body);
                sendJson(ex, 200, updated);
            } else if ("DELETE".equals(method)) {
                String idStr = extractTrailingId(path, "/api/properties");
                if (idStr == null) {
                    sendError(ex, 400, "Property ID required");
                    return;
                }
                int propId = Integer.parseInt(idStr);
                if (isOwnerRole(user)) {
                    Map<String, Object> existing = dao.getPropertyById(propId);
                    if (existing != null && !ownsProperty(user, existing)) {
                        sendError(ex, 403, "You can only delete your own properties");
                        return;
                    }
                }
                boolean deleted = dao.deleteProperty(propId);
                if (!deleted) sendError(ex, 404, "Property not found");
                else sendJson(ex, 200, Map.of("deleted", true));
            } else {
                sendError(ex, 405, "Method not allowed");
            }
        } catch (IllegalArgumentException e) {
            sendError(ex, 400, e.getMessage());
        } catch (SQLException e) {
            sendError(ex, 500, "Database error: " + e.getMessage());
        }
    }

    private static void handlePayments(HttpExchange ex, PropertyTaxDAO dao) throws IOException {
        String method = ex.getRequestMethod().toUpperCase();
        Map<String, Object> user = getCurrentUser(ex);
        try {
            if ("GET".equals(method)) {
                List<Map<String, Object>> payments = dao.listPayments();
                if (isOwnerRole(user)) {
                    String uName = String.valueOf(user.get("fullName")).trim().toLowerCase(Locale.ROOT);
                    payments = payments.stream()
                            .filter(pay -> uName.equals(String.valueOf(pay.get("ownerName")).trim().toLowerCase(Locale.ROOT)))
                            .toList();
                }
                sendJson(ex, 200, payments);
            } else if ("POST".equals(method)) {
                if (user == null || !"Tax Officer".equalsIgnoreCase(String.valueOf(user.get("role")))) {
                    sendError(ex, 403, "Only authorized Tax Officers can collect payments and issue official receipts.");
                    return;
                }
                Map<String, String> body = JsonUtil.parseFlatObject(readBody(ex));
                int propertyId = Integer.parseInt(body.getOrDefault("propertyId", "0"));
                Map<String, Object> receipt = dao.recordPayment(
                        propertyId,
                        body.get("paymentMethod"),
                        body.get("paidBy"),
                        body.get("notes")
                );
                sendJson(ex, 201, receipt);
            } else {
                sendError(ex, 405, "Method not allowed");
            }
        } catch (IllegalArgumentException e) {
            sendError(ex, 400, e.getMessage());
        } catch (SQLException e) {
            sendError(ex, 500, "Database error: " + e.getMessage());
        }
    }

    private static void handleDocuments(HttpExchange ex, PropertyTaxDAO dao) throws IOException {
        String method = ex.getRequestMethod().toUpperCase();
        String path = ex.getRequestURI().getPath();
        Map<String, String> query = parseQuery(ex.getRequestURI().getRawQuery());

        try {
            if ("GET".equals(method) && path.startsWith("/api/documents/download/")) {
                String idStr = extractTrailingId(path, "/api/documents/download");
                if (idStr == null) {
                    sendError(ex, 400, "Document ID required");
                    return;
                }
                Map<String, Object> doc = dao.getDocumentById(Integer.parseInt(idStr));
                if (doc == null) {
                    sendError(ex, 404, "Document not found");
                    return;
                }
                Path filePath = UPLOAD_ROOT.resolve(String.valueOf(doc.get("storedName"))).normalize();
                if (!filePath.startsWith(UPLOAD_ROOT) || !Files.exists(filePath)) {
                    sendError(ex, 404, "Stored file missing on disk");
                    return;
                }
                byte[] bytes = Files.readAllBytes(filePath);
                Headers h = ex.getResponseHeaders();
                h.set("Content-Type", "application/octet-stream");
                h.set("Content-Disposition", "attachment; filename=\"" + doc.get("fileName") + "\"");
                ex.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(bytes);
                }
            } else if ("GET".equals(method)) {
                Integer propId = query.containsKey("propertyId") && !query.get("propertyId").isBlank()
                        ? Integer.parseInt(query.get("propertyId")) : null;
                sendJson(ex, 200, dao.listDocuments(propId));
            } else if ("POST".equals(method) && "/api/documents/upload".equals(path)) {
                Headers reqHeaders = ex.getRequestHeaders();
                String propIdHeader = reqHeaders.getFirst("X-Property-Id");
                String rawFileName = reqHeaders.getFirst("X-File-Name");
                String category = reqHeaders.getFirst("X-Doc-Category");
                if (propIdHeader == null || rawFileName == null) {
                    sendError(ex, 400, "Missing X-Property-Id or X-File-Name header");
                    return;
                }
                int propertyId = Integer.parseInt(propIdHeader.trim());
                String decodedName = URLDecoder.decode(rawFileName, StandardCharsets.UTF_8);
                String safeName = Paths.get(decodedName).getFileName().toString().replaceAll("[^a-zA-Z0-9._-]", "_");
                String storedName = UUID.randomUUID().toString().substring(0, 8) + "_" + safeName;
                byte[] data = ex.getRequestBody().readAllBytes();
                if (data.length == 0) {
                    sendError(ex, 400, "Empty file uploaded");
                    return;
                }
                if (data.length > 10 * 1024 * 1024) {
                    sendError(ex, 400, "File exceeds 10 MB limit");
                    return;
                }
                boolean userConfirmed = "true".equalsIgnoreCase(reqHeaders.getFirst("X-Verified-Property-Doc"));
                String validationError = validatePropertyDocument(safeName, data, userConfirmed);
                if (validationError != null) {
                    sendError(ex, 400, validationError);
                    return;
                }
                Files.write(UPLOAD_ROOT.resolve(storedName), data);
                String docCat = (category == null || category.isBlank()) ? "Property Deed" : category.trim();
                Map<String, Object> saved = dao.saveDocument(propertyId, safeName, storedName, docCat, data.length);
                sendJson(ex, 201, saved);
            } else if ("DELETE".equals(method)) {
                String idStr = extractTrailingId(path, "/api/documents");
                if (idStr == null) {
                    sendError(ex, 400, "Document ID required");
                    return;
                }
                Map<String, Object> doc = dao.getDocumentById(Integer.parseInt(idStr));
                if (doc == null) {
                    sendError(ex, 404, "Document not found");
                    return;
                }
                dao.deleteDocument(Integer.parseInt(idStr));
                Path filePath = UPLOAD_ROOT.resolve(String.valueOf(doc.get("storedName"))).normalize();
                if (filePath.startsWith(UPLOAD_ROOT)) {
                    Files.deleteIfExists(filePath);
                }
                sendJson(ex, 200, Map.of("deleted", true));
            } else {
                sendError(ex, 405, "Method not allowed");
            }
        } catch (IllegalArgumentException e) {
            sendError(ex, 400, e.getMessage());
        } catch (SQLException e) {
            sendError(ex, 500, "Database error: " + e.getMessage());
        }
    }

    private static void handleAnalytics(HttpExchange ex, PropertyTaxDAO dao) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            sendError(ex, 405, "Method not allowed");
            return;
        }
        try {
            sendJson(ex, 200, dao.getAnalytics());
        } catch (SQLException e) {
            sendError(ex, 500, "Database error: " + e.getMessage());
        }
    }

    private static void handleAuditLogs(HttpExchange ex, PropertyTaxDAO dao) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            sendError(ex, 405, "Method not allowed");
            return;
        }
        try {
            sendJson(ex, 200, dao.listAuditLogs());
        } catch (SQLException e) {
            sendError(ex, 500, "Database error: " + e.getMessage());
        }
    }

    private static void handleStatic(HttpExchange ex) throws IOException {
        String rawPath = ex.getRequestURI().getPath();
        if ("/".equals(rawPath) || rawPath.isEmpty()) {
            rawPath = "/index.html";
        }
        Path target = WEB_ROOT.resolve(rawPath.substring(1)).normalize();
        if (!target.startsWith(WEB_ROOT) || !Files.exists(target) || Files.isDirectory(target)) {
            byte[] notFound = "404 Not Found".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(404, notFound.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(notFound);
            }
            return;
        }
        byte[] content = Files.readAllBytes(target);
        ex.getResponseHeaders().set("Content-Type", getMimeType(target.toString()));
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(200, content.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(content);
        }
    }

    private static String getMimeType(String path) {
        if (path.endsWith(".html")) return "text/html; charset=utf-8";
        if (path.endsWith(".css")) return "text/css; charset=utf-8";
        if (path.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (path.endsWith(".svg")) return "image/svg+xml";
        if (path.endsWith(".png")) return "image/png";
        return "application/octet-stream";
    }

    private static String readBody(HttpExchange ex) throws IOException {
        try (InputStream is = ex.getRequestBody()) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void sendJson(HttpExchange ex, int status, Object payload) throws IOException {
        byte[] bytes = JsonUtil.toJson(payload).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void sendError(HttpExchange ex, int status, String message) throws IOException {
        sendJson(ex, status, Map.of("error", message));
    }

    private static String validatePropertyDocument(String fileName, byte[] data, boolean userConfirmed) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        boolean extAllowed = ALLOWED_EXTENSIONS.stream().anyMatch(lower::endsWith);
        if (!extAllowed) {
            return "Unsupported file type for '" + fileName + "'. Only PDF, PNG, JPG, WEBP, or DOCX property tax files are allowed.";
        }
        if (!hasValidMagicBytes(lower, data)) {
            return "Rejected '" + fileName + "': File content does not match its extension.";
        }
        for (String blocked : BLOCKED_KEYWORDS) {
            if (lower.contains(blocked)) {
                return "Rejected '" + fileName + "': Personal photos, resumes, CVs, or unrelated files are not allowed. Upload a property tax image or document only.";
            }
        }
        boolean hasPropertyKeyword = PROPERTY_KEYWORDS.stream().anyMatch(lower::contains);
        if (!hasPropertyKeyword && !userConfirmed) {
            return "NEEDS_CONFIRMATION: Filename '" + fileName + "' does not show a property keyword. Please confirm it is a property-related document.";
        }
        return null;
    }

    private static boolean hasValidMagicBytes(String lowerName, byte[] data) {
        if (data == null || data.length < 4) return false;
        if (lowerName.endsWith(".pdf")) {
            return data[0] == '%' && data[1] == 'P' && data[2] == 'D' && data[3] == 'F';
        }
        if (lowerName.endsWith(".png")) {
            return (data[0] & 0xFF) == 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G';
        }
        if (lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg")) {
            return (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8;
        }
        if (lowerName.endsWith(".webp")) {
            return data.length >= 12 && data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                    && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P';
        }
        if (lowerName.endsWith(".docx")) {
            return data[0] == 'P' && data[1] == 'K';
        }
        return false;
    }

    private static String extractTrailingId(String path, String prefix) {
        if (!path.startsWith(prefix)) return null;
        String rest = path.substring(prefix.length());
        if (rest.startsWith("/")) rest = rest.substring(1);
        return rest.isBlank() ? null : rest;
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> map = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) return map;
        for (String pair : rawQuery.split("&")) {
            int idx = pair.indexOf('=');
            if (idx > 0) {
                String k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
                map.put(k, v);
            }
        }
        return map;
    }
}
