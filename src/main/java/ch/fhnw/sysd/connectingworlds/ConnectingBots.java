package ch.fhnw.sysd.connectingworlds;

import io.micrometer.core.annotation.Timed;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.jboss.logging.Logger;


import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

@Singleton
public class ConnectingBots {

    private static final Logger LOG = Logger.getLogger(ConnectingBots.class);

    public static String POSITIVEURLCHARS = "[A-Za-z0-9-._~:\\/?#\\[\\]@!$&'()*+,;=%]+";

    List<ChatMessage> messages = new ArrayList<>();

    @Inject
    IWorld configuration;

    Balancer balancer;

    String lastMessage;

    private final HttpClient httpClient;

    // held while a chat round (incl. open bot request) is running
    private final ReentrantLock chatLock = new ReentrantLock();
    private volatile boolean shuttingDown = false;

    @Inject
    MeterRegistry registry;

    @Inject
    ChatLog chatLog;

    public ConnectingBots() {
        httpClient = HttpClient.newBuilder()
                .build();
        lastMessage = "Let's start...What is the meaning of anything?";
    }

    @Scheduled(every = "30s")
    @Timed
    void chat() {
        if (shuttingDown) {
            return; // raus aus der methode, keine frage wird gestellt
        }
        chatLock.lock(); // frägt gerade einen bot, Schild ist hoch
        try {
            doChat(); // frage stellen
        } finally {
            chatLock.unlock(); // frage gestellt
        }
    }

    // fired on SIGTERM: stop new rounds, wait for the open answer of eliza/roberta
    void onStop(@Observes ShutdownEvent ev) throws InterruptedException { // hört das SIGTERM 
        shuttingDown = true; // setzt auf true
        LOG.info("Shutting down, waiting for open answers...");
        if (chatLock.tryLock(20, TimeUnit.SECONDS)) { // will das Schild nehmen, sofern frei
            LOG.info("No open answers left. Connecting worlds says goodbye!");
        } else {
            LOG.warn("Open answer did not finish in time, shutting down anyway");
        }
    }

    void doChat() {
        if (balancer == null) {
            balancer = Balancer.getBalancer(configuration.chatbots());
            String lognames = balancer.getRegisteredChatbots().stream()
                    .map(IChatbot::name)
                    .collect(Collectors.joining(";", "{", "}"));
            String logurls = balancer.getRegisteredChatbots().stream()
                    .map(IChatbot::url)
                    .collect(Collectors.joining(";", "{", "}"));
            LOG.info("Chatbotnames registered: "+lognames);
            LOG.info("Chatboturls registered: "+logurls);
        }
        final IChatbot lastChatbot = balancer.getCurrentChatbot();
        final IChatbot nextChatbot = balancer.getNextChatbot();
        if (nextChatbot instanceof IChatbot.NoChatbot) {
            LOG.info("No chatbot registered, doing nothing");
        } else {
            lastMessage = lastMessage.replace(" ", "%20");
            String newMessage = getMessage(nextChatbot, lastMessage);
            ChatMessage messageToAdd = new ChatMessage(lastChatbot.name(), nextChatbot.name(), newMessage);
            LOG.info("Message: " + messageToAdd.toString());
            messages.add(messageToAdd);
            // newMessage is the answer of nextChatbot to lastChatbot
            chatLog.append(nextChatbot.name(), lastChatbot.name(), newMessage);
            LOG.info(nextChatbot.name()+" => "+ lastChatbot.name()+":"+ newMessage);
            registry.counter("coordinated.message", "from", nextChatbot.name(), "to",lastChatbot.name(),"message", newMessage)
                    .increment();
            lastMessage=newMessage;
        }
    }


    String getMessage(IChatbot chatbot, String message) {
        try {
            String uriString = String.format("%s%s", chatbot.url(), message);
            LOG.debug("Constructing "+uriString+" out of "+chatbot.url()+" and "+message);
            if (!uriString.matches(POSITIVEURLCHARS)) {
                String invalidChars = uriString.replaceAll(POSITIVEURLCHARS, "");
                LOG.debug("InvalidChars found "+invalidChars);
                for (char toReplace : invalidChars.toCharArray()){
                    uriString = uriString.replace(Character.toString(toReplace),"");
                }
                LOG.debug("URI new set to "+uriString);
            }
            final URI uri =  URI.create(uriString);
            final HttpRequest request = HttpRequest.newBuilder()
                    .GET()
                    .uri(uri)
                    .timeout(Duration.ofSeconds(10))
                    .build();
            return this.httpClient.send(request,HttpResponse.BodyHandlers.ofString()).body();
        } catch (IOException | InterruptedException e) {
            LOG.error("HTTPConnection not working" + e.getMessage());
            return "";
        }
    }
}
