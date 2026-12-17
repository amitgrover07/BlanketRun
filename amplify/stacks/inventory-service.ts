import { RemovalPolicy, Stack } from 'aws-cdk-lib';
import * as ddb from 'aws-cdk-lib/aws-dynamodb';

// InventoryTable (02-architecture.md §5.1): POINT#<id>/BUNDLE#<id>, GSI1 orgId#cityId / createdAt (admin board).
export function buildInventoryTable(stack: Stack, isProd: boolean): ddb.TableV2 {
  return new ddb.TableV2(stack, 'InventoryTable', {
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
    ],
  });
}
