package io.github.dimipaun.besh.spi;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Instant;
import java.util.List;

/**
 * Holds files and objects staged for a user. A handle binds the user, the direction and an expiry;
 * a cross-user, wrong-direction or expired handle is refused with a {@link SecurityException}.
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
     * @param name the staged object name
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
     * @param user the requesting user
     * @param name the object name
     * @return a stream to write to; close it to finish
     * @throws IOException if a staged-object limit is exceeded
     */
    OutputStream createForWriting(String user, String name) throws IOException;

    /**
     * Opens one of the user's named staged objects for reading. The name is validated: no {@code /},
     * no {@code ..} and no control characters. It never reaches another user's namespace.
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
     * Stores an uploaded body.
     *
     * @param user the uploading user
     * @param handle an upload handle
     * @param body the raw body
     * @throws IOException if it cannot be stored or a limit is exceeded
     * @throws SecurityException if the handle is not valid for this user and direction
     */
    void storeUpload(String user, String handle, InputStream body) throws IOException;
}
