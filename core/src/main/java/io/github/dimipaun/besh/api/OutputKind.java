package io.github.dimipaun.besh.api;

/** What kind of stream a command produces. */
public enum OutputKind {
    /** The command produces nothing. */
    NONE,
    /** The command produces text lines. */
    TEXT,
    /** The command produces structured records. */
    RECORDS,
    /** The command produces either. */
    ANY
}
