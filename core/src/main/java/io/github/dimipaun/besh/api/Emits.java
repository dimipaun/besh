package io.github.dimipaun.besh.api;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Declares the {@link OutputKind} of a command. The planner uses it to check each pipe. Absent means TEXT (plan T11), not ANY. */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Emits {
    /**
     * Returns the declared kind.
     *
     * @return the declared kind
     */
    OutputKind value();
}
