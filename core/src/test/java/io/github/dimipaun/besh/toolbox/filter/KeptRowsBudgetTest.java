package io.github.dimipaun.besh.toolbox.filter;

import static io.github.dimipaun.besh.toolbox.filter.Harness.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.Meter;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.toolbox.convert.Describe;
import io.github.dimipaun.besh.util.SizeBudgetExceeded;
import io.github.dimipaun.besh.toolbox.convert.R2t;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Every command that keeps rows past the current one charges them to Context.charge and gives them back. */
class KeptRowsBudgetTest {
    private static final String BIG = "x".repeat(600);

    /** A row-keeping command, its arguments and a row source of distinct ~700-byte rows. */
    enum Keeper {
        SORT(Sort::new, new String[] {"n"}, i -> r("n", i, "pad", BIG)),
        SORT_TEXT(Sort::new, new String[] {}, i -> Record.text(BIG + i)),
        TAIL(Tail::new, new String[] {"-n", "50"}, i -> r("n", i, "pad", BIG)),
        UNIQ(Uniq::new, new String[] {"k"}, i -> r("k", BIG + i)),
        GROUP(Group::new, new String[] {"k"}, i -> r("k", BIG + i)),
        DESCRIBE(Describe::new, new String[] {}, i -> r(BIG + i, 1)),
        R2T_JSON(R2t::new, new String[] {"--json"}, i -> r("n", i, "pad", BIG));

        final Supplier<ShellCommand> make;
        final String[] args;
        final IntFunction<Record> row;

        Keeper(Supplier<ShellCommand> make, String[] args, IntFunction<Record> row) {
            this.make = make;
            this.args = args;
            this.row = row;
        }

        List<Record> rows(int n) {
            List<Record> l = new ArrayList<>();
            for (int i = 0; i < n; i++) l.add(row.apply(i));
            return l;
        }
    }

    @ParameterizedTest @EnumSource(Keeper.class)
    void overBudgetStopsTheRunWithTheSizeBudgetException(Keeper k) {
        Meter m = new Meter(4_000);
        assertThatThrownBy(() -> run(k.make.get(), k.rows(200), 1000, Integer.MAX_VALUE, Integer.MAX_VALUE, m, k.args))
                .isInstanceOf(SizeBudgetExceeded.class).hasMessage("size limit exceeded (memory budget)");
        assertThat(m.peak()).as("peak within the budget").isLessThanOrEqualTo(4_000);
        assertThat(m.refusedCharges()).as("the charge was refused").isPositive();
    }

    @ParameterizedTest @EnumSource(Keeper.class)
    void underBudgetOutputIsUnchangedAndEverythingIsReleased(Keeper k) {
        Harness plain = run(k.make.get(), k.rows(30), 1000, Integer.MAX_VALUE, Integer.MAX_VALUE, Meter.unlimited(), k.args);
        Harness metered = runWithBudget(k.make.get(), k.rows(30), 1_000_000, k.args);
        assertThat(metered.status).isEqualTo(plain.status).isZero();
        assertThat(metered.out).as("byte-for-byte the same rows").isEqualTo(plain.out);
        assertThat(metered.errors).isEmpty();
        assertThat(metered.meter.peak()).as("it did charge what it kept").isPositive();
        assertThat(metered.meter.used()).as("released at the end").isZero();
        assertThat(metered.meter.negative()).as("never released more than charged").isFalse();
    }

    @ParameterizedTest @EnumSource(Keeper.class)
    void failureReleasesWhatWasKept(Keeper k) {
        Meter m = new Meter(4_000);
        assertThatThrownBy(() -> run(k.make.get(), k.rows(200), 1000, Integer.MAX_VALUE, Integer.MAX_VALUE, m, k.args));
        assertThat(m.used()).as("released after the failure").isZero();
        assertThat(m.negative()).isFalse();
    }

    @ParameterizedTest @EnumSource(Keeper.class)
    void earlyStopOfTheConsumerReleases(Keeper k) {
        Harness h = run(k.make.get(), k.rows(30), 1000, 1, Integer.MAX_VALUE, new Meter(1_000_000), k.args);
        assertThat(h.meter.used()).as("released when emit said stop").isZero();
        assertThat(h.meter.negative()).isFalse();
    }

    @ParameterizedTest @EnumSource(Keeper.class)
    void cancelReleases(Keeper k) {
        Harness h = run(k.make.get(), k.rows(30), 1000, Integer.MAX_VALUE, 5, new Meter(1_000_000), k.args);
        assertThat(h.meter.used()).as("released when cancelled").isZero();
        assertThat(h.meter.negative()).isFalse();
    }

    @Test
    void sortGivesRowsBackAsItEmitsThem() {
        List<Long> usedAtEmit = new ArrayList<>();
        Meter m = new Meter(1_000_000);
        ShellCommand sort = new Sort();
        new picocli.CommandLine(sort).parseArgs("n");
        var in = new ArrayList<>(Keeper.SORT.rows(10)).iterator();
        sort.run(new io.github.dimipaun.besh.api.Input() {
            public Record read() { return in.hasNext() ? in.next() : null; }
            public String readLine() { return null; }
        }, new io.github.dimipaun.besh.api.Output() {
            public boolean emit(Record r) { usedAtEmit.add(m.used()); return true; }
            public boolean print(String l) { return true; }
            public void err(String s) { }
        }, ctxOf(m));
        assertThat(usedAtEmit).as("each emit holds less than the one before").isSortedAccordingTo(java.util.Comparator.reverseOrder());
        assertThat(usedAtEmit.get(0)).isGreaterThan(usedAtEmit.get(9));
        assertThat(m.used()).isZero();
    }

    @Test
    void theRowCapStillAppliesFirstAndKeepsItsOwnError() {
        Harness h = run(new Sort(), List.of(r("n", 1), r("n", 2), r("n", 3)), 2, Integer.MAX_VALUE, Integer.MAX_VALUE,
                new Meter(1_000_000), "n");
        assertThat(h.status).isEqualTo(1);
        assertThat(h.errors).singleElement().asString().contains("maxBufferedRows");
        assertThat(h.meter.used()).isZero();
    }

    @Test
    void streamingCommandsChargeNothing() {
        for (ShellCommand c : List.of(new Count(), new Head())) {
            Harness h = runWithBudget(c, Keeper.SORT.rows(100), 1, new String[0]);
            assertThat(h.status).isZero();
            assertThat(h.meter.peak()).as(c.getClass().getSimpleName() + " keeps nothing").isZero();
        }
    }

    private static io.github.dimipaun.besh.api.Context ctxOf(Meter m) {
        io.github.dimipaun.besh.spi.Limits limits = (io.github.dimipaun.besh.spi.Limits) java.lang.reflect.Proxy.newProxyInstance(
                Meter.class.getClassLoader(), new Class<?>[] {io.github.dimipaun.besh.spi.Limits.class},
                (p, mm, a) -> switch (mm.getName()) {
                    case "maxBufferedRows" -> (Object) 1000;
                    case "maxVariableBytes" -> (Object) m.limit;
                    default -> (Object) 32;
                });
        return (io.github.dimipaun.besh.api.Context) java.lang.reflect.Proxy.newProxyInstance(Meter.class.getClassLoader(),
                new Class<?>[] {io.github.dimipaun.besh.api.Context.class}, (p, mm, a) -> switch (mm.getName()) {
                    case "limits" -> limits;
                    case "isCancelled" -> false;
                    case "charge" -> m.charge((Long) a[0]);
                    case "release" -> { m.release((Long) a[0]); yield null; }
                    default -> throw new UnsupportedOperationException(mm.getName());
                });
    }

    /** Feeds fresh rows, collects only weak references to what is emitted, and says (at the third emit) which of the first two are still reachable. */
    private static boolean[] firstTwoStillReachableAtThirdEmit(ShellCommand cmd, String... args) {
        new picocli.CommandLine(cmd).parseArgs(args);
        Meter m = new Meter(10_000_000);
        int[] next = {0};
        List<java.lang.ref.WeakReference<Record>> seen = new ArrayList<>();
        boolean[] reachable = new boolean[2];
        cmd.run(new io.github.dimipaun.besh.api.Input() {
            public Record read() { return next[0] < 20 ? r("n", next[0]++, "pad", BIG) : null; }
            public String readLine() { return null; }
        }, new io.github.dimipaun.besh.api.Output() {
            public boolean emit(Record r) {
                seen.add(new java.lang.ref.WeakReference<>(r));
                if (seen.size() == 3) {
                    for (int i = 0; i < 5; i++) System.gc();
                    reachable[0] = seen.get(0).get() != null;
                    reachable[1] = seen.get(1).get() != null;
                }
                return true;
            }
            public boolean print(String l) { return emit(Record.text(l)); }
            public void err(String s) { }
        }, ctxOf(m));
        return reachable;
    }

    @Test
    void sortDoesNotKeepAnEmittedRowReachable() {
        assertThat(firstTwoStillReachableAtThirdEmit(new Sort(), "n")).containsExactly(false, false);
    }

    @Test
    void tailDoesNotKeepAnEmittedRowReachable() {
        assertThat(firstTwoStillReachableAtThirdEmit(new Tail(), "-n", "20")).containsExactly(false, false);
    }

    @Test
    void groupChargesEachKeyExactlyItsSizePlusOneContainer() {
        Meter m = new Meter(1_000_000);
        run(new Group(), List.of(r("k", "abc"), r("k", "abc"), r("k", "de")), 1000, Integer.MAX_VALUE, Integer.MAX_VALUE, m, "k");
        // "abc": 16 + 3 for the string, +16 element floor in cost(), +64 container for the counter; "de" is 2 bytes less
        assertThat(m.peak()).isEqualTo((16 + 3 + 16 + 64) + (16 + 2 + 16 + 64));
        assertThat(m.used()).isZero();
    }

    @Test
    void describeChargesItsPerFieldTreeSets() {
        Meter m = new Meter(1_000_000);
        io.github.dimipaun.besh.spi.Limits lim = ctxOf(m).limits();
        run(new Describe(), List.of(r("a", 1, "b", "x"), r("a", "s", "b", "y")), 1000, Integer.MAX_VALUE, Integer.MAX_VALUE, m);
        long keySets = 2 * io.github.dimipaun.besh.record.RecordSize.cost(java.util.Set.of("a", "b"), lim);
        long sets = 2 * 64;                  // one TreeSet per field
        long entries = 3 * (64 + 16);        // a: number, string; b: string
        assertThat(m.peak()).isEqualTo(keySets + sets + entries);
        assertThat(m.used()).isZero();
    }

    @Test
    void r2tJsonChargesTheFinalStringBeforeBuildingIt() {
        Meter m = new Meter(1_000_000);
        List<Record> rows = Keeper.R2T_JSON.rows(5);
        long rowsCost = rows.stream().mapToLong(x -> io.github.dimipaun.besh.record.RecordSize.cost(x, ctxOf(m).limits())).sum();
        run(new R2t(), rows, 1000, Integer.MAX_VALUE, Integer.MAX_VALUE, m, "--json");
        assertThat(m.peak()).as("the rows plus the text built from them").isEqualTo(2 * rowsCost);
        Meter tight = new Meter(rowsCost + rowsCost / 2);
        assertThatThrownBy(() -> run(new R2t(), rows, 1000, Integer.MAX_VALUE, Integer.MAX_VALUE, tight, "--json"))
                .isInstanceOf(SizeBudgetExceeded.class);
        assertThat(tight.used()).isZero();
    }
}
