package demo;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PriceCalculatorTest {

    private final PriceCalculator calculator = new PriceCalculator();

    @Test
    void noDiscountForSmallAmounts() {
        assertEquals(50.0, calculator.discountedPrice(50.0));
    }

    @Test
    void tenPercentDiscountForLargerAmounts() {
        assertEquals(180.0, calculator.discountedPrice(200.0));
    }
}
