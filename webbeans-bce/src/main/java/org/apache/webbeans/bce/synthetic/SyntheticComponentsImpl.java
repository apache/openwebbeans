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
package org.apache.webbeans.bce.synthetic;

import java.io.Serializable;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.event.TransactionPhase;
import jakarta.enterprise.inject.IllegalProductException;
import jakarta.enterprise.inject.build.compatible.spi.Parameters;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticBeanBuilder;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticBeanCreator;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticBeanDisposer;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticComponents;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticObserver;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticObserverBuilder;
import jakarta.enterprise.inject.spi.AfterBeanDiscovery;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.DefinitionException;
import jakarta.enterprise.inject.spi.DeploymentException;
import jakarta.enterprise.inject.spi.configurator.BeanConfigurator;
import jakarta.enterprise.inject.spi.configurator.ObserverMethodConfigurator;
import jakarta.enterprise.lang.model.declarations.ClassInfo;
import jakarta.enterprise.lang.model.types.Type;

import org.apache.webbeans.bce.model.ClassInfoImpl;
import org.apache.webbeans.bce.model.ModelAnnotation;
import org.apache.webbeans.bce.model.ModelTypes;

public final class SyntheticComponentsImpl implements SyntheticComponents
{
    private final AfterBeanDiscovery event;
    private final BeanManager manager;
    private final Class<?> extension;
    private final String idPrefix;
    private final Map<String, Lookup.Disposer<?>> disposers;
    private final Map<String, Integer> occurrences = new HashMap<>();
    private final List<Runnable> registrations = new ArrayList<>();

    public SyntheticComponentsImpl(AfterBeanDiscovery event, BeanManager manager, Class<?> extension, Method synthesis,
                                   Map<String, Lookup.Disposer<?>> disposers)
    {
        this.event = event;
        this.manager = manager;
        this.extension = extension;
        this.disposers = disposers;
        idPrefix = "BCE#" + extension.getName() + "#" + synthesis + "#";
    }

    @Override
    public <T> SyntheticBeanBuilder<T> addBean(Class<T> implementationClass)
    {
        BeanBuilder<T> builder = new BeanBuilder<>();
        registrations.add(() -> builder.register(event, manager, implementationClass));
        return builder;
    }

    @Override
    public <T> SyntheticObserverBuilder<T> addObserver(Class<T> eventType)
    {
        return addObserver(ModelTypes.type(eventType));
    }

    @Override
    public <T> SyntheticObserverBuilder<T> addObserver(Type eventType)
    {
        ObserverBuilder<T> builder = new ObserverBuilder<>();
        registrations.add(() -> builder.register(event, extension, ModelTypes.javaType(eventType)));
        return builder;
    }

    public void complete()
    {
        registrations.forEach(Runnable::run);
    }

    /** Has to be called before the components are completed. */
    public static Map<String, Lookup.Disposer<?>> registerLookup(AfterBeanDiscovery event)
    {
        // A managed lookup ties dependent objects obtained by a creator to the synthetic bean's lifetime.
        // Extensions can change the annotations of a discovered class, but not those of a synthetic bean.
        Map<String, Lookup.Disposer<?>> disposers = new ConcurrentHashMap<>();
        event.<Lookup>addBean().beanClass(Lookup.class).types(Lookup.class).scope(Dependent.class).id(Lookup.class.getName())
                .createWith(cc -> new Lookup(disposers)).destroyWith((lookup, cc) -> lookup.close());
        return disposers;
    }

    /** Reject at deployment what {@link #instantiate(Class)} cannot create at runtime. */
    private static <T> Class<T> instantiable(Class<T> clazz)
    {
        try
        {
            int modifiers = clazz.getModifiers();
            if (!Modifier.isPublic(modifiers) || Modifier.isAbstract(modifiers) || !clazz.getConstructor().canAccess(null))
            {
                throw new DeploymentException("Not a public class with a public zero-parameter constructor: " + clazz.getName());
            }
            return clazz;
        }
        catch (NoSuchMethodException e)
        {
            throw new DeploymentException("Missing public zero-parameter constructor: " + clazz.getName(), e);
        }
    }

    public static <T> T instantiate(Class<? extends T> clazz)
    {
        try
        {
            return clazz.getConstructor().newInstance();
        }
        catch (ReflectiveOperationException e)
        {
            throw new DeploymentException("Cannot instantiate " + clazz.getName(), e);
        }
    }

    private final class BeanBuilder<T> extends SyntheticBuilder<SyntheticBeanBuilder<T>> implements SyntheticBeanBuilder<T>
    {
        private final Set<java.lang.reflect.Type> types = new HashSet<>();
        private final Set<Class<? extends Annotation>> stereotypes = new HashSet<>();
        private Class<? extends Annotation> scope;
        private Boolean alternative;
        private String name;
        private boolean named;
        private Class<? extends SyntheticBeanCreator<T>> creator;
        private Class<? extends SyntheticBeanDisposer<T>> disposer;

        @Override
        public SyntheticBeanBuilder<T> type(Class<?> type)
        {
            types.add(type);
            return this;
        }

        @Override
        public SyntheticBeanBuilder<T> type(ClassInfo type)
        {
            return type(ClassInfoImpl.javaClass(type));
        }

        @Override
        public SyntheticBeanBuilder<T> type(Type type)
        {
            types.add(ModelTypes.javaType(type));
            return this;
        }

        @Override
        public SyntheticBeanBuilder<T> scope(Class<? extends Annotation> annotation)
        {
            scope = once(scope, annotation);
            return this;
        }

        @Override
        public SyntheticBeanBuilder<T> alternative(boolean value)
        {
            alternative = once(alternative, value);
            return this;
        }

        @Override
        public SyntheticBeanBuilder<T> name(String value)
        {
            if (named)
            {
                throw new IllegalStateException("Bean name already configured");
            }
            name = value;
            named = true;
            return this;
        }

        @Override
        public SyntheticBeanBuilder<T> stereotype(Class<? extends Annotation> annotation)
        {
            stereotypes.add(annotation);
            return this;
        }

        @Override
        public SyntheticBeanBuilder<T> stereotype(ClassInfo annotation)
        {
            return stereotype(ClassInfoImpl.javaClass(annotation).asSubclass(Annotation.class));
        }

        @Override
        public SyntheticBeanBuilder<T> createWith(Class<? extends SyntheticBeanCreator<T>> type)
        {
            creator = once(creator, instantiable(type));
            return this;
        }

        @Override
        public SyntheticBeanBuilder<T> disposeWith(Class<? extends SyntheticBeanDisposer<T>> type)
        {
            disposer = once(disposer, instantiable(type));
            return this;
        }

        private void register(AfterBeanDiscovery event, BeanManager manager, Class<T> implementation)
        {
            if (creator == null)
            {
                throw new DeploymentException("Missing creator for " + implementation);
            }
            if (Boolean.TRUE.equals(alternative) && priority == null)
            {
                return;
            }
            if (scope == null)
            {
                Set<Class<? extends Annotation>> scopes = new HashSet<>();
                Set<Class<? extends Annotation>> visited = new HashSet<>();
                stereotypes.forEach(stereotype -> collectScopes(manager, stereotype, scopes, visited));
                if (scopes.size() > 1)
                {
                    event.addDefinitionError(new DefinitionException("Synthetic bean " + implementation.getName()
                            + " must declare a scope, its stereotypes have different default scopes: " + scopes));
                    return;
                }
                scope = scopes.isEmpty() ? Dependent.class : scopes.iterator().next();
            }
            BeanConfigurator<T> bean = event.<T>addBean().beanClass(implementation).addType(Object.class)
                    .addTypes(types).qualifiers(qualifiers).scope(scope).stereotypes(stereotypes)
                    .alternative(Boolean.TRUE.equals(alternative)).name(name);
            // Match by bean metadata even when an extension registers its beans in a different order.
            // Only otherwise identical registrations need a callback-local sequence number.
            String key = implementation.getName() + "#" + creator.getName() + "#" + scope.getName() + "#" + name
                    + "#" + types.stream().map(java.lang.reflect.Type::getTypeName).sorted().toList()
                    + "#" + qualifiers.stream().map(ModelAnnotation::identifier).sorted().toList();
            String id = idPrefix + key + "#" + occurrences.merge(key, 1, Integer::sum);
            // Normal scopes serialize the proxy. For pseudo-scopes the instance itself must be serializable.
            if (manager.isNormalScope(scope) || Serializable.class.isAssignableFrom(implementation))
            {
                bean.id(id);
            }
            if (priority != null)
            {
                bean.priority(priority);
            }
            Parameters params = parameters();
            Class<? extends SyntheticBeanCreator<T>> create = creator;
            boolean dispose = disposer != null;
            if (dispose)
            {
                disposers.put(id, new Lookup.Disposer<>(disposer, params));
            }
            boolean dependent = scope == Dependent.class;
            bean.createWith(cc ->
            {
                Bean<?> owner = manager.resolve(manager.getBeans(Lookup.class));
                Lookup lookup = (Lookup) manager.getReference(owner, Lookup.class, cc);
                T instance = null;
                try
                {
                    instance = instantiate(create).create(lookup.open(cc, dependent), params);
                    if (instance == null && !dependent)
                    {
                        throw new IllegalProductException("Non-dependent synthetic bean returned null: " + implementation);
                    }
                    if (instance != null && dispose)
                    {
                        lookup.disposeWith(instance, id);
                    }
                    return instance;
                }
                finally
                {
                    if (instance == null)
                    {
                        // No product will own the dependent objects if creation fails or returns null.
                        lookup.close();
                    }
                }
            });
            bean.destroyWith((instance, cc) -> cc.release());
        }
    }

    // Stereotypes are transitive.
    private static void collectScopes(BeanManager manager, Class<? extends Annotation> stereotype,
                                      Set<Class<? extends Annotation>> scopes, Set<Class<? extends Annotation>> visited)
    {
        if (!visited.add(stereotype))
        {
            return;
        }
        for (Annotation annotation : manager.getStereotypeDefinition(stereotype))
        {
            Class<? extends Annotation> type = annotation.annotationType();
            if (manager.isScope(type))
            {
                scopes.add(type);
            }
            else if (manager.isStereotype(type))
            {
                collectScopes(manager, type, scopes, visited);
            }
        }
    }

    private static final class ObserverBuilder<T> extends SyntheticBuilder<SyntheticObserverBuilder<T>> implements SyntheticObserverBuilder<T>
    {
        private Class<?> declaringClass;
        private Boolean async;
        private TransactionPhase phase;
        private Class<? extends SyntheticObserver<T>> observer;

        @Override
        public SyntheticObserverBuilder<T> declaringClass(Class<?> clazz)
        {
            declaringClass = once(declaringClass, clazz);
            return this;
        }

        @Override
        public SyntheticObserverBuilder<T> declaringClass(ClassInfo clazz)
        {
            return declaringClass(ClassInfoImpl.javaClass(clazz));
        }

        @Override
        public SyntheticObserverBuilder<T> async(boolean value)
        {
            async = once(async, value);
            return this;
        }

        @Override
        public SyntheticObserverBuilder<T> transactionPhase(TransactionPhase value)
        {
            phase = once(phase, value);
            return this;
        }

        @Override
        public SyntheticObserverBuilder<T> observeWith(Class<? extends SyntheticObserver<T>> type)
        {
            observer = once(observer, instantiable(type));
            return this;
        }

        private void register(AfterBeanDiscovery event, Class<?> extension, java.lang.reflect.Type type)
        {
            if (observer == null)
            {
                throw new DeploymentException("Missing observer for " + type);
            }
            if (Boolean.TRUE.equals(async) && phase != null && phase != TransactionPhase.IN_PROGRESS)
            {
                throw new DeploymentException("Asynchronous observer cannot be transactional: " + observer);
            }
            Parameters params = parameters();
            Class<? extends SyntheticObserver<T>> callback = observer;
            ObserverMethodConfigurator<T> config = event.<T>addObserverMethod().observedType(type)
                    .beanClass(declaringClass == null ? extension : declaringClass).qualifiers(qualifiers)
                    .async(Boolean.TRUE.equals(async)).transactionPhase(phase == null ? TransactionPhase.IN_PROGRESS : phase)
                    .notifyWith(ctx -> instantiate(callback).observe(ctx, params));
            if (priority != null)
            {
                config.priority(priority);
            }
        }
    }
}
