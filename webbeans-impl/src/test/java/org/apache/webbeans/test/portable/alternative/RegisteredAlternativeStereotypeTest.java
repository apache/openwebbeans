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
package org.apache.webbeans.test.portable.alternative;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.lang.annotation.Annotation;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.List;

import jakarta.annotation.Priority;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Alternative;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.Stereotype;
import jakarta.enterprise.inject.spi.BeforeBeanDiscovery;
import jakarta.enterprise.inject.spi.Extension;

import org.apache.webbeans.test.AbstractUnitTest;
import org.junit.Test;

/**
 * A stereotype registered with {@link Alternative} must behave like one which declares it.
 */
public class RegisteredAlternativeStereotypeTest extends AbstractUnitTest
{
    private static final String XML = "org/apache/webbeans/test/portable/alternative/";

    private void start(String beansXml, Class<?>... classes)
    {
        addExtension(new Extension()
        {
            void register(@Observes BeforeBeanDiscovery discovery)
            {
                Annotation priority = PrioritizedBean.class.getAnnotation(Priority.class);
                discovery.addStereotype(Mock.class, Alternative.Literal.INSTANCE);
                discovery.addStereotype(PriorityMock.class, Alternative.Literal.INSTANCE, priority);
            }
        });
        List<String> beansXmls = beansXml == null ? List.of()
                : List.of(getClass().getClassLoader().getResource(XML + beansXml).toExternalForm());
        startContainer(List.of(classes), beansXmls);
    }

    private void assertSelected(Class<?> expected, Class<?> type)
    {
        assertEquals(expected, getInstance(type).getClass());
    }

    @Test
    public void unselectedBeanIsDisabled()
    {
        start(null, DefaultBean.class, MockBean.class);
        assertTrue(getBeanManager().getBeans(MockBean.class).isEmpty());
        assertSelected(DefaultBean.class, Service.class);
    }

    @Test
    public void stereotypeSelectedInBeansXml()
    {
        start("select_stereotype.xml", DefaultBean.class, MockBean.class);
        assertTrue(getBean(MockBean.class).isAlternative());
        assertSelected(MockBean.class, Service.class);
    }

    @Test
    public void classSelectedInBeansXml()
    {
        start("select_class.xml", DefaultBean.class, MockBean.class);
        assertSelected(MockBean.class, Service.class);
    }

    @Test
    public void beanSelectedByPriority()
    {
        start(null, DefaultBean.class, PrioritizedBean.class);
        assertSelected(PrioritizedBean.class, Service.class);
    }

    @Test
    public void beanSelectedByRegisteredPriority()
    {
        start(null, DefaultBean.class, PriorityMockBean.class);
        assertSelected(PriorityMockBean.class, Service.class);
    }

    @Test
    public void unselectedProducerIsDisabled()
    {
        start(null, MockProducer.class);
        assertTrue(getBeanManager().getBeans(Product.class).isEmpty());
    }

    @Test
    public void producerStereotypeSelectedInBeansXml()
    {
        start("select_stereotype.xml", MockProducer.class);
        assertSelected(Product.class, Product.class);
    }

    @Test
    public void producerClassSelectedInBeansXml()
    {
        start("select_producer.xml", MockProducer.class);
        assertSelected(Product.class, Product.class);
    }

    @Test
    public void producersSelectedByPriority()
    {
        start(null, PriorityProducers.class);
        assertEquals(4, getBeanManager().getBeans(Product.class).size());
    }

    @Test
    public void priorityDoesNotEnableProducerOfDisabledBean()
    {
        start(null, DisabledProducers.class);
        assertTrue(getBeanManager().getBeans(Product.class).isEmpty());
    }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface Mock
    {
    }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface PriorityMock
    {
    }

    @Stereotype
    @Alternative
    @Retention(RetentionPolicy.RUNTIME)
    public @interface DeclaredMock
    {
    }

    @Stereotype
    @Alternative
    @Priority(1)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface DeclaredPriorityMock
    {
    }

    public interface Service
    {
    }

    public static class DefaultBean implements Service
    {
    }

    @Mock
    public static class MockBean implements Service
    {
    }

    @Mock
    @Priority(1)
    public static class PrioritizedBean implements Service
    {
    }

    @PriorityMock
    public static class PriorityMockBean implements Service
    {
    }

    public static class Product
    {
    }

    public static class MockProducer
    {
        @Produces
        @Mock
        Product product()
        {
            return new Product();
        }
    }

    public static class PriorityProducers
    {
        @Produces
        @Mock
        @Priority(1)
        Product registered()
        {
            return new Product();
        }

        @Produces
        @PriorityMock
        Product registeredPriority()
        {
            return new Product();
        }

        @Produces
        @DeclaredMock
        @Priority(1)
        Product declared()
        {
            return new Product();
        }

        @Produces
        @DeclaredPriorityMock
        Product declaredPriority()
        {
            return new Product();
        }
    }

    @Mock
    public static class DisabledProducers
    {
        @Produces
        @PriorityMock
        Product product()
        {
            return new Product();
        }
    }
}
