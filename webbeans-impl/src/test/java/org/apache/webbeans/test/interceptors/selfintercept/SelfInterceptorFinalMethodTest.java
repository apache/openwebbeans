/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.webbeans.test.interceptors.selfintercept;

import jakarta.enterprise.context.Dependent;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.InvocationContext;

import org.apache.webbeans.test.AbstractUnitTest;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * A bean with its own {@code @AroundInvoke} method and final methods must deploy:
 * the final methods cannot be intercepted, the other methods still are.
 */
public class SelfInterceptorFinalMethodTest extends AbstractUnitTest
{
    @Test
    public void testFinalMethodOfSelfInterceptedBean()
    {
        startContainer(SelfInterceptedBean.class);

        SelfInterceptedBean bean = getInstance(SelfInterceptedBean.class);
        assertEquals("intercepted:hello", bean.hello());
        assertEquals("final", bean.finalMethod());
    }

    @Test
    public void testInheritedFinalMethodAndAroundInvoke()
    {
        startContainer(SelfInterceptedSubBean.class);

        SelfInterceptedSubBean bean = getInstance(SelfInterceptedSubBean.class);
        assertEquals("intercepted:hello", bean.hello());
        assertEquals("final", bean.finalMethod());
        assertEquals("final", bean.inheritedFinalMethod());
    }

    @Dependent
    public static class SelfInterceptedBean
    {
        public String hello()
        {
            return "hello";
        }

        public final String finalMethod()
        {
            return "final";
        }

        @AroundInvoke
        private Object intercept(InvocationContext context) throws Exception
        {
            return "intercepted:" + context.proceed();
        }
    }

    public abstract static class SelfInterceptedBase
    {
        public final String inheritedFinalMethod()
        {
            return "final";
        }

        @AroundInvoke
        private Object intercept(InvocationContext context) throws Exception
        {
            return "intercepted:" + context.proceed();
        }
    }

    @Dependent
    public static class SelfInterceptedSubBean extends SelfInterceptedBase
    {
        public String hello()
        {
            return "hello";
        }

        public final String finalMethod()
        {
            return "final";
        }
    }
}
