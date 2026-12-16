/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.webbeans.servlet;

import java.io.IOException;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestEvent;
import jakarta.servlet.ServletRequestListener;
import jakarta.servlet.ServletResponse;

import org.apache.webbeans.web.context.WebContextsService;

/**
 * Releases thread associations when a servlet dispatch exits, including when
 * an asynchronous request outlives its initiating thread. Request destruction
 * remains the responsibility of {@link WebBeansConfigurationListener}.
 * Registered automatically by that listener, before application filters.
 */
public class WebBeansRequestContextFilter implements Filter, ServletRequestListener
{
    private final WebContextsService contextsService;

    public WebBeansRequestContextFilter(final WebContextsService contextsService)
    {
        this.contextsService = contextsService;
    }

    @Override
    public void requestDestroyed(final ServletRequestEvent event)
    {
        // Registered after application listeners, hence notified first on destruction.
        // The lifecycle listener ends the request and releases this association last.
        contextsService.associateRequest(event.getServletRequest());
    }

    @Override
    public void doFilter(final ServletRequest request, final ServletResponse response, final FilterChain chain)
            throws IOException, ServletException
    {
        try (WebContextsService.RequestBinding binding = contextsService.bindRequest(request))
        {
            chain.doFilter(request, response);
        }
    }
}
