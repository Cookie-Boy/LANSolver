package ru.lansolver.numerics;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Интеграл 4/(1+x²) на [0,1] методом средних прямоугольников; без ввода-вывода. */
public final class PiIntegral {
    public static final String MODULE_ID = "pi-midpoint";
    public static final String MODULE_VERSION = "1";
    public static final int MAX_STEPS = 1_000_000_000;
    public static final int MAX_PARTS = 128;

    private PiIntegral() {}

    public static void validateParameters(int steps, int parts) {
        validateSteps(steps);
        if (parts < 1 || parts > MAX_PARTS || parts > steps) {
            throw new IllegalArgumentException("parts must be in [1, min(steps, 128)]");
        }
    }

    /** Номер части начинается с 0, конец диапазона не включается. */
    public record Range(int steps, int partIndex, int startInclusive, int endExclusive) {
        public Range {
            validateSteps(steps);
            if (partIndex < 0 || partIndex >= MAX_PARTS) {
                throw new IllegalArgumentException("partIndex must be in [0, 127]");
            }
            if (startInclusive < 0 || endExclusive <= startInclusive || endExclusive > steps) {
                throw new IllegalArgumentException("range must be nonempty and inside [0, steps)");
            }
        }
    }

    /** Ненормированная сумма, привязанная к точному диапазону и числу шагов. */
    public record PartialResult(Range range, double sum) {
        public PartialResult {
            if (range == null) {
                throw new IllegalArgumentException("range is required");
            }
            int length = range.endExclusive() - range.startInclusive();
            if (!Double.isFinite(sum) || sum < 2.0 * length || sum > 4.0 * length) {
                throw new IllegalArgumentException(
                        "sum must be finite and in [2*length, 4*length]");
            }
        }
    }

    /** Первые steps % parts частей получают на один шаг больше остальных. */
    public static List<Range> partition(int steps, int parts) {
        validateParameters(steps, parts);
        var ranges = new ArrayList<Range>(parts);
        int start = 0;
        for (int index = 0; index < parts; index++) {
            int length = steps / parts + (index < steps % parts ? 1 : 0);
            int end = start + length;
            ranges.add(new Range(steps, index, start, end));
            start = end;
        }
        return List.copyOf(ranges);
    }

    public static PartialResult compute(Range range) {
        if (range == null) {
            throw new IllegalArgumentException("range is required");
        }
        var sum = new CompensatedSum();
        for (int i = range.startInclusive(); i < range.endExclusive(); i++) {
            double x = (i + 0.5) / range.steps();
            sum.add(4.0 / (1.0 + x * x));
        }
        return new PartialResult(range, sum.value());
    }

    public static double sequential(int steps) {
        return compute(new Range(steps, 0, 0, steps)).sum() / steps;
    }

    /**
     * Принимает все части в любом порядке; проверяет точное каноническое разбиение, суммирует по
     * partIndex и делит на steps. Повтор результата здесь является ошибкой.
     */
    public static double aggregate(int steps, int parts, Collection<PartialResult> results) {
        List<Range> expected = partition(steps, parts);
        if (results == null || results.size() != parts) {
            throw new IllegalArgumentException("exactly parts results are required");
        }
        var ordered = new PartialResult[parts];
        for (PartialResult result : results) {
            if (result == null || result.range().partIndex() >= parts) {
                throw new IllegalArgumentException("unexpected result");
            }
            int index = result.range().partIndex();
            if (!result.range().equals(expected.get(index)) || ordered[index] != null) {
                throw new IllegalArgumentException("wrong range or duplicate part");
            }
            ordered[index] = result;
        }
        var sum = new CompensatedSum();
        for (PartialResult result : ordered) {
            if (result == null) {
                throw new IllegalArgumentException("missing part");
            }
            sum.add(result.sum());
        }
        double value = sum.value() / steps;
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("non-finite integral");
        }
        return value;
    }

    private static void validateSteps(int steps) {
        if (steps < 1 || steps > MAX_STEPS) {
            throw new IllegalArgumentException("steps must be in [1, 1000000000]");
        }
    }

    // Компенсация Кэхэна сохраняет точность при большом N и разном числе частей.
    private static final class CompensatedSum {
        private double sum;
        private double correction;

        void add(double value) {
            double adjusted = value - correction;
            double next = sum + adjusted;
            correction = (next - sum) - adjusted;
            sum = next;
        }

        double value() {
            return sum;
        }
    }
}
