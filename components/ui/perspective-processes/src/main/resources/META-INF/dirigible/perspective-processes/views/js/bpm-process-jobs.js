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
const ideBpmProcessJobsView = angular.module('ide-bpm-process-jobs', ['platformView', 'blimpKit']);
ideBpmProcessJobsView.constant('Dialogs', new DialogHub());
ideBpmProcessJobsView.controller('IDEBpmProcessJobsViewController', ($scope, $http, Dialogs) => {
    $scope.jobsList = [];

    $scope.reload = () => {
        // console.log("Reloading data for current process instance id: " + $scope.currentProcessInstanceId)
        $scope.fetchData($scope.currentProcessInstanceId);
    };

    $scope.fetchData = (processInstanceId) => {
        if (!processInstanceId) return;
        $http.get('/services/bpm/bpm-processes/instance/' + processInstanceId + '/jobs', { params: { 'limit': 100 } })
            .then((response) => {
                $scope.jobsList = response.data;
            }, (error) => {
                console.error(error);
            });
    };

    // Acts on this one failed step; the instances view's Retry repeats all of them.
    $scope.act = (action, job) => {
        $http.post('/services/bpm/bpm-processes/instance/' + $scope.currentProcessInstanceId, { action: action, jobId: job.id })
            .then($scope.reload, (error) => {
                console.error(error);
                Dialogs.showAlert({
                    title: 'Action failed',
                    message: error.data?.message ?? `${action} operation failed.`,
                    type: AlertTypes.Error,
                });
                $scope.reload();
            });
    };

    $scope.getRelativeTime = (dateTimeString) => {
        return formatRelativeTime(new Date(dateTimeString));
    };

    $scope.openDialog = (job) => {
        Dialogs.showWindow({
            id: 'bpm-process-jobs-details',
            params: {
                job: job,
            },
            closeButton: true,
        });
    };

    const onSelected = (data) => {
        selectionKnown = true;
        if (data.deselect) {
            $scope.$evalAsync(() => {
                $scope.jobsList.length = 0;
                $scope.currentProcessInstanceId = null;
            });
        } else {
            $scope.currentProcessInstanceId = data.instance;
            $scope.fetchData(data.instance);
        }
    };
    // a finished instance has no jobs; the previous selection's must not stay on show
    const onHistoricSelected = () => {
        selectionKnown = true;
        $scope.$evalAsync(() => {
            $scope.jobsList.length = 0;
            $scope.currentProcessInstanceId = null;
        });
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
});
