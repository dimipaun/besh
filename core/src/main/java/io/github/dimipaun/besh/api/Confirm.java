package io.github.dimipaun.besh.api;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Marks a command that needs the user's confirmation before it runs. The planner turns it into a confirm item. */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Confirm {
    /**
     * Returns the question shown to the user.
     *
     * @return the question shown to the user
     */
    String value();
}
