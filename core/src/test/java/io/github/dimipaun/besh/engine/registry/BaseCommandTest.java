package io.github.dimipaun.besh.engine.registry;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.api.Record;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class BaseCommandTest {
    @Test
    void outForwardsFormattedToPrintAndEmitDelegates() {
        List<String> lines = new ArrayList<>();
        List<Record> recs = new ArrayList<>();
        Output o = new Output() {
            public boolean emit(Record r) { recs.add(r); return true; }
            public boolean print(String l) { lines.add(l); return true; }
            public void err(String m) { }
        };
        var cmd = new BaseCommand() {
            protected int execute() {
                out("%s-%d", "a", 1);
                emit(Record.of("k", 1));
                return 7;
            }
        };
        assertThat(cmd.run(null, o, null)).isEqualTo(7);
        assertThat(lines).containsExactly("a-1");
        assertThat(recs).hasSize(1);
    }
}
