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
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.annotation.Priority;
import jakarta.enterprise.inject.build.compatible.spi.BeanInfo;
import jakarta.enterprise.inject.build.compatible.spi.BuildCompatibleExtension;
import jakarta.enterprise.inject.build.compatible.spi.ClassConfig;
import jakarta.enterprise.inject.build.compatible.spi.Discovery;
import jakarta.enterprise.inject.build.compatible.spi.Enhancement;
import jakarta.enterprise.inject.build.compatible.spi.FieldConfig;
import jakarta.enterprise.inject.build.compatible.spi.InterceptorInfo;
import jakarta.enterprise.inject.build.compatible.spi.InvokerFactory;
import jakarta.enterprise.inject.build.compatible.spi.Messages;
import jakarta.enterprise.inject.build.compatible.spi.MetaAnnotations;
import jakarta.enterprise.inject.build.compatible.spi.MethodConfig;
import jakarta.enterprise.inject.build.compatible.spi.ObserverInfo;
import jakarta.enterprise.inject.build.compatible.spi.Registration;
import jakarta.enterprise.inject.build.compatible.spi.ScannedClasses;
import jakarta.enterprise.inject.build.compatible.spi.Synthesis;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticComponents;
import jakarta.enterprise.inject.build.compatible.spi.Types;
import jakarta.enterprise.inject.build.compatible.spi.Validation;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.DefinitionException;
import jakarta.enterprise.inject.spi.DeploymentException;
import jakarta.enterprise.inject.spi.ObserverMethod;
import jakarta.enterprise.lang.model.declarations.ClassInfo;
import jakarta.enterprise.lang.model.declarations.FieldInfo;
import jakarta.enterprise.lang.model.declarations.MethodInfo;
import jakarta.interceptor.Interceptor;

import org.apache.webbeans.bce.model.ModelTypes;
import org.apache.webbeans.util.ClassUtil;

/** Resolve the phase and the single element parameter before any matching takes place. */
record ExtensionMethod(BuildCompatibleExtension extension, Method method, Class<?> element, int priority)
{
    private static final Map<Class<? extends Annotation>, Set<Class<?>>> SERVICES = Map.of(
            Discovery.class, Set.of(ScannedClasses.class, MetaAnnotations.class, Messages.class),
            Enhancement.class, Set.of(Messages.class, Types.class),
            Registration.class, Set.of(Messages.class, Types.class, InvokerFactory.class),
            Synthesis.class, Set.of(Messages.class, Types.class, SyntheticComponents.class),
            Validation.class, Set.of(Messages.class, Types.class));

    private static final Map<Class<? extends Annotation>, Set<Class<?>>> ELEMENTS = Map.of(
            Enhancement.class, Set.of(ClassConfig.class, ClassInfo.class, MethodConfig.class, MethodInfo.class, FieldConfig.class, FieldInfo.class),
            Registration.class, Set.of(BeanInfo.class, InterceptorInfo.class, ObserverInfo.class));

    static void collect(BuildCompatibleExtension extension, Map<Class<? extends Annotation>, List<ExtensionMethod>> phases)
    {
        for (Method method : extension.getClass().getMethods())
        {
            if (method.isSynthetic() || Modifier.isStatic(method.getModifiers()) || method.getReturnType() != void.class || method.getTypeParameters().length > 0)
            {
                continue;
            }
            for (Class<? extends Annotation> phase : SERVICES.keySet())
            {
                if (method.isAnnotationPresent(phase))
                {
                    Class<?> element = validate(method, phase);
                    Priority priority = method.getAnnotation(Priority.class);
                    phases.computeIfAbsent(phase, k -> new ArrayList<>()).add(
                            new ExtensionMethod(extension, method, element, priority == null ? Interceptor.Priority.APPLICATION + 500 : priority.value()));
                }
            }
        }
    }

    private static Class<?> validate(Method method, Class<? extends Annotation> phase)
    {
        Set<Class<?>> elements = ELEMENTS.getOrDefault(phase, Set.of());
        Class<?> element = null;
        for (Class<?> parameter : method.getParameterTypes())
        {
            if (elements.contains(parameter))
            {
                if (element != null)
                {
                    throw new DefinitionException("Multiple element parameters on " + method);
                }
                element = parameter;
            }
            else if (!SERVICES.get(phase).contains(parameter))
            {
                throw new DeploymentException("Unsupported parameter " + parameter.getName() + " on " + method);
            }
        }
        if (!elements.isEmpty() && element == null)
        {
            throw new DefinitionException("Missing element parameter on " + method);
        }
        return element;
    }

    void enhance(Messages messages, ClassConfig config)
    {
        if (element == ClassConfig.class || element == ClassInfo.class)
        {
            invoke(messages, config, config.info());
        }
        else if (element == FieldConfig.class || element == FieldInfo.class)
        {
            config.fields().forEach(field -> invoke(messages, field, field.info()));
        }
        else
        {
            config.constructors().forEach(ctor -> invoke(messages, ctor, ctor.info()));
            config.methods().forEach(m -> invoke(messages, m, m.info()));
        }
    }

    boolean matches(Bean<?> bean)
    {
        if (element == ObserverInfo.class || (element == InterceptorInfo.class && !(bean instanceof jakarta.enterprise.inject.spi.Interceptor<?>)))
        {
            return false;
        }
        List<Class<?>> expected = Arrays.asList(method.getAnnotation(Registration.class).types());
        return bean.getTypes().stream().map(ClassUtil::getClazz).anyMatch(expected::contains);
    }

    boolean matches(ObserverMethod<?> observer)
    {
        if (element != ObserverInfo.class)
        {
            return false;
        }
        Class<?> type = ClassUtil.getClazz(observer.getObservedType());
        return Arrays.stream(method.getAnnotation(Registration.class).types()).anyMatch(t -> t.isAssignableFrom(type));
    }

    void invoke(Messages messages, Object... supplied)
    {
        Object[] arguments = Arrays.stream(method.getParameterTypes()).map(type ->
        {
            if (type == Messages.class)
            {
                return messages;
            }
            if (type == Types.class)
            {
                return ModelTypes.INSTANCE;
            }
            return Arrays.stream(supplied).filter(type::isInstance).findFirst().orElseThrow();
        }).toArray();
        try
        {
            method.invoke(extension, arguments);
        }
        catch (InvocationTargetException e)
        {
            throw new DeploymentException("Build compatible extension method failed: " + method, e.getCause());
        }
        catch (IllegalAccessException e)
        {
            throw new DeploymentException("Cannot invoke " + method, e);
        }
    }
}
