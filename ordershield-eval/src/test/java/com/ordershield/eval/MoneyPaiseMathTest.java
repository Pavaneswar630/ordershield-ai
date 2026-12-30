package com.ordershield.eval;

import com.ordershield.saga.domain.MoneyPaise;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.text.NumberFormat;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Tag("eval")
class MoneyPaiseMathTest {

    @Test
    void avoidsFloatingPointDriftAcrossRepeatedAdditions() {
        MoneyPaise total = MoneyPaise.ZERO;
        MoneyPaise tenPaise = MoneyPaise.ofPaise(10L);
        for (int i = 0; i < 30; i++) {
            total = total.plus(tenPaise);
        }
        assertThat(total.value()).isEqualTo(300L);
        assertThat(total.formatInr()).isEqualTo("₹3.00");
    }

    @Test
    void formatsIndianDigitGroupingCorrectly() {
        NumberFormat indianGrouping = NumberFormat.getIntegerInstance(Locale.forLanguageTag("en-IN"));
        assertThat(normalizeWhitespace(MoneyPaise.ofRupees(5_000L).formatInr()))
                .isEqualTo("₹" + normalizeWhitespace(indianGrouping.format(5_000L)) + ".00");
        assertThat(normalizeWhitespace(MoneyPaise.ofRupeesAndPaise(124_999L, 5L).formatInr()))
                .isEqualTo("₹" + normalizeWhitespace(indianGrouping.format(124_999L)) + ".05");
        assertThat(normalizeWhitespace(indianGrouping.format(124_999L))).isEqualTo("1,24,999");
        assertThat(normalizeWhitespace(MoneyPaise.ofPaise(99L).formatInr())).isEqualTo("₹0.99");
    }

    private static String normalizeWhitespace(String value) {
        return value.replace("\u00A0", "").replace("\u202F", "").strip();
    }

    @Test
    void rejectsNegativeAmountsAndDetectsOverflow() {
        assertThatThrownBy(() -> MoneyPaise.ofPaise(-1L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MoneyPaise.ofRupees(10L).minus(MoneyPaise.ofRupees(11L)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MoneyPaise.ofPaise(Long.MAX_VALUE).plus(MoneyPaise.ofPaise(1L)))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    void computesHalfUpBasisPointPercentageInIntegerPaise() {
        // 15.00% restocking fee on ₹1,000.00 = ₹150.00 (15,000 paise)
        assertThat(MoneyPaise.ofRupees(1_000L).percentBps(1_500L).value()).isEqualTo(15_000L);
        // 10.00% on 15 paise = 1.5 -> rounds half-up to 2 paise
        assertThat(MoneyPaise.ofPaise(15L).percentBps(1_000L).value()).isEqualTo(2L);
    }
}
