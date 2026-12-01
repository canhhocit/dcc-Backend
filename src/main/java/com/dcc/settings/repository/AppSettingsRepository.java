package com.dcc.settings.repository;

import com.dcc.settings.entity.AppSettingsEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AppSettingsRepository extends JpaRepository<AppSettingsEntity, Integer> {
}
