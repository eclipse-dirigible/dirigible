/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 * SPDX-License-Identifier: EPL-2.0
 *
 * The Monitoring shell's read layer: one thin wrapper per platform endpoint the shell reads, so the
 * pages never spell out a URL. Every call goes through the shared fetch client with `{ baseUrl: '' }`
 * - the URLs here are absolute platform paths, so nothing must be prepended.
 *
 * The endpoints are role-gated to ADMINISTRATOR / DEVELOPER / OPERATOR; the shell itself is gated the
 * same way (monitoring.access), so a user who reaches a page may call what it reads.
 */
window.MonitoringOps = (() => {
  const ABSOLUTE = { baseUrl: '' };
  const get = (url) => App.services.api.get(url, ABSOLUTE);

  // A generated process names the i18n key of its name (`processDefinitionNameKey`, #8788), in the
  // catalog of the module that declared it - which this shell cannot know in advance, as it lists the
  // processes of every module. So the catalogs a listing's keys name are loaded on arrival; the names
  // already rendered re-evaluate when they land.
  const withProcessNameCatalogs = (instances) => {
    if (window.AppI18nAddNamespacesOf) AppI18nAddNamespacesOf((instances || []).map((instance) => instance.processDefinitionNameKey));
    return instances;
  };

  return {
    /**
     * The build this instance runs: { productName, productVersion, productCommitId,
     * productRepository, productType, instanceName, repositoryProvider, databaseProvider, engines }.
     * The same payload the Workbench's About window reads.
     */
    version: () => get('/services/core/version'),

    /** Platform health: { status, currentStatus, jobs: { statuses: { <synchronizer>: <state> } } }. */
    health: () => get('/services/core/healthcheck'),

    /** Readiness: { status, acceptingTraffic, pendingArtefacts, failedArtefacts, since }. */
    readiness: () => get('/services/core/readiness'),

    /** Every synchronized artefact: [{ location, name, type, phase, status, error, running }]. */
    artefacts: () => get('/services/core/artefacts'),

    /** The scheduled jobs with their last execution outcome. */
    jobs: () => get('/services/jobs'),

    /** The scheduled job's execution log. A job name is a base name - it never carries a path. */
    jobLogs: (name) => get('/services/jobs/logs/' + encodeURIComponent(name)),

    /** The parameters a job declares, asked for before triggering it. */
    jobParameters: (name) => get('/services/jobs/parameters/' + encodeURIComponent(name)),

    /** Resume a disabled job's schedule. */
    enableJob: (name) => App.services.api.post('/services/jobs/enable/' + encodeURIComponent(name), undefined, ABSOLUTE),

    /** Suspend a job's schedule; it stays deployed. */
    disableJob: (name) => App.services.api.post('/services/jobs/disable/' + encodeURIComponent(name), undefined, ABSOLUTE),

    /** Run a job now with the given [{ name, value }] parameters. */
    triggerJob: (name, parameters) =>
      App.services.api.post('/services/jobs/trigger/' + encodeURIComponent(name), parameters, ABSOLUTE),

    /** Active process instances. */
    processInstances: () => get('/services/bpm/bpm-processes/instances').then(withProcessNameCatalogs),

    /** Completed process instances. */
    historicProcessInstances: () => get('/services/bpm/bpm-processes/historic-instances').then(withProcessNameCatalogs),

    /**
     * A process instance's name as the pages show it: its definition's name in the user's language
     * when the process declares a catalog, otherwise the BPMN name (a hand-written process), falling
     * back to the definition key. The one rule for the list, the detail title, the search box and the
     * overview's incidents.
     */
    processName: (instance) => {
      const name = instance.processDefinitionName || instance.processDefinitionKey || '';
      return T(instance.processDefinitionNameKey, name);
    },

    /** What the engine records: { historyLevel } - 'none' means completed instances leave no trace. */
    processEngine: () => get('/services/bpm/bpm-processes/engine'),

    /** The dead-letter jobs of one process instance - a non-empty list is an incident. */
    deadLetterJobs: (instanceId) =>
      get('/services/bpm/bpm-processes/instance/' + encodeURIComponent(instanceId) + '/jobs'),

    /** The variables of an active process instance (read-only here - editing them is IDE territory). */
    instanceVariables: (instanceId) =>
      get('/services/bpm/bpm-processes/instance/' + encodeURIComponent(instanceId) + '/variables'),

    /** The variables a completed instance ended with. */
    historicInstanceVariables: (instanceId) =>
      get('/services/bpm/bpm-processes/historic-instances/' + encodeURIComponent(instanceId) + '/variables'),

    /** Every open user task of a process instance, whoever it is assigned to or a candidate for -
     *  an operator needs the instance's tasks, not only their own (type=all, dirigible #8076). */
    instanceTasks: (instanceId) =>
      get('/services/bpm/bpm-processes/instance/' + encodeURIComponent(instanceId) + '/tasks?type=all'),

    /** Per-activity { positive, negative } counters, overlaid as badges on the diagram. */
    instanceActivities: (instanceId) =>
      get('/services/bpm/bpm-processes/instance/' + encodeURIComponent(instanceId) + '/active'),

    /**
     * Retry or skip a failed step of a stuck instance - the two management actions this shell allows.
     * RETRY re-runs its dead-letter job; SKIP passes the step over.
     *
     * @param {string} instanceId the process instance
     * @param {string} action RETRY or SKIP
     * @param {string} [jobId] the dead-letter job acted on; left out, RETRY repeats every failed step
     */
    instanceAction: (instanceId, action, jobId) =>
      App.services.api.post('/services/bpm/bpm-processes/instance/' + encodeURIComponent(instanceId), { action, jobId }, ABSOLUTE),

    /** JVM counters grouped by subject: { timestamp, groups: [{ title, items: [{ name, value, max }] }] }. */
    counts: () => get('/services/ide/monitoring/counts'),

    /** The JVM snapshot: runtime, CPU, memory (heap, non-heap, pools), threads and GC. */
    metrics: () => get('/services/ide/monitoring/metrics'),

    /** Every live thread with its state and stack. */
    threads: () => get('/services/ide/monitoring/threads'),

    /** The message broker's queues and topics with their counters. */
    brokerSummary: () => get('/services/ide/messaging-monitoring/summary'),

    /** Browse a queue's pending messages without consuming them. */
    queueMessages: (name, limit) =>
      get('/services/ide/messaging-monitoring/queues/' + encodeURIComponent(name) + '/messages?limit=' + limit),

    /**
     * Every tenant's issues, latest change first (#7948): [{ id, tenantId, reporter, subject, severity,
     * status, assignee, createdAt, updatedAt }]. The desk is the instance operators', in the default tenant.
     *
     * @param {object} filters { tenant, status, assignee } - an empty one is not applied
     */
    issues: (filters) => {
      const query = Object.entries(filters || {})
                          .filter(([, value]) => value)
                          .map(([key, value]) => key + '=' + encodeURIComponent(value))
                          .join('&');
      return get('/services/issues/operator' + (query ? '?' + query : ''));
    },

    /** One issue with its whole thread, memos included, and its attachments. */
    issue: (id) => get('/services/issues/operator/' + encodeURIComponent(id)),

    /** The issue a lifecycle process instance belongs to - what an Inbox task link opens. */
    issueOfProcess: (processInstanceId) => get('/services/issues/operator/process/' + encodeURIComponent(processInstanceId)),

    /** Decide an issue: CONFIRM or REJECT a new one; RESOLVE, REJECT or REQUEST (ask the reporter) an open one. */
    decideIssue: (id, decision, message) =>
      App.services.api.post('/services/issues/operator/' + encodeURIComponent(id) + '/decision', { decision, message }, ABSOLUTE),

    /** Reply to the reporter, or leave an internal memo. */
    replyToIssue: (id, body, internal) =>
      App.services.api.post('/services/issues/operator/' + encodeURIComponent(id) + '/messages', { body, internal }, ABSOLUTE),

    /** Assign an issue to an engineer; blank unassigns it. */
    assignIssue: (id, assignee) =>
      App.services.api.post('/services/issues/operator/' + encodeURIComponent(id) + '/assignee', { assignee }, ABSOLUTE),

    /** Where an attachment of an issue downloads from. */
    issueAttachmentUrl: (id, attachmentId) =>
      '/services/issues/operator/' + encodeURIComponent(id) + '/attachments/' + encodeURIComponent(attachmentId),

    /** The log files on disk. */
    logFiles: () => get('/services/ide/logs/'),

    /** One log file, whole. It is never polled - the page tails what it loaded. */
    logFile: (file) => App.services.api.get('/services/ide/logs/' + encodeURIComponent(file), { ...ABSOLUTE, accept: 'text/plain' }),

    /**
     * The sentence to show for a failed action. A refusal (400/409) is the server's own sentence. A
     * fault (5xx) is the page's line with the failure's message beside it when the server sent one:
     * this is a staff shell, whose reader troubleshoots a job, a process or an issue from it (#9125).
     * Anything else - a fault without a message, a proxy's page - is the page's line alone.
     *
     * @param {*} e the failure
     * @param {string} fallback the page's translated line for a fault
     */
    failureMessage(e, fallback) {
      if (e && e.httpStatus >= 500 && e.bodyMessage) {
        return T('monitoring:shell.failedBecause', '{{failure}} Reason: {{reason}}', { failure: fallback, reason: e.bodyMessage });
      }
      return App.services.apiErrors.refusalMessageFor(e, fallback);
    },

    /**
     * Run a read that must not take the page down with it. A monitoring screen exists to show what is
     * broken, so one unavailable source (an engine that is not enabled, a 403, a restart mid-poll)
     * degrades to a marked-unavailable tile instead of an empty screen.
     *
     * @param {string} name the source name, used as the key under which the failure is recorded
     * @param {object} errors the accumulator receiving { <name>: <message> } for failed reads
     * @param {function} read the call to make
     * @param {*} fallback the value to return when the read fails
     */
    async soft(name, errors, read, fallback) {
      try {
        return await read();
      } catch (e) {
        errors[name] = e && e.httpStatus === 403 ? 'forbidden' : 'unavailable';
        console.error('monitoring: could not read ' + name, e);
        return fallback;
      }
    },
  };
})();
