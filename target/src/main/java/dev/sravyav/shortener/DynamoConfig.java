package dev.sravyav.shortener;

import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/**
 * With an endpoint set (tests), talks to DynamoDB Local with dummy keys. With a blank endpoint, talks to
 * AWS DynamoDB using the standard credential chain, for example AWS_PROFILE.
 */
@Configuration
public class DynamoConfig {
    @Bean
    DynamoDbClient dynamoDbClient(@Value("${app.dynamodb.endpoint:}") String endpoint) {
        var client = DynamoDbClient.builder().region(Region.US_WEST_2);
        if (endpoint.isBlank()) return client.build();
        return client.endpointOverride(URI.create(endpoint))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "local")))
                .build();
    }
}
