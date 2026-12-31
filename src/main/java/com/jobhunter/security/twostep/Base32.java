package com.jobhunter.security.twostep;

import java.io.ByteArrayOutputStream;
import java.util.Locale;

/**
 * Base32 (RFC 4648), the way authenticator apps write a secret key: only A-Z and 2-7, so a person can type it
 * from the screen ("JBSW Y3DP EHPK 3PXP"). No padding, like in otpauth:// links. Spaces and lower case are
 * accepted when reading.
 */
public final class Base32 {

    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final int BITS_PER_LETTER = 5;
    private static final int LETTER_MASK = 0x1f;

    private Base32() {}

    public static String encode(byte[] bytes) {
        StringBuilder text = new StringBuilder();
        int buffer = 0;
        int bitsInBuffer = 0;
        for (byte value : bytes) {
            buffer = (buffer << Byte.SIZE) | (value & 0xff);
            bitsInBuffer += Byte.SIZE;
            while (bitsInBuffer >= BITS_PER_LETTER) {
                bitsInBuffer -= BITS_PER_LETTER;
                text.append(ALPHABET.charAt((buffer >> bitsInBuffer) & LETTER_MASK));
            }
        }
        if (bitsInBuffer > 0) text.append(ALPHABET.charAt((buffer << (BITS_PER_LETTER - bitsInBuffer)) & LETTER_MASK));
        return text.toString();
    }

    public static byte[] decode(String text) {
        String clean = text.replace(" ", "").replace("=", "").toUpperCase(Locale.ROOT);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int buffer = 0;
        int bitsInBuffer = 0;
        for (char letter : clean.toCharArray()) {
            int value = ALPHABET.indexOf(letter);
            if (value < 0) throw new IllegalArgumentException("Not a Base32 letter: " + letter);
            buffer = (buffer << BITS_PER_LETTER) | value;
            bitsInBuffer += BITS_PER_LETTER;
            if (bitsInBuffer >= Byte.SIZE) {
                bitsInBuffer -= Byte.SIZE;
                bytes.write((buffer >> bitsInBuffer) & 0xff);
            }
        }
        return bytes.toByteArray();
    }

    /** "JBSWY3DPEHPK3PXP" as "JBSW Y3DP EHPK 3PXP": easier to read out and type. */
    public static String grouped(String key) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < key.length(); i++) {
            if (i > 0 && i % 4 == 0) text.append(' ');
            text.append(key.charAt(i));
        }
        return text.toString();
    }
}
