package ru.lanmeter.server.telemetry;

import static ru.lanmeter.server.telemetry.Model.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.MediaType;

import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Строгая проверка до создания типизированных значений, без преобразования строк и boolean в числа.
 */
public final class Contract {
    public static final int MAX_BODY = 256 * 1024;
    private static final long MAX_BYTES = 9007199254740991L;
    private static final Pattern UUID =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    private static final Pattern TIME =
            Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,3})?Z");
    private static final DateTimeFormatter OUTPUT_TIME =
            new DateTimeFormatterBuilder().appendInstant(3).toFormatter();
    private static final JsonMapper JSON =
            JsonMapper.builder(
                            JsonFactory.builder()
                                    .streamReadConstraints(
                                            StreamReadConstraints.builder()
                                                    .maxNumberLength(MAX_BODY)
                                                    .maxStringLength(MAX_BODY)
                                                    .maxNestingDepth(32)
                                                    .build())
                                    .build())
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .build();

    private Contract() {}

    public static String uuid(String value) {
        if (value == null || !UUID.matcher(value).matches())
            throw ApiException.bad("Ожидается lowercase UUID v4");
        return value;
    }

    public static Instant time(String value) {
        if (value == null || !TIME.matcher(value).matches())
            throw ApiException.bad("Ожидается UTC timestamp с точностью до миллисекунд");
        try {
            Instant parsed = Instant.parse(value);
            // Instant.parse принимает секунды координации и 24:00; для сохранения миллисекунд они
            // неоднозначны.
            if (!parsed.toString().startsWith(value.substring(0, 19)))
                throw ApiException.bad("Недопустимый timestamp");
            return parsed;
        } catch (java.time.DateTimeException e) {
            throw ApiException.bad("Недопустимый timestamp");
        }
    }

    public static String format(Instant value) {
        return OUTPUT_TIME.format(value);
    }

    public static JsonNode body(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > MAX_BODY)
            throw new ApiException(413, "PAYLOAD_TOO_LARGE", "Тело больше 256 KiB");
        try {
            var type =
                    MediaType.parseMediaType(
                            request.getContentType() == null ? "" : request.getContentType());
            if (!type.getType().equals("application")
                    || !type.getSubtype().equals("json")
                    || (type.getCharset() != null
                            && !type.getCharset().equals(StandardCharsets.UTF_8)))
                throw new IllegalArgumentException();
        } catch (IllegalArgumentException e) {
            throw new ApiException(
                    415, "UNSUPPORTED_MEDIA_TYPE", "Требуется application/json UTF-8");
        }
        byte[] bytes = request.getInputStream().readNBytes(MAX_BODY + 1);
        if (bytes.length > MAX_BODY)
            throw new ApiException(413, "PAYLOAD_TOO_LARGE", "Тело больше 256 KiB");
        try {
            String text =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes))
                            .toString();
            JsonNode value = JSON.readTree(text);
            if (value == null) throw ApiException.bad("Пустой JSON");
            return value;
        } catch (CharacterCodingException | tools.jackson.core.JacksonException e) {
            throw ApiException.bad("Некорректный JSON UTF-8");
        }
    }

    private static void object(JsonNode n, String... fields) {
        if (n == null || !n.isObject()) throw ApiException.bad("Ожидается объект JSON");
        Set<String> expected = Set.of(fields);
        if (n.size() != expected.size() || !new HashSet<>(n.propertyNames()).equals(expected))
            throw ApiException.bad("Отсутствующее или неизвестное поле JSON");
    }

    private static String text(JsonNode n, int min, int max, boolean nullable) {
        if (nullable && n.isNull()) return null;
        if (!n.isString()) throw ApiException.bad("Ожидается строка");
        String s = n.asString();
        int length = s.codePointCount(0, s.length());
        if (length < min || length > max) throw ApiException.bad("Недопустимая длина строки");
        return s;
    }

    private static BigDecimal number(JsonNode n, boolean nullable) {
        if (nullable && n.isNull()) return null;
        if (!n.isNumber()) throw ApiException.bad("Ожидается число");
        try {
            return n.decimalValue().stripTrailingZeros();
        } catch (ArithmeticException e) {
            throw ApiException.bad("Непредставимое число");
        }
    }

    private static Long integer(JsonNode n, long min, long max, boolean nullable) {
        BigDecimal v = number(n, nullable);
        if (v == null) return null;
        try {
            long result = v.longValueExact();
            if (result < min || result > max) throw ApiException.bad("Число вне диапазона");
            return result;
        } catch (ArithmeticException e) {
            throw ApiException.bad("Ожидается целое в допустимом диапазоне");
        }
    }

    private static Long bytes(JsonNode n) {
        return integer(n, 0, MAX_BYTES, true);
    }

    private static void ordered(Long a, Long b) {
        if (a != null && b != null && a > b)
            throw ApiException.bad("Нарушен порядок счётчиков памяти/тома");
    }

    private static void positive(Long n) {
        if (n != null && n == 0) throw ApiException.bad("Общая ёмкость должна быть больше нуля");
    }

    public static NodeInfo info(JsonNode n) {
        object(
                n,
                "hostname",
                "os",
                "osVersion",
                "architecture",
                "logicalCpuCount",
                "collectorVersion");
        String os = text(n.get("os"), 1, 16, false),
                arch = text(n.get("architecture"), 1, 16, false);
        if (!Set.of("windows", "linux").contains(os) || !arch.equals("amd64"))
            throw ApiException.bad("Неподдерживаемая ОС/архитектура");
        Long count = integer(n.get("logicalCpuCount"), 1, 65536, true);
        return new NodeInfo(
                text(n.get("hostname"), 1, 255, false),
                os,
                text(n.get("osVersion"), 0, 255, true),
                arch,
                count == null ? null : count.intValue(),
                text(n.get("collectorVersion"), 1, 64, false));
    }

    public static Measurement measurement(JsonNode n) {
        object(n, "measurementId", "measuredAt", "cpu", "memory", "filesystems");
        String id = uuid(text(n.get("measurementId"), 36, 36, false));
        String at = format(time(text(n.get("measuredAt"), 1, 32, false)));
        JsonNode c = n.get("cpu");
        object(c, "usagePercent", "sampleDurationMs");
        BigDecimal usage = number(c.get("usagePercent"), true);
        if (usage != null && (usage.signum() < 0 || usage.compareTo(BigDecimal.valueOf(100)) > 0))
            throw ApiException.bad("CPU вне 0–100");
        Cpu cpu = new Cpu(usage, integer(c.get("sampleDurationMs"), 100, 600000, false).intValue());
        JsonNode r = n.get("memory");
        object(r, "totalBytes", "availableBytes", "freeBytes");
        Memory memory =
                new Memory(
                        bytes(r.get("totalBytes")),
                        bytes(r.get("availableBytes")),
                        bytes(r.get("freeBytes")));
        positive(memory.totalBytes());
        ordered(memory.availableBytes(), memory.totalBytes());
        ordered(memory.freeBytes(), memory.totalBytes());
        JsonNode fs = n.get("filesystems");
        List<Filesystem> volumes = null;
        if (!fs.isNull()) {
            if (!fs.isArray() || fs.size() > 128)
                throw ApiException.bad("Ожидается до 128 томов или null");
            volumes = new ArrayList<>();
            Set<String> mounts = new HashSet<>();
            for (JsonNode f : fs) {
                object(
                        f,
                        "mountPoint",
                        "device",
                        "fsType",
                        "totalBytes",
                        "freeBytes",
                        "availableBytes");
                Filesystem v =
                        new Filesystem(
                                text(f.get("mountPoint"), 1, 4096, false),
                                text(f.get("device"), 0, 4096, true),
                                text(f.get("fsType"), 0, 64, true),
                                bytes(f.get("totalBytes")),
                                bytes(f.get("freeBytes")),
                                bytes(f.get("availableBytes")));
                if (!mounts.add(v.mountPoint()))
                    throw ApiException.bad("Точка монтирования повторяется");
                positive(v.totalBytes());
                ordered(v.availableBytes(), v.freeBytes());
                ordered(v.freeBytes(), v.totalBytes());
                ordered(v.availableBytes(), v.totalBytes());
                volumes.add(v);
            }
            volumes = List.copyOf(volumes);
        }
        return new Measurement(id, at, cpu, memory, volumes);
    }
}
