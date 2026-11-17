package ru.ckp.identity;

import ru.ckp.shared.ApiException;
import java.nio.charset.StandardCharsets;

public final class PasswordPolicy {
    private PasswordPolicy() {}

    public static void validate(String password) {
        if (password == null) throw invalid();
        for (int i = 0; i < password.length(); i++) {
            char ch = password.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                if (++i >= password.length() || !Character.isLowSurrogate(password.charAt(i))) throw invalid();
            } else if (Character.isLowSurrogate(ch)) {
                throw invalid();
            }
        }
        if (password.codePointCount(0, password.length()) < 12
                || password.getBytes(StandardCharsets.UTF_8).length > 72) throw invalid();
    }

    private static ApiException invalid() {
        return ApiException.invalid("Пароль должен содержать не менее 12 символов Unicode и не более 72 байт UTF-8");
    }
}
