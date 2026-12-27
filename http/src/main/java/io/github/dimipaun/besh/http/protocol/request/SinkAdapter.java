package io.github.dimipaun.besh.http.protocol.request;

import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ResultSink;
import io.github.dimipaun.besh.http.wire.Event;
import io.github.dimipaun.besh.http.wire.EventSink;
import java.util.Map;

/** Turns the engine's {@link ResultSink} calls into wire events; a failed write stops the producer and drops the rest. */
final class SinkAdapter implements ResultSink {
    private static final System.Logger LOG = System.getLogger(SinkAdapter.class.getName());
    private final EventSink sink;
    private boolean live = true;
    private boolean ended;

    SinkAdapter(EventSink sink) {
        this.sink = sink;
    }

    @Override
    public boolean record(Record record) {
        return send(new Event.Out(record));
    }

    @Override
    public void error(String message) {
        send(new Event.Err(message));
    }

    @Override
    public void file(String name, String downloadUrl) {
        send(new Event.File(name, downloadUrl));
    }

    @Override
    public void end(int status, Map<String, Object> variables) {
        if (!ended) {
            ended = true;
            Event end;
            try {
                end = new Event.End(status, variables);
            } catch (RuntimeException | StackOverflowError tooDeep) { // too deep (a cycle hits the depth cap too), or vars mutated during the copy
                if (tooDeep instanceof RuntimeException && !(tooDeep instanceof IllegalArgumentException)) { // too-deep (IAE or SOE) is expected; anything else is a bug to see
                    LOG.log(System.Logger.Level.WARNING, "end variables copy failed", tooDeep);
                }
                // the writer's outcome for oversize vars: one notice and no end, so the client keeps its variables
                live = live && sink.endRefused();
                return;
            }
            send(end);
        }
    }

    @Override
    public boolean cancelled() {
        return sink.abandoned();
    }

    private boolean send(Event e) {
        live = live && sink.send(e);
        return live;
    }
}
