package com.ordershield.eval;

import com.ordershield.agent.advisor.PiiMasker;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("eval")
class PiiMaskingEvaluationTest {

    @Test
    void redactsIndianPiiWithoutCorruptingOrderIdOrAmounts() {
        String raw = "Order ORD-AMZ-1001 total ₹1,19,999.00. Call +91 9876543210 or email aarav@example.com. "
                + "UPI aarav.sharma@okicici PAN ABCDE1234F Aadhaar 2345 6789 0123 Card 4111 1111 1111 1234.";

        PiiMasker.RedactionResult result = PiiMasker.mask(raw);

        assertThat(result.maskedText())
                .contains("ORD-AMZ-1001")
                .contains("₹1,19,999.00")
                .contains("[PHONE_REDACTED]")
                .contains("[EMAIL_REDACTED]")
                .contains("[UPI_REDACTED]")
                .contains("[PAN_REDACTED]")
                .contains("[AADHAAR_REDACTED]")
                .contains("[CARD_REDACTED]")
                .doesNotContain("9876543210")
                .doesNotContain("aarav@example.com")
                .doesNotContain("aarav.sharma@okicici")
                .doesNotContain("ABCDE1234F")
                .doesNotContain("2345 6789 0123")
                .doesNotContain("4111 1111 1111 1234");
        assertThat(result.redactionCount()).isGreaterThanOrEqualTo(6);
    }

    @Test
    void leavesCleanMessagesUntouched() {
        String clean = "My apparel order ORD-AMZ-1002 arrived damaged and I want a size return.";
        PiiMasker.RedactionResult result = PiiMasker.mask(clean);
        assertThat(result.maskedText()).isEqualTo(clean);
        assertThat(result.redactionCount()).isZero();
    }
}
