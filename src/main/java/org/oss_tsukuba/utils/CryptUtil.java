package org.oss_tsukuba.utils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public class CryptUtil {

    private static final String ALGORITHM = "AES_256/GCM/NoPadding";

    private static final int GCM_IV_LENGTH = 12; // 96bit is commonly used

    private static final int GCM_TAG_BITS = 128;

    /*
     * Format of an encrypted value.
     *
     * current: "v2:" + Base64(IV || ciphertext)
     *   The IV is generated for each encryption.  An IV must not be used
     *   twice with the same key in GCM.
     *
     * legacy (1.3.0 or earlier): Base64(ciphertext)
     *   The IV is stored in the iv column, and shared by the access token
     *   and the refresh token.  This format is only decrypted, and is
     *   replaced by the current format when the value is encrypted again.
     *
     * ':' is not included in the Base64 alphabet, so that the legacy
     * format never starts with the prefix.
     */
    private static final String PREFIX = "v2:";

    /* value of the iv column, which is not used by the current format */
    public static final String NO_IV = "";

    /* SecureRandom is thread-safe */
    private static final SecureRandom random = new SecureRandom();

    private static byte[] getSHA256(String pass) throws NoSuchAlgorithmException {
        /* MessageDigest is not thread-safe.  do not share the instance */
        MessageDigest md = MessageDigest.getInstance("SHA-256");

        return md.digest(pass.getBytes(StandardCharsets.UTF_8));
    }

    private static Cipher getCipher(int mode, String pass, byte[] iv, int offset) throws Exception {
        SecretKeySpec key = new SecretKeySpec(getSHA256(pass), "AES");
        GCMParameterSpec params = new GCMParameterSpec(GCM_TAG_BITS, iv, offset, GCM_IV_LENGTH);
        Cipher cipher = Cipher.getInstance(ALGORITHM);
        cipher.init(mode, key, params);

        return cipher;
    }

    public static String encrypt(byte[] plainText, String pass) throws Exception {
        byte[] iv = new byte[GCM_IV_LENGTH];
        random.nextBytes(iv);

        byte[] cipherText = getCipher(Cipher.ENCRYPT_MODE, pass, iv, 0).doFinal(plainText);

        byte[] data = new byte[iv.length + cipherText.length];
        System.arraycopy(iv, 0, data, 0, iv.length);
        System.arraycopy(cipherText, 0, data, iv.length, cipherText.length);

        return PREFIX + Base64.getEncoder().encodeToString(data);
    }

    /*
     * legacyIv is the value of the iv column, which is used only when
     * the encrypted value is in the legacy format.
     */
    public static byte[] decrypt(String encrypted, String pass, String legacyIv) throws Exception {
        if (encrypted.startsWith(PREFIX)) {
            byte[] data = Base64.getDecoder().decode(encrypted.substring(PREFIX.length()));

            if (data.length < GCM_IV_LENGTH + GCM_TAG_BITS / 8) {
                throw new IllegalArgumentException("encrypted value is too short");
            }

            return getCipher(Cipher.DECRYPT_MODE, pass, data, 0)
                    .doFinal(data, GCM_IV_LENGTH, data.length - GCM_IV_LENGTH);
        }

        byte[] iv = Base64.getDecoder().decode(legacyIv);

        if (iv.length != GCM_IV_LENGTH) {
            throw new IllegalArgumentException("invalid IV length");
        }

        return getCipher(Cipher.DECRYPT_MODE, pass, iv, 0)
                .doFinal(Base64.getDecoder().decode(encrypted));
    }
}
