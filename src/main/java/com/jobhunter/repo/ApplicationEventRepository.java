package com.jobhunter.repo;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.jobhunter.model.ApplicationEvent;

/** Database access for application timelines. Every query names the user: each user sees only his own events. */
public interface ApplicationEventRepository extends JpaRepository<ApplicationEvent, Long> {

    List<ApplicationEvent> findByUserIdAndJobIdOrderByOccurredAtDesc(Long userId, Long jobId);

    List<ApplicationEvent> findByUserIdAndJobIdInOrderByOccurredAtDesc(Long userId, Collection<Long> jobIds);

    /** The user's e-mails that could not be linked to an application ("Other application e-mails"), newest first. */
    List<ApplicationEvent> findTop50ByUserIdAndJobIdIsNullOrderByOccurredAtDesc(Long userId);

    /** Gives the single-user version's events (no owner yet) to the admin. */
    @Modifying
    @Query("update ApplicationEvent e set e.userId = :userId where e.userId is null")
    int assignOwnerless(@Param("userId") Long userId);
}
