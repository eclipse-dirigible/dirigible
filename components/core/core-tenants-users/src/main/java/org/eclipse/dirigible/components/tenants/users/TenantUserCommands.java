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

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.http.roles.ApplicationRoles;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * The tenant Owner's three commands - invite a person with roles, set a member's roles, remove a
 * member - each one published change request.
 *
 * <p>
 * The input shape is checked here for real. The business rules - already a member, a change in
 * flight, a stale screen, no change, the last owner, no free seat - are checked against the replica
 * only to answer the Owner at once: the provisioning system decides them again, so a check passed
 * here is no promise. Nothing is written here; the replica changes when the provisioning system
 * reports what it did.
 */
@Service
@Conditional(TenantUsersEnabledCondition.class)
class TenantUserCommands {

    /** The replica. */
    private final TenantUserReplicaService replica;

    /** The publisher. */
    private final TenantUserChangePublisher publisher;

    /** The access rules. */
    private final TenantUsersAccess access;

    /** The roles an Owner may give. */
    private final TenantUserRoles roles;

    /**
     * Instantiates the commands.
     *
     * @param replica the replica
     * @param publisher the publisher
     * @param access the access rules
     * @param roles the roles an Owner may give
     */
    TenantUserCommands(TenantUserReplicaService replica, TenantUserChangePublisher publisher, TenantUsersAccess access,
            TenantUserRoles roles) {
        this.replica = replica;
        this.publisher = publisher;
        this.access = access;
        this.roles = roles;
    }

    /**
     * Invites a person into the tenant with one or more roles.
     *
     * @param tenantId the session's tenant
     * @param body the person and roles
     * @return the accepted request
     */
    Accepted invite(String tenantId, Invite body) {
        String email = requireEmail(body == null ? null : body.email());
        List<String> roles = requireRoles(body == null ? null : body.roles());
        replica.find(tenantId, email)
               .ifPresent(user -> {
                   if (isMember(user)) {
                       throw conflict("ALREADY_MEMBER", "application-core:refusals.tenantUsers.alreadyMember",
                               "This person is already a member - change their roles instead.");
                   }
                   if (inProgress(user)) {
                       throw requestPending();
                   }
               });
        requireFreeSeat(tenantId, email);
        return publish(tenantId, TenantUserChangeRequest.Action.INVITE, email, roles, null);
    }

    /**
     * Sets a member's roles - adding and removing in one change.
     *
     * @param tenantId the session's tenant
     * @param id the user id
     * @param body the desired roles and the revision the screen showed
     * @return the accepted request
     */
    Accepted setRoles(String tenantId, long id, RolesChange body) {
        List<String> roles = requireRoles(body == null ? null : body.roles());
        long expectedRevision = requireRevision(body == null ? null : body.expectedRevision());
        TenantUserView user = requireUser(tenantId, id);
        if (inProgress(user)) {
            throw requestPending();
        }
        if (!isMember(user)) {
            throw conflict("NOT_A_MEMBER", "application-core:refusals.tenantUsers.notAMember",
                    "This person is not a member whose roles can be changed.");
        }
        requireRevisionMatches(user, expectedRevision);
        if (granted(user).equals(Set.copyOf(roles))) {
            throw conflict("NO_CHANGE", "application-core:refusals.tenantUsers.noChange", "This person already has exactly these roles.");
        }
        if (!roles.contains(ApplicationRoles.OWNER)) {
            requireAnotherOwner(tenantId, user);
        }
        return publish(tenantId, TenantUserChangeRequest.Action.UPDATE_ROLES, user.email(), roles, expectedRevision);
    }

    /**
     * Removes a member from the tenant - or dismisses a failed invitation.
     *
     * @param tenantId the session's tenant
     * @param id the user id
     * @param body the revision the screen showed
     * @return the accepted request
     */
    Accepted remove(String tenantId, long id, Removal body) {
        long expectedRevision = requireRevision(body == null ? null : body.expectedRevision());
        TenantUserView user = requireUser(tenantId, id);
        // Removing a failed row is the Dismiss: there is nothing in flight and nothing held to protect.
        if (!TenantUserStatus.FAILED.name()
                                    .equals(user.status())) {
            if (inProgress(user)) {
                throw requestPending();
            }
            requireRevisionMatches(user, expectedRevision);
            requireAnotherOwner(tenantId, user);
        }
        return publish(tenantId, TenantUserChangeRequest.Action.REMOVE, user.email(), null, expectedRevision);
    }

    private Accepted publish(String tenantId, TenantUserChangeRequest.Action action, String email, List<String> roles,
            Long expectedRevision) {
        String requestId = UUID.randomUUID()
                               .toString();
        publisher.publish(
                new TenantUserChangeRequest(requestId, TenantUserChangeRequest.TYPE, TenantUserChangeRequest.VERSION, action, tenantId,
                        DirigibleConfig.APP_ID.getStringValue(), email, roles, expectedRevision, access.requestedBy(), Instant.now()
                                                                                                                              .toString()));
        return new Accepted(requestId);
    }

    private static String requireEmail(String raw) {
        String email = raw == null ? "" : TenantUserRules.normalize(raw);
        if (!TenantUserRules.isEmail(email)) {
            throw TenantUsersException.refused("INVALID_EMAIL",
                    Refusal.badRequest("application-core:refusals.tenantUsers.invalidEmail", "Enter a valid email address.")
                           .about("email"));
        }
        return email;
    }

    /**
     * The desired roles, trimmed, sorted and without duplicates - each one a role the application
     * offers (#8728).
     */
    private List<String> requireRoles(List<String> raw) {
        List<String> offered = roles.names();
        Set<String> desired = new TreeSet<>();
        for (String role : raw == null ? List.<String>of() : raw) {
            String trimmed = role == null ? "" : role.trim();
            if (!offered.contains(trimmed)) {
                throw TenantUsersException.refused("INVALID_ROLE",
                        Refusal.badRequest("application-core:refusals.tenantUsers.invalidRole",
                                "Choose one of the offered roles: {offered}.", "offered", String.join(", ", offered))
                               .about("roles"));
            }
            desired.add(trimmed);
        }
        if (desired.isEmpty()) {
            throw TenantUsersException.refused("NO_ROLES",
                    Refusal.badRequest("application-core:refusals.tenantUsers.noRoles", "Choose at least one role.")
                           .about("roles"));
        }
        return List.copyOf(desired);
    }

    private static long requireRevision(Long expectedRevision) {
        if (expectedRevision == null) {
            throw TenantUsersException.refused("BAD_REQUEST",
                    Refusal.badRequest("application-core:refusals.tenantUsers.revisionRequired",
                            "The request names no revision of this person. Reload the list and try again.")
                           .about("expectedRevision"));
        }
        return expectedRevision;
    }

    private TenantUserView requireUser(String tenantId, long id) {
        return replica.find(tenantId, id)
                      .filter(user -> !TenantUserStatus.REMOVED.name()
                                                               .equals(user.status()))
                      .orElseThrow(() -> new TenantUsersException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND",
                              "There is no user [" + id + "] in this tenant"));
    }

    private static void requireRevisionMatches(TenantUserView user, long expectedRevision) {
        if (user.revision() != expectedRevision) {
            throw conflict("STALE_REVISION", "application-core:refusals.tenantUsers.staleRevision",
                    "This person changed since the list was loaded. Reload and try again.");
        }
    }

    /** Refuses to take the Owner role away from the only member who holds it. */
    private void requireAnotherOwner(String tenantId, TenantUserView user) {
        if (!granted(user).contains(ApplicationRoles.OWNER)) {
            return;
        }
        boolean another = replica.list(tenantId, false)
                                 .stream()
                                 .anyMatch(other -> !Objects.equals(other.id(), user.id())
                                         && granted(other).contains(ApplicationRoles.OWNER));
        if (!another) {
            throw conflict("LAST_OWNER", "application-core:refusals.tenantUsers.lastOwner",
                    "This person is the only owner of the tenant. Make someone else an owner first.");
        }
    }

    /**
     * Refuses an invitation while every seat of the tenant is taken (#8593): its users {@code PENDING},
     * {@code INVITED} or {@code ASSIGNED}, the invitee left out, at or above the seat limit the
     * provisioning system set. Only an invitation takes a seat - a role change or a removal is never
     * refused for seats, and a limit lowered below the users removes nobody.
     */
    private void requireFreeSeat(String tenantId, String email) {
        Integer seatLimit = replica.seatLimit(tenantId);
        if (seatLimit == null) {
            return;
        }
        long taken = replica.list(tenantId, false)
                            .stream()
                            .filter(user -> !email.equals(user.email()))
                            .filter(TenantUserCommands::takesSeat)
                            .count();
        if (taken >= seatLimit) {
            throw conflict("SEAT_LIMIT", "application-core:refusals.tenantUsers.seatLimit",
                    "Every seat of this tenant is taken. Remove someone to free a seat, or ask your administrator for more seats.");
        }
    }

    /** A user takes a seat while they hold or are being given roles - pending, invited or assigned. */
    static boolean takesSeat(TenantUserView user) {
        return TenantUserStatus.PENDING.name()
                                       .equals(user.status())
                || isMember(user);
    }

    private static boolean isMember(TenantUserView user) {
        return TenantUserStatus.INVITED.name()
                                       .equals(user.status())
                || TenantUserStatus.ASSIGNED.name()
                                            .equals(user.status());
    }

    /** A change is in progress while the user is pending or any role is being added or removed. */
    private static boolean inProgress(TenantUserView user) {
        return TenantUserStatus.PENDING.name()
                                       .equals(user.status())
                || user.roles()
                       .stream()
                       .anyMatch(role -> !TenantUserRoleState.GRANTED.name()
                                                                     .equals(role.state()));
    }

    private static Set<String> granted(TenantUserView user) {
        return user.roles()
                   .stream()
                   .filter(role -> TenantUserRoleState.GRANTED.name()
                                                              .equals(role.state()))
                   .map(TenantUserSync.RoleState::role)
                   .collect(Collectors.toSet());
    }

    private static TenantUsersException requestPending() {
        return conflict("REQUEST_PENDING", "application-core:refusals.tenantUsers.requestPending",
                "A change for this person is still in progress. Wait for it to finish.");
    }

    private static TenantUsersException conflict(String reason, String messageKey, String text) {
        return TenantUsersException.refused(reason, Refusal.conflict(messageKey, text));
    }

    /**
     * An invitation.
     *
     * @param email the person
     * @param roles the roles to give them
     */
    record Invite(String email, List<String> roles) {
    }

    /**
     * A change of a member's roles.
     *
     * @param roles the roles they should hold
     * @param expectedRevision their revision as the screen showed it
     */
    record RolesChange(List<String> roles, Long expectedRevision) {
    }

    /**
     * A removal.
     *
     * @param expectedRevision the user's revision as the screen showed it
     */
    record Removal(Long expectedRevision) {
    }

    /**
     * An accepted command.
     *
     * @param requestId the id of the published request - for logs and support
     */
    record Accepted(String requestId) {
    }
}
