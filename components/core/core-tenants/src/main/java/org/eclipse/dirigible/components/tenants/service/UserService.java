/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.tenants.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.dirigible.components.security.domain.Role;
import org.eclipse.dirigible.components.security.service.RoleService;
import org.eclipse.dirigible.components.tenants.domain.Tenant;
import org.eclipse.dirigible.components.tenants.domain.User;
import org.eclipse.dirigible.components.tenants.domain.UserRoleAssignment;
import org.eclipse.dirigible.components.tenants.exceptions.TenantNotFoundException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * The Class UserService.
 */
@Service
public class UserService {

    /** The tenant service. */
    private final TenantService tenantService;

    /** The role service. */
    private final RoleService roleService;

    /** The user repository. */
    private final UserRepository userRepository;

    /** The password encoder. */
    private final BCryptPasswordEncoder passwordEncoder;

    /** The assignment repository. */
    private final UserRoleAssignmentRepository assignmentRepository;

    /** One transaction for a user and its role assignments. */
    private final TransactionTemplate transactions;

    /**
     * Instantiates a new user service.
     *
     * @param tenantService the tenant service
     * @param roleService the role service
     * @param userRepository the user repository
     * @param passwordEncoder the password encoder
     * @param assignmentRepository the assignment repository
     * @param transactionManager the transaction manager
     */
    public UserService(TenantService tenantService, RoleService roleService, UserRepository userRepository,
            BCryptPasswordEncoder passwordEncoder, UserRoleAssignmentRepository assignmentRepository,
            @Qualifier("transactionManager") PlatformTransactionManager transactionManager) {
        this.tenantService = tenantService;
        this.roleService = roleService;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.assignmentRepository = assignmentRepository;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    /**
     * Gets the all.
     *
     * @return the all
     */
    public final List<User> getAll() {
        List<User> users = userRepository.findAll();
        users.forEach(user -> {
            List<UserRoleAssignment> assignments = assignmentRepository.findByUser(user);
            List<Role> roles = new ArrayList<Role>();
            assignments.forEach(assignment -> roles.add(roleService.findById(assignment.getRole()
                                                                                       .getId())));
            user.setRoles(roles.toArray(new Role[] {}));
        });
        return users;
    }

    /**
     * Creates the new user.
     *
     * @param username the username
     * @param password the password
     * @param tenantId the tenant id
     * @return the user
     */
    public User createNewUser(String username, String password, String tenantId) {
        Tenant tenant = tenantService.findById(tenantId)
                                     .orElseThrow(() -> new TenantNotFoundException("Tenant " + tenantId + " not found."));
        User user = new User(tenant, username, passwordEncoder.encode(password));
        user.updateKey();
        return userRepository.save(user);
    }

    /**
     * Update user.
     *
     * <p>
     * A new password is stored encoded, exactly as {@link #createNewUser} stores one. A blank password,
     * or one equal to the stored value, keeps the stored hash: the Security view's edit dialog is
     * pre-filled with the user as {@code GET /services/security/users} returns it, so an edit that does
     * not touch the password sends the stored hash back - encoding it again would lock the user out.
     *
     * @param id the id
     * @param username the username
     * @param password the new raw password; blank or the stored hash keeps the current one
     * @param tenantId the tenant id
     * @return the user
     */
    public User updateUser(String id, String username, String password, String tenantId) {
        Tenant tenant = tenantService.findById(tenantId)
                                     .orElseThrow(() -> new TenantNotFoundException("Tenant " + tenantId + " not found."));
        User user = userRepository.findById(id)
                                  .orElseThrow(() -> new TenantNotFoundException("User " + id + " not found."));
        user.setName(username);
        user.setUsername(username);
        if (password != null && !password.isBlank() && !password.equals(user.getPassword())) {
            user.setPassword(passwordEncoder.encode(password));
        }
        user.setTenant(tenant);
        user.updateKey();
        return userRepository.save(user);
    }

    /**
     * Delete user.
     *
     * @param id the id
     */
    public void deleteUser(String id) {
        User user = userRepository.findById(id)
                                  .orElseThrow(() -> new TenantNotFoundException("User " + id + " not found."));
        assignmentRepository.findByUser(user)
                            .forEach(a -> assignmentRepository.delete(a));
        userRepository.delete(user);
    }

    /**
     * Deletes the users of a tenant whose username equals the given one, ignoring case, with their role
     * assignments - how a tenant forgets a person. Runs in the caller's transaction.
     *
     * @param tenantId the tenant id
     * @param username the username
     * @return how many users were deleted
     */
    public int deleteUsersByTenantIdAndUsernameIgnoreCase(String tenantId, String username) {
        List<User> users = userRepository.findUsersByTenantIdAndUsernameIgnoreCase(tenantId, username);
        users.forEach(user -> {
            assignmentRepository.deleteAll(assignmentRepository.findByUser(user));
            userRepository.delete(user);
        });
        return users.size();
    }

    /**
     * Find user by username and tenant id.
     *
     * @param username the username
     * @param tenantId the tenant id
     * @return the optional
     */
    public Optional<User> findUserByUsernameAndTenantId(String username, String tenantId) {
        return userRepository.findUserByUsernameAndTenantId(username, tenantId);
    }

    /**
     * Find users by tenant id.
     *
     * @param tenantId the tenant id
     * @return the list
     */
    public List<User> findUsersByTenantId(String tenantId) {
        return userRepository.findUsersByTenantId(tenantId);
    }

    /**
     * Find by id.
     *
     * @param id the id
     * @return the optional
     */
    public Optional<User> findById(String id) {
        return userRepository.findById(id);
    }

    /**
     * Gets the user role names.
     *
     * @param user the user
     * @return the user role names
     */
    public Set<String> getUserRoleNames(User user) {
        return getUserRoles(user).stream()
                                 .map(Role::getName)
                                 .collect(Collectors.toSet());
    }

    /**
     * Gets the user roles.
     *
     * @param user the user
     * @return the user roles
     */
    private Set<Role> getUserRoles(User user) {
        return assignmentRepository.findByUser(user)
                                   .stream()
                                   .map(a -> a.getRole())
                                   .collect(Collectors.toSet());
    }

    /**
     * Assign user roles.
     *
     * @param user the user
     * @param roles the roles
     */
    public void assignUserRoles(User user, Role... roles) {
        for (Role role : roles) {
            UserRoleAssignment assignment = new UserRoleAssignment();
            assignment.setUser(user);
            assignment.setRole(role);
            if (!assignmentRepository.findByUserAndRole(user, role)
                                     .isPresent()) {
                assignmentRepository.save(assignment);
            }
        }
    }

    /**
     * Creates a user with its roles as one unit. The tenant, every role and the uniqueness of the name
     * are checked before anything is written, and the user commits together with its assignments, so a
     * refused call leaves no user behind.
     *
     * @param username the user name
     * @param password the raw password
     * @param tenantId the tenant id
     * @param roleIds the ids of the roles to assign, may be null
     * @return the created user
     * @throws ResponseStatusException 400 for an unknown tenant or role, 409 for a taken user name
     */
    public User createUser(String username, String password, String tenantId, Long[] roleIds) {
        Tenant tenant = findRequestedTenant(tenantId);
        Role[] roles = findRequestedRoles(roleIds);
        refuseTakenUsername(username, tenantId, null);
        return transactions.execute(status -> {
            User user = new User(tenant, username, passwordEncoder.encode(password));
            user.updateKey();
            User created = userRepository.save(user);
            assignUserRoles(created, roles);
            return created;
        });
    }

    /**
     * Updates a user and adds the given roles as one unit, checked before anything is written.
     *
     * @param id the user id
     * @param username the user name
     * @param password the raw password, or null/blank/the stored hash to keep the stored one
     * @param tenantId the tenant id
     * @param roleIds the ids of the roles to assign, may be null
     * @return the updated user
     * @throws ResponseStatusException 404 for an unknown user, 400 for an unknown tenant or role, 409
     *         for a user name another user of the tenant holds
     */
    public User updateUser(String id, String username, String password, String tenantId, Long[] roleIds) {
        if (userRepository.findById(id)
                          .isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no user with id [" + id + "]");
        }
        findRequestedTenant(tenantId);
        Role[] roles = findRequestedRoles(roleIds);
        refuseTakenUsername(username, tenantId, id);
        return transactions.execute(status -> {
            User updated = updateUser(id, username, password, tenantId);
            assignUserRoles(updated, roles);
            return updated;
        });
    }

    /**
     * Finds the tenant a request names.
     *
     * @param tenantId the tenant id
     * @return the tenant
     * @throws ResponseStatusException 400 when there is none
     */
    private Tenant findRequestedTenant(String tenantId) {
        return tenantService.findById(tenantId)
                            .orElseThrow(
                                    () -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "There is no tenant [" + tenantId + "]"));
    }

    /**
     * Finds the roles a request names.
     *
     * @param roleIds the role ids, may be null
     * @return the roles
     * @throws ResponseStatusException 400 naming the first unknown id
     */
    private Role[] findRequestedRoles(Long[] roleIds) {
        if (roleIds == null) {
            return new Role[0];
        }
        return Arrays.stream(roleIds)
                     .map(roleId -> Optional.ofNullable(roleId)
                                            .flatMap(roleService::findOptionalById)
                                            .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                                                    "There is no role with id [" + roleId + "]")))
                     .toArray(Role[]::new);
    }

    /**
     * Refuses a user name another user of the tenant already holds.
     *
     * @param username the user name
     * @param tenantId the tenant id
     * @param id the id of the user being updated, null on create
     * @throws ResponseStatusException 409 when the name is taken
     */
    private void refuseTakenUsername(String username, String tenantId, String id) {
        userRepository.findUserByUsernameAndTenantId(username, tenantId)
                      .filter(holder -> !holder.getId()
                                               .equals(id))
                      .ifPresent(holder -> {
                          throw new ResponseStatusException(HttpStatus.CONFLICT,
                                  "User [" + username + "] already exists in tenant [" + tenantId + "]");
                      });
    }
}
