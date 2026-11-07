package ru.ckp.marking;

import java.util.Set;

/** Narrow, explicit GS1 AI 01/21 parser. Original payload is never modified in storage. */
public final class Gs1 {
    private Gs1() {}
    public record Parsed(String identity, String gtin, String serial, String error) { public boolean valid() { return error == null; } }
    public static boolean validCheckDigit(String value) {
        if (value == null || !value.matches("[0-9]+") || !Set.of(8,12,13,14,18).contains(value.length())) return false;
        int sum=0;
        for (int i=value.length()-2, weight=3;i>=0;i--,weight=4-weight) sum+=(value.charAt(i)-'0')*weight;
        return (10-sum%10)%10 == value.charAt(value.length()-1)-'0';
    }
    public static boolean validGtin(String value) { return value != null && value.matches("[0-9]{14}") && validCheckDigit(value); }
    public static Parsed parse(String raw) {
        if (raw == null || raw.isEmpty()) return error("Пустой код");
        // HID suffix is removed only in the working copy; GS (ASCII 29) is significant.
        String code=raw.replaceFirst("[\\r\\n]+$", "");
        if (code.startsWith("]d2")) code=code.substring(3);
        if (code.startsWith("(01)")) {
            if (code.length()<22 || !code.substring(18).startsWith("(21)")) return error("Ожидаются AI 01 и 21");
            String gtin=code.substring(4,18);
            String tail=code.substring(22);
            int boundary=tail.indexOf('(');
            int gs=tail.indexOf('\u001d');
            if (gs>=0 && (boundary<0 || gs<boundary)) boundary=gs;
            return parsed(gtin,boundary<0 ? tail : tail.substring(0,boundary));
        }
        if (code.length()<19 || !code.startsWith("01") || !code.substring(16,18).equals("21")) return error("Не поддерживается структура: нужны AI 01 и 21");
        String tail=code.substring(18);
        int separator=tail.indexOf('\u001d');
        // No guessing where a variable-length serial ends without an actual separator.
        return parsed(code.substring(2,16),separator<0 ? tail : tail.substring(0,separator));
    }
    private static Parsed parsed(String gtin, String serial) {
        if (!validGtin(gtin)) return error("Некорректный GTIN или контрольная цифра");
        if (serial.isEmpty() || serial.length()>20 || serial.chars().anyMatch(c -> c < 33 || c > 126)) return error("Некорректный серийный номер или отсутствует GS-разделитель");
        return new Parsed("01"+gtin+"21"+serial,gtin,serial,null);
    }
    private static Parsed error(String message) { return new Parsed(null,null,null,message); }
}
