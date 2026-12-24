package dev.sravyav.orchestrator;

import com.fasterxml.jackson.core.type.TypeReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

/** Two tables: the latest snapshot per run, and an append-only list of audit events. */
public class DynamoStore implements Store {
    private static final String RUNS = "orchestrator_runs";
    private static final String EVENTS = "orchestrator_events";
    private final DynamoDbClient db;
    private volatile boolean tablesReady;

    public DynamoStore(DynamoDbClient db) {
        this.db = db;
    }

    private void ensureTables() {
        if (tablesReady) return;
        create(RUNS, "id", null);
        create(EVENTS, "runId", "seq");
        tablesReady = true;
    }

    private void create(String table, String hashKey, String rangeKey) {
        var keys = new ArrayList<KeySchemaElement>();
        var attributes = new ArrayList<AttributeDefinition>();
        keys.add(KeySchemaElement.builder().attributeName(hashKey).keyType(KeyType.HASH).build());
        attributes.add(AttributeDefinition.builder().attributeName(hashKey).attributeType(ScalarAttributeType.S).build());
        if (rangeKey != null) {
            keys.add(KeySchemaElement.builder().attributeName(rangeKey).keyType(KeyType.RANGE).build());
            attributes.add(AttributeDefinition.builder().attributeName(rangeKey).attributeType(ScalarAttributeType.N).build());
        }
        try {
            db.createTable(b -> b.tableName(table).keySchema(keys).attributeDefinitions(attributes)
                    .billingMode(BillingMode.PAY_PER_REQUEST));
        } catch (ResourceInUseException alreadyThere) {
            // table exists from an earlier start
        }
        db.waiter().waitUntilTableExists(b -> b.tableName(table)); // AWS creates tables in the background
    }

    @Override
    public void save(Run run, Map<String, Object> event) {
        ensureTables();
        var runItem = Map.of("id", s(run.id), "body", s(Json.write(run)));
        var eventItem = Map.of("runId", s(run.id), "seq", n((Long) event.get("seq")), "body", s(Json.write(event)));
        db.transactWriteItems(t -> t.transactItems(
                TransactWriteItem.builder().put(p -> p.tableName(RUNS).item(runItem)).build(),
                TransactWriteItem.builder().put(p -> p.tableName(EVENTS).item(eventItem)
                        .conditionExpression("attribute_not_exists(runId)")).build()));
    }

    @Override
    public Run load(String id) {
        ensureTables();
        var item = db.getItem(g -> g.tableName(RUNS).key(Map.of("id", s(id))).consistentRead(true)).item();
        return item.isEmpty() ? null : Json.read(item.get("body").s(), Run.class);
    }

    @Override
    public List<Run> all() {
        ensureTables();
        return db.scanPaginator(q -> q.tableName(RUNS)).items().stream()
                .map(i -> Json.read(i.get("body").s(), Run.class)).toList();
    }

    @Override
    public List<Map<String, Object>> events(String runId) {
        ensureTables();
        return db.queryPaginator(q -> q.tableName(EVENTS).keyConditionExpression("runId = :r")
                        .expressionAttributeValues(Map.of(":r", s(runId)))).items().stream()
                .map(i -> Json.read(i.get("body").s(), new TypeReference<Map<String, Object>>() {})).toList();
    }

    private static AttributeValue s(String value) {
        return AttributeValue.builder().s(value).build();
    }

    private static AttributeValue n(long value) {
        return AttributeValue.builder().n(Long.toString(value)).build();
    }
}
