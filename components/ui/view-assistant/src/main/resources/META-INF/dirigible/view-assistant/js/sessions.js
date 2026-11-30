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
const sessionsView = angular.module('aiSessions', ['blimpKit', 'platformView']);
sessionsView.controller('AiSessionsController', ($scope) => {
    const sessionsHub = new AiSessionsHub();
    $scope.sessions = [];
    $scope.query = '';
    $scope.inProgressOnly = false;

    const dispose = sessionsHub.observe((sessions) => {
        $scope.$evalAsync(() => { $scope.sessions = sessions; });
    });
    $scope.$on('$destroy', dispose);

    $scope.matches = (session) => {
        if ($scope.inProgressOnly && session.state === 'idle') return false;
        const query = $scope.query.trim().toLowerCase();
        return [session.workspace, session.project, session.path, ...session.requests]
            .some((text) => text.toLowerCase().includes(query));
    };

    $scope.open = (session) => sessionsHub.activate(session.id);
});
