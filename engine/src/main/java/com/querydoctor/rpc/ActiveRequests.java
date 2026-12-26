package com.querydoctor.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.querydoctor.coordinator.AnalysisControl;
import com.querydoctor.model.analysis.AnalysisStage;
import java.io.PrintStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** The requests that run now. Each has a thread of its own and can be cancelled at any time. */
final class ActiveRequests {

    static final int MAX_ACTIVE = 4;
    private static final Duration STOP_TIME = Duration.ofSeconds(3);

    /** The work of one request, done on its own thread. */
    interface Work {
        JsonNode run(AnalysisControl control) throws RpcException;
    }

    private record Active(Thread thread, AnalysisControl control) {
    }

    private final Map<JsonNode, Active> active = new ConcurrentHashMap<>();
    private final MessageWriter writer;
    private final PrintStream log;

    ActiveRequests(MessageWriter writer, PrintStream log) {
        this.writer = writer;
        this.log = log;
    }

    void start(JsonNode id, Work work, Consumer<AnalysisStage> progress) throws RpcException {
        if (active.containsKey(id)) {
            throw new RpcException(RpcException.INVALID_REQUEST, "A request with this id is still running.");
        }
        if (active.size() >= MAX_ACTIVE) {
            throw new RpcException(RpcException.TOO_MANY_REQUESTS,
                    "Only " + MAX_ACTIVE + " requests can run at the same time.");
        }
        AnalysisControl control = new AnalysisControl(progress);
        Thread thread = new Thread(() -> finish(id, work, control), "request");
        thread.setDaemon(true);
        active.put(id, new Active(thread, control));
        thread.start();
    }

    private void finish(JsonNode id, Work work, AnalysisControl control) {
        JsonNode result = null;
        RpcException error = null;
        try {
            result = work.run(control);
        } catch (RpcException e) {
            error = e;
        } catch (RuntimeException | Error e) {
            // One broken request must not end the engine. The text of the error could repeat SQL.
            log.println("internal error " + e.getClass().getName());
            error = new RpcException(RpcException.INTERNAL_ERROR, "The engine failed unexpectedly.");
        }
        active.remove(id); // Before the reply, so that the client may start the next request at once.
        if (error == null) {
            writer.result(id, result);
        } else {
            writer.error(id, error);
        }
    }

    void cancel(JsonNode id) {
        Active request = active.get(id);
        if (request != null) {
            // Reaching the database can take a while, and the reader must stay free.
            Thread thread = new Thread(request.control()::cancel, "cancel");
            thread.setDaemon(true);
            thread.start();
        }
    }

    /** Ends all requests and gives their sessions a moment to close. */
    void stop() {
        List<Active> remaining = new ArrayList<>(active.values());
        active.keySet().forEach(this::cancel);
        long end = System.nanoTime() + STOP_TIME.toNanos();
        for (Active request : remaining) {
            try {
                request.thread().join(Math.max(1, (end - System.nanoTime()) / 1_000_000));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
