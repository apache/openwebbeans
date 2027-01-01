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

import java.io.Serializable;
import java.lang.annotation.Annotation;
import java.lang.annotation.Repeatable;
import java.lang.reflect.Array;
import java.lang.reflect.InaccessibleObjectException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import jakarta.enterprise.lang.model.AnnotationInfo;
import jakarta.enterprise.lang.model.AnnotationMember;
import jakarta.enterprise.lang.model.declarations.ClassInfo;
import jakarta.enterprise.lang.model.types.Type;

/** Immutable annotation values shared by reflection, AnnotationBuilder and the CDI configurators. */
public record ModelAnnotation(Class<? extends Annotation> type, Map<String, AnnotationMember> members)
        implements AnnotationInfo, InvocationHandler, Serializable
{
    /** Compilers add synthetic methods to an annotation type, e.g. for a lambda in a constant. */
    static List<Method> declaredMembers(Class<? extends Annotation> type)
    {
        return Arrays.stream(type.getDeclaredMethods()).filter(m -> !m.isSynthetic()).toList();
    }

    public static AnnotationInfo of(Annotation annotation)
    {
        Map<String, AnnotationMember> members = new HashMap<>();
        for (Method method : declaredMembers(annotation.annotationType()))
        {
            members.put(method.getName(), read(method, annotation));
        }
        return new ModelAnnotation(annotation.annotationType(), Map.copyOf(members));
    }

    public static List<AnnotationInfo> of(Collection<Annotation> annotations)
    {
        return annotations.stream().map(ModelAnnotation::of).toList();
    }

    /** Like the compiler, combine annotations of the same repeatable type in their container. */
    static void add(Collection<Annotation> annotations, Annotation annotation)
    {
        Class<? extends Annotation> type = annotation.annotationType();
        Repeatable repeatable = type.getAnnotation(Repeatable.class);
        if (repeatable == null)
        {
            annotations.add(annotation);
            return;
        }

        Annotation container = annotations.stream().filter(a -> a.annotationType() == repeatable.value()).findFirst().orElse(null);
        List<Annotation> present = container == null ? annotations.stream().filter(a -> a.annotationType() == type).toList()
                : ModelTarget.contained(container).toList();
        if (annotations.contains(annotation) || present.contains(annotation))
        {
            return;
        }
        if (container == null && present.isEmpty())
        {
            annotations.add(annotation);
            return;
        }

        Map<String, Object> values = new HashMap<>();
        if (container != null)
        {
            ((ModelAnnotation) of(container)).members.forEach((name, member) -> values.put(name, ((Value) member).value()));
            annotations.remove(container);
        }
        else
        {
            annotations.removeAll(present);
        }
        values.put(AnnotationMember.VALUE, Stream.concat(present.stream(), Stream.of(annotation)).toArray());
        annotations.add(toAnnotation(OwbBuildServices.build(repeatable.value(), values)));
    }

    private static Value read(Method method, Annotation annotation)
    {
        try
        {
            if (!method.canAccess(annotation))
            {
                method.setAccessible(true);
            }
            return new Value(method.invoke(annotation));
        }
        catch (InaccessibleObjectException e)
        {
            return new Value(e);
        }
        catch (ReflectiveOperationException e)
        {
            // Keep failures local to the member, e.g. a class literal missing at runtime.
            return new Value(e.getCause() instanceof RuntimeException cause ? cause : new IllegalStateException("Cannot read " + method, e));
        }
    }

    @Override
    public ClassInfo declaration()
    {
        return new ClassInfoImpl(type);
    }

    @Override
    public String name()
    {
        return type.getName();
    }

    @Override
    public boolean hasMember(String name)
    {
        return members.containsKey(name);
    }

    @Override
    public AnnotationMember member(String name)
    {
        return members.get(name);
    }

    public static Annotation toAnnotation(AnnotationInfo info)
    {
        ModelAnnotation data = (ModelAnnotation) info;
        return (Annotation) Proxy.newProxyInstance(data.type.getClassLoader(), new Class<?>[]{data.type}, data);
    }

    // Qualifier literals can override toString(), and reflection does not guarantee member order.
    public static String identifier(Annotation annotation)
    {
        Map<String, String> members = new TreeMap<>();
        for (Method method : declaredMembers(annotation.annotationType()))
        {
            members.put(method.getName(), read(method, annotation).identifier());
        }
        return annotation.annotationType().getName() + members;
    }

    public static Annotation marker(Class<? extends Annotation> type)
    {
        return toAnnotation(OwbBuildServices.build(type, Map.of()));
    }

    // Only the members declared by the annotation type participate in the Java annotation contract.
    // The builder may also contain additional members, visible only in the language model.
    @Override
    public Object invoke(Object proxy, Method method, Object[] args)
    {
        return switch (method.getName())
        {
            case "annotationType" -> type;
            // OWB derives passivation ids from the qualifiers, so the member order must be stable across JVMs.
            case "toString" -> "@" + name() + new TreeMap<>(members);
            case "equals" -> type.isInstance(args[0]) && declaredMembers(type).stream()
                    .allMatch(m -> Objects.deepEquals(value(m), read(m, (Annotation) args[0]).value()));
            case "hashCode" -> declaredMembers(type).stream()
                    .mapToInt(m -> (127 * m.getName().hashCode()) ^ member(m.getName()).hashCode()).sum();
            default -> copy(value(method));
        };
    }

    private Object value(Method method)
    {
        return ((Value) member(method.getName())).value();
    }

    public static Object copy(Object value)
    {
        if (!value.getClass().isArray())
        {
            return value;
        }
        int size = Array.getLength(value);
        Object result = Array.newInstance(value.getClass().componentType(), size);
        System.arraycopy(value, 0, result, 0, size);
        return result;
    }

    record Value(Object value) implements AnnotationMember, Serializable
    {
        private static final Map<Class<?>, Kind> KINDS = Map.of(
                Boolean.class, Kind.BOOLEAN, Byte.class, Kind.BYTE, Short.class, Kind.SHORT, Integer.class, Kind.INT,
                Long.class, Kind.LONG, Float.class, Kind.FLOAT, Double.class, Kind.DOUBLE, Character.class, Kind.CHAR,
                String.class, Kind.STRING, Class.class, Kind.CLASS);

        public Object value()
        {
            if (value instanceof RuntimeException failure)
            {
                throw failure;
            }
            return value;
        }

        @Override
        public Kind kind()
        {
            if (value().getClass().isArray())
            {
                return Kind.ARRAY;
            }
            if (value instanceof Enum<?>)
            {
                return Kind.ENUM;
            }
            return value instanceof Annotation ? Kind.NESTED_ANNOTATION : KINDS.get(value.getClass());
        }

        private <T> T as(Class<T> expected)
        {
            if (!expected.isInstance(value()))
            {
                throw new IllegalStateException("Expected " + expected.getName() + ", got " + kind());
            }
            return expected.cast(value);
        }

        @Override
        public boolean asBoolean()
        {
            return as(Boolean.class);
        }

        @Override
        public byte asByte()
        {
            return as(Byte.class);
        }

        @Override
        public short asShort()
        {
            return as(Short.class);
        }

        @Override
        public int asInt()
        {
            return as(Integer.class);
        }

        @Override
        public long asLong()
        {
            return as(Long.class);
        }

        @Override
        public float asFloat()
        {
            return as(Float.class);
        }

        @Override
        public double asDouble()
        {
            return as(Double.class);
        }

        @Override
        public char asChar()
        {
            return as(Character.class);
        }

        @Override
        public String asString()
        {
            return as(String.class);
        }

        @Override
        public <E extends Enum<E>> E asEnum(Class<E> enumType)
        {
            return Enum.valueOf(enumType, asEnumConstant());
        }

        @Override
        public ClassInfo asEnumClass()
        {
            return new ClassInfoImpl(as(Enum.class).getDeclaringClass());
        }

        @Override
        public String asEnumConstant()
        {
            return as(Enum.class).name();
        }

        @Override
        public Type asType()
        {
            return ModelTypes.type(as(Class.class));
        }

        @Override
        public AnnotationInfo asNestedAnnotation()
        {
            return of(as(Annotation.class));
        }

        @Override
        public List<AnnotationMember> asArray()
        {
            if (!isArray())
            {
                throw new IllegalStateException("Not an array");
            }
            return IntStream.range(0, Array.getLength(value)).<AnnotationMember>mapToObj(i -> new Value(Array.get(value, i))).toList();
        }

        @Override
        public boolean equals(Object obj)
        {
            return obj instanceof Value other && Objects.deepEquals(value, other.value);
        }

        @Override
        public int hashCode()
        {
            // Arrays.deepHashCode handles all eight primitive arrays as well as reference arrays.
            return Arrays.deepHashCode(new Object[]{value}) - 31;
        }

        private String identifier()
        {
            if (value instanceof Annotation nested)
            {
                return ModelAnnotation.identifier(nested);
            }
            if (value instanceof Enum<?> constant)
            {
                return constant.name();
            }
            if (value.getClass().isArray())
            {
                return IntStream.range(0, Array.getLength(value)).mapToObj(i -> new Value(Array.get(value, i)).identifier()).toList().toString();
            }
            return value instanceof RuntimeException ? value.getClass().getName() : value.toString();
        }

        @Override
        public String toString()
        {
            return isArray() ? asArray().toString() : value.toString();
        }
    }
}
