/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.tenants.users;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.tenant.TenantMemberEvent;
import org.eclipse.dirigible.components.base.tenant.TenantUserForgetParticipant;
import org.eclipse.dirigible.components.tenants.domain.Tenant;
import org.eclipse.dirigible.components.tenants.domain.TenantProperties;
import org.eclipse.dirigible.components.tenants.domain.TenantStatus;
import org.eclipse.dirigible.components.tenants.service.TenantPropertiesService;
import org.eclipse.dirigible.components.tenants.service.TenantService;
import org.eclipse.dirigible.components.tenants.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

class TenantUserReplicaServiceTest {

    private static final String TENANT = "acme";
    private static final String DEFAULT_TENANT = "default-tenant";
    private static final String SIGN_IN = "2026-09-29T08:00:00Z";
    private static final String GRANTED_AT = "2026-09-30T10:00:00Z";

    private TenantUserRepository users;
    private TenantService tenants;
    private TenantPropertiesService properties;
    private UserService platformUsers;
    private TenantUserForgetParticipant forgetParticipant;
    private ApplicationEventPublisher events;
    private TenantUserReplicaService service;

    @AfterEach
    void switchTenantUsersOff() {
        Configuration.remove(DirigibleConfig.TENANT_USERS_ENABLED.getKey());
    }

    @BeforeEach
    void setUp() {
        Configuration.set(DirigibleConfig.TENANT_USERS_ENABLED.getKey(), "true");
        events = mock(ApplicationEventPublisher.class);
        users = mock(TenantUserRepository.class);
        tenants = mock(TenantService.class);
        when(tenants.findById(TENANT)).thenReturn(Optional.of(mock(Tenant.class)));
        when(users.findForUpdateByTenantIdAndEmail(any(), any())).thenReturn(Optional.empty());
        when(users.findByTenantIdAndStatusNotOrderByEmail(TENANT, TenantUserStatus.REMOVED)).thenReturn(List.of());
        properties = mock(TenantPropertiesService.class);
        when(properties.find(any())).thenReturn(Optional.empty());
        platformUsers = mock(UserService.class);
        org.eclipse.dirigible.components.base.tenant.Tenant defaultTenant = mock(org.eclipse.dirigible.components.base.tenant.Tenant.class);
        when(defaultTenant.getId()).thenReturn(DEFAULT_TENANT);
        when(tenants.findById(DEFAULT_TENANT)).thenReturn(Optional.of(mock(Tenant.class)));
        // A mock manager runs every TransactionTemplate callback inline.
        forgetParticipant = mock(TenantUserForgetParticipant.class);
        service = new TenantUserReplicaService(users, tenants, properties, platformUsers, List.of(forgetParticipant), defaultTenant,
                mock(PlatformTransactionManager.class), events);
    }

    @Test
    void anAppliedLiveUserIsAnnouncedAsASnapshotMember() {
        service.apply(TENANT, changed(user(" Ann@Example.com ", 6, "INVITED")));

        verify(events).publishEvent(new TenantMemberEvent(TenantMemberEvent.Kind.SNAPSHOT, TENANT, "ann@example.com", null));
    }

    @Test
    void anAppliedRemovedUserIsAnnouncedAsRemoved() {
        stored("ann@example.com", 5, TenantUserStatus.ASSIGNED);

        service.apply(TENANT, changed(user("ann@example.com", 6, "REMOVED")));

        verify(events).publishEvent(new TenantMemberEvent(TenantMemberEvent.Kind.REMOVED, TENANT, "ann@example.com", null));
    }

    @Test
    void anIgnoredSnapshotIsNotAnnounced() {
        stored("ann@example.com", 5, TenantUserStatus.ASSIGNED);

        service.apply(TENANT, changed(user("ann@example.com", 4, "INVITED")));

        verify(events, never()).publishEvent(any(Object.class));
    }

    @Test
    void aResyncAnnouncesTheRowsItTombstones() {
        TenantUser below = stored("below@example.com", 3, TenantUserStatus.ASSIGNED);
        when(users.findByTenantIdAndStatusNotOrderByEmail(TENANT, TenantUserStatus.REMOVED)).thenReturn(List.of(below));

        service.apply(TENANT, new TenantUserSync(true, 10L, List.of(), null));

        verify(events).publishEvent(new TenantMemberEvent(TenantMemberEvent.Kind.REMOVED, TENANT, "below@example.com", null));
    }

    @Test
    void nothingIsAnnouncedWhereTenantUsersManagementIsOff() {
        Configuration.remove(DirigibleConfig.TENANT_USERS_ENABLED.getKey());

        TenantUserSync.Result result = service.apply(TENANT, changed(user("ann@example.com", 6, "ASSIGNED")));

        assertEquals(1, result.applied());
        verifyNoInteractions(events);
    }

    @Test
    void aFailingAnnouncementNeverFailsTheApply() {
        org.mockito.Mockito.doThrow(new IllegalStateException("a listener failed"))
                           .when(events)
                           .publishEvent(any(Object.class));

        TenantUserSync.Result result =
                service.apply(TENANT, changed(user("ann@example.com", 6, "ASSIGNED"), user("bob@example.com", 6, "ASSIGNED")));

        assertEquals(2, result.applied());
    }

    @Test
    void aSnapshotStoresItsSeatLimitEvenWhenEveryUserIsIgnored() {
        stored("ann@example.com", 5, TenantUserStatus.ASSIGNED);

        TenantUserSync.Result result =
                service.apply(TENANT, new TenantUserSync(false, 4L, List.of(user("ann@example.com", 4, "INVITED")), 10));

        assertEquals(1, result.ignored());
        ArgumentCaptor<TenantProperties> saved = ArgumentCaptor.forClass(TenantProperties.class);
        verify(properties).save(saved.capture());
        assertEquals(TENANT, saved.getValue()
                                  .getTenantId());
        assertEquals(10, saved.getValue()
                              .getSeatLimit());
    }

    @Test
    void aSnapshotWithoutASeatLimitClearsTheStoredOne() {
        TenantProperties stored = new TenantProperties(TENANT);
        stored.setSeatLimit(10);
        when(properties.find(TENANT)).thenReturn(Optional.of(stored));

        service.apply(TENANT, changed(user("ann@example.com", 6, "ASSIGNED")));

        verify(properties).save(stored);
        assertNull(stored.getSeatLimit());
    }

    @Test
    void aSnapshotWithoutASeatLimitWritesNoPropertiesForATenantThatHasNone() {
        service.apply(TENANT, changed(user("ann@example.com", 6, "ASSIGNED")));

        verify(properties, never()).save(any());
    }

    @Test
    void anUnchangedSeatLimitIsNotWrittenAgain() {
        TenantProperties stored = new TenantProperties(TENANT);
        stored.setSeatLimit(10);
        when(properties.find(TENANT)).thenReturn(Optional.of(stored));

        service.apply(TENANT, new TenantUserSync(false, 6L, List.of(user("ann@example.com", 6, "ASSIGNED")), 10));

        verify(properties, never()).save(any());
        assertEquals(10, service.seatLimit(TENANT));
    }

    @Test
    void anInvalidSeatLimitIsRefusedBeforeAnythingIsWritten() {
        ResponseStatusException refused = assertThrows(ResponseStatusException.class,
                () -> service.apply(TENANT, new TenantUserSync(false, 6L, List.of(user("ann@example.com", 6, "ASSIGNED")), 0)));

        assertEquals(HttpStatus.BAD_REQUEST, refused.getStatusCode());
        verify(properties, never()).save(any());
    }

    @Test
    void aLowerRevisionIsIgnored() {
        TenantUser ann = stored("ann@example.com", 5, TenantUserStatus.ASSIGNED);

        TenantUserSync.Result result = service.apply(TENANT, changed(user("ann@example.com", 4, "INVITED")));

        assertEquals(0, result.applied());
        assertEquals(1, result.ignored());
        assertEquals(TenantUserStatus.ASSIGNED, ann.getStatus());
        assertEquals(5, ann.getRevision());
    }

    @Test
    void anEqualRevisionIsIgnored() {
        TenantUser ann = stored("ann@example.com", 5, TenantUserStatus.ASSIGNED);

        TenantUserSync.Result result = service.apply(TENANT, changed(user("ann@example.com", 5, "INVITED")));

        assertEquals(1, result.ignored());
        assertEquals(TenantUserStatus.ASSIGNED, ann.getStatus());
    }

    @Test
    void aHigherRevisionReplacesEveryFieldAndTheRolesAndKeepsTheSignIn() {
        TenantUser ann = stored("ann@example.com", 5, TenantUserStatus.INVITED);
        ann.setLastSignInAt(Instant.parse(SIGN_IN));
        ann.setLastErrorCode("FAILED");
        ann.setLastErrorMessage("the identity provider was down");
        ann.addRole("User", TenantUserRoleState.GRANTED);

        TenantUserSync.Snapshot snapshot = new TenantUserSync.Snapshot("Ann@Example.com ", 6L, "ASSIGNED",
                List.of(role("Owner", "ADDING", null, null), role("User", "REMOVING", "bob@acme.test", GRANTED_AT)), "bob@acme.test",
                "2026-09-20T08:00:00Z", "carol@acme.test", "2026-09-30T10:15:03Z", null);
        TenantUserSync.Result result = service.apply(TENANT, changed(snapshot));

        assertEquals(1, result.applied());
        assertEquals(TenantUserStatus.ASSIGNED, ann.getStatus());
        assertEquals(6, ann.getRevision());
        assertEquals("bob@acme.test", ann.getInvitedBy());
        assertEquals(Instant.parse("2026-09-20T08:00:00Z"), ann.getInvitedAt());
        assertEquals("carol@acme.test", ann.getLastChangedBy());
        assertEquals(Instant.parse("2026-09-30T10:15:03Z"), ann.getLastChangedAt());
        assertNull(ann.getLastErrorCode(), "a null lastError clears the code");
        assertNull(ann.getLastErrorMessage(), "and the message");
        assertEquals(Instant.parse(SIGN_IN), ann.getLastSignInAt(), "the application's own column survives the apply");
        assertEquals(2, ann.getRoles()
                           .size());
        TenantUserRole owner = role(ann, "Owner");
        assertEquals(TenantUserRoleState.ADDING, owner.getState());
        assertNull(owner.getGrantedBy());
        assertNull(owner.getGrantedAt());
        TenantUserRole user = role(ann, "User");
        assertEquals(TenantUserRoleState.REMOVING, user.getState());
        assertEquals("bob@acme.test", user.getGrantedBy());
        assertEquals(Instant.parse(GRANTED_AT), user.getGrantedAt());
        verify(users, never()).saveAndFlush(any());
    }

    @Test
    void theLastErrorIsStoredAsSent() {
        TenantUser ann = stored("ann@example.com", 5, TenantUserStatus.ASSIGNED);

        service.apply(TENANT, changed(new TenantUserSync.Snapshot("ann@example.com", 6L, "ASSIGNED", List.of(), null, null, null, null,
                new TenantUserSync.LastError("LAST_OWNER", "the tenant would have no owner"))));

        assertEquals("LAST_OWNER", ann.getLastErrorCode());
        assertEquals("the tenant would have no owner", ann.getLastErrorMessage());
    }

    @Test
    void removedDropsTheRolesAndKeepsTheRevision() {
        TenantUser ann = stored("ann@example.com", 5, TenantUserStatus.ASSIGNED);
        ann.addRole("User", TenantUserRoleState.GRANTED);

        service.apply(TENANT, changed(new TenantUserSync.Snapshot("ann@example.com", 7L, "REMOVED",
                List.of(role("User", "GRANTED", "bob@acme.test", GRANTED_AT)), null, null, "bob@acme.test", GRANTED_AT, null)));

        assertEquals(TenantUserStatus.REMOVED, ann.getStatus());
        assertEquals(7, ann.getRevision());
        assertTrue(ann.getRoles()
                      .isEmpty());
    }

    @Test
    void aLateOlderLiveSnapshotDoesNotReviveATombstone() {
        TenantUser ann = stored("ann@example.com", 7, TenantUserStatus.REMOVED);

        TenantUserSync.Result result = service.apply(TENANT, changed(user("ann@example.com", 6, "ASSIGNED")));

        assertEquals(1, result.ignored());
        assertEquals(TenantUserStatus.REMOVED, ann.getStatus());
    }

    @Test
    void aNewerLiveSnapshotRevivesATombstoneAndClearsTheSignIn() {
        TenantUser ann = stored("ann@example.com", 7, TenantUserStatus.REMOVED);
        ann.setLastSignInAt(Instant.parse(SIGN_IN));

        service.apply(TENANT, changed(user("ann@example.com", 8, "ASSIGNED")));

        assertEquals(TenantUserStatus.ASSIGNED, ann.getStatus());
        assertNull(ann.getLastSignInAt(), "a revived membership starts without the old sign-in");
    }

    @Test
    void aResyncTombstonesOnlyAbsentLiveRowsAtOrBelowItsRevision() {
        TenantUser below = stored("below@example.com", 3, TenantUserStatus.ASSIGNED);
        below.addRole("User", TenantUserRoleState.GRANTED);
        TenantUser above = stored("above@example.com", 12, TenantUserStatus.ASSIGNED);
        TenantUser named = stored("named@example.com", 9, TenantUserStatus.ASSIGNED);
        when(users.findByTenantIdAndStatusNotOrderByEmail(TENANT, TenantUserStatus.REMOVED)).thenReturn(List.of(above, below, named));

        TenantUserSync.Result result =
                service.apply(TENANT, new TenantUserSync(true, 10L, List.of(user("named@example.com", 10, "ASSIGNED")), null));

        assertEquals(1, result.removed());
        assertEquals(TenantUserStatus.REMOVED, below.getStatus());
        assertEquals(10, below.getRevision(), "the tombstone is stamped with the resync's revision");
        assertTrue(below.getRoles()
                        .isEmpty());
        assertEquals(TenantUserStatus.ASSIGNED, above.getStatus(), "a row written after the list was read is kept");
        assertEquals(12, above.getRevision());
        assertEquals(10, named.getRevision(), "a named user is applied, not tombstoned");
    }

    @Test
    void aResyncLeavesAnAbsentTombstoneUntouchedAndUncounted() {
        // The live-rows query does not return tombstones, so an absent one is never visited.
        TenantUserSync.Result result = service.apply(TENANT, new TenantUserSync(true, 10L, List.of(), null));

        assertEquals(0, result.removed());
        verify(users, never()).findForUpdateByTenantIdAndEmail(any(), any());
    }

    @Test
    void anUnknownRemovedUserIsStoredAsATombstone() {
        service.apply(TENANT, changed(user("gone@example.com", 3, "REMOVED")));

        verify(users).saveAndFlush(org.mockito.ArgumentMatchers.argThat(
                user -> user.getStatus() == TenantUserStatus.REMOVED && user.getRevision() == 3 && user.getEmail()
                                                                                                       .equals("gone@example.com")));
    }

    @Test
    void anInsertRaceIsRetriedOnceAgainstTheRowThatWon() {
        TenantUser winner = new TenantUser(TENANT, "ann@example.com");
        winner.setStatus(TenantUserStatus.ASSIGNED);
        winner.setRevision(5);
        when(users.findForUpdateByTenantIdAndEmail(TENANT, "ann@example.com")).thenReturn(Optional.empty(), Optional.of(winner));
        when(users.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("UK_DIRIGIBLE_TENANT_USERS_TENANT_EMAIL"));

        TenantUserSync.Result result = service.apply(TENANT, changed(user("ann@example.com", 4, "INVITED")));

        assertEquals(1, result.ignored(), "the retry compares revisions with the row that won");
        verify(users, times(1)).saveAndFlush(any());
        verify(users, times(2)).findForUpdateByTenantIdAndEmail(TENANT, "ann@example.com");
    }

    @Test
    void theLinesOfAnApplyNameNoPersonAtAnyLevel() {
        TenantUser winner = new TenantUser(TENANT, "ann.o'neil@example.com");
        winner.setStatus(TenantUserStatus.ASSIGNED);
        winner.setRevision(5);
        when(users.findForUpdateByTenantIdAndEmail(TENANT, "ann.o'neil@example.com")).thenReturn(Optional.empty(), Optional.of(winner));
        when(users.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("UK_DIRIGIBLE_TENANT_USERS_TENANT_EMAIL"));

        List<String> log = LogCapture.of(TenantUserReplicaService.class,
                () -> service.apply(TENANT, changed(user("Ann.O'Neil@Example.com", 4, "INVITED"))));

        assertEquals(3, log.size(), "the concurrent insert, the ignored snapshot and the summary: " + log);
        assertFalse(log.toString()
                       .toLowerCase()
                       .contains("example.com"),
                "a line of the apply holds the address: " + log);
    }

    @Test
    void aBadTenantIdIsA400() {
        ResponseStatusException refused =
                assertThrows(ResponseStatusException.class, () -> service.apply("-bad-", changed(user("ann@example.com", 1, "INVITED"))));
        assertEquals(HttpStatus.BAD_REQUEST, refused.getStatusCode());
    }

    @Test
    void anUnknownTenantIsA404() {
        ResponseStatusException refused =
                assertThrows(ResponseStatusException.class, () -> service.apply("nowhere", changed(user("ann@example.com", 1, "INVITED"))));
        assertEquals(HttpStatus.NOT_FOUND, refused.getStatusCode());
    }

    @Test
    void aTenantBeingDeprovisionedIsA409AndNothingIsWritten() {
        Tenant deprovisioning = mock(Tenant.class);
        when(deprovisioning.getStatus()).thenReturn(TenantStatus.DEPROVISIONING);
        when(tenants.findById(TENANT)).thenReturn(Optional.of(deprovisioning));

        Refusal refused = assertThrows(Refusal.class, () -> service.apply(TENANT, changed(user("ann@example.com", 1, "INVITED"))));

        assertEquals(HttpStatus.CONFLICT, refused.getStatus());
        assertEquals("application-core:refusals.tenantUsers.tenantDeprovisioning", refused.getMessageKey());
        verify(users, never()).findForUpdateByTenantIdAndEmail(any(), any());
    }

    @Test
    void anInvalidBodyIsA400BeforeAnythingIsWritten() {
        ResponseStatusException refused =
                assertThrows(ResponseStatusException.class, () -> service.apply(TENANT, changed(user("not-an-email", 1, "INVITED"))));
        assertEquals(HttpStatus.BAD_REQUEST, refused.getStatusCode());
        verify(users, never()).findForUpdateByTenantIdAndEmail(any(), any());
    }

    @Test
    void theStoredRevisionIsTheRepositoryMaximum() {
        when(users.findMaxRevision(TENANT)).thenReturn(42L);

        TenantUserSync.Result result = service.apply(TENANT, changed(user("ann@example.com", 4, "INVITED")));

        assertEquals(42L, result.storedRevision());
    }

    @Test
    void forgetDeletesALiveRowWithItsRoles() {
        when(users.deleteByTenantIdAndEmail(TENANT, "ann@example.com")).thenReturn(1L);

        service.forget(TENANT, " Ann@Example.com ");

        // the role rows go through the entity's cascade, which TenantUserSnapshotApiIT asserts on the table
        verify(users).deleteByTenantIdAndEmail(TENANT, "ann@example.com");
        verify(platformUsers).deleteUsersByTenantIdAndUsernameIgnoreCase(TENANT, "ann@example.com");
    }

    @Test
    void forgetLogsTheTenantAndTheCountsButNeverTheEmail() {
        when(users.deleteByTenantIdAndEmail(TENANT, "ann@example.com")).thenReturn(1L);
        Logger logger = (Logger) LoggerFactory.getLogger(TenantUserReplicaService.class);
        ListAppender<ILoggingEvent> log = new ListAppender<>();
        log.start();
        Level level = logger.getLevel();
        logger.setLevel(Level.INFO);
        logger.addAppender(log);
        try {
            service.forget(TENANT, " Ann@Example.com ");
        } finally {
            logger.detachAppender(log);
            logger.setLevel(level);
        }

        List<String> lines = log.list.stream()
                                     .map(ILoggingEvent::getFormattedMessage)
                                     .toList();
        assertEquals(List.of("Tenant [acme] forgot a person: deleted [1] replica user(s) and [0] platform user(s)"), lines);
        assertFalse(lines.stream()
                         .anyMatch(line -> line.toLowerCase()
                                               .contains("ann@example.com")),
                "a log line of the erasure holds the address");
    }

    @Test
    void forgetTellsEveryParticipantTheNormalizedEmail() {
        service.forget(TENANT, " Ann@Example.com ");

        verify(forgetParticipant).forget(TENANT, "ann@example.com");
    }

    @Test
    void forgetDeletesATombstone() {
        when(users.deleteByTenantIdAndEmail(TENANT, "ben@example.com")).thenReturn(1L);

        service.forget(TENANT, "ben@example.com");

        // deleted by tenant and email, whatever the status - never filtered on the live rows
        verify(users).deleteByTenantIdAndEmail(TENANT, "ben@example.com");
        verify(platformUsers).deleteUsersByTenantIdAndUsernameIgnoreCase(TENANT, "ben@example.com");
    }

    @Test
    void forgetOfAnUnknownEmailIsANoOp() {
        when(users.deleteByTenantIdAndEmail(TENANT, "ghost@example.com")).thenReturn(0L);

        service.forget(TENANT, "ghost@example.com");

        verify(users).deleteByTenantIdAndEmail(TENANT, "ghost@example.com");
    }

    @Test
    void forgetLeavesOtherUsersAndTheRevision() {
        service.forget(TENANT, "ann@example.com");

        verify(users).deleteByTenantIdAndEmail(TENANT, "ann@example.com");
        // no other row is read, written or re-stamped, and no revision is recomputed
        verifyNoMoreInteractions(users);
        verify(platformUsers).deleteUsersByTenantIdAndUsernameIgnoreCase(TENANT, "ann@example.com");
        verifyNoMoreInteractions(platformUsers);
    }

    @Test
    void forgetRefusesADeprovisioningTenant() {
        Tenant deprovisioning = mock(Tenant.class);
        when(deprovisioning.getStatus()).thenReturn(TenantStatus.DEPROVISIONING);
        when(tenants.findById(TENANT)).thenReturn(Optional.of(deprovisioning));

        Refusal refused = assertThrows(Refusal.class, () -> service.forget(TENANT, "ann@example.com"));

        assertEquals(HttpStatus.CONFLICT, refused.getStatus());
        assertEquals("application-core:refusals.tenantUsers.tenantDeprovisioning", refused.getMessageKey());
        verifyNoInteractions(users, platformUsers);
    }

    @Test
    void forgetRefusesAnUnknownTenantTheDefaultTenantAndANonEmail() {
        assertEquals(HttpStatus.NOT_FOUND,
                assertThrows(ResponseStatusException.class, () -> service.forget("nowhere", "ann@example.com")).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST,
                assertThrows(ResponseStatusException.class, () -> service.forget(DEFAULT_TENANT, "ann@example.com")).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST,
                assertThrows(ResponseStatusException.class, () -> service.forget(TENANT, "not-an-email")).getStatusCode());
        verifyNoInteractions(users, platformUsers);
    }

    private TenantUser stored(String email, long revision, TenantUserStatus status) {
        TenantUser user = new TenantUser(TENANT, email);
        user.setStatus(status);
        user.setRevision(revision);
        when(users.findForUpdateByTenantIdAndEmail(TENANT, email)).thenReturn(Optional.of(user));
        return user;
    }

    private static TenantUserSync changed(TenantUserSync.Snapshot... snapshots) {
        return new TenantUserSync(false, 1L, Arrays.asList(snapshots), null);
    }

    private static TenantUserSync.Snapshot user(String email, long revision, String status) {
        return new TenantUserSync.Snapshot(email, revision, status, List.of(), null, null, null, null, null);
    }

    private static TenantUserSync.RoleState role(String role, String state, String grantedBy, String grantedAt) {
        return new TenantUserSync.RoleState(role, state, grantedBy, grantedAt);
    }

    private static TenantUserRole role(TenantUser user, String name) {
        return user.getRoles()
                   .stream()
                   .filter(row -> row.getRole()
                                     .equals(name))
                   .findFirst()
                   .orElseThrow();
    }
}
