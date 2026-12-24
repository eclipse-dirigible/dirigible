/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.tests.framework.ide;

import org.eclipse.dirigible.tests.framework.browser.Browser;
import org.eclipse.dirigible.tests.framework.browser.HtmlAttribute;
import org.eclipse.dirigible.tests.framework.browser.HtmlElementType;

public class Terminal {

    private final Browser browser;

    protected Terminal(Browser browser) {
        this.browser = browser;
    }

    public void enterCommand(String command) {
        // the screen element, of which a terminal has exactly one: each renderer adds its own link-layer
        // canvas, so a fallback from the WebGL renderer to the canvas one can leave two of those
        browser.clickOnElementByAttributePattern(HtmlElementType.DIV, HtmlAttribute.CLASS, "xterm-screen");
        browser.type(command);
        browser.pressEnter();
    }

}
