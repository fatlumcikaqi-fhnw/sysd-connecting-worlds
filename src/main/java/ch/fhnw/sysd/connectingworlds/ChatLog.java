package ch.fhnw.sysd.connectingworlds;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;

/**
 * Persists the transcript as an append-only JSON lines file on the blob volume.
 * Single writer (CW runs as one instance), so the order of the chat is kept without any locking.
 * The number of lines is the id of the last answer, so it survives a restart and is used to skip duplicates.
 */
@Singleton
public class ChatLog {

    // /work/data is the mountPath of the PVC in the statefulset
    private static final Path FILE = Path.of("/work/data/chatlog.jsonl");

    private long lastId;
    private String lastFrom = "";
    private String lastMessage = "Let's start...What is the meaning of anything?";

    // read the file once at startup, afterwards everything is counted in memory
    @PostConstruct
    void load() {
        try {
            if (Files.exists(FILE)) {
                List<String> lines = Files.readAllLines(FILE);
                lastId = lines.size();
                if (lastId > 0) {
                    JsonObject last = new JsonObject(lines.get(lines.size() - 1));
                    lastFrom = last.getString("from");
                    lastMessage = last.getString("message");
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read chat log", e);
        }
    }

    long lastId() {
        return lastId;
    }

    String lastFrom() {
        return lastFrom;
    }

    String lastMessage() {
        return lastMessage;
    }

    // no catch: a failed write must reach the caller, otherwise the answer would be acked and lost
    // synchronized: search() never reads a half written line
    synchronized void append(long id, String from, String to, String message) throws IOException {
        String line = new JsonObject()
                .put("id", id)
                .put("time", Instant.now().toString())
                .put("from", from)
                .put("to", to)
                .put("message", message)
                .encode() + "\n";
        // open, append, close on every message: blobfuse uploads the blob when the file is closed
        Files.writeString(FILE, line, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        lastId = id;
        lastFrom = from;
        lastMessage = message;
    }

    // the newest lines whose message contains the keyword: read the whole file, walk it from the end
    synchronized JsonArray search(String keyword, int limit) {
        JsonArray found = new JsonArray();
        try {
            if (!Files.exists(FILE)) {
                return found;
            }
            List<String> lines = Files.readAllLines(FILE);
            for (int i = lines.size() - 1; i >= 0 && found.size() < limit; i--) {
                JsonObject line = new JsonObject(lines.get(i));
                if (line.getString("message", "").toLowerCase().contains(keyword)) {
                    found.add(line);
                }
            }
            return found;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read chat log", e);
        }
    }
}
