package com.ordershield.agent.advisor;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic regex-based PII redactor tailored for Indian e-commerce support messages.
 */
public final class PiiMasker {

    private static final Pattern CARD_PATTERN =
            Pattern.compile("\\b(?:\\d[ -]?){13,19}\\b");
    private static final Pattern AADHAAR_PATTERN =
            Pattern.compile("\\b\\d{4}[ -]?\\d{4}[ -]?\\d{4}\\b");
    private static final Pattern PAN_PATTERN =
            Pattern.compile("\\b[A-Z]{5}\\d{4}[A-Z]\\b");
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("\\b[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}\\b");
    private static final Pattern UPI_PATTERN =
            Pattern.compile("\\b[A-Za-z0-9._\\-]{2,}@(ybl|ibl|axl|okicici|okhdfcbank|okaxis|oksbi|paytm|upi|apl)\\b",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern IN_PHONE_PATTERN =
            Pattern.compile("(?<!\\d)(?:\\+91[\\-\\s]?|0)?[6-9]\\d{9}(?!\\d)");

    private PiiMasker() {
    }

    public static RedactionResult mask(String input) {
        if (input == null || input.isEmpty()) {
            return new RedactionResult(input == null ? "" : input, 0);
        }

        int total = 0;
        MaskStep step;

        step = replaceAndCount(input, EMAIL_PATTERN, "[EMAIL_REDACTED]");
        total += step.count();

        step = replaceAndCount(step.text(), UPI_PATTERN, "[UPI_REDACTED]");
        total += step.count();

        step = replaceAndCount(step.text(), PAN_PATTERN, "[PAN_REDACTED]");
        total += step.count();

        step = replaceAndCount(step.text(), CARD_PATTERN, "[CARD_REDACTED]");
        total += step.count();

        step = replaceAndCount(step.text(), AADHAAR_PATTERN, "[AADHAAR_REDACTED]");
        total += step.count();

        step = replaceAndCount(step.text(), IN_PHONE_PATTERN, "[PHONE_REDACTED]");
        total += step.count();

        return new RedactionResult(step.text(), total);
    }

    private static MaskStep replaceAndCount(String text, Pattern pattern, String token) {
        Matcher matcher = pattern.matcher(text);
        StringBuilder sb = new StringBuilder();
        int count = 0;
        while (matcher.find()) {
            count++;
            matcher.appendReplacement(sb, Matcher.quoteReplacement(token));
        }
        matcher.appendTail(sb);
        return new MaskStep(sb.toString(), count);
    }

    public record RedactionResult(String maskedText, int redactionCount) {}
    private record MaskStep(String text, int count) {}
}
