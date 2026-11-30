/*
 * Copyright (c) 2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors
 * SPDX-License-Identifier: EPL-2.0
 */
const WORKSPACE_API = "/services/ide/workspaces";
const REPOSITORY_API = "/services/core/repository";
const REGISTRY_API = "/services/core/repository/registry/public";

const themingHub = new ThemingHub();
const statusBarHub = new StatusBarHub();
const layoutHub = new LayoutHub();
const workspaceHub = new WorkspaceHub();
const dialogHub = new DialogHub();

// Member picker used by the Java LSP client for "Generate getters/setters/constructor/toString".
// Returns the labels the user kept, or null when the dialog is cancelled.
window.javaLspMemberPicker = (title, labels) => {
    if (!Array.isArray(labels) || labels.length === 0) return Promise.resolve([]);
    const form = {};
    labels.forEach((label, i) => {
        form[`m${i}`] = { label: label, controlType: 'checkbox', value: true };
    });
    return dialogHub.showFormDialog({
        title: title,
        form: form,
        submitLabel: 'Generate',
        cancelLabel: 'Cancel',
    }).then((result) => {
        if (!result) return null;
        return labels.filter((_label, i) => result[`m${i}`]);
    });
};

// Cross-file navigation target for the Java LSP client (Go to Definition / Find References to a file
// that isn't open). Opens the file in the IDE and reveals the line via the shared reveal topic; the
// re-post covers the case where the target editor iframe is still mounting.
window.javaLspOpenFile = (path, line, column) => {
    layoutHub.openEditor({ path: path });
    if (line && line > 0) {
        const data = { filePath: path, line: line, column: column || 1 };
        themingHub.postMessage({ topic: 'editor.reveal.line', data: data });
        setTimeout(() => themingHub.postMessage({ topic: 'editor.reveal.line', data: data }), 1200);
    }
};

// The Java LSP client calls this on every textDocument/publishDiagnostics so the Java Problems view can
// refresh immediately instead of waiting for its poll. JDT.LS emits a burst (one notification per file)
// per build, so debounce to collapse the burst into a single signal.
let javaProblemsChangedTimer;
window.javaLspDiagnosticsChanged = () => {
    clearTimeout(javaProblemsChangedTimer);
    javaProblemsChangedTimer = setTimeout(() => layoutHub.triggerEvent('java.problems.changed'), 300);
};

// The Java LSP client calls this when the server closes its session with a reason: the language server
// was refused or failed, and the editor goes on with basic support only.
window.javaLspUnavailable = (reason) => {
    statusBarHub.showError(`Java language support is unavailable: ${reason}`);
};

// Persists a Java cross-file rename computed by the LSP client: writes the edited files (CSRF-guarded),
// performs any file rename the refactor implies (a public type renames its own .java file), switches the
// current tab when the file being edited is the one renamed, and asks other open editors to reload.
window.javaLspPersistRename = async ({ currentPath, currentContent, currentNewPath, writes, renames }) => {
    const writeFile = (path, content, method) => fetch(`${WORKSPACE_API}${path}`, {
        method: method,
        body: content,
        headers: { 'X-Requested-With': 'Fetch', 'X-CSRF-Token': csrfToken, 'Dirigible-Editor': 'Monaco', 'Content-Type': 'text/plain' },
    });
    const removeFile = (path) => fetch(`${WORKSPACE_API}${path}`, {
        method: 'DELETE',
        headers: { 'X-Requested-With': 'Fetch', 'X-CSRF-Token': csrfToken, 'Dirigible-Editor': 'Monaco' },
    });

    for (const write of (writes || [])) {
        if (!write.path) continue;
        await writeFile(write.path, write.content, 'PUT');
        themingHub.postMessage({ topic: 'monaco.file.reload', data: { path: write.path } });
    }
    for (const rename of (renames || [])) {
        if (!rename.oldPath || !rename.newPath) continue;
        await writeFile(rename.newPath, rename.content, 'POST');
        await removeFile(rename.oldPath);
        workspaceHub.announceFileRenamed({ oldPath: rename.oldPath, newPath: rename.newPath });
    }
    if (currentNewPath && currentPath) {
        await writeFile(currentNewPath, currentContent, 'POST');
        await removeFile(currentPath);
        workspaceHub.announceFileRenamed({ oldPath: currentPath, newPath: currentNewPath });
        layoutHub.openEditor({ path: currentNewPath });
        layoutHub.closeEditor({ path: currentPath });
    } else if (currentContent != null && currentPath) {
        await DirigibleEditor.fileIO.saveText(currentContent, currentPath);
    }
};

const brandingInfo = getBrandingInfo();

let csrfToken;
let lineDecorations = [];
let breakpointDecorations = [];
let debugLineDecorations = [];

let monacoTheme = 'vs-light';
let themeId = 'vs-light';
let headElement = document.getElementsByTagName('head')[0];

let autoThemeListener = false;

function setTheme(theme, monaco) {
    if (!theme) theme = themingHub.getSavedTheme();
    themeId = theme.id;
    let themeLinks = headElement.querySelectorAll("link[data-type='theme']");
    for (let i = 0; i < themeLinks.length; i++) {
        headElement.removeChild(themeLinks[i]);
    }
    for (let i = 0; i < theme.links.length; i++) {
        const link = document.createElement('link');
        link.type = 'text/css';
        link.href = theme.links[i];
        link.rel = 'stylesheet';
        link.setAttribute("data-type", "theme");
        headElement.appendChild(link);
    }
    if (theme.type === 'light') {
        monacoTheme = 'blimpkit-light';
        if (monaco) monaco.editor.setTheme(monacoTheme);
        autoThemeListener = false;
    } else if (theme.type === 'dark') {
        if (themeId === 'classic-dark') monacoTheme = 'classic-dark';
        else monacoTheme = 'blimpkit-dark';
        if (monaco) monaco.editor.setTheme(monacoTheme);
        autoThemeListener = false;
    } else {
        if (window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches) {
            if (themeId.startsWith('classic')) monacoTheme = 'classic-dark';
            else monacoTheme = 'blimpkit-dark';
        } else monacoTheme = 'blimpkit-light';
        if (monaco) monaco.editor.setTheme(monacoTheme);
        autoThemeListener = true;
    }
}

setTheme();

function getViewParameters() {
    const dataParameters = window.frameElement?.getAttribute("data-parameters");
    if (dataParameters) {
        const params = JSON.parse(dataParameters);
        const resourcePath = params["filePath"] || "";
        return {
            resourceType: params["resourceType"] ?? "workspace",
            contentType: params["contentType"] || "",
            readOnly: params["readOnly"] || false,
            gitName: params["gitName"] || "",
            resourcePath: resourcePath,
        }
    }
    return {};
}

let editorParameters = getViewParameters();
const tabId = window.frameElement?.getAttribute('tab-id');

window.addEventListener('focus', () => {
    layoutHub.focusEditor({
        id: tabId,
        path: editorParameters.resourcePath,
    });
});

// @ts-ignore
require.config({
    paths: {
        'vs': '/webjars/monaco-editor/min/vs',
        'parser': 'js/parser'
    }
});

// @ts-ignore
require(['vs/editor/editor.main', 'parser/acorn-loose'], async function (monaco, acornLoose) {
    // Expose Monaco globally so the java-lsp-client IIFE bundle can access it via window.monaco.
    window.monaco = monaco;
    try {
        const fileIO = new FileIO();
        const fileName = fileIO.resolveResourcePath();
        const readOnly = fileIO.isReadOnly();
        const fileType = await fileIO.getFileType(fileName);
        const isTemplate = fileIO.isFileTemplate(editorParameters.resourcePath);
        const fileObject = await fileIO.loadText(editorParameters.resourcePath, true);

        const dirigibleEditor = new DirigibleEditor(monaco, acornLoose, fileName, readOnly, fileType, isTemplate, fileObject);
        await dirigibleEditor.init();
        dirigibleEditor.configureMonaco();
        dirigibleEditor.subscribeEvents();

        if (fileType === 'java') {
            JavaLspClientLib.connect(editorParameters.resourcePath)
                .catch(e => console.warn('[java-lsp] Connection failed (falling back to basic support):', e.message));
        }

    } catch (e) {
        console.error(e);
        DirigibleEditor.closeEditor();
    }
});

class Utils {
    static logMessage(message) {
        statusBarHub.showMessage(message);
    }

    static logErrorMessage(errorMessage) {
        console.error(errorMessage);
        statusBarHub.showError(errorMessage);
    }

    static setEditorDirty(dirty) {
        layoutHub.setEditorDirty({
            path: editorParameters.resourcePath,
            dirty: dirty,
        });
    }
}

class FileIO {

    static EDITOR_URL = new URL(window.location.href);

    isReadOnly() {
        if (editorParameters.resourceType !== 'workspace') return true;
        return editorParameters.readOnly || false;
    }

    resolveResourcePath() {
        return editorParameters.resourcePath;
    }

    resolveProjectName(filePath) {
        let path = this.resolveResourcePath();
        if (path && filePath.startsWith('../')) {
            const fileNameTokens = path.split('/');
            const relativeTokens = filePath.split('../');
            for (let i = 0; i < relativeTokens.length; i++) {
                fileNameTokens.pop();
            }
            path = fileNameTokens.join('/') + '/' + relativeTokens.filter(e => e != '').join('/');
        }
        if (path) {
            return path.replaceAll('\\', '/').split('/')[2]
        }
        return '';
    }

    getWorkspacePath(filePath) {
        if (this.#getResourceType() === 'workspace') {
            return `/${editorParameters.resourcePath.split('/')[1]}/${filePath}`
        }
        return filePath;
    }

    resolveRelativePath(basePath, relativePath) {
        if (relativePath.startsWith('../')) {
            const fileNameTokens = basePath.split('/');
            const relativeTokens = relativePath.split('../');
            for (let i = 0; i < relativeTokens.length; i++) {
                fileNameTokens.pop();
            }
            basePath = fileNameTokens.join('/') + '/' + relativeTokens.filter(e => e != '').join('/');
        } else if (relativePath.startsWith('./')) {
            const fileNameTokens = basePath.split('/');
            fileNameTokens.pop();
            const relativeTokens = relativePath.split('./');
            basePath = fileNameTokens.join('/') + '/' + relativeTokens.filter(e => e != '').join('/');
        } else if (TypeScriptUtils.isGlobalImport(relativePath)) {
            return relativePath;
        }
        return basePath.replaceAll('\\', '/').split('/').join('/');
    }

    resolveFilePath(filePath) {
        let path = this.resolveResourcePath();
        if (path && filePath.startsWith('../')) {
            const fileNameTokens = path.split('/');
            const relativeTokens = filePath.split('../');
            for (let i = 0; i < relativeTokens.length; i++) {
                fileNameTokens.pop();
            }
            path = fileNameTokens.join('/') + '/' + relativeTokens.filter(e => e != '').join('/');
        } else if (path && filePath.startsWith('./')) {
            const fileNameTokens = path.split('/');
            fileNameTokens.pop();
            const relativeTokens = filePath.split('./');
            path = fileNameTokens.join('/') + '/' + relativeTokens.filter(e => e != '').join('/');
        } else if (TypeScriptUtils.isGlobalImport(filePath)) {
            return filePath;
        }
        if (path) {
            return path.replaceAll('\\', '/').split('/').slice(2).join('/');
        }
        return '';
    }

    isFileTemplate(fileName) {
        return fileName.endsWith('.template');
    };

    async getFileType(fileName) {
        const response = await fetch('/services/js/editor-monaco/api/fileTypes.js');
        csrfToken = response.headers.get("x-csrf-token");
        if (response.ok) {
            const fileTypes = await response.json();
            let fileType = "text";
            if (fileName) {
                for (let fileExtension in fileTypes) {
                    if (fileName.endsWith(fileExtension)) {
                        fileType = fileTypes[fileExtension];
                    }
                }
            }
            if (fileName && fileName.indexOf(".") === -1 && fileName.toLowerCase().indexOf("dockerfile") > 0) {
                fileType = "dockerfile";
            }
            return fileType;
        }
        Utils.logErrorMessage(`Unable to determine the fileType of [${fileName}], HTTP: ${response.status}, ${response.statusText}]`);
    };

    async loadText(path, loadGitMetadata = false) {
        try {
            path = path ?? this.resolveResourcePath();
            if (!path) {
                throw new Error(`Unable to load file [${path}], file query parameter is not present in the URL`);
            }
            const projectName = this.resolveProjectName(path);

            const requestMetadata = this.#buildFileRequestMetadata(path, loadGitMetadata);
            let response;

            try {
                response = await fetch(requestMetadata.url, {
                    method: 'GET',
                    headers: {
                        'X-Requested-With': 'Fetch',
                        'Dirigible-Editor': 'Monaco',
                    }
                });
                if (!response.ok) {
                    throw new Error(`Unable to load [${path}, HTTP: ${response.status}, ${response.statusText}]`);
                }
            } catch (e) {
                console.error(e);
                console.error('Failed to load file. Reatempting using the Registry API.');
                response = await fetch(this.#buildRegistryUrl(path), {
                    method: 'GET',
                    headers: {
                        'X-Requested-With': 'Fetch',
                        'Dirigible-Editor': 'Monaco',
                    }
                });
                requestMetadata.isGitProject = false;
            }
            if (!response.ok) {
                throw new Error(`Unable to load [${path}, HTTP: ${response.status}, ${response.statusText}]`);
            }

            csrfToken = response.headers.get("x-csrf-token");

            const fileMetadata = {
                project: projectName,
                filePath: path,
                isGit: requestMetadata.isGitProject,
                git: '',
                modified: '',
                sourceCode: '',
                importedFilesNames: [],
            };

            if (requestMetadata.isGitProject) {
                const fileObject = await response.json();
                fileMetadata.git = fileObject.original ?? ""; // File is not in git
                fileMetadata.modified = fileObject.modified;
                fileMetadata.sourceCode = fileObject.modified;
            } else {
                const fileContent = await response.text();
                fileMetadata.modified = fileContent;
                fileMetadata.sourceCode = fileContent;
            }
            if (!this.isReadOnly() && TypeScriptUtils.isTypeScriptFile(path)) {
                // @ts-ignore
                fileMetadata.importedFilesNames.push(...TypeScriptUtils.getImportedModuleFiles(fileMetadata.sourceCode));
            }
            return fileMetadata;
        } catch (e) {
            // @ts-ignore
            Utils.logErrorMessage(e.message);
            throw e;
        }
    };

    async saveText(text, fileName) {
        try {
            fileName = fileName || this.resolveResourcePath();
            if (!fileName) {
                throw new Error(`Unable to save file [${fileName}], file query parameter is not present in the URL`);
            }

            const response = await fetch(`${WORKSPACE_API}${fileName}`, {
                method: 'PUT',
                body: text,
                headers: {
                    'X-Requested-With': 'Fetch',
                    'X-CSRF-Token': csrfToken,
                    'Dirigible-Editor': 'Monaco',
                    'Content-Type': 'text/plain'
                }
            });

            if (!response.ok) {
                throw new Error(`Unable to save [${fileName}, HTTP: ${response.status}, ${response.statusText}]`);
            }

            Utils.setEditorDirty(false);

            workspaceHub.announceFileSaved({
                path: editorParameters.resourcePath,
                contentType: editorParameters.contentType,
                status: editorParameters.gitName && lineDecorations.length ? 'modified' : 'unmodified'
            });

            Utils.logMessage(`File '${fileName}' saved`);

            if (TypeScriptUtils.isTypeScriptFile(fileName)) {
                themingHub.postMessage({
                    topic: 'monaco.ts.reload',
                    data: fileName
                });
            }
        } catch (e) {
            // @ts-ignore
            Utils.logErrorMessage(e.message);
            throw e;
        }
    };

    /**
     * "workspace", "repository" or "registry"
     */
    #getResourceType() {
        return editorParameters.resourceType;
    }

    #resolveGitProjectName() {
        return editorParameters.gitName;
    }

    #buildRegistryUrl(filePath) {
        return UriBuilder().path(REGISTRY_API.split('/')).path(filePath.split('/')).build();
    }

    #buildRepositoryUrl(path) {
        return UriBuilder().path(REPOSITORY_API.split('/')).path(path.split('/')).build();
    }

    #buildWorkspaceUrl(filePath) {
        return UriBuilder().path(WORKSPACE_API.split('/')).path(filePath.split('/')).build();
    }

    #buildFileRequestMetadata(filePath, loadGitMetadata) {
        let url;
        let isGitProject = false;
        switch (this.#getResourceType()) {
            case "registry":
                url = this.#buildRegistryUrl(filePath);
                break;
            case "repository":
                url = this.#buildRepositoryUrl(filePath);
                break;
            default:
                url = this.#buildWorkspaceUrl(filePath);
        }

        const gitProject = this.#resolveGitProjectName();
        if (loadGitMetadata && gitProject) {
            const workspace = filePath.split('/')[1];
            const gitFolder = "/.git/";
            const isGitFolderLocation = filePath.indexOf(gitFolder) > 0;
            if (isGitFolderLocation) {
                filePath = filePath.substring(path.indexOf(gitFolder) + gitFolder.length);
            }

            let diffPath;
            if (isGitFolderLocation) {
                diffPath = filePath.substring(filePath.indexOf(gitProject) + gitProject.length + 1);
            } else {
                diffPath = filePath.substring(filePath.indexOf(`/${workspace}/`) + `/${workspace}/`.length);
            }
            url = `/services/ide/git/${workspace}/${gitProject}/diff?path=${diffPath}`;
            isGitProject = true;
        }
        return {
            url: url,
            isGitProject: isGitProject,
        };
    }
}

class EditorActionsProvider {
    static #autoFormatExcludedKey = `${brandingInfo.prefix}.code-editor.autoFormat.excluded`;
    static _toggleAutoFormattingActionRegistration = undefined;
    static #autoFormatEnabled = undefined;

    static isAutoFormattingEnabled() {
        if (EditorActionsProvider.#autoFormatEnabled === undefined) {
            const autoFormat = window.localStorage.getItem(`${brandingInfo.prefix}.code-editor.autoFormat`);
            return autoFormat === null || autoFormat === 'true';
        }
        return EditorActionsProvider.#autoFormatEnabled;
    }

    static setAutoFormattingEnabled(enabled) {
        EditorActionsProvider.#autoFormatEnabled = enabled;
    }

    static createSaveAction(formatEnabled = true) {
        const loadingMessage = document.getElementById('loadingMessage');
        return {
            id: 'code-editor-files-save',
            label: 'Save',
            keybindings: [
                monaco.KeyMod.CtrlCmd | monaco.KeyCode.KeyS
            ],
            precondition: null,
            keybindingContext: null,
            contextMenuGroupId: 'fileIO',
            contextMenuOrder: 1.5,
            run: function (editor) {
                if (loadingMessage) {
                    loadingMessage.innerText = 'Saving...';
                }
                if (DirigibleEditor.loadingOverview) {
                    DirigibleEditor.loadingOverview.classList.remove("bk-hidden");
                }
                if (formatEnabled && EditorActionsProvider.isAutoFormattingEnabled() && EditorActionsProvider.#isAutoFormattingEnabledForCurrentFile()) {
                    // Format on save, then save. The save must never be blocked by the formatter: a
                    // language formatter backed by an LSP (e.g. the Java LSP still importing a brand-new
                    // project) can hang, so guard with a one-shot flag and a timeout fallback so the file
                    // always gets saved. (Organize-imports is intentionally NOT run here — it pops a
                    // "No organize imports action available" toast when there is nothing to organize;
                    // use the explicit Java: Organize Imports action / Shift+Alt+O on demand.)
                    let saved = false;
                    const save = () => {
                        if (saved) return;
                        saved = true;
                        DirigibleEditor.saveFileContent(editor);
                    };
                    const formatAction = editor.getAction('editor.action.formatDocument');
                    if (formatAction) {
                        formatAction.run().then(save, save);
                        setTimeout(save, 2000);
                    } else {
                        save();
                    }
                } else {
                    DirigibleEditor.saveFileContent(editor);
                }
            }
        };
    }

    static createSearchAction() {
        return {
            id: 'code-editor-search',
            label: 'Search',
            keybindings: [
                monaco.KeyMod.CtrlCmd | monaco.KeyMod.Shift | monaco.KeyCode.KeyF
            ],
            precondition: null,
            keybindingContext: null,
            contextMenuGroupId: 'fileIO',
            contextMenuOrder: 1.5,
            run: function () {
                layoutHub.openView({ id: 'search' });
            }
        };
    }

    static createToggleAutoFormattingAction() {
        return {
            id: 'code-editor-toggle-auto-formatting',
            label: "Toggle Auto-Formatting",
            keybindings: [
                monaco.KeyMod.CtrlCmd | monaco.KeyMod.Shift | monaco.KeyCode.KeyD
            ],
            precondition: null,
            keybindingContext: null,
            contextMenuGroupId: 'fileIO',
            contextMenuOrder: 1.5,
            run: function () {
                const fileIO = new FileIO();
                const fileName = fileIO.resolveResourcePath();

                const filesWithDisabledFormattingListJson = window.localStorage.getItem(EditorActionsProvider.#autoFormatExcludedKey);
                let filesWithDisabledFormattingList = undefined;
                if (filesWithDisabledFormattingListJson) {
                    filesWithDisabledFormattingList = JSON.parse(filesWithDisabledFormattingListJson);
                }

                let jsonString = null;

                if (filesWithDisabledFormattingList) {
                    if (filesWithDisabledFormattingList.includes(fileName)) {
                        const removed = filesWithDisabledFormattingList.filter(entry => entry !== fileName);
                        jsonString = JSON.stringify(removed);
                    } else {
                        filesWithDisabledFormattingList.push(fileName);
                        jsonString = JSON.stringify(filesWithDisabledFormattingList);
                    }
                } else {
                    let initialFilesWithDisabledFormattingList = new Array(fileName);
                    jsonString = JSON.stringify(initialFilesWithDisabledFormattingList);
                }

                window.localStorage.setItem(EditorActionsProvider.#autoFormatExcludedKey, jsonString);
                themingHub.postMessage({ topic: 'code-editor.settings.update', data: { fileName: fileName } });
            }
        };
    }

    static #isAutoFormattingEnabledForCurrentFile() {
        const fileIO = new FileIO();
        const fileName = fileIO.resolveResourcePath();
        const filesWithDisabledFormattingListJson = window.localStorage.getItem(EditorActionsProvider.#autoFormatExcludedKey);
        let filesWithDisabledFormattingList = undefined;
        if (filesWithDisabledFormattingListJson) {
            filesWithDisabledFormattingList = JSON.parse(filesWithDisabledFormattingListJson);
        }

        return !filesWithDisabledFormattingList || !filesWithDisabledFormattingList.includes(fileName);
    }
}

class DirigibleEditor {
    static fileIO = new FileIO();
    static dirty = false;
    static lastSavedVersionId = undefined;
    static loadingOverview = document.getElementById('loadingOverview');
    static sourceBeingChangedProgramatically = false;
    static computeDiff = new Worker("js/workers/computeDiff.js");

    static isAutoBracketsEnabled() {
        const autoBracketsEnabled = window.localStorage.getItem(`${brandingInfo.prefix}.code-editor.autoBrackets`);
        return autoBracketsEnabled === null || autoBracketsEnabled === 'true';
    }

    static isMinimapAutohideEnabled() {
        const minimapAutohideEnabled = window.localStorage.getItem(`${brandingInfo.prefix}.code-editor.minimapAutohide`);
        return minimapAutohideEnabled === null || minimapAutohideEnabled === 'true';
    }

    static getRenderWhitespace() {
        const whitespace = window.localStorage.getItem(`${brandingInfo.prefix}.code-editor.whitespace`);
        return whitespace ?? 'trailing';
    }

    static getWordWrap() {
        const wordWrap = window.localStorage.getItem(`${brandingInfo.prefix}.code-editor.wordWrap`);
        return wordWrap ?? 'off';
    }

    static closeEditor() {
        layoutHub.closeEditor({
            path: editorParameters.resourcePath,
        });
    }

    static saveFileContent(editor) {
        DirigibleEditor.fileIO.saveText(editor.getModel().getValue()).then(() => {
            DirigibleEditor.lastSavedVersionId = editor.getModel().getAlternativeVersionId();
            DirigibleEditor.dirty = false;
        });
        if (DirigibleEditor.loadingOverview) {
            DirigibleEditor.loadingOverview.classList.add("bk-hidden")
        };
    }

    static #isDirty(model) {
        return DirigibleEditor.lastSavedVersionId !== model.getAlternativeVersionId();
    }

    constructor(monaco, acornLoose, fileName, readOnly, fileType, isTemplate, fileObject) {
        this.monaco = monaco;
        this.acornLoose = acornLoose;
        this.fileName = fileName;
        this.readOnly = readOnly;
        this.fileType = fileType;
        this.isTemplate = isTemplate;
        this.fileObject = fileObject;
    }

    async init() {
        if (!this.fileName) return;

        this.editor = await this.#createEditorInstance();

        if (TypeScriptUtils.isTypeScriptFile(this.fileName)) {
            TypeScriptUtils.loadImportedFiles(this.monaco, this.fileObject.importedFilesNames);
        }

        // Java models use a file:// URI so monaco-languageclient auto-tracks them via
        // DidOpenTextDocumentFeature. Other languages keep the plain path URI.
        const mainFileUri = this.fileType === 'java'
            ? this.monaco.Uri.parse('file:///workspace' + this.fileName)
            : new this.monaco.Uri().with({ path: this.fileName });
        const model = this.monaco.editor.createModel(this.fileObject.modified, this.fileType || 'text', mainFileUri);
        DirigibleEditor.lastSavedVersionId = model.getAlternativeVersionId();

        this.editor.setModel(model);

        // The typings of the script API are served by the JavaScript engine; without it the editor runs on
        // Monaco's built-in libraries alone.
        if (top.PlatformScriptEngine === true) {
            await TypeScriptUtils.loadDTS(this.monaco);
        }
    }

    async #createEditorInstance() {
        const fileName = this.fileName;
        const readOnly = this.readOnly;
        const fileObject = this.fileObject;
        let diffTimeoutId;
        let importTimeoutId;

        const editor = await new Promise((resolve, reject) => {
            setTimeout(function () {
                try {
                    let containerEl = document.getElementById('embeddedEditor');
                    if (containerEl && containerEl.childElementCount > 0) {
                        for (let i = 0; i < containerEl.childElementCount; i++)
                            // @ts-ignore
                            containerEl.removeChild(containerEl.children.item(i));
                    }
                    const editorConfig = {
                        value: '',
                        automaticLayout: true,
                        readOnly: readOnly,
                        glyphMargin: true,
                        fontFamily: 'Droid Sans Mono, Consolas, Menlo, Monaco, Liberation Mono, Courier New, monospace',
                        fontSize: 14,
                        autoClosingBrackets: DirigibleEditor.isAutoBracketsEnabled(),
                        renderWhitespace: DirigibleEditor.getRenderWhitespace(),
                        wordWrap: DirigibleEditor.getWordWrap(),
                        minimap: {
                            autohide: DirigibleEditor.isMinimapAutohideEnabled(),
                        },
                        'semanticHighlighting.enabled': true,
                    };
                    if (TypeScriptUtils.isTypeScriptFile(fileName)) {
                        // @ts-ignore
                        editorConfig.language = 'typescript';
                    }

                    const editor = this.monaco.editor.create(containerEl, editorConfig);
                    resolve(editor);
                    window.onresize = function () {
                        editor.layout();
                    };
                    if (DirigibleEditor.loadingOverview) {
                        DirigibleEditor.loadingOverview.classList.add("bk-hidden")
                    };
                } catch (err) {
                    reject(err);
                }
            });
        });

        editor.onDidChangeModel(function () {
            if (fileObject.isGit) {
                DirigibleEditor.computeDiff.postMessage({
                    oldText: fileObject.git,
                    newText: fileObject.modified
                });
            }
        });

        editor.onDidChangeModelContent(function (e) {
            if (DirigibleEditor.sourceBeingChangedProgramatically) {
                return;
            }

            if (fileObject.isGit && e.changes) {
                if (diffTimeoutId) {
                    clearTimeout(diffTimeoutId);
                }
                diffTimeoutId = setTimeout(function () {
                    DirigibleEditor.computeDiff.postMessage({
                        oldText: fileObject.git,
                        newText: editor.getValue()
                    });
                }, 200);
            }

            if (e.changes) {
                if (importTimeoutId) {
                    clearTimeout(importTimeoutId);
                }
                importTimeoutId = setTimeout(async function () {
                    const importedModuleFiles = TypeScriptUtils.getImportedModuleFiles(editor.getModel().getValue());
                    const newImportedModules = [];
                    for (const module of importedModuleFiles) {
                        if (!fileObject.importedFilesNames.includes(module)) {
                            newImportedModules.push(module);
                        }
                    }
                    if (newImportedModules.length > 0) {
                        fileObject.importedFilesNames.length = 0;
                        fileObject.importedFilesNames.push(...importedModuleFiles);
                        TypeScriptUtils.loadImportedFiles(monaco, newImportedModules.sort());
                    }
                }, 1000);
            }

            const dirty = DirigibleEditor.#isDirty(editor.getModel());
            if (dirty !== DirigibleEditor.dirty) {
                DirigibleEditor.dirty = dirty;
                Utils.setEditorDirty(fileName, dirty);
            }
        });

        editor.onDidChangeCursorPosition(function (e) {
            statusBarHub.showLabel(`Line ${e.position.lineNumber}, Column ${e.position.column}`);
        });

        // Glyph-margin click → toggle breakpoint
        let _breakpointLines = [];
        editor.onMouseDown(function (e) {
            if (e.target.type === 2 /* GUTTER_GLYPH_MARGIN */ || e.target.type === 3 /* GUTTER_LINE_NUMBERS */) {
                const lineNumber = e.target.position && e.target.position.lineNumber;
                if (!lineNumber) return;
                const idx = _breakpointLines.indexOf(lineNumber);
                if (idx >= 0) {
                    _breakpointLines.splice(idx, 1);
                } else {
                    _breakpointLines.push(lineNumber);
                }
                breakpointDecorations = editor.deltaDecorations(breakpointDecorations,
                    _breakpointLines.map(line => ({
                        range: new monaco.Range(line, 1, line, 1),
                        options: {
                            glyphMarginClassName: 'debug-breakpoint-glyph',
                            glyphMarginHoverMessage: { value: 'Breakpoint' },
                        },
                    }))
                );
                themingHub.postMessage({
                    topic: 'java.debug.breakpoints.changed',
                    data: { filePath: editorParameters.resourcePath, lines: _breakpointLines.slice() },
                });
            }
        });

        // Listen for debug highlight (current paused line)
        themingHub.addMessageListener({
            topic: 'java.debug.highlight',
            handler: (msg) => {
                const { filePath, lineNumber } = msg || {};
                const myPath = editorParameters.resourcePath;
                if (filePath && myPath && (filePath.endsWith(myPath) || myPath.endsWith(filePath.replace(/^file:\/\//, ''))) && lineNumber > 0) {
                    editor.revealLineInCenter(lineNumber);
                    debugLineDecorations = editor.deltaDecorations(debugLineDecorations, [{
                        range: new monaco.Range(lineNumber, 1, lineNumber, 1),
                        options: {
                            isWholeLine: true,
                            className: 'debug-current-line',
                            glyphMarginClassName: 'debug-current-line-glyph',
                        },
                    }]);
                } else {
                    debugLineDecorations = editor.deltaDecorations(debugLineDecorations, []);
                }
            },
        });

        // Reveal + place the cursor at a line/column on request (e.g. the Problems view double-click).
        themingHub.addMessageListener({
            topic: 'editor.reveal.line',
            handler: (msg) => {
                const { filePath, line, column } = msg || {};
                const myPath = editorParameters.resourcePath;
                if (filePath && myPath && (filePath.endsWith(myPath) || myPath.endsWith(filePath.replace(/^file:\/\//, ''))) && line > 0) {
                    const col = column && column > 0 ? column : 1;
                    editor.revealLineInCenter(line);
                    editor.setPosition({ lineNumber: line, column: col });
                    editor.focus();
                }
            },
        });

        // Reload this editor's content from disk when another file was changed by a cross-file Java
        // rename. Skip dirty editors so unsaved work is never clobbered.
        themingHub.addMessageListener({
            topic: 'monaco.file.reload',
            handler: async (msg) => {
                const { path } = msg || {};
                if (!path || path !== editorParameters.resourcePath || DirigibleEditor.dirty) return;
                try {
                    const reloaded = await new FileIO().loadText(editorParameters.resourcePath, true);
                    DirigibleEditor.sourceBeingChangedProgramatically = true;
                    editor.getModel().setValue(reloaded.modified);
                    DirigibleEditor.lastSavedVersionId = editor.getModel().getAlternativeVersionId();
                    DirigibleEditor.dirty = false;
                    DirigibleEditor.sourceBeingChangedProgramatically = false;
                } catch (e) {
                    console.error('[java-lsp] could not reload after rename', e);
                }
            },
        });

        // Hand this editor's CURRENT buffer - unsaved edits included - to whoever asked for it. The
        // Workbench assistant reasons about the file the developer is looking at, not the copy on disk,
        // and a buffer that lives in this iframe is reachable no other way.
        themingHub.addMessageListener({
            topic: 'editor.content.request',
            handler: (msg) => {
                const { path, replyTopic } = msg || {};
                if (!path || !replyTopic || path !== editorParameters.resourcePath) return;
                themingHub.postMessage({
                    topic: replyTopic,
                    data: { path: path, content: editor.getModel().getValue(), dirty: DirigibleEditor.dirty },
                });
            },
        });

        // Restore breakpoint glyphs from the debug view's persisted state
        themingHub.addMessageListener({
            topic: 'java.debug.breakpoints',
            handler: (msg) => {
                const { breakpoints } = msg || {};
                if (!breakpoints) return;
                const myPath = editorParameters.resourcePath;
                const lines = (breakpoints[myPath] || []).slice();
                _breakpointLines = lines;
                breakpointDecorations = editor.deltaDecorations(breakpointDecorations,
                    lines.map(line => ({
                        range: new monaco.Range(line, 1, line, 1),
                        options: {
                            glyphMarginClassName: 'debug-breakpoint-glyph',
                            glyphMarginHoverMessage: { value: 'Breakpoint' },
                        },
                    }))
                );
            },
        });
        // Ask the debug view to re-broadcast current breakpoints now that this editor is ready.
        // Handles the case where the debug view fired its startup broadcast before this iframe
        // registered the listener above (e.g. after a full browser refresh).
        themingHub.postMessage({ topic: 'java.debug.breakpoints.request', data: {} });

        if (!this.readOnly) {
            editor.addAction(EditorActionsProvider.createSaveAction(!this.isTemplate));
        }
        editor.addAction(EditorActionsProvider.createSearchAction());
        if (!this.isTemplate && EditorActionsProvider.isAutoFormattingEnabled()) {
            EditorActionsProvider._toggleAutoFormattingActionRegistration = editor.addAction(EditorActionsProvider.createToggleAutoFormattingAction());
        }

        if (this.fileType === 'java' && !this.readOnly) {
            // Surface the JDT.LS source actions explicitly; rename (F2), references (Shift+F12),
            // format, and quick-fix (Ctrl+.) are already in Monaco's context menu via the registered
            // language providers.
            editor.addAction({
                id: 'java.organizeImports',
                label: 'Java: Organize Imports',
                keybindings: [monaco.KeyMod.Shift | monaco.KeyMod.Alt | monaco.KeyCode.KeyO],
                contextMenuGroupId: '1_modification',
                contextMenuOrder: 2.5,
                run: (ed) => ed.trigger('java-lsp', 'editor.action.codeAction', { kind: 'source.organizeImports', apply: 'first' }),
            });
            editor.addAction({
                id: 'java.sourceAction',
                label: 'Java: Generate / Source Action...',
                keybindings: [monaco.KeyMod.CtrlCmd | monaco.KeyMod.Alt | monaco.KeyCode.KeyS],
                contextMenuGroupId: '1_modification',
                contextMenuOrder: 2.6,
                run: (ed) => ed.trigger('java-lsp', 'editor.action.codeAction', { kind: 'source', apply: 'never' }),
            });
            // Surround With / refactor assists (extract, surround try-catch/if, ...) on the selection.
            editor.addAction({
                id: 'java.surroundWith',
                label: 'Java: Surround With / Refactor...',
                keybindings: [monaco.KeyMod.CtrlCmd | monaco.KeyMod.Alt | monaco.KeyCode.KeyT],
                contextMenuGroupId: '1_modification',
                contextMenuOrder: 2.7,
                run: (ed) => ed.trigger('java-lsp', 'editor.action.refactor', {}),
            });
            // Call / Type hierarchy: open the bottom panel for the symbol under the cursor. The panel
            // is lazy-loaded, so its message listener may not exist yet when we post; re-post a few
            // times to beat the load race (the panel dedupes identical requests). Same pattern as
            // javaLspOpenFile's reveal re-post.
            const showHierarchy = (ed, kind) => {
                const path = editorParameters.resourcePath; // /<ws>/<project>/<file>
                const workspace = path.replace(/^\//, '')
                    .split('/')[0];
                const pos = ed.getPosition();
                if (!path || !workspace || !pos) return;
                const data = {
                    kind,
                    workspace,
                    uri: 'file:///workspace' + path,
                    line: pos.lineNumber - 1,
                    character: pos.column - 1,
                };
                layoutHub.openView({ id: 'java' });
                const post = () => layoutHub.postMessage({ topic: 'java.hierarchy.show', data });
                post();
                setTimeout(post, 400);
                setTimeout(post, 1200);
            };
            editor.addAction({
                id: 'java.callHierarchy',
                label: 'Java: Show Call Hierarchy',
                keybindings: [monaco.KeyMod.WinCtrl | monaco.KeyMod.Alt | monaco.KeyCode.KeyH],
                contextMenuGroupId: 'navigation',
                contextMenuOrder: 1.7,
                run: (ed) => showHierarchy(ed, 'call'),
            });
            editor.addAction({
                id: 'java.typeHierarchy',
                label: 'Java: Show Type Hierarchy',
                keybindings: [monaco.KeyMod.WinCtrl | monaco.KeyCode.KeyH],
                contextMenuGroupId: 'navigation',
                contextMenuOrder: 1.8,
                run: (ed) => showHierarchy(ed, 'type'),
            });
        }

        DirigibleEditor.computeDiff.onmessage = function (event) {
            lineDecorations = editor.deltaDecorations(lineDecorations, event.data);
        };
        return editor;
    }

    configureMonaco() {
        const fileObject = this.fileObject;

        this.monaco.typescript.javascriptDefaults.setDiagnosticsOptions({
            noSemanticValidation: false,
            noSyntaxValidation: false,
            noSuggestionDiagnostics: false,
            diagnosticCodesToIgnore: [
                2792, // Cannot find module - for local module imports
                6196, // declared but never used - class
                1219, // Experimental support for decorators
                2307,
                2304, // Cannot find name 'exports'.(2304)
                2683, // 'this' implicitly has type 'any' because it does not have a type annotation.(2683)
                7005, // Variable 'ctx' implicitly has an 'any' type.(7005)
                7006, // Parameter 'ctx' implicitly has an 'any' type.(7006),
                7009, // 'new' expression, whose target lacks a construct signature, implicitly has an 'any' type.(7009)
                7034, // Variable 'ctx' implicitly has type 'any' in some locations where its type cannot be determined.(7034)
            ]
        });

        this.monaco.typescript.typescriptDefaults.setDiagnosticsOptions({
            noSemanticValidation: false,
            noSyntaxValidation: false,
            noSuggestionDiagnostics: false,
            diagnosticCodesToIgnore: [
                6196, // declared but never used - class
                1219, // Experimental support for decorators
            ]
        });

        this.monaco.typescript.javascriptDefaults.setCompilerOptions({
            target: this.monaco.typescript.ScriptTarget.ESNext,
            strict: true,
            strictNullChecks: true,
            strictPropertyInitialization: true,
            alwaysStrict: true,
            allowNonTsExtensions: true,
            allowUnreachableCode: false,
            allowUnusedLabels: false,
            noUnusedParameters: true,
            noUnusedLocals: true,
            checkJs: true,
            noFallthroughCasesInSwitch: true,
            module: (this.fileName?.endsWith(".mjs") === true) ? this.monaco.typescript.ModuleKind.ESNext : this.monaco.typescript.ModuleKind.CommonJS,
            moduleResolution: this.monaco.typescript.ModuleResolutionKind.NodeJs,
            resolveJsonModule: true,
            jsx: (this.fileName?.endsWith(".jsx") === true) ? "react" : undefined
        });

        this.monaco.typescript.typescriptDefaults.setCompilerOptions({
            target: this.monaco.typescript.ScriptTarget.ESNext,
            strict: true,
            strictNullChecks: true,
            strictPropertyInitialization: true,
            alwaysStrict: true,
            allowNonTsExtensions: true,
            allowUnreachableCode: false,
            allowUnusedLabels: false,
            noUnusedParameters: true,
            noUnusedLocals: true,
            checkJs: true,
            noFallthroughCasesInSwitch: true,
            module: this.monaco.typescript.ModuleKind.ESNext,
            moduleResolution: this.monaco.typescript.ModuleResolutionKind.NodeJs,
            esModuleInterop: true,
            resolveJsonModule: true,
            jsx: (this.fileName?.endsWith(".tsx") === true) ? "react" : undefined
        });

        this.monaco.typescript.javascriptDefaults.addExtraLib('/** $. XSJS API */ var $: any;', 'ts:$.js');

        this.monaco.html.registerHTMLLanguageService('xml', {}, { documentFormattingEdits: true });

        this.monaco.html.htmlDefaults.setOptions({
            format: {
                tabSize: 2,
                insertSpaces: true,
                endWithNewline: true,
                indentHandlebars: true,
                indentInnerHtml: true,
                wrapLineLength: 240,
                wrapAttributes: "auto",
                extraLiners: "head, body, /html",
                maxPreserveNewLines: null
            }
        });

        // Semantic-token colours for Java (JDT.LS legend). Monaco only applies these when the
        // theme carries `semanticHighlighting: true`; without explicit keyword/modifier rules the
        // semantic layer leaves keywords uncoloured, so every legend type — including keyword and
        // modifier — is mapped here. Palettes mirror VS Code's dark+/light+ defaults.
        const javaSemanticDark = [
            { token: 'namespace', foreground: '4ec9b0' },
            { token: 'class', foreground: '4ec9b0' },
            { token: 'interface', foreground: '4ec9b0' },
            { token: 'enum', foreground: '4ec9b0' },
            { token: 'type', foreground: '4ec9b0' },
            { token: 'typeParameter', foreground: '4ec9b0' },
            { token: 'annotation', foreground: 'dcdcaa' },
            { token: 'annotationMember', foreground: 'dcdcaa' },
            { token: 'enumMember', foreground: '4fc1ff' },
            { token: 'method', foreground: 'dcdcaa' },
            { token: 'function', foreground: 'dcdcaa' },
            { token: 'property', foreground: '9cdcfe' },
            { token: 'field', foreground: '9cdcfe' },
            { token: 'variable', foreground: '9cdcfe' },
            { token: 'parameter', foreground: '9cdcfe' },
            { token: 'keyword', foreground: '569cd6' },
            { token: 'modifier', foreground: '569cd6' },
        ];
        const javaSemanticLight = [
            { token: 'namespace', foreground: '267f99' },
            { token: 'class', foreground: '267f99' },
            { token: 'interface', foreground: '267f99' },
            { token: 'enum', foreground: '267f99' },
            { token: 'type', foreground: '267f99' },
            { token: 'typeParameter', foreground: '267f99' },
            { token: 'annotation', foreground: '795e26' },
            { token: 'annotationMember', foreground: '795e26' },
            { token: 'enumMember', foreground: '0070c1' },
            { token: 'method', foreground: '795e26' },
            { token: 'function', foreground: '795e26' },
            { token: 'property', foreground: '001080' },
            { token: 'field', foreground: '001080' },
            { token: 'variable', foreground: '001080' },
            { token: 'parameter', foreground: '001080' },
            { token: 'keyword', foreground: '0000ff' },
            { token: 'modifier', foreground: '0000ff' },
        ];

        this.monaco.editor.defineTheme('blimpkit-dark', {
            base: 'vs-dark',
            inherit: true,
            semanticHighlighting: true,
            rules: [{ background: '1d1d1d' }, ...javaSemanticDark],
            colors: {
                'editor.background': '#1d1d1d',
                'breadcrumb.background': '#1d1d1d',
                'minimap.background': '#1d1d1d',
                'editorGutter.background': '#1d1d1d',
                'editorMarkerNavigation.background': '#1d1d1d',
                'input.background': '#242424',
                'input.border': '#4e4e4e',
                'editorWidget.background': '#1d1d1d',
                'editorWidget.border': '#313131',
                'editorSuggestWidget.background': '#262626',
                'dropdown.background': '#262626',
            }
        });

        this.monaco.editor.defineTheme('classic-dark', {
            base: 'vs-dark',
            inherit: true,
            semanticHighlighting: true,
            rules: [{ background: '1c2228' }, ...javaSemanticDark],
            colors: {
                'editor.background': '#1c2228',
                'breadcrumb.background': '#1c2228',
                'minimap.background': '#1c2228',
                'editorGutter.background': '#1c2228',
                'editorMarkerNavigation.background': '#1c2228',
                'input.background': '#29313a',
                'input.border': '#8696a9',
                'editorWidget.background': '#1c2228',
                'editorWidget.border': '#495767',
                'editorSuggestWidget.background': '#29313a',
                'dropdown.background': '#29313a',
            }
        });

        this.monaco.editor.defineTheme('blimpkit-light', {
            base: 'vs',
            inherit: true,
            semanticHighlighting: true,
            rules: [...javaSemanticLight],
            colors: {}
        });

        this.monaco.editor.setTheme(monacoTheme);
        window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', event => {
            if (autoThemeListener) {
                if (event.matches) {
                    if (themeId.startsWith('classic')) monacoTheme = 'classic-dark';
                    else monacoTheme = 'blimpkit-dark';
                } else monacoTheme = 'blimpkit-light';
                this.monaco.editor.setTheme(monacoTheme);
            }
        });

        const getTypeScriptFileImport = (model, position, fileObject) => {
            const lineContent = model.getLineContent(position.lineNumber);
            for (const next of fileObject.importedFilesNames) {
                if (lineContent.includes(next.replace(".ts", ""))) {
                    return new FileIO().resolveFilePath(next);
                }
            }
            return undefined;
        }

        this.monaco.languages.registerImplementationProvider('typescript', {
            provideImplementation: function (model, position) {
                const filePath = getTypeScriptFileImport(model, position, fileObject);
                if (filePath) {
                    layoutHub.openEditor({
                        path: DirigibleEditor.fileIO.getWorkspacePath(filePath),
                        params: { resourceType: 'workspace' },
                        contentType: "plain/text",
                    });
                }
            }
        });

        this.monaco.languages.registerDefinitionProvider('typescript', {
            provideDefinition: function (model, position) {
                const filePath = getTypeScriptFileImport(model, position, fileObject);
                if (filePath) {
                    return [{
                        uri: model.uri,
                        range: new monaco.Range(position.lineNumber, position.column, position.lineNumber, position.column),
                    }];
                }
            }
        });

        this.monaco.languages.registerCompletionItemProvider('java', {
            triggerCharacters: ['@', '.'],
            provideCompletionItems: (model, position) => {
                const word = model.getWordUntilPosition(position);
                const range = {
                    startLineNumber: position.lineNumber,
                    endLineNumber: position.lineNumber,
                    startColumn: word.startColumn,
                    endColumn: word.endColumn,
                };
                const linePrefix = model.getLineContent(position.lineNumber).substring(0, position.column - 1);
                const isAfterAt = /@\w*$/.test(linePrefix);

                const CK = this.monaco.languages.CompletionItemKind;

                const annotationSuggestions = [
                    { label: '@Controller', detail: 'Dirigible REST controller', insertText: 'Controller', kind: CK.Class },
                    { label: '@Get', detail: 'HTTP GET mapping', insertText: 'Get("${1:/path}")', insertTextRules: 4, kind: CK.Method },
                    { label: '@Post', detail: 'HTTP POST mapping', insertText: 'Post("${1:/path}")', insertTextRules: 4, kind: CK.Method },
                    { label: '@Put', detail: 'HTTP PUT mapping', insertText: 'Put("${1:/path}")', insertTextRules: 4, kind: CK.Method },
                    { label: '@Patch', detail: 'HTTP PATCH mapping', insertText: 'Patch("${1:/path}")', insertTextRules: 4, kind: CK.Method },
                    { label: '@Delete', detail: 'HTTP DELETE mapping', insertText: 'Delete("${1:/path}")', insertTextRules: 4, kind: CK.Method },
                    { label: '@PathParam', detail: 'Bind path placeholder to parameter', insertText: 'PathParam("${1:name}")', insertTextRules: 4, kind: CK.Property },
                    { label: '@QueryParam', detail: 'Bind query parameter', insertText: 'QueryParam("${1:name}")', insertTextRules: 4, kind: CK.Property },
                    { label: '@Body', detail: 'Bind request body to parameter', insertText: 'Body', kind: CK.Property },
                    { label: '@Context', detail: 'Inject HttpServletRequest/Response', insertText: 'Context', kind: CK.Property },
                    { label: '@Roles', detail: 'Restrict access by role', insertText: 'Roles({"${1:role}"})', insertTextRules: 4, kind: CK.Class },
                    { label: '@Entity', detail: 'Dirigible entity annotation', insertText: 'Entity', kind: CK.Class },
                    { label: '@Table', detail: 'Override physical table name', insertText: 'Table(name = "${1:TABLE_NAME}")', insertTextRules: 4, kind: CK.Class },
                    { label: '@Id', detail: 'Primary key field', insertText: 'Id', kind: CK.Property },
                    { label: '@GeneratedValue', detail: 'Auto-generated primary key', insertText: 'GeneratedValue(strategy = GenerationType.${1|AUTO,SEQUENCE,IDENTITY|})', insertTextRules: 4, kind: CK.Property },
                    { label: '@Column', detail: 'Map field to a DB column', insertText: 'Column(name = "${1:COLUMN_NAME}")', insertTextRules: 4, kind: CK.Property },
                    { label: '@Transient', detail: 'Exclude field from persistence', insertText: 'Transient', kind: CK.Property },
                    { label: '@CreatedAt', detail: 'Auto-populate creation timestamp', insertText: 'CreatedAt', kind: CK.Property },
                    { label: '@UpdatedAt', detail: 'Auto-populate update timestamp', insertText: 'UpdatedAt', kind: CK.Property },
                    { label: '@CreatedBy', detail: 'Auto-populate creator username', insertText: 'CreatedBy', kind: CK.Property },
                    { label: '@UpdatedBy', detail: 'Auto-populate updater username', insertText: 'UpdatedBy', kind: CK.Property },
                    { label: '@Documentation', detail: 'OpenAPI summary/description', insertText: 'Documentation("${1:description}")', insertTextRules: 4, kind: CK.Property },
                    { label: '@Repository', detail: 'Dirigible repository class', insertText: 'Repository', kind: CK.Class },
                    { label: '@Inject', detail: 'Inject a @Repository dependency', insertText: 'Inject', kind: CK.Property },
                ].map(s => ({ ...s, range }));

                const snippetSuggestions = [
                    {
                        label: 'controller-class',
                        detail: 'Dirigible @Controller class template',
                        kind: CK.Snippet,
                        insertTextRules: 4,
                        insertText: [
                            'import org.eclipse.dirigible.sdk.http.*;',
                            'import org.eclipse.dirigible.sdk.security.Roles;',
                            '',
                            '@Controller',
                            'public class ${1:MyController} {',
                            '',
                            '\t@Get("/${2:list}")',
                            '\tpublic Object ${3:list}() {',
                            '\t\t${4:// TODO}',
                            '\t\treturn null;',
                            '\t}',
                            '}',
                        ].join('\n'),
                        range,
                    },
                    {
                        label: 'entity-class',
                        detail: 'Dirigible @Entity class template',
                        kind: CK.Snippet,
                        insertTextRules: 4,
                        insertText: [
                            'import org.eclipse.dirigible.sdk.db.*;',
                            '',
                            '@Entity',
                            '@Table(name = "${1:MY_TABLE}")',
                            'public class ${2:MyEntity} {',
                            '',
                            '\t@Id',
                            '\t@GeneratedValue(strategy = GenerationType.AUTO)',
                            '\tprivate Long id;',
                            '',
                            '\t@Column(name = "${3:NAME}")',
                            '\tprivate String ${4:name};',
                            '}',
                        ].join('\n'),
                        range,
                    },
                    {
                        label: 'repository-class',
                        detail: 'Dirigible @Repository class template',
                        kind: CK.Snippet,
                        insertTextRules: 4,
                        insertText: [
                            'import org.eclipse.dirigible.sdk.component.Repository;',
                            'import org.eclipse.dirigible.components.data.store.java.JavaEntityStore;',
                            'import org.eclipse.dirigible.components.api.platform.BeanProvider;',
                            '',
                            '@Repository',
                            'public class ${1:MyRepository} {',
                            '',
                            '\tprivate final JavaEntityStore store = BeanProvider.getBean(JavaEntityStore.class);',
                            '',
                            '\tpublic java.util.List<java.util.Map<String, Object>> findAll() {',
                            '\t\treturn store.findAll("${2:MyEntity}");',
                            '\t}',
                            '}',
                        ].join('\n'),
                        range,
                    },
                    {
                        label: 'get-method',
                        detail: '@Get handler method',
                        kind: CK.Snippet,
                        insertTextRules: 4,
                        insertText: '@Get("/${1:path}")\npublic Object ${2:handle}() {\n\t${3:// TODO}\n\treturn null;\n}',
                        range,
                    },
                    {
                        label: 'post-method',
                        detail: '@Post handler method',
                        kind: CK.Snippet,
                        insertTextRules: 4,
                        insertText: '@Post("/${1:path}")\npublic Object ${2:handle}(@Body ${3:Object} ${4:body}) {\n\t${5:// TODO}\n\treturn null;\n}',
                        range,
                    },
                ];

                if (isAfterAt) {
                    return { suggestions: annotationSuggestions };
                }
                return { suggestions: snippetSuggestions };
            }
        });
    }

    subscribeEvents() {
        const fileIO = new FileIO();
        const fileName = this.fileName;
        const editor = this.editor;
        const monaco = this.monaco;
        const fileObject = this.fileObject;

        if (!this.isTemplate) {
            themingHub.addMessageListener({
                topic: 'code-editor.settings.update', handler: (data) => {
                    if (data.setting === 'autoFormatAll') {
                        EditorActionsProvider.setAutoFormattingEnabled(data.value);
                        if (data.value && !EditorActionsProvider._toggleAutoFormattingActionRegistration) {
                            EditorActionsProvider._toggleAutoFormattingActionRegistration = editor.addAction(EditorActionsProvider.createToggleAutoFormattingAction());
                        } else if (EditorActionsProvider._toggleAutoFormattingActionRegistration) {
                            EditorActionsProvider._toggleAutoFormattingActionRegistration.dispose();
                            EditorActionsProvider._toggleAutoFormattingActionRegistration = undefined;
                        }
                    } else if (data.setting === 'autoFormat') {
                        if (data.fileName && data.fileName === fileName && EditorActionsProvider._toggleAutoFormattingActionRegistration) {
                            // @ts-ignore
                            EditorActionsProvider._toggleAutoFormattingActionRegistration.dispose();
                            EditorActionsProvider._toggleAutoFormattingActionRegistration = editor.addAction(EditorActionsProvider.createToggleAutoFormattingAction());
                        }
                    } else if (data.setting === 'autoBrackets') {
                        editor.updateOptions({ autoClosingBrackets: data.value });
                    } else if (data.setting === 'minimapAutohide') {
                        editor.updateOptions({ minimap: { autohide: data.value } });
                    } else if (data.setting === 'whitespace') {
                        editor.updateOptions({ renderWhitespace: data.value });
                    } else if (data.setting === 'wordWrap') {
                        editor.updateOptions({ wordWrap: data.value });
                    }
                }
            });
        }

        themingHub.onThemeChange((theme) => {
            setTheme(theme, this.monaco);
        });

        workspaceHub.onSaveFile(async function (data) {
            if (data.path && data.path === fileIO.resolveResourcePath()) {
                const model = editor.getModel();
                if (DirigibleEditor.#isDirty(model)) {
                    fileIO.saveText(model.getValue()).then(() => {
                        DirigibleEditor.lastSavedVersionId = model.getAlternativeVersionId();
                        DirigibleEditor.dirty = false;
                    });
                }
            }
        });

        workspaceHub.onSaveAll(async function () {
            const model = editor.getModel();
            if (DirigibleEditor.#isDirty(model)) {
                fileIO.saveText(model.getValue());
                DirigibleEditor.lastSavedVersionId = model.getAlternativeVersionId();
                DirigibleEditor.dirty = false;
            }
        });

        layoutHub.onReloadEditorParams((data) => {
            if (data.path === editorParameters.resourcePath) {
                editorParameters = getViewParameters();
            }
        });

        layoutHub.onFocusEditor((data) => {
            if (data.path === fileIO.resolveResourcePath()) editor.focus();
        });

        themingHub.addMessageListener({
            topic: 'monaco.ts.reload',
            handler: (fileData) => {
                if (fileData === editorParameters.resourcePath) {
                    return;
                }
                DirigibleEditor.sourceBeingChangedProgramatically = true;
                const model = editor.getModel();
                model.setValue(model.getValue());
                DirigibleEditor.lastSavedVersionId = model.getAlternativeVersionId();
                TypeScriptUtils.clearImportedFiles();
                TypeScriptUtils.loadImportedFiles(monaco, fileObject.importedFilesNames, true);
            },
        });
    }
}

class TypeScriptUtils {

    // Find all ES6 import statements and their modules
    static #IMPORT_REGEX = /import\s+(?:\{(?:\s*\w?\s*,?)*\}|(?:\*\s+as\s+\w+)|\w+)\s+from\s+['"]([^'"]+)['"]/g;
    // If we want side-effect imports:
    // import\s+(?:\{(?:\s*\w+\s*,?)*\}|(?:\*\s+as\s+\w+)|\w+)?\s*(?:from\s+['"]([^'"]+)['"]|['"]([^'"]+)['"])

    static #IMPORTED_FILES = new Set();

    // Must call this before calling `loadImportedFiles` with isReload = true
    static clearImportedFiles() {
        TypeScriptUtils.#IMPORTED_FILES.clear();
    }

    static isTypeScriptFile(fileName) {
        return fileName && fileName.endsWith(".ts");
    }

    static getImportedModuleFiles(content) {
        const importedModules = [];

        const contentWithoutComments = content.replace(/\/\/.*$/gm, '').replace(/\/\*[\s\S]*?\*\//g, '');

        let match;
        while ((match = TypeScriptUtils.#IMPORT_REGEX.exec(contentWithoutComments)) !== null) {
            let modulePath = match[1].trim();
            if (!modulePath.startsWith('@aerokit/sdk/') && modulePath !== '' && modulePath !== '.' && modulePath !== './') {
                if (!modulePath.endsWith(".json")) {
                    modulePath += ".ts";
                }
                importedModules.push(modulePath);
            }
        }
        return importedModules.sort();
    }

    static isGlobalImport(path) {
        return !path.startsWith("/") && !path.startsWith("./") && !path.startsWith("../") && !path.startsWith("@aerokit/sdk/")
    }

    // The `importedFiles` array must be sorted before passed
    static loadImportedFiles = async (monaco, importedFiles, isReload = false) => {
        const fileIO = new FileIO();
        function createModel(sourceCode, uri) {
            const fileType = uri.path.endsWith(".json") ? "json" : "typescript";
            monaco.editor.createModel(sourceCode, fileType, uri);
        }

        async function relativeImports(importedFile, importedFileMetadata) {
            if (importedFileMetadata.importedFilesNames?.length > 0) {
                const relativeImportedPaths = importedFileMetadata.importedFilesNames.map(e => fileIO.resolveRelativePath(importedFile, e)).sort();
                if (JSON.stringify(importedFiles) !== JSON.stringify(relativeImportedPaths)) {
                    await TypeScriptUtils.loadImportedFiles(monaco, relativeImportedPaths, isReload);
                }
            }
        }

        for (const importedFile of importedFiles) {
            const importedFilePath = fileIO.getWorkspacePath(fileIO.resolveFilePath(importedFile));
            if (editorParameters.resourcePath === importedFilePath) {
                continue;
            } else if (TypeScriptUtils.#IMPORTED_FILES.has(importedFilePath)) {
                continue;
            }
            try {
                const importedFileMetadata = await fileIO.loadText(importedFilePath);
                let uriPath = importedFileMetadata.filePath;
                if (TypeScriptUtils.isGlobalImport(importedFile)) {
                    monaco.typescript.typescriptDefaults.addExtraLib(
                        importedFileMetadata.sourceCode,
                        `file:///node_modules/@types/${importedFile.substring(0, importedFile.indexOf('.ts'))}.d.ts`
                    );
                }

                const uri = new monaco.Uri().with({ path: uriPath });
                if (isReload) {
                    const model = monaco.editor.getModel(uri);
                    if (model) {
                        model.setValue(importedFileMetadata.sourceCode);
                    } else {
                        createModel(importedFileMetadata.sourceCode, uri);
                    }
                } else {
                    createModel(importedFileMetadata.sourceCode, uri);
                }
                TypeScriptUtils.#IMPORTED_FILES.add(importedFilePath);
                await relativeImports(importedFile, importedFileMetadata);
            } catch (e) {
                Utils.logErrorMessage(e);
            }
        }
        DirigibleEditor.sourceBeingChangedProgramatically = false;
    }

    static async loadDTS(monaco) {
        const res = await fetch('/services/js/all-dts');
        const allDts = await res.json();
        for (const dts of allDts) {
            monaco.typescript.javascriptDefaults.addExtraLib(dts.content, dts.filePath);
            monaco.typescript.typescriptDefaults.addExtraLib(dts.content, dts.filePath);
        }

        const cachedDts = window.sessionStorage.getItem('dtsContent');
        if (cachedDts) {
            monaco.typescript.javascriptDefaults.addExtraLib(cachedDts, "");
            monaco.typescript.typescriptDefaults.addExtraLib(cachedDts, "");
        } else {
            const xhrModules = new XMLHttpRequest();
            xhrModules.open('GET', '/services/js/editor-monaco-extensions/api/dts.js');
            xhrModules.setRequestHeader('X-CSRF-Token', 'Fetch');
            xhrModules.onload = function (xhrModules) {
                // @ts-ignore
                const dtsContent = xhrModules.target.responseText;
                monaco.typescript.javascriptDefaults.addExtraLib(dtsContent, "");
                monaco.typescript.typescriptDefaults.addExtraLib(dtsContent, "");
                window.sessionStorage.setItem('dtsContent', dtsContent);
            };
            xhrModules.onerror = function (error) {
                console.error('Error loading DTS', error);
                statusBarHub.showError('Error loading DTS');
            };
            xhrModules.send();
        }
    }
}

