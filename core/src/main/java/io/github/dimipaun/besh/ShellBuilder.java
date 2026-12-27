package io.github.dimipaun.besh;

import io.github.dimipaun.besh.api.CommandProvider;
import io.github.dimipaun.besh.api.Executor;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.engine.exec.SyncExecutor;
import io.github.dimipaun.besh.engine.registry.DefaultCommandRegistry;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.security.DenyAllAuthorizer;
import io.github.dimipaun.besh.security.LoggingAuditor;
import io.github.dimipaun.besh.spi.Auditor;
import io.github.dimipaun.besh.spi.Authorizer;
import io.github.dimipaun.besh.spi.ContextPropagator;
import io.github.dimipaun.besh.spi.FileStager;
import io.github.dimipaun.besh.spi.Limits;
import io.github.dimipaun.besh.spi.ParsePolicy;
import io.github.dimipaun.besh.staging.InMemoryFileStager;
import io.github.dimipaun.besh.toolbox.convert.ConvertCommands;
import io.github.dimipaun.besh.toolbox.filter.FilterCommands;
import io.github.dimipaun.besh.toolbox.logic.LogicCommands;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;

/**
 * Assembles a {@link Shell}. The built-ins (convert, filter, logic) are always registered. Defaults: deny-all
 * authorizer, logging auditor, {@link DefaultLimits#defaults()}, the synchronous executor, and an in-memory stager
 * built from the same {@link Limits} the shell uses (a host that mounts a staging endpoint uses {@code shell.stager()}).
 *
 * <p>Command classes and names are checked in {@link #build()}, so the setters may be called in any order.
 */
public final class ShellBuilder {
    private final List<Class<? extends ShellCommand>> commands = new ArrayList<>();
    private final List<Map.Entry<String, String>> renames = new ArrayList<>();
    private ParsePolicy parsePolicy;
    private Authorizer authorizer = new DenyAllAuthorizer();
    private Auditor auditor = new LoggingAuditor();
    private Limits limits;
    private FileStager stager;
    private Executor executor = new SyncExecutor();
    private ContextPropagator propagator = task -> task;

    ShellBuilder() {
    }

    /**
     * Adds a host command class.
     *
     * @param type a {@link ShellCommand} with a picocli {@code @Command}
     * @return this builder
     */
    public ShellBuilder command(Class<? extends ShellCommand> type) {
        commands.add(Objects.requireNonNull(type, "type"));
        return this;
    }

    /**
     * Adds every command a provider supplies.
     *
     * @param provider the provider
     * @return this builder
     */
    public ShellBuilder commands(CommandProvider provider) {
        commands.addAll(provider.commands());
        return this;
    }

    /**
     * Adds every command of every provider {@link ServiceLoader} finds.
     *
     * @return this builder
     */
    public ShellBuilder discoverProviders() {
        ServiceLoader.load(CommandProvider.class).forEach(this::commands);
        return this;
    }

    /**
     * Gives a built-in another name, for a host that has its own command with that name. The built-in is then
     * reachable only under the new name. {@code each} cannot be renamed: its block syntax is tied to the name.
     *
     * <p>Authorizer rules go by name: a rule that allowed the built-in {@code from} now allows the host's own
     * command {@code from}, so review the rules for both names.
     *
     * @param from the built-in's original name
     * @param to its new name; {@link #build()} fails if it is taken
     * @return this builder
     */
    public ShellBuilder renameBuiltin(String from, String to) {
        renames.add(Map.entry(from, to));
        return this;
    }

    /**
     * Sets how the arguments of host commands are parsed; built-ins keep the strict parser. The default is that
     * strict parser for host commands too.
     *
     * @param policy the policy
     * @return this builder
     */
    public ShellBuilder parsePolicy(ParsePolicy policy) {
        this.parsePolicy = Objects.requireNonNull(policy, "policy");
        return this;
    }

    /**
     * Sets who may run what; the default denies everything. A throwing authorizer denies.
     *
     * @param authorizer the authorizer
     * @return this builder
     */
    public ShellBuilder authorizer(Authorizer authorizer) {
        this.authorizer = Objects.requireNonNull(authorizer, "authorizer");
        return this;
    }

    /**
     * Sets where audit entries go; the default is {@link LoggingAuditor}.
     *
     * @param auditor the auditor
     * @return this builder
     */
    public ShellBuilder auditor(Auditor auditor) {
        this.auditor = Objects.requireNonNull(auditor, "auditor");
        return this;
    }

    /**
     * Sets the bounds for the parser, planner, interpreter and the default stager; the default is
     * {@link DefaultLimits#defaults()}. A stager set with {@link #stager} keeps its own limits.
     *
     * @param limits the limits
     * @return this builder
     */
    public ShellBuilder limits(Limits limits) {
        this.limits = Objects.requireNonNull(limits, "limits");
        return this;
    }

    /**
     * Sets the stager; the default is in-memory (test-grade).
     *
     * @param stager the stager
     * @return this builder
     */
    public ShellBuilder stager(FileStager stager) {
        this.stager = Objects.requireNonNull(stager, "stager");
        return this;
    }

    /**
     * Sets how pipelines run; the default is {@link SyncExecutor}.
     *
     * @param executor the executor
     * @return this builder
     */
    public ShellBuilder executor(Executor executor) {
        this.executor = Objects.requireNonNull(executor, "executor");
        return this;
    }

    /**
     * Carries host thread-bound state onto the engine thread that runs a request; the default carries none.
     *
     * @param propagator the propagator
     * @return this builder
     */
    public ShellBuilder contextPropagator(ContextPropagator propagator) {
        this.propagator = Objects.requireNonNull(propagator, "propagator");
        return this;
    }

    /**
     * Builds the shell. May be called again; each shell has its own set of commands.
     *
     * @return the shell
     * @throws IllegalArgumentException if a class is not a command, a name or alias is taken, a rename is not
     *         possible, the parse policy fails to configure a command, or a command has an interactive option that
     *         cannot be bound as an ordinary one (see {@link ParsePolicy})
     */
    public Shell build() {
        List<Class<? extends ShellCommand>> builtins = new ArrayList<>(ConvertCommands.all());
        builtins.addAll(FilterCommands.all());
        builtins.addAll(LogicCommands.all());
        DefaultCommandRegistry registry = new DefaultCommandRegistry(parsePolicy).registerBuiltins(builtins, renames);
        commands.forEach(registry::register);
        Limits l = limits != null ? limits : DefaultLimits.defaults();
        FileStager s = stager;
        if (s == null) {
            byte[] key = new byte[32];
            new SecureRandom().nextBytes(key);
            s = new InMemoryFileStager(key, l, "http://localhost/staging", Duration.ofMinutes(15), Clock.systemUTC());
        }
        return new Shell(registry, authorizer, auditor, l, s, executor, propagator);
    }
}
