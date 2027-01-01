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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.List;

import jakarta.enterprise.context.spi.Contextual;
import jakarta.enterprise.context.spi.CreationalContext;

import org.apache.webbeans.context.RequestContext;
import org.apache.webbeans.test.AbstractUnitTest;
import org.junit.Test;

public class FailingDestroyTest extends AbstractUnitTest
{
    @Test
    public void allInstancesAreDestroyedAfterAFailure()
    {
        startContainer();
        final RequestContext context = new RequestContext();
        context.setActive(true);
        final List<RuntimeException> failures = new ArrayList<>();
        final List<Contextual<Object>> contextuals = new ArrayList<>();
        for (int i = 0; i < 3; i++)
        {
            final Contextual<Object> contextual = new FailingContextual(failures);
            contextuals.add(contextual);
            context.get(contextual, getBeanManager().createCreationalContext(contextual));
        }

        try
        {
            context.destroy();
            fail("The failure must be propagated");
        }
        catch (final RuntimeException e)
        {
            assertEquals(3, failures.size());
            assertSame(failures.get(0), e);
            assertEquals(2, e.getSuppressed().length);
        }

        assertFalse(context.isActive());
        context.setActive(true);
        contextuals.forEach(contextual -> assertNull(context.get(contextual)));
    }

    private static final class FailingContextual implements Contextual<Object>
    {
        private final List<RuntimeException> failures;

        private FailingContextual(final List<RuntimeException> failures)
        {
            this.failures = failures;
        }

        @Override
        public Object create(final CreationalContext<Object> creationalContext)
        {
            return new Object();
        }

        @Override
        public void destroy(final Object instance, final CreationalContext<Object> creationalContext)
        {
            final RuntimeException failure = new IllegalStateException("destroy failed");
            failures.add(failure);
            throw failure;
        }
    }
}
