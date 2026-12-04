/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.csvim.processor;

import java.sql.BatchUpdateException;
import java.sql.SQLException;

/**
 * The database refused a batch of a CSV file's records (#9098): a constraint, a value of the wrong
 * type, a string too long for its column. The import stops there. Each batch is written in a
 * transaction of its own, so the refused batch left nothing behind, and the batches before it stay
 * - {@link #getImported()} of the file's records.
 */
public class CsvRecordsRefusedException extends SQLException {

    private static final long serialVersionUID = 1L;

    /** The records written before the refused batch. */
    private final int imported;

    /**
     * Instantiates a new exception.
     *
     * @param table the table the records were written to
     * @param file the CSV file
     * @param imported the records written before the refused batch
     * @param cause the database's refusal
     */
    public CsvRecordsRefusedException(String table, String file, int imported, SQLException cause) {
        super("The database refused a record of [" + file + "] for table [" + table + "] after " + imported + " records were imported: "
                + reason(cause), cause.getSQLState(), cause.getErrorCode(), cause);
        this.imported = imported;
    }

    /**
     * The records written before the refused batch.
     *
     * @return their number
     */
    public int getImported() {
        return imported;
    }

    /**
     * The database's own words for the refusal.
     *
     * @return the message of the refusal
     */
    public String getReason() {
        return reason((SQLException) getCause());
    }

    /**
     * The database's message. A refused batch reports the statement that failed through the next
     * exception of the batch's (PostgreSQL: "Batch entry 0 ... was aborted ... Call getNextException"),
     * which holds the reason itself.
     */
    private static String reason(SQLException refusal) {
        SQLException next = refusal instanceof BatchUpdateException ? refusal.getNextException() : null;
        return next != null && next.getMessage() != null ? next.getMessage() : refusal.getMessage();
    }
}
