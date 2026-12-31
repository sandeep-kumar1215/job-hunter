package com.jobhunter.source.api;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import com.jobhunter.config.AppProperties;
import com.jobhunter.service.ProfileService;
import com.jobhunter.source.JobSource;
import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;
import com.jobhunter.util.Text;

import tools.jackson.databind.JsonNode;

/** Official job-search APIs with free keys. Each one is skipped until its key is in the private local.yml (see README: "Your passwords and keys"). */
public final class SearchApiSources {

    private SearchApiSources() {}

    /** Base for keyword-search APIs: a refresh uses the terms built from your skills; Explore passes its own. */
    abstract static class KeywordSource implements JobSource {
        protected final AppProperties props;
        protected final ProfileService profile;

        KeywordSource(AppProperties props, ProfileService profile) {
            this.props = props;
            this.profile = profile;
        }

        @Override public boolean searchable() { return true; }

        @Override
        public List<RawJob> fetch() throws Exception {
            return search(profile.searchTerms());
        }

        @Override
        public List<RawJob> search(List<String> terms) throws Exception {
            List<RawJob> out = new ArrayList<>();
            for (String term : terms) {
                out.addAll(searchOne(term));
                Http.pause(props.getPoliteDelayMs());
            }
            return out;
        }

        abstract List<RawJob> searchOne(String term) throws Exception;
    }

    /** Adzuna India: https://developer.adzuna.com/ */
    @Component
    public static class Adzuna extends KeywordSource {
        public Adzuna(AppProperties props, ProfileService profile) { super(props, profile); }

        @Override public String name() { return "adzuna"; }
        @Override public String description() { return "Adzuna India job search API (combines many Indian job boards)"; }
        @Override public boolean configured() {
            return !Text.blank(props.getKeys().getAdzunaAppId()) && !Text.blank(props.getKeys().getAdzunaAppKey());
        }
        @Override public String setupHint() { return "Add adzuna-app-id and adzuna-app-key (free at developer.adzuna.com) to local.yml in your private folder .jobhunter"; }

        @Override
        List<RawJob> searchOne(String term) throws Exception {
            String url = "https://api.adzuna.com/v1/api/jobs/in/search/1?app_id=" + Http.enc(props.getKeys().getAdzunaAppId())
                    + "&app_key=" + Http.enc(props.getKeys().getAdzunaAppKey())
                    + "&results_per_page=50&max_days_old=14&sort_by=date&what=" + Http.enc(term);
            JsonNode r = Http.getJson(url);
            List<RawJob> out = new ArrayList<>();
            for (JsonNode j : Json.list(r, "results")) {
                Long min = Json.num(j, "salary_min"), max = Json.num(j, "salary_max");
                out.add(RawJob.of("adzuna").detail("Adzuna")
                        .title(Text.strip(Json.str(j, "title")))
                        .company(Json.str(j, "company", "display_name"))
                        .location(Json.str(j, "location", "display_name") + ", India")
                        .url(Json.str(j, "redirect_url"))
                        .description(Json.str(j, "description"))
                        .posted(Text.parseDate(Json.str(j, "created")))
                        .salary(min == null ? null : "₹" + min + (max == null ? "" : "–" + max) + " / year")
                        .term(term)
                        .build());
            }
            return out;
        }
    }

    /** Jooble: https://jooble.org/api/about */
    @Component
    public static class Jooble extends KeywordSource {
        public Jooble(AppProperties props, ProfileService profile) { super(props, profile); }

        @Override public String name() { return "jooble"; }
        @Override public String description() { return "Jooble job search API (India)"; }
        @Override public boolean configured() { return !Text.blank(props.getKeys().getJoobleKey()); }
        @Override public String setupHint() { return "Add jooble-key (free at jooble.org/api/about) to local.yml in your private folder .jobhunter"; }

        @Override
        List<RawJob> searchOne(String term) throws Exception {
            String body = "{\"keywords\":" + Json.write(term) + ",\"location\":\"India\",\"page\":\"1\"}";
            JsonNode r = Http.postJson("https://jooble.org/api/" + Http.enc(props.getKeys().getJoobleKey()), body, null);
            List<RawJob> out = new ArrayList<>();
            for (JsonNode j : Json.list(r, "jobs")) {
                out.add(RawJob.of("jooble").detail(Json.str(j, "source"))
                        .title(Text.strip(Json.str(j, "title")))
                        .company(Json.str(j, "company"))
                        .location(Json.str(j, "location"))
                        .url(Json.str(j, "link"))
                        .description(Json.str(j, "snippet"))
                        .salary(Json.str(j, "salary"))
                        .posted(Text.parseDate(Json.str(j, "updated")))
                        .term(term)
                        .build());
            }
            return out;
        }
    }

    /** Careerjet public search API: https://www.careerjet.com/partners/ */
    @Component
    public static class Careerjet extends KeywordSource {
        public Careerjet(AppProperties props, ProfileService profile) { super(props, profile); }

        @Override public String name() { return "careerjet"; }
        @Override public String description() { return "Careerjet job search API (India)"; }
        @Override public boolean configured() { return !Text.blank(props.getKeys().getCareerjetAffid()); }
        @Override public String setupHint() { return "Add careerjet-affid (free publisher id at careerjet.com/partners) to local.yml in your private folder .jobhunter"; }

        @Override
        List<RawJob> searchOne(String term) throws Exception {
            String url = "https://public.api.careerjet.net/search?locale_code=en_IN&location=India&sort=date&pagesize=50&page=1"
                    + "&affid=" + Http.enc(props.getKeys().getCareerjetAffid())
                    + "&user_ip=127.0.0.1&user_agent=" + Http.enc("Mozilla/5.0 JobHunterLocal")
                    + "&keywords=" + Http.enc(term);
            JsonNode r = Http.getJson(url);
            List<RawJob> out = new ArrayList<>();
            for (JsonNode j : Json.list(r, "jobs")) {
                out.add(RawJob.of("careerjet").detail(Json.str(j, "site"))
                        .title(Text.strip(Json.str(j, "title")))
                        .company(Json.str(j, "company"))
                        .location(Json.str(j, "locations"))
                        .url(Json.str(j, "url"))
                        .description(Json.str(j, "description"))
                        .salary(Json.str(j, "salary"))
                        .posted(Text.parseDate(Json.str(j, "date")))
                        .term(term)
                        .build());
            }
            return out;
        }
    }
}
