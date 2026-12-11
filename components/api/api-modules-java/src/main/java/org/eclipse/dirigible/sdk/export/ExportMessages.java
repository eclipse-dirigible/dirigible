/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.export;

import org.eclipse.dirigible.sdk.db.RefusedArgumentException;

/**
 * The sentences an export refuses data with (dirigible #9276) - a value its file cannot carry
 * exactly, and the run that failed because of it - each an entry of the platform catalog under
 * {@code generated.checks.<key>}, resolved in the reader's language. A refusal of the export's own
 * layout (a width, a scale, a delimiter, an encoding), which the intent parser already validates,
 * stays a plain {@link IllegalArgumentException}: no data can raise it.
 */
public final class ExportMessages {
    /** The key of the refusal of a text wider than its positional field. */
    public static final String EXPORT_TOO_WIDE_KEY = "exportTooWide";

    /** The default text of the refusal of a text wider than its positional field. */
    public static final String EXPORT_TOO_WIDE_TEXT = "Field [{field}]: [{value}] is {length} characters, wider than its {width}.";

    /** The key of the refusal of a value of a numeric field that is not a number. */
    public static final String EXPORT_NOT_NUMBER_KEY = "exportNotNumber";

    /** The default text of the refusal of a value of a numeric field that is not a number. */
    public static final String EXPORT_NOT_NUMBER_TEXT = "Field [{field}]: [{value}] is not a number.";

    /** The key of the refusal of a value of a date field that is not a date. */
    public static final String EXPORT_NOT_DATE_KEY = "exportNotDate";

    /** The default text of the refusal of a value of a date field that is not a date. */
    public static final String EXPORT_NOT_DATE_TEXT = "Field [{field}]: [{value}] is not a date.";

    /**
     * The key of the refusal of a value its normalisation would change beyond case, punctuation and
     * whitespace.
     */
    public static final String EXPORT_LOSS_KEY = "exportLoss";

    /**
     * The default text of the refusal of a value its normalisation would change beyond case,
     * punctuation and whitespace.
     */
    public static final String EXPORT_LOSS_TEXT =
            "Field [{field}]: [{value}] would be written as [{written}], which changes more than case, punctuation and whitespace.";

    /** The key of the refusal of a value carrying a character its field does not allow. */
    public static final String EXPORT_DISALLOWED_KEY = "exportDisallowed";

    /** The default text of the refusal of a value carrying a character its field does not allow. */
    public static final String EXPORT_DISALLOWED_TEXT = "Field [{field}]: [{value}] carries [{character}], which the field does not allow.";

    /** The key of the refusal of a value a delimited file without quoting cannot carry. */
    public static final String EXPORT_UNQUOTED_KEY = "exportUnquoted";

    /** The default text of the refusal of a value a delimited file without quoting cannot carry. */
    public static final String EXPORT_UNQUOTED_TEXT =
            "Field [{field}]: [{value}] carries the delimiter or a line break and the format quotes nothing.";

    /** The key of the refusal of a value carrying a character XML does not allow. */
    public static final String EXPORT_XML_CHARACTER_KEY = "exportXmlCharacter";

    /** The default text of the refusal of a value carrying a character XML does not allow. */
    public static final String EXPORT_XML_CHARACTER_TEXT = "Field [{field}] carries character U+{codePoint}, which XML does not allow.";

    /** The key of the refusal of a value carrying a character the file's encoding cannot represent. */
    public static final String EXPORT_UNENCODABLE_KEY = "exportUnencodable";

    /**
     * The default text of the refusal of a value carrying a character the file's encoding cannot
     * represent.
     */
    public static final String EXPORT_UNENCODABLE_TEXT =
            "Field [{field}]: [{value}] carries [{character}], which {encoding} cannot represent.";

    /** The key of the refusal of a record the XML writer refuses. */
    public static final String EXPORT_XML_RECORD_KEY = "exportXmlRecord";

    /** The default text of the refusal of a record the XML writer refuses. */
    public static final String EXPORT_XML_RECORD_TEXT = "The record cannot be written as XML: {reason}";

    /** The key of the refusal of a record of the file that cannot be written exactly. */
    public static final String EXPORT_RECORD_REFUSED_KEY = "exportRecordRefused";

    /** The default text of the refusal of a record of the file that cannot be written exactly. */
    public static final String EXPORT_RECORD_REFUSED_TEXT = "Record {record} [{element}]: {reason}";

    /** The key of the refusal of a value a total cannot add. */
    public static final String EXPORT_NOT_TOTAL_KEY = "exportNotTotal";

    /** The default text of the refusal of a value a total cannot add. */
    public static final String EXPORT_NOT_TOTAL_TEXT = "[{value}] is not a number, so it cannot be totalled.";

    /** The key of the refusal of a file its encoding cannot carry. */
    public static final String EXPORT_NOT_WRITABLE_KEY = "exportNotWritable";

    /** The default text of the refusal of a file its encoding cannot carry. */
    public static final String EXPORT_NOT_WRITABLE_TEXT = "The export cannot be written in {encoding}.";

    /** The key of the refusal of an export run the data cannot be written in its format for. */
    public static final String EXPORT_FAILED_KEY = "exportFailed";

    /**
     * The default text of the refusal of an export run the data cannot be written in its format for.
     */
    public static final String EXPORT_FAILED_TEXT = "The export could not be written: {reason}";

    private ExportMessages() {}

    /**
     * The refusal of a text wider than its positional field.
     *
     * @param field the field's name
     * @param value the text
     * @param length its length
     * @param width the field's width
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException tooWide(String field, String value, int length, int width) {
        return RefusedArgumentException.platform(EXPORT_TOO_WIDE_KEY, EXPORT_TOO_WIDE_TEXT, "field", field, "value", value, "length",
                length, "width", width);
    }

    /**
     * The refusal of a value of a numeric field that is not a number.
     *
     * @param field the field's name
     * @param value the value
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException notNumber(String field, Object value) {
        return RefusedArgumentException.platform(EXPORT_NOT_NUMBER_KEY, EXPORT_NOT_NUMBER_TEXT, "field", field, "value", value);
    }

    /**
     * The refusal of a value of a date field that is not a date.
     *
     * @param field the field's name
     * @param value the value
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException notDate(String field, String value) {
        return RefusedArgumentException.platform(EXPORT_NOT_DATE_KEY, EXPORT_NOT_DATE_TEXT, "field", field, "value", value);
    }

    /**
     * The refusal of a value its normalisation would change beyond case, punctuation and whitespace.
     *
     * @param field the field's name
     * @param value the value
     * @param written what it would be written as
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException loss(String field, String value, String written) {
        return RefusedArgumentException.platform(EXPORT_LOSS_KEY, EXPORT_LOSS_TEXT, "field", field, "value", value, "written", written);
    }

    /**
     * The refusal of a value carrying a character its field does not allow.
     *
     * @param field the field's name
     * @param value the value
     * @param character the character
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException disallowed(String field, String value, String character) {
        return RefusedArgumentException.platform(EXPORT_DISALLOWED_KEY, EXPORT_DISALLOWED_TEXT, "field", field, "value", value, "character",
                character);
    }

    /**
     * The refusal of a value a delimited file without quoting cannot carry.
     *
     * @param field the field's name
     * @param value the value
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException unquoted(String field, String value) {
        return RefusedArgumentException.platform(EXPORT_UNQUOTED_KEY, EXPORT_UNQUOTED_TEXT, "field", field, "value", value);
    }

    /**
     * The refusal of a value carrying a character XML does not allow.
     *
     * @param field the field's name
     * @param codePoint the character's code point, in hex
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException xmlCharacter(String field, String codePoint) {
        return RefusedArgumentException.platform(EXPORT_XML_CHARACTER_KEY, EXPORT_XML_CHARACTER_TEXT, "field", field, "codePoint",
                codePoint);
    }

    /**
     * The refusal of a value carrying a character the file's encoding cannot represent.
     *
     * @param field the field's name
     * @param value the value
     * @param character the character
     * @param encoding the file's encoding
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException unencodable(String field, String value, String character, String encoding) {
        return RefusedArgumentException.platform(EXPORT_UNENCODABLE_KEY, EXPORT_UNENCODABLE_TEXT, "field", field, "value", value,
                "character", character, "encoding", encoding);
    }

    /**
     * The refusal of a record the XML writer refuses.
     *
     * @param reason the XML writer's own reason
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException xmlRecord(String reason) {
        return RefusedArgumentException.platform(EXPORT_XML_RECORD_KEY, EXPORT_XML_RECORD_TEXT, "reason", reason);
    }

    /**
     * The refusal of a record of the file that cannot be written exactly.
     *
     * @param record the record's 1-based position in the file
     * @param element the record's type
     * @param reason why, in the reader's language
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException recordRefused(int record, String element, String reason) {
        return RefusedArgumentException.platform(EXPORT_RECORD_REFUSED_KEY, EXPORT_RECORD_REFUSED_TEXT, "record", record, "element",
                element, "reason", reason);
    }

    /**
     * The refusal of a value a total cannot add.
     *
     * @param value the value
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException notTotal(Object value) {
        return RefusedArgumentException.platform(EXPORT_NOT_TOTAL_KEY, EXPORT_NOT_TOTAL_TEXT, "value", value);
    }

    /**
     * The refusal of a file its encoding cannot carry.
     *
     * @param encoding the file's encoding
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException notWritable(String encoding) {
        return RefusedArgumentException.platform(EXPORT_NOT_WRITABLE_KEY, EXPORT_NOT_WRITABLE_TEXT, "encoding", encoding);
    }

    /**
     * The refusal of an export run the data cannot be written in its format for.
     *
     * @param reason why, in the reader's language
     * @return the refusal, its message in the reader's language
     */
    public static RefusedArgumentException failed(String reason) {
        return RefusedArgumentException.platform(EXPORT_FAILED_KEY, EXPORT_FAILED_TEXT, "reason", reason);
    }
}
