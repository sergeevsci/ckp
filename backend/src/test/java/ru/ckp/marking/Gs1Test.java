package ru.ckp.marking;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class Gs1Test {
    @Test void preservesIdentityAcrossCryptoTailsAndScannerPrefix() {
        String identity="010460123456789321DEMO0001";
        assertThat(Gs1.parse("]d2"+identity+"\u001d91ABCD\u001d92signature\r\n").identity()).isEqualTo(identity);
        assertThat(Gs1.parse("(01)04601234567893(21)DEMO0001(91)ABCD").identity()).isEqualTo(identity);
    }
    @ParameterizedTest @ValueSource(strings={"", "010460123456789421DEMO0001", "010460123456789321123456789012345678901", "garbage", "010460123456789321DEMO 01"})
    void rejectsInvalidOrAmbiguousPayload(String raw) { assertThat(Gs1.parse(raw).valid()).isFalse(); }
    @Test void validatesGs1DigitsNotArbitraryStrings() {
        assertThat(Gs1.validCheckDigit("4601234567893")).isTrue();
        assertThat(Gs1.validGtin("04601234567893")).isTrue();
        assertThat(Gs1.validCheckDigit("4601234567894")).isFalse();
        assertThat(Gs1.validCheckDigit("123")).isFalse();
    }
}
