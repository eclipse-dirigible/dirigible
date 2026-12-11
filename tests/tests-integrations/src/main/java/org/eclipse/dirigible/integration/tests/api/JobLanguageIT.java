/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.mail.GreenMailConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import com.icegreen.greenmail.util.GreenMail;

import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.internet.MimeMessage;

/**
 * #9162: work no person is behind - a Quartz job - is in the installation's default language. A
 * refusal the job raises reads in the language its mail is delivered in, the way a generated
 * {@code schedules[].notify} resolves its subject ({@code Print.defaultLanguage()}): both Bulgarian
 * where the default is {@code bg}, both English where it is {@code en}. Before, the refusal fell
 * back to a hard English whatever the default was.
 *
 * <p>
 * The job mails its subject and, as the body, the refusal's message, so one delivered message shows
 * both answers side by side.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class JobLanguageIT extends IntegrationTest {

    static {
        GreenMailConfig.configureDirigibleEmailService();
    }

    private static final String PROJECT = "job-language-it";

    private static final String PROJECT_PATH = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT;

    private static final String LANGUAGES = DirigibleConfig.APPLICATION_LANGUAGES.getKey();

    private static final String RECIPIENT = "reader@job-language.test";

    private static final long MAIL_TIMEOUT_SECONDS = 120;

    private static final String JOB = """
            package demo;

            import java.util.HashMap;
            import java.util.List;
            import java.util.Map;

            import org.eclipse.dirigible.sdk.component.Component;
            import org.eclipse.dirigible.sdk.db.CheckMessages;
            import org.eclipse.dirigible.sdk.job.JobHandler;
            import org.eclipse.dirigible.sdk.mail.Mail;
            import org.eclipse.dirigible.sdk.print.Print;

            @Component
            public class ReminderJob implements JobHandler {

                @Override
                public String cron() {
                    return "0/2 * * * * ?";
                }

                @Override
                public void run() {
                    String subject = CheckMessages.messageIn(Print.defaultLanguage(), "job-language-it:mail.subject", "Reminder");
                    String refusal = CheckMessages.refusal("job-language-it:checks.refused", "The note was refused")
                                                  .getMessage();
                    Map part = new HashMap();
                    part.put("type", "text");
                    part.put("contentType", "text/plain");
                    part.put("text", refusal);
                    try {
                        Mail.sendAsApplication(new String[] {"%s"}, new String[0], new String[0], subject, List.of(part));
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }
            }
            """.formatted(RECIPIENT);

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private GreenMail greenMail;

    @Test
    void a_jobs_refusal_reads_in_the_language_of_its_mail() {
        Configuration.set(LANGUAGES, "bg,en");
        write("/i18n/en-US/messages.json",
                "{ \"mail\": { \"subject\": \"Reminder\" }, \"checks\": { \"refused\": \"The note was refused\" } }");
        write("/i18n/bg-BG/messages.json",
                "{ \"mail\": { \"subject\": \"Напомняне\" }, \"checks\": { \"refused\": \"Бележката е отказана\" } }");
        write("/demo/ReminderJob.java", JOB);
        synchronizationProcessor.forceProcessSynchronizers();

        awaitMail("Напомняне", "Бележката е отказана");

        Configuration.set(LANGUAGES, "en,bg");
        awaitMail("Reminder", "The note was refused");
    }

    /** Waits for a mail to the recipient with this subject and body. */
    private void awaitMail(String subject, String body) {
        await().atMost(MAIL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
               .pollInterval(1, TimeUnit.SECONDS)
               .until(() -> received(subject, body));
    }

    private boolean received(String subject, String body) throws MessagingException, IOException {
        for (MimeMessage message : greenMail.getReceivedMessages()) {
            if (subject.equals(message.getSubject()) && message.getAllRecipients()[0].toString()
                                                                                     .equals(RECIPIENT)
                    && text(message).contains(body)) {
                return true;
            }
        }
        return false;
    }

    /** The message's text, its parts' joined when it has several. */
    private static String text(MimeMessage message) throws MessagingException, IOException {
        Object content = message.getContent();
        if (!(content instanceof Multipart multipart)) {
            return String.valueOf(content);
        }
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < multipart.getCount(); i++) {
            text.append(multipart.getBodyPart(i)
                                 .getContent());
        }
        return text.toString();
    }

    private void write(String path, String content) {
        repository.createResource(PROJECT_PATH + path, content.getBytes(StandardCharsets.UTF_8), false, "text/plain", true);
    }

    @AfterEach
    void cleanup() {
        Configuration.remove(LANGUAGES);
        if (repository.hasCollection(PROJECT_PATH)) {
            repository.removeCollection(PROJECT_PATH);
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
