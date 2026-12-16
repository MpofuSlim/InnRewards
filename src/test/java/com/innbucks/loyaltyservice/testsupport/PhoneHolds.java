package com.innbucks.loyaltyservice.testsupport;

import com.innbucks.loyaltyservice.config.LoyaltyMetrics;
import com.innbucks.loyaltyservice.entity.PhoneHold;
import com.innbucks.loyaltyservice.repository.LoyaltyUserRepository;
import com.innbucks.loyaltyservice.repository.PhoneHoldRepository;
import com.innbucks.loyaltyservice.service.LoyaltySessionService;
import com.innbucks.loyaltyservice.service.PhoneHoldService;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Phone holds (V82) for unit tests that build services by hand: a mocked
 * {@link PhoneHoldRepository} backed by a set with the real statements'
 * semantics (insert-if-absent answers 1 or 0, delete answers 1 or 0), and a
 * real {@link PhoneHoldService} over it.
 */
public final class PhoneHolds {

    /** The held phones; tests may read it or put a phone in it directly. */
    public final Set<String> held = new HashSet<>();
    public final PhoneHoldRepository repository = mock(PhoneHoldRepository.class);
    public final LoyaltySessionService sessions = mock(LoyaltySessionService.class);
    public final PhoneHoldService service;

    public PhoneHolds(LoyaltyUserRepository users) {
        this(users, mock(LoyaltyMetrics.class));
    }

    public PhoneHolds(LoyaltyUserRepository users, LoyaltyMetrics metrics) {
        when(repository.insertIfAbsent(any(), any(), any(), any(), any(), any()))
                .thenAnswer(inv -> held.add(inv.getArgument(0)) ? 1 : 0);
        when(repository.deleteByPhone(any())).thenAnswer(inv -> held.remove((String) inv.getArgument(0)) ? 1 : 0);
        when(repository.existsById(any())).thenAnswer(inv -> held.contains((String) inv.getArgument(0)));
        when(repository.findAllById(anyIterable())).thenAnswer(inv -> {
            List<PhoneHold> found = new java.util.ArrayList<>();
            for (Object phone : (Iterable<?>) inv.getArgument(0)) {
                if (held.contains((String) phone)) {
                    PhoneHold h = new PhoneHold();
                    h.setPhoneNumber((String) phone);
                    h.setKind(PhoneHold.Kind.MANUAL);
                    found.add(h);
                }
            }
            return found;
        });
        this.service = new PhoneHoldService(repository, users, sessions, metrics);
    }
}
