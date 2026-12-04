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

    /* encrypts in the format of 1.3.0 or earlier */
    private static String legacyEncrypt(byte[] plainText, String pass, byte[] iv) throws Exception {
        byte[] key = MessageDigest.getInstance("SHA-256").digest(pass.getBytes(StandardCharsets.UTF_8));
        Cipher cipher = Cipher.getInstance("AES_256/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));

        return Base64.getEncoder().encodeToString(cipher.doFinal(plainText));
    }

    @Test
    void roundTrip() throws Exception {
        String encrypted = CryptUtil.encrypt(TOKEN, PASS);

        assertTrue(encrypted.startsWith("v2:"));
        assertArrayEquals(TOKEN, CryptUtil.decrypt(encrypted, PASS, CryptUtil.NO_IV));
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
