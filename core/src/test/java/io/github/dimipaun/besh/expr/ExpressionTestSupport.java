package io.github.dimipaun.besh.expr;

import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.spi.Limits;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

final class ExpressionTestSupport {
    private ExpressionTestSupport() {}

    static Limits limits(int maxRegexInput) {
        return (Limits) Proxy.newProxyInstance(Limits.class.getClassLoader(), new Class<?>[] {Limits.class},
                (p, m, a) -> switch (m.getName()) {
                    case "maxRegexInputLength" -> (Object) maxRegexInput;
                    case "maxScriptLength" -> (Object) 1_000_000;
                    default -> null;
                });
    }

    static SimpleExpressionEngine engine() {
        return new SimpleExpressionEngine(limits(1000), Instant.now().plus(Duration.ofMinutes(1)));
    }

    static boolean eval(String expr, Map<String, Object> vars, Record r) {
        return engine().compile(expr, vars).test(r);
    }

    static boolean eval(String expr, Record r) {
        return eval(expr, Map.of(), r);
    }
}
