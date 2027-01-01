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
package org.apache.webbeans.bce;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.ConversationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.context.NormalScope;
import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.context.SessionScoped;
import jakarta.enterprise.context.spi.AlterableContext;
import jakarta.enterprise.inject.Stereotype;
import jakarta.enterprise.inject.build.compatible.spi.ClassConfig;
import jakarta.enterprise.inject.build.compatible.spi.MetaAnnotations;
import jakarta.enterprise.inject.build.compatible.spi.ScannedClasses;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.BeforeBeanDiscovery;
import jakarta.enterprise.inject.spi.DeploymentException;
import jakarta.enterprise.inject.spi.configurator.AnnotatedTypeConfigurator;
import jakarta.inject.Scope;

import org.apache.webbeans.bce.model.Configs.ClassConfigImpl;
import org.apache.webbeans.util.ClassUtil;
import org.apache.webbeans.util.WebBeansUtil;

final class DiscoveryServices implements MetaAnnotations, ScannedClasses
{
    private static final Set<Class<? extends Annotation>> BUILT_IN_SCOPES = Set.of(ApplicationScoped.class,
            ConversationScoped.class, Dependent.class, RequestScoped.class, SessionScoped.class);

    private final BeforeBeanDiscovery event;
    private final BeanManager manager;
    private final List<Class<? extends AlterableContext>> contexts;
    private final List<Runnable> registrations = new ArrayList<>();

    DiscoveryServices(BeforeBeanDiscovery event, BeanManager manager, List<Class<? extends AlterableContext>> contexts)
    {
        this.event = event;
        this.manager = manager;
        this.contexts = contexts;
    }

    void register()
    {
        registrations.forEach(Runnable::run);
    }

    @Override
    public void add(String className)
    {
        Class<?> clazz = ClassUtil.getClassFromName(className, WebBeansUtil.getCurrentClassLoader(), false);
        if (clazz == null)
        {
            throw new DeploymentException("Cannot find additional bean class " + className);
        }
        event.addAnnotatedType(manager.createAnnotatedType(clazz), BceExtension.class.getName() + ":" + className);
    }

    @Override
    public ClassConfig addQualifier(Class<? extends Annotation> type)
    {
        return configure(event.configureQualifier(type));
    }

    @Override
    public ClassConfig addInterceptorBinding(Class<? extends Annotation> type)
    {
        return configure(event.configureInterceptorBinding(type));
    }

    private ClassConfig configure(AnnotatedTypeConfigurator<?> target)
    {
        ClassConfigImpl config = new ClassConfigImpl(target.getAnnotated());
        registrations.add(() -> config.apply(target));
        return config;
    }

    @Override
    public ClassConfig addStereotype(Class<? extends Annotation> type)
    {
        ClassConfigImpl config = new ClassConfigImpl(manager.createAnnotatedType(type));
        config.addAnnotation(Stereotype.class);
        registrations.add(() -> event.addStereotype(type, config.info().javaAnnotations().toArray(Annotation[]::new)));
        return config;
    }

    @Override
    public void addContext(Class<? extends Annotation> scope, Class<? extends AlterableContext> context)
    {
        if (!scope.isAnnotationPresent(NormalScope.class) && !scope.isAnnotationPresent(Scope.class))
        {
            throw new IllegalArgumentException("Not a scope: " + scope);
        }
        rejectBuiltIn(scope);
        contexts.add(context);
    }

    @Override
    public void addContext(Class<? extends Annotation> scope, boolean normal, Class<? extends AlterableContext> context)
    {
        rejectBuiltIn(scope);
        event.addScope(scope, normal, false);
        contexts.add(context);
    }

    private static void rejectBuiltIn(Class<? extends Annotation> scope)
    {
        if (BUILT_IN_SCOPES.contains(scope))
        {
            throw new IllegalArgumentException("Cannot define a custom context for the built-in scope " + scope.getName());
        }
    }
}
