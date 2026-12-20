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
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import jakarta.enterprise.inject.spi.Annotated;
import jakarta.enterprise.inject.spi.AnnotatedCallable;
import jakarta.enterprise.inject.spi.AnnotatedField;
import jakarta.enterprise.inject.spi.AnnotatedParameter;
import jakarta.enterprise.inject.spi.AnnotatedType;
import jakarta.enterprise.lang.model.declarations.ClassInfo;
import jakarta.enterprise.lang.model.declarations.DeclarationInfo;
import jakarta.enterprise.lang.model.declarations.FieldInfo;
import jakarta.enterprise.lang.model.declarations.MethodInfo;
import jakarta.enterprise.lang.model.declarations.PackageInfo;
import jakarta.enterprise.lang.model.declarations.ParameterInfo;
import jakarta.enterprise.lang.model.declarations.RecordComponentInfo;
import jakarta.enterprise.lang.model.types.Type;
import jakarta.enterprise.lang.model.types.TypeVariable;

/** Reflection supplies the Java declarations, OWB supplies the effective declaration annotations. */
public final class ClassInfoImpl extends Declaration<Class<?>> implements ClassInfo
{
    public ClassInfoImpl(Class<?> clazz)
    {
        this(clazz, Map.of());
    }

    private ClassInfoImpl(Class<?> clazz, Map<AnnotatedElement, Collection<Annotation>> metadata)
    {
        super(clazz, metadata);
    }

    public ClassInfoImpl(AnnotatedType<?> type)
    {
        this(type.getJavaClass(), new HashMap<>());
        metadata.put(element, type.getAnnotations());
        type.getFields().forEach(f -> metadata.put(f.getJavaMember(), f.getAnnotations()));
        type.getMethods().forEach(this::index);
        type.getConstructors().forEach(this::index);
    }

    private void index(AnnotatedCallable<?> callable)
    {
        Executable executable = (Executable) callable.getJavaMember();
        metadata.put(executable, callable.getAnnotations());
        Parameter[] parameters = executable.getParameters();
        callable.getParameters().forEach(p -> metadata.put(parameters[p.getPosition()], p.getAnnotations()));
    }

    public boolean matches(Collection<Class<? extends Annotation>> filter)
    {
        Set<Class<? extends Annotation>> used = new HashSet<>();
        metadata.values().stream().flatMap(Collection::stream).forEach(a -> collectAnnotations(a.annotationType(), used));
        return filter.stream().anyMatch(f -> f == Annotation.class ? !used.isEmpty() : used.contains(f));
    }

    // Meta-annotations count at any depth.
    private static void collectAnnotations(Class<? extends Annotation> type, Set<Class<? extends Annotation>> used)
    {
        if (used.add(type))
        {
            for (Annotation meta : type.getAnnotations())
            {
                collectAnnotations(meta.annotationType(), used);
            }
        }
    }

    public static Class<?> javaClass(ClassInfo info)
    {
        return ((ClassInfoImpl) info).element;
    }

    public static Executable executable(MethodInfo info)
    {
        return ((MethodDecl) info).element;
    }

    public static DeclarationInfo declaration(Annotated annotated)
    {
        if (annotated instanceof AnnotatedType<?> type)
        {
            return new ClassInfoImpl(type);
        }
        if (annotated instanceof AnnotatedField<?> field)
        {
            return new ClassInfoImpl(field.getDeclaringType()).new FieldDecl(field.getJavaMember());
        }
        if (annotated instanceof AnnotatedParameter<?> parameter)
        {
            MethodInfo method = declaration(parameter.getDeclaringCallable()).asMethod();
            return method.parameters().get(parameter.getPosition());
        }
        AnnotatedCallable<?> callable = (AnnotatedCallable<?>) annotated;
        return new ClassInfoImpl(callable.getDeclaringType()).new MethodDecl((Executable) callable.getJavaMember());
    }

    @Override
    public String name()
    {
        return element.getName();
    }

    @Override
    public String simpleName()
    {
        return element.getSimpleName();
    }

    @Override
    public PackageInfo packageInfo()
    {
        return element.getPackageName().isEmpty() ? null : new PackageDecl(element.getPackage());
    }

    @Override
    public List<TypeVariable> typeParameters()
    {
        return ModelTypes.variables(element);
    }

    @Override
    public Type superClass()
    {
        return ModelTypes.annotated(element.getAnnotatedSuperclass());
    }

    @Override
    public ClassInfo superClassDeclaration()
    {
        return element.getSuperclass() == null ? null : new ClassInfoImpl(element.getSuperclass(), metadata);
    }

    @Override
    public List<Type> superInterfaces()
    {
        return ModelTypes.annotated(element.getAnnotatedInterfaces());
    }

    @Override
    public List<ClassInfo> superInterfacesDeclarations()
    {
        return Arrays.stream(element.getInterfaces()).<ClassInfo>map(i -> new ClassInfoImpl(i, metadata)).toList();
    }

    @Override
    public boolean isPlainClass()
    {
        return !element.isInterface() && !isEnum() && !isRecord();
    }

    @Override
    public boolean isInterface()
    {
        return element.isInterface() && !isAnnotation();
    }

    @Override
    public boolean isEnum()
    {
        return element.isEnum();
    }

    @Override
    public boolean isAnnotation()
    {
        return element.isAnnotation();
    }

    @Override
    public boolean isRecord()
    {
        return element.isRecord();
    }

    @Override
    public boolean isAbstract()
    {
        return Modifier.isAbstract(modifiers());
    }

    @Override
    public boolean isFinal()
    {
        return Modifier.isFinal(modifiers());
    }

    @Override
    public int modifiers()
    {
        return element.getModifiers();
    }

    private Set<Class<?>> hierarchy()
    {
        Set<Class<?>> classes = new LinkedHashSet<>();
        collect(element, classes);
        return classes;
    }

    private static void collect(Class<?> type, Set<Class<?>> classes)
    {
        if (classes.add(type))
        {
            Class<?> parent = type.getSuperclass();
            if (parent != null && parent != Object.class)
            {
                collect(parent, classes);
            }
            for (Class<?> iface : type.getInterfaces())
            {
                collect(iface, classes);
            }
        }
    }

    @Override
    public Collection<MethodInfo> constructors()
    {
        return Arrays.stream(element.getDeclaredConstructors()).filter(c -> !c.isSynthetic()).<MethodInfo>map(MethodDecl::new).toList();
    }

    @Override
    public Collection<MethodInfo> methods()
    {
        return hierarchy().stream().flatMap(c -> Arrays.stream(c.getDeclaredMethods()))
                .filter(m -> !m.isSynthetic() && !m.isBridge()).<MethodInfo>map(MethodDecl::new).toList();
    }

    @Override
    public Collection<FieldInfo> fields()
    {
        return hierarchy().stream().flatMap(c -> Arrays.stream(c.getDeclaredFields()))
                .filter(f -> !f.isSynthetic()).<FieldInfo>map(FieldDecl::new).toList();
    }

    @Override
    public Collection<RecordComponentInfo> recordComponents()
    {
        return isRecord() ? Arrays.stream(element.getRecordComponents()).<RecordComponentInfo>map(ComponentDecl::new).toList() : List.of();
    }

    private static final class PackageDecl extends Declaration<Package> implements PackageInfo
    {
        private PackageDecl(Package pkg)
        {
            super(pkg, Map.of());
        }

        @Override
        public String name()
        {
            return element.getName();
        }
    }

    private abstract class MemberDecl<E extends AnnotatedElement & java.lang.reflect.Member> extends Declaration<E>
    {
        private MemberDecl(E member)
        {
            super(member, ClassInfoImpl.this.metadata);
        }

        public String name()
        {
            return element.getName();
        }

        public ClassInfo declaringClass()
        {
            Class<?> owner = element.getDeclaringClass();
            return owner == ClassInfoImpl.this.element ? ClassInfoImpl.this : new ClassInfoImpl(owner, metadata);
        }

        public int modifiers()
        {
            return element.getModifiers();
        }

        public boolean isStatic()
        {
            return Modifier.isStatic(modifiers());
        }

        public boolean isFinal()
        {
            return Modifier.isFinal(modifiers());
        }
    }

    private final class FieldDecl extends MemberDecl<Field> implements FieldInfo
    {
        private FieldDecl(Field field)
        {
            super(field);
        }

        @Override
        public Type type()
        {
            return ModelTypes.annotated(element.getAnnotatedType());
        }
    }

    private final class MethodDecl extends MemberDecl<Executable> implements MethodInfo
    {
        private MethodDecl(Executable method)
        {
            super(method);
        }

        @Override
        public boolean isConstructor()
        {
            return element instanceof Constructor<?>;
        }

        @Override
        public boolean isAbstract()
        {
            return Modifier.isAbstract(modifiers());
        }

        @Override
        public List<ParameterInfo> parameters()
        {
            Parameter[] parameters = element.getParameters();
            // The name and ordinal passed to an enum constructor are absent from its Java declaration.
            int start = isConstructor() && element.getDeclaringClass().isEnum() ? 2 : 0;
            return IntStream.range(start, parameters.length).filter(i -> !parameters[i].isSynthetic())
                    .<ParameterInfo>mapToObj(i -> new ParameterDecl(parameters[i], this, i - start)).toList();
        }

        @Override
        public Type returnType()
        {
            return ModelTypes.annotated(element.getAnnotatedReturnType());
        }

        @Override
        public Type receiverType()
        {
            return ModelTypes.annotated(element.getAnnotatedReceiverType());
        }

        @Override
        public List<Type> throwsTypes()
        {
            return ModelTypes.annotated(element.getAnnotatedExceptionTypes());
        }

        @Override
        public List<TypeVariable> typeParameters()
        {
            return ModelTypes.variables(element);
        }
    }

    private final class ParameterDecl extends Declaration<Parameter> implements ParameterInfo
    {
        private final MethodInfo method;
        private final int position;

        private ParameterDecl(Parameter parameter, MethodInfo method, int position)
        {
            super(parameter, ClassInfoImpl.this.metadata);
            this.method = method;
            this.position = position;
        }

        @Override
        public String name()
        {
            return element.isNamePresent() ? element.getName() : "arg" + position;
        }

        @Override
        public Type type()
        {
            Executable executable = element.getDeclaringExecutable();
            if (method.isConstructor() && executable.getDeclaringClass().isEnum())
            {
                // In class files without MethodParameters, reflection may attach type-use
                // annotations to source positions instead of skipping the hidden name/ordinal.
                java.lang.reflect.AnnotatedType[] types = executable.getAnnotatedParameterTypes();
                if (types[0].getAnnotations().length > 0 || types[1].getAnnotations().length > 0)
                {
                    return ModelTypes.type(element.getParameterizedType(), types[position]);
                }
            }
            return ModelTypes.annotated(element.getAnnotatedType());
        }

        @Override
        public MethodInfo declaringMethod()
        {
            return method;
        }
    }

    private final class ComponentDecl extends Declaration<RecordComponent> implements RecordComponentInfo
    {
        private ComponentDecl(RecordComponent component)
        {
            super(component, ClassInfoImpl.this.metadata);
        }

        @Override
        public String name()
        {
            return element.getName();
        }

        @Override
        public Type type()
        {
            return ModelTypes.annotated(element.getAnnotatedType());
        }

        @Override
        public FieldInfo field()
        {
            return fields().stream().filter(f -> f.declaringClass().equals(declaringRecord()) && f.name().equals(name())).findFirst().orElseThrow();
        }

        @Override
        public MethodInfo accessor()
        {
            return new MethodDecl(element.getAccessor());
        }

        @Override
        public ClassInfo declaringRecord()
        {
            return ClassInfoImpl.this;
        }
    }
}
