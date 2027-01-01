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

import java.util.Collection;

import jakarta.enterprise.event.Observes;
import jakarta.enterprise.event.ObservesAsync;
import jakarta.enterprise.event.Reception;
import jakarta.enterprise.event.TransactionPhase;
import jakarta.enterprise.inject.build.compatible.spi.BeanInfo;
import jakarta.enterprise.inject.build.compatible.spi.ObserverInfo;
import jakarta.enterprise.inject.spi.AnnotatedMethod;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.ObserverMethod;
import jakarta.enterprise.inject.spi.ProcessObserverMethod;
import jakarta.enterprise.lang.model.AnnotationInfo;
import jakarta.enterprise.lang.model.declarations.ClassInfo;
import jakarta.enterprise.lang.model.declarations.MethodInfo;
import jakarta.enterprise.lang.model.declarations.ParameterInfo;
import jakarta.enterprise.lang.model.types.Type;

import org.apache.webbeans.bce.model.ClassInfoImpl;
import org.apache.webbeans.bce.model.ModelAnnotation;
import org.apache.webbeans.bce.model.ModelTypes;

public record ObserverInfoImpl(ObserverMethod<?> observer, AnnotatedMethod<?> method, BeanManager manager) implements ObserverInfo
{
    public ObserverInfoImpl(ProcessObserverMethod<?, ?> event, BeanManager manager)
    {
        this(event.getObserverMethod(), event.getAnnotatedMethod(), manager);
    }

    @Override
    public Type eventType()
    {
        return ModelTypes.type(observer.getObservedType());
    }

    @Override
    public Collection<AnnotationInfo> qualifiers()
    {
        return ModelAnnotation.of(observer.getObservedQualifiers());
    }

    @Override
    public ClassInfo declaringClass()
    {
        return isSynthetic() ? new ClassInfoImpl(observer.getBeanClass()) : new ClassInfoImpl(method.getDeclaringType());
    }

    @Override
    public MethodInfo observerMethod()
    {
        return isSynthetic() ? null : ClassInfoImpl.declaration(method).asMethod();
    }

    @Override
    public ParameterInfo eventParameter()
    {
        return isSynthetic() ? null : observerMethod().parameters().stream()
                .filter(p -> p.hasAnnotation(Observes.class) || p.hasAnnotation(ObservesAsync.class)).findFirst().orElseThrow();
    }

    @Override
    public BeanInfo bean()
    {
        return isSynthetic() ? null : new BeanInfoImpl(observer.getDeclaringBean(), method.getDeclaringType(), null, manager);
    }

    @Override
    public boolean isSynthetic()
    {
        return method == null;
    }

    @Override
    public int priority()
    {
        return observer.getPriority();
    }

    @Override
    public boolean isAsync()
    {
        return observer.isAsync();
    }

    @Override
    public Reception reception()
    {
        return isSynthetic() ? Reception.ALWAYS : observer.getReception();
    }

    @Override
    public TransactionPhase transactionPhase()
    {
        return isAsync() ? null : observer.getTransactionPhase();
    }
}
