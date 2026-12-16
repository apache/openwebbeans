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
package org.superbiz.beans;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.RequestScoped;

@RequestScoped
public class AsyncRequestBean
{
    private static final ConcurrentMap<String, Destruction> DESTRUCTIONS = new ConcurrentHashMap<>();

    private final String id = UUID.randomUUID().toString();
    private final Destruction destruction = new Destruction();

    public String getId()
    {
        DESTRUCTIONS.putIfAbsent(id, destruction);
        return id;
    }

    public int getDestructionCount()
    {
        return destruction.count.get();
    }

    public void requestListenerNotified()
    {
        destruction.listenerNotified = true;
    }

    @PreDestroy
    public void destroy()
    {
        destruction.count.incrementAndGet();
        destruction.finished.countDown();
    }

    public static int awaitDestruction(final String id) throws InterruptedException
    {
        final Destruction destruction = DESTRUCTIONS.get(id);
        if (destruction == null)
        {
            throw new IllegalStateException("Unknown request bean: " + id);
        }
        if (!destruction.finished.await(10, TimeUnit.SECONDS))
        {
            throw new IllegalStateException("Request bean was not destroyed: " + id);
        }
        DESTRUCTIONS.remove(id, destruction);
        if (!destruction.listenerNotified)
        {
            throw new IllegalStateException("Request context was not available to the destruction listener: " + id);
        }
        return destruction.count.get();
    }

    private static class Destruction
    {
        private final AtomicInteger count = new AtomicInteger();
        private final CountDownLatch finished = new CountDownLatch(1);
        private boolean listenerNotified;
    }
}
