package ru.ckp.verification;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import org.springframework.stereotype.Service;
import ru.ckp.marking.Gs1;
import ru.ckp.shared.ApiException;
import java.util.*;

/** Address metadata is derived from stable rule/object IDs and the immutable input snapshot, never from error prose. */
@Service
public class ShipmentIssues {
    public record Issue(String ruleId,String objectId,String status,String source,String explanation,String recommendation,
                        Long shipmentRevision,String lineId,String sku,String batchNumber,String productId,String field,
                        String target,Object expected,Object actual) {}
    private final VerificationService verification;
    public ShipmentIssues(VerificationService verification) { this.verification=verification; }

    public List<Issue> list(UUID org,UUID shipmentId,int page,int size,String status,String sku,String batch,String rule) {
        if (page<0 || size<1 || size>100) throw ApiException.invalid("Неверные параметры страницы");
        if (!status.isEmpty() && !Set.of("HOLD","INCOMPLETE").contains(status)) throw ApiException.invalid("Статус: HOLD или INCOMPLETE");
        return verification.latest(org,shipmentId).map(report -> report.results().stream()
                .filter(f -> Set.of("HOLD","INCOMPLETE").contains(f.status()))
                .map(f -> address(f,report.snapshot()))
                .filter(i -> status.isEmpty() || status.equals(i.status()))
                .filter(i -> sku.isEmpty() || sku.equals(i.sku()))
                .filter(i -> batch.isEmpty() || batch.equals(i.batchNumber()))
                .filter(i -> rule.isEmpty() || i.ruleId().contains(rule))
                .skip((long)page*size).limit(size).toList()).orElse(List.of());
    }

    static Issue address(Finding f,JsonNode snapshot) {
        JsonNode line=MissingNode.getInstance(),code=MissingNode.getInstance(),product=MissingNode.getInstance(),updLine=MissingNode.getInstance();
        for (var candidate:snapshot.path("shipment").path("lines")) {
            if (f.objectId().equals(candidate.path("id").asText())) line=candidate;
            for (var c:candidate.path("codes")) if (f.objectId().equals(c.path("id").asText())) { line=candidate; code=c; }
        }
        for (var doc:snapshot.path("updDocuments")) for (var candidate:doc.path("document").path("lines"))
            if (f.objectId().equals("upd:"+doc.path("id").asText()+":line:"+candidate.path("number").asText())) updLine=candidate;
        String sku=text(line,"sku");
        if (sku==null) sku=text(updLine,"sku");
        for (var p:snapshot.path("catalog")) if (Objects.equals(sku,text(p,"sku"))) product=p;
        String target="NONE",field=null,recommendation=f.recommendation();
        Object expected=null,actual=null;
        switch (f.ruleId()) {
            case "CATALOG" -> { target="SHIPMENT"; field="sku"; actual=sku; recommendation="Проверьте SKU строки. Если товар новый, попросите администратора добавить карточку каталога."; }
            case "GTIN_CHECK_DIGIT" -> { target="CATALOG"; field="gtin"; actual=text(product,"gtin"); recommendation="Администратор должен сверить эталонный GTIN и сохранить исправленную версию карточки."; }
            case "PROFILE" -> { target="NONE"; recommendation="Для товарной группы нужен профиль правил. Обратитесь к администратору конфигурации."; }
            case "BATCH_DATES" -> {
                target="SHIPMENT"; field="productionDate";
                expected=Map.of("plannedShipDate",snapshot.path("shipment").path("plannedShipDate"));
                actual=Map.of("productionDate",line.path("productionDate"),"expiryDate",line.path("expiryDate"));
                recommendation="Сверьте даты именно этой партии и плановую дату отгрузки; сохраните исправление новой версией.";
            }
            case "QUANTITY" -> {
                target="SHIPMENT"; field="quantity"; actual=line.path("quantity");
                Set<String> codes=new HashSet<>();
                for (var c:line.path("codes")) { var parsed=Gs1.parse(c.path("raw").asText()); if (parsed.valid()) codes.add(parsed.identity()); }
                expected="PCS".equals(text(line,"unit"))?codes.size():null;
                recommendation="Сверьте количество и состав КМ этой позиции. Для поэкземплярного пересчёта требуется PCS.";
            }
            case "UNIT" -> { target="SHIPMENT"; field="unit"; expected=text(product,"unit"); actual=text(line,"unit"); }
            case "BARCODE_UNIT","BARCODE_GROUP" -> {
                target="SHIPMENT"; field=f.ruleId().equals("BARCODE_UNIT")?"unitBarcode":"groupBarcode"; actual=text(line,field);
                List<String> values=new ArrayList<>();
                for (var b:product.path("barcodes")) if (f.ruleId().endsWith(b.path("kind").asText())) values.add(b.path("value").asText());
                expected=values; recommendation="Сверьте штрихкод позиции с эталоном; исправление самого эталона доступно администратору.";
            }
            case "CODE_FORMAT","DUPLICATE","CODE_GTIN","UPD_SHIPMENT_DUPLICATE" -> {
                target="SHIPMENT"; field="codes"; actual=text(code,"raw");
                if ("CODE_GTIN".equals(f.ruleId())) expected=text(product,"gtin");
                recommendation="Сверьте исходный КМ и SKU позиции. Сохраняйте ведущие нули и разделители GS1.";
            }
            default -> {
                if (f.ruleId().startsWith("CHZ_") || f.ruleId().startsWith("VSD_") || f.ruleId().startsWith("VET_")) {
                    target="EXTERNAL"; recommendation="Сверьте импортированные сведения с первоисточником. ЦКП не меняет государственный статус; при недоступности сервиса повторите проверку позднее.";
                    actual=code.isMissingNode()?null:text(code,"identity");
                } else if (f.ruleId().startsWith("UPD_")) {
                    target="UPD"; field="document"; actual=updLine.isMissingNode()?text(code,"identity"):updLine;
                    recommendation="Сверьте состав локального УПД с поставкой; при ошибке загрузите новую локальную редакцию. Это не исправительный УПД в ЭДО.";
                } else if (f.ruleId().startsWith("AGGREGATION") || f.ruleId().startsWith("AGG_")) {
                    recommendation="Проверьте локальный состав агрегации для этой версии поставки. Состав ГИС МТ здесь не изменяется.";
                } else if ("PHYSICAL_SAMPLE".equals(f.ruleId())) {
                    recommendation="Откройте события физической выборки и проверьте её состав. Реальный повторный скан остаётся в истории.";
                }
            }
        }
        JsonNode revision=snapshot.path("inputs").path("shipmentRevision");
        return new Issue(f.ruleId(),f.objectId(),f.status(),f.source(),f.explanation(),recommendation,
                revision.isIntegralNumber()?revision.longValue():null,text(line,"id"),sku,text(line,"batchNumber"),text(product,"id"),
                field,target,expected,actual);
    }
    private static String text(JsonNode node,String field) { var value=node.path(field); return value.isTextual()?value.textValue():null; }
}
