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
 * numbers print as is, null as {@code null}, a missing field as blank, and nested values as compact JSON.
 */
public final class TableRenderer implements Renderer {
    private static final String GAP = "  ";

    @Override
    public String render(List<Record> records) {
        StringBuilder sb = new StringBuilder();
        List<Record> run = new ArrayList<>();
        for (Record r : records) {
            if (r.isText()) {
                table(run, sb);
                run.clear();
                sb.append(r.line()).append('\n');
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
        List<String> names = List.copyOf(cols);
        List<String[]> cells = new ArrayList<>();
        cells.add(names.toArray(new String[0]));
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
                width[i] = Math.max(width[i], line[i].length());
            }
        }
        for (String[] line : cells) {
            StringBuilder row = new StringBuilder();
            for (int i = 0; i < line.length; i++) {
                if (i > 0) {
                    row.append(GAP);
                }
                row.append(line[i]).append(" ".repeat(width[i] - line[i].length()));
            }
            sb.append(row.toString().stripTrailing()).append('\n');
        }
    }

    private static String cell(Object v) {
        return v instanceof java.util.Collection || v instanceof java.util.Map ? JsonRenderer.json(v) : String.valueOf(v);
    }
}
