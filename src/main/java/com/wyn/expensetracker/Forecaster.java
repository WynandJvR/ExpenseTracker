package com.wyn.expensetracker;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Forecasts monthly amounts. Three simple methods are averaged, because an average of several beats any one of
 * them on short, uneven histories. The range around a forecast comes from how far off this method was on the
 * same history, not from a formula that assumes tidy data. One year's seasons are left alone on purpose: with a
 * single December to go by, they make forecasts worse.
 */
final class Forecaster {

    /** A value with a range that should hold about 8 times out of 10. */
    record Range(double low, double expected, double high) {
        static final Range NONE = new Range(0, 0, 0);

        static Range exactly(double value) { return new Range(value, value, value); }

        Range atLeast(Range other) {
            return new Range(Math.max(low, other.low), Math.max(expected, other.expected), Math.max(high, other.high));
        }

        Range plus(double fixed) { return new Range(low + fixed, expected + fixed, high + fixed); }
    }

    /** What a month's forecast was, made from only the months before it, next to what happened. */
    record Check(int month, Range forecast, double lastMonth, double actual) {
        boolean held() { return forecast.low <= actual && actual <= forecast.high; }
    }

    /** How far off forecasts tend to be, for when there are few of our own to go by: actual / forecast. */
    private static final double[] TYPICAL_MISSES = {0.5, 0.75, 1, 1.35, 2.2};
    /** Months needed before a forecast says something about how good forecasts are. */
    static final int MIN_MONTHS = 4;
    /** Each month further ahead is this much less certain. */
    private static final double WIDER_PER_MONTH = 0.08;
    /** When one month is off, the next tends to be off the same way: halfway between not at all and always. */
    private static final double LINKED = 0.5;

    private Forecaster() {}

    /** @param months oldest first; {@code ahead} is 1 for the month after the last one */
    static Range forecast(double[] months, int ahead) {
        if (months.length == 0) return Range.NONE;
        List<Double> misses = new ArrayList<>();
        for (int k = MIN_MONTHS; k < months.length; k++) misses.add(miss(months[k], level(Arrays.copyOf(months, k), 1)));
        return around(level(months, ahead), misses, 1 + WIDER_PER_MONTH * (ahead - 1));
    }

    /**
     * What is still to come in an unfinished month, from what came after the same day in earlier ones. Recent
     * months count more; what was spent so far doesn't, since a big purchase on the 3rd says little about the 20th.
     */
    static Range rest(double[] earlier) {
        if (earlier.length == 0) return Range.NONE;
        List<Double> misses = new ArrayList<>();
        for (int k = MIN_MONTHS - 1; k < earlier.length; k++) misses.add(miss(earlier[k], weighted(Arrays.copyOf(earlier, k))));
        return around(weighted(earlier), misses, 1);
    }

    /** Every past month forecast the way it would have been at the time. */
    static List<Check> check(double[] months) {
        List<Check> checks = new ArrayList<>();
        for (int k = MIN_MONTHS; k < months.length; k++) {
            checks.add(new Check(k, forecast(Arrays.copyOf(months, k), 1), months[k - 1], months[k]));
        }
        return checks;
    }

    /** How far a total of several months can be off, from how far each can. */
    static double together(List<Double> each) {
        double sum = 0, squares = 0;
        for (double e : each) {
            sum += e;
            squares += e * e;
        }
        return Math.sqrt(LINKED * sum * sum + (1 - LINKED) * squares);
    }

    private static double miss(double actual, double forecast) { return forecast < 0.005 ? 1 : actual / forecast; }

    private static Range around(double expected, List<Double> misses, double wider) {
        double[] all = new double[misses.size() + TYPICAL_MISSES.length];
        for (int i = 0; i < all.length; i++) all[i] = i < misses.size() ? misses.get(i) : TYPICAL_MISSES[i - misses.size()];
        Arrays.sort(all);
        double middle = quantile(all, 0.5);
        if (middle <= 0) return new Range(0, expected, expected * quantile(all, 0.9));
        return new Range(expected * Math.pow(Math.min(1, quantile(all, 0.1) / middle), wider), expected,
            expected * Math.pow(quantile(all, 0.9) / middle, wider));
    }

    private static double quantile(double[] sorted, double q) {
        double at = q * (sorted.length - 1);
        int below = (int) at;
        return below + 1 >= sorted.length ? sorted[below] : sorted[below] + (at - below) * (sorted[below + 1] - sorted[below]);
    }

    static double level(double[] v, int ahead) {
        return Math.max(0, (dampedTrend(v, ahead) + theta(v, ahead) + weighted(v)) / 3);
    }

    /** The last 6 months, the latest counting the most. */
    static double weighted(double[] v) {
        double sum = 0, weights = 0;
        for (int i = Math.max(0, v.length - 6), w = 1; i < v.length; i++, w++) {
            sum += w * v[i];
            weights += w;
        }
        return weights == 0 ? 0 : sum / weights;
    }

    /** Exponential smoothing with a trend that levels off, as nobody's spending keeps climbing forever. */
    private static double dampedTrend(double[] v, int ahead) {
        double a = 0.4, b = 0.15, phi = 0.85, level = v[0], trend = 0;
        for (int i = 1; i < v.length; i++) {
            double expected = level + phi * trend, next = a * v[i] + (1 - a) * expected;
            trend = b * (next - level) + (1 - b) * phi * trend;
            level = next;
        }
        double reach = 0;
        for (int i = 1; i <= ahead; i++) reach += Math.pow(phi, i);
        return level + trend * reach;
    }

    /** The Theta method: smoothing plus half of the straight-line trend. */
    private static double theta(double[] v, int ahead) {
        double level = v[0], n = v.length, sumX = 0, sumY = 0, sumXY = 0, sumXX = 0;
        for (int i = 0; i < v.length; i++) {
            if (i > 0) level = 0.4 * v[i] + 0.6 * level;
            sumX += i;
            sumY += v[i];
            sumXY += i * v[i];
            sumXX += (double) i * i;
        }
        double spread = n * sumXX - sumX * sumX;
        return level + (spread == 0 ? 0 : (n * sumXY - sumX * sumY) / spread) / 2 * ahead;
    }
}
