package ru.ckp.verification;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

@Component
@ConfigurationProperties(prefix="ckp.rules")
public class RuleProfiles {
    private String version="mvp-1.0-milk-v1";
    private Map<String,Profile> groups=new LinkedHashMap<>(Map.of("milk",new Profile()));
    private Map<String,Map<String,Profile>> organizations=new LinkedHashMap<>();
    public static class Profile {
        private boolean datesRequired=true;
        private Set<String> allowedStatuses=Set.of("INTRODUCED");
        private Set<String> blockedStatuses=Set.of("EMITTED","APPLIED","RETIRED","WRITTEN_OFF","DISAGGREGATION");
        public boolean isDatesRequired() { return datesRequired; }
        public void setDatesRequired(boolean value) { datesRequired=value; }
        public Set<String> getAllowedStatuses() { return allowedStatuses; }
        public void setAllowedStatuses(Set<String> value) { allowedStatuses=value; }
        public Set<String> getBlockedStatuses() { return blockedStatuses; }
        public void setBlockedStatuses(Set<String> value) { blockedStatuses=value; }
    }
    public String getVersion() { return version; }
    public void setVersion(String version) { this.version=version; }
    public Map<String,Profile> getGroups() { return groups; }
    public void setGroups(Map<String,Profile> groups) { this.groups=groups; }
    public Map<String,Map<String,Profile>> getOrganizations() { return organizations; }
    public void setOrganizations(Map<String,Map<String,Profile>> organizations) { this.organizations=organizations; }
    public Profile forGroup(java.util.UUID organizationId,String group) {
        var overrides=organizationId==null?null:organizations.get(organizationId.toString());
        return overrides!=null && overrides.containsKey(group)?overrides.get(group):groups.get(group);
    }
    public Map<String,Object> snapshotFor(java.util.UUID organizationId,java.util.Collection<String> requestedGroups) {
        Map<String,Profile> effective=new LinkedHashMap<>();
        requestedGroups.stream().distinct().forEach(group -> {
            Profile profile=forGroup(organizationId,group);
            if (profile!=null) effective.put(group,profile);
        });
        return Map.of("version",version,"groups",effective);
    }
}
