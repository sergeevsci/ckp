package ru.ckp.shared;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.ckp.catalog.CatalogService;
import ru.ckp.integration.chz.ChzGateway;
import ru.ckp.verification.RuleProfiles;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.stream.Collectors;

@Component
public class VerificationFingerprint {
    private final RuleProfiles profiles;
    private final ChzGateway chz;
    private final ObjectMapper mapper;

    public VerificationFingerprint(RuleProfiles profiles,ChzGateway chz,ObjectMapper mapper) {
        this.profiles=profiles; this.chz=chz; this.mapper=mapper;
    }

    public String calculate(UUID org,List<CatalogService.ProductView> products) {
        var rules=new TreeMap<String,Object>();
        products.stream().map(CatalogService.ProductView::productGroup).distinct().sorted().forEach(group -> {
            var profile=profiles.forGroup(org,group);
            if (profile!=null) rules.put(group,Map.of("datesRequired",profile.isDatesRequired(),
                    "allowed",new TreeSet<>(profile.getAllowedStatuses()),"blocked",new TreeSet<>(profile.getBlockedStatuses())));
        });
        var value=mapper.valueToTree(Map.of("version",profiles.getVersion(),"mode",chz.mode(),"groups",rules));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical(value).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String canonical(JsonNode value) {
        if (value.isObject()) {
            var sorted=new TreeMap<String,JsonNode>();
            value.fields().forEachRemaining(e -> sorted.put(e.getKey(),e.getValue()));
            return sorted.entrySet().stream().map(e -> json(e.getKey())+":"+canonical(e.getValue()))
                    .collect(Collectors.joining(",","{","}"));
        }
        if (value.isArray()) {
            var entries=new ArrayList<String>();
            value.forEach(v -> entries.add(canonical(v)));
            return "["+String.join(",",entries)+"]";
        }
        return value.toString();
    }

    private String json(String value) {
        try { return mapper.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot fingerprint verification inputs",e); }
    }
}
