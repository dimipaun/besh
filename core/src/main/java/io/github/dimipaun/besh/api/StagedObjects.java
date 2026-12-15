package io.github.dimipaun.besh.api;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

/**
 * The calling user's staged objects: named, user-scoped, never server files.
 *
 * Convention (T9 implements it; commands never see the original path): the interpreter replaces an
 * {@code @path} argument with the name of a staged object holding that upload. Names are validated, so
 * {@code ./users.csv} is never itself a name. {@code > @path} writes to an interpreter-chosen valid name,
 * later delivered as a download through a {@code file} event ({@link ResultSink#file}).
 */
public interface StagedObjects {

    /**
     * Returns the names of the user's staged objects.
     *
     * @return the names of the user's staged objects
     */
    List<String> names();

    /**
     * Opens a staged object for reading.
     *
     * @param name the object name
     * @return its content
     * @throws IOException if there is no such object or it cannot be read
     */
    InputStream open(String name) throws IOException;

    /**
     * Creates or replaces a staged object. The size counts against the staged-object limits.
     *
     * @param name the object name
     * @return a stream to write the content to; close it to finish
     * @throws IOException if a limit is exceeded or the object cannot be created
     */
    OutputStream create(String name) throws IOException;
}
