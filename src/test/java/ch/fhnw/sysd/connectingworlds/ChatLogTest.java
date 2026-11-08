package ch.fhnw.sysd.connectingworlds;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ChatLogTest {

    @TempDir
    Path dir;

    @Test
    void appendsMessagesInOrderAsJsonLines() throws IOException {
        ChatLog chatLog = new ChatLog();
        chatLog.file = dir.resolve("chatlog.jsonl").toString();

        chatLog.append("eliza", "roberta", "Hi \"Roberta\"");
        chatLog.append("roberta", "eliza", "Hello Eliza");

        List<String> lines = Files.readAllLines(dir.resolve("chatlog.jsonl"));
        assertEquals(2, lines.size());
        JsonObject first = Json.createReader(new StringReader(lines.get(0))).readObject();
        assertEquals("eliza", first.getString("from"));
        assertEquals("roberta", first.getString("to"));
        assertEquals("Hi \"Roberta\"", first.getString("message"));
        assertEquals("roberta", Json.createReader(new StringReader(lines.get(1))).readObject().getString("from"));
    }
}
