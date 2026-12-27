package io.github.dimipaun.besh.http.demo;

import io.github.dimipaun.besh.security.DefaultLimits;
import java.io.IOException;
import java.io.OutputStream;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** {@link Demo} as a process, for the JavaScript client's tests: prints its URL and serves until standard input closes. */
@Command(name = "demo")
public final class DemoMain implements Callable<Integer> {
    @Option(names = "--origin", description = "An origin whose pages may call the server; repeatable.")
    Set<String> origins = Set.of();

    @Override
    public Integer call() throws IOException {
        try (Demo demo = Demo.start(DefaultLimits.defaults(), Demo.errorsLast(), Duration.ofMillis(1500), origins)) {
            System.out.println("BESH_URL=" + demo.base() + "/besh");
            System.in.transferTo(OutputStream.nullOutputStream());
        }
        return 0;
    }

    public static void main(String[] args) {
        System.exit(new CommandLine(new DemoMain()).execute(args));
    }
}
