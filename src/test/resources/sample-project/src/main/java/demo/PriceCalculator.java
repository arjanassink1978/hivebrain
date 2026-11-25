package demo;

public class PriceCalculator {

    /** Korting: 10% vanaf 100 euro, 20% vanaf 500 euro. */
    public double discountedPrice(double price) {
        if (price < 0) {
            throw new IllegalArgumentException("price must not be negative");
        }
        if (price >= 500) {
            return price * 0.8;
        }
        if (price >= 100) {
            return price * 0.9;
        }
        return price;
    }
}
