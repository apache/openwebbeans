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
package org.apache.webbeans.web.tests;

import java.util.Collections;
import java.util.Enumeration;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.RequestScoped;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletRequestEvent;

import org.apache.webbeans.servlet.WebBeansConfigurationFilter;
import org.apache.webbeans.servlet.WebBeansConfigurationListener;
import org.apache.webbeans.spi.ContextsService;
import org.apache.webbeans.test.AbstractUnitTest;
import org.apache.webbeans.web.context.WebContextsService;
import org.apache.webbeans.web.lifecycle.test.MockServletContext;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

public class LegacyConfigurationFilterTest extends AbstractUnitTest
{
    @Test
    public void listenerOwnedRequestIsNotEndedByLegacyFilter() throws Exception
    {
        final WebContextsService service = startWebContainer();
        final MockServletContext context = new MockServletContext();
        context.setAttribute(WebBeansConfigurationListener.class.getName(), Boolean.TRUE);
        final WebBeansConfigurationFilter filter = new WebBeansConfigurationFilter();
        filter.init(config(context));
        final MockServletRequest request = new MockServletRequest();
        final ServletRequestEvent event = new ServletRequestEvent(context, request);
        service.startContext(RequestScoped.class, event);
        final RequestBean instance = getInstance(RequestBean.class).instance();
        try
        {
            filter.doFilter(request, null, (req, res) -> assertSame(instance, getInstance(RequestBean.class).instance()));
            assertSame(instance, getInstance(RequestBean.class).instance());
            assertEquals(0, instance.destructions);
        }
        finally
        {
            service.endContext(RequestScoped.class, event);
            service.removeThreadLocals();
            filter.destroy();
        }
        assertEquals(1, instance.destructions);
    }

    @Test
    public void standaloneLegacyFilterStillOwnsOutermostInvocation() throws Exception
    {
        final WebContextsService service = startWebContainer();
        final WebBeansConfigurationFilter filter = new WebBeansConfigurationFilter();
        filter.init(config(new MockServletContext()));
        final MockServletRequest request = new MockServletRequest();
        final AtomicReference<RequestBean> captured = new AtomicReference<>();
        try
        {
            filter.doFilter(request, null, (req, res) ->
            {
                final RequestBean instance = getInstance(RequestBean.class).instance();
                captured.set(instance);
                filter.doFilter(request, null, (nested, response) -> assertSame(instance, getInstance(RequestBean.class).instance()));
                assertNotNull(service.getRequestContext(false));
                assertEquals(0, instance.destructions);
            });
            assertEquals(1, captured.get().destructions);
            assertNull(service.getRequestContext(false));
            assertNull(service.getSessionContext(false));
        }
        finally
        {
            service.removeThreadLocals();
            filter.destroy();
        }
    }

    private WebContextsService startWebContainer()
    {
        addService(ContextsService.class, WebContextsService.class);
        startContainer(RequestBean.class);
        return (WebContextsService) getWebBeansContext().getContextsService();
    }

    private FilterConfig config(final ServletContext context)
    {
        return new FilterConfig()
        {
            @Override
            public String getFilterName()
            {
                return "legacy";
            }

            @Override
            public ServletContext getServletContext()
            {
                return context;
            }

            @Override
            public String getInitParameter(final String name)
            {
                return "startOwb".equals(name) ? "false" : null;
            }

            @Override
            public Enumeration<String> getInitParameterNames()
            {
                return Collections.enumeration(Collections.singleton("startOwb"));
            }
        };
    }

    @RequestScoped
    public static class RequestBean
    {
        private int destructions;

        public RequestBean instance()
        {
            return this;
        }

        @PreDestroy
        public void destroy()
        {
            destructions++;
        }
    }
}
