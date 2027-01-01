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
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.context.spi.CreationalContext;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Vetoed;
import jakarta.enterprise.inject.build.compatible.spi.Parameters;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticBeanDisposer;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.InjectionPoint;
import jakarta.enterprise.util.TypeLiteral;

import org.apache.webbeans.annotation.DefaultLiteral;
import org.apache.webbeans.component.InjectionPointBean;
import org.apache.webbeans.config.WebBeansContext;
import org.apache.webbeans.context.creational.CreationalContextImpl;
import org.apache.webbeans.inject.impl.InjectionPointFactory;
import org.apache.webbeans.inject.impl.InjectionPointImpl;
import org.apache.webbeans.inject.instance.InstanceImpl;

/**
 * Owns the dependent objects of a synthetic creator or disposer.
 * It is registered as a synthetic bean and must not be discovered as well if this archive gets scanned.
 */
@Vetoed
class Lookup implements AutoCloseable, Serializable
{
    private static final long serialVersionUID = 1L;

    private final ConcurrentLinkedDeque<Reference<?>> dependents = new ConcurrentLinkedDeque<>();
    private transient WebBeansContext webBeansContext;
    private transient InjectionPoint point;
    /** All disposers of the running container. Only available if the container has created this lookup. */
    private final transient Map<String, Disposer<?>> disposers;
    private Object product;
    private String disposer;

    Lookup()
    {
        this(Map.of());
    }

    Lookup(Map<String, Disposer<?>> disposers)
    {
        this.disposers = disposers;
    }

    Instance<Object> open(CreationalContext<?> owner, boolean dependent)
    {
        CreationalContextImpl<?> context = (CreationalContextImpl<?>) owner;
        InjectionPoint point = dependent ? context.getInjectionPoint() : null;
        if (dependent && point == null)
        {
            point = InjectionPointFactory.getVirtualInjectionPoint(context.getBean());
        }
        else if (point != null && point.getType() instanceof ParameterizedType type && type.getRawType() == Instance.class)
        {
            point = new InjectionPointImpl(point.getBean(), type.getActualTypeArguments()[0], point.getQualifiers(),
                    point.getAnnotated(), point.getMember(), point.isDelegate(), point.isTransient());
        }
        return open(context.getWebBeansContext(), point);
    }

    Instance<Object> open(WebBeansContext context, InjectionPoint point)
    {
        this.webBeansContext = context;
        this.point = point;
        return new Selection<>(null, Object.class, DefaultLiteral.INSTANCE);
    }

    private WebBeansContext context()
    {
        return webBeansContext == null ? WebBeansContext.currentInstance() : webBeansContext;
    }

    /** The parameters of a disposer can contain an invoker, which is not serializable. Keep only the key. */
    void disposeWith(Object instance, String key)
    {
        product = instance;
        disposer = key;
    }

    record Disposer<T>(Class<? extends SyntheticBeanDisposer<T>> type, Parameters params)
    {
        @SuppressWarnings("unchecked")
        private void dispose(Object product, WebBeansContext context)
        {
            try (Lookup lookup = new Lookup())
            {
                SyntheticComponentsImpl.instantiate(type).dispose((T) product, lookup.open(context, null), params);
            }
        }
    }

    private Disposer<?> disposer(String key)
    {
        Map<String, Disposer<?>> available = disposers;
        if (available == null)
        {
            // This lookup was passivated. Ask the container for a new one.
            var manager = context().getBeanManagerImpl();
            Bean<?> bean = manager.resolve(manager.getBeans(Lookup.class));
            available = ((Lookup) manager.getReference(bean, Lookup.class, manager.createCreationalContext(bean))).disposers;
        }
        Disposer<?> result = available.get(key);
        if (result == null)
        {
            throw new IllegalStateException("Missing disposer for " + key);
        }
        return result;
    }

    @Override
    public void close()
    {
        try
        {
            // The product's dependencies must still be usable during disposal.
            if (product != null)
            {
                Object instance = product;
                product = null;
                disposer(disposer).dispose(instance, context());
            }
        }
        finally
        {
            Reference<?> reference;
            while ((reference = dependents.pollLast()) != null)
            {
                reference.release();
            }
        }
    }

    // Reuse OWB resolution and validation. Each acquired reference has its own lifecycle.
    private final class Selection<T> extends InstanceImpl<T>
    {
        private static final long serialVersionUID = 1L;
        private final Selection<?> parent;
        private final Type type;
        private final Annotation[] qualifiers;

        private Selection(Selection<?> parent, Type type, Annotation... qualifiers)
        {
            super(type, null, context(), qualifiers);
            this.parent = parent;
            this.type = type;
            this.qualifiers = qualifiers;
        }

        @Override
        public Instance<T> select(Annotation... additional)
        {
            return selectType(type, additional);
        }

        @Override
        public <U extends T> Instance<U> select(Class<U> subtype, Annotation... additional)
        {
            return selectType(subtype == null ? type : subtype, additional);
        }

        @Override
        public <U extends T> Instance<U> select(TypeLiteral<U> subtype, Annotation... additional)
        {
            return selectType(subtype.getType(), additional);
        }

        private <U extends T> Instance<U> selectType(Type subtype, Annotation[] additional)
        {
            Annotation[] combined = additional == null || additional.length == 0 ? qualifiers : Stream.concat(Arrays.stream(qualifiers)
                    .filter(q -> q.annotationType() != Any.class && q != DefaultLiteral.INSTANCE), Arrays.stream(additional))
                    .toArray(Annotation[]::new);
            return new Selection<>(this, subtype, combined);
        }

        @Override
        public T get()
        {
            return getHandle().get();
        }

        @Override
        public Handle<T> getHandle()
        {
            return new Reference<>(this, super.getHandle().getBean());
        }

        @Override
        public Iterable<Reference<T>> handles()
        {
            return () -> StreamSupport.stream(super.handles().spliterator(), false)
                    .map(handle -> new Reference<>(this, handle.getBean())).iterator();
        }

        @Override
        public Iterator<T> iterator()
        {
            return handlesStream().map(Handle::get).iterator();
        }

        @Override
        public void destroy(T instance)
        {
            for (Reference<?> reference : dependents)
            {
                if (reference.value == instance)
                {
                    // Two sibling selections may have produced the same object with different disposers.
                    for (Selection<?> owner = reference.selection; owner != null; owner = owner.parent)
                    {
                        if (owner == this)
                        {
                            reference.destroy();
                            return;
                        }
                    }
                }
            }
            super.destroy(instance);
        }
    }

    private final class Reference<T> implements Instance.Handle<T>, Serializable
    {
        private static final long serialVersionUID = 1L;

        // Only the product and its creational context are needed after passivation.
        private final transient Selection<T> selection;
        private final transient Bean<T> bean;
        private CreationalContext<?> context;
        private T value;
        private boolean destroyed;

        private Reference(Selection<T> selection, Bean<T> bean)
        {
            this.selection = selection;
            this.bean = bean;
        }

        @Override
        @SuppressWarnings("unchecked")
        public Bean<T> getBean()
        {
            if (bean == null && context instanceof CreationalContextImpl<?> restored)
            {
                return (Bean<T>) restored.getBean();
            }
            return bean;
        }

        @Override
        @SuppressWarnings("unchecked")
        public T get()
        {
            if (destroyed)
            {
                throw new IllegalStateException("Handle was destroyed");
            }
            if (context == null && selection == null)
            {
                throw new IllegalStateException("The producing Instance is no longer available");
            }
            if (bean instanceof InjectionPointBean)
            {
                return (T) point;
            }
            if (context == null)
            {
                var manager = context().getBeanManagerImpl();
                var creation = manager.createCreationalContext(bean);
                try
                {
                    value = (T) manager.getReference(bean, selection.type, creation);
                    context = creation;
                    if (value != null && bean.getScope() == Dependent.class)
                    {
                        dependents.add(this);
                    }
                }
                finally
                {
                    if (value == null)
                    {
                        creation.release();
                    }
                }
            }
            return value;
        }

        @Override
        public void destroy()
        {
            if (!destroyed && value != null)
            {
                // The selection and bean metadata are transient. The owner still tracks
                // a passivated dependent together with its creational context.
                if (dependents.remove(this))
                {
                    release();
                }
                else if (selection != null)
                {
                    destroyed = true;
                    selection.destroy(value);
                }
            }
        }

        private void release()
        {
            destroyed = true;
            context.release();
        }

        @Override
        public void close()
        {
            destroy();
        }
    }
}
