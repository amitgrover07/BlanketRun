package org.blanketrun.common;
import com.amazonaws.services.dynamodbv2.local.main.ServerRunner;
import com.amazonaws.services.dynamodbv2.local.server.DynamoDBProxyServer;
import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.net.URI;
import java.net.ServerSocket;

/** Shared in-JVM DynamoDB Local test harness. Creates generic PK/SK tables (used by Runs and Needs). */
public class LocalDynamo {
  public static final String TABLE = "RunsTable-test";
  private DynamoDBProxyServer server;
  private DynamoDbClient client;
  private int port;

  public static LocalDynamo start() {
    LocalDynamo d = new LocalDynamo();
    try {
      try (ServerSocket s = new ServerSocket(0)) { d.port = s.getLocalPort(); }
      d.server = ServerRunner.createServerFromCommandLineArgs(
          new String[]{"-inMemory", "-port", Integer.toString(d.port)});
      d.server.start();
      d.client = DynamoDbClient.builder()
          .httpClient(UrlConnectionHttpClient.create())
          .endpointOverride(URI.create("http://localhost:" + d.port))
          .region(Region.AP_SOUTH_1)
          .credentialsProvider(StaticCredentialsProvider.create(
              AwsBasicCredentials.create("local", "local")))
          .build();
      return d;
    } catch (Exception e) { throw new IllegalStateException("DynamoDB Local start failed", e); }
  }

  public DynamoDbClient client() { return client; }

  /** Create a generic single-table PK/SK table (same shape for Runs and Needs), with the GSI3
   *  sparse index used by the available-bundles board (prod RunsTable also has GSI1/GSI2). */
  public void createTable(String tableName) {
    client.createTable(CreateTableRequest.builder()
        .tableName(tableName)
        .attributeDefinitions(
            AttributeDefinition.builder().attributeName("PK").attributeType(ScalarAttributeType.S).build(),
            AttributeDefinition.builder().attributeName("SK").attributeType(ScalarAttributeType.S).build(),
            AttributeDefinition.builder().attributeName("GSI1PK").attributeType(ScalarAttributeType.S).build(),
            AttributeDefinition.builder().attributeName("GSI1SK").attributeType(ScalarAttributeType.S).build(),
            AttributeDefinition.builder().attributeName("GSI3PK").attributeType(ScalarAttributeType.S).build(),
            AttributeDefinition.builder().attributeName("GSI3SK").attributeType(ScalarAttributeType.S).build())
        .keySchema(
            KeySchemaElement.builder().attributeName("PK").keyType(KeyType.HASH).build(),
            KeySchemaElement.builder().attributeName("SK").keyType(KeyType.RANGE).build())
        .globalSecondaryIndexes(
            // GSI1: org/city open-needs board (needs), sorted by urgency#time.
            GlobalSecondaryIndex.builder()
                .indexName("GSI1")
                .keySchema(
                    KeySchemaElement.builder().attributeName("GSI1PK").keyType(KeyType.HASH).build(),
                    KeySchemaElement.builder().attributeName("GSI1SK").keyType(KeyType.RANGE).build())
                .projection(Projection.builder().projectionType(ProjectionType.ALL).build())
                .build(),
            // GSI3: sparse available-bundles board (runs).
            GlobalSecondaryIndex.builder()
                .indexName("GSI3")
                .keySchema(
                    KeySchemaElement.builder().attributeName("GSI3PK").keyType(KeyType.HASH).build(),
                    KeySchemaElement.builder().attributeName("GSI3SK").keyType(KeyType.RANGE).build())
                .projection(Projection.builder().projectionType(ProjectionType.ALL).build())
                .build())
        .billingMode(BillingMode.PAY_PER_REQUEST)
        .build());
  }

  public void stop() {
    try { if (client != null) client.close(); if (server != null) server.stop(); }
    catch (Exception ignored) {}
  }
}
