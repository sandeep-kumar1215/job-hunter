package com.jobhunter.research;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Longer texts from the workbook: the "Read me" sheets and each list's column headers. */
@Entity
@Table(name = "research_text")
public class ResearchText {

    /** e.g. "readme:SALESFORCE", "columns:SDE". */
    @Id
    @Column(name = "text_name", length = 80)
    private String name;

    @Column(name = "text_title", length = 200)
    private String title;

    @Column(name = "text_body", length = 200_000)
    private String body;

    public ResearchText() {}

    public ResearchText(String name, String title, String body) {
        this.name = name;
        this.title = title;
        this.body = body;
    }

    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public String getTitle() { return title; }
    public void setTitle(String v) { this.title = v; }
    public String getBody() { return body; }
    public void setBody(String v) { this.body = v; }
}
