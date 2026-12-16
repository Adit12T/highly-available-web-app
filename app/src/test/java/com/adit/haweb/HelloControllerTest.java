package com.adit.haweb;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class HelloControllerTest {

    @Test
    void returnsInstanceInfo() {
        var body = new HelloController(new InstanceMetadata()).hello();
        assertThat(body).containsKeys("message", "instanceId", "availabilityZone", "time");
    }
}
