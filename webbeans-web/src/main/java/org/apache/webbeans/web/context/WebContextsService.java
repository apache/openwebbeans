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
package org.apache.webbeans.web.context;

import org.apache.webbeans.annotation.BeforeDestroyedLiteral;
import org.apache.webbeans.annotation.DestroyedLiteral;
import org.apache.webbeans.annotation.InitializedLiteral;
import org.apache.webbeans.config.OWBLogConst;
import org.apache.webbeans.config.OpenWebBeansConfiguration;
import org.apache.webbeans.config.WebBeansContext;
import org.apache.webbeans.context.AbstractContext;
import org.apache.webbeans.context.AbstractContextsService;
import org.apache.webbeans.context.ApplicationContext;
import org.apache.webbeans.context.ConversationContext;
import org.apache.webbeans.context.DependentContext;
import org.apache.webbeans.context.SessionContext;
import org.apache.webbeans.context.SingletonContext;
import org.apache.webbeans.conversation.ConversationManager;
import org.apache.webbeans.el.ELContextStore;
import org.apache.webbeans.intercept.SessionScopedBeanInterceptorHandler;
import org.apache.webbeans.logger.WebBeansLoggerFacade;
import org.apache.webbeans.intercept.RequestScopedBeanInterceptorHandler;
import org.apache.webbeans.util.ExceptionUtil;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.ContextException;
import jakarta.enterprise.context.ConversationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.context.SessionScoped;
import jakarta.enterprise.context.spi.Context;
import jakarta.inject.Singleton;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestEvent;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.lang.annotation.Annotation;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Web container {@link org.apache.webbeans.spi.ContextsService}
 * implementation.
 */
public class WebContextsService extends AbstractContextsService
{
    /**Logger instance*/
    private static final Logger logger = WebBeansLoggerFacade.getLogger(WebContextsService.class);

    private static final String OWB_SESSION_CONTEXT_ATTRIBUTE_NAME = "openWebBeansSessionContext";

    /**
     * TODO implement later: optional immediate destroy
     */
    private final boolean destroySessionImmediately = false;

    /**
     * A single applicationContext
     */
    protected ApplicationContext applicationContext;

    protected SingletonContext singletonContext;

    /** One association per thread; the contexts themselves belong to the servlet request. */
    private final ThreadLocal<RequestBinding> currentBinding = new ThreadLocal<>();

    // A cross-context dispatch can expose the same request to several OWB applications.
    private final String requestStateAttribute = WebContextsService.class.getName() + '.' + UUID.randomUUID();

    private static final class ContextState
    {
        // A conversation in the session must not retain the request or its contexts.
        private final Object conversationOwner;
        private volatile ServletRequestContext requestContext;
        private volatile SessionContext sessionContext;
        private volatile ConversationContext conversationContext;
        private final AtomicBoolean destroyed = new AtomicBoolean();

        private ContextState(final boolean servletRequest)
        {
            conversationOwner = servletRequest ? new Object() : null;
        }
    }

    /**
     * A dispatch-thread association. Closing it releases thread-owned caches, not beans.
     * Instances must be closed on the thread which opened them, in reverse order.
     */
    public final class RequestBinding implements AutoCloseable
    {
        private final ContextState state;
        private final RequestBinding previous;
        private final boolean dispatch;
        private boolean closed;

        private RequestBinding(final ContextState state, final RequestBinding previous, final boolean dispatch)
        {
            this.state = state;
            this.previous = previous;
            this.dispatch = dispatch;
        }

        @Override
        public void close()
        {
            if (closed)
            {
                return;
            }
            closed = true;
            if (state == null || (state.destroyed.get() && currentBinding.get() != this))
            {
                return;
            }

            final boolean nested = previous != null && previous.dispatch && previous.state == state && !state.destroyed.get();
            try
            {
                if (!nested)
                {
                    clearThreadCaches();
                }
            }
            finally
            {
                restoreBinding(previous, nested ? null : state);
            }
        }
    }
    
    private void restoreBinding(RequestBinding enclosing, final ContextState excluded)
    {
        while (enclosing != null && (enclosing.closed || enclosing.state == excluded || enclosing.state.destroyed.get()))
        {
            enclosing = enclosing.previous;
        }
        if (enclosing == null)
        {
            currentBinding.remove();
        }
        else
        {
            currentBinding.set(enclosing);
        }
    }

    /**Current dependent context*/
    protected DependentContext dependentContext;

    /**Conversation context manager*/
    protected final ConversationManager conversationManager;

    protected Boolean eagerSessionInitialisation;
    protected Pattern eagerSessionPattern;


    /**
     * Creates a new instance.
     */
    public WebContextsService(WebBeansContext webBeansContext)
    {
        super(webBeansContext);
        conversationManager = webBeansContext.getConversationManager();

        applicationContext = new ApplicationContext();
        applicationContext.setActive(true);

        //Dependent context is always active
        dependentContext = new DependentContext();
        dependentContext.setActive(true);

        configureEagerSessionInitialisation(webBeansContext);
    }

    protected void configureEagerSessionInitialisation(WebBeansContext webBeansContext)
    {
        String val = webBeansContext.getOpenWebBeansConfiguration().getProperty(OpenWebBeansConfiguration.EAGER_SESSION_INITIALISATION);
        if (val == null || val.isEmpty() || "false".equalsIgnoreCase(val))
        {
            eagerSessionInitialisation = Boolean.FALSE;
            logger.fine("EagerSessionInitialisation is configured to FALSE (Session will get created lazily on first use)");
        }
        else if ("true".equalsIgnoreCase(val))
        {
            eagerSessionInitialisation = Boolean.TRUE;
            logger.fine("EagerSessionInitialisation is configured to TRUE (Session will get created at the beginning of a request)");
        }
        else
        {
            logger.fine("EagerSessionInitialisation used for all URIs with RegExp " + val);
            eagerSessionPattern = Pattern.compile(val);
        }
    }

    /**
     * Removes the ThreadLocals from the ThreadMap to prevent memory leaks.
     */
    public void removeThreadLocals()
    {
        try
        {
            clearThreadCaches();
        }
        finally
        {
            currentBinding.remove();
        }
    }

    private void clearThreadCaches()
    {
        try
        {
            final ELContextStore store = ELContextStore.getInstance(false);
            if (store != null)
            {
                store.destroyELContextStore();
            }
        }
        finally
        {
            RequestScopedBeanInterceptorHandler.removeThreadLocals();
            SessionScopedBeanInterceptorHandler.removeThreadLocals();
        }
    }

    /**
     * Associate the retained request state for one filter-chain invocation.
     * No lifecycle event is fired and no state is copied between threads.
     * This does not propagate CDI contexts into application-created tasks.
     */
    public RequestBinding bindRequest(final ServletRequest request)
    {
        final ContextState state = (ContextState) request.getAttribute(requestStateAttribute);
        if (state == null || state.destroyed.get())
        {
            // The legacy lifecycle filter or a custom integration can own this request.
            return new RequestBinding(null, null, true);
        }
        final RequestBinding previous = currentBinding.get();
        if (previous != null && previous.state != state)
        {
            clearThreadCaches();
        }
        final RequestBinding binding = new RequestBinding(state, previous, true);
        currentBinding.set(binding);
        return binding;
    }

    /**
     * Restore the association before request-destruction listeners run.
     * The lifecycle owner must subsequently end the request and remove thread locals.
     */
    public void associateRequest(final ServletRequest request)
    {
        final ContextState state = (ContextState) request.getAttribute(requestStateAttribute);
        if (state != null && !state.destroyed.get())
        {
            final RequestBinding previous = currentBinding.get();
            if (previous == null || previous.state != state)
            {
                clearThreadCaches();
                currentBinding.set(new RequestBinding(state, previous, false));
            }
        }
    }

    private ContextState getState(final boolean create)
    {
        final RequestBinding binding = currentBinding.get();
        if (binding != null)
        {
            return binding.state;
        }
        if (!create)
        {
            return null;
        }
        final ContextState state = new ContextState(false);
        currentBinding.set(new RequestBinding(state, null, false));
        return state;
    }


    /**
     * {@inheritDoc}
     */
    @Override
    public void init(Object initializeObject)
    {
        //Start signelton context
        startContext(Singleton.class, initializeObject);

        //Start application context
        startContext(ApplicationScoped.class, initializeObject);
    }
    
    /**
     * {@inheritDoc}
     */
    @Override
    public void destroy(Object destroyObject)
    {
        // a failing context must not keep the remaining ones alive
        ExceptionUtil.runAll(
            () -> destroyState(getState(false)),
            this::removeThreadLocals,
            () ->
            {
                try
                {
                    destroyContext(singletonContext);
                }
                finally
                {
                    singletonContext = null;
                }
            },
            () -> destroyContext(applicationContext),
            () ->
            {
                if (applicationContext != null)
                {
                    applicationContext.destroySystemBeans();
                }
            });
    }

    private void destroyState(final ContextState state)
    {
        if (state == null)
        {
            return;
        }
        try
        {
            ExceptionUtil.runAll(
                () -> destroyContext(state.requestContext),
                () -> destroyContext(state.sessionContext),
                () -> destroyContext(state.conversationContext));
        }
        finally
        {
            state.requestContext = null;
            state.sessionContext = null;
            state.conversationContext = null;
        }
    }

    private static void destroyContext(final AbstractContext context)
    {
        if (context != null)
        {
            context.destroy();
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void endContext(Class<? extends Annotation> scopeType, Object endParameters)
    {        
        if(scopeType.equals(RequestScoped.class))
        {
            destroyRequestContext(endParameters);
        }
        else if(scopeType.equals(SessionScoped.class))
        {
            destroySessionContext(endParameters);
        }
        else if(scopeType.equals(ApplicationScoped.class))
        {
            destroyApplicationContext(endParameters);
        }
        else if(supportsConversation && scopeType.equals(ConversationScoped.class))
        {
            destroyConversationContext();
        }
        else if(scopeType.equals(Dependent.class))
        {
            //Do nothing
            return;
        }
        else if (scopeType.equals(Singleton.class))
        {
            destroySingletonContext(endParameters);
        }
        else
        {
            logger.warning("CDI-OpenWebBeans container does not support context scope "
                    + scopeType.getSimpleName()
                    + ". Scopes @Dependent, @RequestScoped, @ApplicationScoped and @Singleton are supported scope types");
        }
    }

    @Override
    public Context getCurrentContext(Class<? extends Annotation> scopeType, boolean createIfNotExists)
    {
        if(scopeType.equals(RequestScoped.class))
        {
            return getRequestContext(createIfNotExists);
        }

        if(scopeType.equals(SessionScoped.class))
        {
            return getSessionContext(createIfNotExists);
        }

        if (scopeType.equals(ConversationScoped.class))
        {
            return getConversationContext(createIfNotExists, false);
        }

        return getCurrentContext(scopeType);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Context getCurrentContext(Class<? extends Annotation> scopeType)
    {
        if(scopeType.equals(RequestScoped.class))
        {
            return getRequestContext(false);
        }
        else if(scopeType.equals(SessionScoped.class))
        {
            // session gets created lazily, so we need to force the creation
            return getSessionContext(true);
        }
        else if(scopeType.equals(ApplicationScoped.class))
        {
            return applicationContext;
        }
        else if(scopeType.equals(ConversationScoped.class))
        {
            return getConversationContext(true, false);
        }
        else if(scopeType.equals(Dependent.class))
        {
            return dependentContext;
        }
        else if (scopeType.equals(Singleton.class))
        {
            return singletonContext;
        }

        return null;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void startContext(Class<? extends Annotation> scopeType, Object startParameter) throws ContextException
    {
        if (scopeType.equals(RequestScoped.class))
        {
            initRequestContext(startParameter);
        }
        else if (scopeType.equals(SessionScoped.class))
        {
            initSessionContext(startParameter);
        }
        else if (scopeType.equals(ApplicationScoped.class))
        {
            initApplicationContext(startParameter);
        }
        else if (supportsConversation && scopeType.equals(ConversationScoped.class))
        {
            initConversationContext(startParameter);
        }
        else if (scopeType.equals(Dependent.class))
        {
            //Do nothing
            return;
        }
        else if (scopeType.equals(Singleton.class))
        {
            initSingletonContext(startParameter);
        }
        else
        {
            logger.warning("CDI-OpenWebBeans container does not support context scope "
                    + scopeType.getSimpleName()
                    + ". Scopes @Dependent, @RequestScoped, @ApplicationScoped and @Singleton are supported scope types");
        }
    }

    /**
     * Initialize requext context with the given request object.
     * @param startupObject http servlet request event or system specific payload
     */
    protected void initRequestContext(final Object startupObject)
    {
        final ServletRequest servletRequest = startupObject instanceof ServletRequestEvent
                ? ((ServletRequestEvent) startupObject).getServletRequest() : null;
        final RequestBinding previous = currentBinding.get();
        if (servletRequest != null)
        {
            final ContextState existing = (ContextState) servletRequest.getAttribute(requestStateAttribute);
            if (existing != null)
            {
                if (!existing.destroyed.get() && (previous == null || previous.state != existing))
                {
                    clearThreadCaches();
                    currentBinding.set(new RequestBinding(existing, previous, false));
                }
                return;
            }
        }
        final ServletRequestContext requestContext = new ServletRequestContext();
        requestContext.setActive(true);
        final ContextState state = servletRequest != null || previous == null
                ? new ContextState(servletRequest != null) : previous.state;
        if (previous != null && previous.state != state)
        {
            clearThreadCaches();
        }
        currentBinding.set(new RequestBinding(state, previous, false));
        state.destroyed.set(false);
        state.requestContext = requestContext;
        try
        {
            if (servletRequest != null)
            {
                servletRequest.setAttribute(requestStateAttribute, state);
                if (servletRequest instanceof HttpServletRequest)
                {
                    final HttpServletRequest request = (HttpServletRequest) servletRequest;
                    requestContext.setServletRequest(request);
                    if (shouldEagerlyInitializeSession(request))
                    {
                        request.getSession(true);
                    }
                }
            }
            if (shouldFireRequestLifecycleEvents())
            {
                webBeansContext.getBeanManagerImpl().fireContextLifecyleEvent(
                        servletRequest != null ? servletRequest : new Object(), InitializedLiteral.INSTANCE_REQUEST_SCOPED);
            }
        }
        catch (final RuntimeException | Error failure)
        {
            try
            {
                destroyRequestContext(startupObject);
            }
            catch (final RuntimeException | Error cleanupFailure)
            {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    protected boolean shouldEagerlyInitializeSession(HttpServletRequest request)
    {
        if (eagerSessionPattern != null)
        {
            String requestURI = request.getRequestURI();
            Matcher matcher = eagerSessionPattern.matcher(requestURI);
            return matcher.matches();
        }
        return eagerSessionInitialisation;
    }

    /**
     * Destroys the request context and all of its components. 
     * @param endObject http servlet request object or other payload
     */
    protected void destroyRequestContext(Object endObject)
    {
        final ServletRequest request = endObject instanceof ServletRequestEvent
                ? ((ServletRequestEvent) endObject).getServletRequest() : null;
        final RequestBinding previous = currentBinding.get();
        final ContextState state = request == null ? (previous == null ? null : previous.state)
                : (ContextState) request.getAttribute(requestStateAttribute);
        if (state == null || !state.destroyed.compareAndSet(false, true))
        {
            return;
        }

        if (previous != null && previous.state != state)
        {
            clearThreadCaches();
        }
        currentBinding.set(new RequestBinding(state, previous, false));
        try
        {
            final ServletRequestContext context = state.requestContext;
            if (context != null)
            {
                destroyRequestContext(state, endObject);
            }
        }
        finally
        {
            try
            {
                if (state.conversationContext != null && state.conversationOwner != null)
                {
                    state.conversationContext.getConversation().releaseRequest(state.conversationOwner);
                }
            }
            finally
            {
                state.requestContext = null;
                state.conversationContext = null;
                state.sessionContext = null;
                try
                {
                    try
                    {
                        if (request != null)
                        {
                            request.removeAttribute(requestStateAttribute);
                        }
                    }
                    finally
                    {
                        clearThreadCaches();
                    }
                }
                finally
                {
                    restoreBinding(previous, state);
                }
            }
        }
    }

    private void destroyRequestContext(final ContextState state, final Object endObject)
    {
        final ServletRequestContext context = state.requestContext;
        final Object payload = endObject instanceof ServletRequestEvent
                ? ((ServletRequestEvent) endObject).getServletRequest() : new Object();
        final boolean fireEvents = shouldFireRequestLifecycleEvents();
        try
        {
            try
            {
                if (supportsConversation)
                {
                    destroyOutdatedConversations(state.conversationContext);
                }
            }
            finally
            {
                try
                {
                    destroyPropagatedSessionContext(context);
                }
                finally
                {
                    if (fireEvents)
                    {
                        webBeansContext.getBeanManagerImpl().fireContextLifecyleEvent(
                                payload, BeforeDestroyedLiteral.INSTANCE_REQUEST_SCOPED);
                    }
                }
            }
        }
        finally
        {
            try
            {
                context.destroy();
            }
            finally
            {
                if (fireEvents)
                {
                    webBeansContext.getBeanManagerImpl().fireContextLifecyleEvent(
                            payload, DestroyedLiteral.INSTANCE_REQUEST_SCOPED);
                }
            }
        }
    }

    private void destroyPropagatedSessionContext(final ServletRequestContext context)
    {
        final SessionContext sessionContext = context.getPropagatedSessionContext();
        if (sessionContext == null)
        {
            return;
        }
        Object payload = null;
        if (context.getServletRequest() != null)
        {
            payload = context.getHttpSession();
            if (payload == null)
            {
                // In Tomcat this can be null after invalidate().
                payload = context.getServletRequest().getSession(false);
            }
        }
        if (payload == null)
        {
            payload = new Object();
        }
        try
        {
            webBeansContext.getBeanManagerImpl().fireContextLifecyleEvent(
                    payload, BeforeDestroyedLiteral.INSTANCE_SESSION_SCOPED);
        }
        finally
        {
            try
            {
                sessionContext.destroy();
            }
            finally
            {
                webBeansContext.getBeanManagerImpl().fireContextLifecyleEvent(
                        payload, DestroyedLiteral.INSTANCE_SESSION_SCOPED);
            }
        }
    }


    /**
     * Creates the session context at the session start.
     * @param startupObject HttpSession object
     */
    protected void initSessionContext(Object startupObject)
    {
        SessionContext currentSessionContext;

        HttpSession session = startupObject instanceof HttpSession ? (HttpSession) startupObject : null;

        if (session != null)
        {
            final ContextState state = getState(true);
            // we need to get it latest here to make sure we work on the same instance
            currentSessionContext = (SessionContext) session.getAttribute(OWB_SESSION_CONTEXT_ATTRIBUTE_NAME);

            if (currentSessionContext == null)
            {
                // no current context, so lets create a new one
                synchronized (session)
                {
                    currentSessionContext = (SessionContext) session.getAttribute(OWB_SESSION_CONTEXT_ATTRIBUTE_NAME);
                    if (currentSessionContext == null)
                    {
                        currentSessionContext = new SessionContext();
                        currentSessionContext.setActive(true);
                        
                        // init context before fire @Initialized(SessionScoped)
                        // so that SessionScoped beans are already available inside the observer
                        session.setAttribute(OWB_SESSION_CONTEXT_ATTRIBUTE_NAME, currentSessionContext);
                        state.sessionContext = currentSessionContext;
                        
                        webBeansContext.getBeanManagerImpl().fireContextLifecyleEvent(
                            session, InitializedLiteral.INSTANCE_SESSION_SCOPED);
                    }
                }
            }
            else
            {
                // we do that in any case.
                // This is needed to trigger delta-replication on most servers
                session.setAttribute(OWB_SESSION_CONTEXT_ATTRIBUTE_NAME, currentSessionContext);
                currentSessionContext.setActive(true);

                //Set thread local
                state.sessionContext = currentSessionContext;
            }
        }
    }

    /**
     * Destroys the session context and all of its components at the end of the
     * session. 
     * @param endObject http session object. Can be {@code null} or different object for non-http SessionContexts. Such a context only lives for one thread.
     */
    protected void destroySessionContext(Object endObject)
    {
        // Get current session context from ThreadLocal
        ContextState state = getState(false);
        SessionContext context = state == null ? null : state.sessionContext;
        HttpSession session = null;

        // whether the session is destroyed because it is expired
        boolean sessionIsExpiring = false;

        if (endObject instanceof HttpSession)
        {
            session = (HttpSession) endObject;
            if (context == null && session.getAttribute(OWB_SESSION_CONTEXT_ATTRIBUTE_NAME) != null)
            {
                if (!destroySessionImmediately)
                {
                    sessionIsExpiring = sessionIsExpiring(session);
                }

                // init in this case only attaches the existing session to the ThreadLocal
                if (state == null)
                {
                    state = getState(true);
                }
                initSessionContext(session);
                context = state.sessionContext;
            }
        }

        // Destroy context
        if (context != null && context.isActive())
        {
            // we need to mark the conversation to get destroyed at the end of the request
            ServletRequestContext requestContext = getRequestContext(true);

            if (destroySessionImmediately
                || requestContext == null || requestContext.getServletRequest() == null
                || requestContext.getServletRequest().getSession(false) == null
                || sessionIsExpiring)
            {
                destroySessionContext(state, context, session != null ? session : new Object());
            }
            else
            {
                requestContext.setPropagatedSessionContext(context);
                // this is to be spec compliant but depending the servlet container
                // it can be dangerous if sessions are pooled (ie you can fire a session used by another request)
                requestContext.setHttpSession(session);
            }
        }

        SessionScopedBeanInterceptorHandler.removeThreadLocals();
    }

    /**
     * An observer failure is propagated, but it neither keeps the beans alive nor the context associated.
     */
    private void destroySessionContext(final ContextState state, final SessionContext context, final Object payload)
    {
        try
        {
            webBeansContext.getBeanManagerImpl().fireContextLifecyleEvent(
                    payload, BeforeDestroyedLiteral.INSTANCE_SESSION_SCOPED);
        }
        finally
        {
            try
            {
                context.destroy();
            }
            finally
            {
                try
                {
                    webBeansContext.getBeanManagerImpl().fireContextLifecyleEvent(
                            payload, DestroyedLiteral.INSTANCE_SESSION_SCOPED);
                }
                finally
                {
                    state.sessionContext = null;
                    SessionScopedBeanInterceptorHandler.removeThreadLocals();
                }
            }
        }
    }

    /**
     * @return {@code true} if the sessino is currently expiring or has already expired
     */
    protected boolean sessionIsExpiring(HttpSession session)
    {
        int maxInactiveInterval = session.getMaxInactiveInterval();
        if (maxInactiveInterval > 0)
        {
            long inactiveSince = TimeUnit.MILLISECONDS.toSeconds(System.currentTimeMillis() - session.getLastAccessedTime());
            if (inactiveSince >= maxInactiveInterval)
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Creates the application context at the application startup 
     * @param startupObject servlet context object or other startup
     *
     */
    protected void initApplicationContext(Object startupObject)
    {
        if (applicationContext != null && !applicationContext.isDestroyed())
        {
            applicationContext.setActive(true);
            return;
        }

        ApplicationContext newApplicationContext = new ApplicationContext();
        newApplicationContext.setActive(true);

        if (applicationContext == null)
        {
            applicationContext = newApplicationContext;
        }
    }

    /**
     * Destroys the application context and all of its components at the end of
     * the application. 
     * @param endObject servlet context object or other payload
     */
    protected void destroyApplicationContext(Object endObject)
    {
        //Destroy context
        if(applicationContext != null && !applicationContext.isDestroyed())
        {
            ExceptionUtil.runAll(
                () -> webBeansContext.getBeanManagerImpl().fireContextLifecyleEvent(
                        endObject != null ? endObject : new Object(),
                        BeforeDestroyedLiteral.INSTANCE_APPLICATION_SCOPED),
                applicationContext::destroy,
                // this is needed to get rid of ApplicationScoped beans which are cached inside the proxies...
                () -> webBeansContext.getBeanManagerImpl().clearCacheProxies(),
                () -> webBeansContext.getBeanManagerImpl().fireContextLifecyleEvent(
                        endObject instanceof ServletContext ? endObject : new Object(),
                        DestroyedLiteral.INSTANCE_APPLICATION_SCOPED));
        }
    }
    
    /**
     * Initialize singleton context.
     * @param startupObject servlet context
     */
    protected void initSingletonContext(Object startupObject)
    {
        if (singletonContext != null)
        {
            return;
        }

        synchronized (this)
        {
            if (singletonContext == null)
            {
                singletonContext = new SingletonContext();
                singletonContext.setActive(true);
                Object payLoad = startupObject instanceof ServletContext
                    ? (ServletContext) startupObject : new Object();
                webBeansContext.getBeanManagerImpl().fireContextLifecyleEvent(
                    payLoad, InitializedLiteral.INSTANCE_SINGLETON_SCOPED);
            }
        }
    }
    
    /**
     * Destroy singleton context.
     * @param endObject servlet context or other payload
     */
    protected void destroySingletonContext(Object endObject)
    {
        if (singletonContext != null)
        {
            Object payload = endObject != null ? endObject : new Object();
            ExceptionUtil.runAll(
                () -> webBeansContext.getBeanManagerImpl().fireContextLifecyleEvent(
                        payload, BeforeDestroyedLiteral.INSTANCE_SINGLETON_SCOPED),
                singletonContext::destroy,
                () -> singletonContext = null,
                () -> webBeansContext.getBeanManagerImpl().fireContextLifecyleEvent(
                        payload, DestroyedLiteral.INSTANCE_SINGLETON_SCOPED));
        }
    }

    /**
     * Initialize conversation context.
     * @param startObject either a ServletRequest or a ConversationContext
     */
    protected void initConversationContext(Object startObject)
    {
        final ContextState state = getState(startObject instanceof ConversationContext);
        if (state == null || state.conversationContext != null)
        {
            return;
        }

        if (startObject instanceof ConversationContext)
        {
            ConversationContext context = (ConversationContext) startObject;
            context.setActive(true);
            state.conversationContext = context;
        }
    }

    /**
     * Destroy conversation context.
     */
    protected void destroyConversationContext()
    {
        final ContextState state = getState(false);
        if (state == null || state.conversationContext == null)
        {
            return;
        }

        final ConversationContext context = state.conversationContext;
        try
        {
            // not active anymore if it got destroyed with the session already
            if (context.isActive())
            {
                // otherwise a propagated session would destroy it again at the end of the request
                conversationManager.removeConversationFromStorage(context);
                conversationManager.destroyConversationContext(context);
            }
        }
        finally
        {
            if (state.conversationOwner != null)
            {
                context.getConversation().releaseRequest(state.conversationOwner);
            }
            state.conversationContext = null;
        }
    }

    @Override
    public Object getConversationRequestOwner()
    {
        final ContextState state = getState(false);
        return state == null ? null : state.conversationOwner;
    }

    
    /**
     * Get current request ctx.
     * @return request context
     */
    public ServletRequestContext getRequestContext(boolean create)
    {
        final ContextState state = getState(create);
        if (state == null)
        {
            return null;
        }
        if (state.requestContext == null && create)
        {
            initRequestContext(null);
        }
        return state.requestContext;
    }

    /**
     * Get current session ctx or lazily create one.
     * @return session context
     * @param forceCreate if {@code true} we will force creating a session if not yet exists.
     *                    if {@code false} we will only create a SessionContext if a HttpSession already exists
     */
    public SessionContext getSessionContext(boolean forceCreate)
    {
        final ContextState state = getState(false);
        if (state == null)
        {
            return null;
        }
        if (state.sessionContext == null && forceCreate)
        {
            lazyStartSessionContext(true, state);
        }
        return state.sessionContext;
    }

    /**
     * Get current conversation ctx.
     * @return conversation context
     */
    public ConversationContext getConversationContext(boolean create, boolean ignoreProblems)
    {
        final ContextState state = getState(false);
        if (state == null)
        {
            return null;
        }
        ConversationContext conversationContext = state.conversationContext;
        if (conversationContext == null && create)
        {
            SessionContext sessionContext = getSessionContext(true);

            if (sessionContext != null)
            {
                conversationContext = conversationManager.getConversationContext(sessionContext);
                state.conversationContext = conversationContext;

                if (conversationContext.getConversation().isTransient())
                {
                    webBeansContext.getBeanManagerImpl().fireContextLifecyleEvent(
                        conversationManager.getLifecycleEventPayload(conversationContext),
                        InitializedLiteral.INSTANCE_CONVERSATION_SCOPED);
                }


                if (!ignoreProblems && conversationContext.getConversation().getProblemDuringCreation() != null)
                {
                    throw conversationContext.getConversation().getProblemDuringCreation();
                }
            }
        }

        return conversationContext;
    }


    /**
     * Try to lazily start the sessionContext.
     * First we try to find a real HttpSession and create the SessionContext in there.
     * If this is not possible and the {@param allowSynthecticSession} is {@code true} then
     * we will
     * @param createSession if {@code false} then we will only create a SessionContext if a HttpSession already exists
     */
    private void lazyStartSessionContext(final boolean createSession, final ContextState state)
    {

        if (logger.isLoggable(Level.FINE))
        {
            logger.log(Level.FINE, ">lazyStartSessionContext");
        }

        ServletRequestContext requestContext = state.requestContext;
        if (requestContext == null)
        {
            if (createSession)
            {
                logger.log(Level.WARNING, "Could NOT lazily initialize session context because NO active request context");
            }
            return;
        }

        HttpServletRequest servletRequest = requestContext.getServletRequest();
        // this could be null if there is no active request context
        if (servletRequest != null)
        {
            try
            {
                HttpSession currentSession = servletRequest.getSession(createSession);
                if (currentSession != null)
                {
                    initSessionContext(currentSession);

                    if (logger.isLoggable(Level.FINE))
                    {
                        logger.log(Level.FINE, "Lazy SESSION context initialization SUCCESS");
                    }

                    return;
                }
            }
            catch (Exception e)
            {
                logger.log(Level.SEVERE, WebBeansLoggerFacade.constructMessage(OWBLogConst.ERROR_0013,
                        Objects.requireNonNullElse(e.getMessage(), e.toString())), e);
            }
        }
    }

}
