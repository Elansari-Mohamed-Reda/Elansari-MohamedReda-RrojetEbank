package com.lumenbank.bot.service;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class LoanMath {

    /** Indicative annual percentage rate shown to clients; the advisor makes the final decision. */
    public static final BigDecimal INDICATIVE_APR = new BigDecimal("0.069");

    private LoanMath() {
    }

    public static BigDecimal estimatedMonthlyPayment(BigDecimal amount, int months) {
        if (amount == null || months <= 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        double monthlyRate = INDICATIVE_APR.doubleValue() / 12.0;
        double factor = Math.pow(1.0 + monthlyRate, months);
        double payment = amount.doubleValue() * monthlyRate * factor / (factor - 1.0);
        return BigDecimal.valueOf(payment).setScale(2, RoundingMode.HALF_UP);
    }
}
