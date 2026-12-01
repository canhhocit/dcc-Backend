package com.dcc.cicd.repository;

import com.dcc.cicd.entity.DeployMonitorEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface DeployMonitorRepository extends JpaRepository<DeployMonitorEntity, String> {
    List<DeployMonitorEntity> findAllByOrderByNameAsc();
    boolean existsByNameIgnoreCase(String name);
    boolean existsByNameIgnoreCaseAndIdNot(String name, String id);
}
