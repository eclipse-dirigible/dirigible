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
const tasksView = angular.module('tasks', ['platformView', 'blimpKit']);
tasksView.constant('Notifications', new NotificationHub());
tasksView.constant('Dialogs', new DialogHub());
tasksView.controller('TasksController', ($scope, $http, $window, Dialogs, Notifications) => {
    const dateTimeUtil = new DateTimeUtil();
    $scope.state = {
        loadingGroups: false,
        loadingAssignee: false,
        loadingAll: false,
        busyText: 'Loading...',
    };
    $scope.tasksList = [];
    $scope.tasksListAssignee = [];
    $scope.tasksListAll = [];
    $scope.currentProcessInstanceId;
    $scope.selectedClaimTask = null;
    $scope.selectedUnclaimTask = null;

    $scope.currentFetchDataTask = null;

    $scope.reload = () => {
        // console.log("Reloading user tasks for current process instance id: " + $scope.currentProcessInstanceId)
        $scope.fetchData($scope.currentProcessInstanceId);
    };

    // The three requests of one load fail together: one alert for the outage, every error in the console.
    let loadErrorShown = false;
    const reportLoadError = (error) => {
        console.error(error);
        if (loadErrorShown) return;
        loadErrorShown = true;
        Dialogs.showAlert({
            title: 'Tasks load failed',
            message: 'Could not load the tasks of the instance. See console for more information.',
            type: AlertTypes.Error,
            preformatted: false,
        });
    };

    $scope.fetchData = (processInstanceId) => {
        loadErrorShown = false;
        $http.get('/services/bpm/bpm-processes/instance/' + processInstanceId + '/tasks?type=groups', { params: { 'limit': 100 } })
            .then((response) => {
                $scope.tasksList = response.data;
            }, reportLoadError).finally(() => {
                $scope.state.loadingGroups = false;
            });

        $http.get('/services/bpm/bpm-processes/instance/' + processInstanceId + '/tasks?type=assignee', { params: { 'limit': 100 } })
            .then((response) => {
                $scope.tasksListAssignee = response.data;
            }, reportLoadError).finally(() => {
                $scope.state.loadingAssignee = false;
            });

        // Every task of the instance, whoever holds it - an operator needs the instance's open tasks,
        // not only their own candidate/assigned ones (type=all, dirigible #8076).
        $http.get('/services/bpm/bpm-processes/instance/' + processInstanceId + '/tasks?type=all', { params: { 'limit': 100 } })
            .then((response) => {
                $scope.tasksListAll = response.data;
            }, reportLoadError).finally(() => {
                $scope.state.loadingAll = false;
            });
    };

    $scope.formatTime = (isoDate) => {
        return dateTimeUtil.format(isoDate, "YYYY-MM-DD HH:mm:ss");
    };

    const clearTasks = () => {
        $scope.tasksList.length = 0;
        $scope.tasksListAssignee.length = 0;
        $scope.tasksListAll.length = 0;
        $scope.currentProcessInstanceId = null;
        $scope.selectedClaimTask = null;
        $scope.selectedUnclaimTask = null;
    };

    // The selection made in either list is the current one. A running instance shows its open tasks;
    // a finished one has none, and a deselection leaves nothing to show.
    const onSelected = (data) => {
            selectionKnown = true;
            $scope.$evalAsync(() => {
                if (data.deselect) {
                    clearTasks();
                } else {
                    $scope.state.loadingGroups = true;
                    $scope.state.loadingAssignee = true;
                    $scope.state.loadingAll = true;
                    $scope.currentProcessInstanceId = data.instance;
                    $scope.fetchData(data.instance);
                }
            });
    };
    const onHistoricSelected = () => {
        selectionKnown = true;
        $scope.$evalAsync(clearTasks);
    };
    Dialogs.addMessageListener({ topic: 'bpm.instance.selected', handler: onSelected });
    Dialogs.addMessageListener({ topic: 'bpm.historic.instance.selected', handler: onHistoricSelected });

    // The answer to the request above, addressed to whoever asks: it only matters to a view that has
    // not been told a selection yet, so a view already holding one (a task picked, a value being
    // edited) ignores it and is never reset by another view's load.
    let selectionKnown = false;
    Dialogs.addMessageListener({
        topic: 'bpm.instance.current-selection',
        handler: (current) => {
            if (selectionKnown) return;
            (current.topic === 'bpm.historic.instance.selected' ? onHistoricSelected : onSelected)(current.data);
        }
    });

    // A view opened after the selection was made (closed and shown again, restored late) missed the
    // message that carried it: ask the lists, which own the selection, to say it again.
    Dialogs.triggerEvent('bpm.instance.get-selection');

    $scope.selectionClaimChanged = (variable) => {
        if (variable) $scope.selectedClaimTask = variable;
    };

    $scope.selectionUnclaimChanged = (variable) => {
        if (variable) $scope.selectedUnclaimTask = variable;
    };

    $scope.openForm = (url) => {
        $window.open(url, '_blank');
    };

    $scope.claimTask = () => {
        $scope.executeAction($scope.selectedClaimTask.id, { 'action': 'CLAIM' }, true, () => { $scope.selectedClaimTask = null });
    };

    $scope.unclaimTask = () => {
        $scope.executeAction($scope.selectedUnclaimTask.id, { 'action': 'UNCLAIM' }, false, () => { $scope.selectedUnclaimTask = null });
    };

    $scope.executeAction = (taskId, requestBody, claimed, clearCallback) => {
        const apiUrl = '/services/bpm/bpm-processes/tasks/' + taskId;

        $http({
            method: 'POST',
            url: apiUrl,
            data: requestBody,
            headers: { 'Content-Type': 'application/json' }
        }).then(() => {
            Notifications.show({
                title: 'Action confirmation',
                description: `Task ${claimed ? 'claimed' : 'unclaimed'} successfully!`,
                type: 'positive'
            });
            $scope.reload();
            clearCallback();
        }).catch((error) => {
            console.error('Error making POST request:', error);
            Dialogs.showAlert({
                title: 'Action failed',
                message: `Failed to ${claimed ? 'claim' : 'unclaim'} task ${error.message}`,
                type: AlertTypes.Error,
                preformatted: false,
            });
        });
    };
});