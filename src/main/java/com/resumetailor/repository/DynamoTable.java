package com.resumetailor.repository;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.Delete;
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * One DynamoDB table holding records of type T. Keys (and any condition attributes from
 * {@code extra}) are top-level attributes; the record itself is JSON in {@code data}, so nested
 * structures need no per-type converters.
 */
public final class DynamoTable<T> {

    /** A condition expression with its placeholders. */
    public record Condition(String expression, Map<String, String> names, Map<String, AttributeValue> values) {
        public static Condition of(String expression) {
            return new Condition(expression, Map.of(), Map.of());
        }
    }

    private final DynamoDbClient db;
    private final JsonMapper json;
    private final String name;
    private final Tables.Spec spec;
    private final Class<T> type;
    private final Function<T, String> partitionKey;
    private final Function<T, String> sortKey;
    private final Function<T, Map<String, AttributeValue>> extra;

    public DynamoTable(DynamoDbClient db, JsonMapper json, String prefix, Tables.Spec spec, Class<T> type,
                       Function<T, String> partitionKey, Function<T, String> sortKey,
                       Function<T, Map<String, AttributeValue>> extra) {
        this.db = db;
        this.json = json;
        this.name = Tables.name(prefix, spec);
        this.spec = spec;
        this.type = type;
        this.partitionKey = partitionKey;
        this.sortKey = sortKey;
        this.extra = extra == null ? v -> Map.of() : extra;
    }

    public static AttributeValue s(String value) {
        return AttributeValue.fromS(value);
    }

    public static AttributeValue n(long value) {
        return AttributeValue.fromN(Long.toString(value));
    }

    public String name() {
        return name;
    }

    public Map<String, AttributeValue> key(String pk, String sk) {
        Map<String, AttributeValue> key = new HashMap<>();
        key.put(spec.partitionKey(), s(pk));
        if (spec.sortKey() != null) {
            key.put(spec.sortKey(), s(sk));
        }
        return key;
    }

    public Map<String, AttributeValue> toItem(T value) {
        Map<String, AttributeValue> item = new HashMap<>(key(partitionKey.apply(value),
                sortKey == null ? null : sortKey.apply(value)));
        item.put("data", s(json.writeValueAsString(value)));
        item.putAll(extra.apply(value));
        return item;
    }

    private T fromItem(Map<String, AttributeValue> item) {
        return json.readValue(item.get("data").s(), type);
    }

    public Optional<T> get(String pk, String sk) {
        Map<String, AttributeValue> item = db.getItem(GetItemRequest.builder()
                .tableName(name).key(key(pk, sk)).consistentRead(true).build()).item();
        return item == null || item.isEmpty() ? Optional.empty() : Optional.of(fromItem(item));
    }

    public Optional<T> get(String pk) {
        return get(pk, null);
    }

    /** All items under one partition key, sorted by the sort key. */
    public List<T> query(String pk, boolean descending) {
        List<T> results = new ArrayList<>();
        Map<String, AttributeValue> start = null;
        do {
            QueryResponse page = db.query(QueryRequest.builder()
                    .tableName(name)
                    .keyConditionExpression("#pk = :pk")
                    .expressionAttributeNames(Map.of("#pk", spec.partitionKey()))
                    .expressionAttributeValues(Map.of(":pk", s(pk)))
                    .scanIndexForward(!descending)
                    .consistentRead(true)
                    .exclusiveStartKey(start)
                    .build());
            page.items().forEach(item -> results.add(fromItem(item)));
            start = page.hasLastEvaluatedKey() && !page.lastEvaluatedKey().isEmpty() ? page.lastEvaluatedKey() : null;
        } while (start != null);
        return results;
    }

    public void put(T value) {
        db.putItem(PutItemRequest.builder().tableName(name).item(toItem(value)).build());
    }

    /** @return false when the condition did not hold (nothing written) */
    public boolean put(T value, Condition condition) {
        try {
            PutItemRequest.Builder request = PutItemRequest.builder().tableName(name).item(toItem(value))
                    .conditionExpression(condition.expression());
            if (!condition.names().isEmpty()) {
                request.expressionAttributeNames(condition.names());
            }
            if (!condition.values().isEmpty()) {
                request.expressionAttributeValues(condition.values());
            }
            db.putItem(request.build());
            return true;
        } catch (ConditionalCheckFailedException e) {
            return false;
        }
    }

    /** Writes only if no item with this key exists. */
    public boolean putIfAbsent(T value) {
        return put(value, Condition.of("attribute_not_exists(" + spec.partitionKey() + ")"));
    }

    public void delete(String pk, String sk) {
        db.deleteItem(DeleteItemRequest.builder().tableName(name).key(key(pk, sk)).build());
    }

    public TransactWriteItem putTx(T value) {
        return TransactWriteItem.builder().put(Put.builder().tableName(name).item(toItem(value)).build()).build();
    }

    public TransactWriteItem putTx(T value, Condition condition) {
        Put.Builder put = Put.builder().tableName(name).item(toItem(value)).conditionExpression(condition.expression());
        if (!condition.names().isEmpty()) {
            put.expressionAttributeNames(condition.names());
        }
        if (!condition.values().isEmpty()) {
            put.expressionAttributeValues(condition.values());
        }
        return TransactWriteItem.builder().put(put.build()).build();
    }

    public TransactWriteItem deleteTx(String pk, String sk) {
        return TransactWriteItem.builder().delete(Delete.builder().tableName(name).key(key(pk, sk)).build()).build();
    }
}
