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
package org.apache.webbeans.inject.instance;

import java.io.EOFException;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.OptionalDataException;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.lang.annotation.Annotation;
import java.lang.reflect.Member;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.context.spi.AlterableContext;
import jakarta.enterprise.context.spi.Context;
import jakarta.enterprise.context.spi.Contextual;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.spi.Annotated;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.InjectionPoint;
import jakarta.enterprise.util.TypeLiteral;
import jakarta.inject.Provider;

import org.apache.webbeans.annotation.DefaultLiteral;
import org.apache.webbeans.config.OWBLogConst;
import org.apache.webbeans.config.OwbParametrizedTypeImpl;
import org.apache.webbeans.config.WebBeansContext;
import org.apache.webbeans.container.BeanManagerImpl;
import org.apache.webbeans.container.InjectionResolver;
import org.apache.webbeans.context.creational.CreationalContextImpl;
import org.apache.webbeans.intercept.NormalScopedBeanInterceptorHandler;
import org.apache.webbeans.logger.WebBeansLoggerFacade;
import org.apache.webbeans.proxy.OwbNormalScopeProxy;
import org.apache.webbeans.util.ClassUtil;
import org.apache.webbeans.util.InjectionExceptionUtil;
import org.apache.webbeans.util.OwbCustomObjectInputStream;
import org.apache.webbeans.util.WebBeansUtil;

/**
 * Implements the {@link Instance} interface.
 * 
 * @param <T> specific instance type
 */
public class InstanceImpl<T> implements Instance<T>, Serializable
{
    private static final long serialVersionUID = -8401944412490389024L;

    private static final Logger logger = WebBeansLoggerFacade.getLogger(InstanceImpl.class);

    /** Injected class type */
    private Type injectionClazz;

    /**
     * injection point, needed for injection into producer method and used to determine the BDA it was loaded from or null.
     */
    private InjectionPoint injectionPoint;

    /** Qualifier annotations appeared on the injection point */
    private Set<Annotation> qualifierAnnotations = new HashSet<>();

    private WebBeansContext webBeansContext;

    /** The Instance this one got selected from or {@code null} */
    private transient InstanceImpl<?> parent;

    /**
     * The dependent objects obtained from this Instance or any selection of it, shared by the whole tree of selections.
     * Different producers might return the same object, thus there is one entry per bean. Guarded by itself.
     */
    private transient Map<Object, List<DependentObject>> dependents;

    private boolean strictValidation;

    /**
     * Creates new instance.
     * 
     * @param injectionClazz injection class type
     * @param injectionPoint null or injection point
     * @param webBeansContext
     * @param qualifiers qualifier annotations
     */
    public InstanceImpl(Type injectionClazz, InjectionPoint injectionPoint, WebBeansContext webBeansContext, Annotation... qualifiers)
    {
        this(null, injectionClazz, injectionPoint, webBeansContext, qualifiers);
    }

    private InstanceImpl(InstanceImpl<?> parent, Type injectionClazz, InjectionPoint injectionPoint,
                         WebBeansContext webBeansContext, Annotation... qualifiers)
    {
        this.parent = parent;
        dependents = parent == null ? new IdentityHashMap<>(1) : parent.dependents;
        this.injectionClazz = injectionClazz;
        this.injectionPoint = injectionPoint;

        this.webBeansContext = webBeansContext;
        strictValidation = webBeansContext.getOpenWebBeansConfiguration().strictDynamicValidation();

        if (strictValidation)
        {
            webBeansContext.getAnnotationManager().checkQualifierConditions(qualifiers);
        }

        for (Annotation ann : qualifiers)
        {
            qualifierAnnotations.add(ann);
        }
    }

    @Override
    public Handle<T> getHandle()
    {
        return new HandleImpl<T>(getBean());
    }

    @Override
    public Iterable<? extends Handle<T>> handles()
    {
        return resolveBeans().stream()
            .map(bean -> (Handle<T>)new HandleImpl(bean))
            .collect(Collectors.toList());
    }

    /**
     * Returns the bean instance with given qualifier annotations.
     * 
     * @return bean instance
     */
    @Override
    public T get()
    {

        Bean<?> bean = getBean();

        return create(bean);
    }

    private Bean<?> getBean()
    {
        Set<Bean<?>> beans = resolveBeans();

        Bean<?> bean = webBeansContext.getBeanManagerImpl().resolve(beans);

        if (bean == null)
        {
            Annotation[] anns = new Annotation[qualifierAnnotations.size()];
            anns = qualifierAnnotations.toArray(anns);
            InjectionExceptionUtil.throwUnsatisfiedResolutionException(ClassUtil.getClazz(injectionClazz), injectionPoint, anns);
        }
        return bean;
    }


    /**
     * Returns set of resolved beans.
     * 
     * @return set of resolved beans
     */
    private Set<Bean<?>> resolveBeans()
    {
        Annotation[] anns = new Annotation[qualifierAnnotations.size()];
        anns = qualifierAnnotations.toArray(anns);

        InjectionResolver injectionResolver = webBeansContext.getBeanManagerImpl().getInjectionResolver();

        Bean<?> injectionPointBean = injectionPoint != null ? injectionPoint.getBean() : null;
        Class<?> injectionPointClass = null;
        if (injectionPointBean != null)
        {
            injectionPointClass = injectionPointBean.getBeanClass();
        }
        Set<Bean<?>> beans = injectionResolver.implResolveByType(false, injectionClazz, injectionPointClass, anns);
        return injectionResolver.resolveAll(beans);
    }
    
    /**
     * {@inheritDoc}
     */
    @Override
    public boolean isAmbiguous()
    {
        Set<Bean<?>> beans = resolveBeans();
        
        return beans.size() > 1;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean isUnsatisfied()
    {
        Set<Bean<?>> beans = resolveBeans();
        
        return beans.isEmpty();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Instance<T> select(final Annotation... qualifiers)
    {
        if (strictValidation)
        {
            webBeansContext.getAnnotationManager().checkQualifierConditions(qualifiers);
        }

        final Annotation[] newQualifiersArray = qualifiers.length == 0?
                qualifierAnnotations.toArray(new Annotation[0]) :
                concatenateQualifiers(qualifiers);
        return new InstanceImpl<>(
            this, injectionClazz, injectionPoint == null ? null : new InstanceInjectionPoint(injectionPoint, newQualifiersArray),
            webBeansContext, newQualifiersArray);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public <U extends T> Instance<U> select(Class<U> subtype, Annotation... qualifiers)
    {
        if (strictValidation)
        {
            webBeansContext.getAnnotationManager().checkQualifierConditions(qualifiers);
        }

        Type sub = subtype;
        if(sub == null)
        {
            sub = injectionClazz;
        }

        final Annotation[] effectiveQualifiers = qualifiers != null && qualifiers.length > 0
            ? concatenateQualifiers(qualifiers)
            : qualifierAnnotations.toArray(new Annotation[0]);
        final InjectionPoint nextInjectionPoint = injectionPoint == null ? null
            : new InstanceInjectionPoint(injectionPoint, effectiveQualifiers, instanceTypeOverrideForSelectClass(injectionPoint, sub));
        return new InstanceImpl<>(this, sub, nextInjectionPoint, webBeansContext, effectiveQualifiers);
    }

    /**
     * OWB-1155: only override {@link InjectionPoint#getType()} to {@code Instance<subtype>} when the
     * current injection point already represents an {@code Instance<…>} dependency. Otherwise
     * (e.g. {@code BeanConfiguratorImpl#createInstance} uses {@code Object} with the field's
     * {@link InjectionPoint}) forcing {@code Instance<subtype>} breaks {@link org.apache.webbeans.portable.InjectionPointProducer}.
     */
    private static Type instanceTypeOverrideForSelectClass(InjectionPoint injectionPoint, Type sub)
    {
        Type t = injectionPoint.getType();
        if (!ParameterizedType.class.isInstance(t))
        {
            return null;
        }
        ParameterizedType pt = ParameterizedType.class.cast(t);
        if (pt.getRawType() != Instance.class)
        {
            return null;
        }
        return new OwbParametrizedTypeImpl(null, Instance.class, sub);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public <U extends T> Instance<U> select(TypeLiteral<U> subtype, Annotation... qualifiers)
    {        
        return select(subtype.getRawType(), qualifiers);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Iterator<T> iterator()
    {
        final Iterator<Bean<?>> beans = resolveBeans().iterator();
        return new Iterator<T>()
        {
            @Override
            public boolean hasNext()
            {
                return beans.hasNext();
            }

            @Override
            public T next()
            {
                return create(beans.next());
            }
        };
    }

    private Annotation[] concatenateQualifiers(final Annotation[] additionalQualifiers)
    {
        return Stream.concat(
                        qualifierAnnotations.stream()
                                .filter(it -> it.annotationType() != Any.class) // no more relevant if there is another one
                                // see org.apache.webbeans.portable.InstanceProducer.produce
                                // NOT equals() to respect user request but ==
                                .filter(it -> it != DefaultLiteral.INSTANCE),
                        Stream.of(additionalQualifiers))
                .toArray(Annotation[]::new);
    }

    public void destroy(T instance)
    {
        if (instance == null)
        {
            throw new NullPointerException("instance is null, can't be destroyed");
        }
        if (instance instanceof OwbNormalScopeProxy)
        {
            OwbNormalScopeProxy proxy = (OwbNormalScopeProxy) instance;
            Provider<T> provider = webBeansContext.getNormalScopeProxyFactory().getInstanceProvider(proxy);
            NormalScopedBeanInterceptorHandler handler = (NormalScopedBeanInterceptorHandler)provider;
            Bean<T> bean = (Bean<T>)handler.getBean();
            Class<? extends Annotation> beanScope = bean.getScope();
            Context currentContext = webBeansContext.getBeanManagerImpl().getContext(beanScope);
            if (currentContext instanceof AlterableContext)
            {
                AlterableContext alterableContext = (AlterableContext)currentContext;
                alterableContext.destroy(bean);
            }
            else
            {
                throw new UnsupportedOperationException("Not AlterableContext so you can't call destroy youself");
            }
        }
        else
        {
            DependentObject dependent = removeDependent(instance);
            if (dependent != null)
            {
                dependent.destroy(instance);
            }
        }
    }

    /**
     * @return the removed entry or {@code null} if the instance is no dependent object of this tree of selections,
     *         e.g. because it is a &#064;Singleton or already got destroyed.
     */
    private DependentObject removeDependent(T instance)
    {
        synchronized (dependents)
        {
            List<DependentObject> candidates = dependents.get(instance);
            if (candidates == null)
            {
                return null;
            }
            DependentObject dependent = candidates.stream()
                .filter(candidate -> candidate.origin == this)
                .findFirst()
                .orElse(candidates.get(0));
            candidates.remove(dependent);
            if (candidates.isEmpty())
            {
                dependents.remove(instance);
            }
            return dependent;
        }
    }

    private void addDependent(T instance, CreationalContextImpl<?> creationalContext)
    {
        Contextual<T> contextual = creationalContext.removeDependent(instance);
        synchronized (dependents)
        {
            List<DependentObject> candidates = dependents.computeIfAbsent(instance, key -> new ArrayList<>(1));
            DependentObject dependent = candidates.stream()
                .filter(candidate -> candidate.contextual == contextual)
                .findFirst()
                .orElse(null);
            if (dependent == null)
            {
                dependent = new DependentObject(this, contextual);
                candidates.add(dependent);
            }
            // a producer might always return the same object, don't pile up empty contexts for it
            if (dependent.creationalContexts.isEmpty() || creationalContext.hasDependents())
            {
                dependent.creationalContexts.add(creationalContext);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private T create(Bean<?> bean)
    {
        BeanManagerImpl beanManager = webBeansContext.getBeanManagerImpl();
        CreationalContextImpl<?> creationalContext = beanManager.createCreationalContext(bean);

        creationalContext.putInjectionPoint(injectionPoint);
        try
        {
            T reference = (T) beanManager.getReference(bean, injectionClazz, creationalContext);
            if (bean.getScope() == Dependent.class)
            {
                // all other scopes own their contextual instances, including the dependent objects of those
                addDependent(reference, creationalContext);
            }
            return reference;
        }
        finally
        {
            creationalContext.removeInjectionPoint();
        }
    }
    
    private void writeObject(java.io.ObjectOutputStream op) throws IOException
    {
        ObjectOutputStream oos = new ObjectOutputStream(op);
        oos.writeObject(injectionClazz);
        oos.writeObject(qualifierAnnotations);
        oos.writeObject(injectionPoint);
        
        oos.flush();
    }
    
    private void readObject(java.io.ObjectInputStream in) throws IOException, ClassNotFoundException
    {
        webBeansContext = WebBeansContext.currentInstance();
        dependents = new IdentityHashMap<>(1);
        ObjectInputStream inputStream = new OwbCustomObjectInputStream(in, WebBeansUtil.getCurrentClassLoader());
        injectionClazz = (Type)inputStream.readObject();
        qualifierAnnotations = (Set<Annotation>)inputStream.readObject();
        injectionPoint = (InjectionPoint) inputStream.readObject();
    }
    
    public String toString()
    {
        StringBuilder builder = new StringBuilder();
        builder.append("Instance<");
        builder.append(ClassUtil.getClazz(injectionClazz).getName());
        builder.append("> injectionPointClazz=").append(injectionPoint);
        
        builder.append(",with qualifier annotations {");
        int i = 0;
        for (Annotation qualifier : qualifierAnnotations)
        {
            if (i != 0)
            {
                builder.append(",");
            }

            builder.append(qualifier.toString());
            i++;
        }

        builder.append("}");

        return builder.toString();
    }

    /**
     * Destroys all remaining dependent objects obtained from this Instance or any selection of it.
     */
    public void release()
    {
        Map<Object, List<DependentObject>> released = new IdentityHashMap<>();
        synchronized (dependents)
        {
            dependents.forEach((instance, candidates) ->
            {
                List<DependentObject> owned = candidates.stream()
                    .filter(candidate -> isSameOrSelection(candidate.origin))
                    .collect(Collectors.toList());
                candidates.removeAll(owned);
                released.put(instance, owned);
            });
            dependents.values().removeIf(List::isEmpty);
        }
        // destroying invokes user code which might use this Instance again
        released.forEach((instance, owned) -> owned.forEach(dependent ->
        {
            try
            {
                dependent.destroy(instance);
            }
            catch (RuntimeException e)
            {
                // must not prevent the destruction of the others
                logger.log(Level.SEVERE, WebBeansLoggerFacade.constructMessage(OWBLogConst.FATAL_0001, dependent.contextual), e);
            }
        }));
    }

    private boolean isSameOrSelection(InstanceImpl<?> instance)
    {
        for (InstanceImpl<?> current = instance; current != null; current = current.parent)
        {
            if (current == this)
            {
                return true;
            }
        }
        return false;
    }

    private static final class DependentObject
    {
        private final InstanceImpl<?> origin;
        private final Contextual<?> contextual;
        private final List<CreationalContextImpl<?>> creationalContexts = new ArrayList<>(1);

        private DependentObject(InstanceImpl<?> origin, Contextual<?> contextual)
        {
            this.origin = origin;
            this.contextual = contextual;
        }

        @SuppressWarnings("unchecked")
        private void destroy(Object instance)
        {
            if (contextual != null)
            {
                ((Contextual<Object>) contextual).destroy(instance, (CreationalContextImpl<Object>) creationalContexts.get(0));
            }
            creationalContexts.forEach(CreationalContextImpl::release);
        }
    }

    private static class InstanceInjectionPoint implements InjectionPoint, Serializable
    {
        private InjectionPoint delegate;
        private Set<Annotation> qualifiers;
        private Type typeOverride;

        protected InstanceInjectionPoint(InjectionPoint injectionPoint, Annotation[] newQualifiersArray)
        {
            this(injectionPoint, newQualifiersArray, null);
        }

        protected InstanceInjectionPoint(InjectionPoint injectionPoint, Annotation[] newQualifiersArray, Type typeOverride)
        {
            this.delegate = injectionPoint;
            this.qualifiers = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(newQualifiersArray)));
            this.typeOverride = typeOverride;
        }

        @Override
        public Type getType()
        {
            return typeOverride != null ? typeOverride : delegate.getType();
        }

        @Override
        public Set<Annotation> getQualifiers()
        {
            return qualifiers;
        }

        @Override
        public Bean<?> getBean()
        {
            return delegate.getBean();
        }

        @Override
        public Member getMember()
        {
            return delegate.getMember();
        }

        @Override
        public Annotated getAnnotated()
        {
            return delegate.getAnnotated();
        }

        @Override
        public boolean isDelegate()
        {
            return delegate.isDelegate();
        }

        @Override
        public boolean isTransient()
        {
            return delegate.isTransient();
        }

        private void readObject(ObjectInputStream inp) throws IOException, ClassNotFoundException
        {
            OwbCustomObjectInputStream owbCustomObjectInputStream = new OwbCustomObjectInputStream(inp, WebBeansUtil.getCurrentClassLoader());
            qualifiers = Set.class.cast(owbCustomObjectInputStream.readObject());
            delegate = InjectionPoint.class.cast(owbCustomObjectInputStream.readObject());
            try
            {
                typeOverride = Type.class.cast(owbCustomObjectInputStream.readObject());
            }
            catch (EOFException | OptionalDataException ex)
            {
                typeOverride = null;
            }
        }

        private void writeObject(ObjectOutputStream op) throws IOException
        {
            ObjectOutputStream out = new ObjectOutputStream(op);
            out.writeObject(qualifiers);
            out.writeObject(delegate);
            out.writeObject(typeOverride);
        }
    }

    public class HandleImpl<X> implements Instance.Handle<X>
    {
        private final Bean<X> bean;
        private boolean destroyed = false;
        private X contextualReference = null;

        public HandleImpl(Bean<?> bean)
        {
            this.bean = (Bean<X>) bean;
        }

        @Override
        public X get()
        {
            if (destroyed)
            {
                throw new IllegalStateException("Contextual Reference already destroyed");
            }
            if (contextualReference == null)
            {
                contextualReference = (X) create(bean);
            }

            return contextualReference;
        }

        @Override
        public Bean<X> getBean()
        {
            return bean;
        }

        @Override
        public void destroy()
        {
            if (!destroyed && contextualReference != null)
            {
                InstanceImpl.this.destroy((T) contextualReference);
                destroyed = true;
            }
        }

        @Override
        public void close()
        {
            destroy();
        }
    }

}
