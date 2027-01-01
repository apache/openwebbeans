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
import java.util.stream.IntStream;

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

import org.apache.webbeans.bce.model.Configs.ClassConfigImpl;
import org.apache.webbeans.bce.model.ModelTypes;
import org.apache.webbeans.util.ClassUtil;

/** Resolve each callback's parameters and filters once during discovery. */
record ExtensionMethod(BuildCompatibleExtension extension, Method method, Class<?> element, int priority,
                       List<Class<?>> types, boolean withSubtypes, List<Class<? extends Annotation>> withAnnotations)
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

    private static ExtensionMethod of(BuildCompatibleExtension extension, Method method, Annotation phase)
    {
        Class<?> element = validate(method, phase.annotationType());
        Priority order = method.getAnnotation(Priority.class);
        int priority = order == null ? Interceptor.Priority.APPLICATION + 500 : order.value();
        if (phase instanceof Enhancement filter)
        {
            return new ExtensionMethod(extension, method, element, priority,
                    List.of(filter.types()), filter.withSubtypes(), List.of(filter.withAnnotations()));
        }
        List<Class<?>> types = phase instanceof Registration filter ? List.of(filter.types()) : List.of();
        return new ExtensionMethod(extension, method, element, priority, types, false, List.of());
    }

    static void collect(BuildCompatibleExtension extension, Map<Class<? extends Annotation>, List<ExtensionMethod>> phases)
    {
        for (Method method : extension.getClass().getMethods())
        {
            if (!isDeclared(method) || Modifier.isStatic(method.getModifiers()) || method.getReturnType() != void.class || method.getTypeParameters().length > 0)
            {
                continue;
            }
            for (Class<? extends Annotation> phase : SERVICES.keySet())
            {
                Annotation annotation = method.getAnnotation(phase);
                if (annotation != null)
                {
                    phases.computeIfAbsent(phase, k -> new ArrayList<>()).add(of(extension, method, annotation));
                }
            }
        }
    }

    /**
     * A public class inherits the public methods of a package-private class through bridges, and reflection returns only those.
     * All other bridges belong to a method which the class declares itself.
     */
    private static boolean isDeclared(Method method)
    {
        if (!method.isSynthetic())
        {
            return true;
        }
        if (!method.isBridge())
        {
            return false;
        }
        for (Class<?> type = method.getDeclaringClass().getSuperclass(); type != null; type = type.getSuperclass())
        {
            for (Method inherited : type.getDeclaredMethods())
            {
                if (!inherited.isBridge() && inherited.getName().equals(method.getName()) && inherited.getReturnType() == method.getReturnType()
                        && Arrays.equals(inherited.getParameterTypes(), method.getParameterTypes()))
                {
                    return inherited.getTypeParameters().length == 0 && !isOverridden(inherited, method.getDeclaringClass());
                }
            }
        }
        return false;
    }

    // Only a method with a type variable of its class can be overridden with other parameter types.
    private static boolean isOverridden(Method inherited, Class<?> type)
    {
        if (Arrays.equals(inherited.getGenericParameterTypes(), inherited.getParameterTypes()))
        {
            return false;
        }
        return Arrays.stream(type.getDeclaredMethods()).filter(m -> !m.isBridge() && m.getName().equals(inherited.getName()))
                .map(Method::getParameterTypes).filter(types -> types.length == inherited.getParameterCount())
                .anyMatch(types -> IntStream.range(0, types.length).allMatch(i -> inherited.getParameterTypes()[i].isAssignableFrom(types[i])));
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

    boolean matches(Class<?> type)
    {
        return withSubtypes ? types.stream().anyMatch(t -> t.isAssignableFrom(type)) : types.contains(type);
    }

    void enhance(Messages messages, ClassConfigImpl config)
    {
        if (!withAnnotations.isEmpty() && !config.info().matches(withAnnotations))
        {
            return;
        }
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
        return bean.getTypes().stream().map(ClassUtil::getClazz).anyMatch(types::contains);
    }

    boolean matches(ObserverMethod<?> observer)
    {
        if (element != ObserverInfo.class)
        {
            return false;
        }
        Class<?> type = ClassUtil.getClazz(observer.getObservedType());
        return types.stream().anyMatch(t -> t.isAssignableFrom(type));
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
