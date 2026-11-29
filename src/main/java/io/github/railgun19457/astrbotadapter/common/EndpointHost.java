package io.github.railgun19457.astrbotadapter.common;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.dejvokep.boostedyaml.YamlDocument;
import dev.dejvokep.boostedyaml.dvs.versioning.BasicVersioning;
import dev.dejvokep.boostedyaml.settings.dumper.DumperSettings;
import dev.dejvokep.boostedyaml.settings.general.GeneralSettings;
import dev.dejvokep.boostedyaml.settings.loader.LoaderSettings;
import dev.dejvokep.boostedyaml.settings.updater.UpdaterSettings;
import io.github.railgun19457.astrbotadapter.protocol.SecureChannel;
import io.github.railgun19457.astrbotadapter.transport.AdapterServer;
import io.github.railgun19457.astrbotadapter.transport.AdapterServer.RequestFailure;
import io.github.railgun19457.astrbotadapter.transport.BackendLink;
import io.github.railgun19457.astrbotadapter.transport.TrustStore;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class EndpointHost implements AutoCloseable {
    private static final Gson JSON = new Gson();
    private static final Pattern SKIN_URL = Pattern.compile("https?://textures\\.minecraft\\.net/texture/([0-9a-f]{32,64})");
    private static final String DEFAULT_AI_NAME = "AI";
    private static final String DEFAULT_GROUP_REPLY = "<{ai_name}> {message}";
    private static final String DEFAULT_PRIVATE_ECHO = "[AI私聊] <{player}> {message}";
    private static final String DEFAULT_PRIVATE_REPLY = "[AI私聊] <{ai_name}> {message}";
    private final AdapterServer link;
    private final TrustStore trust;
    private final TrustStore backendTrust;
    private final BackendLink upstream;
    private final ConfigReader readConfig;
    private final ServerDiagnostics diagnostics;
    private final Path managedFile;
    private final Predicate<String> registered;
    private final String role;
    private final String defaultId;
    private final String defaultCommand;
    private volatile Settings settings;
    private final Map<String, CompletableFuture<JsonObject>> recentCommands = new LinkedHashMap<>();
    private final Logger logger;
    private final long started = System.nanoTime();
    public final String id;

    public EndpointHost(Path folder, String role, String defaultId, int defaultPort, Logger logger,
                        AdapterServer.Handler handler, Predicate<String> registered) throws IOException, GeneralSecurityException {
        this(folder, role, defaultId, defaultPort, logger, handler, registered, null);
    }

    public EndpointHost(Path folder, String role, String defaultId, int defaultPort, Logger logger,
                        AdapterServer.Handler handler, Predicate<String> registered, ConfigReader reader)
            throws IOException, GeneralSecurityException {
        this.logger = logger;
        this.role = role;
        this.defaultId = defaultId;
        this.registered = registered;
        Files.createDirectories(folder);
        managedFile = folder.resolve("managed-runtime.properties");
        diagnostics = new ServerDiagnostics(folder, logger);
        defaultCommand = role.equals("velocity") ? "velocity" : "list";
        Path file = folder.resolve("config.yml");
        if (reader != null) {
            readConfig = reader;
        } else {
            String defaults = defaultConfigYaml(role, defaultId, defaultPort, defaultCommand);
            YamlDocument document = YamlDocument.create(
                file.toFile(),
                new ByteArrayInputStream(defaults.getBytes(StandardCharsets.UTF_8)),
                GeneralSettings.DEFAULT,
                LoaderSettings.builder().setAutoUpdate(true).build(),
                DumperSettings.DEFAULT,
                UpdaterSettings.builder()
                    .setVersioning(new BasicVersioning("config_version"))
                    .setKeepAll(true)
                    .build()
            );
            readConfig = () -> {
                document.reload();
                return toProperties(document);
            };
        }
        Properties config = readConfig.load();
        id = SecureChannel.nodeId(config.getProperty("node.id", defaultId));
        settings = loadSettings(config, managedSettings());
        if (!role.equals("velocity") && !config.getProperty("backend.url", "").isBlank()) {
            trust = null;
            backendTrust = null;
            link = null;
            upstream = new BackendLink(id, config, new TrustStore(folder.resolve("upstream-keys")), handler, logger);
            return;
        }
        upstream = null;
        var address = InetAddress.getByName(config.getProperty("transport.host", "127.0.0.1"));
        int port = Integer.parseInt(config.getProperty("transport.port", String.valueOf(defaultPort)));
        String path = config.getProperty("transport.path", "/astrbot");
        if (port < 1 || port > 65535 || !path.matches("/[A-Za-z0-9/_-]{1,127}")) {
            throw new IllegalArgumentException("Expected a valid WebSocket port and path");
        }
        AdapterServer.Backends backends = null;
        if (role.equals("velocity")) {
            String backendPath = config.getProperty("transport.backend_path", "/backend");
            if (path.equals(backendPath) || !backendPath.matches("/[A-Za-z0-9/_-]{1,127}")) {
                throw new IllegalArgumentException("Invalid Velocity backend path");
            }
            backendTrust = new TrustStore(folder.resolve("backend-keys"));
            backends = new AdapterServer.Backends(backendPath, backendTrust, registered);
        } else {
            backendTrust = null;
        }
        trust = new TrustStore(folder.resolve("keys"));
        link = new AdapterServer(new InetSocketAddress(address, port), path, id, role, trust, capabilities(),
            handler, logger, backends);
    }

    private List<String> capabilities() {
        var capabilities = new ArrayList<>(List.of("server.status", "player.list", "player.detail",
            "chat.send", "command.run", "log.query"));
        if (role.equals("velocity")) {
            capabilities.add("server.list");
        }
        return capabilities;
    }

    private Properties managedSettings() throws IOException {
        Properties managed = new Properties();
        if (Files.isRegularFile(managedFile)) {
            try (var file = Files.newBufferedReader(managedFile)) {
                managed.load(file);
            }
        }
        return managed;
    }

    private Settings loadSettings(Properties config, Properties managed) {
        if (flag(config, "backend.allow_config", false) && !config.getProperty("backend.url", "").isBlank()) {
            config.putAll(managed);
        }
        String rawTriggers = config.getProperty("ai.group_triggers", "@");
        List<String> triggers = Arrays.stream(rawTriggers.split("\n"))
            .filter(item -> !item.isEmpty())
            .toList();
        return new Settings(config, config.getProperty("node.name", id), config.getProperty("chat.prefix", "*"),
            flag(config, "features.chat", true), flag(config, "features.ai", true), flag(config, "features.player_events", true),
            flag(config, "commands.enabled", false) ? commandRoots(config.getProperty("commands.allow", defaultCommand)) : Set.of(),
            config.getProperty("ai.name", DEFAULT_AI_NAME),
            triggers,
            config.getProperty("ai.group_reply_format", DEFAULT_GROUP_REPLY),
            config.getProperty("ai.private_echo_format", DEFAULT_PRIVATE_ECHO),
            config.getProperty("ai.private_reply_format", DEFAULT_PRIVATE_REPLY));
    }

    public Settings settings() {
        return settings;
    }

    public boolean keepsOfflinePlayers() {
        return flag(settings.properties, "features.offline_players", true);
    }

    public void rememberPlayer(JsonObject snapshot) {
        diagnostics.save(snapshot);
    }

    public CompletableFuture<JsonObject> offlinePlayer(String player, boolean assets, boolean onlineRequired) {
        if (onlineRequired || !keepsOfflinePlayers()) {
            return CompletableFuture.failedFuture(new RequestFailure("player_offline", "Player is not online"));
        }
        return diagnostics.find(player, assets);
    }

    public CompletableFuture<JsonObject> logs(JsonObject data) {
        if (!flag(settings.properties, "features.log_query", false)) {
            throw new RequestFailure("disabled", "Log queries are disabled on this server");
        }
        return diagnostics.tail(data);
    }

    public synchronized JsonObject updateConfig(JsonObject data) {
        if (!backendMode() || !flag(settings.properties, "backend.allow_config", false)) {
            throw new RequestFailure("disabled", "The backend has not enabled remote runtime settings");
        }
        String key = SecureChannel.text(data, "key", 64);
        String value = SecureChannel.text(data, "value", 256);
        boolean reset = option(data, "reset");
        switch (key) {
            case "node.name" -> {
                if (!reset && (value.isBlank() || value.chars().anyMatch(Character::isISOControl))) {
                    throw new IllegalArgumentException("Invalid server name");
                }
            }
            case "features.offline_players", "features.log_query", "commands.enabled" -> {
                if (!reset && !Set.of("true", "false").contains(value)) {
                    throw new IllegalArgumentException("Expected true or false");
                }
            }
            case "commands.allow" -> {
                if (!reset && commandRoots(value).stream().anyMatch(root -> !root.matches("[a-z0-9_.-]+(?::[a-z0-9_.-]+)?"))) {
                    throw new IllegalArgumentException("Expected comma-separated command names");
                }
            }
            default -> throw new IllegalArgumentException("This setting is local-only");
        }
        try {
            var local = readConfig.load();
            if (!flag(local, "backend.allow_config", false) || local.getProperty("backend.url", "").isBlank()) {
                throw new RequestFailure("disabled", "The backend has disabled remote runtime settings");
            }
            var managed = managedSettings();
            if (reset) {
                managed.remove(key);
            } else {
                managed.setProperty(key, value);
            }
            var next = loadSettings(local, managed);
            var text = new StringWriter();
            managed.store(text, "Runtime overrides managed by Velocity");
            ServerDiagnostics.write(managedFile, text.toString());
            settings = next;
            return object(Map.of("updated", true, "key", key));
        } catch (IOException error) {
            throw new RequestFailure("config_unavailable", "Could not persist the backend setting");
        }
    }

    public boolean backendMode() {
        return upstream != null;
    }

    public boolean backendReady(String target) {
        return link != null && link.backendReady(target);
    }

    public boolean backendPaired(String target) {
        return backendTrust != null && backendTrust.keyFor(target) != null;
    }

    public CompletionStage<JsonObject> backendRequest(String target, String client, String id, String operation, JsonObject data) {
        return link.requestBackend(target, client, id, operation, data);
    }

    public void start() {
        if (upstream != null) {
            upstream.start();
        } else {
            link.start();
        }
    }

    @Override
    public void close() {
        if (upstream != null) {
            upstream.close();
        } else {
            link.shutdown();
        }
        diagnostics.close();
    }

    public int connections() {
        return link == null ? 0 : link.connections();
    }

    public long uptime() {
        return (System.nanoTime() - started) / 1_000_000_000;
    }

    public void publish(String operation, JsonObject data) {
        if (link != null) {
            link.publish(operation, data);
        }
    }

    public synchronized String admin(String[] args) {
        try {
            if (args.length == 1 && args[0].equals("status")) {
                return id + " [" + (upstream != null ? upstream.description()
                    : role + ", " + connections() + " authenticated AstrBot connections") + "]";
            }
            if (args.length == 1 && args[0].equals("connections")) {
                if (upstream != null) {
                    return upstream.description();
                }
                var details = link.connectionDetails();
                return details.isEmpty() ? "No authenticated connections" : String.join("\n", details);
            }
            if (args.length == 1 && args[0].equals("reload")) {
                Properties updated = readConfig.load();
                if (!id.equals(updated.getProperty("node.id", defaultId))) {
                    return "Node ID changes require a restart";
                }
                settings = loadSettings(updated, managedSettings());
                return "Runtime configuration reloaded. Listener and upstream changes require a restart.";
            }
            if (trust != null) {
                if (args.length == 4 && args[0].equals("pair") && args[1].equals("create")) {
                    TrustStore target = trustFor(args[2]);
                    if (target == backendTrust && !registered.test(args[3])) {
                        return "Register this backend ID in Velocity before pairing";
                    }
                    var pairing = target.create(args[3]);
                    return "pairing_id=" + pairing.id() + " code=" + pairing.code();
                }
                if (args.length == 3 && args[0].equals("pair") && args[1].equals("revoke")) {
                    return trust.cancel(args[2]) || backendTrust != null && backendTrust.cancel(args[2])
                        ? "Pairing revoked" : "Pairing not found";
                }
                if (args.length == 2 && args[0].equals("trust") && args[1].equals("list")) {
                    String clients = "AstrBot: " + String.join(", ", trust.clients());
                    return backendTrust == null ? clients : clients + "\nBackends: " + String.join(", ", backendTrust.clients());
                }
                if (args.length == 4 && args[0].equals("trust") && args[1].equals("revoke")) {
                    if (trustFor(args[2]).revoke(args[3])) {
                        link.disconnect(args[2], args[3]);
                        return "Trust revoked";
                    }
                    return "Client not found";
                }
            }
            String pairing = backendTrust == null ? "astrbot" : "astrbot|backend";
            return "/astrbot status | connections | reload" + (trust == null ? "" : " | pair create " + pairing
                + " <node> | pair revoke <id> | trust list | trust revoke " + pairing + " <node>");
        } catch (IOException | IllegalArgumentException exception) {
            return "Could not complete the operation: " + exception.getMessage();
        }
    }

    public synchronized List<String> complete(String[] args, boolean admin) {
        return complete(args, admin, List.of());
    }

    public synchronized List<String> complete(String[] args, boolean admin, List<String> backends) {
        if (!admin) {
            return List.of();
        }
        String[] tokens = args == null || args.length == 0 ? new String[]{""} : args;
        String prefix = tokens[tokens.length - 1].toLowerCase(Locale.ROOT);
        List<String> candidates = new ArrayList<>();
        if (tokens.length == 1) {
            candidates.add("status");
            candidates.add("connections");
            candidates.add("reload");
            if (trust != null) {
                candidates.add("pair");
                candidates.add("trust");
            }
            if (role.equals("velocity")) {
                candidates.add("config");
            }
        } else if (trust != null && tokens[0].equals("pair")) {
            if (tokens.length == 2) {
                candidates.add("create");
                candidates.add("revoke");
            } else if (tokens.length == 3 && tokens[1].equals("create")) {
                candidates.add("astrbot");
                if (backendTrust != null) {
                    candidates.add("backend");
                }
            } else if (tokens.length == 3 && tokens[1].equals("revoke")) {
                candidates.addAll(trust.pairingIds());
                if (backendTrust != null) {
                    candidates.addAll(backendTrust.pairingIds());
                }
            } else if (tokens.length == 4 && tokens[1].equals("create") && tokens[2].equals("backend") && backendTrust != null) {
                candidates.addAll(backends);
            }
        } else if (trust != null && tokens[0].equals("trust")) {
            if (tokens.length == 2) {
                candidates.add("list");
                candidates.add("revoke");
            } else if (tokens.length == 3 && tokens[1].equals("revoke")) {
                candidates.add("astrbot");
                if (backendTrust != null) {
                    candidates.add("backend");
                }
            } else if (tokens.length == 4 && tokens[1].equals("revoke")) {
                if (tokens[2].equals("astrbot")) {
                    candidates.addAll(trust.clients());
                } else if (tokens[2].equals("backend") && backendTrust != null) {
                    candidates.addAll(backendTrust.clients());
                }
            }
        } else if (role.equals("velocity") && tokens[0].equals("config")) {
            if (tokens.length == 2) {
                candidates.add("set");
                candidates.add("reset");
            } else if (tokens.length == 3 && (tokens[1].equals("set") || tokens[1].equals("reset"))) {
                candidates.addAll(backends);
            } else if (tokens.length == 4 && (tokens[1].equals("set") || tokens[1].equals("reset"))) {
                candidates.addAll(List.of("node.name", "features.offline_players", "features.log_query",
                    "commands.enabled", "commands.allow"));
            } else if (tokens.length == 5 && tokens[1].equals("set")
                    && Set.of("features.offline_players", "features.log_query", "commands.enabled").contains(tokens[3])) {
                candidates.add("true");
                candidates.add("false");
            }
        }
        return candidates.stream()
            .distinct()
            .filter(item -> item.toLowerCase(Locale.ROOT).startsWith(prefix))
            .toList();
    }

    private TrustStore trustFor(String peerRole) {
        if (peerRole.equals("astrbot")) {
            return trust;
        }
        if (peerRole.equals("backend") && backendTrust != null) {
            return backendTrust;
        }
        throw new IllegalArgumentException("Unsupported peer role");
    }

    public FormattedMessage privateEcho(String player, String text) {
        Settings current = settings;
        return new FormattedMessage(current.aiPrivateEchoFormat(),
            Map.of("ai_name", current.aiName(), "player", player, "message", text));
    }

    public String formatPrivateEcho(String player, String text) {
        return privateEcho(player, text).plain();
    }

    public void publishChat(JsonObject data, String rawMessage) {
        if (backendMode() || rawMessage == null) {
            return;
        }
        Settings current = settings;
        if (!current.chat() && !current.ai()) {
            return;
        }
        boolean bridge = current.chat() && (current.prefix().isEmpty() || rawMessage.startsWith(current.prefix()));
        String bridgeText = bridge ? rawMessage.substring(current.prefix().length()).strip() : "";
        if (bridge && bridgeText.isEmpty()) {
            bridge = false;
        }
        boolean wake = false;
        String chatText = bridge ? bridgeText : rawMessage.strip();
        if (current.ai()) {
            for (String trigger : current.aiGroupTriggers()) {
                if (!trigger.isEmpty() && rawMessage.startsWith(trigger)) {
                    String stripped = rawMessage.substring(trigger.length()).strip();
                    if (!stripped.isEmpty()) {
                        wake = true;
                        chatText = stripped;
                    }
                    break;
                }
            }
        }
        if (!bridge && (!current.ai() || chatText.isEmpty())) {
            return;
        }
        data.addProperty("text", limit(chatText, 1500));
        data.addProperty("bridge", bridge);
        if (bridge) {
            data.addProperty("bridge_text", limit(bridgeText, 1500));
        }
        data.addProperty("wake", wake);
        publish("chat.message", data);
    }

    public FormattedMessage chatMessage(JsonObject data) {
        String message = SecureChannel.text(data, "text", 1500);
        if (message.isBlank()) {
            throw new IllegalArgumentException("Empty chat message");
        }
        String recipient = SecureChannel.text(data, "player", 36);
        Settings current = settings;
        return switch (SecureChannel.text(data, "kind", 16)) {
            case "ai" -> {
                if (!current.ai()) {
                    throw new RequestFailure("disabled", "AI chat is disabled");
                }
                String template = recipient.isEmpty() ? current.aiGroupReplyFormat() : current.aiPrivateReplyFormat();
                yield new FormattedMessage(template,
                    Map.of("ai_name", current.aiName(), "player", "", "message", message));
            }
            case "bridge" -> {
                if (!current.chat() || !recipient.isEmpty()) {
                    throw new RequestFailure("disabled", "Chat bridge is disabled or target is invalid");
                }
                String template = current.property("chat.incoming_format", "[{platform}] {sender}: {message}");
                yield new FormattedMessage(template, Map.of(
                    "platform", SecureChannel.text(data, "platform", 40),
                    "sender", SecureChannel.text(data, "sender", 80),
                    "message", message
                ));
            }
            default -> throw new IllegalArgumentException("Unknown chat kind");
        };
    }

    public String message(JsonObject data) {
        return chatMessage(data).plain();
    }

    public record FormattedMessage(String template, Map<String, String> values) {
        public String plain() {
            var matcher = Pattern.compile("\\{(platform|sender|ai_name|player|message)\\}").matcher(template);
            return matcher.replaceAll(match -> {
                String value = values.get(match.group(1));
                return java.util.regex.Matcher.quoteReplacement(value == null ? match.group() : value);
            });
        }
    }

    public CompletionStage<JsonObject> runCommand(String client, String requestId, JsonObject data,
             Function<String, CompletionStage<JsonObject>> execute) {
        return runCommand(client, requestId, data, settings.commands(), execute);
    }

    public synchronized CompletionStage<JsonObject> runCommand(String client, String requestId, JsonObject data,
             Set<String> allowed, Function<String, CompletionStage<JsonObject>> execute) {
        String command = SecureChannel.text(data, "command", 256).strip();
        if (command.startsWith("/")) {
            command = command.substring(1);
        }
        String root = command.split(" ", 2)[0].toLowerCase(Locale.ROOT);
        if (!allowed.contains(root) || command.chars().anyMatch(Character::isISOControl)) {
            throw new RequestFailure("command_denied", "This command is not allowed");
        }
        String key = client + ":" + target(data) + ":" + requestId;
        var existing = recentCommands.get(key);
        if (existing != null) {
            return existing;
        }
        if (recentCommands.size() >= 512) {
            var iterator = recentCommands.entrySet().iterator();
            while (iterator.hasNext()) {
                if (iterator.next().getValue().isDone()) {
                    iterator.remove();
                    break;
                }
            }
            if (recentCommands.size() >= 512) {
                throw new RequestFailure("busy", "The command queue is full");
            }
        }
        CompletableFuture<JsonObject> result = new CompletableFuture<>();
        recentCommands.put(key, result);
        logger.info("Remote console command " + root + " from " + client);
        try {
            execute.apply(command).whenComplete((output, failure) -> {
                if (failure == null) {
                    result.complete(output);
                } else {
                    var cause = failure.getCause() == null ? failure : failure.getCause();
                    result.completeExceptionally(cause instanceof RequestFailure ? cause
                        : new RequestFailure("command_unknown", "Command result is unknown"));
                }
            });
        } catch (RuntimeException exception) {
            result.completeExceptionally(new RequestFailure("command_unknown", "Command result is unknown"));
        }
        return result;
    }

    private static String defaultConfigYaml(String role, String defaultId, int defaultPort, String defaultCommand) {
        if (role.equals("velocity")) {
            return """
                config_version: 1
                node:
                  id: %s
                  name: Velocity
                transport:
                  listen:
                    host: 127.0.0.1
                    port: %d
                    astrbot_path: /astrbot
                    backend_path: /backend
                features:
                  chat: true
                  ai: true
                  player_events: true
                  offline_players: true
                  log_query: false
                chat:
                  game_to_group_prefix: "*"
                  incoming_format: "[{platform}] {sender}: {message}"
                ai:
                  name: "AI"
                  group_triggers:
                    - "@"
                  group_reply_format: "<{ai_name}> {message}"
                  private_echo_format: "[AI私聊] <{player}> {message}"
                  private_reply_format: "[AI私聊] <{ai_name}> {message}"
                commands:
                  remote:
                    enabled: false
                    allow:
                      - %s
                # Optional per-backend native fallback (Query / Management / RCON):
                # backends:
                #   survival:
                #     query:
                #       port: 25565
                #     management:
                #       url: "ws://127.0.0.1:25576"
                #       secret: ""
                #     command_source: adapter
                #     rcon:
                #       port: 25575
                #       password: ""
                #       allow:
                #         - list
                #         - time
                """.formatted(defaultId, defaultPort, defaultCommand);
        }
        return """
            config_version: 1
            node:
              id: %s
              name: %s
            transport:
              listen:
                host: 127.0.0.1
                port: %d
                astrbot_path: /astrbot
            features:
              chat: true
              ai: true
              player_events: true
              offline_players: true
              log_query: false
            backend:
              url: ""
              proxy_id: ""
              pairing_id: ""
              pairing_code: ""
              allow_config: false
            chat:
              game_to_group_prefix: "*"
              incoming_format: "[{platform}] {sender}: {message}"
            ai:
              name: "AI"
              group_triggers:
                - "@"
              group_reply_format: "<{ai_name}> {message}"
              private_echo_format: "[AI私聊] <{player}> {message}"
              private_reply_format: "[AI私聊] <{ai_name}> {message}"
            commands:
              remote:
                enabled: false
                allow:
                  - %s
            """.formatted(defaultId, defaultId, defaultPort, defaultCommand);
    }

    private static Properties toProperties(YamlDocument document) {
        Properties properties = new Properties();
        document.getStringRouteMappedValues(true).forEach((key, value) -> {
            if (value instanceof List<?> list) {
                String delimiter = key.equals("ai.group_triggers") ? "\n" : ",";
                String joined = list.stream()
                    .filter(item -> item instanceof String || item instanceof Boolean || item instanceof Number)
                    .map(Object::toString)
                    .collect(Collectors.joining(delimiter));
                properties.setProperty(key, joined);
            } else if (value instanceof String || value instanceof Boolean || value instanceof Number) {
                properties.setProperty(key, value.toString());
            }
        });
        Map.of(
            "transport.host", "transport.listen.host",
            "transport.port", "transport.listen.port",
            "transport.path", "transport.listen.astrbot_path",
            "transport.backend_path", "transport.listen.backend_path",
            "chat.prefix", "chat.game_to_group_prefix",
            "commands.enabled", "commands.remote.enabled",
            "commands.allow", "commands.remote.allow"
        ).forEach((target, sourceKey) -> {
            if (properties.containsKey(sourceKey)) {
                properties.setProperty(target, properties.getProperty(sourceKey));
            }
        });
        return properties;
    }

    private static boolean flag(Properties config, String key, boolean fallback) {
        return Boolean.parseBoolean(config.getProperty(key, Boolean.toString(fallback)));
    }

    public static Set<String> commandRoots(String value) {
        return Arrays.stream(value.split(",")).map(String::strip).filter(item -> !item.isEmpty())
            .map(item -> item.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
    }

    public record Settings(Properties properties, String name, String prefix, boolean chat, boolean ai, boolean events,
                           Set<String> commands, String aiName, List<String> aiGroupTriggers,
                           String aiGroupReplyFormat, String aiPrivateEchoFormat, String aiPrivateReplyFormat) {
        public String property(String key, String fallback) {
            return properties.getProperty(key, fallback);
        }
    }

    @FunctionalInterface
    public interface ConfigReader {
        Properties load() throws IOException;
    }

    public static boolean option(JsonObject data, String key) {
        var value = data.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean() && value.getAsBoolean();
    }

    public static String target(JsonObject data) {
        return data.has("target") ? SecureChannel.text(data, "target", 64) : "";
    }

    public static JsonObject object(Map<String, ?> map) {
        return JSON.toJsonTree(map).getAsJsonObject();
    }

    public static String limit(String value, int max) {
        int count = value.codePointCount(0, value.length());
        return count <= max ? value : value.substring(0, value.offsetByCodePoints(0, max));
    }

    public static String readServerIcon() {
        Path icon = Path.of("server-icon.png");
        if (!Files.isRegularFile(icon)) {
            return null;
        }
        try {
            if (Files.size(icon) > 24_000) {
                return null;
            }
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(Files.readAllBytes(icon));
        } catch (IOException ignored) {
            return null;
        }
    }

    public static void skin(JsonObject player, String url) {
        if (url != null) {
            var match = SKIN_URL.matcher(url);
            if (match.matches()) {
                player.addProperty("skin", match.group(1));
            }
        }
    }

    public static void profileSkin(JsonObject player, String properties) {
        if (properties.length() <= 4096) {
            try {
                var data = JsonParser.parseString(new String(Base64.getDecoder().decode(properties), java.nio.charset.StandardCharsets.UTF_8));
                skin(player, data.getAsJsonObject().getAsJsonObject("textures").getAsJsonObject("SKIN").get("url").getAsString());
            } catch (RuntimeException ignored) {
                // An incomplete texture property has no avatar.
            }
        }
    }
}
