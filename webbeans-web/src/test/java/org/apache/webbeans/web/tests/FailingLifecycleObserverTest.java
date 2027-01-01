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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.BeforeDestroyed;
import jakarta.enterprise.context.Conversation;
import jakarta.enterprise.context.ConversationScoped;
import jakarta.enterprise.context.Destroyed;
import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.context.SessionScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Singleton;
import jakarta.servlet.ServletRequestEvent;
import jakarta.servlet.http.HttpSession;

import org.apache.webbeans.spi.ContextsService;
import org.apache.webbeans.test.AbstractUnitTest;
import org.apache.webbeans.web.context.WebContextsService;
import org.apache.webbeans.web.lifecycle.test.MockServletContext;
import org.junit.Before;
import org.junit.Test;

/**
 * A failing observer of a context lifecycle event must not keep the remaining contexts and beans alive.
 */
public class FailingLifecycleObserverTest extends AbstractUnitTest
{
    private static final List<String> EVENTS = new ArrayList<>();
    private static Class<?> failingScope;

    private final HttpSession session = new ExpiredSession();
    private WebContextsService service;

    @Before
    public void startWebContainer()
    {
        failingScope = null;
        addService(ContextsService.class, WebContextsService.class);
        startContainer(SessionBean.class, ConversationBean.class, Observers.class);
        service = (WebContextsService) getWebBeansContext().getContextsService();
        service.setSupportConversations(true);
        // the container start binds a request to this thread
        service.endContext(RequestScoped.class, null);
        service.removeThreadLocals();
        EVENTS.clear();
    }

    @Test
    public void failingConversationObserverDoesNotKeepTheSessionBeans()
    {
        startConversation("first");
        startConversation("second");

        failingScope = ConversationScoped.class;
        assertFails(() -> service.endContext(SessionScoped.class, session));

        assertEvents("conversation bean", 2);
        assertEvents("conversation destroyed", 2);
        assertEvents("session bean", 1);
    }

    @Test
    public void failingSessionObserverDoesNotSkipDestroyedEventOfInvalidatedSession()
    {
        final ServletRequestEvent event = startRequest();
        getInstance(SessionBean.class).touch();
        service.endContext(SessionScoped.class, session);
        assertEquals(Collections.emptyList(), EVENTS);

        failingScope = SessionScoped.class;
        assertFails(() -> service.endContext(RequestScoped.class, event));
        assertNull(service.getRequestContext(false));

        assertEvents("session bean", 1);
        assertEvents("session destroyed", 1);
        assertEvents("request before destroyed", 1);
        assertEvents("request destroyed", 1);
    }

    @Test
    public void failingConversationObserverDoesNotKeepTheInvalidatedSession()
    {
        final ServletRequestEvent event = startRequest();
        getInstance(SessionBean.class).touch();
        getInstance(ConversationBean.class).touch();
        service.endContext(SessionScoped.class, session);

        failingScope = ConversationScoped.class;
        assertFails(() -> service.endContext(RequestScoped.class, event));
        assertNull(service.getRequestContext(false));

        assertEvents("conversation bean", 1);
        assertEvents("conversation destroyed", 1);
        assertEvents("session bean", 1);
        assertEvents("session destroyed", 1);
        assertEvents("request before destroyed", 1);
        assertEvents("request destroyed", 1);
    }

    @Test
    public void failingConversationObserverDoesNotKeepOtherTimedOutConversations() throws Exception
    {
        final Conversation first = startConversation("first");
        final Conversation second = startConversation("second");
        first.setTimeout(1);
        second.setTimeout(1);
        Thread.sleep(20);

        final ServletRequestEvent event = startRequest();
        getInstance(SessionBean.class).touch();
        failingScope = ConversationScoped.class;
        assertFails(() -> service.endContext(RequestScoped.class, event));
        assertNull(service.getRequestContext(false));
        assertEvents("conversation bean", 2);

        // they are gone from the session, too
        failingScope = null;
        final ServletRequestEvent next = startRequest();
        getInstance(SessionBean.class).touch();
        service.endContext(RequestScoped.class, next);
        assertEvents("conversation bean", 2);
        assertEvents("session bean", 0);
    }

    @Test
    public void endingTheConversationContextFiresConversationEvents()
    {
        final ServletRequestEvent event = startRequest();
        getInstance(ConversationBean.class).touch();

        service.endContext(ConversationScoped.class, null);

        assertEquals(Arrays.asList("conversation before destroyed", "conversation bean", "conversation destroyed"), EVENTS);
        service.endContext(RequestScoped.class, event);
        assertEvents("conversation destroyed", 1);
    }

    @Test
    public void invalidatedSessionFiresConversationEventsOnce()
    {
        final ServletRequestEvent event = startRequest();
        getInstance(SessionBean.class).touch();
        getInstance(Conversation.class).begin("first");
        getInstance(ConversationBean.class).touch();

        // same order as in WebBeansConfigurationHttpSessionListener#sessionDestroyed
        service.endContext(SessionScoped.class, session);
        service.endContext(ConversationScoped.class, session);
        service.endContext(RequestScoped.class, event);

        assertEvents("conversation before destroyed", 1);
        assertEvents("conversation bean", 1);
        assertEvents("conversation destroyed", 1);
        assertEvents("session bean", 1);
        assertEvents("session destroyed", 1);
    }

    @Test
    public void immediatelyDestroyedSessionFiresConversationEventsOnce()
    {
        final ServletRequestEvent event = startRequest();
        getInstance(SessionBean.class).touch();
        getInstance(Conversation.class).begin("first");
        getInstance(ConversationBean.class).touch();

        // the request does not return an invalidated session anymore, so the session context is not kept until its end
        ((SessionRequest) event.getServletRequest()).session = null;
        service.endContext(SessionScoped.class, session);
        assertEvents("session destroyed", 1);
        service.endContext(ConversationScoped.class, session);
        service.endContext(RequestScoped.class, event);

        assertEvents("conversation before destroyed", 1);
        assertEvents("conversation bean", 1);
        assertEvents("conversation destroyed", 1);
        assertEvents("session bean", 1);
        assertEvents("session destroyed", 1);
    }

    @Test
    public void invalidatedSessionStillDestroysOtherConversations()
    {
        startConversation("first");
        final ServletRequestEvent event = startRequest();
        getInstance(SessionBean.class).touch();
        getInstance(Conversation.class).begin("second");
        getInstance(ConversationBean.class).touch();

        service.endContext(SessionScoped.class, session);
        service.endContext(ConversationScoped.class, session);
        service.endContext(RequestScoped.class, event);

        assertEvents("conversation before destroyed", 2);
        assertEvents("conversation bean", 2);
        assertEvents("conversation destroyed", 2);
    }

    @Test
    public void endingATransientConversationDoesNotCreateASession()
    {
        final ServletRequestEvent event = startRequest();
        getInstance(ConversationBean.class).touch();

        final SessionRequest request = (SessionRequest) event.getServletRequest();
        request.session = null;
        service.endContext(SessionScoped.class, session);
        request.session = new MockHttpSession();
        service.endContext(ConversationScoped.class, session);

        assertNull(service.getSessionContext(false));
        assertEvents("conversation destroyed", 1);
        service.endContext(RequestScoped.class, event);
        assertEvents("conversation destroyed", 1);
    }

    private ServletRequestEvent startRequest()
    {
        final ServletRequestEvent event = new ServletRequestEvent(new MockServletContext(), new SessionRequest(session));
        service.startContext(RequestScoped.class, event);
        return event;
    }

    private Conversation startConversation(final String id)
    {
        final ServletRequestEvent event = startRequest();
        getInstance(SessionBean.class).touch();
        getInstance(Conversation.class).begin(id);
        getInstance(ConversationBean.class).touch();
        final Conversation conversation = service.getConversationContext(false, true).getConversation();
        service.endContext(RequestScoped.class, event);
        EVENTS.clear();
        return conversation;
    }

    private void assertFails(final Runnable invocation)
    {
        try
        {
            invocation.run();
        }
        catch (final IllegalStateException expected)
        {
            assertEquals("observer failed", expected.getMessage());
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

    public static class Observers
    {
        public void beforeRequest(@Observes @BeforeDestroyed(RequestScoped.class) final Object payload)
        {
            before(RequestScoped.class, "request");
        }

        public void request(@Observes @Destroyed(RequestScoped.class) final Object payload)
        {
            EVENTS.add("request destroyed");
        }

        public void beforeSession(@Observes @BeforeDestroyed(SessionScoped.class) final Object payload)
        {
            before(SessionScoped.class, "session");
        }

        public void session(@Observes @Destroyed(SessionScoped.class) final Object payload)
        {
            EVENTS.add("session destroyed");
        }

        public void beforeConversation(@Observes @BeforeDestroyed(ConversationScoped.class) final Object payload)
        {
            before(ConversationScoped.class, "conversation");
        }

        public void conversation(@Observes @Destroyed(ConversationScoped.class) final Object payload)
        {
            EVENTS.add("conversation destroyed");
        }

        public void singleton(@Observes @Destroyed(Singleton.class) final Object payload)
        {
            EVENTS.add("singleton destroyed");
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

    @ConversationScoped
    public static class ConversationBean implements Serializable
    {
        public void touch()
        {
            // creates the instance
        }

        @PreDestroy
        public void destroy()
        {
            EVENTS.add("conversation bean");
        }
    }

    private static final class ExpiredSession extends MockHttpSession
    {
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

    private static final class SessionRequest extends MockServletRequest
    {
        private final Map<String, Object> attributes = new HashMap<>();
        private HttpSession session;

        private SessionRequest(final HttpSession session)
        {
            this.session = session;
        }

        @Override
        public Object getAttribute(final String name)
        {
            return attributes.get(name);
        }

        @Override
        public void setAttribute(final String name, final Object value)
        {
            attributes.put(name, value);
        }

        @Override
        public void removeAttribute(final String name)
        {
            attributes.remove(name);
        }

        @Override
        public HttpSession getSession()
        {
            return session;
        }

        @Override
        public HttpSession getSession(final boolean create)
        {
            return session;
        }
    }
}
