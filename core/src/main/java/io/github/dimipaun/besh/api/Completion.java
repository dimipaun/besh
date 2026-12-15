package io.github.dimipaun.besh.api;

import java.util.List;

/**
 * The answer to a completion request.
 *
 * @param candidates the suggestions, possibly empty; never includes a command the user may not run, nor an option or value of one
 * @param localFile true when the cursor is after {@code @}: a file on the client's machine belongs
 *         here, which the server cannot list, so the client completes it itself and {@code candidates}
 *         is empty
 */
public record Completion(List<Candidate> candidates, boolean localFile) {

    /** Copies the list so the record is immutable. */
    public Completion {
        candidates = List.copyOf(candidates);
    }
}
