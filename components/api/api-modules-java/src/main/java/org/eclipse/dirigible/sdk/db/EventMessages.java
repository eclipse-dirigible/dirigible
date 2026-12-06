/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.db;

/**
 * The sentences a generated event handler answers a person with (dirigible #9146) - a document
 * capture's refusals and the notes on its flags, a transition's delivery outcome - each an entry of
 * the platform catalog under {@code generated.checks.<key>}, resolved in the reader's language. A
 * third party's text (a mail server's reason) is never one of them, and an exception's text never
 * reaches them: it goes to the log.
 */
public final class EventMessages {

    /** The key of the refusal of an upload whose file cannot be read. */
    public static final String CAPTURE_FILE_UNREADABLE_KEY = "captureFileUnreadable";

    /** The default text of the refusal of an upload whose file cannot be read. */
    public static final String CAPTURE_FILE_UNREADABLE_TEXT = "The uploaded file cannot be read.";

    /** The key of the refusal of an upload without a file. */
    public static final String CAPTURE_NO_FILE_KEY = "captureNoFile";

    /** The default text of the refusal of an upload without a file. */
    public static final String CAPTURE_NO_FILE_TEXT = "The upload holds no file.";

    /** The key of the refusal of a line's upload that names no record to file it under. */
    public static final String CAPTURE_MASTER_REQUIRED_KEY = "captureMasterRequired";

    /** The default text of the refusal of a line's upload that names no record to file it under. */
    public static final String CAPTURE_MASTER_REQUIRED_TEXT = "Choose the record to capture the document under.";

    /** The key of the reason a capture created nothing: values the record needs were not read. */
    public static final String CAPTURE_VALUES_MISSING_KEY = "captureValuesMissing";

    /**
     * The default text of the reason a capture created nothing: values the record needs were not read.
     */
    public static final String CAPTURE_VALUES_MISSING_TEXT =
            "The document does not give every value a new record needs - the missing ones are flagged.";

    /** The key of the reason a capture created nothing: the record could not be saved. */
    public static final String CAPTURE_NOT_SAVED_KEY = "captureNotSaved";

    /** The default text of the reason a capture created nothing: the record could not be saved. */
    public static final String CAPTURE_NOT_SAVED_TEXT = "The record could not be saved.";

    /** The key of the note on a line left out because a value it requires was not read. */
    public static final String CAPTURE_LINE_VALUE_MISSING_KEY = "captureLineValueMissing";

    /** The default text of the note on a line left out because a value it requires was not read. */
    public static final String CAPTURE_LINE_VALUE_MISSING_TEXT = "A value the line requires was not read.";

    /** The key of the note on a value the document's code overrides. */
    public static final String CAPTURE_CODE_DIFFERS_KEY = "captureCodeDiffers";

    /** The default text of the note on a value the document's code overrides. */
    public static final String CAPTURE_CODE_DIFFERS_TEXT = "The document's code says {code}; the code's value was kept.";

    /** The key of the note on a printed value that differs from the one the record calculates. */
    public static final String CAPTURE_PRINTED_DIFFERS_KEY = "capturePrintedDiffers";

    /**
     * The default text of the note on a printed value that differs from the one the record calculates.
     */
    public static final String CAPTURE_PRINTED_DIFFERS_TEXT = "The document prints {printed}; the record holds {held}.";

    /** The key of the reason a transition's mail was not sent: its document could not be rendered. */
    public static final String NOTIFY_NOT_RENDERED_KEY = "notifyNotRendered";

    /**
     * The default text of the reason a transition's mail was not sent: its document could not be
     * rendered.
     */
    public static final String NOTIFY_NOT_RENDERED_TEXT = "the document could not be rendered";

    /** The key of the reason a transition mailed nobody: the record names no recipient. */
    public static final String NOTIFY_NO_RECIPIENT_KEY = "notifyNoRecipient";

    /** The default text of the reason a transition mailed nobody: the record names no recipient. */
    public static final String NOTIFY_NO_RECIPIENT_TEXT = "no recipient on the record";

    private EventMessages() {}

    /**
     * The refusal of an upload whose file cannot be read.
     *
     * @return the refusal - HTTP 400 with the key
     */
    public static ValidationException captureFileUnreadable() {
        return CheckMessages.refusal(key(CAPTURE_FILE_UNREADABLE_KEY), CAPTURE_FILE_UNREADABLE_TEXT);
    }

    /**
     * The refusal of an upload without a file.
     *
     * @return the refusal - HTTP 400 with the key
     */
    public static ValidationException captureNoFile() {
        return CheckMessages.refusal(key(CAPTURE_NO_FILE_KEY), CAPTURE_NO_FILE_TEXT);
    }

    /**
     * The refusal of a line's upload that names no record to file it under.
     *
     * @return the refusal - HTTP 400 with the key
     */
    public static ValidationException captureMasterRequired() {
        return CheckMessages.refusal(key(CAPTURE_MASTER_REQUIRED_KEY), CAPTURE_MASTER_REQUIRED_TEXT);
    }

    /**
     * Why a capture created nothing: values the record needs were not read - they are its flags.
     *
     * @return the sentence in the reader's language
     */
    public static String captureValuesMissing() {
        return CheckMessages.message(key(CAPTURE_VALUES_MISSING_KEY), CAPTURE_VALUES_MISSING_TEXT);
    }

    /**
     * Why a capture created nothing: the record could not be saved.
     *
     * @return the sentence in the reader's language
     */
    public static String captureNotSaved() {
        return CheckMessages.message(key(CAPTURE_NOT_SAVED_KEY), CAPTURE_NOT_SAVED_TEXT);
    }

    /**
     * The note on a line left out because a value it requires was not read.
     *
     * @return the sentence in the reader's language
     */
    public static String captureLineValueMissing() {
        return CheckMessages.message(key(CAPTURE_LINE_VALUE_MISSING_KEY), CAPTURE_LINE_VALUE_MISSING_TEXT);
    }

    /**
     * The note on a value the document's code overrides.
     *
     * @param code the code's value
     * @return the sentence in the reader's language
     */
    public static String captureCodeDiffers(Object code) {
        return CheckMessages.message(key(CAPTURE_CODE_DIFFERS_KEY), CAPTURE_CODE_DIFFERS_TEXT, "code", code);
    }

    /**
     * The note on a printed value that differs from the one the record calculates.
     *
     * @param printed the value the document prints
     * @param held the value the record holds
     * @return the sentence in the reader's language
     */
    public static String capturePrintedDiffers(Object printed, Object held) {
        return CheckMessages.message(key(CAPTURE_PRINTED_DIFFERS_KEY), CAPTURE_PRINTED_DIFFERS_TEXT, "printed", printed, "held", held);
    }

    /**
     * Why a transition's mail was not sent: its document could not be rendered.
     *
     * @return the reason in the reader's language
     */
    public static String notifyNotRendered() {
        return CheckMessages.message(key(NOTIFY_NOT_RENDERED_KEY), NOTIFY_NOT_RENDERED_TEXT);
    }

    /**
     * Why a transition mailed nobody: the record names no recipient.
     *
     * @return the reason in the reader's language
     */
    public static String notifyNoRecipient() {
        return CheckMessages.message(key(NOTIFY_NO_RECIPIENT_KEY), NOTIFY_NO_RECIPIENT_TEXT);
    }

    private static String key(String name) {
        return CheckMessages.PLATFORM_CATALOG + ".checks." + name;
    }
}
