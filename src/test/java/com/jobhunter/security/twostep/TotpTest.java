package com.jobhunter.security.twostep;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import org.junit.jupiter.api.Test;

/** The 2-step codes must be the ones every authenticator app makes: the RFC 6238 test values prove it. */
class TotpTest {

    /** The secret of RFC 6238 appendix B (SHA-1): the ASCII text "12345678901234567890". */
    private static final byte[] RFC_SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    private static long stepOf(long epochSecond) {
        return Totp.stepAt(Instant.ofEpochSecond(epochSecond));
    }

    @Test
    void theCodesAreTheTestValuesOfRfc6238() {
        // RFC 6238 appendix B, SHA-1, 8 digits: time in seconds -> code
        assertThat(Totp.code(RFC_SECRET, stepOf(59), 8)).isEqualTo("94287082");
        assertThat(Totp.code(RFC_SECRET, stepOf(1111111109L), 8)).isEqualTo("07081804");
        assertThat(Totp.code(RFC_SECRET, stepOf(1111111111L), 8)).isEqualTo("14050471");
        assertThat(Totp.code(RFC_SECRET, stepOf(1234567890L), 8)).isEqualTo("89005924");
        assertThat(Totp.code(RFC_SECRET, stepOf(2000000000L), 8)).isEqualTo("69279037");
        assertThat(Totp.code(RFC_SECRET, stepOf(20000000000L), 8)).isEqualTo("65353130");
    }

    @Test
    void theAppsSixDigitCodeIsTheLastSixDigitsWithLeadingZeros() {
        assertThat(Totp.code(RFC_SECRET, stepOf(59))).isEqualTo("287082");
        assertThat(Totp.code(RFC_SECRET, stepOf(1111111109L))).isEqualTo("081804");
    }

    @Test
    void aStepIsThirtySeconds() {
        assertThat(stepOf(0)).isZero();
        assertThat(stepOf(29)).isZero();
        assertThat(stepOf(30)).isEqualTo(1);
    }

    @Test
    void base32IsWrittenAsAuthenticatorAppsExpectIt() {
        // RFC 4648 test vector without padding, and the RFC 6238 secret as apps show it
        assertThat(Base32.encode("foobar".getBytes(StandardCharsets.US_ASCII))).isEqualTo("MZXW6YTBOI");
        assertThat(Base32.encode(RFC_SECRET)).isEqualTo("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
        // People type it with spaces and in lower case
        assertThat(new String(Base32.decode("mzxw 6ytb oi"), StandardCharsets.US_ASCII)).isEqualTo("foobar");
        assertThat(Base32.grouped("GEZDGNBVGY3T")).isEqualTo("GEZD GNBV GY3T");
    }

    @Test
    void theQrCodeIsAPngPictureMadeByTheApp() {
        byte[] png = QrCodes.png(TwoStepService.otpauthLink("priya", "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"));

        assertThat(png).startsWith((byte) 0x89, (byte) 'P', (byte) 'N', (byte) 'G');
        assertThat(TwoStepService.otpauthLink("priya", "KEY"))
                .isEqualTo("otpauth://totp/Job%20Hunter%3Apriya?secret=KEY&issuer=Job%20Hunter&algorithm=SHA1&digits=6&period=30");
    }
}
