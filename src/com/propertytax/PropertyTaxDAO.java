package com.propertytax;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * JDBC Data Access Object for properties, payments, Dropbox documents, analytics, and audit logs.
 */
public class PropertyTaxDAO {
    private final DatabaseManager db;

    public PropertyTaxDAO(DatabaseManager db) {
        this.db = db;
    }

    public Map<String, Object> getDashboardStats() throws SQLException {
        Map<String, Object> stats = new LinkedHashMap<>();
        String sql = """
            SELECT
                COUNT(*) AS totalProperties,
                COALESCE(SUM(tax_amount), 0) AS totalAssessedTax,
                COALESCE(SUM(CASE WHEN status = 'Paid' THEN tax_amount ELSE 0 END), 0) AS collectedTax,
                COALESCE(SUM(CASE WHEN status <> 'Paid' THEN tax_amount ELSE 0 END), 0) AS pendingTax,
                SUM(CASE WHEN status = 'Paid' THEN 1 ELSE 0 END) AS paidCount,
                SUM(CASE WHEN status = 'Pending' THEN 1 ELSE 0 END) AS pendingCount,
                SUM(CASE WHEN status = 'Overdue' THEN 1 ELSE 0 END) AS overdueCount
            FROM properties
        """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                stats.put("totalProperties", rs.getInt("totalProperties"));
                stats.put("totalAssessedTax", rs.getBigDecimal("totalAssessedTax"));
                stats.put("collectedTax", rs.getBigDecimal("collectedTax"));
                stats.put("pendingTax", rs.getBigDecimal("pendingTax"));
                stats.put("paidCount", rs.getInt("paidCount"));
                stats.put("pendingCount", rs.getInt("pendingCount"));
                stats.put("overdueCount", rs.getInt("overdueCount"));
            }
        }

        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) AS docCount FROM property_documents");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                stats.put("totalDocuments", rs.getInt("docCount"));
            }
        }
        return stats;
    }

    public List<Map<String, Object>> listProperties(String search, String status, String type, String ward) throws SQLException {
        StringBuilder sql = new StringBuilder("""
            SELECT p.*,
                   (SELECT COUNT(*) FROM property_documents d WHERE d.property_id = p.id) AS doc_count
            FROM properties p
            WHERE 1=1
        """);
        List<Object> params = new ArrayList<>();

        if (search != null && !search.isBlank()) {
            sql.append(" AND (p.parcel_id LIKE ? OR p.owner_name LIKE ? OR p.ward_zone LIKE ? OR p.address LIKE ?)");
            String like = "%" + search.trim() + "%";
            params.add(like);
            params.add(like);
            params.add(like);
            params.add(like);
        }
        if (status != null && !status.isBlank() && !"All".equalsIgnoreCase(status)) {
            sql.append(" AND p.status = ?");
            params.add(status.trim());
        }
        if (type != null && !type.isBlank() && !"All".equalsIgnoreCase(type)) {
            sql.append(" AND p.property_type = ?");
            params.add(type.trim());
        }
        if (ward != null && !ward.isBlank() && !"All".equalsIgnoreCase(ward)) {
            sql.append(" AND p.ward_zone = ?");
            params.add(ward.trim());
        }
        sql.append(" ORDER BY p.id DESC");

        List<Map<String, Object>> list = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            for (int i = 0; i < params.size(); i++) {
                ps.setObject(i + 1, params.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapPropertyRow(rs));
                }
            }
        }
        return list;
    }

    public Map<String, Object> getPropertyById(int id) throws SQLException {
        String sql = """
            SELECT p.*,
                   (SELECT COUNT(*) FROM property_documents d WHERE d.property_id = p.id) AS doc_count
            FROM properties p WHERE p.id = ?
        """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapPropertyRow(rs);
                }
            }
        }
        return null;
    }

    public Map<String, Object> createProperty(Map<String, String> data) throws SQLException {
        String parcelId = requireNonBlank(data.get("parcelId"), "Parcel ID is required");
        String ownerName = requireNonBlank(data.get("ownerName"), "Owner Name is required");
        String ownerContact = data.getOrDefault("ownerContact", "");
        String propertyType = data.getOrDefault("propertyType", "Residential");
        String wardZone = requireNonBlank(data.get("wardZone"), "Ward/Zone is required");
        double areaSqft = parsePositiveDouble(data.get("areaSqft"), "Area (sq.ft)");
        double assessedValue = parsePositiveDouble(data.get("assessedValue"), "Assessed Value");
        int taxYear = parseIntOrDefault(data.get("taxYear"), 2026);
        double ecoRebatePct = parseDoubleOrDefault(data.get("ecoRebatePct"), 0.0);
        String status = data.getOrDefault("status", "Pending");
        String address = data.getOrDefault("address", "");

        BigDecimal taxAmount = TaxCalculator.calculateTax(assessedValue, propertyType, ecoRebatePct);

        String sql = """
            INSERT INTO properties
            (parcel_id, owner_name, owner_contact, property_type, ward_zone, area_sqft, assessed_value, tax_year, eco_rebate_pct, tax_amount, status, address)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """;

        int newId;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, parcelId.trim());
            ps.setString(2, ownerName.trim());
            ps.setString(3, ownerContact.trim());
            ps.setString(4, propertyType);
            ps.setString(5, wardZone.trim());
            ps.setDouble(6, areaSqft);
            ps.setBigDecimal(7, BigDecimal.valueOf(assessedValue));
            ps.setInt(8, taxYear);
            ps.setDouble(9, ecoRebatePct);
            ps.setBigDecimal(10, taxAmount);
            ps.setString(11, status);
            ps.setString(12, address.trim());
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                newId = keys.getInt(1);
            }
            logAudit(conn, "PROPERTY_ADDED", "Registered parcel " + parcelId + " for " + ownerName + " ($" + taxAmount + ")");
        }
        return getPropertyById(newId);
    }

    public Map<String, Object> updateProperty(int id, Map<String, String> data) throws SQLException {
        Map<String, Object> existing = getPropertyById(id);
        if (existing == null) return null;

        String ownerName = data.getOrDefault("ownerName", String.valueOf(existing.get("ownerName")));
        String ownerContact = data.getOrDefault("ownerContact", String.valueOf(existing.get("ownerContact")));
        String propertyType = data.getOrDefault("propertyType", String.valueOf(existing.get("propertyType")));
        String wardZone = data.getOrDefault("wardZone", String.valueOf(existing.get("wardZone")));
        double areaSqft = parseDoubleOrDefault(data.get("areaSqft"), ((Number) existing.get("areaSqft")).doubleValue());
        double assessedValue = parseDoubleOrDefault(data.get("assessedValue"), ((Number) existing.get("assessedValue")).doubleValue());
        int taxYear = parseIntOrDefault(data.get("taxYear"), ((Number) existing.get("taxYear")).intValue());
        double ecoRebatePct = parseDoubleOrDefault(data.get("ecoRebatePct"), ((Number) existing.get("ecoRebatePct")).doubleValue());
        String status = data.getOrDefault("status", String.valueOf(existing.get("status")));
        String address = data.getOrDefault("address", String.valueOf(existing.get("address")));

        BigDecimal taxAmount = TaxCalculator.calculateTax(assessedValue, propertyType, ecoRebatePct);

        String sql = """
            UPDATE properties
            SET owner_name = ?, owner_contact = ?, property_type = ?, ward_zone = ?,
                area_sqft = ?, assessed_value = ?, tax_year = ?, eco_rebate_pct = ?,
                tax_amount = ?, status = ?, address = ?
            WHERE id = ?
        """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, ownerName.trim());
            ps.setString(2, ownerContact.trim());
            ps.setString(3, propertyType);
            ps.setString(4, wardZone.trim());
            ps.setDouble(5, areaSqft);
            ps.setBigDecimal(6, BigDecimal.valueOf(assessedValue));
            ps.setInt(7, taxYear);
            ps.setDouble(8, ecoRebatePct);
            ps.setBigDecimal(9, taxAmount);
            ps.setString(10, status);
            ps.setString(11, address.trim());
            ps.setInt(12, id);
            ps.executeUpdate();
            logAudit(conn, "PROPERTY_UPDATED", "Updated parcel " + existing.get("parcelId") + " (Status: " + status + ")");
        }
        return getPropertyById(id);
    }

    public boolean deleteProperty(int id) throws SQLException {
        Map<String, Object> existing = getPropertyById(id);
        if (existing == null) return false;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM properties WHERE id = ?")) {
            ps.setInt(1, id);
            int rows = ps.executeUpdate();
            if (rows > 0) {
                logAudit(conn, "PROPERTY_DELETED", "Removed parcel " + existing.get("parcelId"));
                return true;
            }
        }
        return false;
    }

    public Map<String, Object> recordPayment(int propertyId, String method, String paidBy, String notes) throws SQLException {
        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                BigDecimal taxAmount;
                String parcelId;
                String ownerName;
                try (PreparedStatement ps = conn.prepareStatement("SELECT parcel_id, owner_name, tax_amount, status FROM properties WHERE id = ? FOR UPDATE")) {
                    ps.setInt(1, propertyId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new IllegalArgumentException("Property not found");
                        }
                        if ("Paid".equalsIgnoreCase(rs.getString("status"))) {
                            throw new IllegalArgumentException("Tax for this property is already Paid");
                        }
                        parcelId = rs.getString("parcel_id");
                        ownerName = rs.getString("owner_name");
                        taxAmount = rs.getBigDecimal("tax_amount");
                    }
                }

                String receiptNo = "RCPT-" + java.time.Year.now().getValue() + "-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
                String payer = (paidBy == null || paidBy.isBlank()) ? ownerName : paidBy.trim();
                String payMethod = (method == null || method.isBlank()) ? "UPI / Online" : method.trim();
                String payNotes = (notes == null) ? "" : notes.trim();

                int paymentId;
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO payments (receipt_no, property_id, amount_paid, payment_method, paid_by, notes) VALUES (?, ?, ?, ?, ?, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, receiptNo);
                    ps.setInt(2, propertyId);
                    ps.setBigDecimal(3, taxAmount);
                    ps.setString(4, payMethod);
                    ps.setString(5, payer);
                    ps.setString(6, payNotes);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        keys.next();
                        paymentId = keys.getInt(1);
                    }
                }

                try (PreparedStatement ps = conn.prepareStatement("UPDATE properties SET status = 'Paid' WHERE id = ?")) {
                    ps.setInt(1, propertyId);
                    ps.executeUpdate();
                }

                logAudit(conn, "PAYMENT_RECORDED", "Payment " + receiptNo + " of $" + taxAmount + " for parcel " + parcelId);
                conn.commit();

                return getPaymentById(paymentId);
            } catch (Exception e) {
                conn.rollback();
                if (e instanceof SQLException se) throw se;
                throw new IllegalArgumentException(e.getMessage(), e);
            } finally {
                conn.setAutoCommit(true);
            }
        }
    }

    public Map<String, Object> getPaymentById(int paymentId) throws SQLException {
        String sql = """
            SELECT pay.*, p.parcel_id, p.owner_name, p.property_type, p.ward_zone, p.tax_year, p.address
            FROM payments pay
            JOIN properties p ON pay.property_id = p.id
            WHERE pay.id = ?
        """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, paymentId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapPaymentRow(rs);
                }
            }
        }
        return null;
    }

    public List<Map<String, Object>> listPayments() throws SQLException {
        String sql = """
            SELECT pay.*, p.parcel_id, p.owner_name, p.property_type, p.ward_zone, p.tax_year, p.address
            FROM payments pay
            JOIN properties p ON pay.property_id = p.id
            ORDER BY pay.id DESC
        """;
        List<Map<String, Object>> list = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                list.add(mapPaymentRow(rs));
            }
        }
        return list;
    }

    public Map<String, Object> saveDocument(int propertyId, String fileName, String storedName, String category, long fileSize) throws SQLException {
        String sql = "INSERT INTO property_documents (property_id, file_name, stored_name, doc_category, file_size) VALUES (?, ?, ?, ?, ?)";
        int docId;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, propertyId);
            ps.setString(2, fileName);
            ps.setString(3, storedName);
            ps.setString(4, category);
            ps.setLong(5, fileSize);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                docId = keys.getInt(1);
            }
            logAudit(conn, "DOCUMENT_DROPPED", "Uploaded '" + fileName + "' (" + category + ") to Dropbox vault for property #" + propertyId);
        }
        return getDocumentById(docId);
    }

    public List<Map<String, Object>> listDocuments(Integer propertyId) throws SQLException {
        StringBuilder sql = new StringBuilder("""
            SELECT d.*, p.parcel_id, p.owner_name
            FROM property_documents d
            JOIN properties p ON d.property_id = p.id
        """);
        if (propertyId != null) {
            sql.append(" WHERE d.property_id = ?");
        }
        sql.append(" ORDER BY d.id DESC");

        List<Map<String, Object>> list = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            if (propertyId != null) {
                ps.setInt(1, propertyId);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(mapDocumentRow(rs));
                }
            }
        }
        return list;
    }

    public Map<String, Object> getDocumentById(int docId) throws SQLException {
        String sql = """
            SELECT d.*, p.parcel_id, p.owner_name
            FROM property_documents d
            JOIN properties p ON d.property_id = p.id
            WHERE d.id = ?
        """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, docId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapDocumentRow(rs);
                }
            }
        }
        return null;
    }

    public boolean deleteDocument(int docId) throws SQLException {
        Map<String, Object> doc = getDocumentById(docId);
        if (doc == null) return false;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM property_documents WHERE id = ?")) {
            ps.setInt(1, docId);
            int rows = ps.executeUpdate();
            if (rows > 0) {
                logAudit(conn, "DOCUMENT_DELETED", "Deleted document '" + doc.get("fileName") + "' from Dropbox vault");
                return true;
            }
        }
        return false;
    }

    public Map<String, Object> getAnalytics() throws SQLException {
        Map<String, Object> result = new LinkedHashMap<>();

        List<Map<String, Object>> byWard = new ArrayList<>();
        String wardSql = """
            SELECT ward_zone,
                   COUNT(*) AS propertyCount,
                   COALESCE(SUM(tax_amount), 0) AS totalTax,
                   COALESCE(SUM(CASE WHEN status = 'Paid' THEN tax_amount ELSE 0 END), 0) AS collectedTax
            FROM properties
            GROUP BY ward_zone
            ORDER BY totalTax DESC
        """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(wardSql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("wardZone", rs.getString("ward_zone"));
                row.put("propertyCount", rs.getInt("propertyCount"));
                row.put("totalTax", rs.getBigDecimal("totalTax"));
                row.put("collectedTax", rs.getBigDecimal("collectedTax"));
                byWard.add(row);
            }
        }
        result.put("byWard", byWard);

        List<Map<String, Object>> byType = new ArrayList<>();
        String typeSql = """
            SELECT property_type,
                   COUNT(*) AS propertyCount,
                   COALESCE(SUM(tax_amount), 0) AS totalTax
            FROM properties
            GROUP BY property_type
            ORDER BY totalTax DESC
        """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(typeSql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("propertyType", rs.getString("property_type"));
                row.put("propertyCount", rs.getInt("propertyCount"));
                row.put("totalTax", rs.getBigDecimal("totalTax"));
                byType.add(row);
            }
        }
        result.put("byType", byType);
        result.put("summary", getDashboardStats());
        return result;
    }

    public List<Map<String, Object>> listAuditLogs() throws SQLException {
        List<Map<String, Object>> logs = new ArrayList<>();
        String sql = "SELECT id, action_type, description, created_at FROM audit_logs ORDER BY id DESC LIMIT 40";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", rs.getInt("id"));
                row.put("actionType", rs.getString("action_type"));
                row.put("description", rs.getString("description"));
                row.put("createdAt", String.valueOf(rs.getTimestamp("created_at")));
                logs.add(row);
            }
        }
        return logs;
    }

    public Map<String, Object> registerUser(String fullName, String email, String password, String role) throws SQLException {
        String cleanName = requireNonBlank(fullName, "Full name is required").trim();
        String cleanEmail = requireNonBlank(email, "Email is required").trim().toLowerCase();
        String cleanPass = requireNonBlank(password, "Password is required");
        if (cleanPass.length() < 6) {
            throw new IllegalArgumentException("Password must be at least 6 characters");
        }
        String cleanRole = ("Tax Officer".equalsIgnoreCase(role)) ? "Tax Officer" : "Property Owner";
        String hash = sha256(cleanPass);

        String sql = "INSERT INTO portal_users (full_name, email, password_hash, role) VALUES (?, ?, ?, ?)";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, cleanName);
            ps.setString(2, cleanEmail);
            ps.setString(3, hash);
            ps.setString(4, cleanRole);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                int id = keys.getInt(1);
                logAudit(conn, "USER_REGISTERED", "New account registered: " + cleanEmail + " (" + cleanRole + ")");
                Map<String, Object> user = new LinkedHashMap<>();
                user.put("id", id);
                user.put("fullName", cleanName);
                user.put("email", cleanEmail);
                user.put("role", cleanRole);
                return user;
            }
        } catch (SQLException e) {
            if (e.getMessage() != null && e.getMessage().toLowerCase().contains("duplicate")) {
                throw new IllegalArgumentException("An account with this email already exists");
            }
            throw e;
        }
    }

    public Map<String, Object> authenticateUser(String email, String password) throws SQLException {
        String cleanEmail = requireNonBlank(email, "Email is required").trim().toLowerCase();
        String cleanPass = requireNonBlank(password, "Password is required");
        String hash = sha256(cleanPass);

        String sql = "SELECT id, full_name, email, role FROM portal_users WHERE email = ? AND password_hash = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, cleanEmail);
            ps.setString(2, hash);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    Map<String, Object> user = new LinkedHashMap<>();
                    user.put("id", rs.getInt("id"));
                    user.put("fullName", rs.getString("full_name"));
                    user.put("email", rs.getString("email"));
                    user.put("role", rs.getString("role"));
                    logAudit(conn, "USER_SIGNIN", "Signed in: " + cleanEmail);
                    return user;
                }
            }
        }
        return null;
    }

    private static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private void logAudit(Connection conn, String actionType, String description) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO audit_logs (action_type, description) VALUES (?, ?)")) {
            ps.setString(1, actionType);
            ps.setString(2, description.length() > 255 ? description.substring(0, 255) : description);
            ps.executeUpdate();
        }
    }

    private Map<String, Object> mapPropertyRow(ResultSet rs) throws SQLException {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", rs.getInt("id"));
        row.put("parcelId", rs.getString("parcel_id"));
        row.put("ownerName", rs.getString("owner_name"));
        row.put("ownerContact", rs.getString("owner_contact"));
        row.put("propertyType", rs.getString("property_type"));
        row.put("wardZone", rs.getString("ward_zone"));
        row.put("areaSqft", rs.getDouble("area_sqft"));
        row.put("assessedValue", rs.getBigDecimal("assessed_value"));
        row.put("taxYear", rs.getInt("tax_year"));
        row.put("ecoRebatePct", rs.getDouble("eco_rebate_pct"));
        row.put("taxAmount", rs.getBigDecimal("tax_amount"));
        row.put("status", rs.getString("status"));
        row.put("address", rs.getString("address"));
        row.put("docCount", rs.getInt("doc_count"));
        row.put("createdAt", String.valueOf(rs.getTimestamp("created_at")));
        return row;
    }

    private Map<String, Object> mapPaymentRow(ResultSet rs) throws SQLException {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", rs.getInt("id"));
        row.put("receiptNo", rs.getString("receipt_no"));
        row.put("propertyId", rs.getInt("property_id"));
        row.put("parcelId", rs.getString("parcel_id"));
        row.put("ownerName", rs.getString("owner_name"));
        row.put("propertyType", rs.getString("property_type"));
        row.put("wardZone", rs.getString("ward_zone"));
        row.put("taxYear", rs.getInt("tax_year"));
        row.put("address", rs.getString("address"));
        row.put("amountPaid", rs.getBigDecimal("amount_paid"));
        row.put("paymentMethod", rs.getString("payment_method"));
        row.put("paidBy", rs.getString("paid_by"));
        row.put("paymentDate", String.valueOf(rs.getTimestamp("payment_date")));
        row.put("notes", rs.getString("notes"));
        return row;
    }

    private Map<String, Object> mapDocumentRow(ResultSet rs) throws SQLException {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", rs.getInt("id"));
        row.put("propertyId", rs.getInt("property_id"));
        row.put("parcelId", rs.getString("parcel_id"));
        row.put("ownerName", rs.getString("owner_name"));
        row.put("fileName", rs.getString("file_name"));
        row.put("storedName", rs.getString("stored_name"));
        row.put("docCategory", rs.getString("doc_category"));
        row.put("fileSize", rs.getLong("file_size"));
        row.put("uploadedAt", String.valueOf(rs.getTimestamp("uploaded_at")));
        return row;
    }

    private static String requireNonBlank(String val, String message) {
        if (val == null || val.isBlank()) throw new IllegalArgumentException(message);
        return val;
    }

    private static double parsePositiveDouble(String val, String field) {
        if (val == null || val.isBlank()) throw new IllegalArgumentException(field + " is required");
        double d = Double.parseDouble(val.trim());
        if (d <= 0) throw new IllegalArgumentException(field + " must be greater than 0");
        return d;
    }

    private static double parseDoubleOrDefault(String val, double def) {
        if (val == null || val.isBlank()) return def;
        return Double.parseDouble(val.trim());
    }

    private static int parseIntOrDefault(String val, int def) {
        if (val == null || val.isBlank()) return def;
        return Integer.parseInt(val.trim());
    }
}
