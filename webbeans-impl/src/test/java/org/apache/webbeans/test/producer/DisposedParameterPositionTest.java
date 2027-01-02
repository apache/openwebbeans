/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.webbeans.test.producer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Disposes;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.spi.AnnotatedMethod;
import jakarta.enterprise.inject.spi.AnnotatedParameter;
import jakarta.enterprise.inject.spi.AnnotatedType;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.inject.spi.ProcessAnnotatedType;
import jakarta.enterprise.inject.spi.ProcessProducerField;
import jakarta.enterprise.inject.spi.ProcessProducerMethod;
import jakarta.enterprise.util.AnnotationLiteral;

import org.apache.webbeans.test.AbstractUnitTest;
import org.junit.Test;

public class DisposedParameterPositionTest extends AbstractUnitTest
{
    private final DisposerExtension extension = new DisposerExtension();

    @Test
    public void producerMethod()
    {
        start(MethodProducer.class);
        assertDisposedParameter(Product.class, 1);
        assertDisposedParameter(OtherProduct.class, 2);
    }

    @Test
    public void producerField()
    {
        start(FieldProducer.class);
        assertDisposedParameter(Product.class, 1);
        assertDisposedParameter(OtherProduct.class, 2);
    }

    @Test
    public void producerMethodWithDisposesAddedByExtension()
    {
        addExtension(new AddDisposesExtension());
        start(MethodProducerWithoutDisposes.class);
        assertDisposedParameter(Product.class, 1);
    }

    @Test
    public void producerFieldWithDisposesAddedByExtension()
    {
        addExtension(new AddDisposesExtension());
        start(FieldProducerWithoutDisposes.class);
        assertDisposedParameter(Product.class, 1);
    }

    @Test
    public void disposerListedTwiceByExtension()
    {
        addExtension(new DuplicateMethodsExtension());
        start(MethodProducer.class);
        assertDisposedParameter(Product.class, 1);
        assertDisposedParameter(OtherProduct.class, 2);
    }

    @Test
    public void disposesRemovedFromAlreadyCachedType()
    {
        addExtension(new RemoveDisposesFromCachedTypeExtension());
        start(MethodProducer.class);
        assertDisposedParameter(Product.class, 1);
        assertDisposedParameter(OtherProduct.class, 2);
    }

    private void start(final Class<?> producer)
    {
        addExtension(extension);
        startContainer(producer, Service.class);
    }

    private void assertDisposedParameter(final Class<?> type, final int position)
    {
        final AnnotatedParameter<?> parameter = extension.disposedParameters.get(type);
        assertNotNull(parameter);
        assertEquals(position, parameter.getPosition());
        assertEquals(type, parameter.getBaseType());
        assertTrue(parameter.isAnnotationPresent(Disposes.class));
    }

    public static class Product
    {
    }

    public static class OtherProduct
    {
    }

    @Dependent
    public static class Service
    {
    }

    @Dependent
    public static class MethodProducer
    {
        @Produces
        public Product product()
        {
            return new Product();
        }

        @Produces
        public OtherProduct otherProduct()
        {
            return new OtherProduct();
        }

        public void dispose(final Product injected, @Disposes final Product product, final Service service)
        {
            // the disposed parameter does not have to be the first one
        }

        public void disposeOther(final Service service, final OtherProduct injected, @Disposes final OtherProduct product)
        {
            // the disposed parameter does not have to be the first one
        }
    }

    @Dependent
    public static class FieldProducer
    {
        @Produces
        private final Product product = new Product();

        @Produces
        private final OtherProduct otherProduct = new OtherProduct();

        public void dispose(final Product injected, @Disposes final Product product, final Service service)
        {
            // the disposed parameter does not have to be the first one
        }

        public void disposeOther(final Service service, final OtherProduct injected, @Disposes final OtherProduct product)
        {
            // the disposed parameter does not have to be the first one
        }
    }

    @Dependent
    public static class MethodProducerWithoutDisposes
    {
        @Produces
        public Product product()
        {
            return new Product();
        }

        public void dispose(final Service service, final Product product)
        {
            // @Disposes gets added by AddDisposesExtension
        }
    }

    @Dependent
    public static class FieldProducerWithoutDisposes
    {
        @Produces
        private final Product product = new Product();

        public void dispose(final Service service, final Product product)
        {
            // @Disposes gets added by AddDisposesExtension
        }
    }

    public static class DisposerExtension implements Extension
    {
        private final Map<Type, AnnotatedParameter<?>> disposedParameters = new HashMap<>();

        public <T, X> void producerMethod(@Observes final ProcessProducerMethod<T, X> event)
        {
            disposedParameters.put(event.getAnnotatedProducerMethod().getBaseType(), event.getAnnotatedDisposedParameter());
        }

        public <T, X> void producerField(@Observes final ProcessProducerField<T, X> event)
        {
            disposedParameters.put(event.getAnnotatedProducerField().getBaseType(), event.getAnnotatedDisposedParameter());
        }
    }

    public static class AddDisposesExtension implements Extension
    {
        public <T> void addDisposes(@Observes final ProcessAnnotatedType<T> event)
        {
            event.configureAnnotatedType()
                .filterMethods(m -> "dispose".equals(m.getJavaMember().getName()))
                .forEach(m -> m.params().get(1).add(new DisposesLiteral()));
        }
    }

    public static class DisposesLiteral extends AnnotationLiteral<Disposes> implements Disposes
    {
    }

    /**
     * Lists each disposer method twice, first without and then with its &#064;Disposes.
     */
    public static class DuplicateMethodsExtension implements Extension
    {
        public void duplicate(@Observes final ProcessAnnotatedType<MethodProducer> event)
        {
            final Set<AnnotatedMethod<?>> methods = new LinkedHashSet<>();
            event.getAnnotatedType().getMethods().forEach(m ->
            {
                if (m.getJavaMember().getName().startsWith("dispose"))
                {
                    methods.add(withoutDisposes(m));
                }
                methods.add(m);
            });
            event.setAnnotatedType(withMethods(event.getAnnotatedType(), methods));
        }
    }

    /**
     * The new type is equal to the original one, whose methods are already cached.
     */
    public static class RemoveDisposesFromCachedTypeExtension implements Extension
    {
        public void remove(@Observes final ProcessAnnotatedType<MethodProducer> event, final BeanManager beanManager)
        {
            beanManager.getInjectionTargetFactory(event.getAnnotatedType()).createInjectionTarget(null);

            final Set<AnnotatedMethod<?>> methods = new LinkedHashSet<>();
            event.getAnnotatedType().getMethods().forEach(m -> methods.add(withoutDisposes(m)));
            event.setAnnotatedType(withMethods(event.getAnnotatedType(), methods));
        }
    }

    private static <T> AnnotatedType<T> withMethods(final AnnotatedType<T> type, final Set<AnnotatedMethod<?>> methods)
    {
        return proxy(AnnotatedType.class, type, "getMethods", args -> methods);
    }

    private static AnnotatedMethod<?> withoutDisposes(final AnnotatedMethod<?> method)
    {
        final List<AnnotatedParameter<?>> parameters = new ArrayList<>();
        method.getParameters().forEach(p -> parameters.add(
            proxy(AnnotatedParameter.class, p, "isAnnotationPresent", args -> args[0] != Disposes.class && p.isAnnotationPresent((Class) args[0]))));
        return proxy(AnnotatedMethod.class, method, "getParameters", args -> parameters);
    }

    private static <T> T proxy(final Class<T> type, final T delegate, final String overridden, final Function<Object[], Object> result)
    {
        final InvocationHandler handler = (proxy, method, args) ->
        {
            if (overridden.equals(method.getName()))
            {
                return result.apply(args);
            }
            if ("equals".equals(method.getName()))
            {
                // a type stays equal to the original one, a method doesn't
                return proxy == args[0] || delegate instanceof AnnotatedType && delegate.equals(args[0]);
            }
            try
            {
                return method.invoke(delegate, args);
            }
            catch (final InvocationTargetException e)
            {
                throw e.getCause();
            }
        };
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
