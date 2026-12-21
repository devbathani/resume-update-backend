package com.resumetailor.config;

import com.resumetailor.repository.Tables;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.CreateTableRequest;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Creates any missing tables in DynamoDB Local at startup (local profile only). */
@Component
@Profile({"local", "test"})
public class LocalTableInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(LocalTableInitializer.class);

    private final DynamoDbClient dynamo;
    private final String prefix;

    public LocalTableInitializer(DynamoDbClient dynamo, AppProperties props) {
        this.dynamo = dynamo;
        this.prefix = props.dynamo().tablePrefix();
    }

    @Override
    public void run(ApplicationArguments args) {
        Set<String> existing;
        try {
            existing = new HashSet<>(dynamo.listTables().tableNames());
        } catch (SdkClientException e) {
            log.warn("DynamoDB Local is not reachable; start it with `docker compose up -d`. Tables were not created.");
            return;
        }
        for (Tables.Spec spec : Tables.ALL) {
            String name = Tables.name(prefix, spec);
            if (existing.contains(name)) {
                continue;
            }
            List<KeySchemaElement> keys = new ArrayList<>();
            List<AttributeDefinition> attributes = new ArrayList<>();
            keys.add(KeySchemaElement.builder().attributeName(spec.partitionKey()).keyType(KeyType.HASH).build());
            attributes.add(stringAttribute(spec.partitionKey()));
            if (spec.sortKey() != null) {
                keys.add(KeySchemaElement.builder().attributeName(spec.sortKey()).keyType(KeyType.RANGE).build());
                attributes.add(stringAttribute(spec.sortKey()));
            }
            dynamo.createTable(CreateTableRequest.builder()
                    .tableName(name)
                    .keySchema(keys)
                    .attributeDefinitions(attributes)
                    .billingMode(BillingMode.PAY_PER_REQUEST)
                    .build());
            log.info("Created local table {}", name);
        }
    }

    private static AttributeDefinition stringAttribute(String name) {
        return AttributeDefinition.builder().attributeName(name).attributeType(ScalarAttributeType.S).build();
    }
}
