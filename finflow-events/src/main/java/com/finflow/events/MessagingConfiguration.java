package com.finflow.events;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.PropertySource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.util.backoff.FixedBackOff;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.micrometer.tracing.Tracer;

/**
 * Shared messaging setup. A service opts in with @Import(MessagingConfiguration.class) and
 * needs an "outbox" table in its own database (see the V*__outbox migration).
 */
@Configuration
@EnableScheduling
@PropertySource("classpath:finflow-tracing.properties")
public class MessagingConfiguration {

    @Bean
    public OutboxWriter outboxWriter(JdbcClient jdbc, ObjectMapper mapper, ObjectProvider<Tracer> tracers) {
        return new OutboxWriter(jdbc, mapper, tracers);
    }

    /** Disable with finflow.outbox.publisher-enabled=false (used by tests that run without Kafka). */
    @Bean
    @ConditionalOnProperty(name = "finflow.outbox.publisher-enabled", havingValue = "true", matchIfMissing = true)
    public OutboxPublisher outboxPublisher(JdbcClient jdbc, KafkaTemplate<String, String> kafka,
                                           ObjectProvider<Tracer> tracers) {
        return new OutboxPublisher(jdbc, kafka, tracers);
    }

    /**
     * A message that keeps failing is retried 3 times, then parked on "<topic>.DLT" so that
     * it is never silently lost and never blocks the messages behind it.
     */
    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafka) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                kafka, (record, ex) -> new TopicPartition(record.topic() + ".DLT", -1));
        return new DefaultErrorHandler(recoverer, new FixedBackOff(1000L, 3L));
    }

    @Bean
    public NewTopic accountCommandsTopic() {
        return TopicBuilder.name(Topics.ACCOUNT_COMMANDS).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic accountEventsTopic() {
        return TopicBuilder.name(Topics.ACCOUNT_EVENTS).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic transferEventsTopic() {
        return TopicBuilder.name(Topics.TRANSFER_EVENTS).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic fraudEventsTopic() {
        return TopicBuilder.name(Topics.FRAUD_EVENTS).partitions(3).replicas(1).build();
    }
}
