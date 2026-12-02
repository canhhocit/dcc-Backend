package com.dcc.argocd.repository;

import com.dcc.argocd.entity.ArgoCdConnectionEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ArgoCdConnectionRepository extends JpaRepository<ArgoCdConnectionEntity, String> {
    List<ArgoCdConnectionEntity> findAllByOrderByNameAsc();
    List<ArgoCdConnectionEntity> findAllByUserIdOrderByNameAsc(String userId);
    boolean existsByNameIgnoreCase(String name);
    boolean existsByUserIdAndNameIgnoreCase(String userId, String name);
}
