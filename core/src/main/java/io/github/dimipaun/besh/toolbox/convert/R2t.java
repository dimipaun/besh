package io.github.dimipaun.besh.toolbox.convert;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.record.RecordSize;
import io.github.dimipaun.besh.util.SizeBudgetExceeded;
import java.util.*;
import java.util.regex.Pattern;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** Records to text: compact JSON lines by default, or CSV, one JSON array, or a {field} template. */
@Command(name = "r2t", description = "Render records as text")
@Accepts(InputKind.RECORDS)
@Emits(OutputKind.TEXT)
public class R2t implements ShellCommand {
    static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^{}]+)}");

    @Option(names = "--csv", description = "CSV with a header row from the first record") boolean csv;
    @Option(names = "--json", description = "One JSON array holding all records") boolean json;
    @Option(names = "--template", description = "A line per record, with {field} replaced by the field's value") String template;

    @Override
    public int run(Input in, Output out, Context ctx) {
        if ((csv ? 1 : 0) + (json ? 1 : 0) + (template != null ? 1 : 0) > 1) {
            out.err("r2t: use at most one of --csv, --json and --template");
            return 2;
        }
        try {
            if (!csv && !json && template == null) {
                for (String l; (l = in.readLine()) != null;) { if (ctx.isCancelled()) return ConvertCommands.CANCELLED; if (!out.print(l)) break; }
                return 0;
            }
            List<Object> all = new ArrayList<>();
            long held = 0; // --json keeps every row until the end
            try {
            List<String> header = null;
            for (Record r; (r = in.read()) != null;) {
                if (ctx.isCancelled()) return ConvertCommands.CANCELLED;
                if (json) {
                    if (all.size() >= ctx.limits().maxBufferedRows()) {
                        out.err("r2t: more than " + ctx.limits().maxBufferedRows() + " records for --json");
                        return 1;
                    }
                    long cost = RecordSize.cost(r, ctx.limits());
                    if (!ctx.charge(cost)) throw new SizeBudgetExceeded();
                    held += cost;
                    all.add(r.fields());
                } else if (csv) {
                    if (header == null) {
                        header = List.copyOf(r.fields().keySet());
                        if (!out.print(csvLine(header))) return 0;
                    }
                    List<Object> row = new ArrayList<>();
                    for (String h : header) row.add(r.fields().get(h));
                    if (!out.print(csvLine(row))) return 0;
                } else {
                    String line = render(r, ctx.limits().maxOutputBytes());
                    if (line == null) {
                        out.err("r2t: rendered line longer than the output limit (maxOutputBytes)");
                        return 1;
                    }
                    if (!out.print(line)) return 0;
                }
            }
            if (json) {
                if (!ctx.charge(held)) throw new SizeBudgetExceeded(); // the text built below is about as big as the rows it renders
                held *= 2;
                out.print(JSON.writeValueAsString(all));
            }
            return 0;
            } finally {
                ctx.release(held);
            }
        } catch (JsonProcessingException e) {
            out.err("r2t: a value cannot be written as JSON");
            return 1;
        }
    }

    /** Null once the line would pass {@code max} chars: k placeholders over a big value must not build k*v. */
    private String render(Record r, long max) {
        var m = PLACEHOLDER.matcher(template);
        var sb = new StringBuilder();
        while (m.find()) {
            Object v = r.fields().get(m.group(1));
            m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(v == null ? "" : text(v)));
            if (sb.length() > max) return null;
        }
        m.appendTail(sb);
        return sb.length() > max ? null : sb.toString();
    }

    private static String text(Object v) {
        if (v instanceof String s) return s;
        try {
            return JSON.writeValueAsString(v);
        } catch (JsonProcessingException e) {
            return String.valueOf(v);
        }
    }

    private static String csvLine(Collection<?> cells) {
        StringJoiner j = new StringJoiner(",");
        for (Object c : cells) {
            String s = c == null ? "" : text(c);
            j.add(s.indexOf('"') >= 0 || s.indexOf(',') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0 ? '"' + s.replace("\"", "\"\"") + '"' : s);
        }
        return j.toString();
    }
}
