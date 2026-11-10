package ch.fhnw.sysd.connectingworlds;

import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.sortedset.Range;
import io.quarkus.redis.datasource.sortedset.SortedSetCommands;
import io.quarkus.redis.datasource.sortedset.ZRangeArgs;
import io.quarkus.redis.datasource.value.ValueCommands;
import io.vertx.core.json.JsonArray;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import org.jboss.logging.Logger;

import java.util.HashMap;
import java.util.Map;

/**
 * Keyword search over the chat log with Redis as cache (cache-aside / lazy loading).
 * Hit: answer from Redis. Miss: search the chat log on the blob and keep the result in Redis for 30s.
 * Redis down: answer from the chat log, so the search keeps working, only slower.
 */
@Path("/")
public class SearchResource {

    private static final Logger LOG = Logger.getLogger(SearchResource.class);

    // 5 to 10 recent messages per keyword (assignment)
    private static final int LIMIT = 10;
    // one chat round: a cached result is at most 30s behind the chat log
    private static final int TTL_SECONDS = 30;
    // bonus: sorted set with all words of the cached messages, score 0 -> sorted alphabetically
    private static final String WORDS = "typeahead";

    private final ChatLog chatLog;
    private final ValueCommands<String, String> cache;
    private final SortedSetCommands<String, String> words;

    public SearchResource(ChatLog chatLog, RedisDataSource redis) {
        this.chatLog = chatLog;
        this.cache = redis.value(String.class);
        this.words = redis.sortedSet(String.class);
    }

    @GET
    @Path("search")
    @Produces(MediaType.APPLICATION_JSON)
    public String search(@QueryParam("q") @DefaultValue("") String q) {
        String keyword = q.trim().toLowerCase();
        String key = "search:" + keyword;
        String cached;
        try {
            cached = cache.get(key);
        } catch (Exception e) {
            LOG.warn("Redis not reachable, searching the chat log: " + e.getMessage());
            return chatLog.search(keyword, LIMIT).encode();
        }
        if (cached != null) {
            return cached; // hit
        }
        JsonArray found = chatLog.search(keyword, LIMIT); // miss
        try {
            cache.setex(key, TTL_SECONDS, found.encode());
            Map<String, Double> newWords = wordsOf(found);
            if (!newWords.isEmpty()) {
                words.zadd(WORDS, newWords);
            }
        } catch (Exception e) {
            LOG.warn("Could not write to Redis: " + e.getMessage());
        }
        return found.encode();
    }

    // bonus: the first 10 words that start with the prefix
    @GET
    @Path("typeahead")
    @Produces(MediaType.APPLICATION_JSON)
    public String typeahead(@QueryParam("prefix") @DefaultValue("") String prefix) {
        String p = prefix.trim().toLowerCase();
        try {
            // lexicographic range from p to p + highest character = all words starting with p
            return new JsonArray(words.zrangebylex(WORDS, new Range<>(p, p + Character.MAX_VALUE), new ZRangeArgs().limit(0, LIMIT))).encode();
        } catch (Exception e) {
            LOG.warn("Redis not reachable, no suggestions: " + e.getMessage());
            return "[]";
        }
    }

    // every word of the found messages, all with score 0
    private static Map<String, Double> wordsOf(JsonArray found) {
        Map<String, Double> result = new HashMap<>();
        for (int i = 0; i < found.size(); i++) {
            for (String word : found.getJsonObject(i).getString("message", "").toLowerCase().split("\\P{L}+")) {
                if (!word.isEmpty()) {
                    result.put(word, 0.0);
                }
            }
        }
        return result;
    }
}
