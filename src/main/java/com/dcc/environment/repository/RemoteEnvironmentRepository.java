package com.dcc.environment.repository;

import com.dcc.environment.entity.RemoteEnvironmentEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RemoteEnvironmentRepository extends JpaRepository<RemoteEnvironmentEntity, String> {

    List<RemoteEnvironmentEntity> findAllByOrderByNameAsc();

    List<RemoteEnvironmentEntity> findAllByUserIdOrderByNameAsc(String userId);

    Optional<RemoteEnvironmentEntity> findByNameIgnoreCase(String name);

    boolean existsByNameIgnoreCase(String name);

    boolean existsByNameIgnoreCaseAndIdNot(String name, String id);

    boolean existsByUserIdAndNameIgnoreCase(String userId, String name);

    boolean existsByUserIdAndNameIgnoreCaseAndIdNot(String userId, String name, String id);
}
