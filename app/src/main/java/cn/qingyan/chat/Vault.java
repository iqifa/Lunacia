package cn.qingyan.chat;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.Key;
import java.security.KeyStore;
import java.security.KeyStoreException;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** One encrypted record per slot. The caller serializes disk operations off the UI thread. */
final class Vault {
    private static final String PROVIDER = "AndroidKeyStore";
    private static final String ALIAS = "cn.qingyan.chat.vault.v1";
    private static final String CIPHER = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;
    private static final int TAG_BYTES = 16;
    private final Path directory;

    Vault(Context context) {
        directory = context.getNoBackupFilesDir().toPath();
    }

    private Path path(String slot) {
        if (slot == null || !slot.matches("[a-z0-9_]{1,40}")) {
            throw new IllegalArgumentException("Invalid storage slot");
        }
        return directory.resolve("vault." + slot);
    }

    private static synchronized SecretKey key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance(PROVIDER);
        store.load(null);
        Key existing = store.getKey(ALIAS, null);
        if (existing instanceof SecretKey) return (SecretKey) existing;
        if (!create || store.containsAlias(ALIAS)) {
            throw new KeyStoreException("Vault key unavailable");
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER);
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }

    String read(String slot) throws Exception {
        Path target = path(slot);
        if (Files.notExists(target)) return "";
        byte[] record;
        try {
            record = Files.readAllBytes(target);
        } catch (NoSuchFileException missing) {
            return "";
        }
        if (record.length < IV_BYTES + TAG_BYTES) throw new IOException("Incomplete record");
        Cipher cipher = Cipher.getInstance(CIPHER);
        cipher.init(Cipher.DECRYPT_MODE, key(false),
                new GCMParameterSpec(TAG_BYTES * 8, record, 0, IV_BYTES));
        cipher.updateAAD(slot.getBytes(StandardCharsets.UTF_8));
        byte[] plaintext = cipher.doFinal(record, IV_BYTES, record.length - IV_BYTES);
        return new String(plaintext, StandardCharsets.UTF_8);
    }

    void write(String slot, String value) throws Exception {
        Path target = path(slot);
        Cipher cipher = Cipher.getInstance(CIPHER);
        // Let Android Keystore generate a fresh IV for every encryption.
        cipher.init(Cipher.ENCRYPT_MODE, key(true));
        cipher.updateAAD(slot.getBytes(StandardCharsets.UTF_8));
        byte[] iv = cipher.getIV();
        if (iv == null || iv.length != IV_BYTES) throw new IOException("Invalid IV");
        byte[] ciphertext = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));

        Path temp = directory.resolve("vault." + slot + ".tmp");
        try {
            try (FileOutputStream out = new FileOutputStream(temp.toFile())) {
                out.write(iv);
                out.write(ciphertext);
                out.getFD().sync();
            }
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    void remove(String slot) throws Exception {
        Path target = path(slot);
        Files.deleteIfExists(directory.resolve("vault." + slot + ".tmp"));
        Files.deleteIfExists(target);
    }
}
