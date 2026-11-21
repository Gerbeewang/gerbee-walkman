package com.yearring.music;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Stores the server credentials.
 *
 * <p>The secret is encrypted with an Android Keystore AES key. Encryption failures are never
 * written back as an empty value: doing so would silently destroy the only copy of the password
 * (and the Keystore key is not backed up, so a restored backup would otherwise look "empty" too).
 */
public final class CredentialStore {
    private static final String PREFS = "year_ring_settings";
    private static final String KEY_ALIAS = "year_ring_credentials";
    private static final int GCM_TAG_BITS = 128;

    private final SharedPreferences prefs;

    public CredentialStore(Context context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Returns true when the credentials were persisted. */
    public boolean save(ServerConfig config) {
        String encrypted;
        try {
            encrypted = encrypt(config.secret);
        } catch (Exception error) {
            // Keep the previous ciphertext: a failed encryption must not erase a working login.
            return false;
        }
        prefs.edit()
                .putString("base_url", config.baseUrl)
                .putString("username", config.username)
                .putString("secret", encrypted)
                .putBoolean("api_key", config.apiKey)
                .apply();
        return true;
    }

    public ServerConfig load() {
        return new ServerConfig(
                prefs.getString("base_url", ""),
                prefs.getString("username", ""),
                decrypt(prefs.getString("secret", "")),
                prefs.getBoolean("api_key", false)
        );
    }

    public void clear() {
        prefs.edit().clear().apply();
    }

    private String encrypt(String plainText) throws Exception {
        if (plainText == null || plainText.isEmpty()) return "";
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
        byte[] encrypted = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(cipher.getIV())
                + "."
                + Base64.getEncoder().encodeToString(encrypted);
    }

    private String decrypt(String encoded) {
        if (encoded == null || !encoded.contains(".")) return "";
        try {
            String[] parts = encoded.split("\\.", 2);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    getOrCreateKey(),
                    new GCMParameterSpec(GCM_TAG_BITS, Base64.getDecoder().decode(parts[0]))
            );
            byte[] clear = cipher.doFinal(Base64.getDecoder().decode(parts[1]));
            return new String(clear, StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            // A key lost during a backup/restore cannot be recovered; ask the user to log in again.
            return "";
        }
    }

    private SecretKey getOrCreateKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        if (keyStore.containsAlias(KEY_ALIAS)) {
            return ((KeyStore.SecretKeyEntry) keyStore.getEntry(KEY_ALIAS, null)).getSecretKey();
        }
        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }
}
