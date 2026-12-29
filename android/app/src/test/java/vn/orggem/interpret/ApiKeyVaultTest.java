package vn.orggem.interpret;

import static org.junit.Assert.*;

import android.content.Context;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.util.Arrays;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/** Replace only the device Keystore boundary. Exercise real AES-GCM and private files. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class ApiKeyVaultTest {
    private static final String SAMPLE = "sk-test-local-fixture-0123456789";
    private SecretKey storedKey;
    private Context context;
    private ApiKeyVault vault;
    private Path file;

    private ApiKeyVault reopen() {
        return new ApiKeyVault(context) {
            @Override SecretKey key(boolean create) throws GeneralSecurityException {
                if (storedKey == null) {
                    if (!create) throw new InvalidKeyException();
                    KeyGenerator generator = KeyGenerator.getInstance("AES");
                    generator.init(256);
                    storedKey = generator.generateKey();
                }
                return storedKey;
            }

            @Override void deleteKey() {
                storedKey = null;
            }
        };
    }

    @Before public void setup() throws Exception {
        context = RuntimeEnvironment.getApplication();
        file = context.getNoBackupFilesDir().toPath().resolve("openai-v1.gcm");
        vault = reopen();
        vault.clear();
    }

    @Test public void persistsOnlyEncryptedKeyAndUsesFreshNonce() throws Exception {
        assertFalse(vault.hasSavedKey());
        vault.save(SAMPLE);
        assertTrue(reopen().hasSavedKey());
        assertEquals(SAMPLE, reopen().read());
        byte[] first = Files.readAllBytes(file);
        assertFalse(new String(first, StandardCharsets.ISO_8859_1).contains(SAMPLE));
        vault.save(SAMPLE);
        assertFalse(Arrays.equals(first, Files.readAllBytes(file)));
        assertThrows(InvalidKeyException.class, () -> vault.save("ek_ephemeral"));
        assertEquals(SAMPLE, vault.read());
        vault.save("sk-test-new-fixture");
        assertEquals("sk-test-new-fixture", reopen().read());
        assertFalse(Files.exists(file.resolveSibling("openai-v1.tmp")));
    }

    @Test public void damagedOrUnrecoverableFileFailsClosed() throws Exception {
        vault.save(SAMPLE);
        byte[] bytes = Files.readAllBytes(file);
        bytes[bytes.length - 1] ^= 1;
        Files.write(file, bytes);
        assertThrows(GeneralSecurityException.class, vault::read);
        Files.write(file, new byte[]{1});
        assertThrows(IOException.class, vault::read);
        vault.save(SAMPLE);
        storedKey = null;
        assertThrows(InvalidKeyException.class, vault::read);
        assertNull(storedKey);
        vault.save(SAMPLE);
        assertEquals(SAMPLE, reopen().read());
    }

    @Test public void clearDeletesAliasAndBothFiles() throws Exception {
        vault.save(SAMPLE);
        Path temporary = file.resolveSibling("openai-v1.tmp");
        Files.copy(file, temporary);
        vault.clear();
        assertNull(storedKey);
        assertFalse(Files.exists(temporary));
        assertFalse(reopen().hasSavedKey());
        assertThrows(IOException.class, vault::read);
        vault.clear();
    }
}
