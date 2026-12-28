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
 * Intent diagrams - the read-only mxGraph rendering of a parsed intent model.
 *
 * Framework-free on purpose: it takes a parsed model (the `/services/ide/intent/parse` response)
 * and a host element, and owns nothing else. The AngularJS Intent Editor and the Harmonia Builder
 * shell both render the same diagrams through it - the editor by relative path, the shell by the
 * absolute `/services/web/editor-intent/js/intent-diagrams.js` URL (the established shared-runtime
 * pattern).
 *
 * Requires mxGraph (`mxClient.js`) to be loaded; `render` is a no-op without it. The host is
 * expected to carry the `.intent-diagram*` styles - both consumers define them.
 *
 *   IntentDiagrams.render(model, hostElement);   // teardown + entities ER + a flowchart per
 *                                                // process + the Glue & Outputs section
 *   IntentDiagrams.dispose(hostElement);         // explicit teardown (destroy the live graphs)
 *   IntentDiagrams.graphsOf(hostElement);        // the live graphs, in section order (read-only:
 *                                                // what a browser test inspects the drawn flow by)
 */
window.IntentDiagrams = (() => {

    // ----- Diagram palette -----------------------------------------------------
    // The diagram is drawn with mxGraph (the same engine the EDM and BPMN modelers use), so it inherits
    // their robust rendering instead of Mermaid's brittle theming. Colours are fixed brand tones that
    // read equally well on the light and dark themes - solid fills with white labels on a transparent
    // canvas, exactly like the schema/entity modelers - so the diagram looks identical in either theme
    // and needs no recolour on a theme switch. Values mirror editor-entity/css/styles.css.
    const COLOR = {
        entity: '#3584e4',   // blue   - entities, user tasks
        service: '#26a269',  // green  - service / script tasks
        decision: '#e9a319', // amber  - decision gateways
        terminal: '#708090', // slate  - start / end events
        edge: '#7a8896',     // mid-gray - relations and sequence flows, visible on both themes
        output: '#9141ac',   // purple - authoring outputs (forms, reports)
        glue: '#c64600',     // rust   - declarative glue (notifications, schedules, integrations, inbound, outbound, rollups, register lookups, create-froms)
        label: '#ffffff'     // white  - on-shape text
    };

    // SAP-icon glyphs that badge each non-entity artifact in the "Glue & Outputs" diagram, so forms,
    // reports and the event-driven glue are recognizable at a glance. These are the platform's icon
    // font; the diagram renders HTML labels, so an <i class="sap-icon--..."> draws the glyph and
    // inherits the label colour - monochrome and theme-consistent, not decorative emoji. The font
    // comes from platform-core's fonts.css, which every consumer must load.
    const ICON = {
        form: 'sap-icon--form',
        report: 'sap-icon--bar-chart',
        notification: 'sap-icon--email',
        schedule: 'sap-icon--date-time',
        integration: 'sap-icon--chain-link',
        inbound: 'sap-icon--inbox',
        fileImport: 'sap-icon--upload',
        capture: 'sap-icon--camera',
        outbound: 'sap-icon--outbox',
        rollup: 'sap-icon--sum',
        resolve: 'sap-icon--search',
        generate: 'sap-icon--create-form'
    };

    const escapeHtml = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

    // The live mxGraph instances per host element, destroyed before each re-render. Keyed off the
    // host (rather than a module-level array) so several hosts can render independently.
    const live = new Map();

    const dispose = (host) => {
        const graphs = live.get(host);
        if (graphs) {
            while (graphs.length) graphs.pop().destroy();
            live.delete(host);
        }
        if (host) host.innerHTML = '';
    };

    // A read-only graph wired into a freshly created, titled container appended to the diagram host.
    const sectionFactory = (host, graphs) => (title) => {
        const heading = document.createElement('h4');
        heading.className = 'intent-section-title';
        heading.textContent = title;
        host.appendChild(heading);
        const container = document.createElement('div');
        container.className = 'intent-diagram';
        host.appendChild(container);

        const graph = new mxGraph(container);
        graph.setHtmlLabels(true);
        graph.setEnabled(false);            // read-only: no selection, editing or connecting
        graph.setTooltips(false);
        graph.setPanning(false);
        graph.setCellsLocked(true);
        graph.border = 16;
        graph.keepEdgesInBackground = true;
        graphs.push(graph);
        return graph;
    };

    const nodeStyle = (fill) => `rounded=1;whiteSpace=wrap;html=1;fillColor=${fill};strokeColor=${fill};fontColor=${COLOR.label};verticalAlign=top;spacingTop=2;arcSize=8;`;
    const shapeStyle = (shape, fill) => `shape=${shape};whiteSpace=wrap;html=1;fillColor=${fill};strokeColor=${fill};fontColor=${COLOR.label};`;
    const edgeStyle = (dashed) => `edgeStyle=orthogonalEdgeStyle;rounded=1;html=1;strokeColor=${COLOR.edge};fontColor=${COLOR.edge};endArrow=open;${dashed ? 'dashed=1;' : ''}`;

    // Bring the laid-out graph into view: layouts place cells at arbitrary (often negative)
    // coordinates, so translate the view to seat the content's top-left at the border (otherwise
    // cells fall off the left/top edge and get clipped), then size the container to the content
    // height so it shows at natural size and the pane scrolls.
    const fitIntoView = (graph, container) => {
        const cells = graph.getChildCells(graph.getDefaultParent(), true, true);
        const bbox = graph.getBoundingBoxFromGeometry(cells, true);
        if (!bbox) return;
        graph.view.setTranslate(graph.border - bbox.x, graph.border - bbox.y);
        container.style.height = `${Math.ceil(bbox.height) + 2 * graph.border}px`;
        container.scrollLeft = 0;
        container.scrollTop = 0;
    };

    // Entity card: a blue panel whose HTML label is the entity name over its field list (PK marked).
    const entityLabel = (entity) => {
        const fields = (entity.fields || []).filter(f => f && f.name);
        const rows = fields.map((f) => {
            const type = escapeHtml(f.type || 'string');
            const pk = f.primaryKey ? ' <strong>PK</strong>' : '';
            return `<div style="opacity:.92">${escapeHtml(f.name)} : ${type}${pk}</div>`;
        }).join('');
        return `<div style="font-weight:bold;border-bottom:1px solid rgba(255,255,255,.5);padding-bottom:2px;margin-bottom:2px">${escapeHtml(entity.name)}</div>`
            + `<div style="font-size:11px;text-align:left">${rows}</div>`;
    };

    const renderEntities = (model, newSection) => {
        const entities = model.entities.filter(e => e && e.name);
        if (!entities.length) return;
        const graph = newSection('Entities');
        const container = graph.container;
        const parent = graph.getDefaultParent();
        graph.getModel().beginUpdate();
        try {
            const byName = {};
            for (const entity of entities) {
                const height = 30 + 18 * (entity.fields || []).filter(f => f && f.name).length;
                byName[entity.name] = graph.insertVertex(parent, null, entityLabel(entity), 0, 0, 200, Math.max(height, 48), nodeStyle(COLOR.entity));
            }
            for (const entity of entities) {
                for (const relation of (entity.relations || [])) {
                    if (!relation || !relation.to || !byName[relation.to]) continue;
                    // A required relation is drawn solid, an optional one dashed.
                    graph.insertEdge(parent, null, relation.name || '', byName[entity.name], byName[relation.to], edgeStyle(!relation.required));
                }
            }
            // Hierarchical (left-to-right), the same layout the processes use: it assigns layers so
            // the entity cards never overlap - unlike the organic layout, which collapsed every card
            // onto the same spot because they all start at the origin.
            const layout = new mxHierarchicalLayout(graph, mxConstants.DIRECTION_WEST);
            layout.intraCellSpacing = 40;
            layout.interRankCellSpacing = 80;
            layout.execute(parent);
        } finally {
            graph.getModel().endUpdate();
        }
        fitIntoView(graph, container);
    };

    // Mirrors BpmnIntentGenerator: a linear chain through the declared steps; a decision emits a
    // labelled conditioned edge to `then` and routes its default edge to `else` (falling back to the
    // next step in the chain); `end`-kind steps collapse into the single end node.
    const renderProcess = (process, newSection) => {
        const steps = (process.steps || []).filter(s => s && s.name);
        const graph = newSection('Process: ' + process.name);
        const container = graph.container;
        const parent = graph.getDefaultParent();
        graph.getModel().beginUpdate();
        try {
            const start = graph.insertVertex(parent, null, 'start', 0, 0, 60, 40, shapeStyle('ellipse', COLOR.terminal));
            const end = graph.insertVertex(parent, null, 'end', 0, 0, 60, 40, shapeStyle('ellipse', COLOR.terminal));
            const byName = {};
            for (const step of steps) {
                if (String(step.kind).toLowerCase() === 'end') { byName[step.name] = end; continue; }
                if (step.kind === 'decision') byName[step.name] = graph.insertVertex(parent, null, step.name, 0, 0, 120, 70, shapeStyle('rhombus', COLOR.decision));
                else if (step.kind === 'serviceTask' || step.kind === 'script') byName[step.name] = graph.insertVertex(parent, null, step.name, 0, 0, 140, 44, nodeStyle(COLOR.service));
                // A wait parks the process on an entity event (a message catch event in the BPMN) - an
                // ellipse like the terminals, but glue-rust so the event-driven resume stands out.
                else if (step.kind === 'wait') byName[step.name] = graph.insertVertex(parent, null, step.name, 0, 0, 130, 44, shapeStyle('ellipse', COLOR.glue));
                // A parallel fork is a gateway (diamond) that fans to its branches and joins before `next`.
                else if (step.kind === 'parallel') byName[step.name] = graph.insertVertex(parent, null, step.name, 0, 0, 90, 60, shapeStyle('rhombus', COLOR.decision));
                // A forEach runs a chain of steps once per row (a multi-instance subprocess in the BPMN) and
                // is drawn like a fork with that one chain: a gateway in, a join back.
                else if (step.kind === 'forEach') byName[step.name] = graph.insertVertex(parent, null, step.name, 0, 0, 120, 70, shapeStyle('rhombus', COLOR.glue));
                else byName[step.name] = graph.insertVertex(parent, null, step.name, 0, 0, 140, 44, nodeStyle(COLOR.entity));
            }
            // Parallel fork/join (mirrors BpmnIntentGenerator + ProcessParallelSupport): a branch is a
            // CHAIN - everything reachable from the branch step through its own routing, a nested fork
            // included - and the whole branch region is OFF the linear chain. Inside a region a step
            // routes explicitly or, declaring no routing, joins; the literal `join` converges on the
            // enclosing join gateway.
            const isFork = (step) => step.kind === 'parallel' || step.kind === 'forEach';
            const branchesOf = (step) => {
                const args = step.args || {};
                if (step.kind === 'forEach') return args.step ? [args.step] : [];
                return args.branches || [];
            };
            const forks = steps.filter(isFork).map(s => ({
                id: s.name, branches: branchesOf(s), next: (s.args || {}).next, joinId: s.name + 'Join',
                label: s.kind === 'forEach' ? 'each ' + String((s.args || {}).rows || 'row') : ''
            }));
            const joinVertex = {};
            for (const f of forks) {
                joinVertex[f.joinId] = graph.insertVertex(parent, 'join:' + f.joinId, '', 0, 0, 50, 50, shapeStyle('rhombus', COLOR.decision));
            }
            const stepByName = {};
            for (const s of steps) stepByName[s.name] = s;
            const routingTargets = (step, withTimeout = true) => {
                const args = step.args || {};
                const targets = step.kind === 'decision' ? [args['then'], args['else']] : [args['next']];
                for (const timer of withTimeout ? ['timeout', 'expire'] : ['expire']) {
                    const t = args[timer];
                    if (t && typeof t === 'object' && t.then) targets.push(t.then);
                }
                if (Array.isArray(args['endOn'])) {
                    for (const e of args['endOn']) if (e && typeof e === 'object' && e.next) targets.push(e.next);
                }
                if (args['onError']) targets.push(args['onError']);
                return targets.filter(t => t !== undefined && t !== null && String(t) !== '');
            };
            // Step name -> the innermost enclosing join id. A nested fork is claimed by the enclosing
            // branch and the walk resumes at its `next`; its own branches are claimed by its own walk.
            const joinOf = {};
            const branchOf = {};
            for (const f of forks) {
                for (const head of f.branches) {
                    const pending = [head];
                    while (pending.length) {
                        const name = String(pending.shift());
                        const step = stepByName[name];
                        if (!step || joinOf[name]) continue;
                        joinOf[name] = f.joinId;
                        branchOf[name] = String(head);
                        pending.push(...routingTargets(step));
                    }
                }
            }
            // The steps only the chain of a non-cancelling `timeout` reaches (mirrors
            // ProcessParallelSupport.timeoutOnlySteps): the timer leaves its task waiting, so the chain is a
            // second token beside the branch's own and ends at the end event instead of at the join.
            const branchTokenSteps = new Set();
            const tokenPending = forks.flatMap(f => f.branches.map(String));
            while (tokenPending.length) {
                const name = String(tokenPending.shift());
                const step = stepByName[name];
                if (!step || branchTokenSteps.has(name)) continue;
                branchTokenSteps.add(name);
                tokenPending.push(...routingTargets(step, false));
            }
            const timeoutOnly = new Set(Object.keys(joinOf).filter(name => !branchTokenSteps.has(name)));
            const vertexFor = (name, enclosingJoin) => {
                const id = name === undefined || name === null ? '' : String(name);
                if (id === '' || id.toLowerCase() === 'join') return enclosingJoin ? joinVertex[enclosingJoin] : end;
                if (id.toLowerCase() === 'end') return end;
                return byName[id] || end;
            };
            // An edge into a join is held back until every edge is known, then drawn where the BPMN sends
            // it (see drawJoinArrivals); any other edge is drawn at once.
            const joinIdOf = new Map(forks.map(f => [joinVertex[f.joinId], f.joinId]));
            const joinArrivals = [];
            const connect = (label, sourceStep, source, targetName, enclosingJoin, dashed, besideTheBranch = false) => {
                const target = vertexFor(targetName, enclosingJoin);
                const joinId = joinIdOf.get(target);
                if (joinId) {
                    joinArrivals.push({ label, sourceStep, source, joinId, dashed, beside: besideTheBranch || timeoutOnly.has(sourceStep) });
                } else {
                    graph.insertEdge(parent, null, label, source, target, edgeStyle(dashed));
                }
            };

            const chain = [start];
            for (const step of steps) {
                if (joinOf[step.name]) continue; // a branch region is off the linear chain
                const v = String(step.kind).toLowerCase() === 'end' ? end : byName[step.name];
                if (chain[chain.length - 1] !== v) chain.push(v);
            }
            if (chain[chain.length - 1] !== end) chain.push(end);

            for (let i = 0; i < chain.length - 1; i++) {
                const source = chain[i];
                let target = chain[i + 1];
                // A parallel fork fans to its branches and joins before `next` - no linear fall-through
                // (the fork/join edges are drawn for every fork below, nested ones included).
                if (forks.some(f => byName[f.id] === source)) continue;
                const decision = steps.find(s => byName[s.name] === source && s.kind === 'decision');
                if (decision) {
                    const args = decision.args || {};
                    if (args['else']) target = vertexFor(args['else']);
                    graph.insertEdge(parent, null, '', source, target, edgeStyle(true));
                    if (args['if'] && args['then']) {
                        graph.insertEdge(parent, null, String(args['if']), source, vertexFor(args['then']), edgeStyle(false));
                    }
                } else {
                    // A non-decision step with an explicit `next` routes to that step (or `end`) instead of
                    // the next in the linear chain - mirrors BpmnIntentGenerator, so e.g. `send: { next: end }`
                    // draws send -> end, not send -> the following declared step.
                    const step = steps.find(s => byName[s.name] === source);
                    const nextArg = step && step.args && step.args['next'];
                    if (nextArg) target = vertexFor(nextArg);
                    graph.insertEdge(parent, null, '', source, target, edgeStyle(false));
                }
            }

            // Every fork fans to its branch chains; its join flows on to `next` (a nested fork with no
            // `next` joins into its own enclosing join).
            for (const f of forks) {
                for (const b of f.branches) {
                    graph.insertEdge(parent, null, f.label, byName[f.id] || start, vertexFor(b), edgeStyle(false));
                }
                connect('', f.id, joinVertex[f.joinId], f.next, joinOf[f.id], false);
            }
            // The routing inside the branch regions - explicit, or into the join.
            for (const name of Object.keys(joinOf)) {
                const step = stepByName[name];
                const source = byName[name];
                // A nested fork's outgoing edge belongs to its join, drawn above.
                if (!step || !source || isFork(step)) continue;
                const join = joinOf[name];
                const args = step.args || {};
                if (step.kind === 'decision') {
                    connect('', name, source, args['else'], join, true);
                    if (args['if'] && args['then']) {
                        connect(String(args['if']), name, source, args['then'], join, false);
                    }
                } else {
                    connect('', name, source, args['next'], join, false);
                }
            }

            // Boundary timers on a user task (timeout: non-cancelling reminder, expire: cancelling
            // date-driven expiry) draw as dashed labelled edges from the task to their `then` branch -
            // mirrors the boundaryEvent + timerEventDefinition BpmnIntentGenerator emits.
            for (const step of steps) {
                if (step.kind !== 'userTask' || !step.args || !byName[step.name]) continue;
                const timeout = step.args['timeout'];
                if (timeout && typeof timeout === 'object' && timeout.then) {
                    connect('timeout ' + String(timeout.after || ''), step.name, byName[step.name], timeout.then, joinOf[step.name], true, true);
                }
                const expire = step.args['expire'];
                if (expire && typeof expire === 'object' && expire.then) {
                    connect('expires ' + String(expire.until || ''), step.name, byName[step.name], expire.then, joinOf[step.name], true);
                }
            }

            // endOn events on a user task (the task is withdrawn when the record event arrives) draw as
            // dashed labelled edges to their `next` - mirrors the interrupting message boundary events
            // BpmnIntentGenerator emits.
            for (const step of steps) {
                if (step.kind !== 'userTask' || !step.args || !Array.isArray(step.args['endOn']) || !byName[step.name]) continue;
                for (const e of step.args['endOn']) {
                    if (!e || typeof e !== 'object' || !e.next) continue;
                    const event = ['onCreate', 'onUpdate', 'onTransition'].find(k => e[k]);
                    const label = 'ended by ' + (event ? event + ' ' + String(e[event]) : 'event') + (e.when ? ' [' + String(e.when) + ']' : '');
                    connect(label, step.name, byName[step.name], e.next, joinOf[step.name], true);
                }
            }

            // onError on a delegate service task draws as a dashed labelled edge to its error route -
            // mirrors the error boundary event BpmnIntentGenerator emits; a declared retry cycle
            // annotates the label so the diagram says how many attempts precede the route.
            for (const step of steps) {
                if (!step.args || !step.args['onError'] || !byName[step.name]) continue;
                const retry = step.args['retry'];
                const label = retry && typeof retry === 'object' && retry.count !== undefined && retry.count !== null
                    ? 'on error (after ' + String(retry.count) + ' retries)' : 'on error';
                connect(label, step.name, byName[step.name], step.args['onError'], joinOf[step.name], true);
            }

            // The edges into the joins, where the BPMN sends them (mirrors
            // BpmnIntentGenerator.convergeOncePerBranch, #9894). A parallel join waits for one token per
            // branch, so a branch with several ways out - a decision rejoining from both arms, an expire,
            // endOn or onError route - meets in an exclusive gateway of its own (`<join>_<branch head>`)
            // that enters the join once. The chain of a non-cancelling timeout is a token beside the
            // branch's (and beside a forEach's row) and ends at the end event.
            const parallelJoins = new Set(forks.filter(f => stepByName[f.id].kind === 'parallel').map(f => f.joinId));
            const forkOfJoin = Object.fromEntries(forks.map(f => [f.joinId, f.id]));
            // The branch of the join's fork a step lies in, climbing out of nested forks.
            const branchTowards = (stepName, joinId) => {
                let current = stepName;
                while (current && joinOf[current] && joinOf[current] !== joinId) current = forkOfJoin[joinOf[current]];
                return current && joinOf[current] === joinId ? branchOf[current] : null;
            };
            const arrivalsByMerge = new Map();
            for (const arrival of joinArrivals) {
                const branch = arrival.beside || !parallelJoins.has(arrival.joinId) ? null : branchTowards(arrival.sourceStep, arrival.joinId);
                const merge = branch === null ? null : arrival.joinId + '_' + branch;
                if (merge === null) {
                    graph.insertEdge(parent, null, arrival.label, arrival.source, arrival.beside ? end : joinVertex[arrival.joinId], edgeStyle(arrival.dashed));
                    continue;
                }
                if (!arrivalsByMerge.has(merge)) arrivalsByMerge.set(merge, []);
                arrivalsByMerge.get(merge).push(arrival);
            }
            for (const [merge, arrivals] of arrivalsByMerge) {
                const join = joinVertex[arrivals[0].joinId];
                if (arrivals.length === 1) {
                    graph.insertEdge(parent, null, arrivals[0].label, arrivals[0].source, join, edgeStyle(arrivals[0].dashed));
                    continue;
                }
                const gateway = graph.insertVertex(parent, 'merge:' + merge, '', 0, 0, 36, 36, shapeStyle('rhombus', COLOR.decision));
                for (const arrival of arrivals) graph.insertEdge(parent, null, arrival.label, arrival.source, gateway, edgeStyle(arrival.dashed));
                graph.insertEdge(parent, null, '', gateway, join, edgeStyle(false));
            }

            // abortOn: a transition into a listed status cancels the whole in-flight process (an
            // interrupting event subprocess in the BPMN). Draw a glue-rust "abort" node with a dashed
            // edge from start (the whole flow is under the abort's watch) to a terminate marker or the
            // optional cleanup step - mirrors the emitted event subprocess.
            const abortOn = process.abortOn;
            if (abortOn && (abortOn.status !== undefined && abortOn.status !== null)) {
                const statuses = Array.isArray(abortOn.status) ? abortOn.status : [abortOn.status];
                const abort = graph.insertVertex(parent, null, 'abort on status ' + statuses.join(', '), 0, 0, 150, 44, shapeStyle('ellipse', COLOR.glue));
                graph.insertEdge(parent, null, 'transitioned', start, abort, edgeStyle(true));
                const then = abortOn.then && String(abortOn.then).toLowerCase() !== 'end' ? abortOn.then : null;
                graph.insertEdge(parent, null, then ? 'cleanup' : 'terminate', abort, then ? vertexFor(then) : end, edgeStyle(true));
            }

            const layout = new mxHierarchicalLayout(graph, mxConstants.DIRECTION_NORTH);
            layout.intraCellSpacing = 30;
            layout.interRankCellSpacing = 60;
            layout.execute(parent);
        } finally {
            graph.getModel().endUpdate();
        }
        fitIntoView(graph, container);
    };

    // The single event a glue binding reacts to, on either axis: an entity lifecycle event
    // ({ kind: 'onCreate'|'onUpdate'|'onDelete', entity: <Entity> }) or a process step event
    // ({ kind: 'onStepReached'|'onStepCompleted', process, step }). Returns null when none is declared.
    const eventOf = (ev) => {
        if (!ev) return null;
        for (const kind of ['onCreate', 'onUpdate', 'onDelete']) {
            if (ev[kind]) return { kind, entity: ev[kind] };
        }
        for (const kind of ['onStepReached', 'onStepCompleted']) {
            const at = ev[kind];
            if (at && at.process && at.step) return { kind, process: at.process, step: at.step };
        }
        return null;
    };
    const eventVerb = (ev) => {
        const event = eventOf(ev);
        if (!event) return '';
        if (event.process) return 'on ' + event.step + (event.kind === 'onStepCompleted' ? ' completed' : ' reached');
        return { onCreate: 'on create', onUpdate: 'on update', onDelete: 'on delete' }[event.kind] || '';
    };

    // The entity a glue binding is about: the one a lifecycle event names, or the trigger entity of the
    // process a step event names - the record that process runs on, which is what the action addresses.
    const eventEntity = (model, ev) => {
        const event = eventOf(ev);
        if (!event) return null;
        if (event.entity) return event.entity;
        const process = (model.processes || []).find(p => p && p.name === event.process);
        const trigger = (process && process.trigger) || {};
        return trigger.onCreate || trigger.onUpdate || trigger.onDelete || null;
    };

    // Where an inbound ingest arrives from: its HTTP path, or its message/file source.
    const inboundDetail = (ingest) => {
        const source = ingest.source || {};
        // A gated, mapped arrival ingests something quite different from the raw payload, so the card
        // says which - the alternative (the payload IS the record) is a different promise entirely.
        const lookups = Object.keys(ingest.map || {}).filter(k => ingest.map[k] && ingest.map[k].lookup).length;
        const mapping = (Object.keys(ingest.accept || {}).length ? ' • accept' : '')
            + (Object.keys(ingest.map || {}).length ? ' • map' : '')
            + (lookups ? ' • ' + lookups + ' lookup' + (lookups > 1 ? 's' : '') : '');
        if (source.queue) return 'queue ' + source.queue + mapping;
        if (source.topic) return 'topic ' + source.topic + mapping;
        if (source.folder) return 'folder ' + source.folder + mapping;
        return 'POST ' + (ingest.path || '') + mapping;
    };

    // Where an outbound departure leaves on, and whether it carries a declared contract.
    const outboundDetail = (departure) => {
        const to = departure.to || {};
        const channel = to.queue ? 'queue ' + to.queue : to.topic ? 'topic ' + to.topic : '?';
        return channel + (Object.keys(departure.payload || {}).length ? ' \u2022 payload' : '');
    };

    // A declared payload is a contract, so the card says so - the alternative (the record as stored)
    // is a different promise entirely and must not look the same on the diagram.
    const integrationDetail = (integration) => {
        const declared = Object.keys(integration.payload || {}).length;
        return (integration.method || 'POST') + ' ' + eventVerb(integration.event) + (declared ? ' • payload' : '');
    };

    // The roll-up's parent entity is the target of its `via` to-one relation on the counted child entity
    // - except when the CHILD is owned by another model, where the parent is named outright (its
    // relations are not in this document to walk).
    const rollupParent = (model, rollup) => {
        if (rollup.model) return rollup.parent || null;
        const child = model.entities.find(e => e && e.name === rollup.entity);
        const relation = child && (child.relations || []).find(r => r && r.name === rollup.via);
        return relation ? relation.to : null;
    };

    // What a register lookup does, in the record's own vocabulary: the moment it runs on and the to-one
    // it fills. The register it reads is not repeated here - it is the dashed edge coming into the card.
    const resolveDetail = (resolve) => eventVerb(resolve.event) + ' \u2022 sets ' + (resolve.set || '?');

    // What a create-from turns into what. The source is normally the entity the card is edged to, so it
    // is named only when it is FOREIGN - then there is no local node to edge to and the detail line is
    // all the reader has (the same shape a cross-model schedule or roll-up card uses).
    const generatesFlow = (generates) => (generates.fromUses ? generates.fromUses + '.' + (generates.from || '?') + ' ' : '')
        + '\u2192 ' + (generates.uses ? generates.uses + '.' : '') + (generates.to || '?');

    // The moment a create-from fires, as it reads on the card. `onTransition` is this construct's own
    // axis - no other glue binds it - so it is spelled out here rather than in the shared `eventVerb`,
    // and it carries its `when` guard: two rules bound to the same transition are told apart by their
    // guards, which is precisely what the picture has to make visible.
    const generatesTrigger = (event) => {
        // `when` may be a LIST of ANDed comparisons (issue #6957) - the card joins them, so "which
        // path fires me" stays readable at a glance.
        const when = Array.isArray(event.when) ? event.when.join(' && ') : event.when;
        const guard = when ? ' ' + when : '';
        if (event.onTransition) return 'on transition' + guard;
        if (event.onCreate) return 'on create' + guard;
        if (event.onPhase) return 'on phase ' + (event.phase || '');
        return eventVerb(event);
    };

    // A create-from's trigger over its CARDINALITY. `once` is the DSL's default - the target's
    // back-reference is checked first, so a redelivery is a no-op - while `append` drops that guard and
    // mints a row per delivery. The badge is the point of drawing these at all: two appending rules on
    // one transition, side by side, is a defect that is obvious in a picture and invisible in YAML.
    // With no event at all the create-from is a button, which has no cardinality to state.
    const generatesDetail = (generates) => {
        const event = generates.event || {};
        const trigger = generatesTrigger(event);
        return [generatesFlow(generates), trigger ? trigger + ' \u2022 ' + (event.mode || 'once') : 'button'];
    };

    // Card label: an icon-badged name over its binding detail (escaped). The detail is optional and may
    // be an array, which renders one line per entry - a card whose binding needs two.
    const cardLabel = (icon, name, detail) =>
        `<div style="font-weight:bold"><i class="${icon}" style="margin-right:6px"></i>${escapeHtml(name)}</div>`
        + (Array.isArray(detail) ? detail : [detail]).filter(Boolean)
            .map((line) => `<div style="font-size:11px;opacity:.9">${escapeHtml(line)}</div>`)
            .join('');

    // One section diagramming the artifacts that hang off the entities - authoring outputs (forms,
    // reports) and the declarative glue (notifications, schedules, integrations, inbound arrivals,
    // outbound departures, roll-ups). Each is an icon card edged to the entity it binds to, so the
    // "express the integration as intent" story is visible alongside the ER and process diagrams.
    const renderGlue = (model, newSection) => {
        const categories = [
            { list: model.forms, icon: ICON.form, color: COLOR.output, entity: f => f.forEntity, detail: () => 'form' },
            { list: model.reports, icon: ICON.report, color: COLOR.output, entity: r => r.source, detail: r => r.widget ? 'report • KPI ' + (r.widget.kind || (r.widget.value ? 'value' : 'count')) : 'report' },
            { list: model.notifications, icon: ICON.notification, color: COLOR.glue, entity: n => eventEntity(model, n.event), detail: n => eventVerb(n.event) + ' → email' },
            { list: model.schedules, icon: ICON.schedule, color: COLOR.glue, entity: s => s.model ? null : s.entity, detail: s => (s.model ? s.model + '.' + s.entity + ' • ' : '') + (s.cron || 'scheduled') },
            { list: model.integrations, icon: ICON.integration, color: COLOR.glue, entity: i => eventEntity(model, i.event), detail: integrationDetail },
            { list: model.inbound, icon: ICON.inbound, color: COLOR.glue, entity: w => w.create, detail: inboundDetail },
            // A file import: the format it reads, and the key a re-upload is refused on.
            { list: model.imports, icon: ICON.fileImport, color: COLOR.glue, entity: i => i.into, detail: i => 'upload ' + (i.format || '?') + ((i.duplicateKey || []).length ? ' • key ' + i.duplicateKey.join('+') : '') },
            // A document capture: a scanned document read into a draft record of the entity it names.
            { list: model.captures, icon: ICON.capture, color: COLOR.glue, entity: c => c.into, detail: c => 'scan \u2192 ' + (c.into || '?') },
            { list: model.outbound, icon: ICON.outbound, color: COLOR.glue, entity: o => eventEntity(model, o.event), detail: outboundDetail },
            // A cross-model child has no node here, so the card anchors to the LOCAL parent it feeds and
            // names the foreign child in its detail line (the same shape a cross-model schedule uses).
            { list: model.rollups, icon: ICON.rollup, color: COLOR.glue, entity: r => r.model ? r.parent : r.entity, detail: r => (r.model ? r.model + '.' + (r.entity || '') + ' ' : '') + '→ ' + (rollupParent(model, r) || '?') + '.' + (r.field || '') },
            // A register lookup reads one entity to fill a relation on another, so it is the one card with
            // two edges: the solid binding edge from the record it runs on, and a dashed `reads` edge from
            // the register - the read direction on the picture rather than only in the detail line.
            { list: model.resolves, icon: ICON.resolve, color: COLOR.glue, entity: r => eventEntity(model, r.event), reads: r => r.from, detail: resolveDetail },
            // A create-from with a FOREIGN source has no local node to hang off, so it anchors to the local
            // target it mints instead (its detail line names the foreign source).
            { list: model.generates, icon: ICON.generate, color: COLOR.glue, entity: g => g.fromUses ? (g.uses ? null : g.to) : g.from, detail: generatesDetail }
        ];

        const items = [];
        for (const category of categories) {
            for (const item of (category.list || [])) {
                if (item && item.name) items.push({ category, item });
            }
        }
        if (!items.length) return;

        const graph = newSection('Glue & Outputs');
        const container = graph.container;
        const parent = graph.getDefaultParent();
        graph.getModel().beginUpdate();
        try {
            // Entity anchor nodes are created on demand so only entities actually referenced appear.
            const anchors = {};
            const anchor = (name) => {
                if (!name) return null;
                if (!anchors[name]) {
                    anchors[name] = graph.insertVertex(parent, null, `<div style="font-weight:bold">${escapeHtml(name)}</div>`, 0, 0, 130, 34, nodeStyle(COLOR.entity));
                }
                return anchors[name];
            };
            for (const { category, item } of items) {
                const card = graph.insertVertex(parent, null, cardLabel(category.icon, item.name, category.detail(item)), 0, 0, 190, 48, nodeStyle(category.color));
                const entity = anchor(category.entity(item));
                if (entity) graph.insertEdge(parent, null, '', entity, card, edgeStyle(false));
                const read = category.reads ? anchor(category.reads(item)) : null;
                if (read) graph.insertEdge(parent, null, 'reads', read, card, edgeStyle(true));
            }
            const layout = new mxHierarchicalLayout(graph, mxConstants.DIRECTION_WEST);
            layout.intraCellSpacing = 30;
            layout.interRankCellSpacing = 80;
            layout.execute(parent);
        } finally {
            graph.getModel().endUpdate();
        }
        fitIntoView(graph, container);
    };

    /**
     * Fill every collection the renderers walk, so a partial model (or one whose empty collections
     * were omitted) renders instead of throwing.
     */
    const normalize = (model) => {
        model = model || {};
        for (const key of ['entities', 'processes', 'forms', 'reports', 'permissions', 'seeds',
            'notifications', 'schedules', 'integrations', 'inbound', 'imports', 'captures', 'outbound', 'rollups', 'resolves', 'generates']) {
            model[key] = model[key] || [];
        }
        return model;
    };

    /**
     * Render the whole intent as diagrams into `host`, replacing whatever was there before.
     * A model with nothing to diagram leaves an explanatory placeholder.
     */
    const render = (model, host) => {
        if (!host || typeof mxGraph === 'undefined') return;
        dispose(host);
        const graphs = [];
        live.set(host, graphs);
        const newSection = sectionFactory(host, graphs);
        const normalized = normalize(model);
        renderEntities(normalized, newSection);
        for (const process of normalized.processes) {
            if (process && process.name) renderProcess(process, newSection);
        }
        renderGlue(normalized, newSection);
        if (!graphs.length) {
            live.delete(host);
            const empty = document.createElement('div');
            empty.className = 'intent-diagram-empty';
            empty.textContent = 'Nothing to diagram yet - declare entities, processes or glue.';
            host.appendChild(empty);
        }
    };

    const graphsOf = (host) => (live.get(host) || []).slice();

    return { render, dispose, normalize, graphsOf };
})();
