package ru.lansolver.numerics;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import ru.lansolver.numerics.PiIntegral.PartialResult;
import ru.lansolver.numerics.PiIntegral.Range;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

class PiIntegralTest {
    private static final double DISCRETE_TOLERANCE = 1e-10;

    @Test
    void minimumAndHandCalculatedMidpoints() {
        assertEquals(List.of(new Range(1, 0, 0, 1)), PiIntegral.partition(1, 1));
        assertEquals(3.2, PiIntegral.sequential(1));
        // x=1/4 и x=3/4: независимый ориентир для двух прямоугольников.
        assertEquals((64.0 / 17 + 64.0 / 25) / 2, PiIntegral.sequential(2));
        assertEquals(3.2, PiIntegral.aggregate(1, 1, calculate(1, 1)));
    }

    @Test
    void remainderIsAssignedWithoutGapsOrOverlaps() {
        assertEquals(
                List.of(new Range(10, 0, 0, 4), new Range(10, 1, 4, 7), new Range(10, 2, 7, 10)),
                PiIntegral.partition(10, 3));
        assertCoverage(128, 128);
        assertCoverage(10, 1);
    }

    @Test
    void exhaustiveSmallPartitionsAndSeededLargePartitions() {
        for (int steps = 1; steps <= 256; steps++) {
            for (int parts = 1; parts <= Math.min(steps, PiIntegral.MAX_PARTS); parts++) {
                assertCoverage(steps, parts);
            }
        }
        var random = new Random(20261222);
        for (int i = 0; i < 500; i++) {
            assertCoverage(1 + random.nextInt(PiIntegral.MAX_STEPS), 1 + random.nextInt(128));
        }
        assertCoverage(PiIntegral.MAX_STEPS, 1);
        assertCoverage(PiIntegral.MAX_STEPS, 128);
    }

    @Test
    void rejectsInvalidParametersAtEveryEntryPoint() {
        for (int steps :
                new int[] {Integer.MIN_VALUE, -1, 0, PiIntegral.MAX_STEPS + 1, Integer.MAX_VALUE}) {
            assertThrows(IllegalArgumentException.class, () -> PiIntegral.sequential(steps));
            assertThrows(IllegalArgumentException.class, () -> PiIntegral.partition(steps, 1));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> PiIntegral.aggregate(steps, 1, List.of()));
            assertThrows(IllegalArgumentException.class, () -> new Range(steps, 0, 0, 1));
        }
        for (int parts : new int[] {Integer.MIN_VALUE, -1, 0, 129, Integer.MAX_VALUE}) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> PiIntegral.validateParameters(1000, parts));
            assertThrows(IllegalArgumentException.class, () -> PiIntegral.partition(1000, parts));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> PiIntegral.aggregate(1000, parts, List.of()));
        }
        assertThrows(IllegalArgumentException.class, () -> PiIntegral.partition(3, 4));
        PiIntegral.validateParameters(PiIntegral.MAX_STEPS, PiIntegral.MAX_PARTS);
    }

    @Test
    void rejectsInvalidRangesAndNullComputation() {
        for (int[] range :
                new int[][] {
                    {-1, 0, 1}, {128, 0, 1}, {0, -1, 1}, {0, 0, 0}, {0, 2, 1}, {0, 0, 11}
                }) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new Range(10, range[0], range[1], range[2]));
        }
        assertThrows(IllegalArgumentException.class, () -> PiIntegral.compute(null));
    }

    @Test
    void partialSumIsUnnormalizedAndTiedToItsRange() {
        Range range = new Range(4, 1, 1, 3);
        PartialResult result = PiIntegral.compute(range);
        assertEquals(range, result.range());
        assertEquals(4 / (1 + 0.375 * 0.375) + 4 / (1 + 0.625 * 0.625), result.sum());
    }

    @Test
    void rejectsNonFiniteAndImpossibleSums() {
        Range range = new Range(10, 0, 0, 4);
        for (double value :
                new double[] {
                    Double.NaN,
                    Double.POSITIVE_INFINITY,
                    Double.NEGATIVE_INFINITY,
                    -0.0,
                    -1,
                    7.99,
                    16.01
                }) {
            assertThrows(IllegalArgumentException.class, () -> new PartialResult(range, value));
        }
        assertThrows(IllegalArgumentException.class, () -> new PartialResult(null, 3));
        // Проверка границ суммы не является повторным вычислением результата worker.
        assertEquals(8, new PartialResult(range, 8).sum());
        assertEquals(16, new PartialResult(range, 16).sum());
    }

    @Test
    void rejectsMissingExtraDuplicateAndNullParts() {
        List<PartialResult> valid = calculate(10, 3);
        assertThrows(IllegalArgumentException.class, () -> PiIntegral.aggregate(10, 3, null));
        assertRejected(10, 3, List.of());
        assertRejected(10, 3, valid.subList(0, 2));
        assertRejected(10, 3, List.of(valid.get(0), valid.get(1), valid.get(2), valid.get(2)));
        assertRejected(10, 3, List.of(valid.get(0), valid.get(0), valid.get(2)));
        var withNull = new ArrayList<>(valid);
        withNull.set(1, null);
        assertRejected(10, 3, withNull);
    }

    @Test
    void rejectsForeignOverlappingGappedAndRenumberedRanges() {
        List<PartialResult> valid = calculate(10, 3);
        for (Range wrong :
                List.of(
                        new Range(11, 1, 4, 7),
                        new Range(10, 1, 3, 7),
                        new Range(10, 1, 5, 7),
                        new Range(10, 1, 4, 8),
                        new Range(10, 2, 4, 7),
                        new Range(10, 3, 4, 7))) {
            var changed = new ArrayList<>(valid);
            changed.set(1, PiIntegral.compute(wrong));
            assertRejected(10, 3, changed);
        }
        assertRejected(10, 3, calculate(10, 2));
    }

    @Test
    void aggregatesByPartIndexRegardlessOfArrivalOrder() {
        var results = calculate(1001, 128);
        double expected = PiIntegral.aggregate(1001, 128, results);
        Collections.shuffle(results, new Random(4));
        assertEquals(expected, PiIntegral.aggregate(1001, 128, results));
        Collections.reverse(results);
        assertEquals(expected, PiIntegral.aggregate(1001, 128, results));
    }

    @Test
    void partitionListIsImmutable() {
        var ranges = PiIntegral.partition(10, 3);
        assertThrows(UnsupportedOperationException.class, () -> ranges.clear());
    }

    @Test
    void smallAndDemonstrationSizesMatchDiscreteReferenceAndPi() {
        for (int steps : new int[] {1, 2, 7, 128, 999, 1000, 1001, 10_000, 1_000_003}) {
            double reference = PiIntegral.sequential(steps);
            // Отдельный простой цикл проверяет и выбор точек, и нормировку.
            double independent = 0;
            for (int i = 0; i < steps; i++) {
                double midpoint = (2.0 * i + 1) / (2.0 * steps);
                independent += 4 / (1 + midpoint * midpoint) / steps;
            }
            assertEquals(independent, reference, DISCRETE_TOLERANCE, "N=" + steps);
            for (int parts : new int[] {1, 2, 3, 7, Math.min(steps, 128)}) {
                if (parts > steps) {
                    continue;
                }
                double combined = PiIntegral.aggregate(steps, parts, calculate(steps, parts));
                assertEquals(
                        reference, combined, DISCRETE_TOLERANCE, "N=" + steps + ", K=" + parts);
                if (steps >= 1000) {
                    assertTrue(Math.abs(combined - Math.PI) < 1e-6, "N=" + steps);
                }
            }
        }
    }

    @Test
    void upperSupportedSizeMeetsBothTolerances() {
        int steps = PiIntegral.MAX_STEPS;
        double sequential = PiIntegral.sequential(steps);
        assertTrue(Math.abs(sequential - Math.PI) < 1e-6);
        for (int parts : new int[] {127, 128}) {
            double combined = PiIntegral.aggregate(steps, parts, calculate(steps, parts));
            assertEquals(sequential, combined, DISCRETE_TOLERANCE);
            assertTrue(Math.abs(combined - Math.PI) < 1e-6);
            System.out.printf(
                    "MAX_STEPS=%d K=%d discreteError=%.17g piError=%.17g%n",
                    steps, parts, Math.abs(combined - sequential), Math.abs(combined - Math.PI));
        }
    }

    private static ArrayList<PartialResult> calculate(int steps, int parts) {
        var results = new ArrayList<PartialResult>();
        for (Range range : PiIntegral.partition(steps, parts)) {
            results.add(PiIntegral.compute(range));
        }
        return results;
    }

    private static void assertRejected(int steps, int parts, List<PartialResult> results) {
        assertThrows(
                IllegalArgumentException.class, () -> PiIntegral.aggregate(steps, parts, results));
    }

    private static void assertCoverage(int steps, int parts) {
        var ranges = PiIntegral.partition(steps, parts);
        assertEquals(parts, ranges.size());
        int end = 0;
        long count = 0;
        for (int i = 0; i < parts; i++) {
            Range range = ranges.get(i);
            assertEquals(steps, range.steps());
            assertEquals(i, range.partIndex());
            assertEquals(end, range.startInclusive());
            int length = range.endExclusive() - range.startInclusive();
            assertTrue(length == steps / parts || length == steps / parts + 1);
            assertTrue(length > 0);
            count += length;
            end = range.endExclusive();
        }
        assertEquals(steps, end);
        assertEquals(steps, count);
    }
}
