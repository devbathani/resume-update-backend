package com.resumetailor.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClientBuilder;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.sqs.SqsClient;

import java.net.URI;

@Configuration
public class AwsConfig {

    @Bean
    public DynamoDbClient dynamoDbClient(AppProperties props) {
        DynamoDbClientBuilder builder = DynamoDbClient.builder()
                .region(Region.of(props.aws().region()))
                .httpClientBuilder(UrlConnectionHttpClient.builder());
        String endpoint = props.dynamo().endpoint();
        if (StringUtils.hasText(endpoint)) {
            // DynamoDB Local accepts any credentials.
            builder.endpointOverride(URI.create(endpoint))
                    .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "local")));
        }
        return builder.build();
    }

    @Bean
    @ConditionalOnProperty(name = "app.storage.mode", havingValue = "s3", matchIfMissing = true)
    public S3Client s3Client(AppProperties props) {
        return S3Client.builder().region(Region.of(props.aws().region()))
                .httpClientBuilder(UrlConnectionHttpClient.builder()).build();
    }

    @Bean
    @ConditionalOnProperty(name = "app.storage.mode", havingValue = "s3", matchIfMissing = true)
    public S3Presigner s3Presigner(AppProperties props) {
        return S3Presigner.builder().region(Region.of(props.aws().region())).build();
    }

    @Bean
    @ConditionalOnProperty(name = "app.runs.mode", havingValue = "sqs", matchIfMissing = true)
    public SqsClient sqsClient(AppProperties props) {
        return SqsClient.builder().region(Region.of(props.aws().region()))
                .httpClientBuilder(UrlConnectionHttpClient.builder()).build();
    }
}
