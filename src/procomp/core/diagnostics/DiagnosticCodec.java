package procomp.core.diagnostics;

import procomp.core.common.DomainError;
import procomp.core.common.Json;
import procomp.core.common.JsonValue;
import procomp.core.common.Result;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Pure NDJSON line codec for {@link DiagnosticEvent}.
 */
public final class DiagnosticCodec {

    private DiagnosticCodec() {}

    public static JsonValue.JsonObject toJsonObject(DiagnosticEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        Map<String, JsonValue> map = new LinkedHashMap<>();
        map.put("v", Json.num(DiagnosticEvent.SCHEMA_VERSION));
        map.put("ts", Json.str(event.ts().toString()));
        map.put("runId", Json.str(event.runId()));
        map.put("category", Json.str(event.category().label()));
        event.target().ifPresent(t -> map.put("target", Json.str(t)));

        switch (event) {
            case DiagnosticEvent.SessionStarted s -> {
                map.put("type", Json.str("session_started"));
                map.put("modality", Json.str(s.modality()));
                map.put("invocation", Json.str(s.invocation()));
                map.put("osName", Json.str(s.osName()));
                map.put("osArch", Json.str(s.osArch()));
                map.put("javaVersion", Json.str(s.javaVersion()));
            }
            case DiagnosticEvent.SessionFinished s -> {
                map.put("type", Json.str("session_finished"));
                map.put("modality", Json.str(s.modality()));
                map.put("invocation", Json.str(s.invocation()));
                map.put("statusCode", Json.num(s.statusCode()));
                map.put("durationMs", Json.num(s.durationMs()));
                s.error().ifPresent(e -> map.put("error", Json.str(e)));
            }
            case DiagnosticEvent.CommandExecuted c -> {
                map.put("type", Json.str("command"));
                map.put("kind", Json.str(c.kind().label()));
                c.workingDir().ifPresent(wd -> map.put("workingDir", Json.str(wd)));
                List<JsonValue> argvVals = new ArrayList<>(c.argv().size());
                for (String a : c.argv()) {
                    argvVals.add(Json.str(a));
                }
                map.put("argv", Json.arr(argvVals));
                Map<String, JsonValue> envObj = new LinkedHashMap<>();
                for (Map.Entry<String, String> entry : c.envDisplay().entrySet()) {
                    envObj.put(entry.getKey(), Json.str(entry.getValue()));
                }
                map.put("env", Json.obj(envObj));
                c.stdoutLog().ifPresent(p -> map.put("stdoutLog", Json.str(p)));
                c.stderrLog().ifPresent(p -> map.put("stderrLog", Json.str(p)));
                c.pid().ifPresent(p -> map.put("pid", Json.num(p)));
                c.exitCode().ifPresent(ec -> map.put("exitCode", Json.num(ec)));
                map.put("durationMs", Json.num(c.durationMs()));
                c.error().ifPresent(e -> map.put("error", Json.str(e)));
            }
            case DiagnosticEvent.HttpExchange h -> {
                map.put("type", Json.str("http"));
                map.put("method", Json.str(h.method()));
                map.put("url", Json.str(h.url()));
                h.statusCode().ifPresent(sc -> map.put("statusCode", Json.num(sc)));
                map.put("durationMs", Json.num(h.durationMs()));
                h.error().ifPresent(e -> map.put("error", Json.str(e)));
            }
            case DiagnosticEvent.DiagnosticMessage m -> {
                map.put("type", Json.str("message"));
                map.put("message", Json.str(m.message()));
                if (!m.details().isEmpty()) {
                    Map<String, JsonValue> detailsObj = new LinkedHashMap<>();
                    for (Map.Entry<String, String> entry : m.details().entrySet()) {
                        detailsObj.put(entry.getKey(), Json.str(entry.getValue()));
                    }
                    map.put("details", Json.obj(detailsObj));
                }
            }
        }
        return Json.obj(map);
    }

    public static String toJsonLine(DiagnosticEvent event) {
        return Json.stringify(toJsonObject(event));
    }

    public static Result<DiagnosticEvent, DomainError> fromJsonLine(String line) {
        Objects.requireNonNull(line, "line must not be null");
        Result<JsonValue, DomainError> parsedRes = Json.parse(line);
        if (parsedRes instanceof Result.Err<JsonValue, DomainError>(DomainError err)) {
            return Result.err(err);
        }
        JsonValue val = ((Result.Ok<JsonValue, DomainError>) parsedRes).value();
        if (!(val instanceof JsonValue.JsonObject obj)) {
            return Result.err(DomainError.of("DIAG_CORRUPT_LINE", "Expected JSON object in diagnostic log line"));
        }
        Optional<String> tsRaw = optString(obj, "ts");
        Optional<String> runId = optString(obj, "runId");
        Optional<String> catRaw = optString(obj, "category");
        Optional<String> type = optString(obj, "type");
        if (tsRaw.isEmpty() || runId.isEmpty() || catRaw.isEmpty() || type.isEmpty()) {
            return Result.err(DomainError.of("DIAG_CORRUPT_LINE", "Missing required envelope fields in diagnostic log line"));
        }
        Instant ts;
        try {
            ts = Instant.parse(tsRaw.get());
        } catch (DateTimeParseException e) {
            return Result.err(DomainError.of("DIAG_CORRUPT_LINE", "Invalid ISO-8601 timestamp: " + tsRaw.get()));
        }
        Optional<DiagnosticCategory> category = DiagnosticCategory.fromLabel(catRaw.get());
        if (category.isEmpty()) {
            return Result.err(DomainError.of("DIAG_CORRUPT_LINE", "Unknown diagnostic category: " + catRaw.get()));
        }
        Optional<String> target = optString(obj, "target");

        return switch (type.get()) {
            case "session_started" -> Result.ok(new DiagnosticEvent.SessionStarted(
                ts,
                runId.get(),
                category.get(),
                target,
                optString(obj, "modality").orElse("cli"),
                optString(obj, "invocation").orElse(""),
                optString(obj, "osName").orElse(""),
                optString(obj, "osArch").orElse(""),
                optString(obj, "javaVersion").orElse("")
            ));
            case "session_finished" -> Result.ok(new DiagnosticEvent.SessionFinished(
                ts,
                runId.get(),
                category.get(),
                target,
                optString(obj, "modality").orElse("cli"),
                optString(obj, "invocation").orElse(""),
                optInt(obj, "statusCode").orElse(0),
                optLong(obj, "durationMs").orElse(0L),
                optString(obj, "error")
            ));
            case "command" -> {
                CommandKind kind = optString(obj, "kind")
                    .flatMap(CommandKind::fromLabel)
                    .orElse(CommandKind.WORKLOAD);
                yield Result.ok(new DiagnosticEvent.CommandExecuted(
                    ts,
                    runId.get(),
                    category.get(),
                    target,
                    kind,
                    optString(obj, "workingDir"),
                    optStringList(obj, "argv"),
                    optStringMap(obj, "env"),
                    optString(obj, "stdoutLog"),
                    optString(obj, "stderrLog"),
                    optLong(obj, "pid"),
                    optInt(obj, "exitCode"),
                    optLong(obj, "durationMs").orElse(0L),
                    optString(obj, "error")
                ));
            }
            case "http" -> Result.ok(new DiagnosticEvent.HttpExchange(
                ts,
                runId.get(),
                category.get(),
                target,
                optString(obj, "method").orElse("GET"),
                optString(obj, "url").orElse(""),
                optInt(obj, "statusCode"),
                optLong(obj, "durationMs").orElse(0L),
                optString(obj, "error")
            ));
            case "message" -> Result.ok(new DiagnosticEvent.DiagnosticMessage(
                ts,
                runId.get(),
                category.get(),
                target,
                optString(obj, "message").orElse(""),
                optStringMap(obj, "details")
            ));
            default -> Result.err(DomainError.of("DIAG_CORRUPT_LINE", "Unknown diagnostic event type: " + type.get()));
        };
    }

    private static Optional<String> optString(JsonValue.JsonObject obj, String key) {
        return obj.get(key)
            .filter(v -> v instanceof JsonValue.JsonString)
            .map(v -> ((JsonValue.JsonString) v).value());
    }

    private static Optional<Long> optLong(JsonValue.JsonObject obj, String key) {
        Optional<JsonValue> val = obj.get(key);
        if (val.isEmpty() || !(val.get() instanceof JsonValue.JsonNumber num)) {
            return Optional.empty();
        }
        return num.asLong().stream().boxed().findFirst();
    }

    private static Optional<Integer> optInt(JsonValue.JsonObject obj, String key) {
        return optLong(obj, key).map(Long::intValue);
    }

    private static List<String> optStringList(JsonValue.JsonObject obj, String key) {
        Optional<JsonValue> val = obj.get(key);
        if (val.isEmpty() || !(val.get() instanceof JsonValue.JsonArray arr)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (JsonValue item : arr.elements()) {
            if (item instanceof JsonValue.JsonString s) {
                out.add(s.value());
            }
        }
        return out;
    }

    private static Map<String, String> optStringMap(JsonValue.JsonObject obj, String key) {
        Optional<JsonValue> val = obj.get(key);
        if (val.isEmpty() || !(val.get() instanceof JsonValue.JsonObject nested)) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, JsonValue> entry : nested.fields().entrySet()) {
            if (entry.getValue() instanceof JsonValue.JsonString s) {
                out.put(entry.getKey(), s.value());
            }
        }
        return out;
    }
}
