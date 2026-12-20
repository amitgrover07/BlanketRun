import { defineBackend } from '@aws-amplify/backend';
import { ArnFormat, Stack } from 'aws-cdk-lib';
import { auth } from './auth/resource';
import { buildRunsTable, buildIdempotencyTable } from './stacks/runs-service';
import { buildNeedsTable } from './stacks/needs-service';
import { buildInventoryTable } from './stacks/inventory-service';
import { buildOrgTable } from './stacks/org-service';
import { buildForecastTable, buildForecastJob } from './stacks/forecast-service';
import { buildIntakeTable, buildIntakeService } from './stacks/intake-service';
import { buildNotifTable, buildNotificationService } from './stacks/notification-service';
import { buildEventBackbone } from './stacks/events-stack';
import { buildApi } from './stacks/api-stack';
import { buildAdminPool } from './stacks/admin-auth';
import { buildObservability } from './stacks/observability-stack';
import { buildHosting } from './stacks/hosting-stack';

// Single Amplify Gen 2 backend assembling one CDK stack per concern (ADR-002, impl-guide §7.4).
// `main` branch = prod; other branches/sandboxes get isolated resources.
export const backend = defineBackend({ auth });
const isProd = process.env.AWS_BRANCH === 'main';
const userPool = backend.auth.resources.userPool;

// SECURITY: tenant/approval attributes are admin-only. The app client may READ custom:orgId/cityId/
// status (so the JWT carries them) but must NOT WRITE them — otherwise a self-signed-up user could
// set their own org/city/status and defeat all tenant isolation. Only an admin flow
// (AdminUpdateUserAttributes) sets them. Restrict the generated client's write attributes to email.
backend.auth.resources.cfnResources.cfnUserPoolClient.writeAttributes = ['email'];

// Non-admin invite credentials expire in 7 days (bounds the window in which an unused/intercepted
// temporary password is usable). Admin invites are shorter (1 day) and never emailed - see admin-auth.ts.
backend.auth.resources.cfnResources.cfnUserPool.addPropertyOverride(
  'Policies.PasswordPolicy.TemporaryPasswordValidityDays', 7);

// --- Production email via Amazon SES (opt-in). When SES_FROM_EMAIL is set at deploy time, the MAIN
// pool sends its invitation/verification mail through SES (DEVELOPER mode) from that verified sender
// instead of Cognito's low-volume built-in email. The sender identity must be verified in SES first
// (the deploy script requests verification; you click the link), and in sandbox mode SES only delivers
// to verified recipients. The admin pool is intentionally left on Cognito default - admin invites are
// never emailed anyway. If SES_FROM_EMAIL is unset, nothing changes (Cognito default email). ---
const sesFromEmail = process.env.SES_FROM_EMAIL?.trim();
if (sesFromEmail) {
  const mainStack = Stack.of(userPool);
  const sesRegion = process.env.SES_REGION?.trim() || mainStack.region;
  const fromName = process.env.SES_FROM_NAME?.trim() || 'Blanket Run';
  // SES identity ARN for a single verified EMAIL address (not a domain): arn:aws:ses:<region>:<acct>:identity/<email>
  const sourceArn = mainStack.formatArn({
    service: 'ses', resource: 'identity', resourceName: sesFromEmail,
    region: sesRegion, arnFormat: ArnFormat.SLASH_RESOURCE_NAME,
  });
  backend.auth.resources.cfnResources.cfnUserPool.emailConfiguration = {
    emailSendingAccount: 'DEVELOPER',
    from: `${fromName} <${sesFromEmail}>`,
    sourceArn,
  };
}

// --- Admin identity: a SEPARATE user pool with MFA REQUIRED. Administrators never live in the main
// pool, so every admin session is provably MFA-authenticated (Cognito forces TOTP at sign-in). This
// is the real control replacing the former OPTIONAL-pool pre-token trigger. ---
const adminAuthStack = backend.createStack('AdminAuthStack');
const { adminPool, adminClient } = buildAdminPool(adminAuthStack, isProd);

// --- Data: one table per service ---
const data = backend.createStack('DataStack');
const runsTable = buildRunsTable(data, isProd);
buildIdempotencyTable(data, isProd);
const needsTable = buildNeedsTable(data, isProd);
const inventoryTable = buildInventoryTable(data, isProd);
const orgTable = buildOrgTable(data, isProd);
const forecastTable = buildForecastTable(data, isProd);
const notifTable = buildNotifTable(data, isProd);
const intakeTable = buildIntakeTable(data, isProd);

// --- API (REST + Cognito authorizer; wires the claim endpoint + more as routes are added) ---
const apiStack = backend.createStack('ApiStack');
const { api, expireDlq } = buildApi(apiStack, { userPool, adminPool, runsTable, needsTable, inventoryTable });

// --- Event backbone: streams -> publisher -> bus -> projector; + notifications ---
const eventsStack = backend.createStack('EventsStack');
const { bus, dlq } = buildEventBackbone(eventsStack, {
  tables: [runsTable, needsTable, inventoryTable, orgTable],
  runsTable,
});
buildNotificationService(eventsStack, { bus, table: notifTable });

// --- Scheduled / AI jobs ---
const jobsStack = backend.createStack('JobsStack');
buildForecastJob(jobsStack, forecastTable);
buildIntakeService(jobsStack, intakeTable, process.env.MODEL_ID ?? 'in.anthropic.claude-haiku-4-5-20251001-v1:0');

// --- Observability: CloudWatch dashboard + guardrail alarms ---
const obsStack = backend.createStack('ObservabilityStack');
buildObservability(obsStack, { api, dlq, expireDlq, alarmEmail: process.env.ALARM_EMAIL });

// --- Web UI hosting: private S3 + CloudFront (assets synced out-of-band by the deploy script) ---
const webStack = backend.createStack('WebStack');
const { bucket: webBucket, dist: webDist } = buildHosting(webStack);

// Custom outputs consumed by the deploy script (web config + S3 sync target) and the seed script
// (table names for the shelter/point/volunteer registries). amplify_outputs.json surfaces these.
backend.addOutput({ custom: {
  apiUrl: api.url,
  webBucket: webBucket.bucketName,
  webDistributionId: webDist.distributionId,
  webUrl: `https://${webDist.distributionDomainName}`,
  needsTable: needsTable.tableName,
  inventoryTable: inventoryTable.tableName,
  runsTable: runsTable.tableName,
  // Admin pool (separate, MFA REQUIRED) so the web app can sign admins in against it.
  adminUserPoolId: adminPool.userPoolId,
  adminUserPoolClientId: adminClient.userPoolClientId,
} });
