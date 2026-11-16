package com.auto.master.agent;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.net.URI;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Device-local model profiles. Never written to project JSON or exported with projects. */
public final class AgentProfileStore {
    private static final String KEY_ALIAS = "autoflow_agent_profiles_v1";
    private final android.content.SharedPreferences preferences;
    public static final class Profile {
        public String name = "默认模型", baseUrl = "", model = "", apiKey = "";
    }
    public AgentProfileStore(Context context) {
        preferences = context.getSharedPreferences("agent_profiles_v1", Context.MODE_PRIVATE);
    }
    public String[] names() {
        java.util.List<String> names = new java.util.ArrayList<>();
        for (java.util.Map.Entry<String, ?> entry : preferences.getAll().entrySet()) {
            if (entry.getValue() instanceof String) names.add(entry.getKey());
        }
        java.util.Collections.sort(names);
        return names.toArray(new String[0]);
    }
    public static String endpoint(String base) {
        String normalized = base.trim().replaceAll("/+$", "");
        URI uri = URI.create(normalized);
        if ((!"https".equalsIgnoreCase(uri.getScheme()) && !"http".equalsIgnoreCase(uri.getScheme())) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("模型地址必须是无账号、查询参数和片段的 HTTP/HTTPS URL");
        }
        return normalized.endsWith("/chat/completions") ? normalized : normalized + "/chat/completions";
    }
    public void save(Profile profile) throws Exception {
        endpoint(profile.baseUrl);
        if (profile.name.trim().isEmpty() || profile.name.startsWith("consent:")
                || profile.name.startsWith("full_access:") || profile.name.startsWith("continuous:") || profile.model.trim().isEmpty()) {
            throw new IllegalArgumentException("请填写配置名称与 Model Name");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] encrypted = cipher.doFinal(new Gson().toJson(profile).getBytes(StandardCharsets.UTF_8));
        String value = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":"
                + Base64.encodeToString(encrypted, Base64.NO_WRAP);
        if (!preferences.edit().putString(profile.name.trim(), value).commit()) {
            throw new IllegalStateException("模型配置保存失败");
        }
    }
    public Profile load(String name) throws Exception {
        String value = preferences.getString(name, null);
        if (value == null) throw new IllegalArgumentException("本机未配置该模型，请编辑 Agent 节点配置");
        String[] parts = value.split(":", 2);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
        return new Gson().fromJson(new String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)),
                StandardCharsets.UTF_8), Profile.class);
    }
    /** Consent is bound to the local node definition, not a transferable boolean in project JSON. */
    public void authorize(String nodeId, String prompt, String packages, String profile, boolean vision) throws Exception {
        authorize(nodeId, prompt, packages, profile, vision, false);
    }
    public void authorize(String nodeId, String prompt, String packages, String profile, boolean vision,
                          boolean fullAccess) throws Exception {
        String token = consentToken(nodeId, prompt, packages, profile, vision);
        android.content.SharedPreferences.Editor editor = preferences.edit().putBoolean("consent:" + token, true);
        String prefix = "full_access:" + nodeId + ":";
        // Saving a different definition or disabling this option revokes older unattended grants.
        for (String key : preferences.getAll().keySet()) if (key.startsWith(prefix)) editor.remove(key);
        if (fullAccess) editor.putBoolean(prefix + token, true);
        if (!editor.commit()) {
            throw new IllegalStateException("无法保存本机授权");
        }
    }
    public boolean isFullAccessAuthorized(String nodeId, String prompt, String packages, String profile,
                                          boolean vision) throws Exception {
        return preferences.getBoolean("full_access:" + nodeId + ":"
                + consentToken(nodeId, prompt, packages, profile, vision), false);
    }
    public boolean isAuthorized(String nodeId, String prompt, String packages, String profile, boolean vision) throws Exception {
        return preferences.getBoolean("consent:" + consentToken(nodeId, prompt, packages, profile, vision), false);
    }
    public void authorizeContinuous(String nodeId, String definition) throws Exception {
        String prefix = "continuous:" + nodeId + ":";
        android.content.SharedPreferences.Editor editor = preferences.edit();
        for (String stored : preferences.getAll().keySet()) if (stored.startsWith(prefix)) editor.remove(stored);
        if (!editor.putBoolean(prefix + digest(definition), true).commit()) throw new IllegalStateException("持续任务授权保存失败");
    }
    public boolean isContinuousAuthorized(String nodeId, String definition) throws Exception {
        return preferences.getBoolean("continuous:" + nodeId + ":" + digest(definition), false);
    }
    public static String digest(String text) throws Exception {
        byte[] bytes = java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        StringBuilder result = new StringBuilder();
        for (byte b : bytes) result.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return result.toString();
    }
    static String encrypt(String plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        return Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":"
                + Base64.encodeToString(cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }
    static String decrypt(String value) throws Exception {
        String[] parts = value.split(":", 2);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
        return new String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), StandardCharsets.UTF_8);
    }
    private String consentToken(String nodeId, String prompt, String packages, String profile, boolean vision) throws Exception {
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
        String data = new Gson().toJson(new String[]{nodeId, prompt, packages, profile, String.valueOf(vision)});
        return Base64.encodeToString(digest.digest(data.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }
    private static synchronized SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(KEY_ALIAS)) return (SecretKey) store.getKey(KEY_ALIAS, null);
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
}
