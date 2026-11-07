package ru.ckp.integration.mercury;

import org.springframework.stereotype.Component;
import java.time.Instant;
import java.util.UUID;

@Component
public class MockMercuryGateway implements MercuryGateway {
    @Override public Result check(UUID organizationId,String documentNumber,Instant now) {
        return new Result("UNKNOWN","MOCK","Авторитетная проверка Меркурия не подключена; импорт не подтверждает действительность ВСД",now);
    }
}
