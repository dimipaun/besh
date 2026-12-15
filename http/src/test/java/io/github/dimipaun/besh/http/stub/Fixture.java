package io.github.dimipaun.besh.http.stub;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * A parsed protocol fixture (format: docs/protocol.md, "Fixture format"). Shared by the tests that replay fixtures.
 *
 * @param name the file name without {@code .txt}
 * @param exchanges the request and response pairs, in order
 */
public record Fixture(String name, List<Exchange> exchanges) {

    public record Header(String name, String value) {
    }

    /** One request: HTTP line and headers, then the body split into Besh headers and script. */
    public record Request(String method, String path, Map<String, String> headers, List<Header> bodyHeaders, String script) {
    }

    /** One response; {@code lines} are the non-blank body lines, placeholders unresolved. */
    public record Response(int status, Map<String, String> headers, List<String> lines, boolean disconnect) {
    }

    public record Exchange(Request request, Response response) {
    }

    /** Reads every fixture under the {@code besh.fixtures} directory, sorted by name. */
    public static List<Fixture> all() {
        try (Stream<Path> files = Files.list(Path.of(System.getProperty("besh.fixtures")))) {
            return files.filter(p -> p.toString().endsWith(".txt")).sorted().map(p -> {
                String n = p.getFileName().toString();
                try {
                    return parse(n.substring(0, n.length() - 4), Files.readString(p));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static Fixture parse(String name, String text) {
        List<Exchange> out = new ArrayList<>();
        List<String> req = null;
        List<String> res = null;
        for (String line : text.split("\n", -1)) {
            if (line.startsWith(">>> ")) {
                if (res != null) {
                    out.add(exchange(name, req, res));
                    res = null;
                }
                req = new ArrayList<>(List.of(line));
            } else if (line.startsWith("<<< ")) {
                if (req == null || res != null) {
                    throw new IllegalArgumentException(name + ": response without a request: " + line);
                }
                res = new ArrayList<>(List.of(line));
            } else if (res != null) {
                res.add(line);
            } else if (req != null) {
                req.add(line);
            } else if (!line.isEmpty() && !line.startsWith("#")) {
                throw new IllegalArgumentException(name + ": text before the first '>>> ' line: " + line);
            }
        }
        if (res == null) {
            throw new IllegalArgumentException(name + ": last request has no response");
        }
        out.add(exchange(name, req, res));
        return new Fixture(name, List.copyOf(out));
    }

    private static Exchange exchange(String name, List<String> req, List<String> res) {
        return new Exchange(request(name, req), response(name, res));
    }

    private static Request request(String name, List<String> lines) {
        String[] start = lines.getFirst().substring(4).trim().split(" +", 2);
        if (start.length != 2 || start[1].isBlank()) {
            throw new IllegalArgumentException(name + ": request line needs a method and a path: " + lines.getFirst());
        }
        Map<String, String> headers = new LinkedHashMap<>();
        int i = 1;
        for (; i < lines.size() && !lines.get(i).isEmpty(); i++) {
            String[] kv = headerLine(name, lines.get(i));
            headers.put(kv[0], kv[1]);
        }
        List<String> body = trim(lines.subList(Math.min(i + 1, lines.size()), lines.size()));
        List<Header> bodyHeaders = new ArrayList<>();
        int j = 0;
        for (; j < body.size() && !body.get(j).isEmpty(); j++) {
            String[] kv = body.get(j).split(": ", 2);
            if (kv.length != 2) {
                throw new IllegalArgumentException(name + ": request body lacks the mandatory blank line before: " + body.get(j));
            }
            bodyHeaders.add(new Header(kv[0], kv[1]));
        }
        if (j == body.size()) {
            throw new IllegalArgumentException(name + ": request body lacks the mandatory blank line");
        }
        return new Request(start[0], start[1], headers, bodyHeaders, String.join("\n", body.subList(j + 1, body.size())));
    }

    private static Response response(String name, List<String> lines) {
        int status;
        try {
            status = Integer.parseInt(lines.getFirst().substring(4).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + ": response line needs a numeric status: " + lines.getFirst(), e);
        }
        Map<String, String> headers = new LinkedHashMap<>();
        int i = 1;
        for (; i < lines.size() && !lines.get(i).isEmpty(); i++) {
            String[] kv = headerLine(name, lines.get(i));
            headers.put(kv[0], kv[1]);
        }
        List<String> body = new ArrayList<>(trim(lines.subList(Math.min(i + 1, lines.size()), lines.size())));
        boolean disconnect = !body.isEmpty() && body.getLast().equals("!disconnect");
        if (disconnect) {
            body.removeLast();
        }
        return new Response(status, headers, List.copyOf(body), disconnect);
    }

    private static String[] headerLine(String name, String line) {
        String[] kv = line.split(": ", 2);
        if (kv.length != 2) {
            throw new IllegalArgumentException(name + ": HTTP header line must be 'Name: value' (colon and space): " + line);
        }
        return kv;
    }

    private static List<String> trim(List<String> lines) {
        int end = lines.size();
        while (end > 0 && lines.get(end - 1).isEmpty()) {
            end--;
        }
        return lines.subList(0, end);
    }
}
