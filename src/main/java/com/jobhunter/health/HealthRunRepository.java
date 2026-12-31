package com.jobhunter.health;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

/** The stored self-test results (HealthRun), newest first. */
public interface HealthRunRepository extends JpaRepository<HealthRun, Long> {

    List<HealthRun> findAllByOrderByRanAtDescIdDesc();
}
