/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.delegate;

import org.eclipse.dirigible.components.base.spring.BeanProvider;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.springframework.transaction.annotation.Transactional;

public abstract class BPMTask implements JavaDelegate {

    @Transactional
    @Override
    public void execute(DelegateExecution delegateExecution) {
        TaskExecution execution = new TaskExecution(delegateExecution);

        String tenantId = getTenantId(delegateExecution);

        TenantContext tenantContext = BeanProvider.getBean(TenantContext.class);// since filed injection doesn't work
        tenantContext.execute(tenantId, () -> {
            execute(execution);
            return null;
        });
    }

    protected abstract void execute(TaskExecution execution);

    private String getTenantId(DelegateExecution delegateExecution) {
        String tenantId = delegateExecution.getTenantId();
        if (null == tenantId) {
            String message = "Missing tenant id for execution [" + delegateExecution.getId() + "] in process instance ["
                    + delegateExecution.getProcessInstanceId() + "]";
            throw new IllegalStateException(message);
        }
        return tenantId;
    }

}
