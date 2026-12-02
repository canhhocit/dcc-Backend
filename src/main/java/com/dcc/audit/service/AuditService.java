package com.dcc.audit.service;

import com.dcc.audit.dto.AuditLogDto;
import com.dcc.audit.dto.AuditPageDto;
import com.dcc.audit.entity.AuditLogEntity;
import com.dcc.audit.repository.AuditLogRepository;
import jakarta.persistence.criteria.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);
    private static final int MAX_MESSAGE_LENGTH = 1000;
    private static final int MAX_PAGE_SIZE = 100;

    private final AuditLogRepository auditLogRepository;
    private final boolean enabled;

    public AuditService(AuditLogRepository auditLogRepository) {
        this(auditLogRepository, true);
    }

    @Autowired
    public AuditService(
            AuditLogRepository auditLogRepository,
            @Value("${dcc.audit.enabled:false}") boolean enabled
    ) {
        this.auditLogRepository = auditLogRepository;
        this.enabled = enabled;
    }

    @Transactional
    public void record(String action, String targetType, String targetId, String status, String message) {
        if (!enabled) {
            return;
        }
        String safeAction = sanitize(action, "UNKNOWN", 100);
        String safeTargetType = sanitize(targetType, "SYSTEM", 100);
        String safeTargetId = targetId == null ? null : truncate(targetId.trim(), 255);
        String safeStatus = sanitize(status, "SUCCESS", 50).toUpperCase(Locale.ROOT);
        String safeMessage = message == null ? "" : truncate(message.trim(), MAX_MESSAGE_LENGTH);

        AuditLogEntity entity = new AuditLogEntity(
                Instant.now().toString(),
                safeAction,
                safeTargetType,
                safeTargetId,
                safeStatus,
                safeMessage
        );
        auditLogRepository.save(entity);
        log.debug("Audit recorded: action={} targetType={} targetId={} status={}",
                safeAction, safeTargetType, safeTargetId, safeStatus);
    }

    @Transactional(readOnly = true)
    public AuditPageDto query(int page, int size, String action, String status) {
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, MAX_PAGE_SIZE));

        Specification<AuditLogEntity> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (action != null && !action.isBlank()) {
                predicates.add(cb.equal(cb.upper(root.get("action")), action.trim().toUpperCase(Locale.ROOT)));
            }
            if (status != null && !status.isBlank()) {
                predicates.add(cb.equal(cb.upper(root.get("status")), status.trim().toUpperCase(Locale.ROOT)));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        PageRequest pageable = PageRequest.of(
                safePage,
                safeSize,
                Sort.by(Sort.Order.desc("timestamp"), Sort.Order.desc("id"))
        );

        Page<AuditLogEntity> result = auditLogRepository.findAll(spec, pageable);
        List<AuditLogDto> items = result.getContent().stream()
                .map(this::toDto)
                .toList();

        return new AuditPageDto(
                items,
                result.getNumber(),
                result.getSize(),
                result.getTotalElements(),
                result.getTotalPages()
        );
    }

    private AuditLogDto toDto(AuditLogEntity entity) {
        Instant parsedTimestamp;
        try {
            parsedTimestamp = Instant.parse(entity.getTimestamp());
        } catch (Exception ex) {
            parsedTimestamp = Instant.EPOCH;
        }
        return new AuditLogDto(
                entity.getId(),
                parsedTimestamp,
                entity.getAction(),
                entity.getTargetType(),
                entity.getTargetId(),
                entity.getStatus(),
                entity.getMessage()
        );
    }

    private String sanitize(String value, String fallback, int maxLen) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return truncate(value.trim(), maxLen);
    }

    private String truncate(String value, int maxLen) {
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }
}
