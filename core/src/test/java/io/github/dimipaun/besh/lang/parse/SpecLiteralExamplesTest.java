package io.github.dimipaun.besh.lang.parse;

import static io.github.dimipaun.besh.lang.parse.ParseSupport.sx;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The examples of the spec's "Record Literals: Syntax Examples". */
class SpecLiteralExamplesTest {

    @Test
    void textVersusRecord() {
        assertThat(sx("echo 'hello'                         # text line")).isEqualTo("S(C(echo 'hello'))");
        assertThat(sx("echo {\"name\": \"alice\", \"age\": 31}    # record, parsed at parse time"))
                .isEqualTo("S(C(echo {\"name\": \"alice\", \"age\": 31}))");
    }

    @Test
    void sameCharactersTwoMeanings() {
        assertThat(sx("echo '{\"name\": \"alice\"}'    # text")).isEqualTo("S(C(echo '{\"name\": \"alice\"}'))");
        assertThat(sx("echo {\"name\": \"alice\"}      # record")).isEqualTo("S(C(echo {\"name\": \"alice\"}))");
    }

    @Test
    void pipingLiteralsIntoTheToolbox() {
        assertThat(sx("echo {\"name\": \"alice\", \"age\": 31} | select name"))
                .isEqualTo("S(P(C(echo {\"name\": \"alice\", \"age\": 31}) | C(select name)))");
        assertThat(sx("echo [{\"n\": 1}, {\"n\": 2}, {\"n\": 3}] | grep --where 'n > 1'"))
                .isEqualTo("S(P(C(echo [{\"n\": 1}, {\"n\": 2}, {\"n\": 3}]) | C(grep --where 'n > 1')))");
    }

    @Test
    void variablesAndInterpolation() {
        assertThat(sx("user={\"name\": \"alice\", \"role\": \"admin\"}\necho {\"who\": $user.name, \"when\": $(date)}"))
                .isEqualTo("S(A(user={\"name\": \"alice\", \"role\": \"admin\"}); C(echo {\"who\": $user.name, \"when\": $(S(C(date)))}))");
    }

    @Test
    void explicitSpreadAndSplit() {
        assertThat(sx("for u in $(list-users); do echo $u.name; done"))
                .isEqualTo("S(FOR(u in $(S(C(list-users))); S(C(echo $u.name))))");
        assertThat(sx("audit-log ...$ids                      # spread")).isEqualTo("S(C(audit-log ...$ids))");
        assertThat(sx("audit-log ...$(split ',' \"$csv\")        # split then spread"))
                .isEqualTo("S(C(audit-log ...$(S(C(split ',' \"$csv\")))))");
    }

    @Test
    void parseTimeError() {
        assertThat(ParseSupport.fail("echo {\"name\": \"alice\", \"age\": }     # error").getMessage())
                .contains("expected value after ':'").endsWith("1:31");
    }

    @Test
    void firstVersionFeatures() {
        assertThat(sx("echo $?")).isEqualTo("S(C(echo $?))");
        assertThat(sx("# comment only\n")).isEqualTo("S()");
    }
}
