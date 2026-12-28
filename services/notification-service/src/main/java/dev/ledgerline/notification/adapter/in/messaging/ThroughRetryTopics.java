package dev.ledgerline.notification.adapter.in.messaging;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.kafka.annotation.BackOff;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.retrytopic.DltStrategy;
import org.springframework.kafka.retrytopic.TopicSuffixingStrategy;

/**
 * A message that fails moves to a retry topic and the next one goes ahead, so events can be handled
 * out of order (ADR-0019). A listener that minds must not use this.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@RetryableTopic(
        attempts = "${notification.retry.attempts}",
        backOff =
                @BackOff(
                        delayString = "${notification.retry.delay}",
                        multiplierString = "${notification.retry.multiplier}",
                        maxDelayString = "${notification.retry.max-delay}"),
        topicSuffixingStrategy = TopicSuffixingStrategy.SUFFIX_WITH_INDEX_VALUE,
        retryTopicSuffix = "-notification-retry",
        dltTopicSuffix = "-notification-dlt",
        dltStrategy = DltStrategy.FAIL_ON_ERROR,
        numPartitions = "${notification.retry.topic-partitions}",
        replicationFactor = "${notification.retry.topic-replicas}")
@interface ThroughRetryTopics {}
