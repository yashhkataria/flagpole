package io.github.yashhkataria.flagpole.server.sdkapi;

import io.github.yashhkataria.flagpole.server.store.ChangeLogged;
import io.lettuce.core.ClientOptions.DisconnectedBehavior;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientOptionsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Tells the other replicas that an environment changed (design section 8). Redis forgets a message
 * nobody is listening to, so it carries only "look at Postgres", never the change: a lost one costs
 * a few seconds until the next poll. Everything keeps working without Redis, only slower.
 */
@Component
class RemoteDoorbell implements MessageListener {

  static final String CHANNEL = "flagpole.changes";

  private static final Logger log = LoggerFactory.getLogger(RemoteDoorbell.class);

  private final String me = UUID.randomUUID().toString();
  private final SnapshotDoorbell local;
  private final RedisMessageListenerContainer subscription;
  private final Rings outgoing;
  private boolean redisFailed; // the outgoing thread only

  RemoteDoorbell(
      StringRedisTemplate redis,
      RedisMessageListenerContainer subscription,
      SnapshotDoorbell local) {
    this.local = local;
    this.subscription = subscription;
    this.outgoing = new Rings("remote-doorbell", change -> publish(redis, change));
    subscription.addMessageListener(this, new ChannelTopic(CHANNEL));
  }

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  void ring(ChangeLogged change) {
    outgoing.add(change);
  }

  private void publish(StringRedisTemplate redis, ChangeLogged change) {
    try {
      redis.convertAndSend(CHANNEL, me + " " + change.project() + " " + change.env());
      redisFailed = false;
    } catch (DataAccessException e) {
      if (!redisFailed) { // once per outage
        log.warn("Redis isn't answering; other replicas follow at their next poll", e);
      }
      redisFailed = true;
    }
  }

  @Override
  public void onMessage(Message message, byte[] pattern) {
    String[] parts = new String(message.getBody(), StandardCharsets.UTF_8).split(" ");
    if (parts.length == 3 && !parts[0].equals(me)) {
      local.ring(new ChangeLogged(parts[1], parts[2]));
    }
  }

  /**
   * Subscribes, and tries again until it works: started by Spring itself, the subscription would
   * stop the whole server from starting while Redis is down.
   */
  @Scheduled(fixedDelayString = "${flagpole.redis.retry-interval:5s}")
  void subscribe() {
    if (subscription.isRunning()) {
      return; // it reconnects by itself
    }
    try {
      subscription.start();
      log.info("listening for changes on other replicas");
    } catch (RuntimeException e) {
      subscription.stop();
      log.warn("can't subscribe to Redis, will try again: {}", e.toString());
    }
  }

  @PreDestroy
  void stop() {
    outgoing.close();
  }

  @Configuration(proxyBeanMethods = false)
  static class RedisConfiguration {

    @Bean
    RedisMessageListenerContainer subscription(RedisConnectionFactory connections) {
      RedisMessageListenerContainer container = new RedisMessageListenerContainer();
      container.setConnectionFactory(connections);
      container.setAutoStartup(false); // see RemoteDoorbell#subscribe
      return container;
    }

    /** While disconnected, fail at once instead of queueing messages nobody needs later. */
    @Bean
    LettuceClientOptionsBuilderCustomizer rejectWhileDisconnected() {
      return options -> options.disconnectedBehavior(DisconnectedBehavior.REJECT_COMMANDS);
    }
  }
}
