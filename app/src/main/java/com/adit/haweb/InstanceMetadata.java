package com.adit.haweb;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * Reads EC2 instance id and AZ once at startup using IMDSv2 (token based).
 * Outside EC2 it falls back to "local", so the app also runs on a laptop.
 */
@Component
public class InstanceMetadata {

    private static final String IMDS = "http://169.254.169.254/latest";
    private static final Duration TIMEOUT = Duration.ofSeconds(1);

    private final String instanceId;
    private final String availabilityZone;

    public InstanceMetadata() {
        HttpClient client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
        String token = fetchToken(client);
        this.instanceId = token == null ? "local" : get(client, token, "/meta-data/instance-id");
        this.availabilityZone = token == null ? "local" : get(client, token, "/meta-data/placement/availability-zone");
    }

    public String instanceId() {
        return instanceId;
    }

    public String availabilityZone() {
        return availabilityZone;
    }

    private static String fetchToken(HttpClient client) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(IMDS + "/api/token"))
                    .timeout(TIMEOUT)
                    .header("X-aws-ec2-metadata-token-ttl-seconds", "21600")
                    .PUT(HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<String> res = client.send(req, HttpResponse.BodyHandlers.ofString());
            return res.statusCode() == 200 ? res.body() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String get(HttpClient client, String token, String path) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(IMDS + path))
                    .timeout(TIMEOUT)
                    .header("X-aws-ec2-metadata-token", token)
                    .GET()
                    .build();
            HttpResponse<String> res = client.send(req, HttpResponse.BodyHandlers.ofString());
            return res.statusCode() == 200 ? res.body() : "unknown";
        } catch (Exception e) {
            return "unknown";
        }
    }
}
