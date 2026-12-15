/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.document;

import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.dirigible.commons.config.AppLanguage;
import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.eclipse.dirigible.components.base.http.roles.ApplicationRoles;
import org.eclipse.dirigible.components.base.http.roles.Roles;
import org.eclipse.dirigible.components.base.i18n.EffectiveLanguage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.ToNumberPolicy;
import com.google.gson.reflect.TypeToken;

import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;

/**
 * The print surface of generated applications:
 * <ul>
 * <li>{@code GET /services/print/{entity}/languages} — the languages a print template exists for
 * (the child folders of the entity's CMS {@code Print} folder).</li>
 * <li>{@code POST /services/print/{entity}?lang=en&template=} — renders the entity's print template
 * (the requested one, else the active one) with the posted JSON data and responds with the PDF.
 * Without {@code lang}, here and below, the template language is the one the request is answered
 * in: its {@code Accept-Language}, else the installation's default language.</li>
 * <li>{@code /services/print/{entity}/templates...} — the entity's template catalogue: list, read,
 * write, duplicate and delete (see {@link PrintTemplateCatalog}). Reading a source and changing the
 * catalogue is a task for the tenant's {@link ApplicationRoles#OWNER} or platform staff - the
 * catalogue is the current tenant's own - and the CMS access grants of the template's path apply on
 * top, as they do in the Documents perspective; which template is active is a tenant configuration,
 * written through {@code PUT /services/core/configurations/tenant}, not here.</li>
 * </ul>
 */
@RestController
@RequestMapping(BaseEndpoint.PREFIX_ENDPOINT_SECURED + "print")
class PrintEndpoint extends BaseEndpoint {

    private static final Logger logger = LoggerFactory.getLogger(PrintEndpoint.class);

    /**
     * The template language a change - a write, a copy, a delete - names when it names none: English,
     * as it always did. Not the request's language: which folder a change touches must not depend on
     * the caller's {@code Accept-Language} (#9373).
     */
    private static final String CHANGE_LANGUAGE = "en";

    /**
     * A plain Gson (no {@code @Expose} filtering) keeping JSON integers as longs — the data is
     * map-shaped, not POJO-shaped.
     */
    private static final Gson GSON = new GsonBuilder().setObjectToNumberStrategy(ToNumberPolicy.LONG_OR_DOUBLE)
                                                      .create();

    private final PrintTemplateCatalog catalog;
    private final PrintImageResolver imageResolver;

    PrintEndpoint(PrintTemplateCatalog catalog, PrintImageResolver imageResolver) {
        this.catalog = catalog;
        this.imageResolver = imageResolver;
    }

    /**
     * Lists the document types that may have print templates - their languages are listed by
     * {@code /{entity}/languages}.
     *
     * @return a JSON array of {@code {"entity": "SalesInvoice"}} entries
     */
    @GetMapping(value = "/document-types", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<List<PrintTemplateCatalog.DocumentType>> getDocumentTypes() {
        try {
            return ResponseEntity.ok(catalog.documentTypes());
        } catch (IOException e) {
            throw serverError("Failed to list the document types with print templates", e);
        }
    }

    /**
     * Lists the languages the given entity has print templates for.
     *
     * @param entity the domain entity name
     * @param request the request, whose language names the languages
     * @return a JSON array of {@code {"code": "en", "name": "English", "selectionKey":
     *         "DIRIGIBLE_PRINT_TEMPLATE_SALESINVOICE_EN"}} entries - the selection key is the tenant
     *         configuration that selects the language's active template, the name in the caller's
     *         language ("Български" for {@code bg} in a Bulgarian UI, "Bulgarian" in an English one) -
     *         empty when the entity has no templates
     */
    @GetMapping(value = "/{entity}/languages", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<List<Map<String, String>>> getLanguages(@PathVariable("entity") String entity, HttpServletRequest request) {
        Locale uiLocale = Locale.forLanguageTag(EffectiveLanguage.current(request));
        try {
            List<Map<String, String>> languages = catalog.languages(entity)
                                                         .stream()
                                                         .map(code -> Map.of("code", code, "name", displayName(code, uiLocale),
                                                                 "selectionKey", PrintTemplateSelection.key(entity, code)))
                                                         .toList();
            return ResponseEntity.ok(languages);
        } catch (PrintTemplateException e) {
            throw refused(e);
        } catch (IOException e) {
            throw serverError("Failed to list print template languages for entity [" + entity + "]", e);
        }
    }

    /**
     * Renders the entity's print template with the posted data and responds with the PDF.
     *
     * @param entity the domain entity name
     * @param lang the template language, defaults to the language the request is answered in
     * @param template the template to print with, defaults to the active one
     * @param body the JSON data context, e.g. {@code {"document": {...}, "items": [...]}}
     * @param request the request, whose language the template language defaults to
     * @return the PDF bytes, served inline as {@code <entity>.pdf}
     */
    @PostMapping(value = "/{entity}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_PDF_VALUE)
    ResponseEntity<byte[]> print(@PathVariable("entity") String entity, @RequestParam(name = "lang", required = false) String lang,
            @RequestParam(name = "template", required = false) String template, @RequestBody String body, HttpServletRequest request) {
        String language = templateLanguage(lang, request);
        String templateSource = resolve(entity, language, template);
        Map<String, Object> data = GSON.fromJson(body, new TypeToken<Map<String, Object>>() {}.getType());

        byte[] pdf;
        try {
            pdf = PrintRenderer.renderPdf(templateSource, language, data, imageResolver);
        } catch (RuntimeException e) {
            throw serverError("Failed to render the print template for entity [" + entity + "] and language [" + language + "]", e);
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_PDF);
        headers.setContentDisposition(ContentDisposition.inline()
                                                        .filename(entity + ".pdf")
                                                        .build());
        return new ResponseEntity<>(pdf, headers, HttpStatus.OK);
    }

    /**
     * Lists the entity's template catalogue for a language.
     *
     * @param entity the domain entity name
     * @param lang the template language, defaults to the language the request is answered in
     * @param details whether to read each tenant template for the version it derives from - the
     *        Settings page asks for it, a print dialog does not need it
     * @param request the request, whose language the template language defaults to
     * @return the shipped versions newest first, then the tenant templates
     */
    @GetMapping(value = "/{entity}/templates", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<List<PrintTemplateCatalog.Entry>> listTemplates(@PathVariable("entity") String entity,
            @RequestParam(name = "lang", required = false) String lang,
            @RequestParam(name = "details", defaultValue = "false") boolean details, HttpServletRequest request) {
        String language = templateLanguage(lang, request);
        try {
            return ResponseEntity.ok(catalog.list(entity, language, details));
        } catch (PrintTemplateException e) {
            throw refused(e);
        } catch (IOException e) {
            throw serverError("Failed to list the print templates for entity [" + entity + "] and language [" + language + "]", e);
        }
    }

    /**
     * Reads a template's source.
     *
     * @param entity the domain entity name
     * @param name the template reference
     * @param lang the template language, defaults to the language the request is answered in
     * @param request the request, for the CMS access grants
     * @return the source as plain text
     */
    @GetMapping(value = "/{entity}/templates/{name}", produces = MediaType.TEXT_PLAIN_VALUE)
    @RolesAllowed({ApplicationRoles.OWNER, Roles.RoleNames.ADMINISTRATOR, Roles.RoleNames.OPERATOR})
    ResponseEntity<String> readTemplate(@PathVariable("entity") String entity, @PathVariable("name") String name,
            @RequestParam(name = "lang", required = false) String lang, HttpServletRequest request) {
        String language = templateLanguage(lang, request);
        try {
            return ResponseEntity.ok(catalog.read(entity, language, name, request));
        } catch (PrintTemplateException e) {
            throw refused(e);
        } catch (IOException e) {
            throw serverError("Failed to read the print template [" + name + "]", e);
        }
    }

    /**
     * Writes a tenant template's source, creating the template when it does not exist yet; a shipped
     * version is refused with 409.
     *
     * @param entity the domain entity name
     * @param name the tenant template name
     * @param lang the template language, defaults to English - a change never follows the request's
     *        language
     * @param source the template source
     * @param request the request, for the CMS access grants
     * @return an empty 204 response
     */
    @PutMapping(value = "/{entity}/templates/{name}", consumes = MediaType.TEXT_PLAIN_VALUE)
    @RolesAllowed({ApplicationRoles.OWNER, Roles.RoleNames.ADMINISTRATOR, Roles.RoleNames.OPERATOR})
    ResponseEntity<Void> writeTemplate(@PathVariable("entity") String entity, @PathVariable("name") String name,
            @RequestParam(name = "lang", required = false) String lang, @RequestBody(required = false) String source,
            HttpServletRequest request) {
        String language = changeLanguage(lang);
        try {
            catalog.write(entity, language, name, source == null ? "" : source, request);
            return ResponseEntity.noContent()
                                 .build();
        } catch (PrintTemplateException e) {
            throw refused(e);
        } catch (IOException e) {
            throw serverError("Failed to write the print template [" + name + "]", e);
        }
    }

    /**
     * Copies a shipped version or a tenant template into a new tenant template.
     *
     * @param entity the domain entity name
     * @param name the template to copy
     * @param lang the template language, defaults to English - a change never follows the request's
     *        language
     * @param target the new tenant template's name
     * @param request the request, for the CMS access grants
     * @return 201 with {@code {"name": "<target>"}}
     */
    @PostMapping(value = "/{entity}/templates/{name}/duplicate", produces = MediaType.APPLICATION_JSON_VALUE)
    @RolesAllowed({ApplicationRoles.OWNER, Roles.RoleNames.ADMINISTRATOR, Roles.RoleNames.OPERATOR})
    ResponseEntity<Map<String, String>> duplicateTemplate(@PathVariable("entity") String entity, @PathVariable("name") String name,
            @RequestParam(name = "lang", required = false) String lang, @RequestParam("as") String target, HttpServletRequest request) {
        String language = changeLanguage(lang);
        try {
            PrintTemplateName copy = catalog.duplicate(entity, language, name, target, request);
            return ResponseEntity.status(HttpStatus.CREATED)
                                 .body(Map.of("name", copy.reference()));
        } catch (PrintTemplateException e) {
            throw refused(e);
        } catch (IOException e) {
            throw serverError("Failed to duplicate the print template [" + name + "]", e);
        }
    }

    /**
     * Deletes a tenant template; a shipped version and the active template are refused with 409.
     *
     * @param entity the domain entity name
     * @param name the tenant template name
     * @param lang the template language, defaults to English - a change never follows the request's
     *        language
     * @param request the request, for the CMS access grants
     * @return an empty 204 response
     */
    @DeleteMapping(value = "/{entity}/templates/{name}")
    @RolesAllowed({ApplicationRoles.OWNER, Roles.RoleNames.ADMINISTRATOR, Roles.RoleNames.OPERATOR})
    ResponseEntity<Void> deleteTemplate(@PathVariable("entity") String entity, @PathVariable("name") String name,
            @RequestParam(name = "lang", required = false) String lang, HttpServletRequest request) {
        String language = changeLanguage(lang);
        try {
            catalog.delete(entity, language, name, request);
            return ResponseEntity.noContent()
                                 .build();
        } catch (PrintTemplateException e) {
            throw refused(e);
        } catch (IOException | SQLException e) {
            throw serverError("Failed to delete the print template [" + name + "]", e);
        }
    }

    /**
     * The requested template language of a change, else English (#9373).
     */
    private static String changeLanguage(String lang) {
        return lang != null && !lang.isBlank() ? lang : CHANGE_LANGUAGE;
    }

    /**
     * The requested template language, else the language the request is answered in - its
     * {@code Accept-Language}, else the installation's default language - not English (#9373). For a
     * render and a read only; a change takes {@link #changeLanguage(String)}.
     */
    private static String templateLanguage(String lang, HttpServletRequest request) {
        if (lang != null && !lang.isBlank()) {
            return lang;
        }
        return AppLanguage.of(EffectiveLanguage.current(request))
                          .map(AppLanguage::code)
                          .orElseThrow();
    }

    private String resolve(String entity, String language, String template) {
        try {
            return catalog.resolve(entity, language, template)
                          .source();
        } catch (PrintTemplateException e) {
            throw refused(e);
        } catch (IOException e) {
            throw serverError("Failed to read the print template for entity [" + entity + "] and language [" + language + "]", e);
        }
    }

    /**
     * A refused operation's answer: a catalog sentence for a refusal a person reads, a bare status for
     * a template that is not there or a CMS grant that does not allow it - their text names CMS paths.
     */
    private static RuntimeException refused(PrintTemplateException e) {
        return switch (e.getReason()) {
            case NOT_FOUND -> new ResponseStatusException(HttpStatus.NOT_FOUND, null, e);
            case FORBIDDEN -> new ResponseStatusException(HttpStatus.FORBIDDEN, null, e);
            case CONFLICT, INVALID -> e.getRefusal();
        };
    }

    private static ResponseStatusException serverError(String message, Exception e) {
        logger.error("{}", LoggedPath.of(message), e);
        return new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    /**
     * Names the language in the caller's language, as the rest of the print dialog is (#8877):
     * "Български" / "Английски" in a Bulgarian UI, "Bulgarian" / "English" in an English one. Falls
     * back to the code when the JDK has no name for it.
     */
    private static String displayName(String code, Locale uiLocale) {
        Locale locale = Locale.forLanguageTag(code);
        String name = locale.getDisplayLanguage(uiLocale);
        // The JDK answers a code it has no name for with the code itself.
        if (name.isBlank() || name.equalsIgnoreCase(locale.getLanguage())) {
            return code;
        }
        int first = name.offsetByCodePoints(0, 1);
        return name.substring(0, first)
                   .toUpperCase(uiLocale)
                + name.substring(first);
    }
}
