package com.jobhunter.service;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Service;

import com.jobhunter.source.RawJob;
import com.jobhunter.source.community.PostParser;

/** Turns text you paste (WhatsApp channel messages, a friend's forward, an e-mail) into tracked jobs. */
@Service
public class PasteService {

    private final IngestService ingest;

    public PasteService(IngestService ingest) {
        this.ingest = ingest;
    }

    public IngestService.Result paste(String text, String from) {
        List<RawJob> raws = new ArrayList<>();
        String label = from == null || from.isBlank() ? "pasted" : from.trim();
        for (String msg : PostParser.splitMessages(text)) {
            PostParser.Post p = PostParser.parse(msg);
            if (p.links().isEmpty()) continue; // nothing to apply to
            // One job per message: its first web link, or its e-mail address when it has no web link
            String link = p.links().stream().filter(l -> !l.startsWith("mailto:")).findFirst().orElse(p.links().get(0));
            raws.add(RawJob.of("paste").detail(label)
                    .title(p.title().isBlank() ? "Job from " + label : p.title())
                    .company(p.company())
                    .location(p.location())
                    .url(link)
                    .description(p.text())
                    .manual(true)
                    .build());
        }
        return ingest.ingest(raws);
    }
}
