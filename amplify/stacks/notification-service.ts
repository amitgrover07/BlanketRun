import { Duration, RemovalPolicy, Stack } from 'aws-cdk-lib';
import * as ddb from 'aws-cdk-lib/aws-dynamodb';
import * as lambda from 'aws-cdk-lib/aws-lambda';
import * as events from 'aws-cdk-lib/aws-events';
import * as targets from 'aws-cdk-lib/aws-events-targets';

// Notification service (arch §3): fans user-facing events out to AppSync Events channels + Web Push,
// with per-volunteer throttling (G7). NotifTable holds push subscriptions + nightly rate counters.
// The AppSync Events API construct is not in this CDK version (2.173.2) — wire it via CfnApi or a
// CDK upgrade at deploy time; the Lambda publishes over HTTPS (SigV4). Not deployed here.
export function buildNotifTable(stack: Stack, isProd: boolean): ddb.TableV2 {
  return new ddb.TableV2(stack, 'NotifTable', {
    partitionKey: { name: 'PK', type: ddb.AttributeType.STRING },
    sortKey: { name: 'SK', type: ddb.AttributeType.STRING },
    billing: ddb.Billing.onDemand(),
    timeToLiveAttribute: 'expireAt',
    pointInTimeRecovery: true,
    deletionProtection: isProd,
    removalPolicy: isProd ? RemovalPolicy.RETAIN : RemovalPolicy.DESTROY,
  });
}

export function buildNotificationService(stack: Stack, deps: { bus: events.IEventBus; table: ddb.TableV2 }) {
  const fn = new lambda.Function(stack, 'NotificationFn', {
    runtime: lambda.Runtime.PYTHON_3_12,
    architecture: lambda.Architecture.ARM_64,
    memorySize: 256,
    timeout: Duration.seconds(15),
    handler: 'app.handler',
    code: lambda.Code.fromAsset('services/notification'),
    environment: { NOTIF_TABLE: deps.table.tableName },
  });
  deps.table.grantReadWriteData(fn);

  new events.Rule(stack, 'NotificationRule', {
    eventBus: deps.bus,
    eventPattern: {
      detailType: ['RedirectSuggested', 'RunLeaseExpiring', 'NeedChanged', 'NeedPosted',
        'NeedCancelled', 'RunClaimed', 'RunExpired', 'RunDelivered'],
    },
    targets: [new targets.LambdaFunction(fn)],
  });
  return fn;
}
