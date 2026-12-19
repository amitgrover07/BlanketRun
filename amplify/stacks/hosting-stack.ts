import { Stack, RemovalPolicy, Duration } from 'aws-cdk-lib';
import * as s3 from 'aws-cdk-lib/aws-s3';
import * as cf from 'aws-cdk-lib/aws-cloudfront';
import * as origins from 'aws-cdk-lib/aws-cloudfront-origins';

/**
 * Static web hosting for the SPA: a private S3 bucket fronted by CloudFront with Origin Access
 * Control (bucket blocks all public access; only the distribution can read it). SPA routing is
 * handled by rewriting 403/404 to index.html so client-side routes resolve.
 *
 * The built assets are uploaded out-of-band by the deploy script (`aws s3 sync web/dist`), not via
 * a CDK BucketDeployment — that keeps the ~MB bundle off the CloudFormation asset path and lets the
 * UI be rebuilt/redeployed without a full stack update.
 */
export function buildHosting(stack: Stack) {
  const bucket = new s3.Bucket(stack, 'WebBucket', {
    blockPublicAccess: s3.BlockPublicAccess.BLOCK_ALL,
    encryption: s3.BucketEncryption.S3_MANAGED,
    enforceSSL: true,
    removalPolicy: RemovalPolicy.DESTROY, // sandbox; teardown removes it
    autoDeleteObjects: true,
  });

  const dist = new cf.Distribution(stack, 'WebDist', {
    defaultRootObject: 'index.html',
    defaultBehavior: {
      origin: origins.S3BucketOrigin.withOriginAccessControl(bucket),
      viewerProtocolPolicy: cf.ViewerProtocolPolicy.REDIRECT_TO_HTTPS,
      cachePolicy: cf.CachePolicy.CACHING_OPTIMIZED,
    },
    errorResponses: [
      { httpStatus: 403, responseHttpStatus: 200, responsePagePath: '/index.html', ttl: Duration.seconds(0) },
      { httpStatus: 404, responseHttpStatus: 200, responsePagePath: '/index.html', ttl: Duration.seconds(0) },
    ],
  });

  return { bucket, dist };
}
