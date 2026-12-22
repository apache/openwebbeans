/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.webbeans.test.portable.events;

import static java.util.Collections.emptyList;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.lang.annotation.Annotation;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Set;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Model;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.Stereotype;
import jakarta.enterprise.inject.spi.AfterBeanDiscovery;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.BeforeBeanDiscovery;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.inject.spi.InjectionPoint;
import jakarta.inject.Inject;
import jakarta.inject.Named;

import org.junit.Assert;

import org.apache.webbeans.corespi.scanner.xbean.OwbAnnotationFinder;
import org.apache.webbeans.corespi.se.DefaultScannerService;
import org.apache.webbeans.test.AbstractUnitTest;
import org.apache.webbeans.test.portable.events.extensions.AddBeanExtension;
import org.junit.Test;

public class PortableAddBeanTest extends AbstractUnitTest
{

    private void registerStereotype()
    {
        registerStereotype(CustomStereotype.class, ApplicationScoped.Literal.INSTANCE);
    }

    private void registerStereotype(Class<? extends Annotation> stereotype, Annotation... definition)
    {
        addExtension(new Extension()
        {
            void addStereotype(@Observes BeforeBeanDiscovery discovery)
            {
                discovery.addStereotype(stereotype, definition);
            }
        });
    }

    @Test
    public void onlyDeclaredStereotypesTriggerAnnotatedDiscovery()
    {
        registerStereotype();
        startContainer(emptyList(), emptyList());
        class Scanner extends DefaultScannerService
        {
            boolean discovers(Class<?> type)
            {
                return isBeanAnnotatedClass(new OwbAnnotationFinder(new Class<?>[]{type}).getClassInfo(type.getName()));
            }
        }
        Scanner scanner = new Scanner();
        Assert.assertTrue(scanner.discovers(ModelBean.class));
        Assert.assertFalse(scanner.discovers(StereotypedBean.class));
        // Orders only has a composed stereotype, which isStereotype() accepts but discovery must not
        Assert.assertTrue(getBeanManager().isStereotype(Service.class));
        Assert.assertFalse(scanner.discovers(Orders.class));
    }

    @Test
    public void emptyRegistrationKeepsDeclaredAnnotations()
    {
        registerStereotype(Declared.class);
        startContainer(DeclaredBean.class);
        assertEquals(ApplicationScoped.class, getBean(DeclaredBean.class).getScope());
        assertEquals(Set.of(Declared.class.getDeclaredAnnotations()), getBeanManager().getStereotypeDefinition(Declared.class));
    }

    @Test
    public void registeredScopeReplacesDeclaredScope()
    {
        registerStereotype(Declared.class, RequestScoped.Literal.INSTANCE);
        startContainer(DeclaredBean.class);
        assertEquals(RequestScoped.class, getBean(DeclaredBean.class).getScope());
        Set<Annotation> definition = getBeanManager().getStereotypeDefinition(Declared.class);
        Assert.assertTrue(definition.contains(RequestScoped.Literal.INSTANCE));
        Assert.assertFalse(definition.contains(ApplicationScoped.Literal.INSTANCE));
        Assert.assertTrue(definition.contains(Declared.class.getAnnotation(Named.class)));
    }

    @Stereotype
    @ApplicationScoped
    @Named
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Declared
    {
    }

    @Declared
    public static class DeclaredBean
    {
    }

    @Test
    public void composedStereotypeIsRecognizedWithoutBeingUsed()
    {
        startContainer(emptyList(), emptyList());
        Assert.assertTrue(getBeanManager().isStereotype(Service.class));
        Assert.assertTrue(getBeanManager().getStereotypeDefinition(Service.class).contains(ApplicationScoped.Literal.INSTANCE));
        Assert.assertFalse(getBeanManager().isStereotype(CustomStereotype.class));
        Assert.assertTrue(getBeanManager().getStereotypeDefinition(CustomStereotype.class).isEmpty());
    }

    @Test
    public void registrationInvalidatesEarlierLookups()
    {
        addExtension(new Extension()
        {
            void addStereotype(@Observes BeforeBeanDiscovery discovery, BeanManager beanManager)
            {
                Assert.assertFalse(beanManager.isStereotype(CustomStereotype.class));
                Assert.assertFalse(beanManager.isStereotype(ComposedOfCustom.class));
                discovery.addStereotype(CustomStereotype.class, ApplicationScoped.Literal.INSTANCE);
            }
        });
        startContainer(emptyList(), emptyList());
        Assert.assertTrue(getBeanManager().isStereotype(CustomStereotype.class));
        Assert.assertTrue(getBeanManager().isStereotype(ComposedOfCustom.class));
    }

    @CustomStereotype
    @Retention(RetentionPolicy.RUNTIME)
    public @interface ComposedOfCustom
    {
    }

    @Model
    public static class ModelBean
    {
    }

    @Test
    public void addedStereotypeSuppliesDefaultScope()
    {
        registerStereotype();
        startContainer(StereotypedBean.class);
        getBeanManager().getStereotypeDefinition(CustomStereotype.class).clear();
        getBeanManager().getStereotypeDefinition(Model.class).clear();
        Assert.assertFalse(getBeanManager().getStereotypeDefinition(Model.class).isEmpty());
        Assert.assertTrue(getBeanManager().isStereotype(CustomStereotype.class));
        Assert.assertTrue(getBeanManager().getStereotypeDefinition(CustomStereotype.class).contains(ApplicationScoped.Literal.INSTANCE));
        assertEquals(ApplicationScoped.class, getBean(StereotypedBean.class).getScope());
    }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface CustomStereotype
    {
    }

    @CustomStereotype
    public static class StereotypedBean
    {
    }

    @Test
    public void composedStereotypeSuppliesBeanScope()
    {
        startContainer(Orders.class);
        assertEquals(ApplicationScoped.class, getBean(Orders.class).getScope());
    }

    @Test
    public void composedStereotypeSuppliesProducerScopeWithoutOtherBeans()
    {
        startContainer(Factory.class);
        assertEquals(ApplicationScoped.class, getBean(Product.class).getScope());
    }

    @Stereotype
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Audited
    {
    }

    @Audited
    @ApplicationScoped
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Service
    {
    }

    @Service
    public static class Orders
    {
    }

    public static class Product
    {
    }

    public static class Factory
    {
        @Produces
        @Service
        Product product()
        {
            return new Product();
        }
    }

    @Test
    public void testAddBeanExtension()
    {
        Collection<String> beanXmls = new ArrayList<String>();
        
        Collection<Class<?>> beanClasses = new ArrayList<Class<?>>();

        addExtension(new AddBeanExtension());  
        addExtension(new AddBeanExtension.MyBeanExtension());
        
        startContainer(beanClasses, beanXmls);
        
        Assert.assertNotNull(AddBeanExtension.MyBeanExtension.myBean);
        
        shutDownContainer();
    }

    @Test
    public void testAddBeanExtensionWithProduceInsteadOfCreateCallback()
    {
        final MyBean myBean = new MyBean();
        addExtension(new Extension()
        {
            void addType(@Observes BeforeBeanDiscovery beforeBeanDiscovery)
            {
                beforeBeanDiscovery.addAnnotatedType(Injected.class, Injected.class.getName());
            }

            void addBean(@Observes AfterBeanDiscovery event)
            {
                event.addBean()
                        .scope(Dependent.class)
                        .addTypes(MyBean.class, Object.class)
                        .beanClass(MyBean.class)
                        .produceWith(i -> {
                            assertNull(myBean.ip);
                            myBean.ip = i.select(InjectionPoint.class).get();
                            return myBean;
                        });
            }
        });
        startContainer(emptyList(), emptyList());

        final Injected instance = getInstance(Injected.class);
        assertSame(myBean, instance.bean);
        assertNotNull(instance.bean.ip);
        assertEquals(MyBean.class, instance.bean.ip.getType());
        assertEquals("bean", instance.bean.ip.getMember().getName());
    }

    public static class Injected
    {
        @Inject
        private MyBean bean;
    }

    public static class MyBean
    {
        private InjectionPoint ip;
    }
}
