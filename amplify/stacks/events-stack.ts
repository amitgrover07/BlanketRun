import { Duration, Stack } from 'aws-cdk-lib';
import * as ddb from 'aws-cdk-lib/aws-dynamodb';
import * as lambda from 'aws-cdk-lib/aws-lambda';
import { DynamoEventSource, SqsDlq } from 'aws-cdk-lib/aws-lambda-event-sources';
import * as events from 'aws-cdk-lib/aws-events';
import * as targets from 'aws-cdk-lib/aws-events-targets';
import * as sqs from 'aws-cdk-lib/aws-sqs';

// The event backbone (ADR-015, architecture §4/§8): each table's stream -> a generic Python
// stream-publisher Lambda -> the `blanketrun` EventBridge bus -> a Java projector Lambda.
// Written for deployment; NOT deployed in the local slices.
export function buildEventBackbone(stack: Stack, deps: { tables: ddb.TableV2[]; runsTable: ddb.TableV2 }) {
  const { tables, runsTable } = deps;
  // Per-env bus name so dev/prod/sandbox in the same account never collide.
  const bus = new events.EventBus(stack, 'BlanketRunBus', {
    eventBusName: `blanketrun-${stack.node.addr.slice(0, 8)}`,
  });
  bus.archive('BusArchive', {
    eventPattern: { source: events.Match.prefix('blanketrun.') },
    retention: Duration.days(365),
  });

  const dlq = new sqs.Queue(stack, 'EventsDlq', {
    retentionPeriod: Duration.days(14),
    encryption: sqs.QueueEncryption.KMS_MANAGED,   // encrypt failed event payloads at rest (architecture §11)
    enforceSSL: true,                               // require TLS in transit
  });

  // One generic publisher Lambda per table (distinct EVENT_SOURCE), reading that table's stream.
  const projector = new lambda.Function(stack, 'ProjectorFn', {
    runtime: lambda.Runtime.JAVA_21,
    architecture: lambda.Architecture.ARM_64,
    memorySize: 1024,
    timeout: Duration.seconds(15),
    handler: 'org.blanketrun.runs.ProjectionLambda::handleRequest',
    code: lambda.Code.fromAsset('services/runs/target/runs-service.jar'),
    environment: { RUNS_TABLE: runsTable.tableName },
  });
  runsTable.grantReadWriteData(projector);   // the projector writes ALLOC/PLEDGE/VOL into RunsTable

  tables.forEach((table, i) => {
    const source = `blanketrun.${table.node.id.replace(/Table$/, '').toLowerCase()}`;
    const publisher = new lambda.Function(stack, `StreamPublisher${i}`, {
      runtime: lambda.Runtime.PYTHON_3_12,
      architecture: lambda.Architecture.ARM_64,
      memorySize: 256,
      timeout: Duration.seconds(30),
      handler: 'app.handler',
      code: lambda.Code.fromAsset('services/stream-publisher'),
      environment: { BUS_NAME: bus.eventBusName, EVENT_SOURCE: source },
    });
    bus.grantPutEventsTo(publisher);
    publisher.addEventSource(new DynamoEventSource(table, {
      startingPosition: lambda.StartingPosition.LATEST,
      batchSize: 25,
      retryAttempts: 5,
      reportBatchItemFailures: true,
      onFailure: new SqsDlq(dlq),
    }));
  });

  // Route every domain event to the projector.
  new events.Rule(stack, 'ProjectionRule', {
    eventBus: bus,
    eventPattern: { source: events.Match.prefix('blanketrun.') },
    targets: [new targets.LambdaFunction(projector, { deadLetterQueue: dlq, retryAttempts: 5 })],
  });

  return { bus, dlq, projector };
}
