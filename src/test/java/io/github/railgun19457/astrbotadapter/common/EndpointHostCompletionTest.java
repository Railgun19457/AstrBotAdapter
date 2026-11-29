package io.github.railgun19457.astrbotadapter.common;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EndpointHostCompletionTest {
    private static final Logger LOGGER = Logger.getLogger("EndpointHostCompletionTest");

    @Test
    void completesStandaloneAndVelocitySubcommandsByRoleAndPermission(@TempDir Path dir) throws Exception {
        try (var standalone = new EndpointHost(dir.resolve("paper"), "standalone", "survival", 8765, LOGGER,
                (client, id, op, data) -> CompletableFuture.completedFuture(null), null)) {
            assertEquals(List.of(),
                standalone.complete(new String[]{""}, false));
            assertEquals(List.of("status", "connections", "reload", "pair", "trust"),
                standalone.complete(new String[]{""}, true));
            assertEquals(List.of("create", "revoke"),
                standalone.complete(new String[]{"pair", ""}, true));
            assertEquals(List.of("astrbot"),
                standalone.complete(new String[]{"pair", "create", ""}, true));

            String pairOutput = standalone.admin(new String[]{"pair", "create", "astrbot", "astrbot-main"});
            String pairId = pairOutput.split(" ")[0].substring("pairing_id=".length());
            assertEquals(List.of(pairId),
                standalone.complete(new String[]{"pair", "revoke", pairId.substring(0, 4)}, true));
        }

        try (var velocity = new EndpointHost(dir.resolve("velocity"), "velocity", "Velocity", 8765, LOGGER,
                (client, id, op, data) -> CompletableFuture.completedFuture(null), name -> true)) {
            List<String> backends = List.of("creative", "lobby", "survival");
            assertEquals(List.of("status", "connections", "reload", "pair", "trust", "config"),
                velocity.complete(new String[]{""}, true, backends));
            assertEquals(List.of("astrbot", "backend"),
                velocity.complete(new String[]{"pair", "create", ""}, true, backends));
            assertEquals(List.of("survival"),
                velocity.complete(new String[]{"pair", "create", "backend", "sur"}, true, backends));
            assertEquals(List.of("set", "reset"),
                velocity.complete(new String[]{"config", ""}, true, backends));
            assertEquals(backends,
                velocity.complete(new String[]{"config", "set", ""}, true, backends));
            assertTrue(velocity.complete(new String[]{"config", "set", "survival", "features."}, true, backends)
                .containsAll(List.of("features.offline_players", "features.log_query")));
            assertEquals(List.of("true", "false"),
                velocity.complete(new String[]{"config", "set", "survival", "commands.enabled", ""}, true, backends));
        }
    }

    @Test
    void hidesStandaloneOnlySubcommandsInBackendMode(@TempDir Path dir) throws Exception {
        Properties props = new Properties();
        props.setProperty("node.id", "survival");
        props.setProperty("backend.url", "ws://velocity:8765/backend");
        props.setProperty("backend.proxy_id", "Velocity");
        props.setProperty("backend.pairing_id", "AAAAAAAAAAAAAAAAAAAAAA");
        props.setProperty("backend.pairing_code", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");
        try (var backend = new EndpointHost(dir.resolve("backend"), "standalone", "survival", 8765, LOGGER,
                (client, id, op, data) -> CompletableFuture.completedFuture(null), null, () -> props)) {
            assertEquals(List.of(),
                backend.complete(new String[]{""}, false));
            assertEquals(List.of("status", "connections", "reload"),
                backend.complete(new String[]{""}, true));
        }
    }
}
