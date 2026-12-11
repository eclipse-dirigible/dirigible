/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.web.synchronizer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.ParseException;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.eclipse.dirigible.commons.api.helpers.GsonHelper;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.base.artefact.ArtefactPhase;
import org.eclipse.dirigible.components.base.artefact.ArtefactService;
import org.eclipse.dirigible.components.base.artefact.topology.TopologyWrapper;
import org.eclipse.dirigible.components.base.synchronizer.BaseSynchronizer;
import org.eclipse.dirigible.components.base.synchronizer.SynchronizerCallback;
import org.eclipse.dirigible.components.base.synchronizer.SynchronizersOrder;
import org.eclipse.dirigible.components.engine.web.domain.Expose;
import org.eclipse.dirigible.components.engine.web.exposure.ExposeManager;
import org.eclipse.dirigible.components.engine.web.service.ExposeService;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.repository.api.RepositoryPath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;

/**
 * The Class ExposesSynchronizer.
 */
@Component
@Order(SynchronizersOrder.EXPOSE)
public class ExposesSynchronizer extends BaseSynchronizer<Expose, Long> {

    /** The Constant FILE_NAME. */
    public static final String FILE_NAME = "web.json";
    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(ExposesSynchronizer.class);
    /** The expose service. */
    private final ExposeService exposeService;

    /** The repository the project's {@code web.json} is read again from when the process starts. */
    private final IRepository repository;

    /**
     * What the reason of an unreadable {@code web.json} starts with; the parser's own message follows.
     */
    private static final String UNREADABLE_PREFIX = "The web.json cannot be read, so nothing of the project is served until it is fixed: ";

    /** The synchronization callback. */
    private SynchronizerCallback callback;

    /** The GSON instance. */
    private static final Gson GSON = new GsonBuilder().setDateFormat("yyyy-MM-dd'T'HH:mm:ssZ")
                                                      .setPrettyPrinting()
                                                      .setStrictness(Strictness.LENIENT)
                                                      .create();

    /**
     * Instantiates a new exposes synchronizer.
     *
     * @param exposeService the expose service
     * @param repository the repository
     */
    @Autowired
    public ExposesSynchronizer(ExposeService exposeService, IRepository repository) {
        this.exposeService = exposeService;
        this.repository = repository;
        correctStoredExposes();
        registerStoredExposes();
    }

    /**
     * Rewrites a stored readable artefact that no longer says what its project's {@code web.json} says,
     * before the stored artefacts are registered (#9262).
     *
     * <p>
     * The file is the restriction and the row a copy of it, kept in a comma-separated column. A version
     * that stored a path containing a comma - {@code "ui,data"} - left a row that reads back as two
     * paths, exposing more than the file does, and nothing tells it from a row of two paths; the file
     * is unchanged, so no pass parses it again. So the file is read once more when the process starts,
     * and a row that differs takes what the file says: a {@code web.json} that cannot be stored refuses
     * its project, as a pass would have decided, and is fatal with its reason, which the Problems view
     * lists after the next pass. An unreadable row is left alone: nothing is narrower, and a change of
     * its file brings it to a pass anyway. A row whose file is missing is left to the cleanup of the
     * next pass.
     */
    private void correctStoredExposes() {
        for (Expose stored : exposeService.getAll()) {
            if (stored.getParseError() != null || !isProjectWebJson(stored.getLocation())) {
                continue;
            }
            IResource file = repository.getResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + stored.getLocation());
            if (!file.exists()) {
                continue;
            }
            Expose current = read(stored.getLocation(), file.getContent());
            if (Arrays.equals(current.getExposes(), stored.getExposes()) && current.getParseError() == null) {
                continue;
            }
            logger.warn("Project [{}]: the stored restriction of its web.json differs from the file, and is corrected to it",
                    stored.getName());
            stored.setExposes(current.getExposes());
            stored.setParseError(current.getParseError());
            if (current.getParseError() != null) {
                stored.setLifecycle(ArtefactLifecycle.FATAL);
                stored.setError(current.getParseError());
            }
            exposeService.save(stored);
        }
    }

    /**
     * Called once at the end of every synchronization round. Makes the registered projects match the
     * stored artefacts again, so that an artefact this process did not take through a phase restricts
     * its project all the same.
     */
    @Override
    public void finishing() {
        registerStoredExposes();
    }

    /**
     * Makes the projects {@link ExposeManager} restricts match the stored artefacts (#9262).
     *
     * <p>
     * The phases register a project only while its {@code web.json} is new or modified in this process.
     * After a restart an unchanged artefact is read back as created, or as fatal when its file could
     * not be read, and reaches no such phase, and an artefact another instance stored in the same
     * SystemDB never passes through this one - and a project the manager does not know is served whole.
     * So the stored artefacts are the restriction, read when the synchronizer is created, before any
     * request is answered, and again at the end of every round. Not gated on {@code running}: every
     * instance on a SystemDB shares that flag, while each has registered projects of its own.
     *
     * <p>
     * A project is registered before the ones without an artefact are unregistered, never the other way
     * round, so a restricted project is at no instant unknown to a request.
     */
    private void registerStoredExposes() {
        Set<String> unrestricted = ExposeManager.listRegisteredProjects();
        for (Expose expose : exposeService.getAll()) {
            if (!isProjectWebJson(expose.getLocation())) {
                // stored by an earlier version, which took a file of that name anywhere in the project
                continue;
            }
            if (expose.getParseError() != null && !ExposeManager.isProjectUnreadable(expose.getName())) {
                // The parse logged it once, in the process and the pass that read the file. This is the
                // line of a process that learns it from the stored artefact: a restarted one, or another
                // instance on the same SystemDB.
                logger.warn("Project [{}]: {}", expose.getName(), expose.getParseError());
            }
            if (register(expose)) {
                unrestricted.remove(expose.getName());
            }
        }
        unrestricted.forEach(ExposeManager::unregisterProject);
    }

    /**
     * Registers what the artefact says about its project: nothing of it is served when its
     * {@code web.json} could not be read, only the exposed paths when it lists them, and all of it
     * otherwise.
     *
     * @param expose the artefact
     * @return whether the artefact restricts its project
     */
    private static boolean register(Expose expose) {
        if (expose.getParseError() != null) {
            ExposeManager.registerUnreadableProject(expose.getName());
            return true;
        }
        if (expose.getExposes() != null) {
            ExposeManager.registerExposableProject(expose.getName(), expose.getExposes());
            return true;
        }
        ExposeManager.unregisterProject(expose.getName());
        logger.trace("{} skipped due to lack of exposures", expose.getName());
        return false;
    }

    /**
     * Reads the content of a {@code web.json}. Content that cannot be read is not refused as a
     * definition: it yields an artefact carrying the reason, which is stored like any other, so the
     * project is refused by every process that reads it and until the file changes - a definition that
     * failed to parse leaves no artefact, and a project without one is served whole.
     *
     * @param location the location of the file
     * @param content the content of the file
     * @return the artefact, with {@link Expose#getParseError()} set when the content could not be read
     */
    private static Expose read(String location, byte[] content) {
        String cause;
        try {
            Expose expose = GSON.fromJson(new String(content, StandardCharsets.UTF_8), Expose.class);
            if (expose == null) {
                cause = "the file is empty";
                logger.warn("[{}] is empty and cannot be read as a web.json", location);
            } else {
                cause = findUnstorableExposedPath(expose.getExposes());
                if (cause == null) {
                    // the reason is the parser's alone, never a key of the file
                    expose.setParseError(null);
                    return expose;
                }
                logger.warn("[{}] cannot be read as a web.json: {}", location, cause);
            }
        } catch (JsonParseException e) {
            cause = e.getMessage();
            logger.warn("[{}] cannot be read as a web.json", location, e);
        }
        String parseError = UNREADABLE_PREFIX + cause;
        Expose unreadable = new Expose();
        unreadable.setParseError(
                parseError.length() > Expose.PARSE_ERROR_LENGTH ? parseError.substring(0, Expose.PARSE_ERROR_LENGTH) : parseError);
        return unreadable;
    }

    /**
     * Finds an exposed path the stored artefact cannot hold as written. The paths are stored as one
     * comma-separated, trimmed column, and every round registers them again from that column, so a path
     * that does not survive it would restrict otherwise than the file says: {@code "ui,data"} would
     * come back as two paths, {@code " ui"} as {@code "ui"}, and a {@code null} would fail the save,
     * leaving no artefact and the project served whole.
     *
     * @param exposes the exposed paths of the file, {@code null} when it lists none
     * @return why a path cannot be stored, {@code null} when every path can
     */
    private static String findUnstorableExposedPath(String[] exposes) {
        if (exposes == null) {
            return null;
        }
        for (String exposed : exposes) {
            if (exposed == null) {
                return "an exposed path is null";
            }
            if (exposed.contains(",")) {
                return "the exposed path [" + exposed + "] contains a comma";
            }
            if (!exposed.equals(exposed.trim())) {
                return "the exposed path [" + exposed + "] starts or ends with a blank";
            }
        }
        return null;
    }

    /**
     * Whether the location is a project's {@code web.json}: the file of that name directly in the
     * project's folder. A file of the same name deeper in the project - a library's, a translation's -
     * says nothing about what the project exposes, and one project can have only one answer.
     *
     * @param location the registry-relative location
     * @return true for {@code /<project>/web.json}
     */
    private static boolean isProjectWebJson(String location) {
        String[] segments = new RepositoryPath(location).getSegments();
        return segments.length == 2 && FILE_NAME.equals(segments[1]);
    }

    /**
     * Collects the files named exactly {@code web.json}, not every file whose name ends with it.
     *
     * @param file the file
     * @param attrs the file's attributes
     * @return true, if is accepted
     */
    @Override
    public boolean isAccepted(Path file, BasicFileAttributes attrs) {
        Path fileName = file.getFileName();
        return fileName != null && FILE_NAME.equals(fileName.toString());
    }

    /**
     * Checks if is accepted.
     *
     * @param type the artefact
     * @return true, if is accepted
     */
    @Override
    public boolean isAccepted(String type) {
        return Expose.ARTEFACT_TYPE.equals(type);
    }

    /**
     * Load.
     *
     * @param location the location
     * @param content the content
     * @return the list
     * @throws ParseException the parse exception
     */
    @Override
    public List<Expose> parseImpl(String location, byte[] content) throws ParseException {

        RepositoryPath repositoryPath = new RepositoryPath(location);
        if (repositoryPath.getSegments().length <= 1) {
            throw new ParseException("Invalid location provided for web.json artefact: " + location, 0);
        }
        if (!isProjectWebJson(location)) {
            logger.debug("[{}] is not in the folder of a project, so it is not the project's web.json", location);
            return List.of();
        }
        String project = repositoryPath.getSegments()[0];
        Expose expose = read(location, content);
        expose.setProject(project);
        Configuration.configureObject(expose);
        expose.setLocation(location);
        expose.setName(expose.getProject());
        expose.setType(Expose.ARTEFACT_TYPE);
        expose.updateKey();
        try {
            Expose maybe = getService().findByKey(expose.getKey());
            if (maybe != null) {
                expose.setId(maybe.getId());
            }
            expose = getService().save(expose);
        } catch (Exception e) {
            if (logger.isErrorEnabled()) {
                logger.error(e.getMessage(), e);
            }
            if (logger.isErrorEnabled()) {
                logger.error("expose: {}", expose);
            }
            if (logger.isErrorEnabled()) {
                logger.error("content: {}", new String(content));
            }
            throw new ParseException(e.getMessage(), 0);
        }
        return List.of(expose);
    }

    /**
     * Gets the service.
     *
     * @return the service
     */
    @Override
    public ArtefactService<Expose, Long> getService() {
        return exposeService;
    }

    /**
     * Retrieve.
     *
     * @param location the location
     * @return the list
     */
    @Override
    public List<Expose> retrieve(String location) {
        return getService().findByLocation(location);
    }

    /**
     * Sets the status.
     *
     * @param artefact the artefact
     * @param lifecycle the lifecycle
     * @param error the error
     */
    @Override
    public void setStatus(Expose artefact, ArtefactLifecycle lifecycle, String error) {
        artefact.setLifecycle(lifecycle);
        artefact.setError(error);
        getService().save(artefact);
    }

    /**
     * Complete.
     *
     * @param wrapper the wrapper
     * @param flow the flow
     * @return true, if successful
     */
    @Override
    protected boolean completeImpl(TopologyWrapper<Expose> wrapper, ArtefactPhase flow) {
        Expose expose = wrapper.getArtefact();

        switch (flow) {
            case CREATE:
                if (expose.getLifecycle()
                          .equals(ArtefactLifecycle.NEW)) {
                    register(expose);
                    registerState(wrapper, ArtefactLifecycle.CREATED);
                }
                break;
            case UPDATE:
                if (expose.getLifecycle()
                          .equals(ArtefactLifecycle.MODIFIED)) {
                    register(expose);
                    registerState(wrapper, ArtefactLifecycle.UPDATED);
                }
                if (expose.getLifecycle()
                          .equals(ArtefactLifecycle.FAILED)) {
                    callback.registerState(this, wrapper, ArtefactLifecycle.UPDATED, "");
                    return false;
                }
                break;
            case DELETE:
                if (expose.getLifecycle()
                          .equals(ArtefactLifecycle.CREATED)
                        || expose.getLifecycle()
                                 .equals(ArtefactLifecycle.UPDATED)
                        || expose.getLifecycle()
                                 .equals(ArtefactLifecycle.FAILED)) {
                    ExposeManager.unregisterProject(expose.getName());
                    callback.registerState(this, wrapper, ArtefactLifecycle.DELETED, "");
                }
                break;
            case START:
            case STOP:
        }

        return true;
    }

    /**
     * Registers the state the artefact reached, or {@link ArtefactLifecycle#FATAL} with the reason when
     * its {@code web.json} could not be read. Fatal, not failed: nothing heals it but a change of the
     * file, which brings the artefact back as modified, and until then it is what the Problems view and
     * the health census report - while a failed artefact is retried on every idle pass.
     *
     * @param wrapper the artefact's wrapper
     * @param reached the state a readable artefact reached
     */
    private void registerState(TopologyWrapper<Expose> wrapper, ArtefactLifecycle reached) {
        String parseError = wrapper.getArtefact()
                                   .getParseError();
        if (parseError == null) {
            callback.registerState(this, wrapper, reached, "");
        } else {
            callback.registerState(this, wrapper, ArtefactLifecycle.FATAL, parseError);
        }
    }

    /**
     * Cleanup.
     *
     * @param expose the expose
     */
    @Override
    public void cleanupImpl(Expose expose) {
        try {
            ExposeManager.unregisterProject(expose.getName());
            getService().delete(expose);
        } catch (Exception e) {
            if (logger.isErrorEnabled()) {
                logger.error(e.getMessage(), e);
            }
            callback.addError(e.getMessage());
            callback.registerState(this, expose, ArtefactLifecycle.DELETED, e.getMessage());
        }
    }

    /**
     * Sets the callback.
     *
     * @param callback the new callback
     */
    @Override
    public void setCallback(SynchronizerCallback callback) {
        this.callback = callback;
    }

    /**
     * Gets the file extension.
     *
     * @return the file extension
     */
    @Override
    public String getFileExtension() {
        return FILE_NAME;
    }

    /**
     * Gets the artefact type.
     *
     * @return the artefact type
     */
    @Override
    public String getArtefactType() {
        return Expose.ARTEFACT_TYPE;
    }

}
