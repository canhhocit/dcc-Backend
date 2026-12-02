package com.dcc.cloud.repository;

import com.dcc.cloud.entity.CloudConnectionEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface CloudConnectionRepository extends JpaRepository<CloudConnectionEntity, String> {
    List<CloudConnectionEntity> findAllByOrderByNameAsc();
    List<CloudConnectionEntity> findAllByLayerOrderByNameAsc(String layer);
    List<CloudConnectionEntity> findAllByProviderOrderByNameAsc(String provider);
    List<CloudConnectionEntity> findAllByLayerAndProviderOrderByNameAsc(String layer, String provider);
    List<CloudConnectionEntity> findAllByUserIdOrderByNameAsc(String userId);
    List<CloudConnectionEntity> findAllByUserIdAndLayerOrderByNameAsc(String userId, String layer);
    List<CloudConnectionEntity> findAllByUserIdAndProviderOrderByNameAsc(String userId, String provider);
    List<CloudConnectionEntity> findAllByUserIdAndLayerAndProviderOrderByNameAsc(String userId, String layer, String provider);
    boolean existsByNameIgnoreCase(String name);
    boolean existsByNameIgnoreCaseAndIdNot(String name, String id);
    boolean existsByUserIdAndNameIgnoreCase(String userId, String name);
    boolean existsByUserIdAndNameIgnoreCaseAndIdNot(String userId, String name, String id);
}
