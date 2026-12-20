package com.finflow.events;

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;

/**
 * Transactional outbox, publish side. Sends unpublished rows to Kafka in order and marks
 * them published only after Kafka acknowledged them. A crash between send and mark means
 * a message may be sent twice (at-least-once), which is why every consumer is idempotent.
 *
 * Each row is sent inside a span that continues the trace saved when the row was written.
 * Without this the poller thread would start a fresh, unrelated trace for every message,
 * and one transfer would show up as many disconnected traces.
 */
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private record Row(long id, String topic, String key, String payload, String traceContext) {
    }

    private final JdbcClient jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectProvider<Tracer> tracers;

    public OutboxPublisher(JdbcClient jdbc, KafkaTemplate<String, String> kafka, ObjectProvider<Tracer> tracers) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.tracers = tracers;
    }

    @Scheduled(fixedDelayString = "${finflow.outbox.poll-interval-ms:500}")
    @Transactional
    public void publishPending() {
        List<Row> rows = jdbc.sql("""
                SELECT id, topic, message_key, payload, trace_context FROM outbox
                WHERE published_at IS NULL
                ORDER BY id
                LIMIT 100
                FOR UPDATE SKIP LOCKED
                """)
                .query((rs, n) -> new Row(rs.getLong("id"), rs.getString("topic"),
                        rs.getString("message_key"), rs.getString("payload"), rs.getString("trace_context")))
                .list();

        Tracer tracer = tracers.getIfAvailable();
        for (Row row : rows) {
            Span span = startSpan(tracer, row);
            try (Tracer.SpanInScope ignored = span == null ? null : tracer.withSpan(span)) {
                kafka.send(row.topic(), row.key(), row.payload()).get(10, TimeUnit.SECONDS);
                log.info("Published outbox row {} to {} (key {})", row.id(), row.topic(), row.key());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (span != null) {
                    span.error(e);
                }
                return;
            } catch (Exception e) {
                // Stop here (keeps order); rows already marked are committed, the rest retry next poll.
                log.warn("Kafka publish failed for outbox row {} on {}: {}", row.id(), row.topic(), e.toString());
                if (span != null) {
                    span.error(e);
                }
                return;
            } finally {
                if (span != null) {
                    span.end();
                }
            }
            jdbc.sql("UPDATE outbox SET published_at = now() WHERE id = :id")
                    .param("id", row.id())
                    .update();
        }
    }

    /** A span that is a child of the trace saved with the row, or null if there is none to continue. */
    private Span startSpan(Tracer tracer, Row row) {
        if (tracer == null) {
            return null;
        }
        TraceParent parent = TraceParent.parse(row.traceContext());
        if (parent == null) {
            return null;
        }
        TraceContext context = tracer.traceContextBuilder()
                .traceId(parent.traceId())
                .spanId(parent.spanId())
                .sampled(parent.sampled())
                .build();
        return tracer.spanBuilder()
                .setParent(context)
                .name("outbox publish")
                .tag("kafka.topic", row.topic())
                .start();
    }
}
