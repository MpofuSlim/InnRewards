package com.innbucks.loyaltyservice.repository;

import com.innbucks.loyaltyservice.entity.ExportAuditRecord;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.util.ArrayList;
import java.util.List;

/** {@link ExportAuditSearch} over the JPA criteria API: a predicate only for a filter that is set. */
class ExportAuditSearchImpl implements ExportAuditSearch {

    @PersistenceContext
    private EntityManager em;

    @Override
    public Page<ExportAuditRecord> search(Filter filter, int page, int size) {
        CriteriaBuilder cb = em.getCriteriaBuilder();

        CriteriaQuery<ExportAuditRecord> q = cb.createQuery(ExportAuditRecord.class);
        Root<ExportAuditRecord> root = q.from(ExportAuditRecord.class);
        q.where(where(cb, root, filter)).orderBy(cb.desc(root.get("startedAt")), cb.desc(root.get("id")));
        List<ExportAuditRecord> rows = em.createQuery(q)
                .setFirstResult(page * size)
                .setMaxResults(size)
                .getResultList();

        CriteriaQuery<Long> c = cb.createQuery(Long.class);
        Root<ExportAuditRecord> countRoot = c.from(ExportAuditRecord.class);
        c.select(cb.count(countRoot)).where(where(cb, countRoot, filter));
        long total = em.createQuery(c).getSingleResult();
        return new PageImpl<>(rows, PageRequest.of(page, size), total);
    }

    private static Predicate[] where(CriteriaBuilder cb, Root<ExportAuditRecord> root, Filter f) {
        List<Predicate> where = new ArrayList<>();
        if (f.from() != null) {
            where.add(cb.greaterThanOrEqualTo(root.get("startedAt"), f.from()));
        }
        if (f.to() != null) {
            where.add(cb.lessThan(root.get("startedAt"), f.to()));
        }
        if (f.callerUserId() != null) {
            where.add(cb.equal(root.get("callerUserId"), f.callerUserId()));
        }
        if (f.exportKind() != null) {
            where.add(cb.equal(root.get("exportKind"), f.exportKind()));
        }
        if (f.tenantId() != null) {
            where.add(cb.equal(root.get("tenantId"), f.tenantId()));
        }
        if (f.outcome() != null) {
            where.add(cb.equal(root.get("outcome"), f.outcome()));
        }
        return where.toArray(Predicate[]::new);
    }
}
