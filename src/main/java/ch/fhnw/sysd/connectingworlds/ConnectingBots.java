package ch.fhnw.sysd.connectingworlds;

import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.scheduler.Scheduled;
import io.smallrye.common.annotation.Blocking;
import io.smallrye.reactive.messaging.MutinyEmitter;
import io.smallrye.reactive.messaging.rabbitmq.OutgoingRabbitMQMetadata;
import io.vertx.core.json.JsonObject;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Incoming;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.eclipse.microprofile.reactive.messaging.Metadata;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Asks the bots over RabbitMQ (queue per bot) and receives their answers from the queue "cw".
 * Only one question is in flight: the next one is sent after the answer is in the chat log.
 */
@Singleton
public class ConnectingBots {

    private static final Logger LOG = Logger.getLogger(ConnectingBots.class);

    List<ChatMessage> messages = new ArrayList<>();

    @Inject
    IWorld configuration;

    @Inject
    ChatLog chatLog;

    @Inject
    MeterRegistry registry;

    @Inject
    @Channel("asks")
    MutinyEmitter<JsonObject> asks;

    private static final Duration ASK_AGAIN_AFTER = Duration.ofMinutes(2);

    // time of the open question, null if no question is open
    private Instant askedAt;

    // synchronized: an answer is never handled while a question is still being sent
    @Scheduled(every = "30s", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    synchronized void ask() {
        // wait for the answer, but ask again (same id) if it takes too long, e.g. the queue did not exist yet
        if (askedAt != null && askedAt.plus(ASK_AGAIN_AFTER).isAfter(Instant.now())) {
            return;
        }
        String bot = nextBot();
        JsonObject question = new JsonObject()
                .put("id", chatLog.lastId() + 1)
                .put("message", chatLog.lastMessage());
        // default exchange: the routing key is the name of the queue (= name of the bot)
        OutgoingRabbitMQMetadata metadata = new OutgoingRabbitMQMetadata.Builder()
                .withRoutingKey(bot)
                .withDeliveryMode(2) // persistent: survives a broker restart
                .build();
        // blocks until the broker has confirmed the message
        asks.sendMessageAndAwait(Message.of(question, Metadata.of(metadata)));
        askedAt = Instant.now();
        LOG.info("Asked " + bot + ": " + question.encode());
    }

    // acked when the method returns, requeued when it throws (e.g. blob not writable)
    @Incoming("answers")
    @Blocking
    synchronized void onAnswer(JsonObject answer) throws Exception {
        long id = answer.getLong("id");
        if (id <= chatLog.lastId()) {
            LOG.info("Duplicate answer " + id + " skipped");
            return;
        }
        String from = answer.getString("from");
        String to = chatLog.lastFrom();
        String message = answer.getString("message");
        try {
            chatLog.append(id, from, to, message);
        } catch (IOException e) {
            // wait before the answer goes back to the queue, otherwise it comes back immediately in a loop
            LOG.error("Could not write chat log, retry in 5s: " + e.getMessage());
            Thread.sleep(5000);
            throw e;
        }
        messages.add(new ChatMessage(from, to, message));
        registry.counter("coordinated.message", "from", from, "to", to, "message", message).increment();
        LOG.info(from + " => " + to + ": " + message);
        askedAt = null;
    }

    // round robin: the bot after the one that spoke last
    String nextBot() {
        List<String> bots = configuration.chatbots();
        return bots.get((bots.indexOf(chatLog.lastFrom()) + 1) % bots.size());
    }
}
