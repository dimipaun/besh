package io.github.dimipaun.besh.toolbox.convert;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.api.Record;
import java.util.*;
import io.github.dimipaun.besh.util.RegexBudgetExceeded;
import io.github.dimipaun.besh.util.RegexGuard;
import io.github.dimipaun.besh.util.RegexSyntaxException;
import io.github.dimipaun.besh.util.SafeRegex;
import java.util.regex.Pattern;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * Text to records: whitespace fields f1.. by default, or CSV, JSON lines, a delimiter or a pattern (RE2 syntax).
 * A line that is too long for, or too complex for, the pattern is reported and skipped and the run ends with status 1
 * (grep stops with 2 instead). A line longer than {@code maxVariableBytes}, or a JSON line with too many tokens or
 * too deep, is reported and skipped the same way. An explicit name that equals a generated {@code fN}, or any
 * duplicate name, is an error (status 2); a bad header line also stops with status 2.
 */
@Command(name = "t2r", description = "Turn text lines into records")
@Accepts(InputKind.TEXT)
@Emits(OutputKind.RECORDS)
public class T2r implements ShellCommand {
    @Option(names = "--csv", description = "Split each line as CSV (quoted cells may contain line breaks)") boolean csv;
    @Option(names = "--json", description = "Each line is a JSON object, or an array of objects") boolean json;
    @Option(names = {"-d", "--delimiter"}, description = "Split on this literal delimiter") String delimiter;
    @Option(names = "--pattern", description = "Regex; capture groups become fields, named groups give names") String pattern;
    @Option(names = "--fields", split = ",", description = "Field names, in order") List<String> fields;
    @Option(names = "--header", description = "Take the field names from the first line") boolean header;

    @Override
    public int run(Input in, Output out, Context ctx) {
        if ((csv ? 1 : 0) + (json ? 1 : 0) + (delimiter != null ? 1 : 0) + (pattern != null ? 1 : 0) > 1) {
            out.err("t2r: use at most one of --csv, --json, --delimiter and --pattern");
            return 2;
        }
        if (header && fields != null) {
            out.err("t2r: use either --header or --fields");
            return 2;
        }
        if (json && (header || fields != null)) {
            out.err("t2r: --json takes its field names from the JSON");
            return 2;
        }
        if (delimiter != null && delimiter.isEmpty()) {
            out.err("t2r: the delimiter must not be empty");
            return 2;
        }
        if (fields != null && hasDuplicates(fields)) {
            out.err("t2r: duplicate field name in --fields");
            return 2;
        }
        SafeRegex re = null;
        List<String> groupNames = null;
        if (pattern != null) {
            try {
                re = SafeRegex.compile(pattern, 0);
            } catch (RegexSyntaxException e) {
                out.err("t2r: bad pattern (RE2 syntax, at most 4096 characters: no backreferences, lookaround or possessive quantifiers)");
                return 2;
            }
            groupNames = re.groupNames();
        }
        var jsonLine = !json ? null : new com.fasterxml.jackson.databind.ObjectMapper(
                com.fasterxml.jackson.core.JsonFactory.builder().streamReadConstraints(
                        com.fasterxml.jackson.core.StreamReadConstraints.builder()
                                .maxNestingDepth(Math.max(ctx.limits().maxVarNestingDepth(), ctx.limits().maxLiteralNestingDepth()))
                                .maxTokenCount(Math.max(1, ctx.limits().maxVariableBytes() / io.github.dimipaun.besh.record.RecordSize.ELEMENT))
                                .build()).build())
                .readerFor(Object.class).with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        List<String> names = fields;
        boolean headerPending = header;
        int status = 0;
        java.util.ArrayDeque<String> pending = new java.util.ArrayDeque<>(); // an input line may hold \r or \n: each part is a line
        for (String line; (line = nextLine(in, pending, csv)) != null;) {
            if (ctx.isCancelled()) return ConvertCommands.CANCELLED;
            if (line.isBlank()) continue;
            if (line.length() > ctx.limits().maxVariableBytes()) {
                out.err("t2r: line exceeds the size limit");
                if (headerPending) return 2;
                status = 1;
                continue;
            }
            List<String> values;
            if (json) {
                int st = emitJson(jsonLine, line, out);
                if (st < 0) return 0;
                status = Math.max(status, st);
                continue;
            } else if (re != null) {
                try {
                    values = RegexGuard.groups(re, line, ctx.deadline(), ctx::isCancelled, ctx.limits().maxRegexInputLength());
                } catch (RegexBudgetExceeded e) {
                    if (e.deadlineExceeded() || e.cancelled()) {
                        out.err("t2r: " + (e.cancelled() ? "cancelled" : "deadline exceeded") + " during pattern match");
                        return ConvertCommands.CANCELLED;
                    }
                    out.err(e.tooLong() ? "t2r: line too long for the pattern" : "t2r: pattern too complex for this line");
                    if (headerPending) return 2;
                    status = 1;
                    continue;
                }
                if (values == null) {
                    out.err("t2r: line does not match the pattern");
                    if (headerPending) return 2;
                    status = 1;
                    continue;
                }
            } else {
                values = split(line);
                if (values == null) {
                    out.err("t2r: unterminated quote in CSV line");
                    if (headerPending) return 2;
                    status = 1;
                    continue;
                }
            }
            if (headerPending) {
                if (hasDuplicates(values)) {
                    out.err("t2r: duplicate field name in the header line");
                    return 2;
                }
                names = values;
                headerPending = false;
                continue;
            }
            Map<String, Object> rec = new LinkedHashMap<>();
            for (int i = 0; i < values.size(); i++) {
                String n = names != null && i < names.size() ? names.get(i)
                        : groupNames != null && groupNames.get(i) != null ? groupNames.get(i) : "f" + (i + 1);
                if (rec.putIfAbsent(n, values.get(i)) != null) {
                    out.err("t2r: two fields get the same name");
                    return 2;
                }
            }
            if (!out.emit(new OrderedRecord(rec, false))) return 0;
        }
        return status;
    }

    private static boolean hasDuplicates(List<String> l) {
        return new HashSet<>(l).size() != l.size();
    }

    private static String nextLine(io.github.dimipaun.besh.api.Input in, java.util.ArrayDeque<String> pending, boolean csv) {
        while (pending.isEmpty()) {
            String l = in.readLine();
            if (l == null) return null;
            if (csv) csvRows(l, pending); // r2t quotes cells holding a line break: split only outside quotes
            else l.lines().forEach(pending::add); // String.lines(): \n, \r and \r\n, the same rule as LineEndReader
        }
        return pending.poll();
    }

    /** Splits at every line end outside quotes, tracking quotes as {@link #csvCells} does; an unterminated quote keeps the rest as one piece. */
    private static void csvRows(String l, java.util.ArrayDeque<String> out) {
        boolean quoted = false;
        boolean start = true;
        int from = 0;
        for (int i = 0; i < l.length(); i++) {
            char c = l.charAt(i);
            int eol = quoted ? 0 : io.github.dimipaun.besh.util.LineEndReader.lengthAt(l, i);
            if (eol > 0) {
                out.add(l.substring(from, i));
                i += eol - 1;
                from = i + 1;
                start = true;
                continue;
            }
            if (quoted) {
                if (c == '"' && i + 1 < l.length() && l.charAt(i + 1) == '"') i++;
                else if (c == '"') quoted = false;
            } else if (c == '"' && start) quoted = true;
            start = !quoted && c == ',';
        }
        if (from < l.length()) out.add(l.substring(from));
    }

    private List<String> split(String line) {
        if (csv) return csvCells(line);
        if (delimiter != null) return List.of(line.split(Pattern.quote(delimiter), -1));
        return List.of(line.strip().split("\\s+"));
    }

    /** Returns 0 on success, 1 for a bad line, -1 when downstream stopped. */
    @SuppressWarnings("unchecked")
    private static int emitJson(com.fasterxml.jackson.databind.ObjectReader reader, String line, Output out) {
        try {
            Object v = reader.readValue(line);
            for (Object e : v instanceof List<?> l ? l : List.of(v)) {
                if (!(e instanceof Map)) throw new IllegalArgumentException("not an object");
                if (!out.emit(new OrderedRecord((Map<String, Object>) e, false))) return -1;
            }
            return 0;
        } catch (Exception e) {
            out.err("t2r: line is not a JSON object or array of objects");
            return 1;
        }
    }

    /** RFC 4180 leniently: a quote opens a quoted cell only at the cell start; elsewhere it is literal. Null if unterminated. */
    private static List<String> csvCells(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean quoted = false;
        boolean start = true;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') { sb.append('"'); i++; }
                else if (c == '"') quoted = false;
                else sb.append(c);
            } else if (c == '"' && start) quoted = true;
            else if (c == ',') { cells.add(sb.toString()); sb.setLength(0); start = true; continue; }
            else sb.append(c);
            start = false;
        }
        if (quoted) return null;
        cells.add(sb.toString());
        return cells;
    }
}
