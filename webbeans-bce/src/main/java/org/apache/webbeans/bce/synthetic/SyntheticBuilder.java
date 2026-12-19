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
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import jakarta.enterprise.inject.build.compatible.spi.InvokerInfo;
import jakarta.enterprise.inject.build.compatible.spi.Parameters;
import jakarta.enterprise.invoke.Invoker;
import jakarta.enterprise.lang.model.AnnotationInfo;
import jakarta.enterprise.lang.model.declarations.ClassInfo;

import org.apache.webbeans.bce.model.ClassInfoImpl;
import org.apache.webbeans.bce.model.ModelAnnotation;
import org.apache.webbeans.bce.registration.InvokerFactoryImpl;
import org.apache.webbeans.util.ClassUtil;

/** Shared, strongly typed part of the bean and observer builders. */
abstract class SyntheticBuilder<B>
{
    protected final Set<Annotation> qualifiers = new HashSet<>();
    protected Integer priority;
    private final Map<String, Object> values = new HashMap<>();

    @SuppressWarnings("unchecked")
    private B self()
    {
        return (B) this;
    }

    protected static <V> V once(V previous, V value)
    {
        if (previous != null)
        {
            throw new IllegalStateException("Already configured: " + previous);
        }
        return value;
    }

    public B priority(int value)
    {
        priority = once(priority, value);
        return self();
    }

    public B qualifier(Class<? extends Annotation> type)
    {
        return qualifier(ModelAnnotation.marker(type));
    }

    public B qualifier(AnnotationInfo qualifier)
    {
        return qualifier(ModelAnnotation.toAnnotation(qualifier));
    }

    public B qualifier(Annotation qualifier)
    {
        qualifiers.add(qualifier);
        return self();
    }

    private B put(String key, Object value)
    {
        values.put(key, ModelAnnotation.copy(value));
        return self();
    }

    public B withParam(String key, boolean value)
    {
        return put(key, value);
    }

    public B withParam(String key, boolean[] value)
    {
        return put(key, value);
    }

    public B withParam(String key, int value)
    {
        return put(key, value);
    }

    public B withParam(String key, int[] value)
    {
        return put(key, value);
    }

    public B withParam(String key, long value)
    {
        return put(key, value);
    }

    public B withParam(String key, long[] value)
    {
        return put(key, value);
    }

    public B withParam(String key, double value)
    {
        return put(key, value);
    }

    public B withParam(String key, double[] value)
    {
        return put(key, value);
    }

    public B withParam(String key, String value)
    {
        return put(key, value);
    }

    public B withParam(String key, String[] value)
    {
        return put(key, value);
    }

    public B withParam(String key, Enum<?> value)
    {
        return put(key, value);
    }

    public B withParam(String key, Enum<?>[] value)
    {
        return put(key, value);
    }

    public B withParam(String key, Class<?> value)
    {
        return put(key, value);
    }

    public B withParam(String key, Class<?>[] value)
    {
        return put(key, value);
    }

    public B withParam(String key, ClassInfo value)
    {
        return put(key, ClassInfoImpl.javaClass(value));
    }

    public B withParam(String key, ClassInfo[] value)
    {
        return put(key, Arrays.stream(value).map(ClassInfoImpl::javaClass).toArray(Class<?>[]::new));
    }

    public B withParam(String key, AnnotationInfo value)
    {
        return put(key, ModelAnnotation.toAnnotation(value));
    }

    public B withParam(String key, AnnotationInfo[] value)
    {
        return put(key, Arrays.stream(value).map(ModelAnnotation::toAnnotation).toArray(Annotation[]::new));
    }

    public B withParam(String key, Annotation value)
    {
        return put(key, value);
    }

    public B withParam(String key, Annotation[] value)
    {
        return put(key, value);
    }

    public B withParam(String key, InvokerInfo value)
    {
        return put(key, InvokerFactoryImpl.unwrap(value));
    }

    public B withParam(String key, InvokerInfo[] value)
    {
        return put(key, Arrays.stream(value).map(InvokerFactoryImpl::unwrap).toArray(Invoker<?, ?>[]::new));
    }

    protected Parameters parameters()
    {
        return new Params(Map.copyOf(values));
    }

    private record Params(Map<String, Object> values) implements Parameters, Serializable
    {
        @Override
        public <T> T get(String key, Class<T> type)
        {
            return get(key, type, null);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T get(String key, Class<T> type, T defaultValue)
        {
            Object value = values.get(key);
            if (value == null)
            {
                return defaultValue;
            }
            Class<?> expected = type.isPrimitive() ? ClassUtil.getPrimitiveWrapper(type) : type;
            return (T) expected.cast(ModelAnnotation.copy(value));
        }
    }
}
