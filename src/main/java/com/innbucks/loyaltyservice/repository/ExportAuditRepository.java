package com.innbucks.loyaltyservice.repository;

import com.innbucks.loyaltyservice.entity.ExportAuditRecord;
import org.springframework.data.repository.Repository;

import java.util.Optional;

/**
 * The export record (V87). Save and read only, by shape: a row is never updated
 * or deleted (the table's trigger refuses both too). The filtered, paged read is
 * {@link ExportAuditSearch}, a fragment with no write either.
 */
public interface ExportAuditRepository extends Repository<ExportAuditRecord, Long>, ExportAuditSearch {

    ExportAuditRecord save(ExportAuditRecord record);

    Optional<ExportAuditRecord> findById(Long id);
}
