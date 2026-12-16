package com.adit.infra;

import java.util.List;
import software.amazon.awscdk.CfnOutput;
import software.amazon.awscdk.Duration;
import software.amazon.awscdk.Stack;
import software.amazon.awscdk.StackProps;
import software.amazon.awscdk.services.autoscaling.AdditionalHealthCheckType;
import software.amazon.awscdk.services.autoscaling.AdditionalHealthChecksOptions;
import software.amazon.awscdk.services.autoscaling.AutoScalingGroup;
import software.amazon.awscdk.services.autoscaling.CpuUtilizationScalingProps;
import software.amazon.awscdk.services.autoscaling.HealthChecks;
import software.amazon.awscdk.services.autoscaling.RequestCountScalingProps;
import software.amazon.awscdk.services.autoscaling.RollingUpdateOptions;
import software.amazon.awscdk.services.autoscaling.UpdatePolicy;
import software.amazon.awscdk.services.ec2.BlockDevice;
import software.amazon.awscdk.services.ec2.BlockDeviceVolume;
import software.amazon.awscdk.services.ec2.EbsDeviceOptions;
import software.amazon.awscdk.services.ec2.EbsDeviceVolumeType;
import software.amazon.awscdk.services.ec2.InstanceClass;
import software.amazon.awscdk.services.ec2.InstanceSize;
import software.amazon.awscdk.services.ec2.InstanceType;
import software.amazon.awscdk.services.ec2.LaunchTemplate;
import software.amazon.awscdk.services.ec2.MachineImage;
import software.amazon.awscdk.services.ec2.Peer;
import software.amazon.awscdk.services.ec2.Port;
import software.amazon.awscdk.services.ec2.S3DownloadOptions;
import software.amazon.awscdk.services.ec2.SecurityGroup;
import software.amazon.awscdk.services.ec2.SubnetConfiguration;
import software.amazon.awscdk.services.ec2.SubnetSelection;
import software.amazon.awscdk.services.ec2.SubnetType;
import software.amazon.awscdk.services.ec2.UserData;
import software.amazon.awscdk.services.ec2.Vpc;
import software.amazon.awscdk.services.elasticloadbalancingv2.AddApplicationTargetsProps;
import software.amazon.awscdk.services.elasticloadbalancingv2.ApplicationListener;
import software.amazon.awscdk.services.elasticloadbalancingv2.ApplicationLoadBalancer;
import software.amazon.awscdk.services.elasticloadbalancingv2.ApplicationProtocol;
import software.amazon.awscdk.services.elasticloadbalancingv2.BaseApplicationListenerProps;
import software.amazon.awscdk.services.elasticloadbalancingv2.HealthCheck;
import software.amazon.awscdk.services.elasticloadbalancingv2.ListenerAction;
import software.amazon.awscdk.services.elasticloadbalancingv2.ListenerCertificate;
import software.amazon.awscdk.services.elasticloadbalancingv2.RedirectOptions;
import software.amazon.awscdk.services.elasticloadbalancingv2.SslPolicy;
import software.amazon.awscdk.services.elasticloadbalancingv2.ApplicationTargetGroup;
import software.amazon.awscdk.services.iam.ManagedPolicy;
import software.amazon.awscdk.services.iam.Role;
import software.amazon.awscdk.services.iam.ServicePrincipal;
import software.amazon.awscdk.services.s3.assets.Asset;
import software.constructs.Construct;

public class HaWebStack extends Stack {

    private static final int APP_PORT = 8080;
    private static final String JAR_PATH = "/opt/app/app.jar";

    public HaWebStack(final Construct scope, final String id, final StackProps props) {
        super(scope, id, props);

        // 1. VPC: 2 AZs, public subnets (ALB, NAT) + private subnets (EC2), one NAT per AZ.
        Vpc vpc = Vpc.Builder.create(this, "Vpc")
                .maxAzs(2)
                .natGateways(2)
                .subnetConfiguration(List.of(
                        SubnetConfiguration.builder().name("public").subnetType(SubnetType.PUBLIC).cidrMask(24).build(),
                        SubnetConfiguration.builder().name("app").subnetType(SubnetType.PRIVATE_WITH_EGRESS).cidrMask(24).build()))
                .build();

        // 2. Upload the Spring Boot jar to the CDK assets bucket.
        String jarPath = (String) this.getNode().tryGetContext("appJarPath");
        Asset appJar = Asset.Builder.create(this, "AppJar").path(jarPath).build();

        // 3. IAM role: read the jar + SSM Session Manager (no SSH keys, no port 22).
        Role role = Role.Builder.create(this, "InstanceRole")
                .assumedBy(new ServicePrincipal("ec2.amazonaws.com"))
                .managedPolicies(List.of(ManagedPolicy.fromAwsManagedPolicyName("AmazonSSMManagedInstanceCore")))
                .build();
        appJar.grantRead(role);

        // 4. Security groups: ALB open on 80; EC2 open only to the ALB (rule is added by addTargets below).
        SecurityGroup albSg = SecurityGroup.Builder.create(this, "AlbSg")
                .vpc(vpc).description("ALB: HTTP from internet").allowAllOutbound(true).build();
        albSg.addIngressRule(Peer.anyIpv4(), Port.tcp(80), "HTTP from internet");

        // Optional HTTPS: cdk deploy -c certificateArn=arn:aws:acm:...  (an ACM certificate ARN is not a secret)
        String certificateArn = (String) this.getNode().tryGetContext("certificateArn");
        boolean https = certificateArn != null && !certificateArn.isBlank();
        if (https) {
            albSg.addIngressRule(Peer.anyIpv4(), Port.tcp(443), "HTTPS from internet");
        }

        SecurityGroup appSg = SecurityGroup.Builder.create(this, "AppSg")
                .vpc(vpc).description("EC2: app port from ALB only").allowAllOutbound(true).build();

        // 5. User data: install Java 21, download jar, run it as a systemd service.
        UserData userData = UserData.forLinux();
        userData.addCommands(
                "dnf install -y java-21-amazon-corretto-headless",
                "mkdir -p /opt/app",
                "useradd --system --no-create-home --shell /sbin/nologin app || true");
        userData.addS3DownloadCommand(S3DownloadOptions.builder()
                .bucket(appJar.getBucket())
                .bucketKey(appJar.getS3ObjectKey())
                .localFile(JAR_PATH)
                .build());
        userData.addCommands(
                "chown -R app:app /opt/app",
                "cat > /etc/systemd/system/app.service <<'EOF'",
                "[Unit]",
                "Description=HA Spring Boot web app",
                "After=network-online.target",
                "[Service]",
                "User=app",
                "ExecStart=/usr/bin/java -Xms256m -Xmx512m -jar " + JAR_PATH,
                "SuccessExitStatus=143",
                "Restart=always",
                "RestartSec=5",
                "[Install]",
                "WantedBy=multi-user.target",
                "EOF",
                "systemctl daemon-reload",
                "systemctl enable --now app");

        // 6. Launch template: Amazon Linux 2023, IMDSv2 required.
        LaunchTemplate lt = LaunchTemplate.Builder.create(this, "LaunchTemplate")
                .machineImage(MachineImage.latestAmazonLinux2023())
                .instanceType(InstanceType.of(InstanceClass.T3, InstanceSize.SMALL))
                .role(role)
                .securityGroup(appSg)
                .userData(userData)
                .requireImdsv2(true)
                .blockDevices(List.of(BlockDevice.builder()
                        .deviceName("/dev/xvda")
                        .volume(BlockDeviceVolume.ebs(20, EbsDeviceOptions.builder()
                                .volumeType(EbsDeviceVolumeType.GP3)
                                .encrypted(true)
                                .deleteOnTermination(true)
                                .build()))
                        .build()))
                .build();

        // 7. ASG across both private subnets (both AZs). ELB health check replaces unhealthy instances.
        AutoScalingGroup asg = AutoScalingGroup.Builder.create(this, "Asg")
                .vpc(vpc)
                .vpcSubnets(SubnetSelection.builder().subnetType(SubnetType.PRIVATE_WITH_EGRESS).build())
                .launchTemplate(lt)
                .minCapacity(2)
                .maxCapacity(6)
                .healthChecks(HealthChecks.withAdditionalChecks(AdditionalHealthChecksOptions.builder()
                        .additionalTypes(List.of(AdditionalHealthCheckType.ELB))
                        .gracePeriod(Duration.minutes(3))
                        .build()))
                .updatePolicy(UpdatePolicy.rollingUpdate(RollingUpdateOptions.builder()
                        .minInstancesInService(1)
                        .maxBatchSize(1)
                        .pauseTime(Duration.minutes(5))
                        .build()))
                .build();

        // 8. Internet-facing ALB in both public subnets.
        ApplicationLoadBalancer alb = ApplicationLoadBalancer.Builder.create(this, "Alb")
                .vpc(vpc)
                .internetFacing(true)
                .securityGroup(albSg)
                .vpcSubnets(SubnetSelection.builder().subnetType(SubnetType.PUBLIC).build())
                .dropInvalidHeaderFields(true)
                .build();

        ApplicationListener listener;
        if (https) {
            // Port 80 only redirects to 443. Traffic to the app is TLS from client to ALB.
            alb.addListener("Http", BaseApplicationListenerProps.builder()
                    .port(80)
                    .open(false)
                    .defaultAction(ListenerAction.redirect(RedirectOptions.builder()
                            .protocol("HTTPS").port("443").permanent(true).build()))
                    .build());
            listener = alb.addListener("Https", BaseApplicationListenerProps.builder()
                    .port(443)
                    .protocol(ApplicationProtocol.HTTPS)
                    .certificates(List.of(ListenerCertificate.fromArn(certificateArn)))
                    .sslPolicy(SslPolicy.RECOMMENDED_TLS)
                    .open(false)
                    .build());
        } else {
            listener = alb.addListener("Http", BaseApplicationListenerProps.builder()
                    .port(80)
                    .open(false) // ingress already set on albSg
                    .build());
        }

        ApplicationTargetGroup tg = listener.addTargets("AppTargets", AddApplicationTargetsProps.builder()
                .port(APP_PORT)
                .protocol(ApplicationProtocol.HTTP)
                .targets(List.of(asg))
                .deregistrationDelay(Duration.seconds(30))
                .healthCheck(HealthCheck.builder()
                        .path("/actuator/health")
                        .healthyHttpCodes("200")
                        .interval(Duration.seconds(15))
                        .timeout(Duration.seconds(5))
                        .healthyThresholdCount(2)
                        .unhealthyThresholdCount(3)
                        .build())
                .build());

        // 9. Auto scaling: CPU target + requests per instance.
        asg.scaleOnCpuUtilization("CpuScaling", CpuUtilizationScalingProps.builder()
                .targetUtilizationPercent(50)
                .build());
        asg.scaleOnRequestCount("RequestScaling", RequestCountScalingProps.builder()
                .targetRequestsPerMinute(1000)
                .build());

        CfnOutput.Builder.create(this, "AppUrl")
                .value((https ? "https://" : "http://") + alb.getLoadBalancerDnsName())
                .description("Open this URL. Refresh to see different instanceId / AZ.")
                .build();
        CfnOutput.Builder.create(this, "TargetGroupArn").value(tg.getTargetGroupArn()).build();
        CfnOutput.Builder.create(this, "AsgName").value(asg.getAutoScalingGroupName()).build();
    }
}
