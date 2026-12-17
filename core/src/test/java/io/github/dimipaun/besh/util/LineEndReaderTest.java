package io.github.dimipaun.besh.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import org.junit.jupiter.api.Test;

class LineEndReaderTest {
    private static String read(Reader r) throws IOException {
        var sb = new StringBuilder();
        for (int c = r.read(); c != -1; c = r.read()) sb.append((char) c);
        return sb.toString();
    }

    private static String norm(String s) throws IOException {
        return read(new LineEndReader(new StringReader(s)));
    }

    @Test
    void crlfAndLoneCrBecomeOneLf() throws IOException {
        assertThat(norm("a\r\nb\rc\nd")).isEqualTo("a\nb\nc\nd");
        assertThat(norm("a\n\rb")).isEqualTo("a\n\nb"); // LF then CR: two line ends
        assertThat(norm("a\r\r\nb")).isEqualTo("a\n\nb");
        assertThat(norm("\r")).isEqualTo("\n");
        assertThat(norm("\r\n")).isEqualTo("\n");
    }

    @Test
    void otherSeparatorsAreNotLineEnds() throws IOException {
        assertThat(norm("a\u2028b\u2029c\u0085d")).isEqualTo("a\u2028b\u2029c\u0085d");
    }

    @Test
    void aCrLfSplitAcrossReadsIsStillOneLineEnd() throws IOException {
        // one char per underlying read: the CR and the LF arrive separately
        Reader slow = new Reader() {
            final String s = "a\r\nb\r";
            int i;
            @Override public int read(char[] b, int o, int n) { if (i >= s.length()) return -1; b[o] = s.charAt(i++); return 1; }
            @Override public void close() { }
        };
        char[] buf = new char[8];
        var sb = new StringBuilder();
        Reader r = new LineEndReader(slow);
        for (int n; (n = r.read(buf, 0, 8)) != -1; ) sb.append(buf, 0, n);
        assertThat(sb.toString()).isEqualTo("a\nb\n");
    }
}
