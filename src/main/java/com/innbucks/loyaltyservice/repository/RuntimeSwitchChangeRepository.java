package com.innbucks.loyaltyservice.repository;

import com.innbucks.loyaltyservice.entity.RuntimeSwitchChange;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.util.List;

/**
 * The runtime off-switches' changes (V86). Save and read only, by shape: a
 * change is never updated or deleted (the table's trigger refuses both too).
 */
public interface RuntimeSwitchChangeRepository extends Repository<RuntimeSwitchChange, Long> {

    RuntimeSwitchChange save(RuntimeSwitchChange change);

    /** The latest row of every switch that has one: the current state. One query. */
    @Query(nativeQuery = true, value = """
            SELECT DISTINCT ON (switch_name) *
              FROM runtime_switch_changes
             ORDER BY switch_name, id DESC
            """)
    List<RuntimeSwitchChange> findLatestPerSwitch();

    /** Every change, newest first. */
    List<RuntimeSwitchChange> findAllByOrderByIdDesc(Pageable pageable);

    /** One switch's changes, newest first. */
    List<RuntimeSwitchChange> findBySwitchNameOrderByIdDesc(String switchName, Pageable pageable);
}
