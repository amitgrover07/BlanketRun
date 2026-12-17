import { RemovalPolicy, Stack } from 'aws-cdk-lib';
import * as ddb from 'aws-cdk-lib/aws-dynamodb';

// NeedsTable (02-architecture.md §5.2): SHELTER#<id>/NEED#<needId>, GSI1 for open needs by org/city/status.
export function buildNeedsTable(stack: Stack, isProd: boolean): ddb.TableV2 {
  return new ddb.TableV2(stack, 'NeedsTable', {
    partitionKey: { name: 'PK', type: ddb.AttributeType.STRING },
    sortKey: { name: 'SK', type: ddb.AttributeType.STRING },
    billing: ddb.Billing.onDemand(),
    dynamoStream: ddb.StreamViewType.NEW_AND_OLD_IMAGES,
    timeToLiveAttribute: 'expireAt',
    pointInTimeRecovery: true,
    deletionProtection: isProd,
    removalPolicy: isProd ? RemovalPolicy.RETAIN : RemovalPolicy.DESTROY,
    globalSecondaryIndexes: [
      // GSI1PK = orgId#cityId#status, GSI1SK = urgency#validUntil — open-needs listing
      { indexName: 'GSI1', partitionKey: { name: 'GSI1PK', type: ddb.AttributeType.STRING },
        sortKey: { name: 'GSI1SK', type: ddb.AttributeType.STRING } },
    ],
  });
}
