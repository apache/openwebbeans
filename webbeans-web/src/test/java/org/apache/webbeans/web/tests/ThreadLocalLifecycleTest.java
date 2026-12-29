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

import java.io.Serializable;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.BeforeDestroyed;
import jakarta.enterprise.context.BusyConversationException;
import jakarta.enterprise.context.ContextNotActiveException;
import jakarta.enterprise.context.Conversation;
import jakarta.enterprise.context.Destroyed;
import jakarta.enterprise.context.Initialized;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.context.ConversationScoped;
import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.context.SessionScoped;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequestEvent;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpSessionEvent;

import org.apache.webbeans.el.ELContextStore;
import org.apache.webbeans.servlet.WebBeansConfigurationListener;
import org.apache.webbeans.servlet.WebBeansRequestContextFilter;
import org.apache.webbeans.spi.ContainerLifecycle;
import org.apache.webbeans.spi.ContextsService;
import org.apache.webbeans.spi.ConversationService;
import org.apache.webbeans.test.AbstractUnitTest;
import org.apache.webbeans.web.context.WebContextsService;
import org.apache.webbeans.web.context.WebConversationService;
import org.apache.webbeans.web.lifecycle.test.MockServletContext;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ThreadLocalLifecycleTest extends AbstractUnitTest
{
    @Test
    public void dispatchDetachesCachesAndRetainsContextsForAnotherWorker() throws Exception
    {
        final WebContextsService service = startWebContainer();
        final WebBeansRequestContextFilter filter = new WebBeansRequestContextFilter(service);
        final AttributeRequest request = new AttributeRequest();
        final ServletRequestEvent event = new ServletRequestEvent(new MockServletContext(), request);
        final ExecutorService workerA = Executors.newSingleThreadExecutor();
        final ExecutorService workerB = Executors.newSingleThreadExecutor();
        try
        {
            final Snapshot snapshot = workerA.submit(() ->
            {
                service.startContext(RequestScoped.class, event);
                final AtomicReference<Snapshot> captured = new AtomicReference<>();
                filter.doFilter(request, null, (req, res) -> captured.set(capture()));
                final Snapshot result = captured.get();
                assertNotNull(result);
                // This must run on the dispatch worker, before requestDestroyed is called.
                assertDetached(service, result);
                result.assertDestructions(0, 0, 0);
                return result;
            }).get(10, TimeUnit.SECONDS);

            // Submit again to the very same executor, not an arbitrary new thread.
            workerA.submit(() -> assertDetached(service, snapshot)).get(10, TimeUnit.SECONDS);
            workerB.submit(() ->
            {
                assertDetached(service, snapshot);
                filter.doFilter(request, null, (req, res) ->
                {
                    snapshot.assertCurrentInstances();
                    final ELContextStore store = ELContextStore.getInstance(true);
                    assertNotSame(snapshot.elStore, store);
                    store.addNormalScoped("request", snapshot.requestProxy);
                    store.addNormalScoped("session", snapshot.sessionProxy);
                    // Session invalidation is deferred until the request's final destruction.
                    service.endContext(SessionScoped.class, request.getSession());
                    snapshot.assertDestructions(0, 0, 0);
                });
                assertDetached(service, snapshot);
                snapshot.assertDestructions(0, 0, 0);
                // The listener's original event must reattach the retained state on worker B.
                service.endContext(RequestScoped.class, event);
                snapshot.assertDestructions(1, 1, 1);
                assertDetached(service, snapshot);
                service.endContext(RequestScoped.class, event);
                snapshot.assertDestructions(1, 1, 1);
                assertDetached(service, snapshot);
                return null;
            }).get(10, TimeUnit.SECONDS);
            workerA.submit(() -> assertDetached(service, snapshot)).get(10, TimeUnit.SECONDS);
            workerB.submit(() -> assertDetached(service, snapshot)).get(10, TimeUnit.SECONDS);
        }
        finally
        {
            stop(workerA);
            stop(workerB);
        }
    }

    @Test
    public void longRunningConversationStaysWithTheRequestUntilCompletion() throws Exception
    {
        addService(ConversationService.class, WebConversationService.class);
        final WebContextsService service = startWebContainer();
        final WebBeansRequestContextFilter filter = new WebBeansRequestContextFilter(service);
        final WebBeansConfigurationListener listener = new LifecycleListener(getLifecycle());
        final MockServletContext servletContext = new MockServletContext();
        final AttributeRequest first = new AttributeRequest();
        final AttributeRequest contender = new AttributeRequest();
        contender.session = first.session;
        contender.cid = "conversation";
        final AttributeRequest next = new AttributeRequest();
        next.session = first.session;
        next.cid = contender.cid;
        final ServletRequestEvent firstEvent = new ServletRequestEvent(servletContext, first);
        final ServletRequestEvent contenderEvent = new ServletRequestEvent(servletContext, contender);
        final ServletRequestEvent nextEvent = new ServletRequestEvent(servletContext, next);
        final ExecutorService workerA = Executors.newSingleThreadExecutor();
        final ExecutorService workerB = Executors.newSingleThreadExecutor();
        final AtomicReference<ConversationBean> existing = new AtomicReference<>();
        try
        {
            workerA.submit(() ->
            {
                listener.requestInitialized(firstEvent);
                filter.doFilter(first, null, (req, res) ->
                {
                    getInstance(Conversation.class).begin(contender.cid);
                    existing.set(getInstance(ConversationBean.class).instance());
                });
                assertClean(service);

                // A different request on the original worker must not be mistaken for the owner.
                listener.requestInitialized(contenderEvent);
                filter.doFilter(contender, null, (req, res) ->
                {
                    try
                    {
                        getInstance(ConversationBean.class).instance();
                        fail("A suspended request still owns its conversation");
                    }
                    catch (final BusyConversationException expected)
                    {
                        assertTrue(service.getConversationContext(false, true).getConversation().isTransient());
                    }
                });
                listener.requestDestroyed(contenderEvent);
                assertClean(service);
                return null;
            }).get(10, TimeUnit.SECONDS);

            workerB.submit(() ->
            {
                filter.doFilter(first, null, (req, res) ->
                        assertSame(existing.get(), getInstance(ConversationBean.class).instance()));
                assertClean(service);
                listener.requestDestroyed(firstEvent);
                assertEquals(0, existing.get().destructions);
                assertClean(service);

                listener.requestInitialized(nextEvent);
                filter.doFilter(next, null, (req, res) ->
                {
                    assertSame(existing.get(), getInstance(ConversationBean.class).instance());
                    getInstance(Conversation.class).end();
                });
                listener.requestDestroyed(nextEvent);
                assertEquals(1, existing.get().destructions);
                assertClean(service);
                return null;
            }).get(10, TimeUnit.SECONDS);
        }
        finally
        {
            stop(workerA);
            stop(workerB);
        }
    }

    @Test
    public void nestedSameRequestKeepsOuterBindingAndCaches() throws Exception
    {
        final WebContextsService service = startWebContainer();
        final WebBeansRequestContextFilter filter = new WebBeansRequestContextFilter(service);
        final AttributeRequest request = new AttributeRequest();
        final ServletRequestEvent event = new ServletRequestEvent(new MockServletContext(), request);
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        try
        {
            worker.submit(() ->
            {
                service.startContext(RequestScoped.class, event);
                final AtomicReference<Snapshot> captured = new AtomicReference<>();
                filter.doFilter(request, null, (req, res) ->
                {
                    final Snapshot snapshot = capture();
                    captured.set(snapshot);
                    final Object requestContext = service.getRequestContext(false);
                    filter.doFilter(request, null, (nestedRequest, nestedResponse) ->
                    {
                        assertSame(requestContext, service.getRequestContext(false));
                        snapshot.assertCurrentInstances();
                        assertSame(snapshot.elStore, ELContextStore.getInstance(false));
                    });
                    assertSame(requestContext, service.getRequestContext(false));
                    snapshot.assertCurrentInstances();
                    assertSame(snapshot.elStore, ELContextStore.getInstance(false));
                    assertSame(snapshot.requestProxy, snapshot.elStore.findBeanByName("request"));
                    assertSame(snapshot.sessionProxy, snapshot.elStore.findBeanByName("session"));
                    snapshot.assertDestructions(0, 0, 0);
                    service.endContext(SessionScoped.class, request.getSession());
                });
                final Snapshot snapshot = captured.get();
                assertDetached(service, snapshot);
                snapshot.assertDestructions(0, 0, 0);
                service.endContext(RequestScoped.class, event);
                snapshot.assertDestructions(1, 1, 1);
                assertDetached(service, snapshot);
                return null;
            }).get(10, TimeUnit.SECONDS);
            worker.submit(() -> assertClean(service)).get(10, TimeUnit.SECONDS);
        }
        finally
        {
            stop(worker);
        }
    }

    @Test
    public void exceptionalDispatchDetachesWithoutDestroyingRequest() throws Exception
    {
        final WebContextsService service = startWebContainer();
        final WebBeansRequestContextFilter filter = new WebBeansRequestContextFilter(service);
        final AttributeRequest request = new AttributeRequest();
        final ServletRequestEvent event = new ServletRequestEvent(new MockServletContext(), request);
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        try
        {
            worker.submit(() ->
            {
                service.startContext(RequestScoped.class, event);
                final AtomicReference<Snapshot> captured = new AtomicReference<>();
                final ServletException failure = new ServletException("dispatch failed");
                try
                {
                    filter.doFilter(request, null, (req, res) ->
                    {
                        captured.set(capture());
                        service.endContext(SessionScoped.class, request.getSession());
                        throw failure;
                    });
                    fail("The chain exception must propagate");
                }
                catch (final ServletException expected)
                {
                    assertSame(failure, expected);
                }
                final Snapshot snapshot = captured.get();
                assertNotNull(snapshot);
                assertDetached(service, snapshot);
                snapshot.assertDestructions(0, 0, 0);
                service.endContext(RequestScoped.class, event);
                snapshot.assertDestructions(1, 1, 1);
                assertDetached(service, snapshot);
                return null;
            }).get(10, TimeUnit.SECONDS);
            worker.submit(() -> assertClean(service)).get(10, TimeUnit.SECONDS);
        }
        finally
        {
            stop(worker);
        }
    }

    @Test
    public void endingConversationAndRequestDoesNotEndSession() throws Exception
    {
        final WebContextsService service = startWebContainer();
        final WebBeansRequestContextFilter filter = new WebBeansRequestContextFilter(service);
        final AttributeRequest first = new AttributeRequest();
        final ServletRequestEvent firstEvent = new ServletRequestEvent(new MockServletContext(), first);
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        try
        {
            worker.submit(() ->
            {
                service.startContext(RequestScoped.class, firstEvent);
                final AtomicReference<Snapshot> captured = new AtomicReference<>();
                filter.doFilter(first, null, (req, res) ->
                {
                    final Snapshot snapshot = capture();
                    captured.set(snapshot);
                    service.endContext(ConversationScoped.class, null);
                    snapshot.assertDestructions(0, 0, 1);
                    assertSame(snapshot.requestInstance, snapshot.requestProxy.instance());
                    assertSame(snapshot.sessionInstance, snapshot.sessionProxy.instance());
                });
                final Snapshot snapshot = captured.get();
                assertDetached(service, snapshot);
                service.endContext(RequestScoped.class, firstEvent);
                snapshot.assertDestructions(1, 0, 1);
                assertDetached(service, snapshot);

                final AttributeRequest second = new AttributeRequest();
                second.session = first.session;
                final ServletRequestEvent secondEvent = new ServletRequestEvent(new MockServletContext(), second);
                service.startContext(RequestScoped.class, secondEvent);
                filter.doFilter(second, null, (req, res) ->
                {
                    assertNotSame(snapshot.requestInstance, snapshot.requestProxy.instance());
                    assertSame(snapshot.sessionInstance, snapshot.sessionProxy.instance());
                    service.endContext(SessionScoped.class, second.getSession());
                    snapshot.assertDestructions(1, 0, 1);
                    assertNotNull(service.getRequestContext(false));
                });
                assertDetached(service, snapshot);
                service.endContext(RequestScoped.class, secondEvent);
                snapshot.assertDestructions(1, 1, 1);
                assertDetached(service, snapshot);
                return null;
            }).get(10, TimeUnit.SECONDS);
            worker.submit(() -> assertClean(service)).get(10, TimeUnit.SECONDS);
        }
        finally
        {
            stop(worker);
        }
    }

    @Test
    public void failedInitializationDestroysCreatedBeanAndClearsThread() throws Exception
    {
        final WebContextsService service = startWebContainer();
        final AttributeRequest request = new AttributeRequest();
        request.initializationFailure = new IllegalStateException("initialization failed");
        final ServletRequestEvent event = new ServletRequestEvent(new MockServletContext(), request);
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        try
        {
            worker.submit(() ->
            {
                try
                {
                    assertFailure(request.initializationFailure, () -> service.startContext(RequestScoped.class, event));
                    assertNotNull(request.observedInstance);
                    assertEquals(1, request.observedInstance.destructions);
                    assertClean(service);
                    assertInactive(() -> request.observedProxy.instance());
                    assertNull(request.observedStore.findBeanByName("request"));
                    // A second destruction notification must not destroy the failed request again.
                    service.endContext(RequestScoped.class, event);
                    assertEquals(1, request.observedInstance.destructions);
                    assertClean(service);
                    return null;
                }
                finally
                {
                    try
                    {
                        service.endContext(RequestScoped.class, event);
                    }
                    finally
                    {
                        service.removeThreadLocals();
                    }
                }
            }).get(10, TimeUnit.SECONDS);
            worker.submit(() -> assertClean(service)).get(10, TimeUnit.SECONDS);
        }
        finally
        {
            stop(worker);
        }
    }

    @Test
    public void failedBeforeDestroyedObserverStillCleansServiceThread() throws Exception
    {
        assertBeforeDestroyedFailureCleanup(false);
    }

    @Test
    public void failedBeforeDestroyedObserverStillCleansListenerThread() throws Exception
    {
        assertBeforeDestroyedFailureCleanup(true);
    }

    private void assertBeforeDestroyedFailureCleanup(final boolean useListener) throws Exception
    {
        final WebContextsService service = startWebContainer();
        final WebBeansConfigurationListener listener = new LifecycleListener(getLifecycle());
        final AttributeRequest request = new AttributeRequest();
        request.destructionFailure = new IllegalStateException("before destruction failed");
        final ServletRequestEvent event = new ServletRequestEvent(new MockServletContext(), request);
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        try
        {
            worker.submit(() ->
            {
                try
                {
                    if (useListener)
                    {
                        listener.requestInitialized(event);
                    }
                    else
                    {
                        service.startContext(RequestScoped.class, event);
                    }
                    final RequestBean proxy = getInstance(RequestBean.class);
                    final RequestBean instance = proxy.instance();
                    assertSame(instance, proxy.instance());
                    final ELContextStore store = ELContextStore.getInstance(true);
                    store.addNormalScoped("request", proxy);
                    assertFailure(request.destructionFailure, () ->
                    {
                        if (useListener)
                        {
                            listener.requestDestroyed(event);
                        }
                        else
                        {
                            service.endContext(RequestScoped.class, event);
                        }
                    });
                    assertEquals(1, instance.destructions);
                    assertClean(service);
                    assertInactive(() -> proxy.instance());
                    assertNull(store.findBeanByName("request"));
                    service.endContext(RequestScoped.class, event);
                    assertEquals(1, instance.destructions);
                    assertClean(service);
                    return null;
                }
                finally
                {
                    request.destructionFailure = null;
                    try
                    {
                        service.endContext(RequestScoped.class, event);
                    }
                    finally
                    {
                        service.removeThreadLocals();
                    }
                }
            }).get(10, TimeUnit.SECONDS);
            worker.submit(() -> assertClean(service)).get(10, TimeUnit.SECONDS);
        }
        finally
        {
            stop(worker);
        }
    }

    @Test
    public void failedBeforeDestroyedObserverStillDestroysExpiredSession() throws Exception
    {
        assertExpiredSessionFailureCleanup(true);
    }

    @Test
    public void failedDestroyedObserverStillReleasesExpiredSession() throws Exception
    {
        assertExpiredSessionFailureCleanup(false);
    }

    /**
     * Two sessions expire on a thread without a request, the observer fails for the first one.
     */
    private void assertExpiredSessionFailureCleanup(final boolean beforeDestroyed) throws Exception
    {
        final WebContextsService service = startWebContainer();
        final WebBeansConfigurationListener listener = new LifecycleListener(getLifecycle());
        final ExpiredSession failing = new ExpiredSession();
        final ExpiredSession next = new ExpiredSession();
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        try
        {
            worker.submit(() ->
            {
                final SessionBean failingInstance = useSession(service, failing);
                final SessionBean nextInstance = useSession(service, next);
                assertNotSame(failingInstance, nextInstance);

                final RuntimeException failure = failing.fail(beforeDestroyed);
                assertFailure(failure, () -> listener.sessionDestroyed(new HttpSessionEvent(failing)));
                assertEquals(1, failingInstance.destructions);
                assertEquals(1, failing.destroyedEvents);
                assertClean(service);

                listener.sessionDestroyed(new HttpSessionEvent(next));
                assertEquals(1, nextInstance.destructions);
                assertEquals(1, next.destroyedEvents);
                assertEquals(1, failingInstance.destructions);
                assertClean(service);
                return null;
            }).get(10, TimeUnit.SECONDS);
        }
        finally
        {
            stop(worker);
        }
    }

    private SessionBean useSession(final WebContextsService service, final HttpSession session)
    {
        final AttributeRequest request = new AttributeRequest();
        request.session = session;
        final ServletRequestEvent event = new ServletRequestEvent(new MockServletContext(), request);
        service.startContext(RequestScoped.class, event);
        try
        {
            final SessionBean proxy = getInstance(SessionBean.class);
            final SessionBean instance = proxy.instance();
            assertSame(instance, proxy.instance());
            return instance;
        }
        finally
        {
            service.endContext(RequestScoped.class, event);
        }
    }

    @Test
    public void differentNestedRequestRestoresOuterContextualInstances() throws Exception
    {
        final WebContextsService service = startWebContainer();
        final WebBeansRequestContextFilter filter = new WebBeansRequestContextFilter(service);
        final WebBeansConfigurationListener listener = new LifecycleListener(getLifecycle());
        final AttributeRequest outer = new AttributeRequest();
        final AttributeRequest inner = new AttributeRequest();
        final ServletRequestEvent outerEvent = new ServletRequestEvent(new MockServletContext(), outer);
        final ServletRequestEvent innerEvent = new ServletRequestEvent(new MockServletContext(), inner);
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        try
        {
            worker.submit(() ->
            {
                try
                {
                    service.startContext(RequestScoped.class, outerEvent);
                    final AtomicReference<Snapshot> outerSnapshot = new AtomicReference<>();
                    final AtomicReference<Snapshot> innerSnapshot = new AtomicReference<>();
                    filter.doFilter(outer, null, (req, res) ->
                    {
                        final Snapshot first = capture();
                        outerSnapshot.set(first);
                        final Object outerContext = service.getRequestContext(false);
                        listener.requestInitialized(innerEvent);
                        filter.doFilter(inner, null, (nestedRequest, nestedResponse) ->
                        {
                            final Snapshot second = capture();
                            innerSnapshot.set(second);
                            assertNotSame(first.requestInstance, second.requestInstance);
                            assertNotSame(first.sessionInstance, second.sessionInstance);
                            assertNotSame(outerContext, service.getRequestContext(false));
                            service.endContext(SessionScoped.class, inner.getSession());
                            listener.requestDestroyed(innerEvent);
                            second.assertDestructions(1, 1, 1);
                            assertSame(outerContext, service.getRequestContext(false));
                            first.assertCurrentInstances();
                        });
                        assertSame(outerContext, service.getRequestContext(false));
                        first.assertCurrentInstances();
                        innerSnapshot.get().assertDestructions(1, 1, 1);
                        first.assertDestructions(0, 0, 0);
                        service.endContext(SessionScoped.class, outer.getSession());
                    });
                    assertDetached(service, outerSnapshot.get());
                    service.endContext(RequestScoped.class, outerEvent);
                    outerSnapshot.get().assertDestructions(1, 1, 1);
                    assertDetached(service, outerSnapshot.get());
                    return null;
                }
                finally
                {
                    try
                    {
                        service.endContext(RequestScoped.class, innerEvent);
                    }
                    finally
                    {
                        try
                        {
                            service.endContext(RequestScoped.class, outerEvent);
                        }
                        finally
                        {
                            service.removeThreadLocals();
                        }
                    }
                }
            }).get(10, TimeUnit.SECONDS);
            worker.submit(() -> assertClean(service)).get(10, TimeUnit.SECONDS);
        }
        finally
        {
            stop(worker);
        }
    }

    @Test
    public void inactiveLookupsDoNotCreateSessionOrConversationDuringRequest() throws Exception
    {
        final WebContextsService service = startWebContainer();
        final AttributeRequest request = new AttributeRequest();
        final ServletRequestEvent event = new ServletRequestEvent(new MockServletContext(), request);
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        try
        {
            worker.submit(() ->
            {
                service.startContext(RequestScoped.class, event);
                try
                {
                    final Object requestContext = service.getRequestContext(false);
                    assertNotNull(requestContext);
                    final int lookups = request.sessionLookups;
                    assertNull(service.getSessionContext(false));
                    assertNull(service.getConversationContext(false, true));
                    assertNull(service.getSessionContext(false));
                    assertEquals(lookups, request.sessionLookups);
                    assertSame(requestContext, service.getRequestContext(false));
                    // Normal proxy use still creates the contexts on demand.
                    final Snapshot snapshot = capture();
                    assertNotNull(service.getSessionContext(false));
                    assertNotNull(service.getConversationContext(false, true));
                    assertTrue(request.sessionLookups > lookups);
                    snapshot.assertCurrentInstances();
                    service.endContext(SessionScoped.class, request.getSession());
                }
                finally
                {
                    try
                    {
                        service.endContext(RequestScoped.class, event);
                    }
                    finally
                    {
                        service.removeThreadLocals();
                    }
                }
                assertClean(service);
                return null;
            }).get(10, TimeUnit.SECONDS);
        }
        finally
        {
            stop(worker);
        }
    }

    @Test
    public void duplicateRequestInitializedReusesCurrentState() throws Exception
    {
        final WebContextsService service = startWebContainer();
        final WebBeansConfigurationListener listener = new LifecycleListener(getLifecycle());
        final AttributeRequest request = new AttributeRequest();
        final ServletRequestEvent event = new ServletRequestEvent(new MockServletContext(), request);
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        try
        {
            worker.submit(() ->
            {
                try
                {
                    listener.requestInitialized(event);
                    final Snapshot snapshot = capture();
                    final Object requestContext = service.getRequestContext(false);
                    listener.requestInitialized(new ServletRequestEvent(event.getServletContext(), request));
                    assertSame(requestContext, service.getRequestContext(false));
                    snapshot.assertCurrentInstances();
                    assertSame(snapshot.elStore, ELContextStore.getInstance(false));
                    assertEquals(1, request.initializations);
                    snapshot.assertDestructions(0, 0, 0);
                    service.endContext(SessionScoped.class, request.getSession());
                    listener.requestDestroyed(event);
                    snapshot.assertDestructions(1, 1, 1);
                    assertDetached(service, snapshot);
                    return null;
                }
                finally
                {
                    try
                    {
                        service.endContext(RequestScoped.class, event);
                    }
                    finally
                    {
                        service.removeThreadLocals();
                    }
                }
            }).get(10, TimeUnit.SECONDS);
            worker.submit(() -> assertClean(service)).get(10, TimeUnit.SECONDS);
        }
        finally
        {
            stop(worker);
        }
    }

    private static void assertFailure(final RuntimeException failure, final Runnable invocation)
    {
        try
        {
            invocation.run();
            fail("The lifecycle observer failure must propagate");
        }
        catch (final RuntimeException expected)
        {
            Throwable cause = expected;
            while (cause != null && cause != failure)
            {
                cause = cause.getCause();
            }
            assertSame("The original observer failure must be retained", failure, cause);
        }
    }

    private WebContextsService startWebContainer()
    {
        addService(ContextsService.class, WebContextsService.class);
        startContainer(RequestBean.class, SessionBean.class, ConversationBean.class, RequestLifecycleObserver.class,
                SessionLifecycleObserver.class);
        final WebContextsService service = (WebContextsService) getWebBeansContext().getContextsService();
        service.setSupportConversations(true);
        return service;
    }

    private Snapshot capture()
    {
        return new Snapshot(getInstance(RequestBean.class), getInstance(SessionBean.class),
                getInstance(ConversationBean.class));
    }

    private static void assertClean(final WebContextsService service)
    {
        assertNull(service.getRequestContext(false));
        assertNull(service.getSessionContext(false));
        assertNull(service.getConversationRequestOwner());
        assertNull(ELContextStore.getInstance(false));
    }

    private static void assertDetached(final WebContextsService service, final Snapshot snapshot)
    {
        assertClean(service);
        assertInactive(() -> snapshot.requestProxy.instance());
        assertInactive(() -> snapshot.sessionProxy.instance());
        assertInactive(() -> snapshot.conversationProxy.instance());
        assertClean(service);
    }

    private static void assertInactive(final Runnable invocation)
    {
        try
        {
            invocation.run();
            fail("A cached proxy must not be usable after dispatch detachment");
        }
        catch (final ContextNotActiveException expected)
        {
            // Observable proxy behavior verifies that thread-owned instance caches were cleared.
        }
    }

    private static void stop(final ExecutorService worker) throws InterruptedException
    {
        worker.shutdownNow();
        assertTrue("Worker did not terminate", worker.awaitTermination(10, TimeUnit.SECONDS));
    }

    private static final class Snapshot
    {
        private final RequestBean requestProxy;
        private final SessionBean sessionProxy;
        private final ConversationBean conversationProxy;
        private final RequestBean requestInstance;
        private final SessionBean sessionInstance;
        private final ConversationBean conversationInstance;
        private final ELContextStore elStore;

        private Snapshot(final RequestBean requestProxy, final SessionBean sessionProxy,
                         final ConversationBean conversationProxy)
        {
            this.requestProxy = requestProxy;
            this.sessionProxy = sessionProxy;
            this.conversationProxy = conversationProxy;
            // Invoke each proxy twice so optimized contextual-instance caches are exercised.
            requestInstance = requestProxy.instance();
            sessionInstance = sessionProxy.instance();
            conversationInstance = conversationProxy.instance();
            assertCurrentInstances();
            elStore = ELContextStore.getInstance(true);
            elStore.addNormalScoped("request", requestProxy);
            elStore.addNormalScoped("session", sessionProxy);
        }

        private void assertCurrentInstances()
        {
            assertSame(requestInstance, requestProxy.instance());
            assertSame(sessionInstance, sessionProxy.instance());
            assertSame(conversationInstance, conversationProxy.instance());
        }

        private void assertDestructions(final int requests, final int sessions, final int conversations)
        {
            assertEquals(requests, requestInstance.destructions);
            assertEquals(sessions, sessionInstance.destructions);
            assertEquals(conversations, conversationInstance.destructions);
        }
    }

    private static final class AttributeRequest extends MockServletRequest
    {
        private final Map<String, Object> attributes = new HashMap<>();
        private HttpSession session = new MockHttpSession();
        private String cid;
        private int sessionLookups;
        private int initializations;
        private RuntimeException initializationFailure;
        private RuntimeException destructionFailure;
        private RequestBean observedProxy;
        private RequestBean observedInstance;
        private ELContextStore observedStore;

        @Override
        public String getParameter(final String name)
        {
            return WebConversationService.REQUEST_PARAM_CONVERSATION_ID.equals(name) ? cid : super.getParameter(name);
        }

        @Override
        public Object getAttribute(final String name)
        {
            return attributes.get(name);
        }

        @Override
        public Enumeration<String> getAttributeNames()
        {
            return Collections.enumeration(attributes.keySet());
        }

        @Override
        public void setAttribute(final String name, final Object value)
        {
            if (value == null)
            {
                removeAttribute(name);
            }
            else
            {
                attributes.put(name, value);
            }
        }

        @Override
        public void removeAttribute(final String name)
        {
            attributes.remove(name);
        }

        @Override
        public HttpSession getSession()
        {
            sessionLookups++;
            return session;
        }

        @Override
        public HttpSession getSession(final boolean create)
        {
            sessionLookups++;
            return session;
        }
    }

    private static final class ExpiredSession extends MockHttpSession
    {
        private int destroyedEvents;
        private RuntimeException beforeDestroyedFailure;
        private RuntimeException destroyedFailure;

        private RuntimeException fail(final boolean beforeDestroyed)
        {
            final RuntimeException failure = new IllegalStateException("session observer failed");
            if (beforeDestroyed)
            {
                beforeDestroyedFailure = failure;
            }
            else
            {
                destroyedFailure = failure;
            }
            return failure;
        }

        @Override
        public int getMaxInactiveInterval()
        {
            return 1;
        }

        @Override
        public long getLastAccessedTime()
        {
            return 0;
        }
    }

    private static final class LifecycleListener extends WebBeansConfigurationListener
    {
        private LifecycleListener(final ContainerLifecycle lifecycle)
        {
            lifeCycle = lifecycle;
        }
    }

    public static class RequestLifecycleObserver
    {
        public void initialized(@Observes @Initialized(RequestScoped.class) final Object payload,
                                final RequestBean bean)
        {
            if (payload instanceof AttributeRequest)
            {
                final AttributeRequest request = (AttributeRequest) payload;
                request.initializations++;
                if (request.initializationFailure != null)
                {
                    request.observedProxy = bean;
                    request.observedInstance = bean.instance();
                    assertSame(request.observedInstance, bean.instance());
                    request.observedStore = ELContextStore.getInstance(true);
                    request.observedStore.addNormalScoped("request", bean);
                    throw request.initializationFailure;
                }
            }
        }

        public void beforeDestroyed(@Observes @BeforeDestroyed(RequestScoped.class) final Object payload)
        {
            if (payload instanceof AttributeRequest)
            {
                final AttributeRequest request = (AttributeRequest) payload;
                if (request.destructionFailure != null)
                {
                    throw request.destructionFailure;
                }
            }
        }
    }

    public static class SessionLifecycleObserver
    {
        public void beforeDestroyed(@Observes @BeforeDestroyed(SessionScoped.class) final Object payload)
        {
            if (payload instanceof ExpiredSession && ((ExpiredSession) payload).beforeDestroyedFailure != null)
            {
                throw ((ExpiredSession) payload).beforeDestroyedFailure;
            }
        }

        public void destroyed(@Observes @Destroyed(SessionScoped.class) final Object payload)
        {
            if (payload instanceof ExpiredSession)
            {
                final ExpiredSession session = (ExpiredSession) payload;
                session.destroyedEvents++;
                if (session.destroyedFailure != null)
                {
                    throw session.destroyedFailure;
                }
            }
        }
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

    @SessionScoped
    public static class SessionBean implements Serializable
    {
        private static final long serialVersionUID = 1L;
        private int destructions;

        public SessionBean instance()
        {
            return this;
        }

        @PreDestroy
        public void destroy()
        {
            destructions++;
        }
    }

    @ConversationScoped
    public static class ConversationBean implements Serializable
    {
        private static final long serialVersionUID = 1L;
        private int destructions;

        public ConversationBean instance()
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
