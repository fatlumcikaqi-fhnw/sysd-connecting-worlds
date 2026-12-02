package ch.fhnw.sysd.connectingworlds;

import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.sortedset.Range;
import io.quarkus.redis.datasource.sortedset.SortedSetCommands;
import io.quarkus.redis.datasource.sortedset.ZRangeArgs;
import io.quarkus.redis.datasource.value.SetArgs;
import io.quarkus.redis.datasource.value.ValueCommands;
import io.smallrye.faulttolerance.api.RateLimit;
import io.smallrye.faulttolerance.api.RateLimitException;
import io.vertx.core.json.JsonArray;
import org.eclipse.microprofile.faulttolerance.CircuitBreaker;
import org.eclipse.microprofile.faulttolerance.Fallback;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;

import java.util.HashMap;
import java.util.Map;

/**
 * Keyword search over the chat log with Redis as cache (cache-aside / lazy loading).
 * Hit: answer from Redis. Miss: search the chat log on the blob and keep the result in Redis for 30s.
 */
@Path("/")
public class SearchResource {

    private static final Logger LOG = Logger.getLogger(SearchResource.class);

    // 5 to 10 recent messages per keyword
    private static final int LIMIT = 10;
    private static final int TTL_SECONDS = 30;
    // sorted set with all words of the cached messages, score 0 -> sorted alphabetically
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
    @RateLimit(10)
    @CircuitBreaker(requestVolumeThreshold = 4, skipOn = RateLimitException.class)
    @Fallback(fallbackMethod = "searchChatlog", skipOn = RateLimitException.class)
    public String search(@QueryParam("q") @DefaultValue("") String q) {
        String keyword = q.trim().toLowerCase();
        String key = "search:" + keyword;
        String cached = cache.get(key);
        if (cached != null) {
            return cached; // hit
        }
        JsonArray found = chatLog.search(keyword, LIMIT); // miss
        cache.set(key, found.encode(), new SetArgs().ex(TTL_SECONDS));
        Map<String, Double> newWords = wordsOf(found);
        if (!newWords.isEmpty()) {
            words.zadd(WORDS, newWords);
        }
        return found.encode();
    }

    // first 10 words that start with the prefix
    @GET
    @Path("typeahead")
    @Produces(MediaType.APPLICATION_JSON)
    public String typeahead(@QueryParam("prefix") @DefaultValue("") String prefix) {
        String p = prefix.trim().toLowerCase();
        try {
            // lexicographic range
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

    // rate limit exceeded -> 429 Too Many Requests instead of 500
    @ServerExceptionMapper
    public Response rateLimited(RateLimitException e) {
        return Response.status(Response.Status.TOO_MANY_REQUESTS).build();
    }

    // fallback: Redis failed or circuit open
    public String searchChatlog(String q) {
        LOG.warn("Redis not available, searching the chat log");
        return chatLog.search(q.trim().toLowerCase(), LIMIT).encode();
    }
}
