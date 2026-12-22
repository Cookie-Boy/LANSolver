package ru.lanmeter.server.telemetry;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import java.io.StringWriter;
import java.math.BigDecimal;
import java.time.Instant;

class AnalysisRulesTest {
    @Test
    void exactGapBoundaryAndUnevenObservationsHaveEqualWeights() {
        var start = Instant.parse("2026-12-18T03:00:00Z");
        var values = new AnalysisSummary(30);
        values.add(start, BigDecimal.ZERO, 0L);
        values.add(start.plusSeconds(30), new BigDecimal("25"), null);
        values.add(start.plusMillis(60001), new BigDecimal("50"), 100L);
        var result = values.finish("test", start, start.plusSeconds(61), start.plusSeconds(62));
        assertEquals(1, result.gapCount());
        assertEquals(new BigDecimal("30.001"), result.maxGapSeconds());
        assertEquals(0, new BigDecimal("25").compareTo(result.cpu().mean()));
        assertEquals(0, new BigDecimal("50").compareTo(result.ramAvailable().mean()));
        assertEquals(1, result.ramAvailable().unknownCount());
    }

    @Test
    void csvNeutralizesAllFormulaPrefixesIncludingWhitespaceAndFormatting() throws Exception {
        for (String dangerous :
                new String[] {
                    "=1+1", "+1", "-1", "@SUM(A1)", "\t=1", "\r\n+1", "\u2003@x", "\ufeff=-1"
                }) {
            var out = new StringWriter();
            Object[] cells = new Object[22];
            cells[0] = dangerous;
            HistoryCsv.row(out, cells);
            assertTrue(
                    out.toString().startsWith("\"'" + dangerous.replace("\"", "\"\"")), dangerous);
        }
        var out = new StringWriter();
        Object[] cells = new Object[22];
        cells[0] = "/том,\"имя\"\nновая строка";
        cells[5] = 0;
        HistoryCsv.row(out, cells);
        assertTrue(out.toString().startsWith("\"/том,\"\"имя\"\"\nновая строка\""));
        assertTrue(out.toString().contains(",\"0\","));
        assertTrue(out.toString().endsWith("\r\n"));
    }
}
