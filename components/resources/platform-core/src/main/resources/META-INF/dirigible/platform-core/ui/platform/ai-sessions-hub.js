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

/**
 * @typedef {object} AiSession
 * @property {string} workspace
 * @property {string} project
 * @property {string} path
 * @property {'workbench'|'intent-editor'} surface
 * @property {'working'|'waiting'|'idle'} state
 * @property {string[]} requests - Only user messages already loaded in this window.
 */
class AiSessionsHub extends MessageHubApi {
    /**
     * @param {() => AiSession|null} readSession
     * @param {() => void} activate
     * @returns {{update: () => void, dispose: () => void}}
     */
    track(readSession, activate) {
        const id = crypto.getRandomValues(new Uint32Array(4)).join('-');
        let disposed = false;
        const update = () => {
            if (!disposed) this.postMessage({ topic: 'ai.sessions.update', data: { id: id, session: readSession() } });
        };
        const listener = this.addMessageListener({ topic: 'ai.sessions.request', handler: update });
        const activationListener = this.addMessageListener({
            topic: 'ai.sessions.activate',
            handler: (data) => {
                if (data && data.id === id) activate();
            }
        });
        const onPageHide = (event) => {
            if (!event.persisted) dispose();
        };
        const dispose = () => {
            if (disposed) return;
            disposed = true;
            this.removeMessageListener(listener);
            this.removeMessageListener(activationListener);
            window.removeEventListener('pagehide', onPageHide);
            this.postMessage({ topic: 'ai.sessions.update', data: { id: id, session: null } });
        };
        window.addEventListener('pagehide', onPageHide);
        update();
        return { update: update, dispose: dispose };
    }

    /** @param {string} id */
    activate(id) {
        this.postMessage({ topic: 'ai.sessions.activate', data: { id: id } });
    }

    /**
     * Discover loaded peers, including peers created before this view, without restoring history.
     * @param {(sessions: (AiSession & {id: string})[]) => void} onChange
     * @returns {() => void}
     */
    observe(onChange) {
        const sessions = new Map();
        const notify = () => onChange(Array.from(sessions, ([id, entry]) => ({ id: id, ...entry.session })));
        const listener = this.addMessageListener({
            topic: 'ai.sessions.update',
            handler: (data) => {
                if (!data || typeof data.id !== 'string') {
                    console.error('AiSessionsHub: missing session instance id');
                    return;
                }
                if (data.session === null) {
                    sessions.delete(data.id);
                } else {
                    const session = data.session;
                    if (!session || !['workspace', 'project', 'path'].every((key) => typeof session[key] === 'string') ||
                        !['workbench', 'intent-editor'].includes(session.surface) ||
                        !['working', 'waiting', 'idle'].includes(session.state) ||
                        !Array.isArray(session.requests) || !session.requests.every((request) => typeof request === 'string')) {
                        console.error('AiSessionsHub: invalid session snapshot');
                        return;
                    }
                    sessions.set(data.id, { session: session, seen: Date.now() });
                }
                notify();
            }
        });
        // An iframe can disappear without delivering its final message. Only responsive peers stay listed.
        const refresh = () => {
            for (const [id, entry] of sessions) {
                if (Date.now() - entry.seen > 15000) sessions.delete(id);
            }
            notify();
            this.triggerEvent('ai.sessions.request');
        };
        const timer = window.setInterval(refresh, 5000);
        let disposed = false;
        const onPageHide = (event) => {
            if (!event.persisted) dispose();
        };
        const dispose = () => {
            if (disposed) return;
            disposed = true;
            window.clearInterval(timer);
            window.removeEventListener('pagehide', onPageHide);
            this.removeMessageListener(listener);
        };
        window.addEventListener('pagehide', onPageHide);
        refresh();
        return dispose;
    }
}
