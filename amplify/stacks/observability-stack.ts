import { Duration, Stack } from 'aws-cdk-lib';
import * as cw from 'aws-cdk-lib/aws-cloudwatch';
import * as cwActions from 'aws-cdk-lib/aws-cloudwatch-actions';
import * as sns from 'aws-cdk-lib/aws-sns';
import * as subs from 'aws-cdk-lib/aws-sns-subscriptions';
import * as sqs from 'aws-cdk-lib/aws-sqs';
import * as apigw from 'aws-cdk-lib/aws-apigateway';

// Ops dashboard + guardrail alarms (arch §13, impl-guide §16). CloudWatch is the ops view; product
// North-Star metrics (WVWD, fairness) come from Athena over the event lake (analytics/athena/*.sql).
// Custom metrics are emitted by the Lambdas via Powertools EMF in namespace `BlanketRun`
// (emission points: ClaimLambda -> ClaimSucceeded/ClaimConflict; reconciliation -> IntegrityViolation;
// notification -> AlertLatencyMs). Written for deployment; not deployed in the local slices.
const NS = 'BlanketRun';

function metric(name: string, stat = 'Sum'): cw.Metric {
  return new cw.Metric({ namespace: NS, metricName: name, statistic: stat, period: Duration.minutes(5) });
}

export function buildObservability(stack: Stack, deps: {
  api: apigw.RestApi; dlq: sqs.IQueue; expireDlq?: sqs.IQueue; alarmEmail?: string;
}) {
  const topic = new sns.Topic(stack, 'AlarmsTopic', { displayName: 'BlanketRun alarms' });
  // Without a subscription the alarms fire into the void. Subscribe the ops email when configured
  // (ALARM_EMAIL env -> backend.ts). The subscriber must confirm the emailed opt-in once.
  if (deps.alarmEmail) {
    topic.addSubscription(new subs.EmailSubscription(deps.alarmEmail));
  }

  const apiLatencyP95 = new cw.Metric({
    namespace: 'AWS/ApiGateway', metricName: 'Latency',
    dimensionsMap: { ApiName: deps.api.restApiName }, statistic: 'p95', period: Duration.minutes(5),
  });
  const api5xxRate = new cw.MathExpression({
    expression: '100*(m5xx/mcount)', label: '5XX %',
    usingMetrics: {
      m5xx: new cw.Metric({ namespace: 'AWS/ApiGateway', metricName: '5XXError',
        dimensionsMap: { ApiName: deps.api.restApiName }, statistic: 'Sum', period: Duration.minutes(5) }),
      mcount: new cw.Metric({ namespace: 'AWS/ApiGateway', metricName: 'Count',
        dimensionsMap: { ApiName: deps.api.restApiName }, statistic: 'Sum', period: Duration.minutes(5) }),
    },
  });
  const dlqDepth = deps.dlq.metricApproximateNumberOfMessagesVisible({ period: Duration.minutes(5) });
  const integrity = metric('IntegrityViolation');

  // Guardrail alarms -> SNS email.
  const alarms: cw.Alarm[] = [
    new cw.Alarm(stack, 'G1IntegrityAlarm', { metric: integrity, threshold: 1, evaluationPeriods: 1,
      comparisonOperator: cw.ComparisonOperator.GREATER_THAN_OR_EQUAL_TO_THRESHOLD,
      alarmDescription: 'G1: a double-claim / integrity violation was detected' }),
    new cw.Alarm(stack, 'G13ClaimLatencyAlarm', { metric: apiLatencyP95, threshold: 1000, evaluationPeriods: 3,
      datapointsToAlarm: 3, comparisonOperator: cw.ComparisonOperator.GREATER_THAN_THRESHOLD,
      alarmDescription: 'G13: claim p95 latency > 1s' }),
    new cw.Alarm(stack, 'G14ErrorRateAlarm', { metric: api5xxRate, threshold: 2, evaluationPeriods: 1,
      comparisonOperator: cw.ComparisonOperator.GREATER_THAN_THRESHOLD,
      alarmDescription: 'G14: API 5xx error rate > 2%' }),
    new cw.Alarm(stack, 'DlqDepthAlarm', { metric: dlqDepth, threshold: 0, evaluationPeriods: 1,
      comparisonOperator: cw.ComparisonOperator.GREATER_THAN_THRESHOLD,
      alarmDescription: 'An event landed in the dead-letter queue' }),
  ];
  const expireDlqDepth = deps.expireDlq?.metricApproximateNumberOfMessagesVisible({ period: Duration.minutes(5) });
  if (expireDlqDepth) {
    alarms.push(new cw.Alarm(stack, 'ExpireDlqDepthAlarm', { metric: expireDlqDepth, threshold: 0,
      evaluationPeriods: 1, comparisonOperator: cw.ComparisonOperator.GREATER_THAN_THRESHOLD,
      alarmDescription: 'A lease-expiry invocation exhausted retries and landed in its DLQ (a bundle may stay locked)' }));
  }
  alarms.forEach((a) => a.addAlarmAction(new cwActions.SnsAction(topic)));

  const dashboard = new cw.Dashboard(stack, 'GuardrailsDashboard', {
    dashboardName: `BlanketRun-Guardrails-${stack.node.addr.slice(0, 8)}`,
  });
  dashboard.addWidgets(
    new cw.GraphWidget({ title: 'Claim latency p95 (G13)', left: [apiLatencyP95], width: 12 }),
    new cw.GraphWidget({ title: 'API 5xx % (G14)', left: [api5xxRate], width: 12 }),
    new cw.GraphWidget({ title: 'Claims: success vs conflict',
      left: [metric('ClaimSucceeded'), metric('ClaimConflict')], width: 12 }),
    new cw.SingleValueWidget({ title: 'Integrity violations (G1)', metrics: [integrity], width: 6 }),
    new cw.SingleValueWidget({ title: 'DLQ depth', metrics: [dlqDepth], width: 6 }),
    new cw.GraphWidget({ title: 'Mid-route alert latency ms p95 (G16)',
      left: [metric('AlertLatencyMs', 'p95')], width: 12 }),
  );
  if (expireDlqDepth) {
    dashboard.addWidgets(new cw.SingleValueWidget({ title: 'Lease-expiry DLQ depth', metrics: [expireDlqDepth], width: 6 }));
  }

  return { topic, dashboard };
}
