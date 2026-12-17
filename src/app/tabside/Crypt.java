package app.tabside;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * One direction of the encrypted connection: XChaCha20-Poly1305 with a running message number.
 * Both sides derive the keys from the pairing code, which itself is never sent.
 */
final class Crypt {
    private final SecretKeySpec key;
    private final Cipher cipher;
    private long n;

    /** Returns {tablet to Mac, Mac to tablet}. */
    static Crypt[] pair(String code, byte[] salt) throws GeneralSecurityException {
        byte[] info = "tabside v1".getBytes(StandardCharsets.US_ASCII);
        byte[] prk = hmac(salt, code.getBytes(StandardCharsets.US_ASCII));
        byte[] one = hmac(prk, info, new byte[] {1});
        byte[] two = hmac(prk, one, info, new byte[] {2});
        return new Crypt[] {new Crypt(one), new Crypt(two)};
    }

    private static byte[] hmac(byte[] key, byte[]... parts) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        for (byte[] p : parts) m.update(p);
        return m.doFinal();
    }

    private Crypt(byte[] k) throws GeneralSecurityException {
        // XChaCha20 is ChaCha20 under a key derived from the first 16 nonce bytes. Ours are always zero,
        // the message number being in the last 8, so that key is worked out once and the system's
        // fast ChaCha20-Poly1305 does the rest.
        key = new SecretKeySpec(hchacha(k), "ChaCha20");
        Cipher c;
        try {
            c = Cipher.getInstance("ChaCha20/Poly1305/NoPadding");      // the name Android uses
        } catch (GeneralSecurityException e) {
            c = Cipher.getInstance("ChaCha20-Poly1305");
        }
        cipher = c;
    }

    private void next(int mode) throws GeneralSecurityException {
        byte[] nonce = new byte[12];
        for (int i = 0; i < 8; i++) nonce[4 + i] = (byte) (n >>> (8 * i));
        n++;
        cipher.init(mode, key, new IvParameterSpec(nonce));
    }

    byte[] seal(byte[] plain) throws GeneralSecurityException {
        next(Cipher.ENCRYPT_MODE);
        return cipher.doFinal(plain);
    }

    byte[] open(byte[] b, int off, int len) throws GeneralSecurityException {
        next(Cipher.DECRYPT_MODE);
        return cipher.doFinal(b, off, len);
    }

    private static byte[] hchacha(byte[] k) {
        int[] x = new int[16];
        x[0] = 0x61707865; x[1] = 0x3320646e; x[2] = 0x79622d32; x[3] = 0x6b206574;
        for (int i = 0; i < 8; i++)
            x[4 + i] = (k[4 * i] & 255) | (k[4 * i + 1] & 255) << 8 | (k[4 * i + 2] & 255) << 16 | (k[4 * i + 3] & 255) << 24;
        for (int i = 0; i < 10; i++) {
            quarter(x, 0, 4, 8, 12); quarter(x, 1, 5, 9, 13); quarter(x, 2, 6, 10, 14); quarter(x, 3, 7, 11, 15);
            quarter(x, 0, 5, 10, 15); quarter(x, 1, 6, 11, 12); quarter(x, 2, 7, 8, 13); quarter(x, 3, 4, 9, 14);
        }
        byte[] out = new byte[32];
        for (int i = 0; i < 8; i++) {
            int v = x[i < 4 ? i : 8 + i];
            for (int j = 0; j < 4; j++) out[4 * i + j] = (byte) (v >>> (8 * j));
        }
        return out;
    }

    private static void quarter(int[] x, int a, int b, int c, int d) {
        x[a] += x[b]; x[d] = Integer.rotateLeft(x[d] ^ x[a], 16);
        x[c] += x[d]; x[b] = Integer.rotateLeft(x[b] ^ x[c], 12);
        x[a] += x[b]; x[d] = Integer.rotateLeft(x[d] ^ x[a], 8);
        x[c] += x[d]; x[b] = Integer.rotateLeft(x[b] ^ x[c], 7);
    }
}
