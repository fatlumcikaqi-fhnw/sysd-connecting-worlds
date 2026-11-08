package ch.fhnw.sysd.connectingworlds;

import jakarta.inject.Singleton;
import jakarta.json.Json;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;

/**
 * Persists the transcript as an append-only JSON lines file on the blob volume.
 * Single writer (CW runs as one instance), so the order of the chat is kept without any locking.
 */
@Singleton
public class ChatLog {

    private static final Logger LOG = Logger.getLogger(ChatLog.class);

    @ConfigProperty(name = "chatlog.file", defaultValue = "/work/data/chatlog.jsonl")
    String file;

    void append(String from, String to, String message) {
        String line = Json.createObjectBuilder()
                .add("time", Instant.now().toString())
                .add("from", from)
                .add("to", to)
                .add("message", message)
                .build()
                + "\n";
        try {
            // open, append, close on every message: blobfuse uploads the blob when the file is closed
            Files.writeString(Path.of(file), line, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            // a storage problem must not stop the chat
            LOG.error("Could not write chat log: " + e.getMessage());
        }
    }
}
