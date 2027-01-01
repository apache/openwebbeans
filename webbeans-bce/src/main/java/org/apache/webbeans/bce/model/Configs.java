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
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.enterprise.inject.build.compatible.spi.ClassConfig;
import jakarta.enterprise.inject.build.compatible.spi.DeclarationConfig;
import jakarta.enterprise.inject.build.compatible.spi.FieldConfig;
import jakarta.enterprise.inject.build.compatible.spi.MethodConfig;
import jakarta.enterprise.inject.build.compatible.spi.ParameterConfig;
import jakarta.enterprise.inject.spi.AnnotatedCallable;
import jakarta.enterprise.inject.spi.AnnotatedType;
import jakarta.enterprise.inject.spi.configurator.AnnotatedParameterConfigurator;
import jakarta.enterprise.inject.spi.configurator.AnnotatedTypeConfigurator;
import jakarta.enterprise.lang.model.AnnotationInfo;
import jakarta.enterprise.lang.model.declarations.DeclarationInfo;
import jakarta.enterprise.lang.model.declarations.FieldInfo;
import jakarta.enterprise.lang.model.declarations.MethodInfo;
import jakarta.enterprise.lang.model.declarations.ParameterInfo;

import org.apache.webbeans.configurator.AnnotatedMethodConfiguratorImpl;
import org.apache.webbeans.configurator.AnnotatedTypeConfiguratorImpl;

/** Keep changes local to one annotated type until all matching extension methods have run. */
public abstract class Configs<I extends DeclarationInfo, C extends DeclarationConfig> implements DeclarationConfig
{
    private final I info;
    protected final Set<AnnotatedElement> modified;

    private Configs(I info, Set<AnnotatedElement> modified)
    {
        this.info = info;
        this.modified = modified;
    }

    @Override
    public I info()
    {
        return info;
    }

    @Override
    public C addAnnotation(Class<? extends Annotation> type)
    {
        return addAnnotation(ModelAnnotation.marker(type));
    }

    @Override
    public C addAnnotation(AnnotationInfo annotation)
    {
        return addAnnotation(ModelAnnotation.toAnnotation(annotation));
    }

    @Override
    public C addAnnotation(Annotation annotation)
    {
        return update(annotations -> ModelAnnotation.add(annotations, annotation));
    }

    @Override
    public C removeAnnotation(Predicate<AnnotationInfo> predicate)
    {
        return update(annotations -> annotations.removeIf(a -> predicate.test(ModelAnnotation.of(a))));
    }

    @Override
    public C removeAllAnnotations()
    {
        return update(Collection::clear);
    }

    @SuppressWarnings("unchecked")
    private C update(Consumer<Collection<Annotation>> action)
    {
        Declaration<?> declaration = (Declaration<?>) info;
        if (modified.add(declaration.element))
        {
            declaration.metadata.put(declaration.element, new LinkedHashSet<>(declaration.javaAnnotations()));
        }
        action.accept(declaration.metadata.get(declaration.element));
        return (C) this;
    }

    public static final class ClassConfigImpl extends Configs<ClassInfoImpl, ClassConfig> implements ClassConfig
    {
        public ClassConfigImpl(AnnotatedType<?> type)
        {
            super(new ClassInfoImpl(type), new HashSet<>());
        }

        @Override
        public Collection<MethodConfig> constructors()
        {
            return info().constructors().stream().<MethodConfig>map(m -> new MethodConfigImpl(m, modified)).toList();
        }

        @Override
        public Collection<MethodConfig> methods()
        {
            return info().methods().stream().<MethodConfig>map(m -> new MethodConfigImpl(m, modified)).toList();
        }

        @Override
        public Collection<FieldConfig> fields()
        {
            return info().fields().stream().<FieldConfig>map(f -> new FieldConfigImpl(f, modified)).toList();
        }

        public boolean isModified()
        {
            return !modified.isEmpty();
        }

        public void apply(AnnotatedTypeConfigurator<?> target)
        {
            apply(target.getAnnotated().getJavaClass(), target.getAnnotated().getAnnotations(), target::removeAll, target::add);
            target.fields().forEach(f -> apply(f.getAnnotated().getJavaMember(), f.getAnnotated().getAnnotations(), f::removeAll, f::add));
            target.methods().forEach(m -> apply(m.getAnnotated(), m::removeAll, m::add, m.params()));
            target.constructors().forEach(c -> apply(c.getAnnotated(), c::removeAll, c::add, c.params()));

            // The language model also exposes superinterface methods absent from OWB's class hierarchy.
            if (!modified.isEmpty() && target instanceof AnnotatedTypeConfiguratorImpl<?> configurator)
            {
                Set<Method> methods = modified.stream().map(e -> e instanceof Parameter p ? p.getDeclaringExecutable() : e)
                        .filter(Method.class::isInstance).map(Method.class::cast).filter(m -> m.getDeclaringClass().isInterface())
                        .collect(Collectors.toSet());
                for (var method : configurator.getNewAnnotatedType().addInterfaceMethods(methods))
                {
                    var m = new AnnotatedMethodConfiguratorImpl<>(method);
                    apply(m.getAnnotated(), m::removeAll, m::add, m.params());
                }
            }
        }

        private void apply(AnnotatedCallable<?> callable, Runnable clear, Consumer<Annotation> add, List<? extends AnnotatedParameterConfigurator<?>> params)
        {
            Executable member = (Executable) callable.getJavaMember();
            apply(member, callable.getAnnotations(), clear, add);
            Parameter[] parameters = member.getParameters();
            for (AnnotatedParameterConfigurator<?> param : params)
            {
                // Unlike the other configurators, OWB's parameter configurator does not read the content of a container annotation.
                apply(parameters[param.getAnnotated().getPosition()], param.getAnnotated().getAnnotations(), param::removeAll,
                        a -> Stream.concat(Stream.of(a), ModelTarget.contained(a)).forEach(param::add));
            }
        }

        private void apply(AnnotatedElement element, Set<Annotation> current, Runnable clear, Consumer<Annotation> add)
        {
            // Configurators can reconstruct members from reflection. Preserve the effective
            // annotations, including those supplied by an earlier portable extension.
            modified.remove(element);
            Collection<Annotation> annotations = info().containerAnnotations(element);
            if (annotations != null && !current.equals(annotations))
            {
                clear.run();
                annotations.forEach(add);
            }
        }
    }

    private static final class MethodConfigImpl extends Configs<MethodInfo, MethodConfig> implements MethodConfig
    {
        private MethodConfigImpl(MethodInfo info, Set<AnnotatedElement> modified)
        {
            super(info, modified);
        }

        @Override
        public List<ParameterConfig> parameters()
        {
            return info().parameters().stream().<ParameterConfig>map(p -> new ParameterConfigImpl(p, modified)).toList();
        }
    }

    private static final class FieldConfigImpl extends Configs<FieldInfo, FieldConfig> implements FieldConfig
    {
        private FieldConfigImpl(FieldInfo info, Set<AnnotatedElement> modified)
        {
            super(info, modified);
        }
    }

    private static final class ParameterConfigImpl extends Configs<ParameterInfo, ParameterConfig> implements ParameterConfig
    {
        private ParameterConfigImpl(ParameterInfo info, Set<AnnotatedElement> modified)
        {
            super(info, modified);
        }
    }
}
