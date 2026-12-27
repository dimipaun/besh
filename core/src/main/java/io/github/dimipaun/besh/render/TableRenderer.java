package io.github.dimipaun.besh.render;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.spi.Renderer;

/**
 * Renders records as an aligned text table. Text records print plainly; a run of structured records
 * becomes one table whose columns are the union of field names in first-seen order. Strings and
 * numbers and booleans print as is, null as {@code null}, a missing field as blank, and every other value
 * (maps, lists, arrays, objects) as compact JSON.
 *
 * <p>Output is safe to show on a terminal: C0 controls, DEL and C1 controls (U+0080-U+009F) in field
 * values are escaped as {@code \n}, {@code \r}, {@code \t} or {@code \u001b}-style, so a value can
 * neither break a row nor inject ANSI/OSC sequences. Text-record lines get the same treatment except
 * that a plain tab is kept.
 *
 * <p>Column widths count code points, not terminal columns: wide (CJK, emoji) and combining characters
 * may misalign the table.
 */
public final class TableRenderer implements Renderer {
    private static final String GAP = "  ";

    /** Creates the renderer. */
    public TableRenderer() {
    }

    @Override
    public String render(List<Record> records) {
        StringBuilder sb = new StringBuilder();
        List<Record> run = new ArrayList<>();
        for (Record r : records) {
            if (r.isText()) {
                table(run, sb);
                run.clear();
                sb.append(escape(r.line(), true)).append('\n');
            } else {
                run.add(r);
            }
        }
        table(run, sb);
        return sb.toString();
    }

    private static void table(List<Record> rows, StringBuilder sb) {
        if (rows.isEmpty()) {
            return;
        }
        Set<String> cols = new LinkedHashSet<>();
        rows.forEach(r -> cols.addAll(r.fields().keySet()));
        if (cols.isEmpty()) {
            return; // records without fields have nothing to tabulate
        }
        List<String> names = List.copyOf(cols);
        List<String[]> cells = new ArrayList<>();
        cells.add(names.stream().map(n -> escape(n, false)).toArray(String[]::new));
        for (Record r : rows) {
            String[] line = new String[names.size()];
            for (int i = 0; i < line.length; i++) {
                String n = names.get(i);
                line[i] = r.fields().containsKey(n) ? cell(r.fields().get(n)) : "";
            }
            cells.add(line);
        }
        int[] width = new int[names.size()];
        for (String[] line : cells) {
            for (int i = 0; i < line.length; i++) {
                width[i] = Math.max(width[i], width(line[i]));
            }
        }
        for (String[] line : cells) {
            StringBuilder row = new StringBuilder();
            for (int i = 0; i < line.length; i++) {
                if (i > 0) {
                    row.append(GAP);
                }
                row.append(line[i]).append(" ".repeat(width[i] - width(line[i])));
            }
            while (row.length() > 0 && row.charAt(row.length() - 1) == ' ') row.setLength(row.length() - 1); // padding only, not other whitespace
            sb.append(row).append('\n');
        }
    }

    private static int width(String s) {
        return s.codePointCount(0, s.length());
    }

    private static String cell(Object v) {
        boolean plain = v == null || v instanceof String || v instanceof Number || v instanceof Boolean;
        return escape(plain ? String.valueOf(v) : JsonRenderer.json(v), false);
    }

    private static String escape(String s, boolean keepTab) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\t' && keepTab) {
                sb.append(c);
            } else if (c == '\n') {
                sb.append("\\n");
            } else if (c == '\r') {
                sb.append("\\r");
            } else if (c == '\t') {
                sb.append("\\t");
            } else if (c < 0x20 || (c >= 0x7f && c <= 0x9f)) {
                sb.append(String.format("\\u%04x", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
