package io.github.dimipaun.besh.engine.interp;

import io.github.dimipaun.besh.api.StagedObjects;
import io.github.dimipaun.besh.spi.FileStager;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.regex.Pattern;

/** The user's staged objects. Every name is checked against the allowlist before the stager is called (D22). */
final class Staged implements StagedObjects {
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,128}");

    private final FileStager stager;
    private final String user;

    Staged(FileStager stager, String user) {
        this.stager = stager;
        this.user = user;
    }

    /** Returns the name, or throws {@link IllegalArgumentException}; never echoes it. */
    static String check(String name) {
        if (name == null || !NAME.matcher(name).matches() || name.charAt(0) == '.' || name.charAt(0) == '-') {
            throw new IllegalArgumentException("invalid staged object name");
        }
        return name;
    }

    @Override
    public List<String> names() {
        return stager.names(user);
    }

    @Override
    public InputStream open(String name) throws IOException {
        return stager.open(user, check(name));
    }

    @Override
    public OutputStream create(String name) throws IOException {
        return stager.createForWriting(user, check(name));
    }
}
