package com.propertytax;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Computes annual property tax based on property type, assessed value, and eco/citizen rebates.
 */
public final class TaxCalculator {
    private TaxCalculator() {}

    public static double getRateForType(String propertyType) {
        if (propertyType == null) return 0.008;
        return switch (propertyType) {
            case "Commercial" -> 0.015;
            case "Industrial" -> 0.018;
            case "Agricultural" -> 0.004;
            default -> 0.008; // Residential
        };
    }

    public static BigDecimal calculateTax(double assessedValue, String propertyType, double ecoRebatePct) {
        double clampedRebate = Math.max(0.0, Math.min(35.0, ecoRebatePct));
        double baseTax = assessedValue * getRateForType(propertyType);
        double netTax = baseTax * (1.0 - (clampedRebate / 100.0));
        return BigDecimal.valueOf(netTax).setScale(2, RoundingMode.HALF_UP);
    }
}
