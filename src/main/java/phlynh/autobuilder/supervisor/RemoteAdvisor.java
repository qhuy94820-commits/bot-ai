package phlynh.autobuilder.supervisor;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import phlynh.autobuilder.config.BuilderConfig;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** Optional remote advisor. Off unless aiEnabled, aiModel and the key environment variable are all set. */
public final class RemoteAdvisor {
    private static final String SYSTEM = "You supervise a Minecraft auto-builder that is stuck. Reply with one JSON object "
            + "only: {\"action\":\"<name>\",\"target\":<index>} where <name> is one of build_temp_scaffold, "
            + "clear_temp_scaffold, clear_obstruction, defer_zone, force_restock, breach_and_seal, skip_block, and "
            + "<index> is the 0-based index into the listed failing blocks, or -1.";

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private static String key(BuilderConfig cfg) {
        String k = System.getenv(cfg.aiKeyEnv);
        return k == null || k.isBlank() ? null : k;
    }

    public boolean enabled(BuilderConfig cfg) {
        return cfg.aiEnabled && !cfg.aiModel.isBlank() && key(cfg) != null;
    }

    /** Completes with the raw model text, or empty on any failure. Never blocks the calling thread. */
    public CompletableFuture<Optional<String>> ask(BuilderConfig cfg, String prompt) {
        try {
            JsonObject body = new JsonObject();
            body.addProperty("model", cfg.aiModel);
            body.addProperty("max_tokens", 200);
            body.addProperty("system", SYSTEM);
            JsonArray messages = new JsonArray();
            JsonObject m = new JsonObject();
            m.addProperty("role", "user");
            m.addProperty("content", prompt);
            messages.add(m);
            body.add("messages", messages);

            HttpRequest req = HttpRequest.newBuilder(URI.create(cfg.aiEndpoint))
                    .timeout(Duration.ofSeconds(cfg.aiTimeoutSeconds))
                    .header("content-type", "application/json")
                    .header("x-api-key", key(cfg))
                    .header("anthropic-version", "2023-06-01")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                    .build();

            return http.sendAsync(req, HttpResponse.BodyHandlers.ofString()).thenApply(r -> {
                if (r.statusCode() / 100 != 2) return Optional.<String>empty();
                try {
                    JsonObject o = JsonParser.parseString(r.body()).getAsJsonObject();
                    String text = o.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
                    return Optional.of(text);
                } catch (RuntimeException e) {
                    return Optional.<String>empty();
                }
            });
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
    }
}
