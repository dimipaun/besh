package io.github.dimipaun.besh.security;

import io.github.dimipaun.besh.spi.Authorizer;
import java.util.List;

/** The default authorizer: denies every command for every user. */
public final class DenyAllAuthorizer implements Authorizer {

    /** Creates the authorizer. */
    public DenyAllAuthorizer() {
    }

    @Override
    public boolean mayRun(String user, String command) {
        return false;
    }

    @Override
    public boolean mayRun(String user, String command, List<Object> args) {
        return false;
    }
}
