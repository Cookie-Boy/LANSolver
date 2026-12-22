package ru.lanmeter.server.telemetry;

import java.io.IOException;
import java.io.Writer;
import java.util.regex.Pattern;

/** RFC 4180 с UTF-8 BOM; снимки и тома разделены, пустое поле означает неизвестное. */
final class HistoryCsv {
    static final String[] HEADER = {
        "record_type",
        "node_id",
        "measurement_id",
        "received_at_utc",
        "measured_at_utc",
        "cpu_usage_percent",
        "cpu_sample_duration_ms",
        "ram_total_bytes",
        "ram_available_bytes",
        "ram_free_bytes",
        "filesystems_state",
        "mount_point",
        "device",
        "fs_type",
        "fs_total_bytes",
        "fs_free_bytes",
        "fs_available_bytes",
        "window_from_utc",
        "window_to_utc",
        "snapshot_at_utc",
        "measurement_count",
        "filesystem_count"
    };
    private static final Pattern FORMULA =
            Pattern.compile("^[\\p{Z}\\s\\p{C}]*[=+@-]", Pattern.UNICODE_CHARACTER_CLASS);

    static void row(Writer out, Object... cells) throws IOException {
        if (cells.length != HEADER.length) throw new IllegalArgumentException("CSV column count");
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) out.write(',');
            String text = cells[i] == null ? "" : cells[i].toString();
            if (FORMULA.matcher(text).find()) text = "'" + text;
            out.write('"');
            out.write(text.replace("\"", "\"\""));
            out.write('"');
        }
        out.write("\r\n");
    }
}
