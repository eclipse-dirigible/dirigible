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
const importView = angular.module('import', ['blimpKit', 'platformView', 'WorkspaceService', 'TransportService', 'angularFileUpload']);
importView.constant('StatusBar', new StatusBarHub());
importView.constant('Workspace', new WorkspaceHub());
importView.constant('Repository', new RepositoryHub());
importView.controller('ImportViewController', ($scope, $window, ViewParameters, WorkspaceService, TransportService, FileUploader, StatusBar, Workspace, Repository) => {
    const projectImportUrl = TransportService.getProjectImportUrl();
    const fileImportUrl = TransportService.getFileImportUrl();
    const zipImportUrl = TransportService.getZipImportUrl();
    $scope.selectedWorkspace = WorkspaceService.getCurrentWorkspace();
    $scope.workspaceNames = [];
    $scope.projectsViewId = undefined;
    $scope.inDialog = false;
    $scope.importRepository = false;
    $scope.inputAccept = '.zip';
    $scope.dropAreaTitle = 'Import Projects';
    $scope.dropAreaSubtitle = 'Drop zip file(s) here, or use the "+" button.';
    $scope.dropAreaMore = '';
    $scope.uploadPath = '';
    $scope.queueLength = 100;
    $scope.uploader = new FileUploader({
        url: projectImportUrl
    });
    $scope.importProjectDialog = false;

    $scope.initImport = () => {
        const params = ViewParameters.get();
        if (params.workspace) $scope.selectedWorkspace = params.workspace;
        if (params.container === 'window') {
            $scope.inDialog = true;
            $scope.importProjectDialog = params.importType === 'project';
            if (!$scope.importProjectDialog) {
                if (params.importRepository) {
                    $scope.importRepository = true;
                    $scope.queueLength = 1;
                    $scope.uploader.url = TransportService.getSnapshotUrl();
                    $scope.dropAreaTitle = 'Import repository from zip';
                    $scope.dropAreaSubtitle = 'Drop snaphot here, or use the "+" button.';
                } else {
                    $scope.uploadPath = params.uploadPath;
                    if (params.importType === 'file') {
                        $scope.inputAccept = '';
                        $scope.importType = params.importType;
                        $scope.dropAreaTitle = 'Import files';
                        $scope.dropAreaSubtitle = 'Drop file(s) here, or use the "+" button.';
                        $scope.dropAreaMore = `Files will be imported in "${params.uploadPath}"`;
                    } else if (params.importType === 'data') {
                        $scope.inputAccept = 'csv';
                        $scope.importType = params.importType;
                        $scope.dropAreaTitle = 'Import data files';
                        $scope.dropAreaSubtitle = 'Drop file(s) here, or use the "+" button.';
                        $scope.dropAreaMore = `Files will be imported in "${params.table}"`;
                    } else if (params.importType === 'sql') {
                        $scope.inputAccept = 'sql';
                        $scope.importType = params.importType;
                        $scope.dropAreaTitle = 'Import SQL files';
                        $scope.dropAreaSubtitle = 'Drop file(s) here, or use the "+" button.';
                        $scope.dropAreaMore = `Files will be imported in "${params.schema}"`;
                    } else {
                        $scope.dropAreaTitle = 'Import files from zip';
                        $scope.dropAreaMore = `Files will be extracted in "${params.uploadPath}"`;
                        let pathSegments = params.uploadPath.split('/');
                        $scope.uploader.url = UriBuilder().path(zipImportUrl.split('/')).path(pathSegments).build();
                        if (pathSegments.length <= 2) $scope.uploader.url += '/%252F';
                    }
                }
                $scope.projectsViewId = params.projectsViewId;
            }
        } else $scope.reloadWorkspaceList();
    }

    $scope.uploader.filters.push({
        name: 'customFilter',
        fn: function (item /*{File|FileLikeObject}*/, _options) {
            let type = item.type.slice(item.type.lastIndexOf('/') + 1);
            if ($scope.importType !== 'file' && $scope.importType !== 'data' && $scope.importType !== 'sql')
                if (type != 'zip' && type != 'x-zip' && type != 'x-zip-compressed') {
                    return false;
                }
            return this.queue.length < $scope.queueLength;
        }
    });

    $scope.uploader.onBeforeUploadItem = (item) => {
        if (!$scope.importRepository) {
            if (!$scope.inDialog || ($scope.inDialog && $scope.importProjectDialog)) {
                item.url = UriBuilder().path(projectImportUrl.split('/')).path($scope.selectedWorkspace).build();
            } else if ($scope.inDialog && $scope.importType === 'file') {
                item.headers = {
                    'Dirigible-Editor': 'Editor'
                };
                item.url = UriBuilder().path(fileImportUrl.split('/')).path($scope.uploadPath.split('/')).path(item.name).build();
            } else if ($scope.inDialog && ($scope.importType === 'data' || $scope.importType === 'sql')) {
                item.headers = { 'Dirigible-Editor': 'Editor' };
                // the data and SQL import endpoints take the file as the request's part, never as a path
                // segment: a file name appended to the path answered 404 (#9122)
                item.url = UriBuilder().path($scope.uploadPath.split('/')).build();
            } else {
                item.url = UriBuilder().path(zipImportUrl.split('/')).path($scope.uploadPath.split('/')).build();
            }
        }
        // The IDE is English only (#8793), as every $http request of it (baseHttpInterceptor, #9121)
        item.headers['Accept-Language'] = 'en-US';
    };

    /**
     * Why an upload failed, for the developer to start from: the server's sentence when it sent one - a
     * refused CSV record names the database's reason (#9098, #9122) - else a fixed line with the status.
     */
    const uploadFailure = (response, status) => {
        let body = response;
        if (typeof body === 'string') {
            try {
                body = JSON.parse(body);
            } catch (_) {
                body = null;
            }
        }
        const message = body && typeof body.message === 'string' ? body.message.trim() : '';
        if (message) return message;
        return status > 0 ? `The upload failed (HTTP ${status}).` : 'The upload failed.';
    };

    $scope.uploader.onErrorItem = (item, response, status) => {
        item.errorText = uploadFailure(response, status);
        StatusBar.showError(`Failed to import ${item.file.name}: ${item.errorText}`);
    };

    $scope.uploader.onCompleteAll = () => {
        // nothing to publish when every upload failed
        if (!$scope.uploader.queue.some((item) => item.isSuccess)) return;
        if ($scope.importRepository) {
            Repository.announceRepositoryModified();
        } else if ($scope.inDialog && !$scope.importProjectDialog) {
            // Temporary, publishes all files in the import directory, not just imported ones
            Workspace.announceWorkspaceChanged({
                workspace: $scope.selectedWorkspace,
                params: {
                    projectsViewId: $scope.projectsViewId,
                    publish: { path: $scope.uploadPath }
                }
            });
        } else {
            Workspace.announceWorkspaceChanged({ workspace: $scope.selectedWorkspace, params: { publish: { workspace: true } } });
        }
    };

    $scope.isSelectedWorkspace = (name) => $scope.selectedWorkspace === name;

    $scope.isUploadEnabled = () => {
        if ($scope.uploader.getNotUploadedItems().length) return false;
        return true;
    };

    $scope.addFiles = () => {
        $window.document.getElementById('input').click();
    };

    $scope.switchWorkspace = (workspace) => {
        if ($scope.selectedWorkspace !== workspace) {
            $scope.selectedWorkspace = workspace;
        }
    };

    $scope.reloadWorkspaceList = () => {
        WorkspaceService.listWorkspaceNames().then((response) => {
            $scope.$evalAsync(() => {
                $scope.workspaceNames = response.data;
                if (!$scope.workspaceNames.includes($scope.selectedWorkspace))
                    $scope.selectedWorkspace = 'workspace'; // Default
            });
        }, (response) => {
            console.error(response);
            StatusBar.showError('Unable to load workspace list');
        });
    };

    const workspaceCreatedListener = Workspace.onWorkspaceCreated($scope.reloadWorkspaceList);
    const workspaceDeletedListener = Workspace.onWorkspaceDeleted($scope.reloadWorkspaceList);

    // Initialization
    $scope.initImport();

    $scope.$on('$destroy', () => {
        Workspace.removeMessageListener(workspaceCreatedListener);
        Workspace.removeMessageListener(workspaceDeletedListener);
    });
});