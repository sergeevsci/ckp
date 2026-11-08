package ru.ckp.verification;

import org.springframework.stereotype.Component;
import ru.ckp.catalog.CatalogService.ProductView;
import ru.ckp.integration.chz.CodeEvidence;
import ru.ckp.marking.Gs1;
import ru.ckp.shipment.ShipmentService.ShipmentView;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
public class VerificationEngine {
    private final RuleProfiles profiles;
    public VerificationEngine(RuleProfiles profiles) { this.profiles=profiles; }

    public List<Finding> evaluate(ShipmentView shipment,List<ProductView> catalog,List<CodeEvidence> evidence,Instant now) {
        return evaluate(null,shipment,catalog,evidence,now);
    }
    public List<Finding> evaluate(UUID organizationId,ShipmentView shipment,List<ProductView> catalog,List<CodeEvidence> evidence,Instant now) {
        List<Finding> results=new ArrayList<>();
        Map<String,ProductView> bySku=catalog.stream().collect(Collectors.toMap(ProductView::sku,Function.identity()));
        Map<String,List<CodeEvidence>> byCode=evidence.stream().filter(e -> e.identity()!=null).collect(Collectors.groupingBy(CodeEvidence::identity));
        Set<String> seen=new HashSet<>();
        for (var line:shipment.lines()) {
            String object=line.id().toString();
            var product=bySku.get(line.sku());
            add(results,"CATALOG",object,product==null?"INCOMPLETE":"PASS","MANUFACTURER_IMPORT",product==null?"SKU отсутствует в эталонном справочнике":"Товар найден в справочнике",now);
            var profile=product==null?null:profiles.forGroup(organizationId,product.productGroup());
            add(results,"PROFILE",object,profile==null?"INCOMPLETE":"PASS","LOCAL_RULE",profile==null?"Для товарной группы не настроен профиль правил":"Применён профиль "+product.productGroup(),now);
            if (product!=null) {
                add(results,"GTIN_CHECK_DIGIT",object,Gs1.validGtin(product.gtin())?"PASS":"HOLD","LOCAL_RULE","Контрольная цифра GTIN справочника",now);
                checkBarcode(results,object,"UNIT",line.unitBarcode(),product,now);
                checkBarcode(results,object,"GROUP",line.groupBarcode(),product,now);
                add(results,"UNIT",object,product.unit().equals(line.unit())?"PASS":"HOLD","MANUFACTURER_IMPORT","Единица измерения позиции и справочника",now);
            }
            boolean datesPresent=line.productionDate()!=null && line.expiryDate()!=null;
            boolean dateError=(line.productionDate()!=null && line.productionDate().isAfter(shipment.plannedShipDate()))
                    || (line.expiryDate()!=null && line.expiryDate().isBefore(shipment.plannedShipDate()))
                    || (datesPresent && line.expiryDate().isBefore(line.productionDate()));
            String dateStatus=dateError?"HOLD":datesPresent?"PASS":profile!=null && !profile.isDatesRequired()?"NOT_APPLICABLE":"INCOMPLETE";
            add(results,"BATCH_DATES",object,dateStatus,"MANUFACTURER_IMPORT","Даты проверяются отдельно для партии "+line.batchNumber()+" относительно даты отгрузки",now);
            long count=line.codes().stream().map(c -> Gs1.parse(c.raw())).filter(Gs1.Parsed::valid).map(Gs1.Parsed::identity).distinct().count();
            String quantity=!"PCS".equals(line.unit())?"INCOMPLETE":line.quantity().compareTo(BigDecimal.valueOf(count))==0?"PASS":"HOLD";
            add(results,"QUANTITY",object,quantity,"LOCAL_RULE","Количество позиции: "+line.quantity()+" "+line.unit()+"; уникальных распознанных КИ: "+count+". Пересчёт массы и объёма не выполнялся",now);
            for (var code:line.codes()) {
                String codeObject=code.id().toString();
                var parsed=Gs1.parse(code.raw());
                add(results,"CODE_FORMAT",codeObject,parsed.valid()?"PASS":"HOLD","LOCAL_RULE",parsed.valid()?"Распознаны AI 01 и 21":parsed.error(),now);
                if (!parsed.valid()) continue;
                add(results,"DUPLICATE",codeObject,seen.add(parsed.identity())?"PASS":"HOLD","LOCAL_RULE","Уникальность идентификатора в поставке независимо от криптохвоста",now);
                add(results,"CODE_GTIN",codeObject,product==null?"INCOMPLETE":parsed.gtin().equals(product.gtin())?"PASS":"HOLD","MANUFACTURER_IMPORT","GTIN КИ сопоставлен с товаром позиции",now);
                var entries=byCode.getOrDefault(parsed.identity(),List.of());
                // Ambiguous or missing evidence is never a successful external check.
                CodeEvidence e=entries.size()==1?entries.getFirst():null;
                if (e==null || !"AVAILABLE".equals(e.outcome())) {
                    add(results,"CHZ_STATUS",codeObject,"INCOMPLETE",e==null?"UNAVAILABLE":e.source(),e==null?"Нет однозначного ответа ЧЗ":Objects.toString(e.reason(),"Сведения ЧЗ недоступны"),now);
                    continue;
                }
                String chzStatus=profile==null || e.status()==null?"INCOMPLETE":profile.getAllowedStatuses().contains(e.status())?"PASS":
                        profile.getBlockedStatuses().contains(e.status())?"HOLD":"INCOMPLETE";
                add(results,"CHZ_STATUS",codeObject,chzStatus,e.source(),"Статус: "+Objects.toString(e.status(),"не получен")+"; сведения получены "+e.receivedAt(),now);
                add(results,"CHZ_GTIN",codeObject,e.gtin()==null?"INCOMPLETE":parsed.gtin().equals(e.gtin())?"PASS":"HOLD",e.source(),"GTIN из ответа источника",now);
                add(results,"CHZ_BATCH",codeObject,e.partyNumber()==null?"INCOMPLETE":line.batchNumber().equals(e.partyNumber())?"PASS":"HOLD",e.source(),
                        e.partyNumber()==null?"Источник не предоставил номер партии; внешняя сверка партии не выполнена":"Номер партии сопоставлен с ответом источника",now);
            }
        }
        return results;
    }

    private void checkBarcode(List<Finding> out,String object,String kind,String value,ProductView product,Instant now) {
        var references=product.barcodes().stream().filter(b -> kind.equals(b.kind())).toList();
        String status; String reason;
        if (references.isEmpty() || value==null || value.isBlank()) { status="INCOMPLETE"; reason="Не хватает эталона или считанного значения "+kind; }
        else {
            var matched=references.stream().filter(b -> b.value().equals(value)).findFirst();
            status=matched.isEmpty()?"HOLD":("GS1".equals(matched.get().format()) && !Gs1.validCheckDigit(value))?"HOLD":"PASS";
            reason="Сопоставление "+kind+" с товаром; формат определяется справочником производителя";
        }
        add(out,"BARCODE_"+kind,object,status,"MANUFACTURER_IMPORT",reason,now);
    }
    private static void add(List<Finding> out,String rule,String object,String status,String source,String text,Instant now) { out.add(Finding.of(rule,object,status,source,text,now)); }
    public static String overall(List<Finding> results) {
        if (results.stream().anyMatch(r -> "HOLD".equals(r.status()))) return "HOLD";
        if (results.isEmpty() || results.stream().anyMatch(r -> "INCOMPLETE".equals(r.status()))) return "INCOMPLETE";
        return "PASS";
    }
}
