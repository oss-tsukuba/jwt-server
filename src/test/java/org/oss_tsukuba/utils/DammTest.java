package org.oss_tsukuba.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DammTest {

    private static final String BASE32 = "2345679abcdefghijkmnopqrstuvwxyz";

    private final Damm damm = new Damm();

    private String passphrase() {
        String key = damm.getPassphrase();

        return key + damm.damm32Encode(key.toCharArray());
    }

    @Test
    void generatedPassphraseIsValid() {
        for (int n = 0; n < 100; n++) {
            char[] code = passphrase().toCharArray();

            assertEquals(32, code.length);
            assertTrue(damm.isValidLength(code));
            assertTrue(damm.isValidChar(code));
            assertTrue(damm.damm32Check(code));
        }
    }

    /*
     * The passphrases issued so far must stay valid, and jwt-agent checks
     * them in the same way.  The check characters must not change.
     */
    @Test
    void knownCheckCharacters() {
        assertEquals('t', damm.damm32Encode("2345679abcdefghijkmnopqrstuvwxy".toCharArray()));
        assertEquals('q', damm.damm32Encode("zyxwvutsrqponmkjihgfedcba976543".toCharArray()));
        assertEquals('2', damm.damm32Encode("2222222222222222222222222222222".toCharArray()));

        assertTrue(damm.damm32Check("2345679abcdefghijkmnopqrstuvwxyt".toCharArray()));
        assertFalse(damm.damm32Check("2345679abcdefghijkmnopqrstuvwxy2".toCharArray()));
    }

    @Test
    void passphrasesAreDifferent() {
        assertNotEquals(damm.getPassphrase(), damm.getPassphrase());
    }

    @Test
    void singleCharacterErrorIsDetected() {
        String passphrase = passphrase();

        for (int i = 0; i < passphrase.length(); i++) {
            for (char c : BASE32.toCharArray()) {
                if (c == passphrase.charAt(i)) {
                    continue;
                }
                char[] code = passphrase.toCharArray();
                code[i] = c;

                assertFalse(damm.damm32Check(code), "position " + i + " changed to " + c);
            }
        }
    }

    @Test
    void adjacentTranspositionIsDetected() {
        for (int n = 0; n < 100; n++) {
            String passphrase = passphrase();

            for (int i = 0; i + 1 < passphrase.length(); i++) {
                char[] code = passphrase.toCharArray();
                if (code[i] == code[i + 1]) {
                    continue;
                }
                char c = code[i];
                code[i] = code[i + 1];
                code[i + 1] = c;

                assertFalse(damm.damm32Check(code), "positions " + i + " and " + (i + 1) + " transposed");
            }
        }
    }

    @Test
    void invalidLength() {
        String passphrase = passphrase();

        assertFalse(damm.isValidLength(passphrase.substring(1).toCharArray()));
        assertFalse(damm.isValidLength((passphrase + "2").toCharArray()));
        assertFalse(damm.isValidLength(new char[0]));
    }

    @Test
    void invalidCharacter() {
        // 0, 1, 8 and l are not used, and upper case letters are not accepted
        for (char c : "018lA-".toCharArray()) {
            char[] code = passphrase().toCharArray();
            code[5] = c;

            assertFalse(damm.isValidChar(code), "character " + c);
            assertFalse(damm.damm32Check(code), "character " + c);
        }
    }
}
