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
 * capture's refusals and the notes on its flags, a transition's delivery outcome, a file import's
 * and an export's refusals (#9239) - each an entry of the platform catalog under
 * {@code generated.checks.<key>}, resolved in the reader's language. A third party's text (a mail
 * server's reason) is never one of them, and an exception's text never reaches them: it goes to the
 * log.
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

    /** The key of the sentence every refused import opens with, before its reason. */
    public static final String IMPORT_REFUSED_KEY = "importRefused";

    /** The default text of the sentence every refused import opens with, before its reason. */
    public static final String IMPORT_REFUSED_TEXT = "The file was not imported - nothing was saved. {reason}";

    /** The key of the refusal of an imported file without a record. */
    public static final String IMPORT_NO_RECORD_KEY = "importNoRecord";

    /** The default text of the refusal of an imported file without a record. */
    public static final String IMPORT_NO_RECORD_TEXT = "The file holds no record.";

    /** The key of the refusal of an imported file one of whose records cannot be read. */
    public static final String IMPORT_RECORD_REFUSED_KEY = "importRecordRefused";

    /** The default text of the refusal of an imported file one of whose records cannot be read. */
    public static final String IMPORT_RECORD_REFUSED_TEXT = "Record {record}: {reason}";

    /** The key of the refusal of an imported record without a value of the duplicate key. */
    public static final String IMPORT_KEY_MISSING_KEY = "importKeyMissing";

    /** The default text of the refusal of an imported record without a value of the duplicate key. */
    public static final String IMPORT_KEY_MISSING_TEXT = "Record {record} has no '{label}', part of the duplicate key.";

    /**
     * The key of the refusal of an imported record repeating the key of an earlier record of its file.
     */
    public static final String IMPORT_RECORD_REPEATED_KEY = "importRecordRepeated";

    /**
     * The default text of the refusal of an imported record repeating the key of an earlier record of
     * its file.
     */
    public static final String IMPORT_RECORD_REPEATED_TEXT = "Record {record} repeats {key} of an earlier record of the file.";

    /** The key of the refusal of an imported record whose key was already imported. */
    public static final String IMPORT_ALREADY_IMPORTED_KEY = "importAlreadyImported";

    /** The default text of the refusal of an imported record whose key was already imported. */
    public static final String IMPORT_ALREADY_IMPORTED_TEXT = "Record {record} was already imported: {key}.";

    /** The key of the refusal of an imported file whose records could not be saved. */
    public static final String IMPORT_NOT_SAVED_KEY = "importNotSaved";

    /** The default text of the refusal of an imported file whose records could not be saved. */
    public static final String IMPORT_NOT_SAVED_TEXT = "The records could not be saved - nothing was imported.";

    /** The key of the warning on an import whose post-import step failed. */
    public static final String IMPORT_HOOK_FAILED_KEY = "importHookFailed";

    /** The default text of the warning on an import whose post-import step failed. */
    public static final String IMPORT_HOOK_FAILED_TEXT = "A step after the import failed - the imported records stay saved.";

    /** The key of the refusal of an export run without one of its required parameters. */
    public static final String EXPORT_PARAMETER_REQUIRED_KEY = "exportParameterRequired";

    /** The default text of the refusal of an export run without one of its required parameters. */
    public static final String EXPORT_PARAMETER_REQUIRED_TEXT = "The parameter [{parameter}] is required.";

    /** The key of the refusal of an export run with a parameter value that cannot be read. */
    public static final String EXPORT_PARAMETER_INVALID_KEY = "exportParameterInvalid";

    /** The default text of the refusal of an export run with a parameter value that cannot be read. */
    public static final String EXPORT_PARAMETER_INVALID_TEXT = "The value [{value}] of the parameter [{parameter}] cannot be read.";

    /** The key of the refusal of an export run in a language its file is not written in. */
    public static final String EXPORT_LANGUAGE_NOT_OFFERED_KEY = "exportLanguageNotOffered";

    /** The default text of the refusal of an export run in a language its file is not written in. */
    public static final String EXPORT_LANGUAGE_NOT_OFFERED_TEXT = "The file is not written in [{language}] - choose one of {languages}.";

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

    /**
     * A refused import as its person reads it: that nothing of the file was saved, then why, so they
     * can fix the file and upload it again. The reason's own key rides along as {@code reasonKey}.
     *
     * @param reason why the file was refused - its message, translation key and parameters
     * @return the refusal - HTTP 400 or 409 with the key, as the import answers it
     */
    public static ValidationException importRefused(ValidationException reason) {
        return reason.getMessageKey() == null ? importRefused(reason.getMessage())
                : CheckMessages.refusal(key(IMPORT_REFUSED_KEY), IMPORT_REFUSED_TEXT, "reason", reason.getMessage(), "reasonKey",
                        reason.getMessageKey());
    }

    /**
     * A refused import whose reason is no catalog sentence of its own.
     *
     * @param reason why the file was refused, in the reader's language
     * @return the refusal - HTTP 400 or 409 with the key, as the import answers it
     */
    public static ValidationException importRefused(String reason) {
        return CheckMessages.refusal(key(IMPORT_REFUSED_KEY), IMPORT_REFUSED_TEXT, "reason", reason);
    }

    /**
     * The refusal of an imported file without a record.
     *
     * @return the refusal - HTTP 400 with the key
     */
    public static ValidationException importNoRecord() {
        return CheckMessages.refusal(key(IMPORT_NO_RECORD_KEY), IMPORT_NO_RECORD_TEXT);
    }

    /**
     * The refusal of an imported file one of whose records cannot be read.
     *
     * @param record the record's 1-based position in the file
     * @param reason why the record cannot be read
     * @return the refusal - HTTP 400 with the key
     */
    public static ValidationException importRecordRefused(int record, String reason) {
        return CheckMessages.refusal(key(IMPORT_RECORD_REFUSED_KEY), IMPORT_RECORD_REFUSED_TEXT, "record", record, "reason", reason);
    }

    /**
     * The refusal of an imported record without a value of the duplicate key.
     *
     * @param record the record's 1-based position in the file
     * @param label the label of the key's field, in the reader's language
     * @return the refusal - HTTP 400 with the key
     */
    public static ValidationException importKeyMissing(int record, String label) {
        return CheckMessages.refusal(key(IMPORT_KEY_MISSING_KEY), IMPORT_KEY_MISSING_TEXT, "record", record, "label", label);
    }

    /**
     * The refusal of an imported record repeating the key of an earlier record of its file.
     *
     * @param record the record's 1-based position in the file
     * @param duplicateKey the key's fields and values, named by their labels in the reader's language
     * @return the refusal - answered 409 by the import
     */
    public static ValidationException importRecordRepeated(int record, String duplicateKey) {
        return CheckMessages.refusal(key(IMPORT_RECORD_REPEATED_KEY), IMPORT_RECORD_REPEATED_TEXT, "record", record, "key", duplicateKey);
    }

    /**
     * The refusal of an imported record whose key was already imported.
     *
     * @param record the record's 1-based position in the file
     * @param duplicateKey the key's fields and values, named by their labels in the reader's language
     * @return the refusal - answered 409 by the import
     */
    public static ValidationException importAlreadyImported(int record, String duplicateKey) {
        return CheckMessages.refusal(key(IMPORT_ALREADY_IMPORTED_KEY), IMPORT_ALREADY_IMPORTED_TEXT, "record", record, "key", duplicateKey);
    }

    /**
     * The refusal of an imported file whose records could not be saved - the failure itself goes to the
     * log.
     *
     * @return the refusal - HTTP 400 with the key
     */
    public static ValidationException importNotSaved() {
        return CheckMessages.refusal(key(IMPORT_NOT_SAVED_KEY), IMPORT_NOT_SAVED_TEXT);
    }

    /**
     * The warning on an import whose post-import step failed - the failure itself goes to the log.
     *
     * @return the warning in the reader's language
     */
    public static String importHookFailed() {
        return CheckMessages.message(key(IMPORT_HOOK_FAILED_KEY), IMPORT_HOOK_FAILED_TEXT);
    }

    /**
     * The refusal of an export run without one of its required parameters.
     *
     * @param parameter the parameter's name, as the caller passes it
     * @return the refusal - HTTP 400 with the key
     */
    public static ValidationException exportParameterRequired(String parameter) {
        return CheckMessages.refusal(key(EXPORT_PARAMETER_REQUIRED_KEY), EXPORT_PARAMETER_REQUIRED_TEXT, "parameter", parameter);
    }

    /**
     * The refusal of an export run with a parameter value that cannot be read.
     *
     * @param parameter the parameter's name, as the caller passes it
     * @param value the value as the caller passed it
     * @return the refusal - HTTP 400 with the key
     */
    public static ValidationException exportParameterInvalid(String parameter, Object value) {
        return CheckMessages.refusal(key(EXPORT_PARAMETER_INVALID_KEY), EXPORT_PARAMETER_INVALID_TEXT, "parameter", parameter, "value",
                value);
    }

    /**
     * The refusal of an export run in a language its file is not written in (#9159).
     *
     * @param language the language the run asked for
     * @param languages the languages the file is written in, as the caller lists them
     * @return the refusal - HTTP 400 with the key
     */
    public static ValidationException exportLanguageNotOffered(String language, String languages) {
        return CheckMessages.refusal(key(EXPORT_LANGUAGE_NOT_OFFERED_KEY), EXPORT_LANGUAGE_NOT_OFFERED_TEXT, "language", language,
                "languages", languages);
    }

    private static String key(String name) {
        return CheckMessages.PLATFORM_CATALOG + ".checks." + name;
    }
}
