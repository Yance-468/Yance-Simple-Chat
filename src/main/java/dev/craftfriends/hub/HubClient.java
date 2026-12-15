package dev.craftfriends.hub;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.craftfriends.CraftFriends;
import dev.craftfriends.config.HubConfig;
import dev.craftfriends.crypto.E2ee;
import net.minecraft.client.Minecraft;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Thin asynchronous HTTP client for the Python friend hub. All callbacks run on the client thread. */
public final class HubClient {
    private static final Gson GSON = new Gson();
    /** The client keeps at most this many recent messages from any hub reply. */
    public static final int MAX_CLIENT_MESSAGES = 50;
    private static final HttpClient HTTP = buildHttpClient();

    private HubClient() {
    }

    /**
     * SakuraFrp Auto HTTPS uses a self-signed certificate. If a SHA-256 pin is configured, accept
     * only that exact certificate (plus Java's normal hostname verification) rather than disabling TLS.
     */
    private static HttpClient buildHttpClient() {
        HttpClient.Builder builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4));
        String pin = HubConfig.normalizePin(HubConfig.get().hubCertSha256);
        if (!pin.isEmpty()) {
            try {
                X509TrustManager trust = new X509TrustManager() {
                    @Override
                    public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                        throw new CertificateException("Yance Simple Chat Hub does not use client certificates");
                    }

                    @Override
                    public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                        if (chain == null || chain.length == 0) {
                            throw new CertificateException("empty certificate chain");
                        }
                        try {
                            String actual = HexFormat.of().formatHex(
                                    MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded()));
                            if (!actual.equalsIgnoreCase(pin)) {
                                throw new CertificateException("Yance Simple Chat Hub certificate pin mismatch");
                            }
                        } catch (NoSuchAlgorithmException e) {
                            throw new CertificateException(e);
                        }
                    }

                    @Override
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                };
                SSLContext context = SSLContext.getInstance("TLS");
                context.init(null, new TrustManager[]{trust}, new SecureRandom());
                builder.sslContext(context);
            } catch (GeneralSecurityException e) {
                CraftFriends.LOGGER.warn("Could not initialize pinned HTTPS for Yance Simple Chat Hub", e);
            }
        }
        return builder.build();
    }

    public static final class FriendEntry {
        public String name = "";
        public boolean online;
        public String state = "offline";
    }

    public static final class ForumMessage {
        public long id;
        public String author = "";
        public String text = "";
        public double at;
    }

    public static final class Response {
        public boolean ok;
        public boolean hasData;
        public boolean needAuth;
        public String key = "";
        public List<String> args = new ArrayList<>();
        public List<FriendEntry> friends = new ArrayList<>();
        public List<String> incoming = new ArrayList<>();
        public List<String> outgoing = new ArrayList<>();
        public List<String> suggestions = new ArrayList<>();
        public String token;
        /** Present for forum_get / forum_post replies and sync replies; null when not supplied. */
        public List<ForumMessage> messages;
        /** Highest DM message id at the hub, present on sync replies. */
        public long dmLastId;
        /** name -> X25519 public key (base64) published by E2EE clients. */
        public Map<String, String> pubkeys = new LinkedHashMap<>();

        public void normalize() {
            if (key == null) {
                key = "";
            }
            args = args == null ? new ArrayList<>() : new ArrayList<>(args);
            args.removeIf(value -> value == null);
            pubkeys = pubkeys == null ? new LinkedHashMap<>() : new LinkedHashMap<>(pubkeys);
            pubkeys.entrySet().removeIf(entry -> entry.getKey() == null || entry.getValue() == null
                    || entry.getKey().isBlank() || entry.getValue().isBlank());
            if (hasData) {
                friends = friends == null ? new ArrayList<>() : new ArrayList<>(friends);
                incoming = incoming == null ? new ArrayList<>() : new ArrayList<>(incoming);
                outgoing = outgoing == null ? new ArrayList<>() : new ArrayList<>(outgoing);
                suggestions = suggestions == null ? new ArrayList<>() : new ArrayList<>(suggestions);
                friends.removeIf(friend -> friend == null || friend.name == null || friend.name.isBlank());
                for (FriendEntry friend : friends) {
                    if (friend.state == null || friend.state.isBlank()) {
                        friend.state = friend.online ? "menu" : "offline";
                    }
                }
                incoming.removeIf(name -> name == null || name.isBlank());
                outgoing.removeIf(name -> name == null || name.isBlank());
                suggestions.removeIf(name -> name == null || name.isBlank());
            }
            if (messages != null) {
                messages.removeIf(message -> message == null || message.author == null || message.text == null);
                if (messages.size() > MAX_CLIENT_MESSAGES) {
                    messages = new ArrayList<>(messages.subList(messages.size() - MAX_CLIENT_MESSAGES, messages.size()));
                }
            }
        }
    }

    private static Response error(String key, Object... args) {
        Response response = new Response();
        response.ok = false;
        response.hasData = false;
        response.key = key;
        for (Object arg : args) {
            response.args.add(String.valueOf(arg));
        }
        return response;
    }

    private static JsonObject baseBody(String op) {
        Minecraft minecraft = Minecraft.getInstance();
        String me = minecraft.getUser() == null ? "" : minecraft.getUser().getName();
        JsonObject body = new JsonObject();
        body.addProperty("op", op);
        body.addProperty("me", me);
        if (minecraft.getUser() != null && minecraft.getUser().getProfileId() != null) {
            // Server-side anti-theft check: an account can only be used by the Minecraft profile that created it.
            body.addProperty("uuid", minecraft.getUser().getProfileId().toString());
        }
        body.addProperty("state", minecraft.player != null && minecraft.level != null ? "ingame" : "menu");
        String pubkey = E2ee.publicKeyBase64();
        if (!pubkey.isEmpty()) {
            // E2EE identity public key; the hub stores it and hands it out to other players.
            body.addProperty("pubkey", pubkey);
        }
        return body;
    }

    private static JsonObject authenticatedBody(String op) {
        JsonObject body = baseBody(op);
        String token = HubConfig.get().token;
        if (token != null && !token.isEmpty()) {
            body.addProperty("token", token);
        }
        return body;
    }

    /** Friend actions plus sync. */
    public static void send(String op, String friend, Consumer<Response> callback) {
        JsonObject body = authenticatedBody(op);
        body.addProperty("friend", friend == null ? "" : friend);
        post(body, callback);
    }

    /**
     * Background friend sync. dmAfter = -1 is the first baseline call; otherwise the reply's
     * messages are DMs involving this user with id > dmAfter.
     */
    public static void sync(long dmAfter, Consumer<Response> callback) {
        JsonObject body = authenticatedBody("sync");
        if (dmAfter >= 0) {
            body.addProperty("dmAfter", dmAfter);
        }
        post(body, callback);
    }

    /** op = "register" or "login". Does not need an existing token. */
    public static void authenticate(String op, String password, Consumer<Response> callback) {
        JsonObject body = baseBody(op);
        body.addProperty("password", password == null ? "" : password);
        post(body, callback);
    }

    /** channel = "" for the public forum, or a friend name for direct messages. */
    public static void forum(String channel, Consumer<Response> callback) {
        JsonObject body = authenticatedBody("forum_get");
        body.addProperty("channel", channel == null ? "" : channel);
        post(body, callback);
    }

    public static void postForum(String channel, String text, Consumer<Response> callback) {
        JsonObject body = authenticatedBody("forum_post");
        body.addProperty("channel", channel == null ? "" : channel);
        body.addProperty("text", text == null ? "" : text);
        post(body, callback);
    }

    private static void post(JsonObject body, Consumer<Response> callback) {
        String base = HubConfig.get().hubUrl;
        URI uri;
        try {
            uri = URI.create(base + "/api/action");
        } catch (RuntimeException e) {
            deliver(callback, error("craftfriends.msg.hub_bad_url", base));
            return;
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(6))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body), StandardCharsets.UTF_8))
                    .build();
            HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                    .whenComplete((response, throwable) -> {
                        Response result;
                        if (throwable != null) {
                            result = error("craftfriends.msg.hub_unreachable", base);
                        } else if (response.statusCode() < 200 || response.statusCode() >= 300) {
                            result = error("craftfriends.msg.hub_http_error", response.statusCode());
                        } else {
                            try {
                                Response parsed = GSON.fromJson(response.body(), Response.class);
                                if (parsed == null) {
                                    throw new IllegalStateException("empty hub response");
                                }
                                parsed.normalize();
                                result = parsed;
                            } catch (RuntimeException e) {
                                result = error("craftfriends.msg.hub_bad_response");
                            }
                        }
                        deliver(callback, result);
                    });
        } catch (RuntimeException e) {
            CraftFriends.LOGGER.warn("Could not create hub request to {}", base, e);
            deliver(callback, error("craftfriends.msg.hub_bad_url", base));
        }
    }

    private static void deliver(Consumer<Response> callback, Response response) {
        Minecraft.getInstance().execute(() -> {
            try {
                E2ee.updatePublicKeys(response.pubkeys);
                callback.accept(response);
            } catch (RuntimeException e) {
                CraftFriends.LOGGER.error("Yance Simple Chat hub callback failed", e);
            }
        });
    }
}
