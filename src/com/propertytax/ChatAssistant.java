package com.propertytax;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rule + JDBC-backed Property Tax Assistant that answers questions using live MySQL data.
 */
public class ChatAssistant {
    private static final Pattern PARCEL_PATTERN = Pattern.compile("\\b(TX-\\d+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern RECEIPT_PATTERN = Pattern.compile("\\b(RCPT-[A-Z0-9-]+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMBER_PATTERN = Pattern.compile("\\b(\\d{4,9}(?:\\.\\d+)?)\\b");

    private final PropertyTaxDAO dao;

    public ChatAssistant(PropertyTaxDAO dao) {
        this.dao = dao;
    }

    public Map<String, Object> reply(String rawMessage) throws SQLException {
        String msg = (rawMessage == null) ? "" : rawMessage.trim();
        String lower = msg.toLowerCase(Locale.ROOT);

        Map<String, Object> response = new LinkedHashMap<>();
        List<String> suggestions = new ArrayList<>();

        if (msg.isEmpty()) {
            response.put("reply", "Ask me anything about properties, tax dues, receipts, Document Dropbox rules, or tax calculations!");
            response.put("suggestions", List.of("Dashboard summary", "Show overdue properties", "Status of TX-1002", "Tax rates & rebates"));
            return response;
        }

        // 1. Specific Receipt Lookup
        Matcher rcptMatcher = RECEIPT_PATTERN.matcher(msg);
        if (rcptMatcher.find()) {
            String rcptNo = rcptMatcher.group(1).toUpperCase(Locale.ROOT);
            for (Map<String, Object> pay : dao.listPayments()) {
                if (rcptNo.equalsIgnoreCase(String.valueOf(pay.get("receiptNo")))) {
                    response.put("reply", String.format(
                            "Receipt **%s** is **PAID**.\n- Parcel: %s (%s)\n- Amount: $%s\n- Method: %s\n- Date: %s",
                            pay.get("receiptNo"), pay.get("parcelId"), pay.get("ownerName"),
                            pay.get("amountPaid"), pay.get("paymentMethod"), pay.get("paymentDate")
                    ));
                    response.put("suggestions", List.of("Show all payments", "Dashboard summary"));
                    return response;
                }
            }
            response.put("reply", "I couldn't find receipt **" + rcptNo + "** in MySQL.");
            response.put("suggestions", List.of("Show recent payments", "Show overdue properties"));
            return response;
        }

        // 2. Specific Parcel Lookup (e.g. TX-1001)
        Matcher parcelMatcher = PARCEL_PATTERN.matcher(msg);
        if (parcelMatcher.find()) {
            String parcelId = parcelMatcher.group(1).toUpperCase(Locale.ROOT);
            List<Map<String, Object>> matches = dao.listProperties(parcelId, null, null, null);
            if (!matches.isEmpty()) {
                Map<String, Object> p = matches.get(0);
                response.put("reply", String.format(
                        "**%s** — %s\n- Type: %s | Ward: %s\n- Assessed Value: $%s | Eco Rebate: %s%%\n- Annual Tax: **$%s** | Status: **%s**\n- Dropbox Files: %s",
                        p.get("parcelId"), p.get("ownerName"), p.get("propertyType"), p.get("wardZone"),
                        p.get("assessedValue"), p.get("ecoRebatePct"), p.get("taxAmount"), p.get("status"), p.get("docCount")
                ));
                response.put("suggestions", List.of("Show overdue properties", "Recent payments", "Calculate tax for 500000 residential with solar"));
                return response;
            }
            response.put("reply", "No parcel found matching **" + parcelId + "**.");
            response.put("suggestions", List.of("List all properties", "Dashboard summary"));
            return response;
        }

        // 3. Tax Calculator / Estimator Question
        if (lower.contains("calculat") || lower.contains("estimat") || lower.contains("how much tax") || lower.contains("rate") || lower.contains("rebate")) {
            Matcher numMatcher = NUMBER_PATTERN.matcher(msg.replace(",", ""));
            if (numMatcher.find()) {
                double val = Double.parseDouble(numMatcher.group(1));
                String type = "Residential";
                if (lower.contains("commerc")) type = "Commercial";
                else if (lower.contains("indust")) type = "Industrial";
                else if (lower.contains("agric")) type = "Agricultural";

                double rebate = 0;
                if (lower.contains("solar")) rebate += 10;
                if (lower.contains("rain")) rebate += 5;
                if (lower.contains("senior")) rebate += 15;
                if (lower.contains("early")) rebate += 5;
                rebate = Math.min(35, rebate);

                BigDecimal tax = TaxCalculator.calculateTax(val, type, rebate);
                double ratePct = TaxCalculator.getRateForType(type) * 100.0;
                response.put("reply", String.format(
                        "Estimated Annual Tax for **$%,.2f** (**%s** @ %.1f%%):\n- Eco/Citizen Rebate: **%.0f%%**\n- Net Payable Tax: **$%s**",
                        val, type, ratePct, rebate, tax
                ));
                response.put("suggestions", List.of("Tax rates & rebates", "Dashboard summary"));
                return response;
            }
            response.put("reply",
                    "**Annual Tax Rates:**\n- Residential: 0.8%\n- Commercial: 1.5%\n- Industrial: 1.8%\n- Agricultural: 0.4%\n\n" +
                    "**Eco & Citizen Rebates (up to 35%):**\n- Solar Panels: -10% | Rainwater: -5%\n- Senior Citizen: -15% | Early Bird: -5%\n\n" +
                    "Try asking: *\"Calculate tax for 500000 commercial with solar\"*");
            response.put("suggestions", List.of("Calculate tax for 500000 residential with solar", "Show overdue properties"));
            return response;
        }

        // 4. Overdue / Pending / Paid queries
        if (lower.contains("overdue") || lower.contains("late") || lower.contains("delinquent")) {
            return formatPropertyList("Overdue", "overdue");
        }
        if (lower.contains("pending") || lower.contains("unpaid") || lower.contains("due")) {
            return formatPropertyList("Pending", "pending");
        }
        if (lower.contains("paid") && (lower.contains("propert") || lower.contains("parcel") || lower.contains("list") || lower.contains("show") || lower.contains("which"))) {
            return formatPropertyList("Paid", "paid");
        }

        // 5. Document Dropbox queries
        if (lower.contains("dropbox") || lower.contains("document") || lower.contains("upload") || lower.contains("resume") || lower.contains("file")) {
            List<Map<String, Object>> docs = dao.listDocuments(null);
            response.put("reply", String.format(
                    "There are currently **%d** verified property documents in the Document Dropbox Vault.\n\n" +
                    "**Allowed files:** PDF, PNG, JPG, WEBP, or DOCX whose name relates to property/tax/ID (e.g. *deed, tax, parcel, receipt, survey, id, rebate*).\n" +
                    "Personal files like resumes or CVs are automatically blocked.",
                    docs.size()
            ));
            response.put("suggestions", List.of("Dashboard summary", "Show overdue properties"));
            return response;
        }

        // 6. Payments / Receipts queries
        if (lower.contains("payment") || lower.contains("receipt")) {
            List<Map<String, Object>> pays = dao.listPayments();
            if (pays.isEmpty()) {
                response.put("reply", "No payments have been recorded yet.");
            } else {
                StringBuilder sb = new StringBuilder("**Recent Payments (" + pays.size() + " total):**\n");
                int limit = Math.min(5, pays.size());
                for (int i = 0; i < limit; i++) {
                    Map<String, Object> p = pays.get(i);
                    sb.append(String.format("- **%s** — %s ($%s via %s)\n", p.get("receiptNo"), p.get("parcelId"), p.get("amountPaid"), p.get("paymentMethod")));
                }
                response.put("reply", sb.toString().trim());
            }
            response.put("suggestions", List.of("Show pending properties", "Dashboard summary"));
            return response;
        }

        // 7. Ward / Analytics queries
        if (lower.contains("ward") || lower.contains("zone") || lower.contains("analytic")) {
            Map<String, Object> analytics = dao.getAnalytics();
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> wards = (List<Map<String, Object>>) analytics.get("byWard");
            StringBuilder sb = new StringBuilder("**Ward / Zone Tax Breakdown:**\n");
            for (Map<String, Object> w : wards) {
                sb.append(String.format("- **%s** (%s parcels): $%s collected / $%s total\n",
                        w.get("wardZone"), w.get("propertyCount"), w.get("collectedTax"), w.get("totalTax")));
            }
            response.put("reply", sb.toString().trim());
            response.put("suggestions", List.of("Dashboard summary", "Show overdue properties"));
            return response;
        }

        // 8. Audit / Activity queries
        if (lower.contains("audit") || lower.contains("log") || lower.contains("recent activity")) {
            List<Map<String, Object>> logs = dao.listAuditLogs();
            StringBuilder sb = new StringBuilder("**Latest System Activity:**\n");
            int limit = Math.min(5, logs.size());
            for (int i = 0; i < limit; i++) {
                Map<String, Object> l = logs.get(i);
                sb.append("- [").append(l.get("actionType")).append("] ").append(l.get("description")).append("\n");
            }
            response.put("reply", sb.toString().trim());
            response.put("suggestions", List.of("Dashboard summary", "Ward breakdown"));
            return response;
        }

        // 9. Dashboard / Summary / Revenue / Total
        if (lower.contains("summary") || lower.contains("dashboard") || lower.contains("revenue") || lower.contains("total") || lower.contains("how many") || lower.contains("collected")) {
            Map<String, Object> s = dao.getDashboardStats();
            response.put("reply", String.format(
                    "**Live System Summary:**\n- Total Parcels: **%s** (%s Paid, %s Pending, %s Overdue)\n- Total Assessed Tax: **$%s**\n- Collected Revenue: **$%s**\n- Pending / Overdue Dues: **$%s**\n- Dropbox Documents: **%s**",
                    s.get("totalProperties"), s.get("paidCount"), s.get("pendingCount"), s.get("overdueCount"),
                    s.get("totalAssessedTax"), s.get("collectedTax"), s.get("pendingTax"), s.get("totalDocuments")
            ));
            response.put("suggestions", List.of("Show overdue properties", "Ward breakdown", "Recent payments"));
            return response;
        }

        // 10. How the website works / Help / Guide
        if (lower.contains("how") || lower.contains("work") || lower.contains("guide") || lower.contains("help") || lower.contains("feature") || lower.contains("website")) {
            response.put("reply",
                    "**How the Property Tax Record System Works:**\n" +
                    "1. **Dashboard:** View live tax totals and search any parcel or owner.\n" +
                    "2. **Properties & Dropbox:** Register/edit parcels and drag-and-drop property-related documents (deeds, tax bills, IDs) into the Document Dropbox Vault.\n" +
                    "3. **Tax Estimator:** Simulate annual tax with Eco/Citizen Rebates (Solar, Rainwater, Senior, Early Bird) and save directly to MySQL.\n" +
                    "4. **Billing & Receipts:** Pay Pending/Overdue bills via JDBC transaction and print official receipts.\n" +
                    "5. **Analytics & Audit:** Track ward collection health and view the live MySQL audit log.");
            response.put("suggestions", List.of("Dashboard summary", "Show overdue properties", "What documents can I upload?", "Tax rates & rebates"));
            return response;
        }

        // 11. Search by owner/address/all properties
        if (lower.contains("all propert") || lower.contains("list propert") || lower.contains("show propert")) {
            return formatPropertyList("All", "registered");
        }

        // Try direct search against properties table (owner name, ward, etc.)
        String cleaned = msg.replaceAll("(?i)^(who owns|find|search|status of|check|show|details for|about)\\s+", "").trim();
        if (cleaned.length() >= 3) {
            List<Map<String, Object>> found = dao.listProperties(cleaned, null, null, null);
            if (!found.isEmpty()) {
                StringBuilder sb = new StringBuilder("**Matching Properties for \"" + cleaned + "\":**\n");
                for (int i = 0; i < Math.min(5, found.size()); i++) {
                    Map<String, Object> p = found.get(i);
                    sb.append(String.format("- **%s** — %s (%s, %s): **$%s** [%s]\n",
                            p.get("parcelId"), p.get("ownerName"), p.get("propertyType"),
                            p.get("wardZone"), p.get("taxAmount"), p.get("status")));
                }
                response.put("reply", sb.toString().trim());
                response.put("suggestions", List.of("Dashboard summary", "Show overdue properties"));
                return response;
            }
        }

        // Default helpful response
        response.put("reply",
                "I'm your **PropTax Assistant** connected to MySQL. I can answer questions about:\n" +
                "- Any parcel (e.g. *\"Status of TX-1002\"* or *\"Priya Patel\"*)\n" +
                "- Overdue, pending, or paid properties\n" +
                "- Tax rates, eco-rebates, or live estimates\n" +
                "- Receipts, Document Dropbox rules, and Ward analytics");
        response.put("suggestions", List.of("Dashboard summary", "Show overdue properties", "Status of TX-1003", "Tax rates & rebates"));
        return response;
    }

    private Map<String, Object> formatPropertyList(String statusFilter, String label) throws SQLException {
        List<Map<String, Object>> rows = dao.listProperties(null, statusFilter, null, null);
        Map<String, Object> res = new LinkedHashMap<>();
        if (rows.isEmpty()) {
            res.put("reply", "There are currently no **" + label + "** properties.");
        } else {
            StringBuilder sb = new StringBuilder("**" + statusFilter + " Properties (" + rows.size() + "):**\n");
            for (int i = 0; i < Math.min(8, rows.size()); i++) {
                Map<String, Object> p = rows.get(i);
                sb.append(String.format("- **%s** — %s (%s): **$%s** [%s]\n",
                        p.get("parcelId"), p.get("ownerName"), p.get("wardZone"), p.get("taxAmount"), p.get("status")));
            }
            res.put("reply", sb.toString().trim());
        }
        res.put("suggestions", List.of("Dashboard summary", "Recent payments", "Ward breakdown"));
        return res;
    }
}

