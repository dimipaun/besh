package io.github.dimipaun.besh.spi;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Instant;
import java.util.List;

/**
 * Holds files and objects staged for a user. A handle binds the user, the direction and an expiry;
 * a cross-user, wrong-direction or expired handle is refused with a {@link SecurityException}.
 *
 * <p>Convention (T9 implements it; commands never see the original path): the interpreter replaces an
 * {@code @path} argument with the name of a staged object holding that upload. Names are validated, so
 * {@code ./users.csv} is never itself a name. {@code > @path} writes to an interpreter-chosen valid name,
 * later delivered as a download through a {@code file} event ({@link io.github.dimipaun.besh.api.ResultSink#file}).
 * The stager only holds the objects; it never sees an {@code @path}.
 *
 * <p>Staged-object names follow an allowlist: {@code [A-Za-z0-9._-]{1,128}}, not starting with
 * {@code .} or {@code -}. The core validates a name before it delegates to a stager, so a stager can rely on it.
 * The reserved {@code /dev/null} discard is handled by the interpreter and protocol layer; it never
 * reaches the stager.
 */
public interface FileStager {

    /** Which way a handle moves data. */
    enum Direction {
        /** The client sends data to the server. */
        UPLOAD,
        /** The client fetches data from the server. */
        DOWNLOAD
    }

    /**
     * A minted handle and where to use it.
     *
     * @param handle the signed handle
     * @param url the capability URL for the client
     * @param expires when the handle stops working
     */
    record Target(String handle, String url, Instant expires) {
    }

    /**
     * Mints an upload target.
     *
     * @param user the user the handle binds to
     * @return the target
     */
    Target mintUpload(String user);

    /**
     * Mints a download target for a staged object.
     *
     * @param user the user the handle binds to
     * @param name the staged object name, an allowlist name: {@code [A-Za-z0-9._-]{1,128}}, not starting
     *     with {@code .} or {@code -}
     * @return the target
     */
    Target mintDownload(String user, String name);

    /**
     * Checks a handle.
     *
     * @param user the requesting user
     * @param direction the direction the caller wants
     * @param handle the handle
     * @return true only if this stager minted it, for this user and direction, and it has not expired
     */
    boolean validate(String user, Direction direction, String handle);

    /**
     * Opens a staged upload for reading.
     *
     * @param user the requesting user
     * @param handle an upload handle
     * @return the content
     * @throws IOException if it cannot be read
     * @throws SecurityException if the handle is not valid for this user and direction
     */
    InputStream openForReading(String user, String handle) throws IOException;

    /**
     * Creates a user-scoped object for writing, for {@code > name} and {@code > @path}.
     *
     * <p>Closing the stream makes the object visible (to {@link #open} and {@link #names}) before {@code close()}
     * returns. A write that failed (for example over the size cap) is never made visible.
     *
     * @param user the requesting user
     * @param name the object name, an allowlist name: {@code [A-Za-z0-9._-]{1,128}}, not starting with
     *     {@code .} or {@code -}
     * @return a stream to write to; close it to finish
     * @throws IOException if a staged-object limit is exceeded
     * @throws IllegalArgumentException if the name is invalid
     */
    OutputStream createForWriting(String user, String name) throws IOException;

    /**
     * Opens one of the user's named staged objects for reading. The name follows the allowlist
     * {@code [A-Za-z0-9._-]{1,128}}, not starting with {@code .} or {@code -}. It never reaches another user's namespace.
     *
     * @param user the requesting user
     * @param name the staged object name
     * @return the content
     * @throws IOException if it does not exist or cannot be read
     * @throws IllegalArgumentException if the name is invalid
     */
    InputStream open(String user, String name) throws IOException;

    /**
     * Lists the names of the user's staged objects. Only this user's namespace is visible.
     *
     * @param user the requesting user
     * @return the names, never including another user's objects
     */
    List<String> names(String user);

    /**
     * Deletes one of the user's named staged objects and releases what the stager's quota counts for it. The
     * interpreter calls it when a request ends, for every {@code in-<uuid>} copy of an upload that request made
     * (never for an {@code out-} object, which a download still needs). Idempotent: an unknown or already deleted
     * name is a no-op. Must be thread-safe: it can run while another thread of the request still copies or
     * reads. It touches only this user's named object: never another user's namespace (the same name under another
     * user stays) and never an upload object. A reader opened before the delete keeps its data; an
     * {@link #open} after it fails with an {@link IOException}. The interpreter swallows and logs a
     * RuntimeException this throws (the line carries the object name, which the server generated, and the
     * exception class, never its message), so a RuntimeException never changes a request's result; an Error
     * (or any other throwable) is not swallowed and propagates.
     *
     * @param user the requesting user
     * @param name the staged object name, an allowlist name
     * @throws IllegalArgumentException if the name is invalid
     */
    void delete(String user, String name);

    /**
     * Stores an uploaded body for the credential-less staging endpoint (F47): the handle is the
     * capability, so user, direction ({@link Direction#UPLOAD}) and expiry all come from the signed
     * handle. Write-once: a second store on the same handle is refused (F44).
     *
     * @param handle an upload handle
     * @param body the raw body
     * @throws IOException if it cannot be stored, a limit is exceeded or the handle was already used
     * @throws SecurityException if the handle is forged, expired or not an upload handle
     */
    void storeUpload(String handle, InputStream body) throws IOException;

    /**
     * Opens a staged object for the credential-less staging endpoint (F47): user, direction
     * ({@link Direction#DOWNLOAD}) and expiry all come from the signed handle.
     *
     * @param handle a download handle
     * @return the content
     * @throws IOException if the object no longer exists or cannot be read
     * @throws SecurityException if the handle is forged, expired or not a download handle
     */
    InputStream openDownload(String handle) throws IOException;
}
