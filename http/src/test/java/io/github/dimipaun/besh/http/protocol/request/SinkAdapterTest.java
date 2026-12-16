package io.github.dimipaun.besh.http.protocol.request;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.http.stub.RecordingEventSink;
import io.github.dimipaun.besh.http.wire.Event;
import io.github.dimipaun.besh.http.wire.ScriptRequest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SinkAdapterTest {
    private static Object nest(int containers) {
        Object o = "leaf";
        for (int i = 0; i < containers; i++) {
            o = List.of(o);
        }
        return o;
    }

    @Test
    void tooDeepEndVarsSendOneNoticeAndNoEnd() {
        RecordingEventSink sink = new RecordingEventSink();
        SinkAdapter a = new SinkAdapter(sink);
        a.end(0, Map.of("v", nest(3000)));
        a.end(0, Map.of());
        assertThat(sink.events()).containsExactly(new Event.Err("end variables exceed the output limit"));
    }

    @Test
    void endVarsAtTheCapStillEnd() {
        RecordingEventSink sink = new RecordingEventSink();
        new SinkAdapter(sink).end(0, Map.of("v", nest(ScriptRequest.MAX_DEPTH)));
        assertThat(sink.events()).hasSize(1).first().isInstanceOf(Event.End.class);
    }

    @Test
    void anyRuntimeExceptionFromTheVarsCopyIsOneNoticeAndNoEnd() {
        RecordingEventSink sink = new RecordingEventSink();
        Map<String, Object> racy = new java.util.AbstractMap<>() {
            @Override public java.util.Set<Entry<String, Object>> entrySet() {
                throw new java.util.ConcurrentModificationException();
            }
        };
        new SinkAdapter(sink).end(0, racy);
        assertThat(sink.events()).containsExactly(new Event.Err("end variables exceed the output limit"));
    }
}
