package io.github.dimipaun.besh.spi;

import java.util.List;

/** Decides which commands a user may run. Deny by default is the shipped behaviour. */
public interface Authorizer {

    /**
     * Plan-time check by command name, for every command in a script. The same filter serves completion.
     *
     * @param user the authenticated user
     * @param command the command name
     * @return true if the user may run the command at all
     */
    boolean mayRun(String user, String command);

    /**
     * Check with the resolved arguments, just before a command executes. It is also asked while the script is
     * planned, for arguments known then: several times for one request, and also for a command that never runs. A
     * refusal while planning is not reported; the run asks again and refuses the command then.
     *
     * @param user the authenticated user
     * @param command the command name
     * @param args the resolved argument values
     * @return true if this invocation may proceed
     */
    boolean mayRun(String user, String command, List<Object> args);
}
