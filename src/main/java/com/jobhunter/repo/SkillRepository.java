package com.jobhunter.repo;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.jobhunter.model.Skill;

/** Database access for skills. Every query names the user: each user has his own list. */
public interface SkillRepository extends JpaRepository<Skill, Long> {

    Optional<Skill> findByUserIdAndKeyName(Long userId, String keyName);

    Optional<Skill> findByIdAndUserId(Long id, Long userId);

    List<Skill> findByUserIdOrderByWeightDescNameAsc(Long userId);

    boolean existsByUserId(Long userId);

    long countByUserId(Long userId);

    /** Core skills of every user: the catalogue collects job titles that fit anybody (MatchService.titleLooksRelevant). */
    List<Skill> findByCoreTrue();

    /** Skills from the single-user version that the migration has not given to the admin yet. */
    List<Skill> findByUserIdIsNull();
}
