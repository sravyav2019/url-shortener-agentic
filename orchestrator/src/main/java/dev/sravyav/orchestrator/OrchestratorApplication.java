package dev.sravyav.orchestrator;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

@SpringBootApplication
public class OrchestratorApplication {
    public static void main(String[] args) {
        SpringApplication.run(OrchestratorApplication.class, args);
    }

    /** AWS DynamoDB using a named profile. Setting an endpoint switches to DynamoDB Local with dummy keys. */
    @Bean
    DynamoDbClient dynamo(@Value("${app.dynamodb.endpoint:}") String endpoint,
                          @Value("${app.dynamodb.profile}") String profile,
                          @Value("${app.aws-region}") String region) {
        var client = DynamoDbClient.builder().region(Region.of(region));
        if (endpoint.isBlank()) return client.credentialsProvider(ProfileCredentialsProvider.create(profile)).build();
        return client.endpointOverride(URI.create(endpoint))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "local")))
                .build();
    }

    @Bean
    Store store(DynamoDbClient dynamo) {
        return new DynamoStore(dynamo);
    }

    @Bean
    Workspace workspace(@Value("${app.target-dir}") String targetDir, @Value("${app.runs-dir}") String runsDir,
                        @Value("${app.sandbox:auto}") String sandbox) {
        return new SandboxWorkspace(path(targetDir), path(runsDir), sandbox);
    }

    @Bean
    Models models(@Value("${app.aws-profile}") String profile, @Value("${app.aws-region}") String region,
                  @Value("${app.model}") String model, @Value("${app.local-model}") String localModel,
                  @Value("${app.claude-cli-model}") String cliModel, @Value("${app.recordings-dir}") String recordingsDir,
                  @Value("${app.runs-dir}") String runsDir) {
        return new Models.Default(profile, region, model, localModel, cliModel, path(recordingsDir), path(runsDir));
    }

    @Bean
    Engine engine(Store store, Workspace workspace, Models models, @Value("${app.runs-dir}") String runsDir) {
        return new Engine(store, workspace, models, path(runsDir));
    }

    @Bean
    ReviewerToken reviewerToken(@Value("${app.runs-dir}") String runsDir) throws IOException {
        Path runs = path(runsDir);
        Files.createDirectories(runs);
        Path file = runs.resolve("reviewer-token");
        if (!Files.exists(file)) {
            // Windows has no POSIX permissions: there the file inherits those of its folder.
            if (runs.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            }
            Files.writeString(file, UUID.randomUUID().toString());
        }
        return new ReviewerToken(Files.readString(file).trim());
    }

    @Bean
    ApplicationRunner resume(Engine engine) {
        return args -> engine.recover();
    }

    /** Spring cannot convert relative values such as "../target" to a Path itself. */
    private static Path path(String value) {
        return Path.of(value).toAbsolutePath().normalize();
    }

    record ReviewerToken(String value) {}
}
