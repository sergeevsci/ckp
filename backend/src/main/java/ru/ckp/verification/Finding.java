package ru.ckp.verification;

import java.time.Instant;

public record Finding(String ruleId, String objectId, String status, String severity, String source,
                      String explanation, String recommendation, Instant checkedAt) {
    public static Finding of(String rule,String object,String status,String source,String explanation,Instant now) {
        return new Finding(rule,object,status,"HOLD".equals(status)?"BLOCKER":"INCOMPLETE".equals(status)?"WARNING":"INFO",source,
                explanation,"HOLD".equals(status)?"Исправьте данные и повторите проверку":
                "INCOMPLETE".equals(status)?"Предоставьте недостающие данные или доступ к источнику":"Дополнительных действий по этому правилу не требуется",now);
    }
}
