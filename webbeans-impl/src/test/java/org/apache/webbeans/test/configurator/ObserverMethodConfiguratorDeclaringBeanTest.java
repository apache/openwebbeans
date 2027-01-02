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
package org.apache.webbeans.test.configurator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.annotation.Priority;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.event.Reception;
import jakarta.enterprise.event.TransactionPhase;
import jakarta.enterprise.inject.spi.AfterBeanDiscovery;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.EventContext;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.inject.spi.ObserverMethod;
import jakarta.enterprise.inject.spi.ProcessManagedBean;
import jakarta.enterprise.inject.spi.ProcessObserverMethod;

import org.apache.webbeans.event.OwbObserverMethod;
import org.apache.webbeans.exception.WebBeansConfigurationException;
import org.apache.webbeans.test.AbstractUnitTest;
import org.junit.Test;

public class ObserverMethodConfiguratorDeclaringBeanTest extends AbstractUnitTest
{
    @Test
    public void unchangedObserver()
    {
        startContainer(OrderObserver.class);
        assertDeclaringBean(OrderObserver.class);
    }

    @Test
    public void configuredObserver()
    {
        addExtension(new PriorityExtension());
        startContainer(OrderObserver.class);

        assertEquals(7, observer().getPriority());
        assertDeclaringBean(OrderObserver.class);
        assertSame(observer().getDeclaringBean(), ((OwbObserverMethod<?>) observer()).getOwnerBean());
    }

    @Test
    public void observerConfiguredBySeveralExtensions()
    {
        final LateExtension late = new LateExtension();
        addExtension(new PriorityExtension());
        addExtension(late);
        startContainer(OrderObserver.class);

        assertEquals(8, observer().getPriority());
        assertDeclaringBean(OrderObserver.class);
        assertSame(observer().getDeclaringBean(), late.seenDeclaringBean);
    }

    @Test(expected = WebBeansConfigurationException.class)
    public void unchangedObserverWithUnsatisfiedParameter()
    {
        startContainer(InvalidObserver.class);
    }

    @Test(expected = WebBeansConfigurationException.class)
    public void configuredObserverWithUnsatisfiedParameter()
    {
        addExtension(new PriorityExtension());
        startContainer(InvalidObserver.class);
    }

    @Test(expected = WebBeansConfigurationException.class)
    public void observerWithUnsatisfiedParameterConfiguredBySeveralExtensions()
    {
        addExtension(new PriorityExtension());
        addExtension(new LateExtension());
        startContainer(InvalidObserver.class);
    }

    @Test
    public void configuredObserverWithSatisfiedParameter()
    {
        addExtension(new PriorityExtension());
        startContainer(ValidObserver.class, Service.class);

        final Order order = new Order();
        getBeanManager().getEvent().fire(order);
        assertNotNull(order.service);
        assertDeclaringBean(ValidObserver.class);
    }

    /**
     * The original method is never called, so nobody needs its parameters.
     */
    @Test
    public void notifyWithReplacesUnsatisfiedParameter()
    {
        final NotifyWithExtension notifyWith = new NotifyWithExtension();
        addExtension(notifyWith);
        startContainer(InvalidObserver.class);

        assertNotified(notifyWith);
        assertDeclaringBean(InvalidObserver.class);
    }

    @Test
    public void notifyWithFollowedByAnotherExtension()
    {
        final NotifyWithExtension notifyWith = new NotifyWithExtension();
        addExtension(notifyWith);
        addExtension(new LateExtension());
        startContainer(InvalidObserver.class);

        assertEquals(8, observer().getPriority());
        assertNotified(notifyWith);
        assertDeclaringBean(InvalidObserver.class);
    }

    @Test
    public void syntheticObserverFromConfigurator()
    {
        addExtension(new SyntheticConfiguratorExtension());
        startContainer();
        assertNull(observer().getDeclaringBean());
    }

    @Test
    public void configuredSyntheticObserverFromConfigurator()
    {
        addExtension(new SyntheticConfiguratorExtension());
        addExtension(new PriorityExtension());
        startContainer();

        assertEquals(7, observer().getPriority());
        assertNull(observer().getDeclaringBean());
        final Order order = new Order();
        getBeanManager().getEvent().fire(order);
        assertNotNull(order.service);
    }

    @Test
    public void configuredSyntheticObserver()
    {
        addExtension(new SyntheticExtension());
        addExtension(new PriorityExtension());
        startContainer(Service.class);

        assertEquals(7, observer().getPriority());
        assertDeclaringBean(Service.class);
        final Order order = new Order();
        getBeanManager().getEvent().fire(order);
        assertNotNull(order.service);
    }

    private ObserverMethod<? super Order> observer()
    {
        final Set<ObserverMethod<? super Order>> observers = getBeanManager().resolveObserverMethods(new Order());
        assertEquals(1, observers.size());
        return observers.iterator().next();
    }

    private void assertDeclaringBean(final Class<?> beanClass)
    {
        final Bean<?> bean = observer().getDeclaringBean();
        assertNotNull(bean);
        assertEquals(beanClass, bean.getBeanClass());
    }

    private void assertNotified(final NotifyWithExtension extension)
    {
        final Order order = new Order();
        getBeanManager().getEvent().fire(order);
        assertSame(order, extension.notified.get());
    }

    public static class Order
    {
        private Service service;
    }

    @Dependent
    public static class Service
    {
    }

    /** Not part of the deployment. */
    public static class Missing
    {
    }

    @Dependent
    public static class OrderObserver
    {
        public void onOrder(@Observes final Order order)
        {
            // only the metadata is needed
        }
    }

    @Dependent
    public static class ValidObserver
    {
        public void onOrder(@Observes final Order order, final Service service)
        {
            order.service = service;
        }
    }

    @Dependent
    public static class InvalidObserver
    {
        public void onOrder(@Observes final Order order, final Missing missing)
        {
            throw new IllegalStateException("must not be called");
        }
    }

    public static class PriorityExtension implements Extension
    {
        public void configure(@Observes final ProcessObserverMethod<Order, ?> event)
        {
            event.configureObserverMethod().priority(7);
        }
    }

    public static class LateExtension implements Extension
    {
        private Bean<?> seenDeclaringBean;

        public void configure(@Observes @Priority(5000) final ProcessObserverMethod<Order, ?> event)
        {
            seenDeclaringBean = event.getObserverMethod().getDeclaringBean();
            event.configureObserverMethod().priority(8);
        }
    }

    public static class NotifyWithExtension implements Extension
    {
        private final AtomicReference<Order> notified = new AtomicReference<>();

        public void configure(@Observes final ProcessObserverMethod<Order, ?> event)
        {
            event.configureObserverMethod().notifyWith(context -> notified.set(context.getEvent()));
        }
    }

    public static class SyntheticConfiguratorExtension implements Extension
    {
        public void add(@Observes final AfterBeanDiscovery event)
        {
            event.<Order>addObserverMethod()
                .observedType(Order.class)
                .notifyWith(context -> context.getEvent().service = new Service());
        }
    }

    public static class SyntheticExtension implements Extension
    {
        private Bean<?> serviceBean;

        public void serviceBean(@Observes final ProcessManagedBean<Service> event)
        {
            serviceBean = event.getBean();
        }

        public void add(@Observes final AfterBeanDiscovery event)
        {
            event.addObserverMethod(new SyntheticObserver(serviceBean));
        }
    }

    /** Not an OwbObserverMethod, but with a declaring bean of its own. */
    private static class SyntheticObserver implements ObserverMethod<Order>
    {
        private final Bean<?> declaringBean;

        private SyntheticObserver(final Bean<?> declaringBean)
        {
            this.declaringBean = declaringBean;
        }

        @Override
        public Class<?> getBeanClass()
        {
            return Service.class;
        }

        @Override
        public Bean<?> getDeclaringBean()
        {
            return declaringBean;
        }

        @Override
        public Type getObservedType()
        {
            return Order.class;
        }

        @Override
        public Set<Annotation> getObservedQualifiers()
        {
            return Collections.emptySet();
        }

        @Override
        public Reception getReception()
        {
            return Reception.ALWAYS;
        }

        @Override
        public TransactionPhase getTransactionPhase()
        {
            return TransactionPhase.IN_PROGRESS;
        }

        @Override
        public void notify(final EventContext<Order> context)
        {
            context.getEvent().service = new Service();
        }
    }
}
