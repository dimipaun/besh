package io.github.dimipaun.besh.http.protocol.request;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.github.dimipaun.besh.http.wire.ScriptRequest;
import io.github.dimipaun.besh.spi.Limits;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Parses a request body into a {@link ScriptRequest} (docs/protocol.md, "Body framing" and "Headers"). Every limit is
 * checked on the already-bounded body; every failure is a {@link Refusal} that echoes only what the contract names.
 */
final class HeaderParser {
    private static final Pattern VAR_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern OFFSET = Pattern.compile("[0-9]{1,10}");
    private static final Set<String> FLAGS = Set.of("errexit", "nounset", "pipefail");
    private static final int MAX_PATH = 1024;
    private static final int MAX_TOKEN = 512;

    private final Limits limits;
    private final ObjectMapper json;

    HeaderParser(Limits limits) {
        this.limits = limits;
        JsonFactory f = JsonFactory.builder()
                .streamReadConstraints(StreamReadConstraints.builder()
                        .maxNestingDepth(limits.maxVarNestingDepth())
                        .maxStringLength((int) Math.min(limits.maxVariableBytes(), Integer.MAX_VALUE)).build())
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
        this.json = JsonMapper.builder(f).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    }

    ScriptRequest parse(byte[] body) {
        String s = decode(body);
        if (s.startsWith("﻿")) {
            throw Refusal.header("body must not start with a byte-order mark");
        }
        Map<String, Object> vars = new LinkedHashMap<>();
        Map<String, String> files = new LinkedHashMap<>();
        Set<String> flags = new LinkedHashSet<>();
        boolean sawSet = false;
        String confirm = null;
        String render = null;
        String complete = null;
        int completeLine = 0;
        String detach = null;
        int detachLine = 0;
        int pos = 0;
        int lineNo = 0;
        while (true) {
            int nl = s.indexOf('\n', pos);
            if (nl < 0) {
                throw Refusal.header("missing blank line after the headers");
            }
            lineNo++;
            int end = nl > pos && s.charAt(nl - 1) == '\r' ? nl - 1 : nl;
            String line = s.substring(pos, end);
            pos = nl + 1;
            if (line.isEmpty()) {
                break;
            }
            if (lineNo > limits.maxHeaderCount()) {
                throw Refusal.headerAt("too many headers", lineNo);
            }
            int colon = line.indexOf(':');
            if (colon <= 0 || colon + 1 >= line.length() || line.charAt(colon + 1) != ' ') {
                throw Refusal.headerAt("malformed header", lineNo);
            }
            String value = line.substring(colon + 2);
            switch (line.substring(0, colon)) {
                case "Var" -> var(vars, value, lineNo);
                case "File" -> file(files, value, lineNo);
                case "Set" -> {
                    if (sawSet) {
                        throw Refusal.headerAt("duplicate Set", lineNo);
                    }
                    sawSet = true;
                    flags.addAll(flags(value, lineNo));
                }
                case "Confirm" -> confirm = once(confirm, "Confirm", token(value, lineNo), lineNo);
                case "Render" -> {
                    if (!value.equals("text")) {
                        throw Refusal.headerAt("invalid Render value", lineNo);
                    }
                    render = once(render, "Render", value, lineNo);
                }
                case "Complete" -> {
                    complete = once(complete, "Complete", value, lineNo);
                    completeLine = lineNo;
                }
                case "Detach" -> {
                    if (!value.equals("true")) {
                        throw Refusal.headerAt("invalid Detach value", lineNo);
                    }
                    detach = once(detach, "Detach", value, lineNo);
                    detachLine = lineNo;
                }
                default -> throw Refusal.headerAt("unknown header", lineNo);
            }
        }
        if (detach != null && (complete != null || render != null)) {
            throw Refusal.headerAt("Detach cannot be combined with Complete or Render", detachLine);
        }
        if (s.length() - pos > limits.maxScriptLength()) {
            throw Refusal.script("script too long", null, null);
        }
        String script = s.substring(pos);
        Integer offset = null;
        if (complete != null) {
            offset = offset(complete, script, completeLine);
        }
        return new ScriptRequest(script, vars, files, flags, confirm, render != null, offset, detach != null);
    }

    private static String decode(byte[] body) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(body)).toString();
        } catch (CharacterCodingException e) {
            throw Refusal.header("body is not valid UTF-8");
        }
    }

    private static String once(String seen, String name, String value, int line) {
        if (seen != null) {
            throw Refusal.headerAt("duplicate " + name, line);
        }
        return value;
    }

    private static String token(String value, int line) {
        if (value.isEmpty() || value.length() > MAX_TOKEN) {
            throw Refusal.headerAt("invalid Confirm", line);
        }
        return value;
    }

    private void var(Map<String, Object> vars, String value, int line) {
        int eq = value.indexOf('=');
        if (eq < 0) {
            throw Refusal.headerAt("invalid Var", line);
        }
        String name = value.substring(0, eq);
        if (!VAR_NAME.matcher(name).matches()) {
            throw Refusal.headerAt("invalid Var name: " + Refusal.clip(name), line);
        }
        if (vars.containsKey(name)) {
            throw Refusal.headerAt("duplicate Var: " + name, line);
        }
        String text = value.substring(eq + 1);
        if (text.length() > limits.maxVariableBytes()
                || text.getBytes(StandardCharsets.UTF_8).length > limits.maxVariableBytes()) {
            throw Refusal.headerAt("Var too large: " + name, line);
        }
        try {
            Object v = json.readValue(text, Object.class);
            if (!finite(v)) { // 1e999 parses to Infinity: not a valid Var, and it cannot be echoed or token-hashed
                throw Refusal.headerAt("invalid Var value: " + name, line);
            }
            vars.put(name, v);
        } catch (JsonProcessingException e) {
            throw Refusal.headerAt("invalid Var value: " + name, line);
        }
    }

    private static boolean finite(Object v) {
        return switch (v) {
            case Double d -> Double.isFinite(d);
            case Float f -> Float.isFinite(f);
            case Map<?, ?> m -> m.values().stream().allMatch(HeaderParser::finite);
            case java.util.List<?> l -> l.stream().allMatch(HeaderParser::finite);
            case null, default -> true;
        };
    }

    private void file(Map<String, String> files, String value, int line) {
        String path;
        int eq;
        if (value.startsWith("\"")) {
            int close = closingQuote(value);
            if (close < 0 || close + 1 >= value.length() || value.charAt(close + 1) != '=') {
                throw Refusal.headerAt("invalid File", line);
            }
            try {
                path = json.readValue(value.substring(0, close + 1), String.class);
            } catch (JsonProcessingException e) {
                throw Refusal.headerAt("invalid File", line);
            }
            eq = close + 1;
        } else {
            eq = value.indexOf('=');
            path = eq < 0 ? "" : value.substring(0, eq);
            if (path.chars().anyMatch(c -> c <= ' ' || c > 126)) { // a space or non-ASCII name is written as a JSON string
                throw Refusal.headerAt("invalid File path", line);
            }
        }
        if (path == null || path.isEmpty() || path.length() > MAX_PATH || path.chars().anyMatch(Character::isISOControl)) {
            throw Refusal.headerAt("invalid File path", line);
        }
        if (files.containsKey(path)) {
            throw Refusal.headerAt("duplicate File: " + Refusal.clip(path), line);
        }
        files.put(path, value.substring(eq + 1));
    }

    /** Index of the quote that closes a JSON string starting at 0, or -1. */
    private static int closingQuote(String v) {
        for (int i = 1; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '"') {
                return i;
            }
        }
        return -1;
    }

    private static Set<String> flags(String value, int line) {
        Set<String> out = new LinkedHashSet<>();
        for (String f : value.split(" ", -1)) {
            if (!FLAGS.contains(f)) {
                throw Refusal.headerAt("unknown Set flag", line);
            }
            out.add(f);
        }
        return out;
    }

    private static Integer offset(String value, String script, int line) {
        if (!OFFSET.matcher(value).matches()) {
            throw Refusal.headerAt("invalid Complete offset", line);
        }
        long n = Long.parseLong(value);
        if (n > script.length() || n > 0 && n < script.length()
                && Character.isLowSurrogate(script.charAt((int) n)) && Character.isHighSurrogate(script.charAt((int) n - 1))) {
            throw Refusal.headerAt("invalid Complete offset", line);
        }
        return (int) n;
    }
}
