package io.github.dimipaun.besh.lang.parse;

import static io.github.dimipaun.besh.lang.parse.ParseSupport.fail;
import static io.github.dimipaun.besh.lang.parse.ParseSupport.limits;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ResultSink;
import io.github.dimipaun.besh.lang.ParseException;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.parse.Background.Split;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BackgroundTest {
    private static final String NOT_HERE = "'&' is not allowed here; it can only end a script that a client sends";

    private static Optional<Split> of(String script) {
        return Background.of(script, limits(32, 100));
    }

    private static void split(String source, String script, Position ampersand, boolean single) {
        assertThat(of(source)).as(source).contains(new Split(script, ampersand, single));
    }

    @Test
    void theScriptEndsRightAfterItsLastToken() {
        split("purge $n &", "purge $n", new Position(9, 1, 10), true);
        split("purge&", "purge", new Position(5, 1, 6), true);
        split("a \\\n&", "a", new Position(4, 2, 1), true);
        split("a \\\r\n&", "a", new Position(5, 2, 1), true);
        split("a # note\n\n&", "a", new Position(10, 3, 1), true);
        split("  echo 'x ' &", "  echo 'x '", new Position(12, 1, 13), true);
    }

    @Test
    void blankLinesAndCommentsAfterTheAmpersandAreIgnored() {
        split("a & # nightly", "a", new Position(2, 1, 3), true);
        split("a &\n\n# nightly\n", "a", new Position(2, 1, 3), true);
    }

    @Test
    void tellsOneStatementFromSeveral() {
        split("a | b && c &", "a | b && c", new Position(11, 1, 12), true);
        split("if a; then b; c; fi &", "if a; then b; c; fi", new Position(20, 1, 21), true);
        split("a; &", "a;", new Position(3, 1, 4), true);
        split("a\n&", "a", new Position(2, 2, 1), true);
        split("a; b &", "a; b", new Position(5, 1, 6), false);
        split("a\nb &", "a\nb", new Position(4, 2, 3), false);
    }

    @Test
    void aScriptThatDoesNotParseCountsAsOneSoThatPlanningReportsItsError() {
        split("a; if b &", "a; if b", new Position(8, 1, 9), true);
        split("a & b &", "a & b", new Position(6, 1, 7), true);
        split("a & &", "a &", new Position(4, 1, 5), true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "a", "a && b", "a & b", "a &\nb", "a '&'", "a # &", "echo $(a &)", "&", "# only\n&", "\n &",
            "'a &", "$(a &"})
    void nothingWithoutATrailingAmpersandAfterAStatement(String script) {
        assertThat(of(script)).isEmpty();
    }

    @Test
    void aScriptOverTheLengthLimitGivesNothing() {
        assertThat(of("a".repeat(100) + "&")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"a & b", "a |& b", "each { a & }", "echo \"$(a &)\"", "\"$(a &)\"", "if a & then b; fi", "&", "a &",
            "x=[a & b]", "echo hi\na & b"})
    void theParserRefusesEveryAmpersandWhereItStands(String script) {
        ParseException e = fail(script);

        assertThat(e.position().offset()).isEqualTo(script.indexOf('&'));
        assertThat(e).hasMessage(NOT_HERE + " at " + e.position());
    }

    @Test
    void aDirectRunRefusesATrailingAmpersand() {
        List<String> errors = new ArrayList<>();
        List<Integer> statuses = new ArrayList<>();
        Shell.builder().build().run("alice", "echo a &", Map.of(), Map.of(), Set.of(), false, new ResultSink() {
            @Override public boolean record(Record r) { throw new AssertionError("ran: " + r); }
            @Override public void error(String m) { errors.add(m); }
            @Override public void file(String n, String u) { throw new AssertionError("file: " + n); }
            @Override public void end(int status, Map<String, Object> vars) { statuses.add(status); }
        });

        assertThat(errors).singleElement().asString().contains(NOT_HERE).contains("1:8");
        assertThat(statuses).singleElement().isNotEqualTo(0);
    }
}
