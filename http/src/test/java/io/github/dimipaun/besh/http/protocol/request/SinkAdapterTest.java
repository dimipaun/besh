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
        var records = new java.util.ArrayList<java.util.logging.LogRecord>();
        var jul = java.util.logging.Logger.getLogger(SinkAdapter.class.getName());
        var handler = new java.util.logging.Handler() {
            @Override public void publish(java.util.logging.LogRecord r) {
                records.add(r);
            }
            @Override public void flush() { }
            @Override public void close() { }
        };
        jul.addHandler(handler);
        try {
            a.end(0, Map.of("v", nest(3000)));
            a.end(0, Map.of());
        } finally {
            jul.removeHandler(handler);
        }
        assertThat(sink.events()).containsExactly(new Event.Err("end variables exceed the output limit"));
        assertThat(records).isEmpty(); // the expected too-deep case is not a bug to log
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

    @Test
    void aFailedVarsCopyIsLogged() {
        var records = new java.util.ArrayList<java.util.logging.LogRecord>();
        var jul = java.util.logging.Logger.getLogger(SinkAdapter.class.getName());
        var handler = new java.util.logging.Handler() {
            @Override public void publish(java.util.logging.LogRecord r) {
                records.add(r);
            }
            @Override public void flush() { }
            @Override public void close() { }
        };
        jul.addHandler(handler);
        try {
            Map<String, Object> racy = new java.util.AbstractMap<>() {
                @Override public java.util.Set<Entry<String, Object>> entrySet() {
                    throw new java.util.ConcurrentModificationException();
                }
            };
            new SinkAdapter(new RecordingEventSink()).end(0, racy);
        } finally {
            jul.removeHandler(handler);
        }
        assertThat(records).hasSize(1);
        assertThat(records.get(0).getThrown()).isInstanceOf(java.util.ConcurrentModificationException.class);
    }
}
