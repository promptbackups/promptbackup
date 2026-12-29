package com.kvn.promptstore.sync;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** The name the cloud's approval page asks about: a person should recognise it. */
class ComputerNameTest {

    private static String name(Map<String, String> environment) {
        return SyncSignIn.computerName(environment::get);
    }

    @Test
    void aKubernetesPodsGeneratedNameIsNotShown() {
        assertThat(name(Map.of("HOSTNAME", "promptbackup-5ddbcb678f-9lkzz"))).isEqualTo("promptbackups.com");
    }

    @Test
    void aDockerContainersGeneratedNameIsNotShown() {
        assertThat(name(Map.of("HOSTNAME", "3f2a9c8b7d1e"))).isEqualTo("promptbackups.com");
    }

    @Test
    void aNameSomebodyGaveTheirComputerIsKept() {
        assertThat(name(Map.of("COMPUTERNAME", "DESKTOP-A1B2C3D"))).isEqualTo("DESKTOP-A1B2C3D");
        assertThat(name(Map.of("HOSTNAME", "home-server"))).isEqualTo("home-server");
        assertThat(name(Map.of("HOSTNAME", "prabhukvn-hp-ubuntu"))).isEqualTo("prabhukvn-hp-ubuntu");
    }

    @Test
    void withoutANameItSaysThisComputer() {
        assertThat(name(Map.of())).isEqualTo("this computer");
    }
}
