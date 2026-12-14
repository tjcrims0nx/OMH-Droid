package com.openmind.harness;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** One explicit long-lived bridge credential slot; no Android backup or preference plaintext. */
final class McpCredentialVault {
    private final AtomicFile file;
    private final String alias;
    McpCredentialVault(Context context) { this(context, "omh-mcp-bearer-v1"); }
    McpCredentialVault(Context context, String alias) {
        this.alias = alias;
        file = new AtomicFile(new File(context.getNoBackupFilesDir(), alias + ".bin"));
    }
    static byte[] scope(URI endpoint) throws Exception {
        String host = endpoint.getHost();
        if (host == null || !"https".equalsIgnoreCase(endpoint.getScheme()) || endpoint.getRawUserInfo() != null
                || endpoint.getRawQuery() != null || endpoint.getRawFragment() != null
                || endpoint.getPort() == 0 || endpoint.getPort() > 65535)
            throw new IllegalArgumentException("Invalid MCP credential scope");
        String lower = host.toLowerCase(java.util.Locale.ROOT);
        if (!lower.contains(".") || lower.endsWith(".localhost") || lower.matches("[0-9.]+"))
            throw new IllegalArgumentException("Remembering credentials requires a named remote HTTPS host");
        return MessageDigest.getInstance("SHA-256").digest(endpoint.toASCIIString().getBytes(StandardCharsets.UTF_8));
    }
    private KeyStore keyStore() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        return store;
    }
    private SecretKey key(boolean create) throws Exception {
        SecretKey existing = (SecretKey) keyStore().getKey(alias, null);
        if (existing != null || !create) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).setKeySize(256).build());
        return generator.generateKey();
    }
    synchronized void save(URI endpoint, String token) throws Exception {
        if (token == null || !token.matches("[A-Za-z0-9._~+/-]{1,2048}={0,2}"))
            throw new IllegalArgumentException("Invalid MCP credential");
        byte[] scope = scope(endpoint);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(true));
        cipher.updateAAD(scope);
        byte[] iv = cipher.getIV();
        if (iv.length != 12) throw new IOException("Unexpected credential format");
        byte[] encrypted = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
        FileOutputStream out = file.startWrite();
        try {
            out.write(1); out.write(scope); out.write(iv); out.write(encrypted);
            file.finishWrite(out);
        } catch (Exception error) { file.failWrite(out); throw error; }
        if (!token.equals(load(endpoint))) throw new IOException("Credential write not verified");
    }
    synchronized String load(URI endpoint) throws Exception {
        byte[] scope = scope(endpoint);
        byte[] data;
        try { data = file.readFully(); } catch (FileNotFoundException empty) { return null; }
        if (data.length < 62 || data.length > 2111 || data[0] != 1) throw new IOException("Invalid credential record");
        if (!MessageDigest.isEqual(scope, Arrays.copyOfRange(data, 1, 33))) return null;
        SecretKey secret = key(false);
        if (secret == null) throw new IOException("Credential key unavailable");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, secret, new GCMParameterSpec(128, data, 33, 12));
        cipher.updateAAD(scope);
        return new String(cipher.doFinal(data, 45, data.length - 45), StandardCharsets.UTF_8);
    }
    synchronized void forget() throws Exception {
        keyStore().deleteEntry(alias);
        file.delete();
    }
}
