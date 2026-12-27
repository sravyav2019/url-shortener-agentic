package dev.sravyav.shortener;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;

/** A user as stored in the users table. createdAt is an ISO-8601 UTC instant in whole seconds. */
@DynamoDbBean
@JsonPropertyOrder({"userId", "name", "email", "createdAt"})
public class User {
    private String userId;
    private String name;
    private String email;
    private String createdAt;

    @DynamoDbPartitionKey
    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(String createdAt) {
        this.createdAt = createdAt;
    }
}
