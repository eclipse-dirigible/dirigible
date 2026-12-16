/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.transfer.callback;

import java.util.List;

import org.eclipse.dirigible.components.data.transfer.domain.DataTransferConfiguration;
import org.eclipse.dirigible.database.persistence.model.PersistenceTableModel;

/**
 * The Interface IDataTransferCallbackHandler.
 */
public interface DataTransferCallbackHandler {

    /**
     * Gets the identifier.
     *
     * @return the identifier
     */
    String getIdentifier();

    /**
     * Sets the identifier.
     *
     * @param identifier the new identifier
     */
    void setIdentifier(String identifier);

    /**
     * Transfer started.
     *
     * @param configuration the configuration
     */
    void transferStarted(DataTransferConfiguration configuration);

    /**
     * Transfer finished.
     *
     * @param transferred the number of tables transferred
     * @param failed the number of tables that failed
     * @param skipped the number of tables skipped because the target already held rows
     */
    void transferFinished(int transferred, int failed, int skipped);

    /**
     * Transfer stopped by the user.
     *
     * @param transferred the number of tables transferred
     * @param failed the number of tables that failed
     * @param skipped the number of tables skipped because the target already held rows
     * @param inProgressTable the table the stop interrupted, or null when it came between tables
     * @param copiedRows the rows of that table copied and committed before the stop
     */
    void transferStopped(int transferred, int failed, int skipped, String inProgressTable, int copiedRows);

    /**
     * Transfer failed.
     *
     * @param error the error
     */
    void transferFailed(String error);

    /**
     * Metadata loading started.
     */
    void metadataLoadingStarted();

    /**
     * Metadata loading error.
     *
     * @param error the error
     */
    void metadataLoadingError(String error);

    /**
     * Metadata loading finished.
     *
     * @param count the count
     */
    void metadataLoadingFinished(int count);

    /**
     * Sorting started.
     *
     * @param tables the tables
     */
    void sortingStarted(List<PersistenceTableModel> tables);

    /**
     * Sorting finished.
     *
     * @param result the result
     */
    void sortingFinished(List<PersistenceTableModel> result);

    /**
     * Data transfer started.
     */
    void dataTransferStarted();

    /**
     * Data transfer finished.
     */
    void dataTransferFinished();

    /**
     * Table transfer started.
     *
     * @param table the table
     */
    void tableTransferStarted(String table);

    /**
     * Table transfer finished.
     *
     * @param table the table
     * @param transferedRecords the transfered records
     */
    void tableTransferFinished(String table, int transferedRecords);

    /**
     * Table transfer failed.
     *
     * @param table the table
     * @param error the error
     */
    void tableTransferFailed(String table, String error);

    /**
     * Record transfer finished.
     *
     * @param tableName the table name
     * @param i the i
     */
    void recordTransferFinished(String tableName, int i);

    /**
     * Table select SQL.
     *
     * @param selectSQL the select SQL
     */
    void tableSelectSQL(String selectSQL);

    /**
     * Table insert SQL.
     *
     * @param insertSQL the insert SQL
     */
    void tableInsertSQL(String insertSQL);

    /**
     * Table skipped.
     *
     * @param table the table
     * @param reason the reason
     */
    void tableSkipped(String table, String reason);

    /**
     * Stop transfer.
     */
    public void stopTransfer();

    /**
     * Checks if is stopped.
     *
     * @return true, if is stopped
     */
    boolean isStopped();

}
