package com.innbucks.loyaltyservice.repository;

import com.innbucks.loyaltyservice.entity.ExportAuditRecord;
import org.springframework.data.domain.Page;

import java.time.Instant;
import java.util.UUID;

/**
 * The export record's one read: newest first (started_at, then id), every
 * filter optional and combined with AND. Read only; no sort is taken from the
 * request.
 */
public interface ExportAuditSearch {

    /** What to look for; every field optional. {@code to} is exclusive. */
    record Filter(Instant from, Instant to, UUID callerUserId, String exportKind, UUID tenantId, String outcome) {
    }

    Page<ExportAuditRecord> search(Filter filter, int page, int size);
}
