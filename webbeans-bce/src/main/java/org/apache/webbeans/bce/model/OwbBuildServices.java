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
package org.apache.webbeans.bce.model;

import java.lang.annotation.Annotation;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import jakarta.enterprise.inject.build.compatible.spi.AnnotationBuilder;
import jakarta.enterprise.inject.build.compatible.spi.AnnotationBuilderFactory;
import jakarta.enterprise.inject.build.compatible.spi.BuildServices;
import jakarta.enterprise.lang.model.AnnotationInfo;
import jakarta.enterprise.lang.model.AnnotationMember;
import jakarta.enterprise.lang.model.declarations.ClassInfo;
import jakarta.enterprise.lang.model.types.Type;

import org.apache.webbeans.util.ClassUtil;

/** The API caches this service, so it must not hold any deployment state. */
public final class OwbBuildServices implements BuildServices, AnnotationBuilderFactory
{
    @Override
    public int getPriority()
    {
        return 0;
    }

    @Override
    public AnnotationBuilderFactory annotationBuilderFactory()
    {
        return this;
    }

    @Override
    public AnnotationBuilder create(ClassInfo annotationType)
    {
        return create(ClassInfoImpl.javaClass(annotationType).asSubclass(Annotation.class));
    }

    @Override
    public AnnotationBuilder create(Class<? extends Annotation> annotationType)
    {
        if (!annotationType.isAnnotation())
        {
            throw new IllegalArgumentException("Not an annotation: " + annotationType);
        }
        // All member overloads have the same two shapes: a value, or an enum type and constant name(s).
        Map<String, Object> values = new HashMap<>();
        return (AnnotationBuilder) Proxy.newProxyInstance(AnnotationBuilder.class.getClassLoader(),
                new Class<?>[]{AnnotationBuilder.class}, (proxy, method, args) ->
        {
            if (method.isDefault())
            {
                return InvocationHandler.invokeDefault(proxy, method, args);
            }
            return switch (method.getName())
            {
                case "build" -> build(annotationType, values);
                case "member" ->
                {
                    String name = Objects.requireNonNull((String) args[0]);
                    Object value = convert(args[1]);
                    values.put(name, args.length == 2 ? value : enumValue((Class<?>) value, args[2]));
                    yield proxy;
                }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                case "toString" -> "AnnotationBuilder[" + annotationType.getName() + "]";
                default -> throw new IllegalStateException(method.toString());
            };
        });
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Object enumValue(Class<?> type, Object names)
    {
        Class<? extends Enum> enumType = type.asSubclass(Enum.class);
        if (names instanceof String[] array)
        {
            return Arrays.stream(array).map(name -> Enum.valueOf(enumType, name)).toArray(n -> (Enum[]) Array.newInstance(type, n));
        }
        return Enum.valueOf(enumType, (String) names);
    }

    private static Object convert(Object value)
    {
        if (value instanceof ModelAnnotation.Value member)
        {
            return member.value();
        }
        if (value instanceof ClassInfo info)
        {
            return ClassInfoImpl.javaClass(info);
        }
        if (value instanceof Type type)
        {
            if (ModelTypes.javaType(type) instanceof Class<?> clazz)
            {
                return clazz;
            }
            throw new IllegalArgumentException("Not a class literal: " + type);
        }
        if (value instanceof AnnotationInfo info)
        {
            return ModelAnnotation.toAnnotation(info);
        }
        if (value instanceof Object[] array)
        {
            return Arrays.stream(array).map(OwbBuildServices::convert).toArray();
        }
        return ModelAnnotation.copy(value);
    }

    static AnnotationInfo build(Class<? extends Annotation> type, Map<String, Object> values)
    {
        Map<String, AnnotationMember> members = new HashMap<>();
        values.forEach((name, value) -> members.put(name, new ModelAnnotation.Value(value)));
        for (Method method : ModelAnnotation.declaredMembers(type))
        {
            String name = method.getName();
            Object value = values.getOrDefault(name, method.getDefaultValue());
            if (value == null)
            {
                throw new IllegalStateException("Missing annotation member: " + method);
            }
            Class<?> expected = method.getReturnType();
            if (value instanceof Object[] array && expected.isArray())
            {
                // In particular, convert Annotation[] and Enum[] to the declared component type.
                value = Arrays.copyOf(array, array.length, expected.asSubclass(Object[].class));
            }
            if (!(expected.isPrimitive() ? ClassUtil.getPrimitiveWrapper(expected) : expected).isInstance(value))
            {
                throw new IllegalArgumentException("Invalid value for " + method);
            }
            members.put(name, new ModelAnnotation.Value(value));
        }
        return new ModelAnnotation(type, Map.copyOf(members));
    }
}
