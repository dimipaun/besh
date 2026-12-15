package io.github.dimipaun.besh.toolbox.filter;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.api.Record;
import java.util.*;
import picocli.CommandLine.*;

/** Picks fields; {@code new=old} renames. Missing fields are omitted. */
@Command(name = "select", description = "Pick or rename fields")
@Accepts(InputKind.RECORDS)
@Emits(OutputKind.RECORDS)
public final class Select implements ShellCommand {
    @Parameters(arity = "1..*", paramLabel = "FIELD") List<String> fields;

    @Override
    public int run(Input in, Output out, Context ctx) {
        for (Record r; (r = in.read()) != null;) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (String f : fields) {
                int eq = f.indexOf('=');
                String from = eq < 0 ? f : f.substring(eq + 1);
                if (r.fields().containsKey(from)) m.put(eq < 0 ? f : f.substring(0, eq), r.fields().get(from));
            }
            if (!out.emit(new OrderedRecord(m, false))) break;
        }
        return 0;
    }
}
