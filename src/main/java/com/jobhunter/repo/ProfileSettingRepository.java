package com.jobhunter.repo;

import org.springframework.data.jpa.repository.JpaRepository;

import com.jobhunter.model.ProfileSetting;

/** Database access for search profiles. The id is the user's id (one profile per user). */
public interface ProfileSettingRepository extends JpaRepository<ProfileSetting, Long> {
}
