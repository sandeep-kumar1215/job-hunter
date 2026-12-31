package com.jobhunter.source;

import java.time.Instant;

/**
 * A job as a source found it, before matching and de-duplication.
 *
 * @param source       short source name, e.g. "greenhouse", "remotive", "telegram-bot"
 * @param sourceDetail company feed / channel / email sender
 * @param searchTerm   the search word that found it (null when the source lists everything)
 * @param manual       true for jobs you pasted yourself: always kept, whatever the score
 */
public record RawJob(
        String source,
        String sourceDetail,
        String title,
        String company,
        String location,
        String url,
        String description,
        Instant postedAt,
        boolean remote,
        String salaryText,
        String searchTerm,
        boolean manual) {

    public static Builder of(String source) {
        return new Builder(source);
    }

    /** Fluent builder so each source only sets what it has. */
    public static final class Builder {
        private final String source;
        private String sourceDetail;
        private String title;
        private String company;
        private String location;
        private String url;
        private String description;
        private Instant postedAt;
        private boolean remote;
        private String salaryText;
        private String searchTerm;
        private boolean manual;

        private Builder(String source) { this.source = source; }

        public Builder detail(String v) { this.sourceDetail = v; return this; }
        public Builder title(String v) { this.title = v; return this; }
        public Builder company(String v) { this.company = v; return this; }
        public Builder location(String v) { this.location = v; return this; }
        public Builder url(String v) { this.url = v; return this; }
        public Builder description(String v) { this.description = v; return this; }
        public Builder posted(Instant v) { this.postedAt = v; return this; }
        public Builder remote(boolean v) { this.remote = v; return this; }
        public Builder salary(String v) { this.salaryText = v; return this; }
        public Builder term(String v) { this.searchTerm = v; return this; }
        public Builder manual(boolean v) { this.manual = v; return this; }

        public RawJob build() {
            return new RawJob(source, sourceDetail, title, company, location, url, description, postedAt,
                    remote, salaryText, searchTerm, manual);
        }
    }
}
