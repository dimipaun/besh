package io.github.dimipaun.besh.spi;

import io.github.dimipaun.besh.api.ShellService;
import java.util.Map;
import java.util.Set;

/**
 * Takes over a script that a client asked to run in the background. The protocol handler calls it instead of running
 * the script, once per accepted request, after everything a foreground request goes through: authentication,
 * authorization, planning and, when the script needs it, the user's confirmation. Status, output, history and
 * cancelling of the job belong to the host.
 *
 * <p><b>What the host must keep.</b> The user, the script, the variables and the flags, all unchanged, and the fact
 * that the script was confirmed: every script handed over either needs no confirmation or was confirmed by this user.
 * The job calls {@link ShellService#run} with exactly these values, an empty {@code files} map (a detached script has
 * no {@code @path}) and {@code confirmed} = true. That call does not limit the output: the job's sink must. Running
 * it as another user, or with another script, other variables or other flags, runs something nobody checked or
 * confirmed. {@code confirmed} = true is right only for a script received through this method.
 *
 * <p><b>Rights can change while the job waits.</b> {@code run} plans and authorizes the script again, but the
 * confirmation proves only that the user confirmed this script, not which prompts they saw. If the user's rights, the
 * policy or the commands change before the job starts, its plan may hold an item the user was never asked about, and
 * {@code confirmed} covers that item too. The job's shell must therefore have the same commands, policy and
 * authorizer as the shell that serves the requests, and a host that changes rights while jobs wait must check again
 * itself.
 *
 * <p><b>A request can arrive twice.</b> A confirmed request may be repeated until its token expires, 60 seconds
 * after it was issued, and one that needs no confirmation at any time, so a client that retries can queue the same
 * job twice. besh-http refuses a repeat that has the same {@code Besh-Request-Id}, but not every client sends one, and
 * it remembers the ids only in the memory of one process. A host that cannot tolerate a duplicate must refuse it itself.
 *
 * <p><b>The client may not learn the id.</b> Once this method has returned, the job stays queued even if the answer
 * does not arrive: the client may have left meanwhile, or the answer could not be sent, and it then sees a failure or
 * a cut-off response. This method must not return or throw with the thread's interrupt flag set: the answer could
 * then not be written, and the client would only see a dropped connection.
 *
 * <p><b>Audit.</b> The request is audited with status 0 when its plan is ready, before this method is called. That
 * entry stays, and no second one follows, when the response cannot be opened (this method is then never called) or
 * when this method fails. The later {@code run} is audited as usual.
 */
@FunctionalInterface
public interface Detacher {

    /**
     * Queues a checked script and returns the host's id for it. Must return quickly: the client waits for the answer,
     * and the request counts against the user's concurrent requests until then. An exception, or an id that is null or
     * blank, is a server error for the client, which never sees the exception's text; the host must then not have
     * queued the job.
     *
     * @param user the authenticated user
     * @param script the script text; one that the client ended in {@code &} comes without it
     * @param vars the script variables, unmodifiable; values may be null
     * @param flags the client's own flags, such as {@code errexit}, without {@link ShellService#DETACH}
     * @return the host's id for the job, sent to the client; never null or blank
     */
    String detach(String user, String script, Map<String, Object> vars, Set<String> flags);
}
