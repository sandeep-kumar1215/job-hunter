package com.jobhunter.repo;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.jobhunter.model.SourceRun;

public interface SourceRunRepository extends JpaRepository<SourceRun, Long> {

    Optional<SourceRun> findFirstBySourceOrderByStartedAtDesc(String source);

    List<SourceRun> findTop50ByOrderByStartedAtDesc();

    List<SourceRun> findTop3BySourceOrderByStartedAtDesc(String source);

    /** The newest run of a source with this outcome, e.g. its last successful one ("ok"; health.SelfTestService). */
    Optional<SourceRun> findFirstBySourceAndOutcomeOrderByStartedAtDesc(String source, String outcome);
}
