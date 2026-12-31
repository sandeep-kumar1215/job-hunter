package com.jobhunter.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

/**
 * The Jobs page's search box treats "%" and "_" as the characters typed, not as LIKE wildcards (as the contacts
 * search does): "50%" does not find "500", "c_sharp" does not find "cXsharp".
 * Both halves of the fix count: the page query (repo.JobPageQueryImpl) escapes each search word in its LIKE patterns
 * (SearchText.escapeLike) and says "like :word0a0 escape '\'"; without that clause Hibernate adds escape '' and
 * nothing escapes.
 */
class JobsSearchWildcardTest extends AdminTestSupport {

    private static final String NEEDS = "JobPageQueryImpl escapes each search word with SearchText.escapeLike and its "
            + "LIKE conditions say escape '\\'";

    @Autowired JobRepository jobs;

    private List<String> titlesFound(String q, AppUser user) throws Exception {
        String body = mvc.perform(get("/api/jobs").param("q", q).param("status", "ALL").param("mode", "all")
                        .param("days", "0").with(as(user)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<String> titles = new ArrayList<>();
        for (JsonNode item : Json.parse(body).path("items")) titles.add(item.path("title").asString());
        return titles;
    }

    @Test
    void percentAndUnderscoreInTheSearchAreLiteral() throws Exception {
        String tag = "wild" + System.nanoTime();
        jobs.saveAll(List.of(job("Sale 50% off " + tag), job("Sale 500 off " + tag),
                job("c_sharp developer " + tag), job("cXsharp developer " + tag),
                job("path a\\b " + tag), job("path ab " + tag)));
        AppUser asha = visitor("wildcard-asha");

        assertThat(titlesFound("50% off " + tag, asha)).as(NEEDS).containsExactly("Sale 50% off " + tag);
        assertThat(titlesFound("c_sharp developer " + tag, asha)).as(NEEDS).containsExactly("c_sharp developer " + tag);
        assertThat(titlesFound("a\\b " + tag, asha)).as(NEEDS).containsExactly("path a\\b " + tag);
        // a plain search still finds every job that contains it
        assertThat(titlesFound(tag, asha)).hasSize(6);
    }

    private static Job job(String title) {
        Job j = new Job();
        long n = System.nanoTime();
        j.setDedupeKey("wildcard-test|" + title + "|" + n);
        j.setSource("greenhouse");
        j.setCompany("Wildco");
        j.setTitle(title);
        j.setLocation("Pune, India");
        j.setUrl("https://boards.example.com/wildco/jobs/" + n);
        j.setFirstSeen(Instant.now());
        j.setLastSeen(Instant.now());
        return j;
    }
}
