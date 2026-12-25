/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * The browser's own autofill stays out of the generated business inputs (dirigible #9182).
 *
 * <p>
 * A generated input used to carry no {@code autocomplete} attribute, so the browser offered what
 * the same person had typed earlier into a field of the same name: Create Customer listed the names
 * and VAT numbers of the customers created before. Every input a person types into - a text,
 * e-mail, phone or URL field, a textarea, the text input of a date, time, month or week picker, a
 * search or a filter - is written with {@code autocomplete="off"}, in the entity and document
 * pages, the line and prompt dialogs, the list and report filters and the task form.
 *
 * <p>
 * Left alone: a checkbox, radio, file or colour input (nothing to suggest), a static
 * {@code readonly} input (nothing to type), the hidden input of an {@code x-h-select} and the input
 * of an {@code x-h-input-number} - Harmonia switches those off itself. The sign-in pages are not
 * generated from these templates and keep the browser's behaviour.
 *
 * <p>
 * Chrome's address autofill does not follow {@code autocomplete="off"}: it offered the signed-in
 * person's own name and e-mail on {@code Name} and {@code Email} (dirigible #9624). An
 * {@code x-h-input} or {@code x-h-textarea} therefore also carries {@code role="presentation"},
 * which keeps the field out of Chrome's field-type heuristics. A focusable input keeps its
 * {@code textbox} role for a screen reader, a disabled one would lose it, so a control that can be
 * disabled binds the role off while it is: {@code :role="chatSending ? null : 'presentation'"}.
 */
class HarmoniaAutofillIT {

    private static final List<String> TEMPLATES =
            List.of("classpath*:META-INF/dirigible/template-application-ui-harmonia-java/**/*.html.template",
                    "classpath*:META-INF/dirigible/template-form-builder-harmonia/**/*.html.template");

    /** An HTML comment or a Velocity line comment: prose that may name a tag. */
    private static final Pattern COMMENT = Pattern.compile("(?s)<!--.*?-->|(?m)^[ \\t]*##[^\\n]*");

    /**
     * A Harmonia text control: the fields Chrome's address autofill classifies as name, e-mail, phone.
     */
    private static final Pattern TEXT_CONTROL = Pattern.compile("\\bx-h-(?:input|textarea)\\b(?!-)");

    /** The role that keeps a field out of Chrome's heuristics, written as is (#9624). */
    private static final Pattern STATIC_ROLE = Pattern.compile("\\srole=\"presentation\"");

    /** The same role bound off while the control is disabled. */
    private static final Pattern BOUND_ROLE = Pattern.compile("\\s:role=\"[^\"]*'presentation'[^\"]*\"");

    /**
     * A control that is or can be disabled - with a static presentation role it would leave the
     * accessibility tree.
     */
    private static final Pattern DISABLED = Pattern.compile("\\s:?disabled(?![\\w-])");

    /** An input up to its closing slash, a textarea up to its end tag. */
    private static final Pattern CONTROL = Pattern.compile("(?s)<(?:input\\b(.*?)/>|textarea\\b(.*?)</textarea>)");

    /** What the browser never suggests for, or Harmonia switches off itself. */
    private static final Pattern EXEMPT =
            Pattern.compile("type=\"(?:checkbox|radio|file|color|number|hidden)\"|\\bx-h-select-input\\b|\\sreadonly(?=[\\s/>])");

    @Test
    void everyTypedInputOfTheTemplatesHasAutofillOff() {
        List<String> problems = new ArrayList<>();
        for (String location : TEMPLATES) {
            List<Resource> templates = resources(location);
            assertFalse(templates.isEmpty(), "no Harmonia template found on the classpath: " + location);
            for (Resource template : templates) {
                problems.addAll(inputsOpenToAutofill(template.getFilename(), read(template)));
            }
        }
        if (!problems.isEmpty()) {
            fail(problems.size() + " input(s) open to the browser's autofill - add autocomplete=\"off\" (#9182), and on an x-h-input or"
                    + " x-h-textarea role=\"presentation\", bound off while the control is disabled (#9624):\n  "
                    + String.join("\n  ", problems));
        }
    }

    /** The guard is only worth its name if it catches the shapes it was written against. */
    @Test
    void anInputWithoutTheAttributeIsCaught() {
        List<String> problems = inputsOpenToAutofill("sample",
                """
                        <input x-h-input type="text" id="f_Name" x-model="form.Name" />
                        <input autocomplete="off" role="presentation" x-h-input type="text" id="f_VatNumber" x-model="form.VatNumber" />
                        <div x-h-date-picker><input type="text" id="f_Due" /></div>
                        <textarea x-h-textarea id="f_Reason" x-model="form.Reason"></textarea>
                        <textarea autocomplete="off" :role="sending ? null : 'presentation'" x-h-textarea id="f_Note" :disabled="sending"></textarea>
                        <input x-h-input type="email" autocomplete="email" id="f_Email" />
                        <input x-h-select-input id="f_Country" x-model="form.Country" />
                        <div x-h-input-number><input type="number" step="any" id="f_Total" /></div>
                        <span x-h-checkbox><input type="checkbox" id="f_Active" /></span>
                        <input x-h-input type="text" readonly :value="label" />
                        <input x-h-input type="text" id="f_Code" :readonly="locked" />
                        <!-- a native <input type="date"> renders in the browser's locale -->
                        ## a Velocity comment ends with its line: the inputs after it are read
                        <input autocomplete="off" x-h-input type="email" id="f_ContactEmail" />
                        <input autocomplete="off" role="presentation" x-h-input type="text" :disabled="locked" id="f_Ref" />
                        <div x-h-date-picker><input autocomplete="off" type="text" id="f_Valid" /></div>
                        """);
        assertEquals(List.of("sample:1 <input x-h-input type=\"text\" id=\"f_Name\" x-model=\"form.Name\" />",
                "sample:3 <input type=\"text\" id=\"f_Due\" />", "sample:4 <textarea x-h-textarea id=\"f_Reason\" x-model=\"form.Reason\">",
                "sample:6 <input x-h-input type=\"email\" autocomplete=\"email\" id=\"f_Email\" />",
                "sample:11 <input x-h-input type=\"text\" id=\"f_Code\" :readonly=\"locked\" />",
                "sample:14 <input autocomplete=\"off\" x-h-input type=\"email\" id=\"f_ContactEmail\" />",
                "sample:15 <input autocomplete=\"off\" role=\"presentation\" x-h-input type=\"text\" :disabled=\"locked\" id=\"f_Ref\" />"),
                problems);
    }

    /**
     * The inputs of a page or a template a person types into that do not switch the browser's autofill
     * off, each as {@code <path>:<line> <tag>}.
     */
    static List<String> inputsOpenToAutofill(String path, String content) {
        List<String> problems = new ArrayList<>();
        // a comment is blanked, not removed, so the line numbers stay
        String markup = COMMENT.matcher(content)
                               .replaceAll(match -> match.group()
                                                         .replaceAll("[^\\n]", " "));
        Matcher control = CONTROL.matcher(markup);
        while (control.find()) {
            String attributes = control.group(1) != null ? control.group(1) : openingTag(control.group(2));
            boolean off = attributes.contains(" autocomplete=\"off\"");
            if (EXEMPT.matcher(attributes)
                      .find()
                    || off && (!TEXT_CONTROL.matcher(attributes)
                                            .find()
                            || unclassified(attributes))) {
                continue;
            }
            int line = 1;
            for (int index = 0; index < control.start(); index++) {
                if (markup.charAt(index) == '\n') {
                    line++;
                }
            }
            String tag = control.group(1) != null ? control.group() : "<textarea" + attributes + ">";
            problems.add(path + ":" + line + " " + tag.replaceAll("\\s+", " "));
        }
        return problems;
    }

    /**
     * A text control Chrome's address autofill leaves alone: one with the presentation role, bound off
     * when the control can be disabled (#9624).
     */
    private static boolean unclassified(String attributes) {
        if (STATIC_ROLE.matcher(attributes)
                       .find()) {
            return !DISABLED.matcher(attributes)
                            .find();
        }
        return BOUND_ROLE.matcher(attributes)
                         .find();
    }

    /**
     * A textarea's attributes: what stands before the {@code >} that ends its opening tag. A generated
     * textarea has no body, and a bound attribute may hold a {@code >} of its own, so it is the last
     * one.
     */
    private static String openingTag(String textarea) {
        int end = textarea.lastIndexOf('>');
        return end < 0 ? textarea : textarea.substring(0, end);
    }

    private static List<Resource> resources(String location) {
        try {
            return List.of(new PathMatchingResourcePatternResolver().getResources(location));
        } catch (IOException ex) {
            throw new UncheckedIOException("Cannot resolve " + location, ex);
        }
    }

    private static String read(Resource resource) {
        try (InputStream in = resource.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("Cannot read " + resource, ex);
        }
    }
}
