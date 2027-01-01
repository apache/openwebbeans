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
package org.apache.webbeans.test.contexts;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.io.Serializable;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.BeforeDestroyed;
import jakarta.enterprise.context.Destroyed;
import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.context.SessionScoped;
import jakarta.enterprise.context.spi.AlterableContext;
import jakarta.enterprise.context.spi.Context;
import jakarta.enterprise.context.spi.Contextual;
import jakarta.enterprise.context.spi.CreationalContext;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.spi.BeforeShutdown;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.inject.Singleton;

import org.apache.webbeans.component.BuiltInOwbBean;
import org.apache.webbeans.component.SimpleProducerFactory;
import org.apache.webbeans.component.WebBeansType;
import org.apache.webbeans.config.WebBeansContext;
import org.apache.webbeans.context.ApplicationContext;
import org.apache.webbeans.corespi.se.DefaultContextsService;
import org.apache.webbeans.corespi.se.StandaloneContextsService;
import org.apache.webbeans.portable.ProviderBasedProducer;
import org.apache.webbeans.spi.ContextsService;
import org.apache.webbeans.test.AbstractUnitTest;
import org.apache.webbeans.util.ExceptionUtil;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

/**
 * A failing observer or bean must not keep the application context alive.
 */
@RunWith(Parameterized.class)
public class FailingApplicationObserverTest extends AbstractUnitTest
{
    private static final List<String> EVENTS = new ArrayList<>();
    private static Class<?> failingScope;
    private static boolean failingDestroyedObserver;

    @Parameterized.Parameters(name = "{0}")
    public static List<Class<? extends ContextsService>> services()
    {
        return Arrays.asList(DefaultContextsService.class, StandaloneContextsService.class);
    }

    @Parameterized.Parameter
    public Class<? extends ContextsService> serviceType;

    private ContextsService service;
    private ApplicationContext application;

    @Before
    public void start()
    {
        failingScope = null;
        failingDestroyedObserver = false;
        addService(ContextsService.class, serviceType);
        addExtension(new ShutdownExtension());
        startContainer(RequestBean.class, SessionBean.class, ApplicationBean.class, SingletonBean.class, Observers.class);
        service = getWebBeansContext().getContextsService();
        application = (ApplicationContext) service.getCurrentContext(ApplicationScoped.class);
        EVENTS.clear();
    }

    @Test
    public void failingObserverDoesNotKeepTheApplicationBeans()
    {
        final ApplicationBean proxy = getInstance(ApplicationBean.class);
        proxy.touch();
        assertSame(proxy, getInstance(ApplicationBean.class));

        failingScope = ApplicationScoped.class;
        assertFails("observer failed", () -> service.endContext(ApplicationScoped.class, null));

        assertTrue(application.isDestroyed());
        assertNotSame(proxy, getInstance(ApplicationBean.class));

        service.endContext(ApplicationScoped.class, null);
        assertEquals(Arrays.asList("application before destroyed", "application bean", "application destroyed"), EVENTS);
    }

    @Test
    public void failingBeanDoesNotKeepOtherApplicationBeans()
    {
        final ApplicationBean proxy = getInstance(ApplicationBean.class);
        proxy.touch();
        addFailingBeans(application);
        addSystemBean();

        assertFails("destroy failed", () -> service.endContext(ApplicationScoped.class, null));

        assertTrue(application.isDestroyed());
        assertNotSame(proxy, getInstance(ApplicationBean.class));
        assertEvents("failing bean", 3);
        assertEvents("application bean", 1);
        assertEvents("application destroyed", 1);
        assertEvents("system bean", 0);

        service.destroy(null);
        assertEvents("failing bean", 3);
        assertEvents("system bean", 1);
    }

    @Test
    public void failingBeanDoesNotKeepOtherSingletons()
    {
        getInstance(SingletonBean.class);
        addFailingBeans(service.getCurrentContext(Singleton.class));

        assertFails("destroy failed", () -> service.endContext(Singleton.class, null));

        assertEvents("singleton before destroyed", 1);
        assertEvents("failing bean", 3);
        assertEvents("singleton bean", 1);
        assertEvents("singleton destroyed", 1);
    }

    @Test
    public void failingSingletonObserverDoesNotKeepTheSingletons()
    {
        getInstance(SingletonBean.class);

        failingScope = Singleton.class;
        assertFails("observer failed", () -> service.endContext(Singleton.class, null));

        assertEquals(Arrays.asList("singleton before destroyed", "singleton bean", "singleton destroyed"), EVENTS);
    }

    @Test
    public void failingContextsDoNotKeepTheSystemBeans()
    {
        for (final Class<?> scope : Arrays.asList(RequestScoped.class, SessionScoped.class, ApplicationScoped.class))
        {
            addFailingBeans(service.getCurrentContext(scope.asSubclass(Annotation.class)));
        }
        getInstance(ApplicationBean.class).touch();
        addSystemBean();

        try
        {
            service.destroy(null);
            fail("The failure must be propagated");
        }
        catch (final IllegalStateException e)
        {
            // each context adds its own failures to the first one
            assertEquals("destroy failed", e.getMessage());
            assertEquals(4, e.getSuppressed().length);
        }

        assertEvents("failing bean", 9);
        assertEvents("application bean", 1);
        assertEvents("system bean", 1);
        assertTrue(application.isDestroyed());
        assertFalse(application.isActive());
        assertNull(service.getCurrentContext(RequestScoped.class));
        assertNull(service.getCurrentContext(SessionScoped.class));
    }

    @Test
    public void firstApplicationFailureIsPropagated()
    {
        assertFirstFailure(ApplicationScoped.class, "application");
    }

    @Test
    public void firstSingletonFailureIsPropagated()
    {
        assertFirstFailure(Singleton.class, "singleton");
    }

    @Test
    public void firstSessionFailureIsPropagated()
    {
        assertFirstFailure(SessionScoped.class, "session");
        assertNull(service.getCurrentContext(SessionScoped.class));
    }

    @Test
    public void firstRequestFailureIsPropagated()
    {
        assertFirstFailure(RequestScoped.class, "request");
        assertNull(service.getCurrentContext(RequestScoped.class));
    }

    @Test
    public void checkedExceptionDoesNotKeepOtherBeans()
    {
        for (final Class<? extends Annotation> scope : Arrays.asList(ApplicationScoped.class, Singleton.class))
        {
            EVENTS.clear();
            addFailingBeans(service.getCurrentContext(scope), () -> new IOException("destroy failed"));
            try
            {
                service.endContext(scope, null);
                fail("The failure must be propagated");
            }
            catch (final Exception e)
            {
                assertSame(IOException.class, e.getClass());
            }
            assertEvents("failing bean", 3);
        }
        assertTrue(application.isDestroyed());
    }

    @Test
    public void shutdownWithoutFailure()
    {
        assertShutdown(null);
    }

    @Test
    public void shutdownWithFailingRequestObserver()
    {
        assertShutdown(RequestScoped.class);
    }

    @Test
    public void shutdownWithFailingSessionObserver()
    {
        assertShutdown(SessionScoped.class);
    }

    @Test
    public void shutdownWithFailingApplicationObserver()
    {
        assertShutdown(ApplicationScoped.class);
    }

    @Test
    public void shutdownWithFailingSingletonObserver()
    {
        assertShutdown(Singleton.class);
    }

    private void assertShutdown(final Class<?> scope)
    {
        getInstance(RequestBean.class).touch();
        getInstance(SessionBean.class).touch();
        getInstance(ApplicationBean.class).touch();
        getInstance(SingletonBean.class);
        addSystemBean();

        failingScope = scope;
        shutDownContainer();

        assertEquals(Arrays.asList(
                "request before destroyed", "request bean", "request destroyed",
                "session before destroyed", "session bean", "session destroyed",
                "application before destroyed", "application bean", "application destroyed",
                "singleton before destroyed", "singleton bean", "singleton destroyed",
                "before shutdown", "system bean"), EVENTS);
        assertTrue(application.isDestroyed());
        assertFalse(application.isActive());
    }

    private void assertFirstFailure(final Class<? extends Annotation> scope, final String name)
    {
        addFailingBeans(service.getCurrentContext(scope));
        failingScope = scope;
        failingDestroyedObserver = true;
        try
        {
            service.endContext(scope, null);
            fail("The failure must be propagated");
        }
        catch (final IllegalStateException e)
        {
            // the destruction of the beans and the @Destroyed observer
            assertEquals("observer failed", e.getMessage());
            assertEquals(2, e.getSuppressed().length);
            assertEquals("destroy failed", e.getSuppressed()[0].getMessage());
            assertEquals("destroyed observer failed", e.getSuppressed()[1].getMessage());
        }
        assertEquals(Arrays.asList(name + " before destroyed",
                "failing bean", "failing bean", "failing bean", name + " destroyed"), EVENTS);
    }

    private void addFailingBeans(final Context context)
    {
        addFailingBeans(context, () -> new IllegalStateException("destroy failed"));
    }

    private void addFailingBeans(final Context context, final Supplier<Exception> failure)
    {
        for (int i = 0; i < 3; i++)
        {
            final Contextual<Object> contextual = new FailingContextual(failure.get());
            ((AlterableContext) context).get(contextual, getBeanManager().createCreationalContext(contextual));
        }
    }

    private void addSystemBean()
    {
        final SystemBean bean = new SystemBean(getWebBeansContext());
        application.get(bean, getBeanManager().createCreationalContext(bean));
    }

    private static void assertFails(final String message, final Runnable invocation)
    {
        try
        {
            invocation.run();
        }
        catch (final IllegalStateException expected)
        {
            assertEquals(message, expected.getMessage());
            return;
        }
        fail("The failure must be propagated");
    }

    private static void assertEvents(final String event, final int count)
    {
        assertEquals(event + " in " + EVENTS, count, Collections.frequency(EVENTS, event));
    }

    private static void before(final Class<?> scope, final String name)
    {
        EVENTS.add(name + " before destroyed");
        if (scope == failingScope)
        {
            throw new IllegalStateException("observer failed");
        }
    }

    private static void after(final Class<?> scope, final String name)
    {
        EVENTS.add(name + " destroyed");
        if (failingDestroyedObserver && scope == failingScope)
        {
            throw new IllegalStateException("destroyed observer failed");
        }
    }

    public static class Observers
    {
        public void beforeRequest(@Observes @BeforeDestroyed(RequestScoped.class) final Object payload)
        {
            before(RequestScoped.class, "request");
        }

        public void request(@Observes @Destroyed(RequestScoped.class) final Object payload)
        {
            after(RequestScoped.class, "request");
        }

        public void beforeSession(@Observes @BeforeDestroyed(SessionScoped.class) final Object payload)
        {
            before(SessionScoped.class, "session");
        }

        public void session(@Observes @Destroyed(SessionScoped.class) final Object payload)
        {
            after(SessionScoped.class, "session");
        }

        public void beforeApplication(@Observes @BeforeDestroyed(ApplicationScoped.class) final Object payload)
        {
            before(ApplicationScoped.class, "application");
        }

        public void application(@Observes @Destroyed(ApplicationScoped.class) final Object payload)
        {
            after(ApplicationScoped.class, "application");
        }

        public void beforeSingleton(@Observes @BeforeDestroyed(Singleton.class) final Object payload)
        {
            before(Singleton.class, "singleton");
        }

        public void singleton(@Observes @Destroyed(Singleton.class) final Object payload)
        {
            after(Singleton.class, "singleton");
        }
    }

    public static class ShutdownExtension implements Extension
    {
        void shutdown(@Observes final BeforeShutdown event)
        {
            EVENTS.add("before shutdown");
        }
    }

    @RequestScoped
    public static class RequestBean
    {
        public void touch()
        {
            // creates the instance
        }

        @PreDestroy
        public void destroy()
        {
            EVENTS.add("request bean");
        }
    }

    @SessionScoped
    public static class SessionBean implements Serializable
    {
        public void touch()
        {
            // creates the instance
        }

        @PreDestroy
        public void destroy()
        {
            EVENTS.add("session bean");
        }
    }

    @ApplicationScoped
    public static class ApplicationBean
    {
        public void touch()
        {
            // creates the instance
        }

        @PreDestroy
        public void destroy()
        {
            EVENTS.add("application bean");
        }
    }

    @Singleton
    public static class SingletonBean
    {
        @PreDestroy
        public void destroy()
        {
            EVENTS.add("singleton bean");
        }
    }

    private static final class FailingContextual implements Contextual<Object>
    {
        private final Exception failure;

        private FailingContextual(final Exception failure)
        {
            this.failure = failure;
        }

        @Override
        public Object create(final CreationalContext<Object> creationalContext)
        {
            return new Object();
        }

        @Override
        public void destroy(final Object instance, final CreationalContext<Object> creationalContext)
        {
            EVENTS.add("failing bean");
            throw ExceptionUtil.throwAsRuntimeException(failure);
        }
    }

    private static final class SystemBean extends BuiltInOwbBean<Object>
    {
        private SystemBean(final WebBeansContext webBeansContext)
        {
            super(webBeansContext, WebBeansType.MANAGED, Object.class,
                    new SimpleProducerFactory<>(new ProviderBasedProducer<>(webBeansContext, Object.class, Object::new, false)));
        }

        @Override
        public void destroy(final Object instance, final CreationalContext<Object> creationalContext)
        {
            EVENTS.add("system bean");
        }

        @Override
        public Class<?> proxyableType()
        {
            return null;
        }
    }
}
