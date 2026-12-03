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
package org.apache.openwebbeans.web.it;

import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServletResponse;

import org.apache.http.impl.client.DefaultHttpClient;
import org.apache.http.params.HttpConnectionParams;
import org.junit.Assert;
import org.junit.Test;

public class AsyncRequestScopedIT extends OwbITBase
{
    private static final Pattern LINES = Pattern.compile("\\R");

    @Test
    public void preservesRequestBeanAcrossAsyncDispatch() throws Exception
    {
        checkLifecycle("/async/dispatch?cycles=1", "REQUEST", "ASYNC");
    }

    @Test
    public void preservesRequestBeanAcrossRepeatedAsyncCycles() throws Exception
    {
        checkLifecycle("/async/dispatch?cycles=3", "REQUEST", "ASYNC", "ASYNC", "ASYNC");
    }

    @Test
    public void completeBeforeServiceReturnsKeepsRequestBeanAlive() throws Exception
    {
        checkLifecycle("/async/complete", "REQUEST", "AFTER_COMPLETE");
    }

    @Test
    public void timeoutDispatchReattachesOriginalRequestBean() throws Exception
    {
        checkLifecycle("/async/timeout", "REQUEST", "ASYNC");
    }

    @Test
    public void errorCallbackCompletesAndDestroysOriginalRequestBean() throws Exception
    {
        checkLifecycle("/async/error", HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "REQUEST");
    }

    @Test
    public void backgroundCompletionDestroysOriginalRequestBean() throws Exception
    {
        checkLifecycle("/async/background-complete", "REQUEST");
    }

    private void checkLifecycle(final String path, final String... phases) throws Exception
    {
        checkLifecycle(path, HttpServletResponse.SC_OK, phases);
    }

    private void checkLifecycle(final String path, final int status, final String... phases) throws Exception
    {
        final DefaultHttpClient client = new DefaultHttpClient();
        HttpConnectionParams.setConnectionTimeout(client.getParams(), 10000);
        HttpConnectionParams.setSoTimeout(client.getParams(), 20000);
        try
        {
            final String firstId = checkRequest(client, path, status, phases);
            // A second independent async request must not inherit a cached request-scoped instance.
            final String secondId = checkRequest(client, path, status, phases);
            Assert.assertNotEquals("Separate HTTP requests reused a request bean", firstId, secondId);
        }
        finally
        {
            client.getConnectionManager().shutdown();
        }
    }

    private String checkRequest(final DefaultHttpClient client, final String path, final int status, final String[] phases)
            throws Exception
    {
        final String body = httpGet(client, path, status);
        final String[] lines = LINES.split(body);
        Assert.assertEquals("Unexpected dispatch trace: " + body, phases.length, lines.length);
        String id = null;
        for (int i = 0; i < phases.length; i++)
        {
            final String prefix = phases[i] + ':';
            Assert.assertTrue("Unexpected dispatch: " + lines[i], lines[i].startsWith(prefix));
            final String currentId = lines[i].substring(prefix.length());
            Assert.assertFalse("Missing request bean identity", currentId.isEmpty());
            if (id == null)
            {
                id = currentId;
            }
            else
            {
                Assert.assertEquals("Request bean changed across async lifecycle: " + body, id, currentId);
            }
        }

        // The response can arrive before requestDestroyed. Wait on @PreDestroy, not timing or polling.
        Assert.assertEquals("Request bean must be destroyed exactly once", "1",
                httpGet(client, "/async/destroyed?id=" + id, HttpServletResponse.SC_OK));
        return id;
    }
}
