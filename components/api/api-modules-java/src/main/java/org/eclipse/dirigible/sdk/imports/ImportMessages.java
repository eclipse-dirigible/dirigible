/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.imports;

import org.eclipse.dirigible.sdk.db.RefusedArgumentException;

/**
 * The sentences the import readers refuse a file with (dirigible #9276) - a column, a value, a
 * statement line or entry they cannot read - each an entry of the platform catalog under
 * {@code generated.checks.<key>}, resolved in the reader's language. A refusal of the import's own
 * configuration (a column position, a separator, an encoding), which the intent parser already
 * validates, stays a plain {@link IllegalArgumentException}: no file can raise it.
 */
public final class ImportMessages {
    /** The key of the refusal of an imported file without the header line its columns are named in. */
    public static final String IMPORT_NO_HEADER_KEY = "importNoHeader";

    /**
     * The default text of the refusal of an imported file without the header line its columns are named
     * in.
     */
    public static final String IMPORT_NO_HEADER_TEXT = "The file has no header line.";

    /** The key of the refusal of an imported file without a column the import reads. */
    public static final String IMPORT_NO_COLUMN_KEY = "importNoColumn";

    /** The default text of the refusal of an imported file without a column the import reads. */
    public static final String IMPORT_NO_COLUMN_TEXT = "The file has no column [{column}] - its columns are {columns}.";

    /**
     * The key of the refusal of an imported record shorter than the column position it must provide.
     */
    public static final String IMPORT_RECORD_TOO_SHORT_KEY = "importRecordTooShort";

    /**
     * The default text of the refusal of an imported record shorter than the column position it must
     * provide.
     */
    public static final String IMPORT_RECORD_TOO_SHORT_TEXT = "Record {record} has {found} columns, so it has no column {position}.";

    /** The key of the refusal of an imported record shorter than the named column it must provide. */
    public static final String IMPORT_RECORD_NO_VALUE_KEY = "importRecordNoValue";

    /**
     * The default text of the refusal of an imported record shorter than the named column it must
     * provide.
     */
    public static final String IMPORT_RECORD_NO_VALUE_TEXT = "Record {record} has {found} columns, so it has no value for [{column}].";

    /** The key of the refusal of an imported file with a quote left open. */
    public static final String IMPORT_QUOTE_OPEN_KEY = "importQuoteOpen";

    /** The default text of the refusal of an imported file with a quote left open. */
    public static final String IMPORT_QUOTE_OPEN_TEXT = "A quote opened on line {line} is never closed.";

    /**
     * The key of the refusal of an imported value that is not a number by the import's rules, which
     * declare no grouping.
     */
    public static final String IMPORT_NOT_DECIMAL_KEY = "importNotDecimal";

    /**
     * The default text of the refusal of an imported value that is not a number by the import's rules,
     * which declare no grouping.
     */
    public static final String IMPORT_NOT_DECIMAL_TEXT =
            "[{value}] is not a number with decimal separator [{decimal}] and no grouping separator.";

    /** The key of the refusal of an imported value that is not a number by the import's rules. */
    public static final String IMPORT_NOT_DECIMAL_GROUPED_KEY = "importNotDecimalGrouped";

    /**
     * The default text of the refusal of an imported value that is not a number by the import's rules.
     */
    public static final String IMPORT_NOT_DECIMAL_GROUPED_TEXT =
            "[{value}] is not a number with decimal separator [{decimal}] and grouping [{grouping}].";

    /** The key of the refusal of an imported value that is not a number. */
    public static final String IMPORT_NOT_NUMBER_KEY = "importNotNumber";

    /** The default text of the refusal of an imported value that is not a number. */
    public static final String IMPORT_NOT_NUMBER_TEXT = "[{value}] is not a number.";

    /** The key of the refusal of an imported value that is not a whole number in the integer range. */
    public static final String IMPORT_NOT_INTEGER_KEY = "importNotInteger";

    /**
     * The default text of the refusal of an imported value that is not a whole number in the integer
     * range.
     */
    public static final String IMPORT_NOT_INTEGER_TEXT = "[{value}] is not a whole number in the integer range.";

    /** The key of the refusal of an imported value that is not a whole number in the long range. */
    public static final String IMPORT_NOT_LONG_KEY = "importNotLong";

    /**
     * The default text of the refusal of an imported value that is not a whole number in the long
     * range.
     */
    public static final String IMPORT_NOT_LONG_TEXT = "[{value}] is not a whole number in the long range.";

    /** The key of the refusal of an imported value that is not a yes/no value. */
    public static final String IMPORT_NOT_YES_NO_KEY = "importNotYesNo";

    /** The default text of the refusal of an imported value that is not a yes/no value. */
    public static final String IMPORT_NOT_YES_NO_TEXT = "[{value}] is not a yes/no value.";

    /** The key of the refusal of an imported value that is not a date in the import's format. */
    public static final String IMPORT_NOT_DATE_KEY = "importNotDate";

    /**
     * The default text of the refusal of an imported value that is not a date in the import's format.
     */
    public static final String IMPORT_NOT_DATE_TEXT = "[{value}] is not a date in the format [{pattern}].";

    /** The key of the refusal of an imported value that is not an ISO timestamp. */
    public static final String IMPORT_NOT_ISO_TIMESTAMP_KEY = "importNotIsoTimestamp";

    /** The default text of the refusal of an imported value that is not an ISO timestamp. */
    public static final String IMPORT_NOT_ISO_TIMESTAMP_TEXT = "[{value}] is not an ISO timestamp.";

    /** The key of the refusal of an imported value that is not a timestamp in the import's format. */
    public static final String IMPORT_NOT_TIMESTAMP_KEY = "importNotTimestamp";

    /**
     * The default text of the refusal of an imported value that is not a timestamp in the import's
     * format.
     */
    public static final String IMPORT_NOT_TIMESTAMP_TEXT = "[{value}] is not a timestamp in the format [{pattern}].";

    /** The key of the refusal of an imported file that is not text in the encoding it is read in. */
    public static final String IMPORT_NOT_TEXT_KEY = "importNotText";

    /**
     * The default text of the refusal of an imported file that is not text in the encoding it is read
     * in.
     */
    public static final String IMPORT_NOT_TEXT_TEXT = "The file is not valid {encoding} text - check the encoding it was exported in.";

    /** The key of the refusal of an MT940 file without a statement line. */
    public static final String IMPORT_NO_MT940_LINE_KEY = "importNoMt940Line";

    /** The default text of the refusal of an MT940 file without a statement line. */
    public static final String IMPORT_NO_MT940_LINE_TEXT = "The file holds no MT940 statement line (:61:).";

    /** The key of the refusal of an MT940 statement line that is not a valid :61: field. */
    public static final String IMPORT_MT940_LINE_INVALID_KEY = "importMt940LineInvalid";

    /** The default text of the refusal of an MT940 statement line that is not a valid :61: field. */
    public static final String IMPORT_MT940_LINE_INVALID_TEXT = "Statement line {line} is not a valid :61: field [{field}].";

    /** The key of the refusal of an MT940 statement line with an invalid value date. */
    public static final String IMPORT_MT940_VALUE_DATE_KEY = "importMt940ValueDate";

    /** The default text of the refusal of an MT940 statement line with an invalid value date. */
    public static final String IMPORT_MT940_VALUE_DATE_TEXT = "Statement line {line} has an invalid value date [{date}].";

    /** The key of the refusal of an MT940 statement line with an invalid entry date. */
    public static final String IMPORT_MT940_ENTRY_DATE_KEY = "importMt940EntryDate";

    /** The default text of the refusal of an MT940 statement line with an invalid entry date. */
    public static final String IMPORT_MT940_ENTRY_DATE_TEXT = "Statement line {line} has an invalid entry date [{date}].";

    /** The key of the refusal of an XML file that is not a camt.053 statement. */
    public static final String IMPORT_NOT_CAMT053_KEY = "importNotCamt053";

    /** The default text of the refusal of an XML file that is not a camt.053 statement. */
    public static final String IMPORT_NOT_CAMT053_TEXT =
            "The file is not a camt.053 bank-to-customer statement (no BkToCstmrStmt under {root}).";

    /** The key of the refusal of a camt.053 file without an entry. */
    public static final String IMPORT_NO_CAMT053_ENTRY_KEY = "importNoCamt053Entry";

    /** The default text of the refusal of a camt.053 file without an entry. */
    public static final String IMPORT_NO_CAMT053_ENTRY_TEXT = "The file holds no camt.053 statement entry (Ntry).";

    /** The key of the refusal of a camt.053 entry without its amount or direction. */
    public static final String IMPORT_CAMT_ENTRY_NO_AMOUNT_KEY = "importCamtEntryNoAmount";

    /** The default text of the refusal of a camt.053 entry without its amount or direction. */
    public static final String IMPORT_CAMT_ENTRY_NO_AMOUNT_TEXT = "Entry {entry} has no Amt or no CdtDbtInd.";

    /** The key of the refusal of a transaction of a camt.053 batch entry without its own amount. */
    public static final String IMPORT_CAMT_TRANSACTION_NO_AMOUNT_KEY = "importCamtTransactionNoAmount";

    /**
     * The default text of the refusal of a transaction of a camt.053 batch entry without its own
     * amount.
     */
    public static final String IMPORT_CAMT_TRANSACTION_NO_AMOUNT_TEXT =
            "Entry {entry} transaction {transaction} has no amount (Amt or AmtDtls/TxAmt/Amt) - the entry books {transactions} transactions, so its parts cannot be told apart.";

    /**
     * The key of the refusal of a camt.053 batch entry whose transactions do not add up to its amount.
     */
    public static final String IMPORT_CAMT_ENTRY_SUM_KEY = "importCamtEntrySum";

    /**
     * The default text of the refusal of a camt.053 batch entry whose transactions do not add up to its
     * amount.
     */
    public static final String IMPORT_CAMT_ENTRY_SUM_TEXT =
            "Entry {entry} books {amount}, but its {transactions} transactions add up to {total}.";

    /** The key of the refusal of a camt.053 entry with an unknown direction. */
    public static final String IMPORT_CAMT_ENTRY_DIRECTION_KEY = "importCamtEntryDirection";

    /** The default text of the refusal of a camt.053 entry with an unknown direction. */
    public static final String IMPORT_CAMT_ENTRY_DIRECTION_TEXT = "Entry {entry} has an unknown CdtDbtInd [{direction}].";

    /** The key of the refusal of a transaction of a camt.053 entry with an unknown direction. */
    public static final String IMPORT_CAMT_TRANSACTION_DIRECTION_KEY = "importCamtTransactionDirection";

    /**
     * The default text of the refusal of a transaction of a camt.053 entry with an unknown direction.
     */
    public static final String IMPORT_CAMT_TRANSACTION_DIRECTION_TEXT =
            "Entry {entry} transaction {transaction} has an unknown CdtDbtInd [{direction}].";

    /** The key of the refusal of a camt.053 entry with an invalid amount. */
    public static final String IMPORT_CAMT_ENTRY_AMOUNT_KEY = "importCamtEntryAmount";

    /** The default text of the refusal of a camt.053 entry with an invalid amount. */
    public static final String IMPORT_CAMT_ENTRY_AMOUNT_TEXT = "Entry {entry} has an invalid amount [{amount}].";

    /** The key of the refusal of a transaction of a camt.053 entry with an invalid amount. */
    public static final String IMPORT_CAMT_TRANSACTION_AMOUNT_KEY = "importCamtTransactionAmount";

    /** The default text of the refusal of a transaction of a camt.053 entry with an invalid amount. */
    public static final String IMPORT_CAMT_TRANSACTION_AMOUNT_TEXT =
            "Entry {entry} transaction {transaction} has an invalid amount [{amount}].";

    /** The key of the refusal of a camt.053 entry with an invalid reversal indicator. */
    public static final String IMPORT_CAMT_REVERSAL_KEY = "importCamtReversal";

    /** The default text of the refusal of a camt.053 entry with an invalid reversal indicator. */
    public static final String IMPORT_CAMT_REVERSAL_TEXT = "Entry {entry} has an invalid RvslInd [{indicator}].";

    /** The key of the refusal of a file that is not well-formed XML. */
    public static final String IMPORT_NOT_XML_KEY = "importNotXml";

    /** The default text of the refusal of a file that is not well-formed XML. */
    public static final String IMPORT_NOT_XML_TEXT = "The file is not well-formed XML: {reason}";

    private ImportMessages() {}

    /**
     * The refusal of an imported file without the header line its columns are named in.
     *
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException noHeader() {
        return RefusedArgumentException.platform(IMPORT_NO_HEADER_KEY, IMPORT_NO_HEADER_TEXT);
    }

    /**
     * The refusal of an imported file without a column the import reads.
     *
     * @param column the column the import reads
     * @param columns the columns the file has
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException noColumn(String column, Object columns) {
        return RefusedArgumentException.platform(IMPORT_NO_COLUMN_KEY, IMPORT_NO_COLUMN_TEXT, "column", column, "columns", columns);
    }

    /**
     * The refusal of an imported record shorter than the column position it must provide.
     *
     * @param record the record's 1-based position
     * @param found how many columns it has
     * @param position the 1-based column it lacks
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException recordTooShort(int record, int found, int position) {
        return RefusedArgumentException.platform(IMPORT_RECORD_TOO_SHORT_KEY, IMPORT_RECORD_TOO_SHORT_TEXT, "record", record, "found",
                found, "position", position);
    }

    /**
     * The refusal of an imported record shorter than the named column it must provide.
     *
     * @param record the record's 1-based position
     * @param found how many columns it has
     * @param column the column it lacks
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException recordNoValue(int record, int found, String column) {
        return RefusedArgumentException.platform(IMPORT_RECORD_NO_VALUE_KEY, IMPORT_RECORD_NO_VALUE_TEXT, "record", record, "found", found,
                "column", column);
    }

    /**
     * The refusal of an imported file with a quote left open.
     *
     * @param line the line the quote opened on
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException quoteOpen(int line) {
        return RefusedArgumentException.platform(IMPORT_QUOTE_OPEN_KEY, IMPORT_QUOTE_OPEN_TEXT, "line", line);
    }

    /**
     * The refusal of an imported value that is not a number by the import's rules, which declare no
     * grouping.
     *
     * @param value the value as the file holds it
     * @param decimal the decimal separator
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException notDecimal(String value, char decimal) {
        return RefusedArgumentException.platform(IMPORT_NOT_DECIMAL_KEY, IMPORT_NOT_DECIMAL_TEXT, "value", value, "decimal", decimal);
    }

    /**
     * The refusal of an imported value that is not a number by the import's rules.
     *
     * @param value the value as the file holds it
     * @param decimal the decimal separator
     * @param grouping the grouping separator
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException notDecimalGrouped(String value, char decimal, char grouping) {
        return RefusedArgumentException.platform(IMPORT_NOT_DECIMAL_GROUPED_KEY, IMPORT_NOT_DECIMAL_GROUPED_TEXT, "value", value, "decimal",
                decimal, "grouping", grouping);
    }

    /**
     * The refusal of an imported value that is not a number.
     *
     * @param value the value as the file holds it
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException notNumber(String value) {
        return RefusedArgumentException.platform(IMPORT_NOT_NUMBER_KEY, IMPORT_NOT_NUMBER_TEXT, "value", value);
    }

    /**
     * The refusal of an imported value that is not a whole number in the integer range.
     *
     * @param value the value as the file holds it
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException notInteger(String value) {
        return RefusedArgumentException.platform(IMPORT_NOT_INTEGER_KEY, IMPORT_NOT_INTEGER_TEXT, "value", value);
    }

    /**
     * The refusal of an imported value that is not a whole number in the long range.
     *
     * @param value the value as the file holds it
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException notLong(String value) {
        return RefusedArgumentException.platform(IMPORT_NOT_LONG_KEY, IMPORT_NOT_LONG_TEXT, "value", value);
    }

    /**
     * The refusal of an imported value that is not a yes/no value.
     *
     * @param value the value as the file holds it
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException notYesNo(String value) {
        return RefusedArgumentException.platform(IMPORT_NOT_YES_NO_KEY, IMPORT_NOT_YES_NO_TEXT, "value", value);
    }

    /**
     * The refusal of an imported value that is not a date in the import's format.
     *
     * @param value the value as the file holds it
     * @param pattern the date format the import reads
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException notDate(String value, String pattern) {
        return RefusedArgumentException.platform(IMPORT_NOT_DATE_KEY, IMPORT_NOT_DATE_TEXT, "value", value, "pattern", pattern);
    }

    /**
     * The refusal of an imported value that is not an ISO timestamp.
     *
     * @param value the value as the file holds it
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException notIsoTimestamp(String value) {
        return RefusedArgumentException.platform(IMPORT_NOT_ISO_TIMESTAMP_KEY, IMPORT_NOT_ISO_TIMESTAMP_TEXT, "value", value);
    }

    /**
     * The refusal of an imported value that is not a timestamp in the import's format.
     *
     * @param value the value as the file holds it
     * @param pattern the timestamp format the import reads
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException notTimestamp(String value, String pattern) {
        return RefusedArgumentException.platform(IMPORT_NOT_TIMESTAMP_KEY, IMPORT_NOT_TIMESTAMP_TEXT, "value", value, "pattern", pattern);
    }

    /**
     * The refusal of an imported file that is not text in the encoding it is read in.
     *
     * @param encoding the encoding the file is read in
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException notText(String encoding) {
        return RefusedArgumentException.platform(IMPORT_NOT_TEXT_KEY, IMPORT_NOT_TEXT_TEXT, "encoding", encoding);
    }

    /**
     * The refusal of an MT940 file without a statement line.
     *
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException noMt940Line() {
        return RefusedArgumentException.platform(IMPORT_NO_MT940_LINE_KEY, IMPORT_NO_MT940_LINE_TEXT);
    }

    /**
     * The refusal of an MT940 statement line that is not a valid :61: field.
     *
     * @param line the statement line's 1-based position
     * @param field the field as the file holds it
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException mt940LineInvalid(int line, String field) {
        return RefusedArgumentException.platform(IMPORT_MT940_LINE_INVALID_KEY, IMPORT_MT940_LINE_INVALID_TEXT, "line", line, "field",
                field);
    }

    /**
     * The refusal of an MT940 statement line with an invalid value date.
     *
     * @param line the statement line's 1-based position
     * @param date the date as the file holds it
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException mt940ValueDate(int line, String date) {
        return RefusedArgumentException.platform(IMPORT_MT940_VALUE_DATE_KEY, IMPORT_MT940_VALUE_DATE_TEXT, "line", line, "date", date);
    }

    /**
     * The refusal of an MT940 statement line with an invalid entry date.
     *
     * @param line the statement line's 1-based position
     * @param date the date as the file holds it
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException mt940EntryDate(int line, String date) {
        return RefusedArgumentException.platform(IMPORT_MT940_ENTRY_DATE_KEY, IMPORT_MT940_ENTRY_DATE_TEXT, "line", line, "date", date);
    }

    /**
     * The refusal of an XML file that is not a camt.053 statement.
     *
     * @param root the file's root element
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException notCamt053(String root) {
        return RefusedArgumentException.platform(IMPORT_NOT_CAMT053_KEY, IMPORT_NOT_CAMT053_TEXT, "root", root);
    }

    /**
     * The refusal of a camt.053 file without an entry.
     *
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException noCamt053Entry() {
        return RefusedArgumentException.platform(IMPORT_NO_CAMT053_ENTRY_KEY, IMPORT_NO_CAMT053_ENTRY_TEXT);
    }

    /**
     * The refusal of a camt.053 entry without its amount or direction.
     *
     * @param entry the entry's 1-based position
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException camtEntryNoAmount(int entry) {
        return RefusedArgumentException.platform(IMPORT_CAMT_ENTRY_NO_AMOUNT_KEY, IMPORT_CAMT_ENTRY_NO_AMOUNT_TEXT, "entry", entry);
    }

    /**
     * The refusal of a transaction of a camt.053 batch entry without its own amount.
     *
     * @param entry the entry's 1-based position
     * @param transaction the transaction's 1-based position in the entry
     * @param transactions how many transactions the entry books
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException camtTransactionNoAmount(int entry, int transaction, int transactions) {
        return RefusedArgumentException.platform(IMPORT_CAMT_TRANSACTION_NO_AMOUNT_KEY, IMPORT_CAMT_TRANSACTION_NO_AMOUNT_TEXT, "entry",
                entry, "transaction", transaction, "transactions", transactions);
    }

    /**
     * The refusal of a camt.053 batch entry whose transactions do not add up to its amount.
     *
     * @param entry the entry's 1-based position
     * @param amount the amount the entry books
     * @param transactions how many transactions the entry books
     * @param total what its transactions add up to
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException camtEntrySum(int entry, String amount, int transactions, String total) {
        return RefusedArgumentException.platform(IMPORT_CAMT_ENTRY_SUM_KEY, IMPORT_CAMT_ENTRY_SUM_TEXT, "entry", entry, "amount", amount,
                "transactions", transactions, "total", total);
    }

    /**
     * The refusal of a camt.053 entry with an unknown direction.
     *
     * @param entry the entry's 1-based position
     * @param direction the direction as the file holds it
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException camtEntryDirection(int entry, String direction) {
        return RefusedArgumentException.platform(IMPORT_CAMT_ENTRY_DIRECTION_KEY, IMPORT_CAMT_ENTRY_DIRECTION_TEXT, "entry", entry,
                "direction", direction);
    }

    /**
     * The refusal of a transaction of a camt.053 entry with an unknown direction.
     *
     * @param entry the entry's 1-based position
     * @param transaction the transaction's 1-based position in the entry
     * @param direction the direction as the file holds it
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException camtTransactionDirection(int entry, int transaction, String direction) {
        return RefusedArgumentException.platform(IMPORT_CAMT_TRANSACTION_DIRECTION_KEY, IMPORT_CAMT_TRANSACTION_DIRECTION_TEXT, "entry",
                entry, "transaction", transaction, "direction", direction);
    }

    /**
     * The refusal of a camt.053 entry with an invalid amount.
     *
     * @param entry the entry's 1-based position
     * @param amount the amount as the file holds it
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException camtEntryAmount(int entry, String amount) {
        return RefusedArgumentException.platform(IMPORT_CAMT_ENTRY_AMOUNT_KEY, IMPORT_CAMT_ENTRY_AMOUNT_TEXT, "entry", entry, "amount",
                amount);
    }

    /**
     * The refusal of a transaction of a camt.053 entry with an invalid amount.
     *
     * @param entry the entry's 1-based position
     * @param transaction the transaction's 1-based position in the entry
     * @param amount the amount as the file holds it
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException camtTransactionAmount(int entry, int transaction, String amount) {
        return RefusedArgumentException.platform(IMPORT_CAMT_TRANSACTION_AMOUNT_KEY, IMPORT_CAMT_TRANSACTION_AMOUNT_TEXT, "entry", entry,
                "transaction", transaction, "amount", amount);
    }

    /**
     * The refusal of a camt.053 entry with an invalid reversal indicator.
     *
     * @param entry the entry's 1-based position
     * @param indicator the indicator as the file holds it
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException camtReversal(int entry, String indicator) {
        return RefusedArgumentException.platform(IMPORT_CAMT_REVERSAL_KEY, IMPORT_CAMT_REVERSAL_TEXT, "entry", entry, "indicator",
                indicator);
    }

    /**
     * The refusal of a file that is not well-formed XML.
     *
     * @param reason the XML parser's own reason
     * @return the refusal, its message in the reader's language
     */
    static RefusedArgumentException notXml(String reason) {
        return RefusedArgumentException.platform(IMPORT_NOT_XML_KEY, IMPORT_NOT_XML_TEXT, "reason", reason);
    }
}
