package io.github.dimipaun.besh.api;

/**
 * Optional base class for commands. It keeps the input, output and context in fields so a command body
 * can use {@link #out} and {@link #emit} without threading them through. Implement {@link #execute()}.
 */
public abstract class BaseCommand implements ShellCommand {

    /** The incoming stream, set before {@link #execute()}. */
    protected Input input;
    /** The output, set before {@link #execute()}. */
    protected Output output;
    /** The context, set before {@link #execute()}. */
    protected Context context;

    /** Creates a command; the registry instantiates it with no arguments. */
    protected BaseCommand() {
    }

    @Override
    public final int run(Input in, Output out, Context ctx) {
        this.input = in;
        this.output = out;
        this.context = ctx;
        return execute();
    }

    /**
     * Runs the command with {@link #input}, {@link #output} and {@link #context} set.
     *
     * @return the exit status; 0 is success
     */
    protected abstract int execute();

    /**
     * Sends a text line downstream, like {@link Output#print}. This forwards to {@code print}, and formats
     * with {@link String#format} only when {@code args} are given, so a bare string may contain {@code %}.
     *
     * @param format a {@link String#format} pattern
     * @param args the values
     * @return false once downstream wants no more
     */
    protected boolean out(String format, Object... args) {
        return output.print(args.length == 0 ? format : String.format(format, args));
    }

    /**
     * Sends a record downstream, like {@link Output#emit}.
     *
     * @param record the record
     * @return false once downstream wants no more
     */
    protected boolean emit(Record record) {
        return output.emit(record);
    }
}
