package com.dcc.cicd.repository;

import com.dcc.cicd.entity.JenkinsConnectionEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface JenkinsConnectionRepository extends JpaRepository<JenkinsConnectionEntity, String> {
    List<JenkinsConnectionEntity> findAllByOrderByNameAsc();
    List<JenkinsConnectionEntity> findAllByUserIdOrderByNameAsc(String userId);
    boolean existsByNameIgnoreCase(String name);
    boolean existsByNameIgnoreCaseAndIdNot(String name, String id);
    boolean existsByUserIdAndNameIgnoreCase(String userId, String name);
    boolean existsByUserIdAndNameIgnoreCaseAndIdNot(String userId, String name, String id);
}
