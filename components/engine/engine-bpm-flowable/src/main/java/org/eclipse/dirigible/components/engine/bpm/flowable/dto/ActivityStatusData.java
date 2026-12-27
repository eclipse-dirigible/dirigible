/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.dto;

public class ActivityStatusData {

    public int positive;

    public int negative;

    /** How many people have answered a step that asks one task per row; 0 for any other step. */
    public int answered;

    /** How many people a step that asks one task per row asks; 0 for any other step. */
    public int asked;

}
