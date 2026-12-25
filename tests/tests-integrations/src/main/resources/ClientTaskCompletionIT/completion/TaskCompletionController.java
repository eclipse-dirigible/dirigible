/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors
 * SPDX-License-Identifier: EPL-2.0
 */
package completion;

import java.util.Map;

import org.eclipse.dirigible.sdk.bpm.Tasks;
import org.eclipse.dirigible.sdk.http.Body;
import org.eclipse.dirigible.sdk.http.Controller;
import org.eclipse.dirigible.sdk.http.PathParam;
import org.eclipse.dirigible.sdk.http.Post;
import org.eclipse.dirigible.sdk.utils.Json;

/** Client code that completes a task through the SDK, behind an endpoint of its own. */
@Controller
public class TaskCompletionController {

    @Post("/complete/{taskId}")
    public String complete(@PathParam("taskId") String taskId, @Body Map<String, Object> variables) {
        Tasks.complete(taskId, Json.stringify(variables));
        return "completed";
    }
}
