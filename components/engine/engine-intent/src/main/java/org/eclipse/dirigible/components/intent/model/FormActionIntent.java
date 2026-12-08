/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.model;

/**
 * What the object form of a {@code forms[].actions} entry says about its button besides the
 * action's name (#9196): its caption, a line explaining it, the condition over the form's record
 * under which it is offered, and whether it is the form's primary action. The parser keeps
 * {@link FormIntent#getActions()} the list of names every reader consumes and collects these beside
 * it.
 *
 * <p>
 * UI-only, like {@code visibleWhen}: the condition decides which buttons the form shows, never what
 * a completion may carry - the task still takes every action its form declares, and the process
 * decides what each one does.
 */
public class FormActionIntent {

    private String name;
    private String label;
    private String help;
    private Object when;
    private Boolean primary;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    /** The button's caption; {@code null} = the action's name humanized. */
    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    /** One line shown with the button, saying what the action does; {@code null} = none. */
    public String getHelp() {
        return help;
    }

    public void setHelp(String help) {
        this.help = help;
    }

    /**
     * The condition under which the button is shown - a string or a list of them (ANDed), in the
     * {@code forbidWhen} grammar over the form's record; {@code null} = always.
     */
    public Object getWhen() {
        return when;
    }

    public void setWhen(Object when) {
        this.when = when;
    }

    /** Whether the action is the form's primary one; {@code null} = not declared. */
    public Boolean getPrimary() {
        return primary;
    }

    public void setPrimary(Boolean primary) {
        this.primary = primary;
    }
}
