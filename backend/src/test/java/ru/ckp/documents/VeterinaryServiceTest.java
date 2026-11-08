package ru.ckp.documents;

import org.junit.jupiter.api.Test;
import ru.ckp.integration.mercury.MercuryGateway;
import ru.ckp.integration.mercury.MockMercuryGateway;
import ru.ckp.shared.ApiException;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static ru.ckp.documents.VeterinaryRulesTest.*;

class VeterinaryServiceTest {
    @Test void repeatedNumberForDifferentSkuOrBatchIsAllowedButDuplicateLineIsRejected() {
        var first=input("D","SKU","BATCH",null);
        assertDoesNotThrow(() -> VeterinaryService.validateImport(new VeterinaryService.ImportInput(List.of(first,input("D","OTHER","BATCH",null),input("D","SKU","SECOND",null)))));
        assertThrows(ApiException.class,() -> VeterinaryService.validateImport(new VeterinaryService.ImportInput(List.of(first,first))));
        var alteredQuantity=new VeterinaryService.DocumentInput("D","BATCH","SKU",BigDecimal.ONE,"kg",PRODUCTION,EXPIRY,"Sender","Recipient","Site1","Site2","ACTIVE");
        assertThrows(ApiException.class,() -> VeterinaryService.validateImport(new VeterinaryService.ImportInput(List.of(first,alteredQuantity))));
    }
    @Test void conflictingHeaderOnDifferentLinesOfSameDocumentIsRejected() {
        var second=new VeterinaryService.DocumentInput("D","SECOND","SKU",BigDecimal.TEN,"kg",PRODUCTION,EXPIRY,"Different","Recipient","Site1","Site2","ACTIVE");
        assertThrows(ApiException.class,() -> VeterinaryService.validateImport(new VeterinaryService.ImportInput(List.of(input("D","SKU","BATCH",null),second))));
    }
    @Test void importCannotClaimAnAuthoritativeSource() {
        for (String source : List.of("MERCURY","LIVE","MOCK",""))
            assertThrows(ApiException.class,() -> VeterinaryService.validateImport(new VeterinaryService.ImportInput(List.of(input("D","SKU","BATCH",source)))));
        assertDoesNotThrow(() -> VeterinaryService.validateImport(new VeterinaryService.ImportInput(List.of(input("D","SKU","BATCH",VeterinaryService.SOURCE)))));
    }
    @Test void mockAuthorityNeverYieldsReadiness() {
        var gateway=new MockMercuryGateway();
        var service=spy(new VeterinaryService(null,null,null,gateway));
        UUID org=UUID.randomUUID(); var shipment=shipment(List.of(LINE));
        doReturn(List.of(doc("D","SKU","BATCH","10","kg",PRODUCTION,EXPIRY))).when(service).list(org,shipment.id());
        var findings=service.evaluate(org,shipment,List.of(product("SKU","kg",true)),NOW);
        assertEquals("INCOMPLETE",rule(findings,"VET_AUTHORITY").status());
        assertEquals("MOCK",rule(findings,"VET_AUTHORITY").source());
    }
    @Test void sameHeaderIsCheckedOnceAndEvenPositiveGatewayDoesNotPromoteImportedData() {
        var gateway=mock(MercuryGateway.class);
        UUID org=UUID.randomUUID();
        when(gateway.check(org,"D",NOW)).thenReturn(new MercuryGateway.Result("ACTIVE","MOCK","Test result",NOW));
        var second=line("OTHER","SECOND","2","pcs",PRODUCTION,EXPIRY);
        var shipment=shipment(List.of(LINE,second));
        var service=spy(new VeterinaryService(null,null,null,gateway));
        doReturn(List.of(doc("D","SKU","BATCH","10","kg",PRODUCTION,EXPIRY),doc("D","OTHER","SECOND","2","pcs",PRODUCTION,EXPIRY)))
                .when(service).list(org,shipment.id());
        var findings=service.evaluate(org,shipment,List.of(product("SKU","kg",true),product("OTHER","pcs",true)),NOW);
        assertEquals("INCOMPLETE",rule(findings,"VET_AUTHORITY").status());
        verify(gateway,times(1)).check(org,"D",NOW);
    }
    @Test void nonRequiredDocumentsDoNotInvokeAuthority() {
        var gateway=mock(MercuryGateway.class);
        UUID org=UUID.randomUUID(); var shipment=shipment(List.of(LINE));
        var service=spy(new VeterinaryService(null,null,null,gateway));
        doReturn(List.of(doc("D","SKU","BATCH","10","kg",PRODUCTION,EXPIRY))).when(service).list(org,shipment.id());
        assertEquals("NOT_APPLICABLE",service.evaluate(org,shipment,List.of(product("SKU","kg",false)),NOW).getFirst().status());
        verifyNoInteractions(gateway);
    }
    private static VeterinaryService.DocumentInput input(String number,String sku,String batch,String source) {
        return new VeterinaryService.DocumentInput(number,batch,sku,BigDecimal.TEN,"kg",PRODUCTION,EXPIRY,"Sender","Recipient","Site1","Site2","ACTIVE",source);
    }
}
