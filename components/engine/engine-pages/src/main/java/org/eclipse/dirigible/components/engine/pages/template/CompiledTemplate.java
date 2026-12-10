/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages.template;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A page file parsed once and rendered many times.
 *
 * @param path the registry path of the file
 * @param layout the layout the file is wrapped by, relative to the project; {@code null} without
 *        one
 * @param blocks what the file contributes to its layout's slots, by slot name; with a layout, what
 *        stands outside every block is the {@value #CONTENT} block
 * @param body the file's own nodes - of a layout, the whole page; of a page with a layout, what
 *        stands outside its blocks
 * @param slots the names of the slots the file declares
 */
record CompiledTemplate(String path, String layout, Map<String, List<Node>> blocks, List<Node> body, Set<String> slots) {

    /** The slot that takes what a page writes outside its blocks. */
    static final String CONTENT = "content";
}
