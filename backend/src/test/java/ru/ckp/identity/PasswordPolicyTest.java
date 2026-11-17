package ru.ckp.identity;

import org.junit.jupiter.api.Test;
import ru.ckp.shared.ApiException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PasswordPolicyTest {
    @Test
    void acceptsTwelveOrMoreUnicodeCodePointsWithinUtf8ByteLimit() {
        PasswordPolicy.validate("abcdefghijkl");
        PasswordPolicy.validate("пароль-пароль");
        PasswordPolicy.validate("😀".repeat(18)); // 18 code points, exactly 72 UTF-8 bytes.
    }

    @Test
    void rejectsFewerThanTwelveCodePointsAndMoreThanSeventyTwoUtf8Bytes() {
        assertInvalid("😀".repeat(11));
        assertInvalid("😀".repeat(19));
        assertInvalid("a".repeat(73));
    }

    @Test
    void rejectsMalformedSurrogateSequencesWithoutNormalizingInput() {
        assertInvalid("valid-password-\uD800");
        assertInvalid("valid-password-\uDC00");
        // Decomposed e + combining accent counts as two code points (12 total) and is not NFC-normalized.
        PasswordPolicy.validate("a".repeat(10) + "e\u0301");
    }

    private static void assertInvalid(String password) {
        assertThatThrownBy(() -> PasswordPolicy.validate(password))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).code).isEqualTo("INVALID_INPUT"));
    }
}
