package dev.ledgerline.notification.adapter.in.messaging;

import dev.ledgerline.messaging.EventTopics;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.ListOffsetsResult.ListOffsetsResultInfo;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Publishes {@code events_lag}: how many events of a topic one of our consumers hasn't handled.
 *
 * <p>Kafka's client has such a number too, but there the consumer reports on itself: while it is
 * stuck its number stands still, and once it is gone there is none. So this asks the broker.
 */
@Component
class ConsumerLag {

    private static final Logger LOG = LoggerFactory.getLogger(ConsumerLag.class);
    private static final long TIMEOUT_SECONDS = 5;

    private static final Map<String, String> TOPICS = Map.of(
            LedgerEventListener.CONSUMER, EventTopics.LEDGER, PaymentEventListener.CONSUMER, EventTopics.PAYMENT);

    private final Admin kafka;

    /** By consumer. NaN while we don't know. */
    private final Map<String, Double> lag = new ConcurrentHashMap<>();

    ConsumerLag(Admin kafka, MeterRegistry meters) {
        this.kafka = kafka;
        TOPICS.forEach((consumer, topic) -> Gauge.builder(
                        "events.lag", lag, known -> known.getOrDefault(consumer, Double.NaN))
                .description("Events that the consumer hasn't handled yet")
                .tag("consumer", consumer)
                .tag("topic", topic)
                .register(meters));
    }

    @Scheduled(fixedDelayString = "${notification.lag-interval}")
    void measure() throws InterruptedException {
        for (Map.Entry<String, String> entry : TOPICS.entrySet()) {
            try {
                lag.put(entry.getKey(), (double) behind(entry.getKey(), entry.getValue()));
            } catch (ExecutionException | TimeoutException e) {
                lag.put(entry.getKey(), Double.NaN);
                LOG.warn("Can't tell how far {} is behind: {}", entry.getKey(), e.toString());
            }
        }
    }

    private long behind(String consumer, String topic)
            throws InterruptedException, ExecutionException, TimeoutException {
        List<TopicPartition> partitions = kafka
                .describeTopics(List.of(topic))
                .allTopicNames()
                .get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .get(topic)
                .partitions()
                .stream()
                .map(partition -> new TopicPartition(topic, partition.partition()))
                .toList();
        Map<TopicPartition, OffsetAndMetadata> handled = kafka.listConsumerGroupOffsets(consumer)
                .partitionsToOffsetAndMetadata()
                .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        Map<TopicPartition, ListOffsetsResultInfo> first = offsets(partitions, OffsetSpec.earliest());
        Map<TopicPartition, ListOffsetsResultInfo> end = offsets(partitions, OffsetSpec.latest());
        long behind = 0;
        for (TopicPartition partition : partitions) {
            OffsetAndMetadata next = handled.get(partition);
            // A consumer that hasn't handled anything yet will start with the oldest event there is.
            long from = next == null ? first.get(partition).offset() : next.offset();
            behind += Math.max(0, end.get(partition).offset() - from);
        }
        return behind;
    }

    private Map<TopicPartition, ListOffsetsResultInfo> offsets(List<TopicPartition> partitions, OffsetSpec which)
            throws InterruptedException, ExecutionException, TimeoutException {
        return kafka.listOffsets(partitions.stream().collect(Collectors.toMap(partition -> partition, _ -> which)))
                .all()
                .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }
}
