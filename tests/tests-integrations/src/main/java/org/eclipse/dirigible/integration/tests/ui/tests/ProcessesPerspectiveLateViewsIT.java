/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.ui.tests;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Selenide;

import io.restassured.http.ContentType;

/**
 * A view of the Processes perspective that loads after the instance was selected still shows it
 * (issue #9408). The instance lists own the selection and the views used to learn it only from the
 * message sent when it was made, so a User Tasks, Process Context or Jobs view opened later (closed
 * and shown again, restored late) listed nothing. Each of those views is reloaded here after the
 * selection, which is what a late load is.
 */
class ProcessesPerspectiveLateViewsIT extends UserInterfaceIntegrationTest {

    private static final String PROJECT = "processes-late-views-it";
    private static final String WAITING_KEY = "late-views-waiting";
    private static final String FINISHED_KEY = "late-views-finished";
    private static final String WAITING_BPMN_PATH = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + "/waiting.bpmn";
    private static final String FINISHED_BPMN_PATH = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + "/finished.bpmn";
    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @AfterEach
    void cleanup() {
        boolean removed = false;
        for (String path : new String[] {WAITING_BPMN_PATH, FINISHED_BPMN_PATH}) {
            if (repository.hasResource(path)) {
                repository.removeResource(path);
                removed = true;
            }
        }
        if (removed) {
            synchronizationProcessor.forceProcessSynchronizers();
        }
    }

    @Test
    void user_tasks_and_context_loaded_after_the_selection_show_it() {
        publish(WAITING_BPMN_PATH, bpmn(WAITING_KEY, true));
        publish(FINISHED_BPMN_PATH, bpmn(FINISHED_KEY, false));
        start(WAITING_KEY, "late-waiting-bk");
        start(FINISHED_KEY, "late-finished-bk");

        ide.openPath("/services/web/perspective-processes/processes.html");

        // a waiting instance: select it, then load the User Tasks view afresh
        selectDefinition("Waiting");
        selectRow("bpm-process-instances.html", "late-waiting-bk");
        reloadView("bpm-tasks.html");
        awaitText("bpm-tasks.html", "Approve");
        awaitText("bpm-tasks.html", "late-waiting-bk");

        // a finished instance: select it in the history, then load Process Context afresh
        selectDefinition("Finished");
        selectRow("bpm-historic-process-instances.html", "late-finished-bk");
        reloadView("bpm-process-context.html");
        awaitText("bpm-process-context.html", "orderNumber");

        // the finished instance is now THE selection: the task of the running one is gone from User Tasks,
        // also for a view that loads afterwards
        awaitNoText("bpm-tasks.html", "Approve");
        reloadView("bpm-tasks.html");
        awaitNoText("bpm-tasks.html", "Approve");

        // and back: a running instance after a finished one shows its task again
        selectDefinition("Waiting");
        selectRow("bpm-process-instances.html", "late-waiting-bk");
        awaitText("bpm-tasks.html", "Approve");
        awaitText("bpm-process-context.html", "orderNumber");

        // another view's load must not reset User Tasks: the answer to that load's request is for a view
        // with no selection yet, not a new selection for everyone (no refetch, the picked task stays)
        awaitGroupTaskClicked();
        awaitClaimEnabled();
        long requests = groupTaskRequests();
        reloadView("bpm-process-context.html");
        awaitText("bpm-process-context.html", "orderNumber");
        Selenide.sleep(2000); // a wrongly broadcast selection would refetch User Tasks by now
        Assertions.assertEquals(requests, groupTaskRequests(), "User Tasks was reloaded by another view's load");
        awaitClaimEnabled();

        // clicking the selected row again clears every dependent view
        selectRow("bpm-process-instances.html", "late-waiting-bk");
        awaitNoText("bpm-tasks.html", "Approve");
        awaitNoText("bpm-process-context.html", "orderNumber");
    }

    private void selectDefinition(String name) {
        await().pollInSameThread()
               .atMost(TIMEOUT)
               .until(() -> Boolean.TRUE.equals(Selenide.executeJavaScript(viewScript("bpm-process-instances.html")
                       + "var li=[].slice.call(d.querySelectorAll('li')).filter(function(e){return e.textContent.trim().indexOf('" + name
                       + "')===0;})[0]; if(!li) return false; li.click(); return true;")));
    }

    private void selectRow(String view, String text) {
        await().pollInSameThread()
               .atMost(TIMEOUT)
               .until(() -> Boolean.TRUE.equals(Selenide.executeJavaScript(viewScript(view)
                       + "var tr=[].slice.call(d.querySelectorAll('tbody tr')).filter(function(e){return e.textContent.indexOf('" + text
                       + "')>=0;})[0]; if(!tr) return false; tr.click(); return true;")));
    }

    private void awaitGroupTaskClicked() {
        await().pollInSameThread()
               .atMost(TIMEOUT)
               .until(() -> Boolean.TRUE.equals(Selenide.executeJavaScript(viewScript("bpm-tasks.html")
                       + "var tr=d.querySelector('tr[ng-click^=\"selectionClaimChanged\"]'); if(!tr) return false; tr.click(); return true;")));
    }

    private void awaitClaimEnabled() {
        await().pollInSameThread()
               .atMost(TIMEOUT)
               .until(() -> Boolean.TRUE.equals(Selenide.executeJavaScript(viewScript("bpm-tasks.html")
                       + "var b=d.querySelector('button[aria-label=\"Claim\"]'); return !!b && !b.disabled && b.getAttribute('aria-disabled')!=='true';")));
    }

    private long groupTaskRequests() {
        return ((Number) Selenide.executeJavaScript(viewScript("bpm-tasks.html")
                + "return f.contentWindow.performance.getEntriesByType('resource').filter(function(r){return r.name.indexOf('type=groups')>=0;}).length;")).longValue();
    }

    private void reloadView(String view) {
        Selenide.executeJavaScript(viewScript(view) + "f.contentWindow.location.reload();");
    }

    private void awaitText(String view, String text) {
        await().pollInSameThread()
               .atMost(TIMEOUT)
               .until(() -> Boolean.TRUE.equals(
                       Selenide.executeJavaScript(viewScript(view) + "return !!d && d.body.innerText.indexOf('" + text + "')>=0;")));
    }

    private void awaitNoText(String view, String text) {
        await().pollInSameThread()
               .atMost(TIMEOUT)
               .until(() -> Boolean.TRUE.equals(
                       Selenide.executeJavaScript(viewScript(view) + "return !!d && d.body.innerText.indexOf('" + text + "')<0;")));
    }

    /**
     * Leaves {@code f} (the view's frame) and {@code d} (its document, null while loading) in scope.
     */
    private static String viewScript(String view) {
        return "var f=[].slice.call(document.querySelectorAll('iframe')).filter(function(x){return x.src.indexOf('" + view
                + "')>=0;})[0]; var d=null; try{d=f.contentWindow.document; if(d.readyState!=='complete') d=null;}catch(e){} if(!d) return false;";
    }

    private void publish(String path, String bpmn) {
        repository.createResource(path, bpmn.getBytes(StandardCharsets.UTF_8), false, "application/xml", true);
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void start(String processKey, String businessKey) {
        String body = "{\"processDefinitionKey\":\"" + processKey + "\",\"businessKey\":\"" + businessKey
                + "\",\"parameters\":\"{\\\"orderNumber\\\":\\\"A-17\\\"}\"}";
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(body)
                                                 .when()
                                                 .post("/services/bpm/bpm-processes/instance")
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT.toSeconds());
    }

    private static String bpmn(String key, boolean waiting) {
        String middle = waiting ? "<userTask id=\"approve\" name=\"Approve\" flowable:candidateGroups=\"ADMINISTRATOR\"/>" : "";
        String target = waiting ? "approve" : "end";
        String tail = waiting ? "<sequenceFlow id=\"f2\" sourceRef=\"approve\" targetRef=\"end\"/>" : "";
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                             xmlns:flowable="http://flowable.org/bpmn"
                             targetNamespace="http://www.flowable.org/processdef">
                  <process id="%s" name="%s" isExecutable="true">
                    <startEvent id="start"/>
                    <sequenceFlow id="f1" sourceRef="start" targetRef="%s"/>
                    %s
                    %s
                    <endEvent id="end"/>
                  </process>
                </definitions>
                """.formatted(key, waiting ? "Waiting" : "Finished", target, middle, tail);
    }
}
