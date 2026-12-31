package com.jobhunter.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Everything under "jobhunter:" in application.yml / your local.yml (in the private folder, see PrivateFolder). */
@ConfigurationProperties(prefix = "jobhunter")
public class AppProperties {

    private String refreshCron = "0 15 */4 * * *";
    private boolean refreshOnStartup = false;
    /**
     * Refresh at once at start-up when the last complete refresh is older than 4 hours or never finished
     * (for example the very first start), instead of waiting for the schedule.
     */
    private boolean firstRunRefresh = true;
    private long politeDelayMs = 800;
    private List<String> searchTerms = new ArrayList<>(List.of("java developer", "software engineer"));
    private Profile profile = new Profile();
    private Keys keys = new Keys();
    private Email email = new Email();

    public static class Profile {
        private int minExperience = 0;
        private int maxExperience = 4;
        private int storeMinScore = 20;
        private boolean remoteOk = true;
        private List<String> titleInclude = new ArrayList<>();
        private List<String> titleGeneric = new ArrayList<>(List.of("developer", "engineer", "programmer"));
        private List<String> titleExclude = new ArrayList<>();
        private Map<String, Integer> skills = new LinkedHashMap<>();
        private List<String> otherLanguages = new ArrayList<>();
        private List<String> coreSkills = new ArrayList<>(List.of("java", "spring", "salesforce"));
        private List<String> indiaPlaces = new ArrayList<>(List.of("india"));
        private List<String> remoteAnywhereWords = new ArrayList<>(List.of("anywhere", "worldwide"));

        public int getMinExperience() { return minExperience; }
        public void setMinExperience(int v) { this.minExperience = v; }
        public int getMaxExperience() { return maxExperience; }
        public void setMaxExperience(int v) { this.maxExperience = v; }
        public int getStoreMinScore() { return storeMinScore; }
        public void setStoreMinScore(int v) { this.storeMinScore = v; }
        public boolean isRemoteOk() { return remoteOk; }
        public void setRemoteOk(boolean v) { this.remoteOk = v; }
        public List<String> getTitleInclude() { return titleInclude; }
        public void setTitleInclude(List<String> v) { this.titleInclude = v; }
        public List<String> getTitleGeneric() { return titleGeneric; }
        public void setTitleGeneric(List<String> v) { this.titleGeneric = v; }
        public List<String> getTitleExclude() { return titleExclude; }
        public void setTitleExclude(List<String> v) { this.titleExclude = v; }
        public Map<String, Integer> getSkills() { return skills; }
        public void setSkills(Map<String, Integer> v) { this.skills = v; }
        public List<String> getOtherLanguages() { return otherLanguages; }
        public void setOtherLanguages(List<String> v) { this.otherLanguages = v; }
        public List<String> getCoreSkills() { return coreSkills; }
        public void setCoreSkills(List<String> v) { this.coreSkills = v; }
        public List<String> getIndiaPlaces() { return indiaPlaces; }
        public void setIndiaPlaces(List<String> v) { this.indiaPlaces = v; }
        public List<String> getRemoteAnywhereWords() { return remoteAnywhereWords; }
        public void setRemoteAnywhereWords(List<String> v) { this.remoteAnywhereWords = v; }
    }

    public static class Keys {
        private String adzunaAppId = "";
        private String adzunaAppKey = "";
        private String joobleKey = "";
        private String careerjetAffid = "";

        public String getAdzunaAppId() { return adzunaAppId; }
        public void setAdzunaAppId(String v) { this.adzunaAppId = v; }
        public String getAdzunaAppKey() { return adzunaAppKey; }
        public void setAdzunaAppKey(String v) { this.adzunaAppKey = v; }
        public String getJoobleKey() { return joobleKey; }
        public void setJoobleKey(String v) { this.joobleKey = v; }
        public String getCareerjetAffid() { return careerjetAffid; }
        public void setCareerjetAffid(String v) { this.careerjetAffid = v; }
    }

    public static class Email {
        private boolean enabled = false;
        private String host = "imap.gmail.com";
        private int port = 993;
        private String username = "";
        private String password = "";
        private String folder = "INBOX";
        private int daysBack = 3;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean v) { this.enabled = v; }
        public String getHost() { return host; }
        public void setHost(String v) { this.host = v; }
        public int getPort() { return port; }
        public void setPort(int v) { this.port = v; }
        public String getUsername() { return username; }
        public void setUsername(String v) { this.username = v; }
        public String getPassword() { return password; }
        public void setPassword(String v) { this.password = v; }
        public String getFolder() { return folder; }
        public void setFolder(String v) { this.folder = v; }
        public int getDaysBack() { return daysBack; }
        public void setDaysBack(int v) { this.daysBack = v; }
    }

    public String getRefreshCron() { return refreshCron; }
    public void setRefreshCron(String v) { this.refreshCron = v; }
    public boolean isRefreshOnStartup() { return refreshOnStartup; }
    public void setRefreshOnStartup(boolean v) { this.refreshOnStartup = v; }
    public boolean isFirstRunRefresh() { return firstRunRefresh; }
    public void setFirstRunRefresh(boolean v) { this.firstRunRefresh = v; }
    public long getPoliteDelayMs() { return politeDelayMs; }
    public void setPoliteDelayMs(long v) { this.politeDelayMs = v; }
    public List<String> getSearchTerms() { return searchTerms; }
    public void setSearchTerms(List<String> v) { this.searchTerms = v; }
    public Profile getProfile() { return profile; }
    public void setProfile(Profile v) { this.profile = v; }
    public Keys getKeys() { return keys; }
    public void setKeys(Keys v) { this.keys = v; }
    public Email getEmail() { return email; }
    public void setEmail(Email v) { this.email = v; }
}
