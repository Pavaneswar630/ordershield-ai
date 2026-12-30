package com.ordershield.saga.domain;

import java.text.NumberFormat;
import java.util.Locale;

/**
 * Immutable monetary value represented strictly as integer paise (1 INR = 100 paise).
 * Zero floating-point arithmetic anywhere in OrderShield AI.
 */
public record MoneyPaise(long value) implements Comparable<MoneyPaise> {

    public static final MoneyPaise ZERO = new MoneyPaise(0L);
    public static final MoneyPaise AUTO_REFUND_THRESHOLD = MoneyPaise.ofRupees(5_000L); // ₹5,000.00 = 500,000 paise
    public static final String CURRENCY_INR = "INR";

    public MoneyPaise {
        if (value < 0L) {
            throw new IllegalArgumentException("MoneyPaise cannot be negative: " + value);
        }
    }

    public static MoneyPaise ofPaise(long paise) {
        return new MoneyPaise(paise);
    }

    public static MoneyPaise ofRupees(long rupees) {
        return new MoneyPaise(Math.multiplyExact(rupees, 100L));
    }

    public static MoneyPaise ofRupeesAndPaise(long rupees, long paise) {
        if (paise < 0L || paise >= 100L) {
            throw new IllegalArgumentException("Paise component must be in [0, 99]: " + paise);
        }
        return new MoneyPaise(Math.addExact(Math.multiplyExact(rupees, 100L), paise));
    }

    public MoneyPaise plus(MoneyPaise other) {
        return new MoneyPaise(Math.addExact(this.value, other.value));
    }

    public MoneyPaise minus(MoneyPaise other) {
        long result = Math.subtractExact(this.value, other.value);
        if (result < 0L) {
            throw new IllegalArgumentException(
                    "Insufficient amount: cannot subtract " + other.formatInr() + " from " + this.formatInr());
        }
        return new MoneyPaise(result);
    }

    public MoneyPaise times(int quantity) {
        if (quantity < 0) {
            throw new IllegalArgumentException("Quantity cannot be negative: " + quantity);
        }
        return new MoneyPaise(Math.multiplyExact(this.value, quantity));
    }

    /**
     * Exact integer percentage with half-up rounding in paise (basis points: 100 bps = 1%).
     * Example: 1500 bps = 15.00%.
     */
    public MoneyPaise percentBps(long basisPoints) {
        if (basisPoints < 0L) {
            throw new IllegalArgumentException("Basis points cannot be negative: " + basisPoints);
        }
        long numerator = Math.multiplyExact(this.value, basisPoints);
        long rounded = Math.addExact(numerator, 5_000L) / 10_000L;
        return new MoneyPaise(rounded);
    }

    public boolean isZero() {
        return this.value == 0L;
    }

    public boolean isGreaterThan(MoneyPaise other) {
        return this.value > other.value;
    }

    public boolean isLessThanOrEqual(MoneyPaise other) {
        return this.value <= other.value;
    }

    public long wholeRupees() {
        return this.value / 100L;
    }

    public long remainingPaise() {
        return this.value % 100L;
    }

    /**
     * Formats integer paise using Indian digit grouping (e.g. ₹1,24,999.00) with zero float/double usage.
     */
    public String formatInr() {
        long rupees = wholeRupees();
        long paise = remainingPaise();
        NumberFormat indianGrouping = NumberFormat.getIntegerInstance(Locale.forLanguageTag("en-IN"));
        String paiseStr = paise < 10L ? "0" + paise : Long.toString(paise);
        return "₹" + indianGrouping.format(rupees) + "." + paiseStr;
    }

    @Override
    public int compareTo(MoneyPaise other) {
        return Long.compare(this.value, other.value);
    }

    @Override
    public String toString() {
        return formatInr() + " (" + value + " paise)";
    }
}
