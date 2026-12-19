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

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import jakarta.enterprise.inject.spi.AnnotatedMethod;
import jakarta.enterprise.inject.spi.AnnotatedType;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.Decorator;
import jakarta.enterprise.inject.spi.DeploymentException;
import jakarta.enterprise.inject.spi.Interceptor;
import jakarta.enterprise.invoke.Invoker;
import jakarta.enterprise.invoke.InvokerBuilder;

import org.apache.webbeans.component.AbstractOwbBean;

/**
 * Shared {@link InvokerBuilder} for extension-created invokers.
 */
public final class InvokerBuilderImpl<X> implements InvokerBuilder<Invoker<X, ?>>
{
    private final AbstractOwbBean<?> bean;
    private final AnnotatedMethod<? super X> annotatedMethod;
    private final boolean[] argumentLookup;
    private boolean instanceLookup;

    public InvokerBuilderImpl(AbstractOwbBean<?> bean, AnnotatedType<X> annotatedBeanClass,
                              AnnotatedMethod<? super X> annotatedMethod)
    {
        validateCreateInvoker(bean, annotatedBeanClass, annotatedMethod);
        this.bean = bean;
        this.annotatedMethod = annotatedMethod;
        this.argumentLookup = new boolean[annotatedMethod.getJavaMember().getParameterCount()];
    }

    @Override
    public InvokerBuilder<Invoker<X, ?>> withInstanceLookup()
    {
        instanceLookup = true;
        return this;
    }

    @Override
    public InvokerBuilder<Invoker<X, ?>> withArgumentLookup(int position)
    {
        if (position < 0 || position >= argumentLookup.length)
        {
            throw new IllegalArgumentException("Invalid argument position: " + position);
        }
        argumentLookup[position] = true;
        return this;
    }

    @Override
    public Invoker<X, ?> build()
    {
        return new InvokerImpl<>(bean, annotatedMethod, instanceLookup, argumentLookup);
    }

    /**
     * Validates {@code createInvoker} preconditions (CDI Full).
     */
    public static <X> void validateCreateInvoker(Bean<?> bean, AnnotatedType<X> annotatedBeanClass,
                                                 AnnotatedMethod<? super X> annotatedMethod)
    {
        if (bean instanceof Interceptor<?>)
        {
            throw new DeploymentException("Cannot build invoker for an interceptor: " + bean);
        }
        if (bean instanceof Decorator<?>)
        {
            throw new DeploymentException("Cannot build invoker for a decorator: " + bean);
        }
        Method method = annotatedMethod.getJavaMember();
        int modifiers = method.getModifiers();
        if (Modifier.isPrivate(modifiers))
        {
            throw new DeploymentException("Cannot build invoker for a private method: " + annotatedMethod);
        }
        if (Object.class.equals(method.getDeclaringClass()) && !"toString".equals(method.getName()))
        {
            throw new DeploymentException("Cannot build invoker for a method declared on java.lang.Object: " + annotatedMethod);
        }
        Class<?> declaring = method.getDeclaringClass();
        Class<?> target = annotatedBeanClass.getJavaClass();
        // AnnotatedType.getMethods() may omit inherited interface methods.
        if (!declaring.isAssignableFrom(target) || (declaring != target && declaring.isInterface() && Modifier.isStatic(modifiers)))
        {
            throw new DeploymentException("Method does not belong to bean " + bean + ": " + annotatedMethod);
        }
        if (declaring != target && !Modifier.isPublic(modifiers) && !Modifier.isProtected(modifiers)
                && !declaring.getPackageName().equals(target.getPackageName()))
        {
            // JLS 8.4.8: a package-private method is not inherited by a class in another package.
            throw new DeploymentException("Method is not inherited by bean " + bean + ": " + annotatedMethod);
        }
    }
}
