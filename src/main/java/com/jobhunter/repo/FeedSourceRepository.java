package com.jobhunter.repo;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.jobhunter.model.FeedSource;

public interface FeedSourceRepository extends JpaRepository<FeedSource, Long> {

    List<FeedSource> findByKindAndEnabledTrue(String kind);

    List<FeedSource> findByKindOrderByNameAsc(String kind);

    boolean existsByKindAndUrlIgnoreCase(String kind, String url);
}
