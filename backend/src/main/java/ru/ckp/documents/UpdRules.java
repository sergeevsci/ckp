package ru.ckp.documents;

import ru.ckp.aggregation.AggregationService;
import ru.ckp.catalog.CatalogService;
import ru.ckp.marking.Gs1;
import ru.ckp.shipment.ShipmentService;
import ru.ckp.verification.Finding;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

/** Exact-set comparison, not just equal counts. All aggregation evidence remains manufacturer-declared. */
public final class UpdRules {
    private UpdRules() {}
    private record Expected(ShipmentService.LineView line,ShipmentService.CodeView code) {}
    private record Expansion(Set<String> codes,boolean complete) {}
    public static List<Finding> evaluate(ShipmentService.ShipmentView shipment,List<CatalogService.ProductView> catalog,
                                        List<UpdService.Document> documents,AggregationService.View aggregation,Instant now) {
        return new Check(shipment,catalog,documents,aggregation,now).run();
    }
    private static final class Check {
        private final ShipmentService.ShipmentView shipment;
        private final List<UpdService.Document> documents;
        private final Instant now;
        private final List<Finding> findings=new ArrayList<>();
        private final Map<String,CatalogService.ProductView> products=new HashMap<>();
        private final Map<String,Expected> expected=new LinkedHashMap<>();
        private final Map<String,List<AggregationService.PackageView>> packages=new HashMap<>();
        private final Set<String> seen=new HashSet<>();
        private int work;
        private boolean complete=true;
        Check(ShipmentService.ShipmentView shipment,List<CatalogService.ProductView> catalog,List<UpdService.Document> documents,
              AggregationService.View aggregation,Instant now) {
            this.shipment=shipment; this.documents=documents; this.now=now;
            catalog.forEach(p -> products.put(p.sku(),p));
            aggregation.packages().forEach(p -> packages.computeIfAbsent(p.code(),key -> new ArrayList<>()).add(p));
            for (var line:shipment.lines()) for (var code:line.codes()) {
                var parsed=Gs1.parse(code.raw());
                if (!parsed.valid()) complete=false;
                else if (expected.putIfAbsent(parsed.identity(),new Expected(line,code))!=null)
                    add("UPD_SHIPMENT_DUPLICATE",code.id().toString(),"HOLD","КИ повторяется в самой поставке: "+parsed.identity());
            }
        }
        List<Finding> run() {
            String object=shipment.id().toString();
            if (documents.isEmpty()) {
                add("UPD_PRESENT",object,"INCOMPLETE","УПД не загружен: поэкземплярная сверка с документом не выполнена");
                return List.copyOf(findings);
            }
            for (var document:documents) for (var line:document.document().lines()) checkLine(document,line);
            int missing=0;
            for (var item:expected.entrySet()) if (!seen.contains(item.getKey())) {
                missing++;
                add("UPD_MISSING_CODE",item.getValue().code().id().toString(),complete?"HOLD":"INCOMPLETE",
                        "КИ поставки не найден среди раскрытых экземпляров УПД: "+item.getKey()
                                +(complete?"":"; часть маркировки/состава не распознана"));
            }
            if (!complete) add("UPD_COVERAGE",object,"INCOMPLETE","Полный состав УПД или поставки не установлен; совпадение всех экземпляров не подтверждено");
            else if (missing==0 && !seen.isEmpty() && seen.equals(expected.keySet()))
                add("UPD_CODE_SET",object,"PASS","Множество КИ УПД совпадает с поставкой: "+seen.size()+". Источник состава — локальные данные");
            if (findings.isEmpty()) add("UPD_COVERAGE",object,"INCOMPLETE","Нет экземпляров для поэкземплярной сверки");
            return List.copyOf(findings);
        }
        void checkLine(UpdService.Document document,UpdService.Line line) {
            String object="upd:"+document.id()+":line:"+line.number();
            String prefix="Строка УПД "+line.number()+": ";
            var product=line.sku()==null?null:products.get(line.sku());
            String gtin=line.gtin();
            if (gtin!=null && !Gs1.validGtin(gtin)) add("UPD_GTIN",object,"HOLD",prefix+"некорректный GTIN товара");
            if (line.sku()!=null && product==null) add("UPD_PRODUCT",object,"INCOMPLETE",prefix+"SKU отсутствует в каталоге: "+line.sku());
            if (product!=null) {
                if (gtin!=null && !gtin.equals(product.gtin())) add("UPD_GTIN",object,"HOLD",prefix+"GTIN строки не соответствует SKU каталога");
                if (gtin==null) gtin=product.gtin();
            }
            if (gtin==null) add("UPD_PRODUCT",object,"INCOMPLETE",prefix+"нет GTIN товара и сопоставленного SKU; GTIN не выводится из проверяемого КИ");
            var lineCodes=new HashSet<String>();
            boolean lineComplete=true;
            if (line.groups().isEmpty()) {
                lineComplete=false;
                add("UPD_IDENTIFIERS",object,"INCOMPLETE",prefix+"не указаны поэкземплярные идентификаторы");
            }
            for (var group:line.groups()) {
                if (group.batchNumber()==null) add("UPD_BATCH",object,"NOT_APPLICABLE",
                        prefix+"номер партии в группе УПД не заявлен; отдельное сравнение реквизита не выполняется. Принадлежность распознанных КИ партиям поставки сопоставляется по локальным данным");
                Expansion contents=resolve(group.identifiers(),object);
                if (group.transportPackage()!=null) {
                    Expansion parent=expand(group.transportPackage(),object);
                    if (group.identifiers().isEmpty()) contents=parent;
                    else {
                        if (parent.complete() && contents.complete() && !parent.codes().equals(contents.codes()))
                            add("UPD_AGGREGATION_CONTENT",object,"HOLD",prefix+"перечисленные вложения не совпадают с локальным составом "+group.transportPackage());
                        // Parent + explicit children describe the same goods; never count them twice.
                        contents=new Expansion(contents.codes(),contents.complete() && parent.complete());
                    }
                }
                if (group.quantityOnly()) {
                    add("UPD_ACCOUNTING_MODE",object,"INCOMPLETE",prefix+"есть КолВедМарк/объёмно-сортовые сведения; они не подтверждают поэкземплярный состав");
                    lineComplete=false;
                }
                if (contents.codes().isEmpty()) {
                    add("UPD_IDENTIFIERS",object,"INCOMPLETE",prefix+"группа не раскрыта до экземпляров");
                    lineComplete=false;
                }
                lineComplete &= contents.complete();
                for (String code:contents.codes()) {
                    if (!seen.add(code)) add("UPD_DUPLICATE_CODE",object,"HOLD",prefix+"повтор КИ в УПД (включая вложения агрегатов): "+code);
                    lineCodes.add(code);
                    var parsed=Gs1.parse(code);
                    if (gtin!=null && !gtin.equals(parsed.gtin())) add("UPD_GTIN",object,"HOLD",prefix+"КИ относится к другому GTIN: "+code);
                    var match=expected.get(code);
                    if (match==null) add("UPD_EXTRA_CODE",object,"HOLD",prefix+"лишний КИ, отсутствует в поставке: "+code);
                    else {
                        var expectedProduct=products.get(match.line().sku());
                        if (gtin!=null && expectedProduct!=null && !gtin.equals(expectedProduct.gtin()))
                            add("UPD_PRODUCT",object,"HOLD",prefix+"товар строки УПД не соответствует товару поставки для КИ "+code);
                        if (line.sku()!=null && !line.sku().equals(match.line().sku()))
                            add("UPD_PRODUCT",object,"HOLD",prefix+"КИ принадлежит другой SKU поставки: "+code);
                        if (group.batchNumber()!=null && !group.batchNumber().equals(match.line().batchNumber()))
                            add("UPD_BATCH",object,"HOLD",prefix+"номер партии не соответствует поставке для КИ "+code);
                    }
                }
            }
            complete &= lineComplete;
            if (line.quantity()!=null && line.quantity().signum()<=0) add("UPD_QUANTITY",object,"HOLD",prefix+"количество должно быть положительным");
            else if (!"PCS".equals(line.unit()) || line.quantity()==null)
                add("UPD_QUANTITY",object,"INCOMPLETE",prefix+"сверка количества требует количества и единицы PCS / ОКЕИ 796");
            else {
                int comparison=BigDecimal.valueOf(lineCodes.size()).compareTo(line.quantity());
                String status=lineComplete?(comparison==0?"PASS":"HOLD"):(comparison>0?"HOLD":"INCOMPLETE");
                add("UPD_QUANTITY",object,status,prefix+"заявлено "+line.quantity()+" PCS; раскрыто уникальных КИ: "+lineCodes.size()
                        +(lineComplete?"":"; состав неполон"));
            }
        }
        Expansion resolve(List<UpdService.Identifier> identifiers,String object) {
            var codes=new LinkedHashSet<String>();
            boolean resolved=true;
            for (var identifier:identifiers) {
                Expansion part;
                if ("PACKAGE".equals(identifier.kind())) part=expand(identifier.raw(),object);
                else {
                    var parsed=Gs1.parse(identifier.raw());
                    if (!parsed.valid()) {
                        add("UPD_CODE_FORMAT",object,"INCOMPLETE","КИ не распознан поддерживаемым GS1-парсером: "+identifier.raw());
                        part=new Expansion(Set.of(),false);
                    } else part=new Expansion(Set.of(parsed.identity()),true);
                }
                resolved &= part.complete();
                for (String code:part.codes()) if (!codes.add(code))
                    add("UPD_DUPLICATE_CODE",object,"HOLD","КИ повторяется среди идентификаторов одной группы УПД: "+code);
            }
            return new Expansion(codes,resolved);
        }
        Expansion expand(String root,String object) {
            var codes=new LinkedHashSet<String>();
            var visited=new HashSet<String>();
            var queue=new ArrayDeque<String>(); queue.add(root);
            boolean resolved=true;
            while (!queue.isEmpty()) {
                // Bound total traversal for the whole document, including repeated references and malicious DAGs.
                if (++work>100000) {
                    add("UPD_AGGREGATION_LIMIT",object,"INCOMPLETE","Превышен лимит раскрытия агрегатов; состав не подтверждён");
                    return new Expansion(codes,false);
                }
                String name=queue.remove();
                if (!visited.add(name)) {
                    add("UPD_AGGREGATION_GRAPH",object,"HOLD","Цикл или повтор вложенной упаковки: "+name); resolved=false; continue;
                }
                var candidates=packages.getOrDefault(name,List.of());
                if (candidates.size()!=1 || candidates.getFirst().children().isEmpty()) {
                    add("UPD_AGGREGATION_UNKNOWN",object,"INCOMPLETE","Неизвестен или неоднозначен локальный состав агрегата: "+name);
                    resolved=false; continue;
                }
                for (var child:candidates.getFirst().children()) {
                    if (++work>100000) {
                        add("UPD_AGGREGATION_LIMIT",object,"INCOMPLETE","Превышен лимит раскрытия агрегатов; состав не подтверждён");
                        return new Expansion(codes,false);
                    }
                    if ("PACKAGE".equals(child.kind())) queue.add(child.value());
                    else {
                        var parsed=Gs1.parse(child.value());
                        if (!parsed.valid()) {
                            add("UPD_CODE_FORMAT",object,"INCOMPLETE","Нераспознанный КИ в локальном агрегате: "+name); resolved=false;
                        } else if (!codes.add(parsed.identity()))
                            add("UPD_DUPLICATE_CODE",object,"HOLD","КИ повторяется внутри раскрытого агрегата: "+parsed.identity());
                    }
                }
            }
            return new Expansion(codes,resolved);
        }
        void add(String rule,String object,String status,String explanation) {
            findings.add(Finding.of(rule,object,status,UpdService.SOURCE,explanation,now));
        }
    }
}
