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
package org.superbiz;

import java.io.IOException;

import jakarta.enterprise.inject.spi.CDI;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequestEvent;
import jakarta.servlet.ServletRequestListener;
import jakarta.servlet.annotation.WebListener;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.superbiz.beans.AsyncRequestBean;

@WebServlet(urlPatterns = "/async/*", asyncSupported = true)
public class AsyncServlet extends HttpServlet
{
    private static final long serialVersionUID = 1L;

    private static final String STEP = AsyncServlet.class.getName() + ".step";
    private static final String TRACE = AsyncServlet.class.getName() + ".trace";
    private static final String TIMED_OUT = AsyncServlet.class.getName() + ".timedOut";

    private AsyncRequestBean bean;

    @Override
    public void init() throws ServletException
    {
        // Plain Tomcat does not inject servlet instances; keep the contextual proxy across dispatches.
        bean = CDI.current().select(AsyncRequestBean.class).get();
    }


    @Override
    protected void doGet(final HttpServletRequest request, final HttpServletResponse response)
            throws ServletException, IOException
    {
        response.setContentType("text/plain");
        if ("/destroyed".equals(request.getPathInfo()))
        {
            try
            {
                response.getWriter().print(AsyncRequestBean.awaitDestruction(request.getParameter("id")));
            }
            catch (final InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new ServletException(e);
            }
            return;
        }

        final boolean initial = request.getDispatcherType() == DispatcherType.REQUEST;
        if (initial)
        {
            request.setAttribute(TRACE, new StringBuilder());
            request.setAttribute(STEP, 0);
        }
        final StringBuilder trace = (StringBuilder) request.getAttribute(TRACE);
        record(trace, request.getDispatcherType().name());

        if ("/complete".equals(request.getPathInfo()))
        {
            final AsyncContext async = request.startAsync();
            async.complete();
            // complete() must not destroy the context while this service invocation is still using it.
            record(trace, "AFTER_COMPLETE");
            response.getWriter().print(trace);
        }
        else if ("/background-complete".equals(request.getPathInfo()))
        {
            final AsyncContext async = request.startAsync();
            response.getWriter().print(trace);
            async.start(async::complete);
        }
        else if (("/timeout".equals(request.getPathInfo()) || "/error".equals(request.getPathInfo())) && initial)
        {
            final AsyncContext async = request.startAsync();
            async.addListener(new AsyncListener()
            {
                @Override
                public void onTimeout(final AsyncEvent event)
                {
                    request.setAttribute(TIMED_OUT, Boolean.TRUE);
                    // No CDI access on a container callback: the ASYNC dispatch must reattach the context.
                    event.getAsyncContext().dispatch();
                }

                @Override
                public void onComplete(final AsyncEvent event)
                {
                    // Request destruction is checked independently by the HTTP test.
                }

                @Override
                public void onError(final AsyncEvent event) throws IOException
                {
                    response.reset();
                    response.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
                    response.getWriter().print(trace);
                    response.flushBuffer();
                    event.getAsyncContext().complete();
                }

                @Override
                public void onStartAsync(final AsyncEvent event)
                {
                    // The timeout scenario has only one async cycle.
                }
            });
            if ("/error".equals(request.getPathInfo()))
            {
                async.setTimeout(10000);
                throw new ServletException("Expected async servlet failure");
            }
            else
            {
                async.setTimeout(1);
            }
        }
        else if ("/timeout".equals(request.getPathInfo()))
        {
            if (!Boolean.TRUE.equals(request.getAttribute(TIMED_OUT)))
            {
                throw new ServletException("Redispatched without an async timeout");
            }
            response.getWriter().print(trace);
        }
        else
        {
            final int step = (Integer) request.getAttribute(STEP);
            final int cycles = Integer.parseInt(request.getParameter("cycles"));
            if (step < cycles)
            {
                request.setAttribute(STEP, step + 1);
                final AsyncContext async = request.startAsync();
                async.setTimeout(10000);
                // The Servlet contract defers this dispatch until the current service invocation returns.
                async.dispatch();
            }
            else
            {
                response.getWriter().print(trace);
            }
        }
    }

    private void record(final StringBuilder trace, final String phase) throws ServletException
    {
        final String id = bean.getId();
        if (bean.getDestructionCount() != 0)
        {
            throw new ServletException("Request bean destroyed before dispatch exit: " + id);
        }
        trace.append(phase).append(':').append(id).append('\n');
    }

    @WebListener
    public static class RequestListener implements ServletRequestListener
    {
        @Override
        public void requestDestroyed(final ServletRequestEvent event)
        {
            if (event.getServletRequest().getAttribute(TRACE) != null)
            {
                CDI.current().select(AsyncRequestBean.class).get().requestListenerNotified();
            }
        }
    }
}
