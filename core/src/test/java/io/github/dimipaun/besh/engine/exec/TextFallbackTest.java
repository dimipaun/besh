package io.github.dimipaun.besh.engine.exec;

import static io.github.dimipaun.besh.engine.exec.Fakes.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;

@Timeout(value = 10, threadMode = ThreadMode.SEPARATE_THREAD)
class TextFallbackTest {
    @Test
    void linesViewRendersStructuredRecordsAsCompactJson() {
        List<String> seen = new ArrayList<>();
        var reader = (io.github.dimipaun.besh.api.ShellCommand) (in, out, c) -> {
            for (String l = in.readLine(); l != null; l = in.readLine()) {
                seen.add(l);
            }
            return 0;
        };
        var producer = (io.github.dimipaun.besh.api.ShellCommand) (in, out, c) -> {
            out.emit(Record.of("name", "a b", "n", 1, "tags", List.of("x", "y")));
            out.print("plain text");
            return 0;
        };
        for (var exec : List.of(new SyncExecutor(), new VirtualThreadExecutor())) {
            seen.clear();
            exec.execute(List.of(stage(producer), stage(reader)), new Sink(), false);
            assertThat(seen).containsExactly("{\"name\":\"a b\",\"n\":1,\"tags\":[\"x\",\"y\"]}", "plain text");
        }
    }
}
