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
import io.github.dimipaun.besh.staging.InMemoryFileStager;
import io.github.dimipaun.besh.toolbox.convert.ConvertCommands;
import io.github.dimipaun.besh.toolbox.filter.FilterCommands;
import io.github.dimipaun.besh.toolbox.logic.LogicCommands;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;

/**
 * Assembles a {@link Shell}. The built-ins (convert, filter, logic) are always registered. Defaults: deny-all
 * authorizer, logging auditor, {@link DefaultLimits#defaults()}, the synchronous executor, and an in-memory stager
 * built from the same {@link Limits} the shell uses (a host that mounts a staging endpoint uses {@code shell.stager()}).
 */
public final class ShellBuilder {
    private final DefaultCommandRegistry registry = new DefaultCommandRegistry();
    private Authorizer authorizer = new DenyAllAuthorizer();
    private Auditor auditor = new LoggingAuditor();
    private Limits limits;
    private FileStager stager;
    private Executor executor = new SyncExecutor();
    private ContextPropagator propagator = task -> task;

    ShellBuilder() {
        ConvertCommands.all().forEach(registry::register);
        FilterCommands.all().forEach(registry::register);
        LogicCommands.all().forEach(registry::register);
    }

    /** Registers a host command class (a {@link ShellCommand} with a picocli {@code @Command}). */
    public ShellBuilder command(Class<? extends ShellCommand> type) {
        registry.register(type);
        return this;
    }

    /** Registers every command a provider supplies. */
    public ShellBuilder commands(CommandProvider provider) {
        registry.register(provider);
        return this;
    }

    /** Registers every provider {@link java.util.ServiceLoader} finds. */
    public ShellBuilder discoverProviders() {
        java.util.ServiceLoader.load(CommandProvider.class).forEach(registry::register);
        return this;
    }

    /** Sets who may run what; the default denies everything. A throwing authorizer denies. */
    public ShellBuilder authorizer(Authorizer authorizer) {
        this.authorizer = Objects.requireNonNull(authorizer, "authorizer");
        return this;
    }

    /** Sets where audit entries go. */
    public ShellBuilder auditor(Auditor auditor) {
        this.auditor = Objects.requireNonNull(auditor, "auditor");
        return this;
    }

    /** Sets the bounds for the parser, planner, interpreter and the default stager. */
    public ShellBuilder limits(Limits limits) {
        this.limits = Objects.requireNonNull(limits, "limits");
        return this;
    }

    /** Sets the stager; the default is in-memory (test-grade). */
    public ShellBuilder stager(FileStager stager) {
        this.stager = Objects.requireNonNull(stager, "stager");
        return this;
    }

    /** Sets how pipelines run; the default is {@link SyncExecutor}. */
    public ShellBuilder executor(Executor executor) {
        this.executor = Objects.requireNonNull(executor, "executor");
        return this;
    }

    /** Carries host thread-bound state onto the engine thread that runs a request. */
    public ShellBuilder contextPropagator(ContextPropagator propagator) {
        this.propagator = Objects.requireNonNull(propagator, "propagator");
        return this;
    }

    /** Builds the shell. */
    public Shell build() {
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
