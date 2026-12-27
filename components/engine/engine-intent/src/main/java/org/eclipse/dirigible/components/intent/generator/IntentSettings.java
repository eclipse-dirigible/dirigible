/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.eclipse.dirigible.components.intent.generator.ProcessResolverSupport.Resolver;
import org.eclipse.dirigible.components.intent.model.FormIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.ProcessIntent;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

/**
 * The {@code <intent>.settings} document: the per-project recipe for turning the generated model
 * files into code, plus per-artefact overrides. Scaffolded once by the generation pass when absent
 * and then owned by the developer (loaded and respected, never overwritten or scrubbed) - so it is
 * the place to pin template choices, parameters, and "don't generate this, I wrote it by hand"
 * decisions.
 * <ul>
 * <li>{@code generation} - keyed by model type ({@code model} / {@code glue} / {@code form} /
 * {@code report}); each entry is the template id + parameters the Generate button replays to
 * produce code (the same templates/params used by hand today). Its optional {@code further} lists
 * more templates, the project's own, to run on the same model files afterwards.</li>
 * <li>{@code overrides} - per category ({@code triggers} / {@code resolvers} / {@code forms}) a map
 * of artefact name to {@code {generate: true|false}}; {@code false} means the generator skips that
 * artefact so an existing hand-written one is used (the BPMN/DAO still reference it).</li>
 * <li>{@code userTasks.candidateGroupsExtra} - extra candidate groups appended to every generated
 * user task (defaults to {@code ADMINISTRATOR} so an administrator can always claim).</li>
 * <li>{@code access} - the opt-in {@code <intent>.access} artefact and the roles appended to every
 * generated entity and report gate (see {@link AccessGeneration}).</li>
 * </ul>
 * Parsed with a plain {@link Gson} (not the platform {@code JsonHelper}, which would null out
 * un-{@code @Expose}d fields).
 */
public final class IntentSettings {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting()
                                                      .disableHtmlEscaping()
                                                      .create();

    /** One model-to-code template invocation. */
    public static final class Recipe {
        private String templateId;
        private Map<String, Object> parameters = new LinkedHashMap<>();
        private List<Recipe> further;

        Recipe(String templateId, Map<String, Object> parameters) {
            this.templateId = templateId;
            this.parameters = parameters;
        }

        public String getTemplateId() {
            return templateId;
        }

        public Map<String, Object> getParameters() {
            return parameters == null ? Map.of() : parameters;
        }

        /**
         * The templates run on the same model files after every built-in recipe, in order - the project's
         * own ones (#9892). Never null; a {@code further} of a further template is not read.
         */
        public List<Recipe> getFurther() {
            return further == null ? List.of()
                    : further.stream()
                             .filter(Objects::nonNull)
                             .toList();
        }
    }

    /** Per-artefact override - currently just whether the generator should emit it. */
    public static final class ArtefactOverride {
        private Boolean generate;

        ArtefactOverride(Boolean generate) {
            this.generate = generate;
        }

        public boolean isGenerate() {
            return generate == null || generate;
        }
    }

    /**
     * The deployment's side of the generated access model.
     * <ul>
     * <li>{@code generate} - whether Generate emits the project's {@code <intent>.access}, the
     * URL-shaped constraints over the paths the generated templates publish, derived from the intent's
     * {@code permissions[].can:} tokens. OPT-IN, and deliberately so: the constraints name the
     * controller and page paths of the stack the recipes above materialise.</li>
     * <li>{@code extraRoles} - roles appended to the read AND write gate of every generated entity and
     * report, whether that gate is the convention one or authored through {@code can:}. The roles a
     * multitenant deployment grants a tenant member ({@code Owner} / {@code User}) are the case: every
     * gate must admit them, while the convention roles stay declared and assignable beside them.</li>
     * <li>{@code extraRolesReadOnly} - the same, appended to the read gates only.</li>
     * </ul>
     * All three describe the surrounding deployment rather than the domain - which is why they live
     * here and not in the DSL.
     */
    public static final class AccessGeneration {
        private Boolean generate;
        private List<String> extraRoles = new ArrayList<>();
        private List<String> extraRolesReadOnly = new ArrayList<>();

        AccessGeneration(Boolean generate) {
            this.generate = generate;
        }

        public boolean isGenerate() {
            return generate != null && generate;
        }
    }

    /** User-task generation options. */
    public static final class UserTasks {
        private List<String> candidateGroupsExtra = new ArrayList<>();
    }

    /**
     * Per-deployment branding for the generated app's shell header (title, description tooltip, and a
     * brand icon). Lives in {@code .settings} - which is developer-owned and preserved across
     * regenerations - so one model (e.g. "Library") can be regenerated with different branding per
     * deployment (e.g. each library) without editing the intent itself. The icon is a Lucide icon name
     * (e.g. {@code book}) or an image URL (custom SVG/PNG).
     */
    public static final class Branding {
        private String title;
        private String description;
        private String icon;

        public String getTitle() {
            return title;
        }

        public String getDescription() {
            return description;
        }

        public String getIcon() {
            return icon;
        }
    }

    private Map<String, Recipe> generation = new LinkedHashMap<>();
    private Map<String, Map<String, ArtefactOverride>> overrides = new LinkedHashMap<>();
    private UserTasks userTasks = new UserTasks();
    private Branding branding = new Branding();
    private AccessGeneration access = new AccessGeneration(false);

    /** Parse a settings document; tolerant of missing sections. */
    public static IntentSettings parse(String json) {
        IntentSettings settings = GSON.fromJson(json, IntentSettings.class);
        if (settings == null) {
            settings = new IntentSettings();
        }
        if (!hasUserTasksSection(json)) {
            // A .settings scaffolded before the userTasks setting existed carries no such section -
            // it must keep the documented ADMINISTRATOR default, exactly as scaffolding would have
            // written it. Only an EXPLICIT userTasks block opts out (an empty candidateGroupsExtra
            // is a deliberate "no extra groups"). Without this, every pre-existing settings file
            // silently emitted single-group tasks that no administrator inbox could see.
            if (settings.userTasks == null) {
                settings.userTasks = new UserTasks();
            }
            if (settings.userTasks.candidateGroupsExtra == null) {
                settings.userTasks.candidateGroupsExtra = new ArrayList<>();
            }
            settings.userTasks.candidateGroupsExtra.add("ADMINISTRATOR");
        }
        return settings;
    }

    /**
     * Whether the raw settings document declares a {@code userTasks} member at all (a {@code null}
     * member counts as absent). The deserialized POJO cannot answer this - a missing section and an
     * explicitly empty one both surface as an empty list.
     */
    private static boolean hasUserTasksSection(String json) {
        if (json == null || json.isBlank()) {
            return false;
        }
        JsonElement root = JsonParser.parseString(json);
        if (!root.isJsonObject()) {
            return false;
        }
        JsonElement userTasks = root.getAsJsonObject()
                                    .get("userTasks");
        return userTasks != null && !userTasks.isJsonNull();
    }

    /**
     * Build the initial settings for a model: the default template recipes plus a {@code generate:true}
     * entry per discoverable trigger / resolver / form (so the developer sees the full editable list)
     * and {@code ADMINISTRATOR} as an extra user-task candidate group.
     */
    public static IntentSettings scaffold(IntentModel model) {
        IntentSettings settings = new IntentSettings();
        // The full-stack UI template is named explicitly here (schema + DAO + REST + UI): the
        // Alpine.js + Harmonia SPA over a client-Java backend. It is the only application stack the
        // platform ships; the AngularJS + BlimpKit templates have been removed. The glue template is
        // framework-neutral (annotated client-Java).
        settings.generation.put("model", new Recipe("template-application-ui-harmonia-java/template/template.js",
                orderedMap("tablePrefix", "", "dataSource", "DefaultDB")));
        settings.generation.put("glue", new Recipe("template-application-events-java/template/template.js", new LinkedHashMap<>()));
        settings.generation.put("form", new Recipe("template-form-builder-harmonia/template/template.js", new LinkedHashMap<>()));
        // Standalone report-file UI: the Harmonia page (self-contained Alpine page over the same
        // framework-neutral Java report backend).
        settings.generation.put("report",
                new Recipe("template-application-ui-harmonia-java/template/template-report-file.js", new LinkedHashMap<>()));

        Map<String, ArtefactOverride> triggers = new LinkedHashMap<>();
        for (ProcessIntent process : model.getProcesses()) {
            if (TriggerSupport.triggerEntity(process) != null && process.getName() != null) {
                triggers.put(process.getName(), new ArtefactOverride(true));
            }
        }
        Map<String, ArtefactOverride> resolvers = new LinkedHashMap<>();
        for (Resolver resolver : ProcessResolverSupport.resolvers(model)) {
            resolvers.put(resolver.handler(), new ArtefactOverride(true));
        }
        Map<String, ArtefactOverride> setters = new LinkedHashMap<>();
        for (SetFieldSupport.Setter setter : SetFieldSupport.setters(model)) {
            setters.put(setter.className(), new ArtefactOverride(true));
        }
        Map<String, ArtefactOverride> forms = new LinkedHashMap<>();
        for (FormIntent form : model.getForms()) {
            if (form.getName() != null) {
                forms.put(form.getName(), new ArtefactOverride(true));
            }
        }
        if (!triggers.isEmpty()) {
            settings.overrides.put("triggers", triggers);
        }
        if (!resolvers.isEmpty()) {
            settings.overrides.put("resolvers", resolvers);
        }
        if (!setters.isEmpty()) {
            settings.overrides.put("setters", setters);
        }
        if (!forms.isEmpty()) {
            settings.overrides.put("forms", forms);
        }
        settings.userTasks.candidateGroupsExtra.add("ADMINISTRATOR");
        // Written explicitly, and false: the access artefact is opt-in, and a scaffolded key the
        // developer can see and flip beats one that is only documented elsewhere.
        settings.access = new AccessGeneration(false);
        // Seed branding from the model so it is visible/editable in .settings; a developer rebrands
        // per deployment by editing these (they win over the intent's own name/description/icon).
        settings.branding.title = IntentNaming.humanize(model.getName());
        settings.branding.description = model.getDescription();
        settings.branding.icon = model.getIcon();
        return settings;
    }

    /**
     * Whether to emit {@code <intent>.access} from the {@code permissions[].can:} tokens. Off unless
     * the project's settings turn it on.
     *
     * @return true when the access artefact should be generated
     */
    public boolean isGenerateAccess() {
        return access != null && access.isGenerate();
    }

    /** Roles appended to the read and write gate of every generated entity and report. */
    public List<String> extraRoles() {
        return access == null ? List.of() : roleNames(access.extraRoles);
    }

    /** Roles appended to the read gate of every generated entity and report. */
    public List<String> extraRolesReadOnly() {
        return access == null ? List.of() : roleNames(access.extraRolesReadOnly);
    }

    /** The trimmed, non-blank role names of a hand-edited list, in order and without repeats. */
    private static List<String> roleNames(List<String> roles) {
        if (roles == null) {
            return List.of();
        }
        return roles.stream()
                    .filter(role -> role != null && !role.isBlank())
                    .map(String::trim)
                    .distinct()
                    .toList();
    }

    /** Per-deployment branding (title / description / icon) for the shell header. Never null. */
    public Branding getBranding() {
        return branding == null ? new Branding() : branding;
    }

    /** Whether the generator should emit the named artefact in the given category (default true). */
    public boolean shouldGenerate(String category, String name) {
        Map<String, ArtefactOverride> categoryOverrides = overrides.get(category);
        if (categoryOverrides == null) {
            return true;
        }
        ArtefactOverride override = categoryOverrides.get(name);
        return override == null || override.isGenerate();
    }

    /** Extra candidate groups to append to every generated user task. */
    public List<String> candidateGroupsExtra() {
        return userTasks == null || userTasks.candidateGroupsExtra == null ? List.of() : userTasks.candidateGroupsExtra;
    }

    /** The model-to-code recipes, keyed by model type. Used by the Generate-chaining step. */
    public Map<String, Recipe> getGeneration() {
        return generation == null ? Map.of() : generation;
    }

    public String toJson() {
        return GSON.toJson(this);
    }

    private static Map<String, Object> orderedMap(String... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            map.put(keyValues[i], keyValues[i + 1]);
        }
        return map;
    }
}
