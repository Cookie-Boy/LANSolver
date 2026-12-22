package ru.lansolver.numerics;

import java.util.Locale;

/** Короткий локальный замер; не является сетевым экспериментом или JMH benchmark. */
public final class CoreCalibration {
    private CoreCalibration() {}

    public static void main(String[] args) {
        System.out.printf(
                "java=%s os=%s arch=%s processors=%d%n",
                System.getProperty("java.version"),
                System.getProperty("os.name"),
                System.getProperty("os.arch"),
                Runtime.getRuntime().availableProcessors());
        for (int i = 0; i < 5; i++) {
            PiIntegral.sequential(1_000_000);
        }
        System.out.println("N\trun\tseconds\tresult\tabsErrorPi");
        for (int steps : new int[] {1_000_000, 10_000_000, 100_000_000, PiIntegral.MAX_STEPS}) {
            for (int run = 1; run <= 3; run++) {
                long start = System.nanoTime();
                double result = PiIntegral.sequential(steps);
                double seconds = (System.nanoTime() - start) / 1e9;
                System.out.printf(
                        Locale.ROOT,
                        "%d\t%d\t%.6f\t%.17g\t%.17g%n",
                        steps,
                        run,
                        seconds,
                        result,
                        Math.abs(result - Math.PI));
            }
        }
    }
}
