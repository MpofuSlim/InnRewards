package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.dto.RuntimeSwitchDtos;
import com.innbucks.loyaltyservice.entity.RuntimeSwitchChange;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.RuntimeSwitchChangeRepository;
import com.innbucks.loyaltyservice.security.CallerDetails;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** SUPER_ADMIN's runtime off-switches (V86): every change recorded, with who and why. */
class RuntimeSwitchServiceTest {

    private final RuntimeSwitchChangeRepository changes = mock(RuntimeSwitchChangeRepository.class);
    private final KillSwitches killSwitches = mock(KillSwitches.class);
    private final RuntimeSwitchService service = new RuntimeSwitchService(changes, killSwitches);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static UUID asSuperAdmin() {
        UUID id = UUID.randomUUID();
        var auth = new UsernamePasswordAuthenticationToken("ops@innbucks.co.zw", null,
                List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN")));
        auth.setDetails(new CallerDetails(null, null, null, id));
        SecurityContextHolder.getContext().setAuthentication(auth);
        return id;
    }

    @Test
    void aChange_isOneRow_withWhoWhenAndWhy_andReloadsTheGate() {
        UUID admin = asSuperAdmin();
        when(changes.save(any())).thenAnswer(inv -> inv.getArgument(0));
        RuntimeSwitchDtos.SwitchView view = service.set("transfers", false, "  <b>Bot wave</b> on transfers ");

        ArgumentCaptor<RuntimeSwitchChange> saved = ArgumentCaptor.forClass(RuntimeSwitchChange.class);
        verify(changes).save(saved.capture());
        assertThat(saved.getValue().getSwitchName()).isEqualTo("transfers");
        assertThat(saved.getValue().isEnabled()).isFalse();
        assertThat(saved.getValue().getReason()).isEqualTo("Bot wave on transfers");
        assertThat(saved.getValue().getChangedBy()).isEqualTo("ops@innbucks.co.zw");
        assertThat(saved.getValue().getChangedById()).isEqualTo(admin);
        assertThat(saved.getValue().getChangedAt()).isNotNull();
        assertThat(view.enabled()).isFalse();
        assertThat(view.pauses()).contains("POST /loyalty/transfer");
        // No transaction open in this test: the after-commit reload runs at once.
        verify(killSwitches).reload();
    }

    @Test
    void aBlankReason_orAnUnknownSwitch_isRefused_andRecordsNothing() {
        asSuperAdmin();
        assertThatThrownBy(() -> service.set("transfers", false, " <i></i> "))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("REASON_REQUIRED"));
        assertThatThrownBy(() -> service.set("Transfers", false, "a good reason"))
                .isInstanceOfSatisfying(LoyaltyException.class,
                        e -> assertThat(e.getCode()).isEqualTo("UNKNOWN_SWITCH"));
        verify(changes, never()).save(any());
    }

    @Test
    void theList_isAlwaysAllFive_andAnUnchangedSwitchIsOn() {
        RuntimeSwitchChange off = new RuntimeSwitchChange();
        off.setSwitchName("exports");
        off.setEnabled(false);
        off.setReason("scraping");
        off.setChangedBy("ops@innbucks.co.zw");
        off.setChangedAt(Instant.parse("2026-12-18T09:00:00Z"));
        when(changes.findLatestPerSwitch()).thenReturn(List.of(off));

        List<RuntimeSwitchDtos.SwitchView> views = service.list();
        assertThat(views).extracting(RuntimeSwitchDtos.SwitchView::name)
                .containsExactly("transfers", "adjustments", "exports", "voucherIssue", "customerMessages");
        assertThat(views).filteredOn(v -> !v.name().equals("exports"))
                .allSatisfy(v -> {
                    assertThat(v.enabled()).isTrue();
                    assertThat(v.changedBy()).isNull();
                });
        assertThat(views.get(2).enabled()).isFalse();
        assertThat(views.get(2).reason()).isEqualTo("scraping");
    }

    @Test
    void theHistory_isBounded_andFiltersByName() {
        service.history(null, 10_000);
        ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
        verify(changes).findAllByOrderByIdDesc(page.capture());
        assertThat(page.getValue().getPageSize()).isEqualTo(RuntimeSwitchService.MAX_HISTORY);
        service.history("adjustments", 0);
        verify(changes).findBySwitchNameOrderByIdDesc(eq("adjustments"), any());
        assertThatThrownBy(() -> service.history("nope", 5)).isInstanceOf(LoyaltyException.class);
    }
}
