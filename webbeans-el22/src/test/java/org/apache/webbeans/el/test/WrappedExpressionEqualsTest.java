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
package org.apache.webbeans.el.test;

import jakarta.el.ELContext;
import jakarta.el.ExpressionFactory;
import jakarta.el.MethodExpression;
import jakarta.el.StandardELContext;
import jakarta.el.ValueExpression;

import org.apache.webbeans.el22.WrappedExpressionFactory;
import org.junit.Assert;
import org.junit.Test;

public class WrappedExpressionEqualsTest
{
    private final ExpressionFactory plain = ExpressionFactory.newInstance();
    private final ExpressionFactory wrapped = new WrappedExpressionFactory(plain);
    private final ELContext context = new StandardELContext(plain);

    @Test
    public void equalMethodExpressions()
    {
        MethodExpression first = methodExpression(wrapped, "#{bean.init}");
        MethodExpression second = methodExpression(wrapped, "#{bean.init}");

        Assert.assertEquals(first, second);
        Assert.assertEquals(second, first);
        Assert.assertEquals(first.hashCode(), second.hashCode());
    }

    @Test
    public void differentMethodExpressions()
    {
        MethodExpression expression = methodExpression(wrapped, "#{bean.init}");

        Assert.assertNotEquals(expression, methodExpression(wrapped, "#{bean.other}"));
        Assert.assertNotEquals(expression, null);
    }

    @Test
    public void methodExpressionEqualsItsUnwrappedCounterpart()
    {
        Assert.assertEquals(methodExpression(wrapped, "#{bean.init}"), methodExpression(plain, "#{bean.init}"));
    }

    @Test
    public void equalValueExpressions()
    {
        ValueExpression first = wrapped.createValueExpression(context, "#{bean.name}", String.class);
        ValueExpression second = wrapped.createValueExpression(context, "#{bean.name}", String.class);

        Assert.assertEquals(first, second);
        Assert.assertEquals(first.hashCode(), second.hashCode());
    }

    private MethodExpression methodExpression(ExpressionFactory factory, String expression)
    {
        return factory.createMethodExpression(context, expression, Object.class, new Class<?>[0]);
    }
}
