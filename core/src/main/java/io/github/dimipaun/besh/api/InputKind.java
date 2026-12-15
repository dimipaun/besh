package io.github.dimipaun.besh.api;

/** What kind of stream a command accepts. */
public enum InputKind {
    /** The command reads nothing. */
    NONE,
    /** The command reads lines of text. */
    TEXT,
    /** The command reads structured records. */
    RECORDS,
    /** The command reads either. */
    ANY
}
