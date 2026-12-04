package com.kvn.promptstore.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import com.kvn.promptstore.ApiTestSupport;

/** Spec: expose only Actuator health and info. */
class ActuatorTest extends ApiTestSupport {

    @Test
    void actuatorExposesOnlyHealthAndInfo() {
        var health = get("/actuator/health");
        assertThat(health).hasStatusOk();
        assertThat((String) read(health, "$.status")).isEqualTo("UP");
        var info = get("/actuator/info");
        assertThat(info).hasStatusOk();
        assertThat((String) read(info, "$.app.name")).isEqualTo("PromptBackup");
        assertThat(get("/actuator/env").getResponse().getStatus()).isEqualTo(404);
        assertThat(get("/actuator/beans").getResponse().getStatus()).isEqualTo(404);
    }
}
