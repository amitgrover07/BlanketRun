import { Duration, RemovalPolicy, Stack } from 'aws-cdk-lib';
import * as ddb from 'aws-cdk-lib/aws-dynamodb';
import * as lambda from 'aws-cdk-lib/aws-lambda';
import * as events from 'aws-cdk-lib/aws-events';
import * as targets from 'aws-cdk-lib/aws-events-targets';

// ForecastTable (arch §9) + a nightly job that pulls Open-Meteo and writes the zone demand cards.
// Written for deployment; NOT deployed in the local slices.
export function buildForecastTable(stack: Stack, isProd: boolean): ddb.TableV2 {
  return new ddb.TableV2(stack, 'ForecastTable', {
    partitionKey: { name: 'PK', type: ddb.AttributeType.STRING },
    sortKey: { name: 'SK', type: ddb.AttributeType.STRING },
    billing: ddb.Billing.onDemand(),
    timeToLiveAttribute: 'expireAt',
    pointInTimeRecovery: true,
    deletionProtection: isProd,
    removalPolicy: isProd ? RemovalPolicy.RETAIN : RemovalPolicy.DESTROY,
  });
}

export function buildForecastJob(stack: Stack, table: ddb.TableV2) {
  const fn = new lambda.Function(stack, 'ForecastFn', {
    runtime: lambda.Runtime.PYTHON_3_12,
    architecture: lambda.Architecture.ARM_64,
    memorySize: 256,
    timeout: Duration.seconds(30),
    handler: 'forecast.handler',
    code: lambda.Code.fromAsset('services/forecast'),
    environment: { FORECAST_TABLE: table.tableName },
  });
  table.grantReadWriteData(fn);

  // 21:00 IST = 15:30 UTC, nightly (impl-guide §13).
  new events.Rule(stack, 'NightlyForecast', {
    schedule: events.Schedule.cron({ minute: '30', hour: '15' }),
    targets: [new targets.LambdaFunction(fn)],
  });
  return fn;
}
