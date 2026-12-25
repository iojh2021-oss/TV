package io.github.iojh2021.tvguide;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Encrypts private data (your links and playlists) with AES-256-GCM. The key is made and kept by the
 * Android Keystore. 256-bit symmetric encryption is considered resistant to quantum attacks.
 */
final class Vault {
    private static final String ALIAS = "tvguide.vault";
    private static final byte[] MAGIC = {'T', 'V', 'E', '1'};
    private static final int IV = 12;

    static boolean sealed(byte[] data) {
        return data.length > MAGIC.length + IV && Arrays.equals(MAGIC, Arrays.copyOf(data, MAGIC.length));
    }

    static synchronized byte[] seal(byte[] plain) throws IOException {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = c.getIV(), body = c.doFinal(plain);
            byte[] out = Arrays.copyOf(MAGIC, MAGIC.length + iv.length + body.length);
            System.arraycopy(iv, 0, out, MAGIC.length, iv.length);
            System.arraycopy(body, 0, out, MAGIC.length + iv.length, body.length);
            return out;
        } catch (GeneralSecurityException e) { throw new IOException("encrypt failed", e); }
    }

    static synchronized byte[] open(byte[] data) throws IOException {
        if (!sealed(data)) throw new IOException("not encrypted");
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, data, MAGIC.length, IV));
            return c.doFinal(data, MAGIC.length + IV, data.length - MAGIC.length - IV);
        } catch (GeneralSecurityException e) { throw new IOException("decrypt failed", e); }
    }

    private static SecretKey key() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey key = (SecretKey) store.getKey(ALIAS, null);
        if (key != null) return key;
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return g.generateKey();
    }
}
