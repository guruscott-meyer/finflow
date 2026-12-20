package com.finflow.events;

import java.sql.Types;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;

/**
 * Transactional outbox, write side. Call it inside the same transaction that changes your
 * data: either both the change and the message are saved, or neither is. OutboxPublisher
 * later forwards the rows to Kafka.
 *
 * It also records which trace the message belongs to, and tags the current span with the
 * transfer id so that an operator can search for a transfer's trace by that id.
 */
public class OutboxWriter {

    private static final Logger log = LoggerFactory.getLogger(OutboxWriter.class);

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final ObjectProvider<Tracer> tracers;

    public OutboxWriter(JdbcClient jdbc, ObjectMapper mapper, ObjectProvider<Tracer> tracers) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.tracers = tracers;
    }

    public void write(String topic, String key, FinflowMessage message) {
        String payload;
        try {
            payload = mapper.writeValueAsString(message);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise " + message.getClass().getSimpleName(), e);
        }
        String traceContext = currentTraceParent(message);
        jdbc.sql("""
                INSERT INTO outbox (topic, message_key, payload, trace_context)
                VALUES (:topic, :key, :payload, :traceContext)
                """)
                .param("topic", topic)
                .param("key", key)
                .param("payload", payload)
                .param("traceContext", traceContext, Types.VARCHAR)
                .update();
        log.info("Queued {} for transfer {} on {}", message.getClass().getSimpleName(), message.transferId(), topic);
    }

    /** Null when tracing is off or there is no current span (for example in a plain background thread). */
    private String currentTraceParent(FinflowMessage message) {
        Tracer tracer = tracers.getIfAvailable();
        if (tracer == null) {
            return null;
        }
        Span span = tracer.currentSpan();
        if (span == null) {
            return null;
        }
        span.tag("transfer.id", String.valueOf(message.transferId()));
        TraceContext context = span.context();
        return TraceParent.format(context.traceId(), context.spanId(), Boolean.TRUE.equals(context.sampled()));
    }
}
