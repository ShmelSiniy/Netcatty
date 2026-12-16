package io.github.shmelsiniy.netcatty.android;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Private encrypted storage for data imported from the desktop sync file. */
final class SyncedDataStore {
    private final String keyAlias;
    private static final byte[] MAGIC = { 'N', 'C', 'S', 1 };
    private static final int IV_BYTES = 12;
    private static final int TAG_BYTES = 16;
    private static final int MAX_PLAINTEXT = 4 * 1024 * 1024;
    private static final int MAX_FILE = MAGIC.length + IV_BYTES + MAX_PLAINTEXT + TAG_BYTES;
    // AndroidKeyStore and AtomicFile are shared by all instances for this app.
    private static final Object LOCK = new Object();
    private final AtomicFile file;

    SyncedDataStore(Context context) {
        this(context, "synced-data.bin", "netcatty.synced-data.v1");
    }

    static SyncedDataStore forGitHub(Context context) {
        return new SyncedDataStore(context, "github-auth.bin", "netcatty.github-auth.v1");
    }

    static SyncedDataStore forAi(Context context) {
        return new SyncedDataStore(context, "ai-provider.bin", "netcatty.ai-provider.v1");
    }

    private SyncedDataStore(Context context, String filename, String keyAlias) {
        this.keyAlias = keyAlias;
        file = new AtomicFile(new File(context.getFilesDir(), filename));
    }

    JSONObject load() {
        synchronized (LOCK) {
            try {
                byte[] encoded;
                try (FileInputStream input = file.openRead(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[8192];
                    int count;
                    int total = 0;
                    while ((count = input.read(buffer)) != -1) {
                        total += count;
                        if (total > MAX_FILE) return new JSONObject();
                        bytes.write(buffer, 0, count);
                    }
                    encoded = bytes.toByteArray();
                }
                if (encoded.length < MAGIC.length + IV_BYTES + TAG_BYTES) return new JSONObject();
                for (int i = 0; i < MAGIC.length; i++) if (encoded[i] != MAGIC[i]) return new JSONObject();
                SecretKey key = existingKey();
                if (key == null) return new JSONObject();
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, encoded, MAGIC.length, IV_BYTES));
                cipher.updateAAD(MAGIC);
                byte[] plaintext = cipher.doFinal(encoded, MAGIC.length + IV_BYTES,
                        encoded.length - MAGIC.length - IV_BYTES);
                try {
                    return new JSONObject(new String(plaintext, StandardCharsets.UTF_8));
                } finally {
                    java.util.Arrays.fill(plaintext, (byte) 0);
                }
            } catch (IOException | GeneralSecurityException | JSONException | RuntimeException failure) {
                return new JSONObject();
            }
        }
    }

    void save(JSONObject data) throws GeneralSecurityException, IOException {
        synchronized (LOCK) {
            byte[] plaintext = data.toString().getBytes(StandardCharsets.UTF_8);
            if (plaintext.length > MAX_PLAINTEXT) throw new IOException("Sync data exceeds size limit");
            SecretKey key = existingKey();
            if (key == null) {
                KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
                generator.init(new KeyGenParameterSpec.Builder(keyAlias,
                        KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256).build());
                key = generator.generateKey();
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] iv = cipher.getIV();
            if (iv == null || iv.length != IV_BYTES) throw new GeneralSecurityException("Unexpected GCM IV length");
            cipher.updateAAD(MAGIC);
            byte[] ciphertext = cipher.doFinal(plaintext);
            FileOutputStream output = null;
            try {
                output = file.startWrite();
                output.write(MAGIC);
                output.write(iv);
                output.write(ciphertext);
                file.finishWrite(output);
                output = null;
            } catch (IOException | RuntimeException failure) {
                if (output != null) file.failWrite(output);
                throw failure;
            }
        }
    }

    private SecretKey existingKey() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        java.security.Key key = store.getKey(keyAlias, null);
        if (key == null) return null;
        if (!(key instanceof SecretKey)) throw new GeneralSecurityException("Invalid sync storage key");
        return (SecretKey) key;
    }
}
