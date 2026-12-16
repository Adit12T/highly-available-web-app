# HA Web App: EC2 + ALB + ASG (Java)

A highly available Spring Boot web application on AWS (Amazon Web Services).
All code is Java: the application is Spring Boot 4, the infrastructure is AWS CDK (Cloud Development Kit) v2 for Java.

## Architecture

```
                 Internet
                    |
          ALB (Application Load Balancer)   port 80
          public subnet AZ-a | public subnet AZ-b
                    |
          Target group  ->  health check /actuator/health on port 8080
                    |
     ASG (Auto Scaling Group)  min 2, max 6
     EC2 in private subnet AZ-a | EC2 in private subnet AZ-b
                    |
          NAT gateway in each AZ (outbound only)
```

| Part | High-availability feature |
|---|---|
| VPC (Virtual Private Cloud) | 2 AZs (Availability Zones), public + private subnet in each AZ |
| NAT (Network Address Translation) gateway | 1 per AZ. One AZ failure does not stop outbound traffic in the other AZ |
| ALB | Internet-facing, in both public subnets, cross-zone load balancing |
| ASG | Minimum 2 instances, spread across 2 AZs. ELB health check replaces unhealthy instances |
| Scaling | Target tracking: 50% average CPU, and 1000 requests per minute per instance |
| Deployment | Rolling update: 1 instance at a time, minimum 1 instance in service |
| App | Graceful shutdown (20 s), ALB deregistration delay 30 s |

## Security

- EC2 instances have no public IP address.
- The EC2 security group accepts port 8080 only from the ALB security group.
- No SSH port and no key pair. Use SSM (Systems Manager) Session Manager for shell access.
- IMDSv2 (Instance Metadata Service version 2) is required.
- The EBS (Elastic Block Store) root volume is encrypted.
- Optional HTTPS: TLS (Transport Layer Security) 1.2/1.3 policy on the ALB, and port 80 redirects to 443.
- The stack contains no secrets or keys.

## Project structure

```
ha-web-app/
  app/      Spring Boot application (Maven)
  infra/    AWS CDK stack in Java (Maven)
```

## Prerequisites

1. Install Java 21 and Maven 3.9 or later.
2. Install Node.js 20 or later (the CDK CLI needs it).
3. Install the AWS CLI (Command Line Interface) v2.
4. Configure AWS credentials: `aws configure` (or `aws sso login`).

## Procedure: deploy

1. Build the application jar:

   ```bash
   cd app
   mvn clean package
   ```

   Make sure that the file `app/target/ha-web-app.jar` exists.

2. Go to the infrastructure folder:

   ```bash
   cd ../infra
   ```

3. Bootstrap CDK. Do this step one time for each account and region:

   ```bash
   npx aws-cdk@2 bootstrap
   ```

4. Look at the CloudFormation changes:

   ```bash
   npx aws-cdk@2 diff
   ```

5. Deploy the stack:

   ```bash
   npx aws-cdk@2 deploy
   ```

6. Wait approximately 5 to 8 minutes. Copy the `AppUrl` value from the output.

## Procedure: enable HTTPS (recommended)

1. Request or import a certificate in ACM (AWS Certificate Manager) for your domain, in the same region as the stack.
2. Deploy with the certificate ARN (Amazon Resource Name):

   ```bash
   npx aws-cdk@2 deploy -c certificateArn=arn:aws:acm:<region>:<account>:certificate/<id>
   ```

3. Create a DNS (Domain Name System) record (CNAME or Route 53 alias) from your domain to the ALB DNS name.
4. Make sure that `http://` requests get a 301 redirect to `https://`.

## Procedure: test high availability

1. Open `AppUrl` in a browser. Refresh the page many times.
   Make sure that `instanceId` and `availabilityZone` change.

2. Test self-healing. Terminate one instance:

   ```bash
   aws ec2 terminate-instances --instance-ids <instance-id>
   ```

   Make sure that the URL continues to respond.
   Make sure that the ASG starts a new instance in 2 to 4 minutes:

   ```bash
   aws autoscaling describe-auto-scaling-groups \
     --auto-scaling-group-names <AsgName> \
     --query "AutoScalingGroups[0].Instances[].[InstanceId,AvailabilityZone,HealthStatus]"
   ```

3. Examine target health:

   ```bash
   aws elbv2 describe-target-health --target-group-arn <TargetGroupArn>
   ```

## Procedure: deploy a new app version

1. Change the code in `app/`.
2. Build the jar again: `mvn clean package`.
3. Deploy again from `infra/`: `npx aws-cdk@2 deploy`.

The jar hash changes, so the launch template changes. The rolling update replaces 1 instance at a time.

## Procedure: run the app locally

```bash
cd app
mvn spring-boot:run
curl http://localhost:8080/
curl http://localhost:8080/actuator/health
```

On a local computer, `instanceId` and `availabilityZone` show `local`.

## Procedure: delete all resources

CAUTION: NAT gateways and the ALB cost money every hour. Delete the stack when you do not use it.

```bash
cd infra
npx aws-cdk@2 destroy
```

## Approximate cost (us-west-2, on demand)

| Resource | Approximate cost |
|---|---|
| 2 x t3.small | about $30 per month |
| 2 x NAT gateway | about $65 per month + data |
| ALB | about $16 per month + LCU (Load Balancer Capacity Unit) |

To decrease cost for a lab: set `natGateways(1)` in `HaWebStack.java`. This makes outbound traffic depend on one AZ.

## Production changes (recommended)

1. Enable HTTPS (see the procedure above).
2. Add AWS WAF (Web Application Firewall) to the ALB.
3. Enable ALB access logs to S3 (Simple Storage Service).
4. Add CloudWatch alarms for `UnHealthyHostCount` and `HTTPCode_Target_5XX_Count`.
5. Use 3 AZs for higher availability.
