package com.openmind.harness;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Seeds v0.1.0-alpha.1-format data into the installed app, as the old app
 * would have written it. Used by the CI migration flow: the workflow
 * installs the old v0.1.0-alpha.1 APK, runs ONLY this test against it,
 * then installs the new build over it (data preserved) and the normal
 * suite's MigrationTest verifies the seeded credentials + history
 * survived the upgrade.
 *
 * This test deliberately does NOT reference MainActivity: it runs against
 * the OLD app APK (Java Views), whose MainActivity has a different API.
 * It writes the data using only framework APIs, duplicating the app's
 * storage contract exactly: SharedPreferences "omh", keys with NO dot
 * ("openaiurl", "openaimodel", "openaikey", ...), Keystore alias
 * "omh-key" (AES/GCM), history as a JSONArray of {role, content}.
 *
 * The seeded values are distinctive ("migration-model",
 * "migration seed message") so the verification test can tell seeded
 * data apart from anything the new build wrote itself. This test is
 * idempotent (same values every run) and is EXCLUDED from the normal
 * suite run (workflow passes notClass) so it cannot re-seed data after
 * the upgrade and mask a real migration failure.
 */
@RunWith(AndroidJUnit4.class)
public class MigrationSeedTest {

    static final String MOCK_URL = "http://localhost:18080";
    static final String MOCK_KEY = "omh-test-mock-key";
    static final String SEED_MODEL = "migration-model";
    static final String SEED_USER_TEXT = "migration seed message";
    static final String SEED_ASSISTANT_TEXT = "migration seed reply";

    private SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (!ks.containsAlias("omh-key")) {
            KeyGenerator kg = KeyGenerator.getInstance("AES", "AndroidKeyStore");
            kg.init(new KeyGenParameterSpec.Builder("omh-key",
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build());
            kg.generateKey();
        }
        return (SecretKey) ks.getKey("omh-key", null);
    }

    private String encrypt(String s) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key());
        return Base64.encodeToString(c.getIV(), Base64.NO_WRAP) + ":"
                + Base64.encodeToString(c.doFinal(s.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }

    @Test
    public void seedOldAppData() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        JSONArray history = new JSONArray();
        history.put(new JSONObject().put("role", "user").put("content", SEED_USER_TEXT));
        history.put(new JSONObject().put("role", "assistant").put("content", SEED_ASSISTANT_TEXT));
        SharedPreferences prefs = ctx.getSharedPreferences("omh", Context.MODE_PRIVATE);
        boolean ok = prefs.edit()
                .putString("openaiurl", MOCK_URL)
                .putString("openaimodel", SEED_MODEL)
                .putString("openaikey", encrypt(MOCK_KEY))
                .putString("history", history.toString())
                .putInt("selected", 0)
                .commit();
        if (!ok) throw new AssertionError("Failed to commit seed data");
    }
}
