import { Duration, RemovalPolicy, Stack } from 'aws-cdk-lib';
import * as ddb from 'aws-cdk-lib/aws-dynamodb';
import * as lambda from 'aws-cdk-lib/aws-lambda';
import * as iam from 'aws-cdk-lib/aws-iam';

// AI Intake (arch §3): free text -> parsed need draft via Bedrock (Claude Haiku, India profile).
// IntakeTable holds drafts + aiTrace (TTL 30d). Not deployed in the local slices.
export function buildIntakeTable(stack: Stack, isProd: boolean): ddb.TableV2 {
  return new ddb.TableV2(stack, 'IntakeTable', {
    partitionKey: { name: 'PK', type: ddb.AttributeType.STRING },
    sortKey: { name: 'SK', type: ddb.AttributeType.STRING },
    billing: ddb.Billing.onDemand(),
    timeToLiveAttribute: 'expireAt',
    pointInTimeRecovery: true,
    deletionProtection: isProd,
    removalPolicy: isProd ? RemovalPolicy.RETAIN : RemovalPolicy.DESTROY,
  });
}

export function buildIntakeService(stack: Stack, table: ddb.TableV2, modelId: string) {
  const fn = new lambda.Function(stack, 'IntakeFn', {
    runtime: lambda.Runtime.PYTHON_3_12,
    architecture: lambda.Architecture.ARM_64,
    memorySize: 512,
    timeout: Duration.seconds(10),
    handler: 'intake.handler',
    code: lambda.Code.fromAsset('services/ai-intake'),
    environment: { INTAKE_TABLE: table.tableName, MODEL_ID: modelId },
  });
  table.grantReadWriteData(fn);
  // Bedrock invoke on the India inference profile + both regional foundation-model ARNs (impl-guide §12).
  fn.addToRolePolicy(new iam.PolicyStatement({
    actions: ['bedrock:InvokeModel', 'bedrock:Converse'],
    resources: [
      `arn:aws:bedrock:ap-south-1:${stack.account}:inference-profile/${modelId}`,
      'arn:aws:bedrock:ap-south-1::foundation-model/*',
      'arn:aws:bedrock:ap-south-2::foundation-model/*',
    ],
  }));
  return fn;
}
