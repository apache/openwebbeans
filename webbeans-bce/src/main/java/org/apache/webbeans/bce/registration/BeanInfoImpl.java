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
package org.apache.webbeans.bce.registration;

import java.lang.annotation.Annotation;
import java.util.Collection;
import java.util.Set;

import jakarta.annotation.Priority;
import jakarta.enterprise.inject.Alternative;
import jakarta.enterprise.inject.build.compatible.spi.BeanInfo;
import jakarta.enterprise.inject.build.compatible.spi.DisposerInfo;
import jakarta.enterprise.inject.build.compatible.spi.InjectionPointInfo;
import jakarta.enterprise.inject.build.compatible.spi.InterceptorInfo;
import jakarta.enterprise.inject.build.compatible.spi.ScopeInfo;
import jakarta.enterprise.inject.build.compatible.spi.StereotypeInfo;
import jakarta.enterprise.inject.spi.Annotated;
import jakarta.enterprise.inject.spi.AnnotatedField;
import jakarta.enterprise.inject.spi.AnnotatedMember;
import jakarta.enterprise.inject.spi.AnnotatedMethod;
import jakarta.enterprise.inject.spi.AnnotatedParameter;
import jakarta.enterprise.inject.spi.AnnotatedType;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.InterceptionType;
import jakarta.enterprise.inject.spi.Interceptor;
import jakarta.enterprise.inject.spi.Prioritized;
import jakarta.enterprise.inject.spi.ProcessBean;
import jakarta.enterprise.inject.spi.ProcessProducerField;
import jakarta.enterprise.inject.spi.ProcessProducerMethod;
import jakarta.enterprise.inject.spi.ProcessSyntheticBean;
import jakarta.enterprise.lang.model.AnnotationInfo;
import jakarta.enterprise.lang.model.declarations.ClassInfo;
import jakarta.enterprise.lang.model.declarations.DeclarationInfo;
import jakarta.enterprise.lang.model.declarations.FieldInfo;
import jakarta.enterprise.lang.model.declarations.MethodInfo;
import jakarta.enterprise.lang.model.declarations.ParameterInfo;
import jakarta.enterprise.lang.model.types.Type;
import jakarta.inject.Named;

import org.apache.webbeans.bce.model.ClassInfoImpl;
import org.apache.webbeans.bce.model.ModelAnnotation;
import org.apache.webbeans.bce.model.ModelTypes;

public class BeanInfoImpl implements BeanInfo
{
    protected final Bean<?> bean;
    protected final Annotated annotated;
    private final AnnotatedParameter<?> disposed;
    private final BeanManager manager;

    public static BeanInfoImpl of(ProcessBean<?> event, BeanManager manager)
    {
        Annotated annotated = event instanceof ProcessSyntheticBean<?> ? null : event.getAnnotated();
        if (event.getBean() instanceof Interceptor<?> interceptor)
        {
            return new InterceptorInfoImpl(interceptor, annotated, manager);
        }
        AnnotatedParameter<?> disposed = event instanceof ProcessProducerMethod<?, ?> method ? method.getAnnotatedDisposedParameter()
                : event instanceof ProcessProducerField<?, ?> field ? field.getAnnotatedDisposedParameter() : null;
        return new BeanInfoImpl(event.getBean(), annotated, disposed, manager);
    }

    BeanInfoImpl(Bean<?> bean, Annotated annotated, AnnotatedParameter<?> disposed, BeanManager manager)
    {
        this.bean = bean;
        this.annotated = annotated;
        this.disposed = disposed;
        this.manager = manager;
    }

    @Override
    public ScopeInfo scope()
    {
        return scope(bean.getScope(), manager);
    }

    private static ScopeInfo scope(Class<? extends Annotation> type, BeanManager manager)
    {
        return new Scope(new ClassInfoImpl(type), manager.isNormalScope(type));
    }

    @Override
    public Collection<Type> types()
    {
        return bean.getTypes().stream().map(ModelTypes::type).toList();
    }

    @Override
    public Collection<AnnotationInfo> qualifiers()
    {
        return ModelAnnotation.of(bean.getQualifiers());
    }

    @Override
    public ClassInfo declaringClass()
    {
        if (isSynthetic())
        {
            return null;
        }
        return new ClassInfoImpl(annotated instanceof AnnotatedMember<?> member ? member.getDeclaringType() : (AnnotatedType<?>) annotated);
    }

    @Override
    public boolean isClassBean()
    {
        return annotated instanceof AnnotatedType<?>;
    }

    @Override
    public boolean isProducerMethod()
    {
        return annotated instanceof AnnotatedMethod<?>;
    }

    @Override
    public boolean isProducerField()
    {
        return annotated instanceof AnnotatedField<?>;
    }

    @Override
    public boolean isSynthetic()
    {
        return annotated == null;
    }

    @Override
    public MethodInfo producerMethod()
    {
        return isProducerMethod() ? ClassInfoImpl.declaration(annotated).asMethod() : null;
    }

    @Override
    public FieldInfo producerField()
    {
        return isProducerField() ? ClassInfoImpl.declaration(annotated).asField() : null;
    }

    @Override
    public boolean isAlternative()
    {
        return bean.isAlternative();
    }

    @Override
    public Integer priority()
    {
        if (bean instanceof Prioritized prioritized)
        {
            return prioritized.getPriority();
        }
        Priority priority = isSynthetic() ? null : annotated.getAnnotation(Priority.class);
        return priority == null ? null : priority.value();
    }

    @Override
    public String name()
    {
        return bean.getName();
    }

    @Override
    public DisposerInfo disposer()
    {
        return disposed == null ? null : new Disposer(ClassInfoImpl.declaration(disposed).asParameter());
    }

    @Override
    public Collection<StereotypeInfo> stereotypes()
    {
        return bean.getStereotypes().stream().<StereotypeInfo>map(s -> new Stereotype(manager.getStereotypeDefinition(s), manager)).toList();
    }

    @Override
    public Collection<InjectionPointInfo> injectionPoints()
    {
        return bean.getInjectionPoints().stream().<InjectionPointInfo>map(ip -> new Injection(
                ModelTypes.type(ip.getType()), ModelAnnotation.of(ip.getQualifiers()), ClassInfoImpl.declaration(ip.getAnnotated()))).toList();
    }

    @Override
    public String toString()
    {
        return bean.toString();
    }

    private record Scope(ClassInfo annotation, boolean isNormal) implements ScopeInfo
    {
    }

    private record Disposer(ParameterInfo disposedParameter) implements DisposerInfo
    {
        @Override
        public MethodInfo disposerMethod()
        {
            return disposedParameter.declaringMethod();
        }
    }

    private record Injection(Type type, Collection<AnnotationInfo> qualifiers, DeclarationInfo declaration) implements InjectionPointInfo
    {
    }

    private record Stereotype(Set<Annotation> annotations, BeanManager manager) implements StereotypeInfo
    {
        @Override
        public ScopeInfo defaultScope()
        {
            return annotations.stream().map(Annotation::annotationType).filter(manager::isScope).findFirst().map(t -> scope(t, manager)).orElse(null);
        }

        @Override
        public Collection<AnnotationInfo> interceptorBindings()
        {
            return annotations.stream().filter(a -> manager.isInterceptorBinding(a.annotationType())).map(ModelAnnotation::of).toList();
        }

        @Override
        public boolean isAlternative()
        {
            return annotations.stream().anyMatch(Alternative.class::isInstance);
        }

        @Override
        public Integer priority()
        {
            return annotations.stream().filter(Priority.class::isInstance).map(Priority.class::cast).map(Priority::value).findFirst().orElse(null);
        }

        @Override
        public boolean isNamed()
        {
            return annotations.stream().anyMatch(Named.class::isInstance);
        }
    }

    private static final class InterceptorInfoImpl extends BeanInfoImpl implements InterceptorInfo
    {
        private InterceptorInfoImpl(Interceptor<?> interceptor, Annotated annotated, BeanManager manager)
        {
            super(interceptor, annotated, null, manager);
        }

        @Override
        public Collection<AnnotationInfo> interceptorBindings()
        {
            return ModelAnnotation.of(((Interceptor<?>) bean).getInterceptorBindings());
        }

        @Override
        public boolean intercepts(InterceptionType type)
        {
            return ((Interceptor<?>) bean).intercepts(type);
        }
    }
}
