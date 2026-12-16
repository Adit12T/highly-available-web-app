package com.adit.haweb;

import java.time.Instant;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HelloController {

    private final InstanceMetadata metadata;

    public HelloController(InstanceMetadata metadata) {
        this.metadata = metadata;
    }

    /** Refresh this endpoint through the ALB: instanceId and AZ change between requests. */
    @GetMapping("/")
    public Map<String, String> hello() {
        return Map.of(
                "message", "Hello from a highly available Spring Boot app",
                "instanceId", metadata.instanceId(),
                "availabilityZone", metadata.availabilityZone(),
                "time", Instant.now().toString());
    }
}
