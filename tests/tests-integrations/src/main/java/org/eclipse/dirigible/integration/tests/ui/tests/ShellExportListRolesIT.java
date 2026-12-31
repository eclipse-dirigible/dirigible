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

import static com.codeborne.selenide.Condition.exist;
import static com.codeborne.selenide.Condition.hidden;
import static com.codeborne.selenide.Condition.visible;
import static com.codeborne.selenide.Selenide.$;
import static com.codeborne.selenide.Selenide.executeJavaScript;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.doThrow;

import java.io.IOException;
import java.time.Duration;

import org.eclipse.dirigible.components.base.http.roles.Roles;
import org.eclipse.dirigible.components.data.export.service.DataAsyncExportService;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.ide.IDEFactory;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.eclipse.dirigible.tests.framework.util.SleepUtil;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.codeborne.selenide.Condition;
import com.codeborne.selenide.SelenideElement;

/**
 * The list of database exports in the Workbench header, by the role of the user (#8240, #9389).
 * Only ADMINISTRATOR and OPERATOR may read it, so a user with only DEVELOPER is answered 403 when
 * the shell loads - which used to open the "Could not get export list" dialog over the Workbench.
 * It now means there is no exports button, while a real failure for a user who may read the list
 * still opens the dialog.
 */
// One Dirigible boot for the whole class: every method signs in with a user of its own.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ShellExportListRolesIT extends UserInterfaceIntegrationTest {

    private static final String PASSWORD = "secret";

    private static final String WORKBENCH = "/services/web/shell-ide/?perspective=workbench";

    /** Where OPERATOR and ADMINISTRATOR work: the workspaces of the Workbench are DEVELOPER only. */
    private static final String DATABASE_PERSPECTIVE = "/services/web/shell-ide/?perspective=database";

    private static final String DIALOG_TITLE = "Could not get export list";

    /** Longer than the two seconds after which the shell asks again while an export is running. */
    private static final int QUIET_SECONDS = 5;

    /** How many requests for the export list the open shell has had answered. */
    private static final String ANSWERED_REQUESTS = """
            return performance.getEntriesByType('resource')
                .filter(function (entry) { return entry.name.indexOf('/services/data/export-async/') > 0 && entry.responseEnd > 0; })
                .length;
            """;

    @Autowired
    private SecurityUtil securityUtil;

    @Autowired
    private IDEFactory ideFactory;

    @MockitoSpyBean
    private DataAsyncExportService exportService;

    @Test
    void a_developer_opens_the_workbench_without_a_dialog_and_without_the_exports_button() {
        openIdeAs("exportsdeveloper", Roles.DEVELOPER, WORKBENCH);

        awaitExportListAnswered();
        // The dialog opens after the answer, and so would a second request.
        SleepUtil.sleepSeconds(QUIET_SECONDS);

        messageBox().shouldNot(exist);
        exportsButton().should(exist)
                       .shouldBe(hidden);
        assertThat(answeredRequests()).isEqualTo(1);
    }

    @Test
    void an_operator_sees_the_exports_button_and_opens_the_list() {
        openIdeAs("exportsoperator", Roles.OPERATOR, DATABASE_PERSPECTIVE);

        exportsButton().shouldBe(visible)
                       .click();

        $(".notification-popover .fd-message-page__title").shouldBe(visible)
                                                          .shouldHave(Condition.exactText("No Exports"));
    }

    @Test
    void a_failure_for_a_user_who_may_read_the_list_opens_the_dialog() throws IOException {
        doThrow(new IOException("The exports folder cannot be read")).when(exportService)
                                                                     .get();

        openIdeAs("exportsadministrator", Roles.ADMINISTRATOR, DATABASE_PERSPECTIVE);

        messageBox().shouldBe(visible)
                    .shouldHave(Condition.text(DIALOG_TITLE));
        exportsButton().shouldBe(visible);
    }

    private void openIdeAs(String username, Roles role, String path) {
        securityUtil.ensureUserInDefaultTenant(username, PASSWORD, role.getRoleName());
        ideFactory.create(username, PASSWORD)
                  .openPath(path);
        $("#perspective-workbench").shouldBe(visible);
    }

    private static void awaitExportListAnswered() {
        await().pollInSameThread()
               .atMost(Duration.ofSeconds(30))
               .until(() -> answeredRequests() > 0);
    }

    private static long answeredRequests() {
        Long count = executeJavaScript(ANSWERED_REQUESTS);
        return count == null ? 0 : count;
    }

    /** The alert of the shell, whatever its title. */
    private static SelenideElement messageBox() {
        return $(".fd-message-box");
    }

    private static SelenideElement exportsButton() {
        return $("#exports");
    }
}
