/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Duration;

import org.junit.jupiter.api.Test;

/**
 * The run-time half of a notify block's texts (#9252): an empty value reads as nothing, and a
 * {@code {#if}} block is kept or left out on the outcome the generated code computed.
 */
class MailTextsTest {

    private static final String BODY = """
            Your request {Number} was declined.
            {#if declineReason}Reason: {declineReason}{/if}
            {#if Status == APPROVED}It is on its way.{/if}
            Regards""";

    @Test
    void anEmptyValueReadsAsNothing() {
        assertEquals("Request  for ",
                MailTexts.text(null, null, "Request {Number} for {customer.name}", "Number", null, "customer.name", null));
        assertEquals("<p></p>", MailTexts.html(null, null, "<p>{note}</p>", "note", null));
    }

    @Test
    void aBlockAloneOnItsLineTakesTheLineWithItWhenLeftOut() {
        assertEquals("Your request R-1 was declined.\nRegards", MailTexts.text(null, null, BODY, "Number", "R-1", "declineReason", null,
                "#if declineReason", false, "#if Status == APPROVED", false));
    }

    @Test
    void aKeptBlockKeepsItsLine() {
        assertEquals("Your request R-1 was declined.\nReason: late\nIt is on its way.\nRegards", MailTexts.text(null, null, BODY, "Number",
                "R-1", "declineReason", "late", "#if declineReason", true, "#if Status == APPROVED", true));
    }

    @Test
    void aBlockInsideALineLeavesTheRestOfTheLine() {
        String subject = "Request {Number}{#if urgent} (urgent){/if} received";
        assertEquals("Request R-1 received", MailTexts.text(null, null, subject, "Number", "R-1", "#if urgent", false));
        assertEquals("Request R-1 (urgent) received", MailTexts.text(null, null, subject, "Number", "R-1", "#if urgent", true));
    }

    @Test
    void aBlockWrittenOverSeveralLinesKeepsOnlyItsContentLines() {
        String body = "Hello\n{#if note}\nNote: {note}\n{/if}\nBye";
        assertEquals("Hello\nNote: n\nBye", MailTexts.text(null, null, body, "note", "n", "#if note", true));
        assertEquals("Hello\nBye", MailTexts.text(null, null, body, "note", null, "#if note", false));
    }

    @Test
    void theHtmlPartEscapesTheValuesNotTheMarkup() {
        assertEquals("<p>Reason: <b>Smith &amp; Sons &lt;Ltd&gt;</b></p>", MailTexts.html(null, null,
                "<p>{#if reason}Reason: <b>{reason}</b>{/if}</p>", "reason", "Smith & Sons <Ltd>", "#if reason", true));
    }

    @Test
    void aValueCannotOpenOrCloseABlock() {
        assertEquals("Reason: x{/if}{#if y}z",
                MailTexts.text(null, null, "{#if reason}Reason: {reason}{/if}", "reason", "x{/if}{#if y}z", "#if reason", true));
    }

    @Test
    void aConditionIsLookedUpTrimmed() {
        assertEquals("Request R-1 (urgent)",
                MailTexts.text(null, null, "Request {Number}{#if   urgent  } (urgent){/if}", "Number", "R-1", "#if urgent", true));
    }

    @Test
    void anUnclosedTagFollowedByALongRunOfSpacesIsReadInLinearTime() {
        String text = "{#if" + " ".repeat(50_000);
        assertEquals(text, assertTimeoutPreemptively(Duration.ofSeconds(10), () -> MailTexts.text(null, null, text)));
    }

    @Test
    void aConditionTheCodeDoesNotComputeLeavesItsBlockOut() {
        assertEquals("A\nB", MailTexts.text(null, null, "A\n{#if renamed}gone{/if}\nB"));
    }

    @Test
    void presenceIsANonBlankTextATrueBooleanOrAnyOtherValue() {
        assertFalse(MailTexts.present(null));
        assertFalse(MailTexts.present("  "));
        assertFalse(MailTexts.present(Boolean.FALSE));
        assertTrue(MailTexts.present("x"));
        assertTrue(MailTexts.present(Boolean.TRUE));
        assertTrue(MailTexts.present(BigDecimal.ZERO));
    }
}
