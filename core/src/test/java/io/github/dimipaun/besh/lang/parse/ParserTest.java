package io.github.dimipaun.besh.lang.parse;

import static io.github.dimipaun.besh.lang.parse.ParseSupport.parse;
import static io.github.dimipaun.besh.lang.parse.ParseSupport.sx;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.lang.ast.Node;
import org.junit.jupiter.api.Test;

class ParserTest {

    @Test
    void commandWithArguments() {
        assertThat(sx("echo a 'b c' \"d e\"")).isEqualTo("S(C(echo a 'b c' \"d e\"))");
    }

    @Test
    void pipesAreFlatPipelines() {
        assertThat(sx("ls | grep x | select a")).isEqualTo("S(P(C(ls) | C(grep x) | C(select a)))");
    }

    @Test
    void listsAreLeftAssociative() {
        assertThat(sx("a && b || c")).isEqualTo("S(OR(AND(C(a), C(b)), C(c)))");
        assertThat(sx("a || b && c")).isEqualTo("S(AND(OR(C(a), C(b)), C(c)))");
        assertThat(sx("a | b && c | d")).isEqualTo("S(AND(P(C(a) | C(b)), P(C(c) | C(d))))");
    }

    @Test
    void semicolonSeparatesStatements() {
        assertThat(sx("a; b && c; d")).isEqualTo("S(C(a); AND(C(b), C(c)); C(d))");
    }

    @Test
    void assignments() {
        assertThat(sx("x=1")).isEqualTo("S(A(x=1))");
        assertThat(sx("x=")).isEqualTo("S(A(x=))");
        assertThat(sx("x=a\"b\"$c")).isEqualTo("S(A(x=a\"b\"$c))");
        assertThat(sx("x=$(date)")).isEqualTo("S(A(x=$(S(C(date)))))");
        assertThat(sx("u={\"n\": \"a\"}")).isEqualTo("S(A(u={\"n\": \"a\"}))");
        assertThat(sx("ids=[1, 2, 3]; y=[{\"a\": $x}]$z")).isEqualTo("S(A(ids=[1, 2, 3]); A(y=[{\"a\": $x}]$z))");
        assertThat(sx("echo x=1")).isEqualTo("S(C(echo x=1))");
    }

    @Test
    void variablesAndSubstitution() {
        assertThat(sx("echo $a $u.name.first ${a.b} $? \"x$a.b-$(date)\""))
                .isEqualTo("S(C(echo $a $u.name.first ${a.b} $? \"x$a.b-$(S(C(date)))\"))");
        assertThat(sx("echo $(a | b; c)")).isEqualTo("S(C(echo $(S(P(C(a) | C(b)); C(c)))))");
    }

    @Test
    void quotingRules() {
        assertThat(sx("echo '$a # b' \"\\$a \\\" \\\\\" a#b")).isEqualTo("S(C(echo '$a # b' \"$a \" \\\" a#b))");
        assertThat(sx("echo 'a'\"b\"c")).isEqualTo("S(C(echo 'a'\"b\"c))");
    }

    @Test
    void redirections() {
        assertThat(sx("cat < @in > @out")).isEqualTo("S(C(cat <L:@in >L:@out))");
        assertThat(sx("cat < name > obj")).isEqualTo("S(C(cat <O:name >O:obj))");
        assertThat(sx("cat >@out x")).isEqualTo("S(C(cat x >L:@out))");
        assertThat(sx("cat > 'my-obj'")).isEqualTo("S(C(cat >O:'my-obj'))");
        Node.Command c = (Node.Command) parse("cat > @out").statements().get(0);
        assertThat(c.redirects().get(0).local()).isTrue();
        assertThat(c.redirects().get(0).position().column()).isEqualTo(5);
    }

    @Test
    void pathArguments() {
        assertThat(sx("cat @a/b.txt")).isEqualTo("S(C(cat @a/b.txt))");
        assertThat(sx("echo a@b")).isEqualTo("S(C(echo a@b))");
    }

    @Test
    void ifElifElseFi() {
        assertThat(sx("if a; then b; fi")).isEqualTo("S(IF(C(a), S(C(b)), -))");
        assertThat(sx("if a | b; then c; else d; fi")).isEqualTo("S(IF(P(C(a) | C(b)), S(C(c)), S(C(d))))");
        assertThat(sx("if a; then b; elif c; then d; elif e; then f; else g; fi"))
                .isEqualTo("S(IF(C(a), S(C(b)), S(IF(C(c), S(C(d)), S(IF(C(e), S(C(f)), S(C(g))))))))");
        assertThat(sx("if a && b; then c; fi && d")).isEqualTo("S(AND(IF(AND(C(a), C(b)), S(C(c)), -), C(d)))");
        assertThat(sx("if a; b; then c; fi")).isEqualTo("S(IF(S(C(a); C(b)), S(C(c)), -))");
    }

    @Test
    void forAndWhile() {
        assertThat(sx("for u in $(list-users); do echo $u.name; done"))
                .isEqualTo("S(FOR(u in $(S(C(list-users))); S(C(echo $u.name))))");
        assertThat(sx("for x in a 'b' ...$l; do echo $x; done")).isEqualTo("S(FOR(x in a 'b' ...$l; S(C(echo $x))))");
        assertThat(sx("for x in ; do a; done")).isEqualTo("S(FOR(x in; S(C(a))))");
        assertThat(sx("while test $n; do a; b; done")).isEqualTo("S(WHILE(C(test $n), S(C(a); C(b))))");
        assertThat(sx("if a; then for x in 1 2; do b; done; fi"))
                .isEqualTo("S(IF(C(a), S(FOR(x in 1 2; S(C(b)))), -))");
    }

    @Test
    void eachBlocks() {
        assertThat(sx("ls | each { echo $name | cat }")).isEqualTo("S(P(C(ls) | C(each {S(P(C(echo $name) | C(cat)))})))");
        assertThat(sx("x | each { each { y } }")).isEqualTo("S(P(C(x) | C(each {S(C(each {S(C(y))}))})))");
        assertThat(sx("x | each {\n a\n b\n}")).isEqualTo("S(P(C(x) | C(each {S(C(a); C(b))})))");
    }

    @Test
    void spreadAndLiterals() {
        assertThat(sx("audit-log ...$ids")).isEqualTo("S(C(audit-log ...$ids))");
        assertThat(sx("audit-log ...$(split ',' \"$csv\")")).isEqualTo("S(C(audit-log ...$(S(C(split ',' \"$csv\")))))");
        assertThat(sx("echo {\"a\": [1, {\"b\": null}], 'c': true}")).isEqualTo("S(C(echo {\"a\": [1, {\"b\": null}], 'c': true}))");
        assertThat(sx("echo [...$a, 2]")).isEqualTo("S(C(echo [...$a, 2]))");
        assertThat(sx("echo {\"s\": \"a\\n\\u0041 $x\"}")).isEqualTo("S(C(echo {\"s\": \"a\nA $x\"}))");
    }

    @Test
    void recordSourceHeadsAPipeline() {
        assertThat(sx("[{\"n\": 1}, $r] | grep x")).isEqualTo("S(P([{\"n\": 1}, $r] | C(grep x)))");
    }

    @Test
    void positionsAreOneBased() {
        Node.Pipeline p = (Node.Pipeline) parse("echo a\n  ls | wc").statements().get(1);
        assertThat(p.position().line()).isEqualTo(2);
        assertThat(p.position().column()).isEqualTo(3);
        assertThat(p.position().offset()).isEqualTo(9);
    }
}
