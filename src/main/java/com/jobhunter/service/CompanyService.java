package com.jobhunter.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.companies.AtsTypes;
import com.jobhunter.model.Company;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Loads companies from data/companies-seed.json (from your Excel research) and data/companies-feeds.json
 * (verified job feeds), and answers "what do we know about this employer?" for the dashboard.
 */
@Service
public class CompanyService {

    private static final Logger log = LoggerFactory.getLogger(CompanyService.class);
    private static final Path SEED = Path.of("data", "companies-seed.json");
    private static final Path FEEDS = Path.of("data", "companies-feeds.json");

    private final CompanyRepository companies;
    private final Map<String, Company> byKey = new ConcurrentHashMap<>();

    public CompanyService(CompanyRepository companies) {
        this.companies = companies;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Order(0)
    @Transactional
    public void loadSeed() {
        int seeded = 0, feeds = 0;
        try {
            if (Files.exists(SEED)) seeded = applySeed(Json.parse(Files.readString(SEED, StandardCharsets.UTF_8)));
            if (Files.exists(FEEDS)) feeds = applyFeeds(Json.parse(Files.readString(FEEDS, StandardCharsets.UTF_8)));
        } catch (IOException | RuntimeException e) {
            log.warn("Could not read the company files: {}", e.getMessage());
        }
        reindex();
        log.info("Companies: {} in the database ({} from the seed, {} verified feeds)", companies.count(), seeded, feeds);
    }

    private int applySeed(JsonNode arr) {
        int n = 0;
        for (JsonNode c : Json.list(arr)) {
            String name = Json.str(c, "name");
            if (name.isBlank()) continue;
            Company co = companies.findByName(name).orElseGet(Company::new);
            co.setName(name);
            List<JsonNode> urls = Json.list(c, "careersUrls");
            if (co.getCareersUrl() == null && !urls.isEmpty()) co.setCareersUrl(urls.get(0).asString(""));
            co.setLists(String.join(",", Json.list(c, "lists").stream().map(x -> x.asString("")).toList()));
            if (c.path("sdeMinLPA").isNumber()) co.setSdeMinLpa(c.path("sdeMinLPA").doubleValue());
            if (c.path("sdeMaxLPA").isNumber()) co.setSdeMaxLpa(c.path("sdeMaxLPA").doubleValue());
            co.setJavaFit(Json.str(c, "javaSpringFit"));
            co.setCategory(Json.str(c, "category"));
            JsonNode ats = c.path("ats");
            // The seed's automatic detection is only used until a verified feed exists for the company
            if (ats.isObject() && co.getAtsType() == null) {
                ObjectNode params = ((ObjectNode) ats).deepCopy();
                params.remove("type");
                params.remove("foundIn");
                co.setAtsType(Json.str(ats, "type"));
                co.setAtsParams(Json.write(params));
            }
            companies.save(co);
            n++;
        }
        return n;
    }

    /** Verified feeds override the automatic detection: [{"name","ats","params":{...},"careersSearchUrl"}]. */
    private int applyFeeds(JsonNode arr) {
        int n = 0;
        for (JsonNode f : Json.list(arr)) {
            String name = Json.str(f, "name");
            if (name.isBlank() || Json.str(f, "ats").isBlank()) continue;
            Optional<Company> known = companies.findByName(name);
            if (known.isEmpty() && !com.jobhunter.source.ats.AtsFeeds.supports(Json.str(f, "ats"))) continue;
            // A readable feed for a company outside the seed (e.g. a Salesforce ISV) adds that company
            Company c = known.orElseGet(() -> {
                Company fresh = new Company();
                fresh.setName(name);
                fresh.setLists("feeds");
                fresh.setCategory(Json.str(f, "category"));
                return fresh;
            });
            // An entry without a reader ("unknown", "successfactors?") never takes away a reader the app found since
            // (the company discovery); the type is stored in its one spelling, a guess as "unknown" (companies/AtsTypes)
            if (!AtsTypes.keepsStoredReader(Json.str(f, "ats"), c.getAtsType())) {
                c.setAtsType(AtsTypes.normalise(Json.str(f, "ats")));
                c.setAtsParams(f.path("params").isObject() ? Json.write(f.path("params")) : "{}");
            }
            String search = Json.str(f, "careersSearchUrl");
            if (!search.isBlank()) c.setCareersUrl(search);
            companies.save(c);
            n++;
        }
        return n;
    }

    public void reindex() {
        byKey.clear();
        for (Company c : companies.findAll()) byKey.put(IngestService.companyKey(c.getName()), c);
    }

    /** Best effort: "Visa Inc." -> Visa, "JPMorgan Chase & Co." -> JPMorgan Chase. */
    public Optional<Company> lookup(String companyName) {
        String k = IngestService.companyKey(companyName);
        if (k.isBlank()) return Optional.empty();
        Company exact = byKey.get(k);
        if (exact != null) return Optional.of(exact);
        if (k.length() < 4) return Optional.empty();
        for (Map.Entry<String, Company> e : byKey.entrySet()) {
            String ck = e.getKey();
            if (ck.length() >= 4 && (k.startsWith(ck + " ") || ck.startsWith(k + " "))) return Optional.of(e.getValue());
        }
        return Optional.empty();
    }
}
