package io.github.dimipaun.besh.toolbox.convert;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.api.Record;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** Text to records: whitespace fields f1.. by default, or CSV, JSON lines, a delimiter or a pattern. */
@Command(name = "t2r", description = "Turn text lines into records")
@Accepts(InputKind.TEXT)
@Emits(OutputKind.RECORDS)
public class T2r implements ShellCommand {
    @Option(names = "--csv", description = "Split each line as CSV (no quoted line breaks)") boolean csv;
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
        if (json && (header || fields != null)) {
            out.err("t2r: --json takes its field names from the JSON");
            return 2;
        }
        if (delimiter != null && delimiter.isEmpty()) {
            out.err("t2r: the delimiter must not be empty");
            return 2;
        }
        Pattern re = null;
        String[] groupNames = null;
        if (pattern != null) {
            try {
                re = Pattern.compile(pattern);
            } catch (PatternSyntaxException e) {
                out.err("t2r: bad pattern: " + e.getDescription());
                return 2;
            }
            String[] gn = new String[re.matcher("").groupCount()];
            re.namedGroups().forEach((n, i) -> gn[i - 1] = n);
            groupNames = gn;
        }
        List<String> names = fields;
        boolean headerPending = header;
        int status = 0;
        for (String line; (line = in.readLine()) != null;) {
            if (ctx.isCancelled()) return 1;
            if (line.isBlank()) continue;
            List<String> values;
            try {
                if (json) {
                    if (!emitJson(line, out)) return 0;
                    continue;
                } else if (re != null) {
                    if (line.length() > ctx.limits().maxRegexInputLength()) {
                        out.err("t2r: line longer than the regex input limit");
                        status = 1;
                        continue;
                    }
                    Matcher m = re.matcher(new DeadlineCharSequence(line, ctx.deadline(), ctx::isCancelled));
                    if (!m.find()) {
                        out.err("t2r: line does not match the pattern: " + line);
                        status = 1;
                        continue;
                    }
                    values = new ArrayList<>();
                    for (int i = 1; i <= m.groupCount(); i++) values.add(m.group(i) == null ? "" : m.group(i));
                } else {
                    values = split(line);
                }
            } catch (DeadlineCharSequence.Timeout e) {
                out.err("t2r: " + e.getMessage());
                return 1;
            }
            if (headerPending) {
                names = values;
                headerPending = false;
                continue;
            }
            Map<String, Object> rec = new LinkedHashMap<>();
            for (int i = 0; i < values.size(); i++) {
                String n = names != null && i < names.size() ? names.get(i)
                        : groupNames != null && groupNames[i] != null ? groupNames[i] : "f" + (i + 1);
                rec.put(n, values.get(i));
            }
            if (!out.emit(new OrderedRecord(rec, false))) return 0;
        }
        return status;
    }

    private List<String> split(String line) {
        if (csv) return csvCells(line);
        if (delimiter != null) return List.of(line.split(Pattern.quote(delimiter), -1));
        return List.of(line.strip().split("\\s+"));
    }

    @SuppressWarnings("unchecked")
    private static boolean emitJson(String line, Output out) {
        try {
            Object v = R2t.JSON.readValue(line, Object.class);
            for (Object e : v instanceof List<?> l ? l : List.of(v)) {
                if (!(e instanceof Map)) throw new IllegalArgumentException("not an object");
                if (!out.emit(new OrderedRecord((Map<String, Object>) e, false))) return false;
            }
        } catch (Exception e) {
            out.err("t2r: line is not a JSON object or array of objects: " + line);
        }
        return true;
    }

    private static List<String> csvCells(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') { sb.append('"'); i++; }
                else if (c == '"') quoted = false;
                else sb.append(c);
            } else if (c == '"') quoted = true;
            else if (c == ',') { cells.add(sb.toString()); sb.setLength(0); }
            else sb.append(c);
        }
        cells.add(sb.toString());
        return cells;
    }
}
