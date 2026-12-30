package com.ordershield.eval;

import com.ordershield.saga.domain.MoneyPaise;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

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
        assertThat(MoneyPaise.ofRupees(5_000L).formatInr()).isEqualTo("₹5,000.00");
        assertThat(MoneyPaise.ofRupeesAndPaise(124_999L, 5L).formatInr()).isEqualTo("₹1,24,999.05");
        assertThat(MoneyPaise.ofRupees(12_34_56_789L).formatInr()).isEqualTo("₹12,34,56,789.00");
        assertThat(MoneyPaise.ofPaise(99L).formatInr()).isEqualTo("₹0.99");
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
