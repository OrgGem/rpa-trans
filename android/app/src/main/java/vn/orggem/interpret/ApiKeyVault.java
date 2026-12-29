package vn.orggem.interpret;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Only the sealed API key lives on disk. Keep Keystore operations off the UI thread. */
class ApiKeyVault {
    private static final String PROVIDER = "AndroidKeyStore";
    private static final String ALIAS = "vn.orggem.interpret.openai.v1";
    private static final String CIPHER = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12, TAG_BYTES = 16, MAX_BYTES = 4096;
    // Activity recreation can temporarily leave two background workers alive.
    private static final Object LOCK = new Object();
    private final Path file, pending;

    ApiKeyVault(Context context) {
        Path directory = context.getNoBackupFilesDir().toPath();
        file = directory.resolve("openai-v1.gcm");
        pending = directory.resolve("openai-v1.tmp");
    }

    boolean hasSavedKey() {
        return Files.isRegularFile(file);
    }

    void save(String apiKey) throws IOException, GeneralSecurityException {
        if (!apiKey.startsWith("sk-") || apiKey.length() <= 3 || apiKey.length() > MAX_BYTES) {
            throw new InvalidKeyException();
        }
        synchronized (LOCK) {
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.ENCRYPT_MODE, key(true)); // Provider chooses a fresh nonce.
            byte[] iv = cipher.getIV();
            if (iv.length != IV_BYTES) throw new GeneralSecurityException();
            byte[] plain = apiKey.getBytes(StandardCharsets.UTF_8);
            byte[] sealed;
            try {
                if (plain.length > MAX_BYTES) throw new InvalidKeyException();
                sealed = cipher.doFinal(plain);
            } finally {
                Arrays.fill(plain, (byte) 0);
            }
            try {
                try (FileOutputStream out = new FileOutputStream(pending.toFile())) {
                    out.write(iv);
                    out.write(sealed); // Ciphertext followed by the 128-bit tag.
                    out.getFD().sync();
                }
                Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(pending);
            }
        }
    }

    String read() throws IOException, GeneralSecurityException {
        synchronized (LOCK) {
            long size = Files.size(file);
            if (size <= IV_BYTES + TAG_BYTES || size > IV_BYTES + TAG_BYTES + MAX_BYTES) {
                throw new IOException("Invalid credential file");
            }
            byte[] sealed = Files.readAllBytes(file);
            if (sealed.length != size) throw new IOException("Incomplete credential file");
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(TAG_BYTES * 8, sealed, 0, IV_BYTES));
            byte[] plain = cipher.doFinal(sealed, IV_BYTES, sealed.length - IV_BYTES);
            try {
                return new String(plain, StandardCharsets.UTF_8);
            } finally {
                Arrays.fill(plain, (byte) 0);
            }
        }
    }

    void clear() throws IOException, GeneralSecurityException {
        synchronized (LOCK) {
            deleteKey();
            Files.deleteIfExists(pending);
            Files.deleteIfExists(file);
        }
    }

    private KeyStore store() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance(PROVIDER);
        store.load(null);
        return store;
    }

    SecretKey key(boolean create) throws GeneralSecurityException, IOException {
        SecretKey key = (SecretKey) store().getKey(ALIAS, null);
        if (key != null) return key;
        if (!create) throw new InvalidKeyException();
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

    void deleteKey() throws GeneralSecurityException, IOException {
        KeyStore store = store();
        if (store.containsAlias(ALIAS)) store.deleteEntry(ALIAS);
    }
}
