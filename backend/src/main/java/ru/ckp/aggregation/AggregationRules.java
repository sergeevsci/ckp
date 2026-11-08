package ru.ckp.aggregation;

import ru.ckp.marking.Gs1;
import ru.ckp.shipment.ShipmentService.ShipmentView;
import ru.ckp.verification.Finding;
import java.time.Instant;
import java.util.*;

/** Optional local consistency checks. Neither legal applicability nor True API aggregation is confirmed. */
public final class AggregationRules {
    private AggregationRules() {}
    public static List<Finding> evaluate(ShipmentView shipment,AggregationService.View view,Instant now) {
        var findings=new ArrayList<Finding>();
        String object=shipment.id().toString();
        if (view.packages().isEmpty()) {
            add(findings,"AGGREGATION",object,"NOT_APPLICABLE","Агрегация не заявлена; обязательность КИТУ для всех поставок не предполагается",now);
            return List.copyOf(findings);
        }
        var identities=new HashSet<String>();
        for (var line : shipment.lines()) for (var code : line.codes()) {
            var parsed=Gs1.parse(code.raw());
            if (parsed.valid()) identities.add(parsed.identity());
        }
        var units=new HashMap<String,AggregationService.PackageView>();
        for (var unit : view.packages())
            if (units.putIfAbsent(unit.code(),unit)!=null)
                add(findings,"AGGREGATION_DUPLICATE_PACKAGE",unit.id().toString(),"HOLD","Код агрегата повторяется в импорте",now);
        var codeParents=new HashSet<String>();
        var packageParents=new HashSet<String>();
        var edges=new HashMap<String,List<String>>();
        var indegree=new HashMap<String,Integer>();
        units.keySet().forEach(code -> { edges.put(code,new ArrayList<>()); indegree.put(code,0); });
        for (var unit : view.packages()) {
            String id=unit.id().toString();
            if (unit.children().isEmpty()) add(findings,"AGGREGATION_EMPTY",id,"HOLD","Упаковка не содержит вложений",now);
            for (var child : unit.children()) {
                if ("CODE".equals(child.kind())) {
                    var parsed=Gs1.parse(child.value());
                    String identity=parsed.valid()?parsed.identity():child.value();
                    if (!parsed.valid() || !identities.contains(identity))
                        add(findings,"AGGREGATION_CODE_MATCH",id,"HOLD","Вложенный код не соответствует коду данной поставки: "+child.value(),now);
                    if (!codeParents.add(identity))
                        add(findings,"AGGREGATION_DUPLICATE_CODE",id,"HOLD","Код повторяется внутри упаковки или включён в несколько упаковок",now);
                } else {
                    if (!packageParents.add(child.value()))
                        add(findings,"AGGREGATION_DUPLICATE_CHILD",id,"HOLD","Упаковка повторно указана во вложениях",now);
                    if (unit.code().equals(child.value()))
                        add(findings,"AGGREGATION_SELF_REFERENCE",id,"HOLD","Упаковка ссылается сама на себя",now);
                    if (!units.containsKey(child.value()))
                        add(findings,"AGGREGATION_PACKAGE_MATCH",id,"HOLD","Ссылка на отсутствующую упаковку: "+child.value(),now);
                    else {
                        edges.get(unit.code()).add(child.value());
                        indegree.merge(child.value(),1,Integer::sum);
                    }
                }
            }
        }
        // Kahn's iterative traversal covers disconnected components and never consumes the Java call stack.
        var ready=new ArrayDeque<String>();
        indegree.forEach((code,count) -> { if (count==0) ready.add(code); });
        int visited=0;
        while (!ready.isEmpty()) {
            String code=ready.remove(); visited++;
            for (String child : edges.get(code)) if (indegree.merge(child,-1,Integer::sum)==0) ready.add(child);
        }
        if (visited<units.size()) add(findings,"AGGREGATION_CYCLE",object,"HOLD","Обнаружен цикл вложенности упаковок",now);
        if (findings.isEmpty()) add(findings,"AGGREGATION",object,"PASS",
                "Заявленная агрегация локально согласована с поставкой; независимые коды допустимы. True API не подтверждал агрегацию",now);
        return List.copyOf(findings);
    }
    private static void add(List<Finding> findings,String rule,String object,String status,String explanation,Instant now) {
        findings.add(Finding.of(rule,object,status,AggregationService.SOURCE,explanation,now));
    }
}
