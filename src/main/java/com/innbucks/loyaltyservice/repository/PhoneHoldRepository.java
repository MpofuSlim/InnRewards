package com.innbucks.loyaltyservice.repository;

import com.innbucks.loyaltyservice.entity.PhoneHold;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.UUID;

public interface PhoneHoldRepository extends JpaRepository<PhoneHold, String> {

    /**
     * Places a hold unless one is already there: 1 when this call placed it, 0
     * when the phone was already held (the first hold's kind and note stay). One
     * statement, so two holds at once never collide on the primary key.
     */
    @Modifying
    @Query(value = """
            INSERT INTO phone_holds (phone_number, kind, held_at, held_by, tenant_id, note)
            VALUES (:phone, :kind, :heldAt, :heldBy, :tenantId, :note)
            ON CONFLICT (phone_number) DO NOTHING""", nativeQuery = true)
    int insertIfAbsent(@Param("phone") String phone, @Param("kind") String kind,
                       @Param("heldAt") Instant heldAt, @Param("heldBy") String heldBy,
                       @Param("tenantId") UUID tenantId, @Param("note") String note);

    /** Lifts the hold: 1 when there was one. */
    @Modifying
    @Query("delete from PhoneHold h where h.phoneNumber = :phone")
    int deleteByPhone(@Param("phone") String phone);
}
