package com.jobhunter.companies;

import java.util.List;

import org.springframework.stereotype.Component;

import com.jobhunter.source.JobSource;
import com.jobhunter.source.RawJob;

/**
 * Makes the company discovery one step of every refresh. RefreshService runs every JobSource one after the other,
 * the company feeds last, so a job system found here is read in the same refresh. This step adds no jobs itself
 * (fetch returns an empty list). "Check the next ... now" in Admin → Companies runs only this step, and All sources
 * shows its last run like any source's.
 */
@Component
public class CompanyDiscoveryStep implements JobSource {

    /** The step's name in All sources and in RefreshService.start(...). */
    public static final String NAME = "company-discovery";

    private final CompanyDiscovery discovery;

    public CompanyDiscoveryStep(CompanyDiscovery discovery) {
        this.discovery = discovery;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "Looks for the job system of the next " + discovery.perRun() + " companies per refresh that have a careers "
                + "page but no feed yet (one request each); a system the app reads is read from then on, in the same "
                + "refresh (Admin → Companies)";
    }

    @Override
    public List<RawJob> fetch() throws InterruptedException {
        discovery.checkNextBatch();
        return List.of();
    }
}
