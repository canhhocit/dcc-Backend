package com.dcc.cicd.repository;

import com.dcc.cicd.entity.JenkinsConnectionEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface JenkinsConnectionRepository extends JpaRepository<JenkinsConnectionEntity, String> {
    List<JenkinsConnectionEntity> findAllByOrderByNameAsc();
    boolean existsByNameIgnoreCase(String name);
    boolean existsByNameIgnoreCaseAndIdNot(String name, String id);
}
