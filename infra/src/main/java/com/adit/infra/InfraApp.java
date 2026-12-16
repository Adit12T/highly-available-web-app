package com.adit.infra;

import software.amazon.awscdk.App;
import software.amazon.awscdk.Environment;
import software.amazon.awscdk.StackProps;

public final class InfraApp {

    public static void main(String[] args) {
        App app = new App();

        // Account and region come from your AWS CLI profile (CDK_DEFAULT_*).
        Environment env = Environment.builder()
                .account(System.getenv("CDK_DEFAULT_ACCOUNT"))
                .region(System.getenv("CDK_DEFAULT_REGION"))
                .build();

        new HaWebStack(app, "HaWebStack", StackProps.builder()
                .env(env)
                .description("Highly available Spring Boot web app: EC2 + ALB + ASG across 2 AZs")
                .build());

        app.synth();
    }
}
