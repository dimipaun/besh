package io.github.dimipaun.besh.api;

/**
 * One completion candidate.
 *
 * @param text the text to insert
 * @param description help text, possibly empty
 */
public record Candidate(String text, String description) {
}
