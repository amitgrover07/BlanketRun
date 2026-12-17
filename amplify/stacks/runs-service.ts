import { RemovalPolicy, Stack } from 'aws-cdk-lib';
import * as ddb from 'aws-cdk-lib/aws-dynamodb';

// RunsTable — the consistency core (02-architecture.md §5.3). PK/SK single-table design,
// three GSIs, streams for the future stream publisher, TTL, PITR.
export function buildRunsTable(stack: Stack, isProd: boolean): ddb.TableV2 {
  return new ddb.TableV2(stack, 'RunsTable', {
    partitionKey: { name: 'PK', type: ddb.AttributeType.STRING },
    sortKey: { name: 'SK', type: ddb.AttributeType.STRING },
    billing: ddb.Billing.onDemand(),
    dynamoStream: ddb.StreamViewType.NEW_AND_OLD_IMAGES,
    timeToLiveAttribute: 'expireAt',
    pointInTimeRecovery: true,
    deletionProtection: isProd,
    removalPolicy: isProd ? RemovalPolicy.RETAIN : RemovalPolicy.DESTROY,
    globalSecondaryIndexes: [
      { indexName: 'GSI1', partitionKey: { name: 'GSI1PK', type: ddb.AttributeType.STRING },
        sortKey: { name: 'GSI1SK', type: ddb.AttributeType.STRING } },
      { indexName: 'GSI2', partitionKey: { name: 'GSI2PK', type: ddb.AttributeType.STRING },
        sortKey: { name: 'GSI2SK', type: ddb.AttributeType.STRING } },
      { indexName: 'GSI3', partitionKey: { name: 'GSI3PK', type: ddb.AttributeType.STRING },
        sortKey: { name: 'GSI3SK', type: ddb.AttributeType.STRING } },
    ],
  });
}

// Powertools idempotency store (03-aws-implementation-guide.md §6): PK `id`, TTL `expiration`.
export function buildIdempotencyTable(stack: Stack, isProd: boolean): ddb.TableV2 {
  return new ddb.TableV2(stack, 'IdempotencyTable', {
    partitionKey: { name: 'id', type: ddb.AttributeType.STRING },
    billing: ddb.Billing.onDemand(),
    timeToLiveAttribute: 'expiration',
    deletionProtection: isProd,
    removalPolicy: isProd ? RemovalPolicy.RETAIN : RemovalPolicy.DESTROY,
  });
}
