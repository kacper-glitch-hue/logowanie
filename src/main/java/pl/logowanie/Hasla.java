package pl.logowanie;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

final class Hasla {
    private static final int ITERACJE = 210_000;

    static String hash(String haslo) {
        byte[] sol = new byte[16];
        new SecureRandom().nextBytes(sol);
        Base64.Encoder b = Base64.getEncoder();
        return b.encodeToString(sol) + ":" + b.encodeToString(pbkdf2(haslo, sol));
    }

    static boolean sprawdz(String haslo, String zapis) {
        String[] cz = zapis.split(":");
        Base64.Decoder b = Base64.getDecoder();
        return MessageDigest.isEqual(pbkdf2(haslo, b.decode(cz[0])), b.decode(cz[1]));
    }

    private static byte[] pbkdf2(String haslo, byte[] sol) {
        try {
            PBEKeySpec spec = new PBEKeySpec(haslo.toCharArray(), sol, ITERACJE, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
