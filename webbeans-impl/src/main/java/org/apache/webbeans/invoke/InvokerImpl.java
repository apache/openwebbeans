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
package org.apache.webbeans.invoke;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;

import jakarta.enterprise.context.spi.CreationalContext;
import jakarta.enterprise.inject.spi.AnnotatedMethod;
import jakarta.enterprise.inject.spi.InjectionPoint;
import jakarta.enterprise.invoke.Invoker;

import org.apache.webbeans.component.AbstractOwbBean;
import org.apache.webbeans.config.WebBeansContext;
import org.apache.webbeans.container.BeanManagerImpl;
import org.apache.webbeans.util.ClassUtil;
import org.apache.webbeans.util.ExceptionUtil;

/**
 * Invoker that delegates to {@link Method#invoke}, optionally performing CDI lookups.
 */
public final class InvokerImpl<X> implements Invoker<X, Object>
{
    private final AbstractOwbBean<?> bean;
    private final Method javaMethod;
    private final boolean instanceLookup;
    private final Type instanceLookupType;
    private final InjectionPoint[] argumentLookups;

    InvokerImpl(AbstractOwbBean<?> bean, AnnotatedMethod<? super X> method, boolean instanceLookup, boolean[] argumentLookup)
    {
        this.bean = bean;
        javaMethod = method.getJavaMember();
        javaMethod.setAccessible(true);
        this.instanceLookup = instanceLookup && !Modifier.isStatic(javaMethod.getModifiers());
        instanceLookupType = this.instanceLookup ? resolveInstanceLookupType() : null;
        argumentLookups = new InjectionPoint[argumentLookup.length];
        WebBeansContext context = bean.getWebBeansContext();
        for (int i = 0; i < argumentLookup.length; i++)
        {
            if (argumentLookup[i])
            {
                argumentLookups[i] = context.getInjectionPointFactory().buildInjectionPoint(bean, method.getParameters().get(i), false);
                context.getDeploymentValidationService().addInvokerLookup(argumentLookups[i]);
            }
        }
    }

    @Override
    public Object invoke(X instance, Object[] arguments) throws Exception
    {
        int count = argumentLookups.length;
        if (count > 0 && (arguments == null || arguments.length < count))
        {
            throw new IllegalArgumentException("Too few arguments for " + javaMethod);
        }

        BeanManagerImpl manager = bean.getWebBeansContext().getBeanManagerImpl();
        CreationalContext<?> context = manager.createCreationalContext(bean);
        try
        {
            Object receiver = instance;
            if (instanceLookup)
            {
                // A longer-lived receiver must keep its own dependent objects after this invocation.
                receiver = manager.getReference(bean, instanceLookupType,
                        bean.isDependent() ? context : manager.createCreationalContext(bean));
            }
            // CDI 4.1 section 10.2.1 requires ignoring excess arguments, including for no-arg methods.
            Object[] args = new Object[count];
            for (int i = 0; i < count; i++)
            {
                args[i] = argumentLookups[i] == null ? arguments[i] : manager.getInjectableReference(argumentLookups[i], context);
            }
            return javaMethod.invoke(receiver, args);
        }
        catch (InvocationTargetException e)
        {
            throw ExceptionUtil.throwAsRuntimeException(e.getCause());
        }
        finally
        {
            context.release();
        }
    }

    /**
     * @return the bean type declaring the method, including its type arguments. Falls back to the bean class
     *         if the declaring class is not a bean type, e.g. because of {@link jakarta.enterprise.inject.Typed}.
     */
    private Type resolveInstanceLookupType()
    {
        for (Type type : bean.getTypes())
        {
            if (ClassUtil.isRawClassEquals(type, javaMethod.getDeclaringClass()))
            {
                return type;
            }
        }
        return bean.getBeanClass();
    }
}
