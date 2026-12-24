/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.dirigible.components.base.context.OriginatingUser;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.BpmService;
import org.eclipse.dirigible.repository.api.IRepository;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.runtime.ProcessInstance;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;

/**
 * What a task completion may write into its process, against a REAL Flowable engine (in-memory)
 * (issue #8094). The delegates of an intent-generated process find their record by the key variable
 * and the Inbox presents a task through the {@code __} locators, so a completion carrying another
 * record's {@code Id} moved the process's writes onto that record, and one carrying a field its
 * form does not offer planted it for a later step's write-back.
 */
class BpmServiceCompleteTaskTest {

    private static final String TENANT_ID = "complete-task-tenant";

    private static final String DECLARING_PROCESS = "declaring";
    private static final String HAND_AUTHORED_PROCESS = "hand-authored";
    private static final String SEPARATED_PROCESS = "separated";
    private static final String CLAIMED_PROCESS = "claimed";
    private static final String OWNER_SEPARATED_PROCESS = "owner-separated";
    private static final String LABELLED_PROCESS = "labelled";

    /** The user every completion here is made by, bound to the thread as an event's user is. */
    private static final String USER = "guest";

    /** An approval its submitter may not give (issue #8111). */
    private static final String SEPARATED_PROCESS_XML =
            """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://www.flowable.org/processdef">
                      <process id="separated" name="Separated" isExecutable="true">
                        <startEvent id="start"></startEvent>
                        <userTask id="submit" name="Submit"></userTask>
                        <userTask id="approve" name="Approve">
                          <extensionElements>
                            <flowable:property name="taskSeparateFrom" value="submit"></flowable:property>
                            <flowable:property name="taskSeparationMessage" value="You cannot approve your own claim"></flowable:property>
                          </extensionElements>
                        </userTask>
                        <endEvent id="end"></endEvent>
                        <sequenceFlow id="flow_start_submit" sourceRef="start" targetRef="submit"></sequenceFlow>
                        <sequenceFlow id="flow_submit_approve" sourceRef="submit" targetRef="approve"></sequenceFlow>
                        <sequenceFlow id="flow_approve_end" sourceRef="approve" targetRef="end"></sequenceFlow>
                      </process>
                    </definitions>
                    """;

    /** An approval whose claim holds its record, so it completes only claimed (issue #8461). */
    private static final String CLAIMED_PROCESS_XML =
            """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://www.flowable.org/processdef">
                      <process id="claimed" name="Claimed" isExecutable="true">
                        <startEvent id="start"></startEvent>
                        <userTask id="confirm" name="Confirm">
                          <extensionElements>
                            <flowable:property name="taskClaimRequired" value="true"></flowable:property>
                          </extensionElements>
                        </userTask>
                        <endEvent id="end"></endEvent>
                        <sequenceFlow id="flow_start_confirm" sourceRef="start" targetRef="confirm"></sequenceFlow>
                        <sequenceFlow id="flow_confirm_end" sourceRef="confirm" targetRef="end"></sequenceFlow>
                      </process>
                    </definitions>
                    """;

    /** An approval its record's owner may not give, with no submit task before it (issue #8560). */
    private static final String OWNER_SEPARATED_PROCESS_XML =
            """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://www.flowable.org/processdef">
                      <process id="owner-separated" name="Owner Separated" isExecutable="true">
                        <startEvent id="start"></startEvent>
                        <userTask id="approve" name="Approve" flowable:candidateGroups="manager">
                          <extensionElements>
                            <flowable:property name="taskSeparateFrom" value="personal"></flowable:property>
                            <flowable:property name="taskSeparationMessage" value="You cannot approve your own leave request"></flowable:property>
                          </extensionElements>
                        </userTask>
                        <endEvent id="end"></endEvent>
                        <sequenceFlow id="flow_start_approve" sourceRef="start" targetRef="approve"></sequenceFlow>
                        <sequenceFlow id="flow_approve_end" sourceRef="approve" targetRef="end"></sequenceFlow>
                      </process>
                    </definitions>
                    """;

    /**
     * An approval generated since #8734: it names the document and its actions by their catalog labels
     * instead of an English sentence.
     */
    private static final String LABELLED_PROCESS_XML =
            """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://www.flowable.org/processdef">
                      <process id="labelled" name="Labelled" isExecutable="true">
                        <startEvent id="start"></startEvent>
                        <userTask id="submit" name="Submit"></userTask>
                        <userTask id="approve" name="Approve">
                          <extensionElements>
                            <flowable:property name="taskSeparateFrom" value="submit"></flowable:property>
                            <flowable:property name="taskSeparationDocument" value="app:app-model.t.APP_EXPENSE_CLAIM"></flowable:property>
                            <flowable:property name="taskSeparationDocumentText" value="Expense Claim"></flowable:property>
                            <flowable:property name="taskActions" value="approve,sendBack"></flowable:property>
                            <flowable:property name="taskActionLabelKeys" value="app:Review-form.t.Approve,app:Review-form.t.SendBack"></flowable:property>
                            <flowable:property name="taskActionLabels" value="Approve,Send Back"></flowable:property>
                          </extensionElements>
                        </userTask>
                        <endEvent id="end"></endEvent>
                        <sequenceFlow id="flow_start_submit" sourceRef="start" targetRef="submit"></sequenceFlow>
                        <sequenceFlow id="flow_submit_approve" sourceRef="submit" targetRef="approve"></sequenceFlow>
                        <sequenceFlow id="flow_approve_end" sourceRef="approve" targetRef="end"></sequenceFlow>
                      </process>
                    </definitions>
                    """;

    /** Two tasks: the first may write nothing but its action, the second its editable Solution. */
    private static final String DECLARING_PROCESS_XML =
            """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://www.flowable.org/processdef">
                      <process id="declaring" name="Declaring" isExecutable="true">
                        <startEvent id="start"></startEvent>
                        <userTask id="triage" name="Triage">
                          <extensionElements>
                            <flowable:property name="taskActions" value="confirm"></flowable:property>
                            <flowable:property name="taskWrites" value=""></flowable:property>
                          </extensionElements>
                        </userTask>
                        <userTask id="resolve" name="Resolve">
                          <extensionElements>
                            <flowable:property name="taskWrites" value="Solution"></flowable:property>
                          </extensionElements>
                        </userTask>
                        <endEvent id="end"></endEvent>
                        <sequenceFlow id="flow_start_triage" sourceRef="start" targetRef="triage"></sequenceFlow>
                        <sequenceFlow id="flow_triage_resolve" sourceRef="triage" targetRef="resolve"></sequenceFlow>
                        <sequenceFlow id="flow_resolve_end" sourceRef="resolve" targetRef="end"></sequenceFlow>
                      </process>
                    </definitions>
                    """;

    private static final String HAND_AUTHORED_PROCESS_XML =
            """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://www.flowable.org/processdef">
                      <process id="hand-authored" name="Hand Authored" isExecutable="true">
                        <startEvent id="start"></startEvent>
                        <userTask id="review" name="Review"></userTask>
                        <userTask id="wait" name="Wait"></userTask>
                        <endEvent id="end"></endEvent>
                        <sequenceFlow id="flow_start_review" sourceRef="start" targetRef="review"></sequenceFlow>
                        <sequenceFlow id="flow_review_wait" sourceRef="review" targetRef="wait"></sequenceFlow>
                        <sequenceFlow id="flow_wait_end" sourceRef="wait" targetRef="end"></sequenceFlow>
                      </process>
                    </definitions>
                    """;

    private static ProcessEngine engine;
    private static BpmService bpmService;

    private OriginatingUser.Binding user;

    @BeforeAll
    static void startEngine() {
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        // A database of this test's own: another engine test in the same surefire JVM keeps its
        // in-memory one alive past the class that built it.
        configuration.setJdbcUrl("jdbc:h2:mem:complete-task-test;DB_CLOSE_DELAY=-1");
        engine = configuration.buildProcessEngine();

        deploy(DECLARING_PROCESS, DECLARING_PROCESS_XML);
        deploy(HAND_AUTHORED_PROCESS, HAND_AUTHORED_PROCESS_XML);
        deploy(SEPARATED_PROCESS, SEPARATED_PROCESS_XML);
        deploy(CLAIMED_PROCESS, CLAIMED_PROCESS_XML);
        deploy(OWNER_SEPARATED_PROCESS, OWNER_SEPARATED_PROCESS_XML);
        deploy(LABELLED_PROCESS, LABELLED_PROCESS_XML);

        BpmProviderFlowable bpmProvider =
                new BpmProviderFlowable(mock(IRepository.class), tenantContext(), mock(FlowableArtefactsValidator.class), engine);
        bpmService = new BpmService(mock(ObjectProvider.class), bpmProvider, mock(ObjectProvider.class));
    }

    @AfterAll
    static void stopEngine() {
        if (engine != null) {
            engine.close();
        }
    }

    @BeforeEach
    void bindUser() {
        user = OriginatingUser.bind(USER);
    }

    @AfterEach
    void unbindUser() {
        user.close();
    }

    @Test
    void aCompletionWritesNeitherTheKeyNorTheLocatorsNorAFieldItsFormDoesNotOffer() {
        ProcessInstance instance = start(DECLARING_PROCESS, Map.of("Id", 7, "__entityId", 7));

        bpmService.completeTask(taskOf(instance), completion(Map.of("action", "confirm", "Id", 5, "__entityId", 5, "Solution", "planted")));

        Map<String, Object> variables = variablesOf(instance);
        assertEquals(7, variables.get("Id"), "the key the delegates find the record by must stay the instance's own");
        assertEquals(7, variables.get("__entityId"), "the locator the Inbox presents the record by must stay the instance's own");
        assertEquals("confirm", variables.get("action"), "the action is what a completion is for");
        assertFalse(variables.containsKey("Solution"), "a field the triage form does not offer must not be planted for resolve");
    }

    @Test
    void aCompletionWritesTheFieldsItsTaskDeclares() {
        ProcessInstance instance = start(DECLARING_PROCESS, Map.of("Id", 7));
        bpmService.completeTask(taskOf(instance), completion(Map.of("action", "confirm")));

        bpmService.completeTask(taskOf(instance), completion(Map.of("action", "resolve", "Solution", "new drum", "Id", 5)));

        assertEquals("new drum", historicVariable(instance, "Solution"), "the resolve form's editable field is its to write");
        assertEquals(7, historicVariable(instance, "Id"), "the key stays the instance's own");
    }

    @Test
    void aHandAuthoredTaskWritesWhatItIsSentButThePlatformsOwnVariables() {
        ProcessInstance instance = start(HAND_AUTHORED_PROCESS, Map.of("__entityId", 7));

        bpmService.completeTask(taskOf(instance), completion(Map.of("decision", "approve", "Id", 5, "__entityId", 5)));

        Map<String, Object> variables = variablesOf(instance);
        assertEquals("approve", variables.get("decision"), "a task declaring no writes decides what it takes");
        assertEquals(5, variables.get("Id"), "a task declaring no writes decides what it takes");
        assertEquals(7, variables.get("__entityId"), "a __ variable is the platform's own, whatever the task declares");
    }

    @Test
    void aCompletionWithoutDataCompletesTheTask() {
        ProcessInstance instance = start(DECLARING_PROCESS, Map.of("Id", 7));
        String triage = taskOf(instance);

        bpmService.completeTask(triage, null);

        assertEquals("resolve", engine.getTaskService()
                                      .createTaskQuery()
                                      .processInstanceId(instance.getId())
                                      .singleResult()
                                      .getTaskDefinitionKey());
    }

    /**
     * The completion records its user's language beside its user, for the steps that follow to resolve
     * their messages in (issue #8776) - here a language a render bound, as no request runs.
     */
    @Test
    void theCompletionRecordsTheLanguageOfItsUser() {
        ProcessInstance instance = start(SEPARATED_PROCESS, Map.of());
        try (OriginatingUser.Binding binding = OriginatingUser.bind(USER, "bg")) {
            bpmService.completeTask(taskOf(instance), completion(Map.of(BpmProviderFlowable.LAST_COMPLETED_LANGUAGE, "de")));
        }
        assertEquals(USER, variablesOf(instance).get(BpmProviderFlowable.LAST_COMPLETED_BY));
        assertEquals("bg", variablesOf(instance).get(BpmProviderFlowable.LAST_COMPLETED_LANGUAGE));
    }

    /**
     * A start records its user and their language, for the steps before the first completed task to act
     * in (issue #9147) - here the user and language an event's handler is bound to.
     */
    @Test
    void theStartRecordsItsUserAndTheirLanguage() {
        String instanceId;
        try (OriginatingUser.Binding binding = OriginatingUser.bind("requester", "bg")) {
            instanceId = bpmService.startProcess(SEPARATED_PROCESS, null, Map.of());
        }
        Map<String, Object> variables = engine.getRuntimeService()
                                              .getVariables(instanceId);
        assertEquals("requester", variables.get(BpmProviderFlowable.STARTED_BY));
        assertEquals("bg", variables.get(BpmProviderFlowable.STARTED_LANGUAGE));
    }

    @Test
    void aStartByNobodyRecordsNoStarter() {
        Map<String, Object> variables;
        try (OriginatingUser.Binding nobody = OriginatingUser.bind(null)) {
            variables = engine.getRuntimeService()
                              .getVariables(bpmService.startProcess(SEPARATED_PROCESS, null, Map.of()));
        }
        assertFalse(variables.containsKey(BpmProviderFlowable.STARTED_BY));
        assertFalse(variables.containsKey(BpmProviderFlowable.STARTED_LANGUAGE));
    }

    @Test
    void whoeverCompletedTheSubmissionMayNeitherClaimNorCompleteTheApproval() {
        ProcessInstance instance = start(SEPARATED_PROCESS, Map.of());
        bpmService.completeTask(taskOf(instance), completion(Map.of("__completedBy_submit", "someone else")));
        assertEquals(USER, variablesOf(instance).get("__completedBy_submit"), "the completion records its own user, never a sent one");
        String approve = taskOf(instance);

        Refusal completion = assertThrows(Refusal.class, () -> bpmService.completeTask(approve, null));
        Refusal claim = assertThrows(Refusal.class, () -> bpmService.claimTask(approve, USER));

        // A task generated before #8734 names no labels: it is refused with the sentence it carries.
        assertEquals(HttpStatus.CONFLICT, completion.getStatus());
        assertEquals("application-core:refusals.bpm.separation.authored", completion.getMessageKey());
        assertEquals("You cannot approve your own claim", completion.getMessage());
        assertEquals(HttpStatus.CONFLICT, claim.getStatus());
        assertEquals(approve, taskOf(instance), "the approval stays open for someone else");
    }

    @Test
    void aClaimOfASeparatedTaskNamesTheDocumentByItsCatalogLabel() {
        String approve = submittedLabelledApproval();

        Refusal claim = assertThrows(Refusal.class, () -> bpmService.claimTask(approve, USER));

        assertEquals(HttpStatus.CONFLICT, claim.getStatus());
        assertEquals("application-core:refusals.bpm.separation.claim", claim.getMessageKey());
        assertEquals(Refusal.label("app:app-model.t.APP_EXPENSE_CLAIM", "Expense Claim"), claim.getMessageParams()
                                                                                               .get("document"));
        assertEquals("You cannot take this task: it is about your own expense claim.", claim.getMessage());
    }

    @Test
    void aCompletionOfASeparatedTaskNamesTheActionItTried() {
        String approve = submittedLabelledApproval();

        Refusal sendBack = assertThrows(Refusal.class, () -> bpmService.completeTask(approve, completion(Map.of("action", "sendBack"))));

        assertEquals(HttpStatus.CONFLICT, sendBack.getStatus());
        assertEquals("application-core:refusals.bpm.separation.action", sendBack.getMessageKey());
        assertEquals(Refusal.label("app:Review-form.t.SendBack", "Send Back"), sendBack.getMessageParams()
                                                                                       .get("action"));
        assertEquals("You cannot send back your own expense claim.", sendBack.getMessage());
    }

    @Test
    void aCompletionOfASeparatedTaskWithoutAKnownActionIsRefusedInGeneralTerms() {
        String approve = submittedLabelledApproval();

        Refusal unnamed = assertThrows(Refusal.class, () -> bpmService.completeTask(approve, null));
        Refusal unknown = assertThrows(Refusal.class, () -> bpmService.completeTask(approve, completion(Map.of("action", "escalate"))));

        assertEquals("application-core:refusals.bpm.separation.generic", unnamed.getMessageKey());
        assertEquals("application-core:refusals.bpm.separation.generic", unknown.getMessageKey());
        assertEquals(HttpStatus.CONFLICT, unknown.getStatus());
    }

    /**
     * A labelled process whose submission this user completed, so its approval is separated from them.
     */
    private String submittedLabelledApproval() {
        ProcessInstance instance = start(LABELLED_PROCESS, Map.of());
        bpmService.completeTask(taskOf(instance), null);
        return taskOf(instance);
    }

    @Test
    void anotherUsersSubmissionLeavesTheApprovalOpen() {
        ProcessInstance instance = start(SEPARATED_PROCESS, Map.of());
        engine.getTaskService()
              .complete(taskOf(instance), Map.of("__completedBy_submit", "requester"));

        bpmService.completeTask(taskOf(instance), null);

        assertEquals(0, engine.getRuntimeService()
                              .createProcessInstanceQuery()
                              .processInstanceId(instance.getId())
                              .count());
    }

    @Test
    void aTaskWhoseClaimHoldsItsRecordCompletesOnlyClaimed() {
        ProcessInstance instance = start(CLAIMED_PROCESS, Map.of());
        String confirm = taskOf(instance);

        Refusal unclaimed = assertThrows(Refusal.class, () -> bpmService.completeTask(confirm, null));

        assertEquals(HttpStatus.CONFLICT, unclaimed.getStatus());
        assertEquals("application-core:refusals.bpm.claimRequired", unclaimed.getMessageKey());
        assertEquals(confirm, taskOf(instance), "the refused completion leaves the task open");

        bpmService.claimTask(confirm, USER);
        bpmService.completeTask(confirm, null);

        assertEquals(0, engine.getRuntimeService()
                              .createProcessInstanceQuery()
                              .processInstanceId(instance.getId())
                              .count());
    }

    /**
     * A completion without a user - a job, a system step - is not held to the claim, which is about a
     * person, and records no completer (issue #9691).
     */
    @Test
    void aCompletionWithoutAUserIsNotHeldToTheClaimAndRecordsNobody() {
        ProcessInstance instance = start(SEPARATED_PROCESS, Map.of());
        bpmService.completeTask(taskOf(instance), null);
        ProcessInstance claimed = start(CLAIMED_PROCESS, Map.of());

        try (OriginatingUser.Binding nobody = OriginatingUser.bind(null)) {
            bpmService.completeTask(taskOf(instance), null);
            bpmService.completeTask(taskOf(claimed), null);
        }

        assertEquals(USER, historicVariable(instance, "__completedBy_submit"), "the submission was this user's");
        assertEquals(USER, historicVariable(instance, BpmProviderFlowable.LAST_COMPLETED_BY),
                "a completion by nobody leaves the last completer as it was");
        assertEquals(0, engine.getRuntimeService()
                              .createProcessInstanceQuery()
                              .processInstanceIds(Set.of(instance.getId(), claimed.getId()))
                              .count(),
                "neither the separation nor the claim keeps out a completion without a user");
        assertEquals(0, engine.getHistoryService()
                              .createHistoricVariableInstanceQuery()
                              .processInstanceId(claimed.getId())
                              .variableName("__completedBy_confirm")
                              .count());
    }

    @Test
    void theRecordsOwnerMayNeitherClaimNorCompleteAnApprovalSeparatedFromPersonal() {
        ProcessInstance instance = start(OWNER_SEPARATED_PROCESS, Map.of("__personalUser", USER));
        String approve = taskOf(instance);

        Refusal claim = assertThrows(Refusal.class, () -> bpmService.claimTask(approve, USER));
        Refusal completion = assertThrows(Refusal.class, () -> bpmService.completeTask(approve, null));

        assertEquals(HttpStatus.CONFLICT, claim.getStatus());
        assertEquals("You cannot approve your own leave request", claim.getMessage());
        assertEquals(HttpStatus.CONFLICT, completion.getStatus());
        assertEquals(approve, taskOf(instance), "the approval stays open for another member of the group");
    }

    @Test
    void anOwnerWhoseIdentityIsStoredInAnotherLetterCaseIsKeptOffToo() {
        ProcessInstance instance = start(OWNER_SEPARATED_PROCESS, Map.of("__personalUser", " " + USER.toUpperCase(Locale.ROOT) + " "));
        String approve = taskOf(instance);

        Refusal claim = assertThrows(Refusal.class, () -> bpmService.claimTask(approve, USER));
        Refusal completion = assertThrows(Refusal.class, () -> bpmService.completeTask(approve, null));

        assertEquals(HttpStatus.CONFLICT, claim.getStatus());
        assertEquals(HttpStatus.CONFLICT, completion.getStatus());
        assertEquals(approve, taskOf(instance), "the approval stays open for another member of the group");
    }

    @Test
    void anApprovalSeparatedFromPersonalIsOpenToAnyoneButTheOwner() {
        ProcessInstance instance = start(OWNER_SEPARATED_PROCESS, Map.of("__personalUser", "requester"));

        bpmService.completeTask(taskOf(instance), null);

        assertEquals(0, engine.getRuntimeService()
                              .createProcessInstanceQuery()
                              .processInstanceId(instance.getId())
                              .count());
    }

    @Test
    void anApprovalSeparatedFromAnOwnerWithoutIdentityRefusesNobody() {
        ProcessInstance instance = start(OWNER_SEPARATED_PROCESS, Map.of());

        bpmService.completeTask(taskOf(instance), null);

        assertEquals(0, engine.getRuntimeService()
                              .createProcessInstanceQuery()
                              .processInstanceId(instance.getId())
                              .count());
    }

    /** A mutable map, as Jackson hands the endpoint a completion's data. */
    private static Map<String, Object> completion(Map<String, Object> data) {
        return new HashMap<>(data);
    }

    private static String taskOf(ProcessInstance instance) {
        return engine.getTaskService()
                     .createTaskQuery()
                     .processInstanceId(instance.getId())
                     .singleResult()
                     .getId();
    }

    private static Map<String, Object> variablesOf(ProcessInstance instance) {
        return engine.getRuntimeService()
                     .getVariables(instance.getId());
    }

    private static Object historicVariable(ProcessInstance instance, String name) {
        return engine.getHistoryService()
                     .createHistoricVariableInstanceQuery()
                     .processInstanceId(instance.getId())
                     .variableName(name)
                     .singleResult()
                     .getValue();
    }

    private static ProcessInstance start(String processKey, Map<String, Object> variables) {
        return engine.getRuntimeService()
                     .startProcessInstanceByKeyAndTenantId(processKey, null, variables, TENANT_ID);
    }

    private static void deploy(String processKey, String xml) {
        engine.getRepositoryService()
              .createDeployment()
              .addString(processKey + ".bpmn20.xml", xml)
              .tenantId(TENANT_ID)
              .deploy();
    }

    /** The provider resolves its tenant per call; it must match the one the instances run in. */
    private static TenantContext tenantContext() {
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn(TENANT_ID);

        TenantContext tenantContext = mock(TenantContext.class);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);

        return tenantContext;
    }
}
