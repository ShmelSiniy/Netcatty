package io.github.shmelsiniy.netcatty.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import com.jcraft.jsch.JSch;
import com.jcraft.jsch.KeyPair;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Separate encrypted label and key records let the list load without opening any private keys. */
final class SshKeyStore {
    private static final String PROVIDER = "AndroidKeyStore";
    private static final String ALIAS = "netcatty.ssh-keychain.v1";
    private static final int LIMIT = 65536;
    private static final String LABEL = "label.";
    private static final String KEY = "key.";
    private final SharedPreferences records;

    static final class Entry {
        final String id;
        final String label;
        final String type;

        Entry(String id, String label, String type) {
            this.id = id;
            this.label = label;
            this.type = type;
        }
    }

    SshKeyStore(Context context) {
        records = context.getSharedPreferences(ALIAS, Context.MODE_PRIVATE);
    }

    List<Entry> list() throws GeneralSecurityException, IOException {
        List<Entry> entries = new ArrayList<>();
        SecretKey key = null;
        for (String name : records.getAll().keySet()) {
            if (!name.startsWith(LABEL)) continue;
            if (key == null) key = master(false);
            String[] fields = new String(open(key, name), StandardCharsets.UTF_8).split("\\n", 2);
            entries.add(new Entry(name.substring(LABEL.length()), fields[0], fields[1]));
        }
        entries.sort((a, b) -> a.label.compareToIgnoreCase(b.label));
        return entries;
    }

    void add(String label, InputStream input) throws Exception {
        byte[] buffer = new byte[LIMIT + 1];
        byte[] privateKey = null;
        try {
            int length = 0;
            while (length < buffer.length) {
                int count = input.read(buffer, length, buffer.length - length);
                if (count < 0) break;
                length += count;
            }
            if (length == 0 || length > LIMIT || buffer[0] != '-') throw new IOException();
            privateKey = Arrays.copyOf(buffer, length);
            String type = inspect(privateKey);
            String id = UUID.randomUUID().toString();
            byte[] metadata = (label + "\n" + type).getBytes(StandardCharsets.UTF_8);
            SecretKey key = master(true);
            if (!records.edit().putString(LABEL + id, seal(key, LABEL + id, metadata))
                    .putString(KEY + id, seal(key, KEY + id, privateKey)).commit()) throw new IOException();
        } finally {
            Arrays.fill(buffer, (byte) 0);
            if (privateKey != null) Arrays.fill(privateKey, (byte) 0);
        }
    }

    private static String inspect(byte[] privateKey) throws Exception {
        byte[] copy = privateKey.clone();
        KeyPair pair = null;
        try {
            pair = KeyPair.load(new JSch(), copy, null);
            if (pair == null) throw new IOException();
            if (pair.isEncrypted()) return "Encrypted private key";
            String type = pair.getKeyTypeString();
            if (type == null || type.isEmpty()) throw new IOException();
            return type;
        } finally {
            Arrays.fill(copy, (byte) 0);
            if (pair != null) pair.dispose();
        }
    }

    void remove(String id) throws IOException {
        if (!records.edit().remove(LABEL + id).remove(KEY + id).commit()) throw new IOException();
    }

    SshTerminalSession.KeySource source(String id) {
        return () -> open(master(false), KEY + id);
    }

    private static synchronized SecretKey master(boolean create) throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance(PROVIDER);
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(ALIAS, null);
        if (existing != null) return existing;
        if (!create) throw new GeneralSecurityException();
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER);
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return generator.generateKey();
    }

    private static String seal(SecretKey key, String name, byte[] bytes) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        cipher.updateAAD(name.getBytes(StandardCharsets.UTF_8));
        byte[] iv = cipher.getIV();
        if (iv.length != 12) throw new GeneralSecurityException();
        byte[] ciphertext = cipher.doFinal(bytes);
        return Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + ciphertext.length)
                .put(iv).put(ciphertext).array());
    }

    private byte[] open(SecretKey key, String name) throws GeneralSecurityException {
        String encoded = records.getString(name, null);
        if (encoded == null) throw new GeneralSecurityException();
        byte[] record = Base64.getDecoder().decode(encoded);
        if (record.length < 28) throw new GeneralSecurityException();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, record, 0, 12));
        cipher.updateAAD(name.getBytes(StandardCharsets.UTF_8));
        return cipher.doFinal(record, 12, record.length - 12);
    }
}
