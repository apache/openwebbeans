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
package org.apache.webbeans.bce.registration;

import java.lang.reflect.Method;

import jakarta.enterprise.inject.build.compatible.spi.BeanInfo;
import jakarta.enterprise.inject.build.compatible.spi.InvokerFactory;
import jakarta.enterprise.inject.build.compatible.spi.InvokerInfo;
import jakarta.enterprise.inject.spi.AnnotatedMethod;
import jakarta.enterprise.inject.spi.AnnotatedType;
import jakarta.enterprise.inject.spi.DeploymentException;
import jakarta.enterprise.invoke.Invoker;
import jakarta.enterprise.invoke.InvokerBuilder;
import jakarta.enterprise.lang.model.declarations.MethodInfo;

import org.apache.webbeans.bce.model.ClassInfoImpl;
import org.apache.webbeans.component.AbstractOwbBean;
import org.apache.webbeans.invoke.InvokerBuilderImpl;

public final class InvokerFactoryImpl implements InvokerFactory
{
    @Override
    public InvokerBuilder<InvokerInfo> createInvoker(BeanInfo bean, MethodInfo method)
    {
        BeanInfoImpl info = (BeanInfoImpl) bean;
        if (!(info.annotated instanceof AnnotatedType<?> type) || !(info.bean instanceof AbstractOwbBean<?> target)
                || !(ClassInfoImpl.executable(method) instanceof Method javaMethod))
        {
            throw new DeploymentException("Invalid invoker target: " + bean + ", " + method);
        }
        return create(target, type, javaMethod);
    }

    private <T> InvokerBuilder<InvokerInfo> create(AbstractOwbBean<?> bean, AnnotatedType<T> type, Method method)
    {
        AnnotatedMethod<? super T> annotated = type.getMethods().stream().filter(m -> m.getJavaMember().equals(method)).findFirst()
                .orElse(null);
        if (annotated == null)
        {
            // AnnotatedType.getMethods() may omit inherited interface methods.
            annotated = bean.getWebBeansContext().getAnnotatedElementFactory().newAnnotatedMethod(method, type);
        }
        return new Builder(new InvokerBuilderImpl<>(bean, type, annotated));
    }

    private record Builder(InvokerBuilder<? extends Invoker<?, ?>> delegate) implements InvokerBuilder<InvokerInfo>
    {
        @Override
        public InvokerBuilder<InvokerInfo> withInstanceLookup()
        {
            delegate.withInstanceLookup();
            return this;
        }

        @Override
        public InvokerBuilder<InvokerInfo> withArgumentLookup(int position)
        {
            delegate.withArgumentLookup(position);
            return this;
        }

        @Override
        public InvokerInfo build()
        {
            return new Token(delegate.build());
        }
    }

    public static Invoker<?, ?> unwrap(InvokerInfo info)
    {
        return ((Token) info).invoker();
    }

    private record Token(Invoker<?, ?> invoker) implements InvokerInfo
    {
    }
}
