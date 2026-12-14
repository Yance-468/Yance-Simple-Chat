package dev.craftfriends.config;

import dev.craftfriends.CraftFriends;
import net.neoforged.fml.loading.FMLPaths;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** Client config: where the CraftFriends friend hub lives. */
public final class HubConfig {
    public static final String DEFAULT_HUB_URL = "https://frp-shy.com:33558";
    /** SHA-256 pin of the stable CraftFriends Hub self-signed TLS certificate. */
    public static final String DEFAULT_HUB_CERT_SHA256 =
            "A65ED9D9BD46B4BAAFD468B3AD66A12A0D9B592F5B1EC7AAF10739C5AC84C00D";

    private static volatile HubConfig current = new HubConfig();

    public String hubUrl = DEFAULT_HUB_URL;
    /** Session token returned by the hub after register/login. Keep this file private. */
    public String token = "";
    /** Optional SHA-256 pin for the Hub's self-signed HTTPS certificate (hex, no colons). */
    public String hubCertSha256 = DEFAULT_HUB_CERT_SHA256;

    public static Path path() {
        return FMLPaths.CONFIGDIR.get().resolve("craftfriends-client.properties");
    }

    public static HubConfig get() {
        return current;
    }

    public static synchronized HubConfig load() {
        HubConfig config = new HubConfig();
        Path file = path();
        if (!Files.isRegularFile(file)) {
            config.save();
            current = config;
            return config;
        }
        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            properties.load(in);
        } catch (IOException e) {
            CraftFriends.LOGGER.warn("Could not read {}; using default hub URL", file, e);
            current = config;
            return config;
        }
        config.hubUrl = normalize(properties.getProperty("hubUrl", DEFAULT_HUB_URL));
        config.token = properties.getProperty("token", "").trim();
        config.hubCertSha256 = normalizePin(properties.getProperty("hubCertSha256", DEFAULT_HUB_CERT_SHA256));
        current = config;
        return config;
    }

    public static String normalizePin(String value) {
        return value == null ? "" : value.replace(":", "").replace(" ", "").trim().toUpperCase(java.util.Locale.ROOT);
    }

    private static String normalize(String value) {
        if (value == null) {
            return DEFAULT_HUB_URL;
        }
        String url = value.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url.isEmpty() ? DEFAULT_HUB_URL : url;
    }

    public void save() {
        Path file = path();
        try {
            Files.createDirectories(file.getParent());
            Properties properties = new Properties();
            properties.setProperty("hubUrl", normalize(hubUrl));
            if (token != null && !token.isEmpty()) {
                properties.setProperty("token", token);
            }
            if (hubCertSha256 != null && !hubCertSha256.isBlank()) {
                properties.setProperty("hubCertSha256", normalizePin(hubCertSha256));
            }
            try (OutputStream out = Files.newOutputStream(file)) {
                properties.store(out, "Yance Simple Chat client - public HTTPS address and certificate pin of the Yance Simple Chat Hub");
            }
        } catch (IOException e) {
            CraftFriends.LOGGER.warn("Could not write {}", file, e);
        }
    }
}
