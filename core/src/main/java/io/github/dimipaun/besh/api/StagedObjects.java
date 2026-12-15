package io.github.dimipaun.besh.api;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

/** The calling user's staged objects: named, user-scoped, never server files. */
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
