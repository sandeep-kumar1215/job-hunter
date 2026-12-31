package com.jobhunter.research;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Database access for the users' own Company-list statuses. */
public interface ResearchStatusRepository extends JpaRepository<ResearchStatus, Long> {

    List<ResearchStatus> findByUserId(Long userId);

    Optional<ResearchStatus> findByUserIdAndRowId(Long userId, Long rowId);

    boolean existsByUserIdAndRowId(Long userId, Long rowId);

    long countByRowId(Long rowId);

    /** Everybody's statuses for the companies of one list (what deleting the list removes). */
    @Query("select count(s) from ResearchStatus s where s.rowId in (select r.id from ResearchRow r where r.listId = :listId)")
    long countForList(@Param("listId") Long listId);

    /** Everybody's statuses for these rows (the companies left the workbook). */
    @Modifying
    @Query("delete from ResearchStatus s where s.rowId in :rowIds")
    int deleteForRows(@Param("rowIds") Collection<Long> rowIds);

    /** One user's statuses for these rows. */
    @Modifying
    @Query("delete from ResearchStatus s where s.userId = :userId and s.rowId in :rowIds")
    int deleteForUserAndRows(@Param("userId") Long userId, @Param("rowIds") Collection<Long> rowIds);
}
