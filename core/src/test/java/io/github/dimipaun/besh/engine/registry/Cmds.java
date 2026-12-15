package io.github.dimipaun.besh.engine.registry;

import io.github.dimipaun.besh.api.*;
import java.util.List;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** Test commands. */
final class Cmds {
    private Cmds() {
    }

    enum Role { ADMIN, USER }

    @Command(name = "greet", description = "Greets")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.RECORDS)
    @Confirm("Really greet?")
    public static class Greet extends BaseCommand {
        @Option(names = {"-n", "--name"}, description = "who") String name;
        @Option(names = "--role", description = "the role") Role role;
        @Option(names = "--mode", completionCandidates = Modes.class) String mode;
        @Parameters(arity = "0..*") List<String> rest;
        @Option(names = "--help", usageHelp = true) boolean help;
        @Option(names = "--version", versionHelp = true) boolean version;

        @Override
        protected int execute() {
            out("hello %s", name);
            return 0;
        }
    }

    @Command(name = "envy")
    public static class Env implements ShellCommand {
        @Option(names = "--h", description = "home ${env:HOME}") String h;

        public int run(Input in, Output out, Context ctx) {
            return 0;
        }
    }

    static class Modes implements Iterable<String> {
        public java.util.Iterator<String> iterator() {
            return List.of("fast", "slow").iterator();
        }
    }

    @Command(name = "plain")
    public static class Plain implements ShellCommand {
        public int run(Input in, Output out, Context ctx) {
            return 0;
        }
    }

    public static class Provider implements CommandProvider {
        public java.util.Collection<Class<? extends ShellCommand>> commands() {
            return List.of(Plain.class);
        }
    }
}
