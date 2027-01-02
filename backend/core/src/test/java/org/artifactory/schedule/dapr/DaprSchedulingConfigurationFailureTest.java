package org.artifactory.schedule.dapr;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A failed {@link DaprSchedulingConfiguration#daprScheduledWorkflows} closes the application channel it opened. */
class DaprSchedulingConfigurationFailureTest {

    @Test
    void aRejectedLeaseReleasesTheChannelPort() throws IOException {
        int port = freePort();
        DaprSchedulingConfiguration configuration = new DaprSchedulingConfiguration();

        // A lease of 0 seconds is below the workflows' minimum, so the bean can't be built after the channel started.
        assertThatThrownBy(() -> configuration.daprScheduledWorkflows("http://127.0.0.1:1", 10, "127.0.0.1", port,
                "statestore", 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("lease too short");

        try (ServerSocket again = new ServerSocket()) {
            again.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
            assertThat(again.getLocalPort()).isEqualTo(port);
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }
}
