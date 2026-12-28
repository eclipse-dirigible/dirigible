/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.dto;

import java.util.Date;

/**
 * The Class ProcessInstanceData.
 */
public class ProcessInstanceData {

    /** The business key. */
    private String businessKey;

    /** The business status. */
    private String businessStatus;

    /** The deployment id. */
    private String deploymentId;

    /** The id. */
    private String id;

    /** The process instance id. */
    private String processInstanceId;

    /** The name. */
    private String name;

    /** The process definition id. */
    private String processDefinitionId;

    /** The process definition key. */
    private String processDefinitionKey;

    /** The process definition name. */
    private String processDefinitionName;

    /** The i18n key of the process definition's name, null when the process declares no catalog. */
    private String processDefinitionNameKey;

    /** The process definition version. */
    private int processDefinitionVersion;

    /** The tenant id. */
    private String tenantId;

    /** The start time. */
    private Date startTime;

    /** The reference id. */
    private String referenceId;

    /** The callback id. */
    private String callbackId;

    /** The activity id. */
    private String activityId;

    /** Whether the instance stays open although nothing is left in it to wait for. */
    private boolean nothingToWaitFor;

    /**
     * Gets the business key.
     *
     * @return the businessKey
     */
    public String getBusinessKey() {
        return businessKey;
    }

    /**
     * Sets the business key.
     *
     * @param businessKey the businessKey to set
     */
    public void setBusinessKey(String businessKey) {
        this.businessKey = businessKey;
    }

    /**
     * Gets the business status.
     *
     * @return the businessStatus
     */
    public String getBusinessStatus() {
        return businessStatus;
    }

    /**
     * Sets the business status.
     *
     * @param businessStatus the businessStatus to set
     */
    public void setBusinessStatus(String businessStatus) {
        this.businessStatus = businessStatus;
    }

    /**
     * Gets the deployment id.
     *
     * @return the deploymentId
     */
    public String getDeploymentId() {
        return deploymentId;
    }

    /**
     * Sets the deployment id.
     *
     * @param deploymentId the deploymentId to set
     */
    public void setDeploymentId(String deploymentId) {
        this.deploymentId = deploymentId;
    }

    /**
     * Gets the id.
     *
     * @return the id
     */
    public String getId() {
        return id;
    }

    /**
     * Sets the id.
     *
     * @param id the id to set
     */
    public void setId(String id) {
        this.id = id;
    }

    /**
     * Gets the process instance id.
     *
     * @return the processInstanceId
     */
    public String getProcessInstanceId() {
        return processInstanceId;
    }

    /**
     * Sets the process instance id.
     *
     * @param processInstanceId the process instance id to set
     */
    public void setProcessInstanceId(String processInstanceId) {
        this.processInstanceId = processInstanceId;
    }

    /**
     * Gets the name.
     *
     * @return the name
     */
    public String getName() {
        return name;
    }

    /**
     * Sets the name.
     *
     * @param name the name to set
     */
    public void setName(String name) {
        this.name = name;
    }

    /**
     * Gets the process definition id.
     *
     * @return the processDefinitionId
     */
    public String getProcessDefinitionId() {
        return processDefinitionId;
    }

    /**
     * Sets the process definition id.
     *
     * @param processDefinitionId the processDefinitionId to set
     */
    public void setProcessDefinitionId(String processDefinitionId) {
        this.processDefinitionId = processDefinitionId;
    }

    /**
     * Gets the process definition key.
     *
     * @return the processDefinitionKey
     */
    public String getProcessDefinitionKey() {
        return processDefinitionKey;
    }

    /**
     * Sets the process definition key.
     *
     * @param processDefinitionKey the processDefinitionKey to set
     */
    public void setProcessDefinitionKey(String processDefinitionKey) {
        this.processDefinitionKey = processDefinitionKey;
    }

    /**
     * Gets the process definition name.
     *
     * @return the processDefinitionName
     */
    public String getProcessDefinitionName() {
        return processDefinitionName;
    }

    /**
     * Sets the process definition name.
     *
     * @param processDefinitionName the processDefinitionName to set
     */
    public void setProcessDefinitionName(String processDefinitionName) {
        this.processDefinitionName = processDefinitionName;
    }

    /**
     * The fully-qualified i18n key of the process' display name, read off the catalog its definition
     * declares - what lets a shell listing processes of every module name each in the viewer's
     * language.
     *
     * @return the translation key, or null when the process declares no catalog (e.g. a hand-authored
     *         one)
     */
    public String getProcessDefinitionNameKey() {
        return processDefinitionNameKey;
    }

    /**
     * Sets the i18n key of the process' display name.
     *
     * @param processDefinitionNameKey the translation key, or null
     */
    public void setProcessDefinitionNameKey(String processDefinitionNameKey) {
        this.processDefinitionNameKey = processDefinitionNameKey;
    }

    /**
     * Gets the process definition version.
     *
     * @return the processDefinitionVersion
     */
    public int getProcessDefinitionVersion() {
        return processDefinitionVersion;
    }

    /**
     * Sets the process definition version.
     *
     * @param processDefinitionVersion the processDefinitionVersion to set
     */
    public void setProcessDefinitionVersion(int processDefinitionVersion) {
        this.processDefinitionVersion = processDefinitionVersion;
    }

    /**
     * Gets the tenant id.
     *
     * @return the tenantId
     */
    public String getTenantId() {
        return tenantId;
    }

    /**
     * Sets the tenant id.
     *
     * @param tenantId the tenantId to set
     */
    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    /**
     * Gets the start time.
     *
     * @return the startTime
     */
    public Date getStartTime() {
        return startTime;
    }

    /**
     * Sets the start time.
     *
     * @param startTime the startTime to set
     */
    public void setStartTime(Date startTime) {
        this.startTime = startTime;
    }

    /**
     * Gets the reference id.
     *
     * @return the referenceId
     */
    public String getReferenceId() {
        return referenceId;
    }

    /**
     * Sets the reference id.
     *
     * @param referenceId the referenceId to set
     */
    public void setReferenceId(String referenceId) {
        this.referenceId = referenceId;
    }

    /**
     * Gets the callback id.
     *
     * @return the callbackId
     */
    public String getCallbackId() {
        return callbackId;
    }

    /**
     * Sets the callback id.
     *
     * @param callbackId the callbackId to set
     */
    public void setCallbackId(String callbackId) {
        this.callbackId = callbackId;
    }

    /**
     * Gets the activity id.
     *
     * @return the activityId
     */
    public String getActivityId() {
        return activityId;
    }

    /**
     * Sets the activity id.
     *
     * @param activityId the activityId to set
     */
    public void setActivityId(String activityId) {
        this.activityId = activityId;
    }

    /**
     * Whether the instance stays open although every path in it has ended, so that it never ends by
     * itself.
     *
     * @return true, if nothing is left to wait for
     */
    public boolean isNothingToWaitFor() {
        return nothingToWaitFor;
    }

    /**
     * Sets whether nothing is left to wait for.
     *
     * @param nothingToWaitFor true, if nothing is left to wait for
     */
    public void setNothingToWaitFor(boolean nothingToWaitFor) {
        this.nothingToWaitFor = nothingToWaitFor;
    }

}
