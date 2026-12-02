package com.dcc.settings.repository;

import com.dcc.settings.entity.UserSettingsEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserSettingsRepository extends JpaRepository<UserSettingsEntity, String> {
}
