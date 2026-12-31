package com.jobhunter.companies;

import java.io.IOException;

import org.springframework.stereotype.Component;

import com.jobhunter.util.Http;

/** The app's CareersPageReader: one plain GET through util/Http, the same way "Add company" reads a careers page. */
@Component
public class LiveCareersPageReader implements CareersPageReader {

    @Override
    public Http.Page read(String url) throws IOException, InterruptedException {
        return Http.page(url);
    }
}
