package com.dcc.cicd.repository;

import com.dcc.cicd.entity.DeployMonitorEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface DeployMonitorRepository extends JpaRepository<DeployMonitorEntity, String> {
    List<DeployMonitorEntity> findAllByOrderByNameAsc();
    List<DeployMonitorEntity> findAllByUserIdOrderByNameAsc(String userId);
    boolean existsByNameIgnoreCase(String name);
    boolean existsByNameIgnoreCaseAndIdNot(String name, String id);
    boolean existsByUserIdAndNameIgnoreCase(String userId, String name);
    boolean existsByUserIdAndNameIgnoreCaseAndIdNot(String userId, String name, String id);
}
