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

import static java.util.Collections.emptySet;
import static java.util.Collections.singletonList;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.EnumSet;
import java.util.EventListener;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;

import org.apache.webbeans.servlet.WebBeansConfigurationListener;
import org.apache.webbeans.servlet.WebBeansRequestContextFilter;
import org.apache.webbeans.corespi.se.DefaultContextsService;
import org.apache.webbeans.spi.ContainerLifecycle;
import org.apache.webbeans.spi.ContextsService;
import org.apache.webbeans.spi.ScannerService;
import org.apache.webbeans.web.context.WebContextsService;
import org.apache.webbeans.web.tests.RecordingServletContext;
import org.apache.webbeans.web.tests.RecordingServletContext.RecordingFilterRegistration;
import org.apache.webbeans.web.tests.lifeycle.SingleStartContainerLifecycle;
import org.apache.webbeans.web.tests.scanner.EmptyScanner;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class WebBeansConfigurationListenerTest
{
    private final Map<String, String> originalProperties = new HashMap<>();

    @Before
    public void configureServices()
    {
        setProperty(ScannerService.class.getName(), EmptyScanner.class.getName());
        setProperty(ContainerLifecycle.class.getName(), SingleStartContainerLifecycle.class.getName());
        setProperty(ContextsService.class.getName(), WebContextsService.class.getName());
        setProperty("openwebbeans.web.sci.active", "true");
    }

    @After
    public void restoreProperties()
    {
        originalProperties.forEach((key, value) -> {
            if (value == null)
            {
                System.clearProperty(key);
            }
            else
            {
                System.setProperty(key, value);
            }
        });
    }

    @Test
    public void avoidDoubleInitWithSci()
    {
        final WebBeansConfigurationListener.Auto auto = new WebBeansConfigurationListener.Auto();
        final AtomicReference<ServletContextListener> listener = new AtomicReference<>();
        final RecordingServletContext context = new RecordingServletContext()
        {
            @Override
            public <T extends EventListener> void addListener(final T t)
            {
                if (t instanceof ServletContextListener)
                {
                    listener.set((ServletContextListener) t);
                }
            }
        };
        context.setInitParameter("openwebbeans.web.sci.active", "true");
        auto.onStartup(emptySet(), context);

        final ServletContextListener wbcl = listener.get();
        assertNotNull(wbcl);
        final ServletContextEvent event = new ServletContextEvent(context);
        try
        {
            final RecordingFilterRegistration registration = assertRequestContextFilter(context);
            wbcl.contextInitialized(event);
            // A declarative listener can be a subclass; it must share the SCI startup marker.
            new WebBeansConfigurationListener() { }.contextInitialized(event);
            assertSame(registration, assertRequestContextFilter(context));
        }
        finally
        {
            wbcl.contextDestroyed(event);
        }
    }

    @Test
    public void avoidDoubleInitWithDeclarativeListener()
    {
        final RecordingServletContext context = new RecordingServletContext();
        final ServletContextEvent event = new ServletContextEvent(context);
        final WebBeansConfigurationListener listener = new WebBeansConfigurationListener() { };
        try
        {
            listener.contextInitialized(event);
            final RecordingFilterRegistration registration = assertRequestContextFilter(context);
            listener.contextInitialized(event);
            new WebBeansConfigurationListener().contextInitialized(event);
            assertSame(registration, assertRequestContextFilter(context));
        }
        finally
        {
            listener.contextDestroyed(event);
        }
    }

    private RecordingFilterRegistration assertRequestContextFilter(final RecordingServletContext context)
    {
        assertEquals(1, context.getFilterRegistrationAttempts());
        assertEquals(1, context.getFilterRegistrations().size());
        final RecordingFilterRegistration registration =
                context.getFilterRegistration(WebBeansRequestContextFilter.class.getName());
        assertNotNull(registration);
        assertTrue(registration.getFilter() instanceof WebBeansRequestContextFilter);
        assertTrue(registration.isAsyncSupported());
        assertEquals(EnumSet.allOf(DispatcherType.class), registration.getDispatcherTypes());
        assertFalse("Request context filter must precede application filters", registration.isMatchAfter());
        assertEquals(singletonList("/*"), registration.getUrlPatternMappings());
        assertEquals(1, registration.getUrlMappingCalls());
        return registration;
    }

    @Test
    public void customContextsServiceKeepsItsOwnDispatchIntegration()
    {
        setProperty(ContextsService.class.getName(), DefaultContextsService.class.getName());
        final RecordingServletContext context = new RecordingServletContext();
        final ServletContextEvent event = new ServletContextEvent(context);
        final WebBeansConfigurationListener listener = new WebBeansConfigurationListener();
        try
        {
            listener.contextInitialized(event);
            assertEquals(0, context.getFilterRegistrationAttempts());
        }
        finally
        {
            listener.contextDestroyed(event);
        }
    }

    private void setProperty(final String key, final String value)
    {
        originalProperties.put(key, System.getProperty(key));
        System.setProperty(key, value);
    }
}
