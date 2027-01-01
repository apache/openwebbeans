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
import java.lang.reflect.AnnotatedArrayType;
import java.lang.reflect.AnnotatedParameterizedType;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.AnnotatedWildcardType;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.GenericDeclaration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import jakarta.enterprise.inject.build.compatible.spi.Types;
import jakarta.enterprise.lang.model.declarations.ClassInfo;
import jakarta.enterprise.lang.model.types.ArrayType;
import jakarta.enterprise.lang.model.types.ClassType;
import jakarta.enterprise.lang.model.types.ParameterizedType;
import jakarta.enterprise.lang.model.types.PrimitiveType;
import jakarta.enterprise.lang.model.types.Type;
import jakarta.enterprise.lang.model.types.TypeVariable;
import jakarta.enterprise.lang.model.types.VoidType;
import jakarta.enterprise.lang.model.types.WildcardType;

import org.apache.webbeans.config.OwbGenericArrayTypeImpl;
import org.apache.webbeans.config.OwbParametrizedTypeImpl;
import org.apache.webbeans.config.OwbWildcardTypeImpl;
import org.apache.webbeans.util.ClassUtil;
import org.apache.webbeans.util.WebBeansUtil;

/** Both reflected types and types constructed by an extension use the same value objects. */
public enum ModelTypes implements Types
{
    INSTANCE;

    private interface ModelType extends Type, ModelTarget
    {
        java.lang.reflect.Type javaType();
    }

    public static java.lang.reflect.Type javaType(Type type)
    {
        return ((ModelType) type).javaType();
    }

    public static Type type(java.lang.reflect.Type type)
    {
        return type(type, null);
    }

    static Type annotated(AnnotatedType type)
    {
        return type == null ? null : type(type.getType(), type);
    }

    static List<Type> annotated(AnnotatedType[] types)
    {
        return Arrays.stream(types).map(ModelTypes::annotated).toList();
    }

    static List<TypeVariable> variables(GenericDeclaration declaration)
    {
        return Arrays.stream(declaration.getTypeParameters())
                .<TypeVariable>map(v -> new Variable(v, List.of(v.getAnnotations()))).toList();
    }

    static Type type(java.lang.reflect.Type type, AnnotatedType annotated)
    {
        List<Annotation> annotations = annotated == null ? List.of() : List.of(annotated.getAnnotations());
        if (annotated instanceof AnnotatedArrayType array)
        {
            return new Array(annotated(array.getAnnotatedGenericComponentType()), annotations);
        }
        if (type instanceof Class<?> clazz)
        {
            if (clazz == void.class)
            {
                return new Void(annotations);
            }
            if (clazz.isPrimitive())
            {
                return new Primitive(clazz, annotations);
            }
            if (clazz.isArray())
            {
                return new Array(type(clazz.componentType()), annotations);
            }
            return new ClassRef(clazz, annotations);
        }
        if (type instanceof java.lang.reflect.ParameterizedType parameterized)
        {
            List<Type> arguments = annotated instanceof AnnotatedParameterizedType pt
                    ? annotated(pt.getAnnotatedActualTypeArguments())
                    : Arrays.stream(parameterized.getActualTypeArguments()).map(ModelTypes::type).toList();
            return new Parameterized(type(parameterized.getRawType()).asClass(), arguments, parameterized.getOwnerType(), annotations);
        }
        if (type instanceof java.lang.reflect.TypeVariable<?> variable)
        {
            return new Variable(variable, annotations);
        }
        if (type instanceof java.lang.reflect.WildcardType wildcard)
        {
            boolean lower = wildcard.getLowerBounds().length > 0;
            Type bound = annotated instanceof AnnotatedWildcardType wt
                    ? annotated(lower ? wt.getAnnotatedLowerBounds()[0] : wt.getAnnotatedUpperBounds()[0])
                    : type(lower ? wildcard.getLowerBounds()[0] : wildcard.getUpperBounds()[0]);
            return new Wildcard(lower ? null : bound, lower ? bound : null, annotations);
        }
        if (type instanceof GenericArrayType array)
        {
            return new Array(type(array.getGenericComponentType()), annotations);
        }
        throw new IllegalArgumentException("Unknown type: " + type);
    }

    @Override
    public Type of(Class<?> clazz)
    {
        return type(clazz);
    }

    @Override
    public VoidType ofVoid()
    {
        return of(void.class).asVoid();
    }

    @Override
    public PrimitiveType ofPrimitive(PrimitiveType.PrimitiveKind kind)
    {
        return of(switch (kind)
        {
            case BOOLEAN -> boolean.class;
            case BYTE -> byte.class;
            case SHORT -> short.class;
            case INT -> int.class;
            case LONG -> long.class;
            case CHAR -> char.class;
            case FLOAT -> float.class;
            case DOUBLE -> double.class;
        }).asPrimitive();
    }

    @Override
    public ClassType ofClass(String name)
    {
        Class<?> clazz = ClassUtil.getClassFromName(name, WebBeansUtil.getCurrentClassLoader(), false);
        return clazz == null ? null : of(clazz).asClass();
    }

    @Override
    public ClassType ofClass(ClassInfo clazz)
    {
        return of(ClassInfoImpl.javaClass(clazz)).asClass();
    }

    @Override
    public ArrayType ofArray(Type element, int dimensions)
    {
        if (dimensions < 1 || element.isArray() || element.isWildcardType() || element.isVoid())
        {
            throw new IllegalArgumentException("Cannot create array of " + element + " with " + dimensions + " dimensions");
        }
        for (int i = 0; i < dimensions; i++)
        {
            element = new Array(element, List.of());
        }
        return element.asArray();
    }

    @Override
    public ParameterizedType parameterized(Class<?> genericType, Class<?>... arguments)
    {
        return parameterized(genericType, Arrays.stream(arguments).map(this::of).toArray(Type[]::new));
    }

    @Override
    public ParameterizedType parameterized(Class<?> genericType, Type... arguments)
    {
        Type type = of(genericType);
        if (!type.isClass())
        {
            throw new IllegalArgumentException("Not a generic type: " + genericType);
        }
        return parameterized(type.asClass(), arguments);
    }

    @Override
    public ParameterizedType parameterized(ClassType genericType, Type... arguments)
    {
        Class<?> raw = ClassInfoImpl.javaClass(genericType.declaration());
        if (arguments.length == 0 || arguments.length != raw.getTypeParameters().length)
        {
            throw new IllegalArgumentException("Invalid number of type arguments for " + raw);
        }
        return new Parameterized(genericType, List.of(arguments), raw.getDeclaringClass(), List.of());
    }

    @Override
    public WildcardType wildcardWithUpperBound(Type upperBound)
    {
        return new Wildcard(upperBound, null, List.of());
    }

    @Override
    public WildcardType wildcardWithLowerBound(Type lowerBound)
    {
        return new Wildcard(null, lowerBound, List.of());
    }

    @Override
    public WildcardType wildcardUnbounded()
    {
        return wildcardWithUpperBound(of(Object.class));
    }

    private record Void(List<Annotation> javaAnnotations) implements ModelType, VoidType
    {
        @Override
        public String name()
        {
            return "void";
        }

        @Override
        public Class<?> javaType()
        {
            return void.class;
        }
    }

    private record Primitive(Class<?> javaType, List<Annotation> javaAnnotations) implements ModelType, PrimitiveType
    {
        @Override
        public String name()
        {
            return javaType.getName();
        }

        @Override
        public PrimitiveKind primitiveKind()
        {
            return PrimitiveKind.valueOf(name().toUpperCase(Locale.ROOT));
        }
    }

    private record ClassRef(Class<?> javaType, List<Annotation> javaAnnotations) implements ModelType, ClassType
    {
        @Override
        public ClassInfo declaration()
        {
            return new ClassInfoImpl(javaType);
        }
    }

    private record Array(Type componentType, List<Annotation> javaAnnotations) implements ModelType, ArrayType
    {
        @Override
        public java.lang.reflect.Type javaType()
        {
            java.lang.reflect.Type component = ModelTypes.javaType(componentType);
            return component instanceof Class<?> clazz ? clazz.arrayType() : new OwbGenericArrayTypeImpl(component);
        }
    }

    private record Variable(java.lang.reflect.TypeVariable<?> javaType, List<Annotation> javaAnnotations) implements ModelType, TypeVariable
    {
        @Override
        public String name()
        {
            return javaType.getName();
        }

        @Override
        public List<Type> bounds()
        {
            // Resolve lazily since a type parameter can occur in its own bounds.
            AnnotatedType[] bounds = javaType.getAnnotatedBounds();
            if (bounds == null)
            {
                // OWB's resolved type variable proxies lack annotated bounds. Read them from the declaration.
                bounds = Arrays.stream(javaType.getGenericDeclaration().getTypeParameters())
                        .filter(v -> v.getName().equals(name())).findFirst().orElseThrow().getAnnotatedBounds();
            }
            return annotated(bounds);
        }
    }

    private record Parameterized(ClassType genericClass, List<Type> typeArguments, java.lang.reflect.Type owner, List<Annotation> javaAnnotations)
            implements ModelType, ParameterizedType
    {
        @Override
        public java.lang.reflect.Type javaType()
        {
            return new OwbParametrizedTypeImpl(owner, ModelTypes.javaType(genericClass),
                    typeArguments.stream().map(ModelTypes::javaType).toArray(java.lang.reflect.Type[]::new));
        }
    }

    private record Wildcard(Type upperBound, Type lowerBound, List<Annotation> javaAnnotations) implements ModelType, WildcardType
    {
        @Override
        public java.lang.reflect.Type javaType()
        {
            java.lang.reflect.Type upper = upperBound == null ? Object.class : ModelTypes.javaType(upperBound);
            java.lang.reflect.Type[] lower = lowerBound == null ? new java.lang.reflect.Type[0] : new java.lang.reflect.Type[]{ModelTypes.javaType(lowerBound)};
            return new OwbWildcardTypeImpl(new java.lang.reflect.Type[]{upper}, lower);
        }
    }
}
