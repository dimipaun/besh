package io.github.dimipaun.besh.util;

import java.io.IOException;
import java.io.Reader;

/**
 * The one line rule for text read back from staged files and uploads: {@code \r\n} and a lone {@code \r} are read as a
 * single {@code \n}, so every splitter downstream (which splits on {@code \n} only) agrees with {@code cat}. U+2028,
 * U+2029 and U+0085 are not line ends.
 */
public final class LineEndReader extends Reader {
    /** Length of the line end at {@code s[i]}: 2 for {@code \r\n}, 1 for {@code \n} or a lone {@code \r}, else 0. */
    public static int lengthAt(CharSequence s, int i) {
        char c = s.charAt(i);
        if (c == '\n') {
            return 1;
        }
        return c == '\r' ? (i + 1 < s.length() && s.charAt(i + 1) == '\n' ? 2 : 1) : 0;
    }

    private final Reader in;
    private boolean skipLf; // the last char handed on was a CR: a LF right after it is the same line end

    public LineEndReader(Reader in) {
        this.in = in;
    }

    @Override
    public int read(char[] buf, int off, int len) throws IOException {
        if (len == 0) {
            return 0;
        }
        while (true) {
            int n = in.read(buf, off, len);
            if (n < 0) {
                return -1;
            }
            int w = off;
            for (int i = off; i < off + n; i++) {
                char c = buf[i];
                if (skipLf && c == '\n') {
                    skipLf = false;
                    continue;
                }
                skipLf = c == '\r';
                buf[w++] = c == '\r' ? '\n' : c;
            }
            if (w > off) {
                return w - off;
            }
        }
    }

    @Override
    public void close() throws IOException {
        in.close();
    }
}
