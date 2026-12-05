package org.oss_tsukuba.utils;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;

class CryptUtilTest {

    private static final String PASS = "2345679abcdefghijkmnopqrstuvwxy";

    private static final byte[] TOKEN = "eyJhbGciOiJSUzI1NiJ9.payload.signature".getBytes(StandardCharsets.UTF_8);

    private static byte[] aesGcm(byte[] plainText, String pass, byte[] iv) throws Exception {
        byte[] key = MessageDigest.getInstance("SHA-256").digest(pass.getBytes(StandardCharsets.UTF_8));
        Cipher cipher = Cipher.getInstance("AES_256/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));

        return cipher.doFinal(plainText);
    }

    /* encrypts in the format of 1.3.0 or earlier */
    private static String legacyEncrypt(byte[] plainText, String pass, byte[] iv) throws Exception {
        return Base64.getEncoder().encodeToString(aesGcm(plainText, pass, iv));
    }

    @Test
    void roundTrip() throws Exception {
        String encrypted = CryptUtil.encrypt(TOKEN, PASS);

        assertTrue(encrypted.startsWith("v2:"));
        assertArrayEquals(TOKEN, CryptUtil.decrypt(encrypted, PASS, CryptUtil.NO_IV));
    }

    /*
     * The stored tokens must stay readable.  The value is built here
     * without CryptUtil: "v2:" + Base64(IV || ciphertext || tag), with the
     * key SHA-256(passphrase).
     */
    @Test
    void currentFormat() throws Exception {
        byte[] iv = new byte[12];
        for (int i = 0; i < iv.length; i++) {
            iv[i] = (byte) (0xa0 + i);
        }
        byte[] cipherText = aesGcm(TOKEN, PASS, iv);
        byte[] data = new byte[iv.length + cipherText.length];
        System.arraycopy(iv, 0, data, 0, iv.length);
        System.arraycopy(cipherText, 0, data, iv.length, cipherText.length);

        assertArrayEquals(TOKEN,
                CryptUtil.decrypt("v2:" + Base64.getEncoder().encodeToString(data), PASS, CryptUtil.NO_IV));
    }

    @Test
    void ivIsGeneratedForEachEncryption() throws Exception {
        assertNotEquals(CryptUtil.encrypt(TOKEN, PASS), CryptUtil.encrypt(TOKEN, PASS));
    }

    @Test
    void emptyPlainText() throws Exception {
        assertEquals(0, CryptUtil.decrypt(CryptUtil.encrypt(new byte[0], PASS), PASS, CryptUtil.NO_IV).length);
    }

    @Test
    void wrongPassphrase() throws Exception {
        String encrypted = CryptUtil.encrypt(TOKEN, PASS);

        assertThrows(AEADBadTagException.class,
                () -> CryptUtil.decrypt(encrypted, "z" + PASS.substring(1), CryptUtil.NO_IV));
    }

    @Test
    void modifiedValue() throws Exception {
        byte[] data = Base64.getDecoder().decode(CryptUtil.encrypt(TOKEN, PASS).substring(3));
        data[data.length - 1] ^= 1;
        String modified = "v2:" + Base64.getEncoder().encodeToString(data);

        assertThrows(AEADBadTagException.class, () -> CryptUtil.decrypt(modified, PASS, CryptUtil.NO_IV));
    }

    @Test
    void truncatedValue() {
        String truncated = "v2:" + Base64.getEncoder().encodeToString(new byte[27]);

        assertThrows(IllegalArgumentException.class, () -> CryptUtil.decrypt(truncated, PASS, CryptUtil.NO_IV));
    }

    @Test
    void legacyFormat() throws Exception {
        byte[] iv = new byte[12];
        for (int i = 0; i < iv.length; i++) {
            iv[i] = (byte) i;
        }
        String encrypted = legacyEncrypt(TOKEN, PASS, iv);

        assertArrayEquals(TOKEN, CryptUtil.decrypt(encrypted, PASS, Base64.getEncoder().encodeToString(iv)));
    }

    @Test
    void legacyFormatWithInvalidIv() throws Exception {
        String encrypted = legacyEncrypt(TOKEN, PASS, new byte[12]);

        assertThrows(IllegalArgumentException.class, () -> CryptUtil.decrypt(encrypted, PASS, CryptUtil.NO_IV));
    }
}
