package com.innbucks.loyaltyservice.repository;

import com.innbucks.loyaltyservice.entity.Voucher;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.springframework.data.jpa.domain.Specification;

import java.math.BigDecimal;
import java.util.List;

/** Spring Data picks this up as the {@link VoucherReportQueries} fragment of
 *  {@link VoucherRepository} by its {@code Impl} suffix. */
public class VoucherReportQueriesImpl implements VoucherReportQueries {

    @PersistenceContext
    private EntityManager em;

    @Override
    public List<Object[]> summaryByStatus(Specification<Voucher> spec) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<Object[]> cq = cb.createQuery(Object[].class);
        Root<Voucher> v = cq.from(Voucher.class);
        Predicate where = spec == null ? null : spec.toPredicate(v, cq, cb);
        cq.multiselect(v.get("status"), cb.count(v),
                        cb.coalesce(cb.sum(v.<BigDecimal>get("baseValue")), BigDecimal.ZERO))
                .groupBy(v.get("status"));
        if (where != null) {
            cq.where(where);
        }
        return em.createQuery(cq).getResultList();
    }

    @Override
    public List<Voucher> exportPage(Specification<Voucher> spec, java.time.Instant beforeIssuedAt,
                                    java.util.UUID beforeId, int offset, int limit) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<Voucher> cq = cb.createQuery(Voucher.class);
        Root<Voucher> v = cq.from(Voucher.class);
        java.util.List<Predicate> where = new java.util.ArrayList<>();
        Predicate filter = spec == null ? null : spec.toPredicate(v, cq, cb);
        if (filter != null) {
            where.add(filter);
        }
        if (beforeIssuedAt != null && beforeId != null) {
            where.add(cb.or(
                    cb.lessThan(v.<java.time.Instant>get("issuedAt"), beforeIssuedAt),
                    cb.and(cb.equal(v.get("issuedAt"), beforeIssuedAt),
                            cb.lessThan(v.<java.util.UUID>get("id"), beforeId))));
        }
        cq.select(v).where(where.toArray(Predicate[]::new))
                .orderBy(cb.desc(v.get("issuedAt")), cb.desc(v.get("id")));
        return em.createQuery(cq).setFirstResult(offset).setMaxResults(limit).getResultList();
    }
}
