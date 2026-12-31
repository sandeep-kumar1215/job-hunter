package com.jobhunter.repo;

import org.springframework.data.jpa.repository.JpaRepository;

import com.jobhunter.model.AppSetting;

public interface AppSettingRepository extends JpaRepository<AppSetting, String> {
}
