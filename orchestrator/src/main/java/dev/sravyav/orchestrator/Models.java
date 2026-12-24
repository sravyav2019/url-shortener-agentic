package dev.sravyav.orchestrator;

import com.anthropic.bedrock.backends.BedrockBackend;
import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.helpers.MessageAccumulator;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.StopReason;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sts.StsClient;

/** Where agent replies come from: live Claude on Bedrock, or a labelled recording of an earlier live run. */
public interface Models {

    String complete(String mode, String scenario, String agent, int attempt, String system, String user);

    class Default implements Models {
        private final String profile;
        private final String region;
        private final String model;
        private final String localModel;
        private final Path recordings;
        private final Path logs;
        private AnthropicClient client;

        public Default(String profile, String region, String model, String localModel, Path recordings, Path logs) {
            this.logs = logs;
            this.localModel = localModel;
            this.profile = profile;
            this.region = region;
            this.model = model;
            this.recordings = recordings;
        }

        @Override
        public String complete(String mode, String scenario, String agent, int attempt, String system, String user) {
            Path file = recordings.resolve(scenario).resolve(agent + "-" + attempt + ".json");
            try {
                if ("replay".equals(mode)) return Files.readString(file);
                String reply = "local".equals(mode) ? local(agent, system, user) : live(system, user);
                Files.createDirectories(file.getParent());
                Files.writeString(file, reply);
                return reply;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        /** An open-weight model served by Ollama on this machine. No AWS account and no cost. */
        private String local(String agent, String system, String user) throws IOException {
            var body = Json.write(Map.of(
                    "model", localModel,
                    "stream", true,
                    "format", "json",
                    "options", Map.of("num_ctx", 24_576, "temperature", 0.1, "num_predict", 6_000, "repeat_penalty", 1.1),
                    "messages", List.of(Map.of("role", "system", "content", system),
                            Map.of("role", "user", "content", user))));
            var request = HttpRequest.newBuilder(URI.create("http://localhost:11434/api/chat"))
                    .timeout(Duration.ofMinutes(20))
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            // The partial reply is kept on disk so a slow or looping model can be inspected while it runs.
            Files.createDirectories(logs);
            var deadline = System.nanoTime() + Duration.ofMinutes(20).toNanos();
            var text = new StringBuilder();
            try {
                var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofLines());
                try (var lines = response.body();
                     var log = Files.newBufferedWriter(logs.resolve("model-" + agent + ".log"))) {
                    if (response.statusCode() != 200) {
                        throw new IllegalStateException("Local model error " + response.statusCode() + ": "
                                + String.join(" ", lines.toList()));
                    }
                    for (var it = lines.iterator(); it.hasNext(); ) {
                        var json = Json.object(it.next());
                        String piece = json.path("message").path("content").asText();
                        text.append(piece);
                        log.write(piece);
                        log.flush();
                        if (json.path("done").asBoolean()) {
                            if (!"stop".equals(json.path("done_reason").asText())) {
                                throw new IllegalStateException("Local model did not finish normally: "
                                        + json.path("done_reason").asText());
                            }
                            return text.toString();
                        }
                        if (System.nanoTime() > deadline) throw new IllegalStateException("Local model took over 20 minutes");
                    }
                }
                throw new IllegalStateException("Local model reply ended early");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Model call cancelled", e);
            }
        }

        private String live(String system, String user) {
            var params = MessageCreateParams.builder()
                    .model(model)
                    .maxTokens(32_000L)
                    .system(system)
                    .addUserMessage(user)
                    .build();
            var accumulator = MessageAccumulator.create();
            try (var stream = client().messages().createStreaming(params)) {
                stream.stream().forEach(accumulator::accumulate);
            }
            Message message = accumulator.message();
            var stop = message.stopReason().orElse(null);
            if (!StopReason.END_TURN.equals(stop)) {
                throw new IllegalStateException("Model did not finish normally: " + stop);
            }
            var text = new StringBuilder();
            message.content().forEach(block -> block.text().ifPresent(t -> text.append(t.text())));
            return text.toString();
        }

        private synchronized AnthropicClient client() {
            if (client == null) {
                var credentials = ProfileCredentialsProvider.create(profile);
                try (var sts = StsClient.builder().credentialsProvider(credentials).region(Region.of(region)).build()) {
                    if (sts.getCallerIdentity().arn().endsWith(":root")) {
                        throw new IllegalStateException("Refusing to run agents with AWS root credentials");
                    }
                }
                client = AnthropicOkHttpClient.builder()
                        .backend(BedrockBackend.builder()
                                .awsCredentialsProvider(credentials)
                                .region(Region.of(region))
                                .build())
                        .maxRetries(0) // the engine counts attempts itself
                        .timeout(Duration.ofMinutes(10))
                        .build();
            }
            return client;
        }
    }
}
