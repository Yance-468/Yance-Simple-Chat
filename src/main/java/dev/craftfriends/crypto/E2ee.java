package dev.craftfriends.crypto;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.craftfriends.CraftFriends;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.loading.FMLPaths;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;

/**
 * Yance Simple Chat 的端到端加密（E2EE）。
 *
 * <p>每个客户端持有一对长期 X25519 身份密钥（config/craftfriends-e2ee.key，私钥不外发），
 * 公钥通过 Hub 分发给其他玩家。消息用 AES-256-GCM 加密后才发给 Hub，Hub 只存储密文：
 * <ul>
 *   <li>好友私信：双方用 X25519(my private, peer public) 得到同一个共享密钥，再经 SHA-256 派生会话密钥。</li>
 *   <li>公共频道：发送者随机生成内容密钥（CEK）加密正文，再分别用每个注册用户的公钥派生的密钥包裹 CEK；
 *       只有对应私钥的持有者才能解开自己的那一份。</li>
 * </ul>
 * 所有密文以 {@code E2EE1:} 开头，后面是 Base64 的 JSON。没有该前缀的历史消息按普通文本显示（向后兼容）。
 */
public final class E2ee {
    public static final String PREFIX = "E2EE1:";
    public static final String KEY_FILE = "craftfriends-e2ee.key";
    private static final Gson GSON = new Gson();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Object LOCK = new Object();

    private static PrivateKey privateKey;
    private static PublicKey publicKey;
    /** lower-case player name -> X25519 public key published on the hub */
    private static final Map<String, PublicKey> peerKeys = new HashMap<>();
    /** Cache of decrypted display text (bounded LRU). */
    private static final Map<String, String> displayCache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > 256;
        }
    };

    private E2ee() {
    }

    private static Path keyPath() {
        return FMLPaths.CONFIGDIR.get().resolve(KEY_FILE);
    }

    private static String myName() {
        var minecraft = Minecraft.getInstance();
        var user = minecraft == null ? null : minecraft.getUser();
        if (user != null) {
            return user.getName();
        }
        // Used by the offline crypto smoke test (no Minecraft client available there).
        return System.getProperty("craftfriends.e2ee.name", "");
    }

    /** Load the local identity key, generating one on first use. Returns true when a key is available. */
    public static boolean ensureLoaded() {
        synchronized (LOCK) {
            if (privateKey != null && publicKey != null) {
                return true;
            }
            try {
                Path file = keyPath();
                if (Files.isRegularFile(file)) {
                    Properties properties = new Properties();
                    try (InputStream in = Files.newInputStream(file)) {
                        properties.load(in);
                    }
                    KeyFactory factory = KeyFactory.getInstance("X25519");
                    privateKey = factory.generatePrivate(new PKCS8EncodedKeySpec(
                            Base64.getDecoder().decode(properties.getProperty("private", ""))));
                    publicKey = factory.generatePublic(new X509EncodedKeySpec(
                            Base64.getDecoder().decode(properties.getProperty("public", ""))));
                    return true;
                }
                KeyPairGenerator generator = KeyPairGenerator.getInstance("X25519");
                KeyPair pair = generator.generateKeyPair();
                privateKey = pair.getPrivate();
                publicKey = pair.getPublic();
                String content = "# Yance Simple Chat E2EE identity (X25519). KEEP PRIVATE - do not share or upload.\n"
                        + "private=" + Base64.getEncoder().encodeToString(privateKey.getEncoded()) + "\n"
                        + "public=" + Base64.getEncoder().encodeToString(publicKey.getEncoded()) + "\n";
                Files.createDirectories(file.getParent());
                Files.writeString(file, content, StandardCharsets.UTF_8);
                CraftFriends.LOGGER.info("Generated Yance Simple Chat E2EE identity key at {}", file);
                return true;
            } catch (Exception e) {
                CraftFriends.LOGGER.error("Could not load or create the Yance Simple Chat E2EE key", e);
                privateKey = null;
                publicKey = null;
                return false;
            }
        }
    }

    /** Base64 X.509 SubjectPublicKeyInfo of our public key, or "" when unavailable. */
    public static String publicKeyBase64() {
        return ensureLoaded() ? Base64.getEncoder().encodeToString(publicKey.getEncoded()) : "";
    }

    /** Refresh the public-key directory received from the hub. */
    public static void updatePublicKeys(Map<String, String> keys) {
        if (keys == null || keys.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            for (Map.Entry<String, String> entry : keys.entrySet()) {
                try {
                    PublicKey key = KeyFactory.getInstance("X25519").generatePublic(
                            new X509EncodedKeySpec(Base64.getDecoder().decode(entry.getValue())));
                    peerKeys.put(entry.getKey().toLowerCase(Locale.ROOT), key);
                } catch (Exception ignored) {
                    // Malformed key for one user: that user simply cannot be encrypted to.
                }
            }
        }
    }

    private static PublicKey keyFor(String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        if (name.equalsIgnoreCase(myName())) {
            return publicKey;
        }
        synchronized (LOCK) {
            return peerKeys.get(name.toLowerCase(Locale.ROOT));
        }
    }

    private static byte[] dh(PrivateKey mine, PublicKey theirs) throws GeneralSecurityException {
        KeyAgreement agreement = KeyAgreement.getInstance("X25519");
        agreement.init(mine);
        agreement.doPhase(theirs, true);
        return agreement.generateSecret();
    }

    private static byte[] sha256(byte[]... parts) throws GeneralSecurityException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (byte[] part : parts) {
            digest.update(part);
        }
        return digest.digest();
    }

    private static byte[] gcmEncrypt(byte[] key, byte[] nonce, byte[] plain) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        return cipher.doFinal(plain);
    }

    private static byte[] gcmDecrypt(byte[] key, byte[] nonce, byte[] ciphertext) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        return cipher.doFinal(ciphertext);
    }

    private static byte[] randomBytes(int count) {
        byte[] bytes = new byte[count];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static String b64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static byte[] dmKey(String peer) throws GeneralSecurityException {
        PublicKey peerKey = keyFor(peer);
        if (peerKey == null) {
            throw new GeneralSecurityException("no public key for " + peer);
        }
        byte[] secret = dh(privateKey, peerKey);
        return sha256("dm|v1|".getBytes(StandardCharsets.UTF_8), secret);
    }

    private static byte[] wrapKey(String other) throws GeneralSecurityException {
        PublicKey otherKey = keyFor(other);
        if (otherKey == null) {
            throw new GeneralSecurityException("no public key for " + other);
        }
        byte[] secret = dh(privateKey, otherKey);
        return sha256("wrap|v1|".getBytes(StandardCharsets.UTF_8), secret);
    }

    /**
     * Encrypt a message for a channel. channel "" (or public) = public channel, otherwise the friend's name (DM).
     * Returns null when it cannot be encrypted (no identity key, or DM peer has no public key yet).
     */
    public static String encryptMessage(String channel, String text) {
        if (text == null) {
            return null;
        }
        if (!ensureLoaded()) {
            return null;
        }
        try {
            if (channel == null || channel.isEmpty() || channel.equalsIgnoreCase("public") || channel.equals("公共频道")) {
                return encryptPublic(text);
            }
            return encryptDm(channel, text);
        } catch (Exception e) {
            CraftFriends.LOGGER.warn("Yance Simple Chat E2EE encryption failed", e);
            return null;
        }
    }

    private static String encryptDm(String peer, String text) throws Exception {
        byte[] key = dmKey(peer);
        byte[] nonce = randomBytes(12);
        byte[] ciphertext = gcmEncrypt(key, nonce, text.getBytes(StandardCharsets.UTF_8));
        JsonObject object = new JsonObject();
        object.addProperty("v", 1);
        object.addProperty("n", b64(nonce));
        object.addProperty("c", b64(ciphertext));
        return PREFIX + b64(GSON.toJson(object).getBytes(StandardCharsets.UTF_8));
    }

    private static String encryptPublic(String text) throws Exception {
        byte[] cek = randomBytes(32);
        byte[] nonce = randomBytes(12);
        byte[] ciphertext = gcmEncrypt(cek, nonce, text.getBytes(StandardCharsets.UTF_8));
        JsonObject wraps = new JsonObject();
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        names.add(myName().toLowerCase(Locale.ROOT));
        synchronized (LOCK) {
            names.addAll(peerKeys.keySet());
        }
        for (String name : names) {
            PublicKey key = keyFor(name);
            if (key == null) {
                continue;
            }
            byte[] wrappingKey = wrapKey(name);
            byte[] wrapNonce = randomBytes(12);
            byte[] wrapped = gcmEncrypt(wrappingKey, wrapNonce, cek);
            byte[] blob = new byte[12 + wrapped.length];
            System.arraycopy(wrapNonce, 0, blob, 0, 12);
            System.arraycopy(wrapped, 0, blob, 12, wrapped.length);
            wraps.addProperty(name, b64(blob));
        }
        JsonObject object = new JsonObject();
        object.addProperty("v", 1);
        object.add("w", wraps);
        object.addProperty("n", b64(nonce));
        object.addProperty("c", b64(ciphertext));
        return PREFIX + b64(GSON.toJson(object).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Decrypt a message for display. channel is "" for the public channel or the friend's name for a DM.
     * Plain text (without the E2EE prefix) is returned unchanged. Undecryptable content gets a placeholder.
     */
    public static String decryptForDisplay(String channel, String author, String text) {
        if (text == null) {
            return "";
        }
        if (!text.startsWith(PREFIX)) {
            return text;
        }
        String cacheKey = myName() + "\u0000" + (channel == null ? "" : channel) + "\u0000"
                + (author == null ? "" : author) + "\u0000" + text;
        synchronized (LOCK) {
            String cached = displayCache.get(cacheKey);
            if (cached != null) {
                return cached;
            }
        }
        String plain = decryptText(channel, author, text);
        if (plain == null) {
            plain = lockedPlaceholder();
        }
        synchronized (LOCK) {
            displayCache.put(cacheKey, plain);
        }
        return plain;
    }

    private static String lockedPlaceholder() {
        try {
            return Component.translatable("craftfriends.e2ee.locked").getString();
        } catch (Throwable t) {
            return "[Encrypted message - cannot decrypt]";
        }
    }

    private static String decryptText(String channel, String author, String text) {
        try {
            if (!ensureLoaded() || privateKey == null) {
                return null;
            }
            byte[] jsonBytes = Base64.getDecoder().decode(text.substring(PREFIX.length()));
            JsonObject object = JsonParser.parseString(new String(jsonBytes, StandardCharsets.UTF_8)).getAsJsonObject();
            byte[] nonce = Base64.getDecoder().decode(object.get("n").getAsString());
            byte[] ciphertext = Base64.getDecoder().decode(object.get("c").getAsString());
            byte[] key;
            if (object.has("w") && object.get("w").isJsonObject()) {
                JsonObject wraps = object.getAsJsonObject("w");
                String mine = myName().toLowerCase(Locale.ROOT);
                String blobBase64 = null;
                for (Map.Entry<String, JsonElement> entry : wraps.entrySet()) {
                    if (entry.getKey().equalsIgnoreCase(mine)) {
                        blobBase64 = entry.getValue().getAsString();
                        break;
                    }
                }
                if (blobBase64 == null) {
                    return null;
                }
                byte[] blob = Base64.getDecoder().decode(blobBase64);
                if (blob.length < 12 + 16) {
                    return null;
                }
                byte[] wrapNonce = Arrays.copyOfRange(blob, 0, 12);
                byte[] wrapped = Arrays.copyOfRange(blob, 12, blob.length);
                // wrapKey uses DH(our private key, author's public key) - the same shared secret
                // the sender used with DH(their private key, our public key).
                byte[] wrappingKey = wrapKey(author);
                key = gcmDecrypt(wrappingKey, wrapNonce, wrapped);
                if (key.length != 32) {
                    return null;
                }
            } else {
                if (channel == null || channel.isEmpty()) {
                    return null;
                }
                key = dmKey(channel);
            }
            byte[] plain = gcmDecrypt(key, nonce, ciphertext);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }
}
