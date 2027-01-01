/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.webbeans.test.instance;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Disposes;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.TransientReference;
import jakarta.enterprise.inject.literal.NamedLiteral;
import jakarta.enterprise.inject.spi.AfterBeanDiscovery;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Qualifier;
import jakarta.inject.Singleton;

import org.apache.webbeans.test.AbstractUnitTest;
import org.junit.Assert;
import org.junit.Test;

/**
 * Test how the destroyal of {@code Instance<T>} works.
 */
public class InstanceDestroyalTest extends AbstractUnitTest {

    @Test
    public void parentDestroysSelectedDependentOnce() {
        startContainer(Resource.class);
        Instance<Object> parent = getBeanManager().createInstance();
        Instance<Resource> selected = parent.select(Resource.class).select();
        Resource resource = selected.get();
        parent.destroy(resource);
        selected.destroy(resource);
        Assert.assertEquals(1, resource.closed);

        try (Instance.Handle<Resource> handle = selected.getHandle()) {
            resource = handle.get();
            parent.destroy(resource);
        }
        Assert.assertEquals(1, resource.closed);

        resource = parent.select(Resource.class).get();
        parent.select(Resource.class).destroy(resource);
        Assert.assertEquals(1, resource.closed);
    }

    @Test
    public void injectedInstanceReleasesRemainingDependents() {
        startContainer(Owner.class, Resource.class, Shared.class);
        Instance<Owner> owners = getBeanManager().createInstance().select(Owner.class);
        Owner owner = owners.get();
        Instance<Resource> child = owner.lookup.select(Resource.class);
        Resource direct = owner.resources.get();
        Resource first = child.get();
        Resource second = child.iterator().next();
        Resource third = child.select().get();
        child.destroy(first);
        owner.lookup.destroy(second);
        Assert.assertEquals(1, first.closed);
        Assert.assertEquals(1, second.closed);
        Assert.assertEquals(0, third.closed);
        owners.destroy(owner);
        Assert.assertEquals(1, direct.closed);
        Assert.assertEquals(1, first.closed);
        Assert.assertEquals(1, second.closed);
        Assert.assertEquals(1, third.closed);
    }

    @Test
    public void failingDestructionDoesNotAffectOtherDependents() {
        addExtension(new Extension() {
            void register(@Observes AfterBeanDiscovery event) {
                event.<Product>addBean()
                    .beanClass(Product.class)
                    .types(Product.class)
                    .scope(Dependent.class)
                    .createWith(context -> new Product(null))
                    .destroyWith((product, context) -> {
                        throw new IllegalStateException("expected");
                    });
            }
        });
        startContainer(Owner.class, Resource.class, Shared.class);
        Instance<Owner> owners = getBeanManager().createInstance().select(Owner.class);
        Owner owner = owners.get();
        List<Resource> resources = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            resources.add(owner.lookup.select(Resource.class).get());
            owner.lookup.select(Product.class).get();
        }
        resources.add(owner.resources.get());
        owners.destroy(owner);
        resources.forEach(resource -> Assert.assertEquals(1, resource.closed));
    }

    @Test
    public void failingDestructionStillReleasesItsOwnDependents() {
        addExtension(new Extension() {
            void register(@Observes AfterBeanDiscovery event, BeanManager beanManager) {
                event.<Product>addBean()
                    .beanClass(Product.class)
                    .types(Product.class)
                    .scope(Dependent.class)
                    .createWith(context -> new Product((Resource) beanManager.getReference(
                        beanManager.resolve(beanManager.getBeans(Resource.class)), Resource.class, context)))
                    .destroyWith((product, context) -> {
                        throw new IllegalStateException("expected");
                    });
            }
        });
        startContainer(Owner.class, Resource.class, Shared.class);
        Instance<Object> parent = getBeanManager().createInstance();
        Product destroyed = parent.select(Product.class).get();
        Assert.assertThrows(IllegalStateException.class, () -> parent.destroy(destroyed));
        Assert.assertEquals(1, destroyed.resource.closed);

        Instance<Owner> owners = parent.select(Owner.class);
        Owner owner = owners.get();
        Product released = owner.lookup.select(Product.class).get();
        owners.destroy(owner);
        Assert.assertEquals(1, released.resource.closed);
    }

    @Test
    public void sharedProductIsDisposedOnceWithAllProducerParameters() {
        startContainer(SharedProductFactory.class, Owner.class, Resource.class, Shared.class);
        SharedProductFactory.parameters.clear();
        Instance<Owner> owners = getBeanManager().createInstance().select(Owner.class);
        Owner owner = owners.get();
        Product product = owner.lookup.select(Product.class).get();
        Assert.assertSame(product, owner.lookup.select(Product.class).get());
        owners.destroy(owner);
        Assert.assertEquals(1, product.disposed);
        Assert.assertEquals(2, SharedProductFactory.parameters.size());
        SharedProductFactory.parameters.forEach(resource -> Assert.assertEquals(1, resource.closed));
    }

    @Test
    public void destroyIgnoresInstancesOwnedByOthers() {
        startContainer(Resource.class, Shared.class);
        Instance<Object> parent = getBeanManager().createInstance();
        Shared shared = parent.select(Shared.class).get();
        Resource resource = parent.select(Resource.class).get();
        parent.destroy(shared);
        parent.destroy(new Resource());
        Assert.assertEquals(0, shared.resource.closed);
        Assert.assertEquals(0, resource.closed);
        parent.destroy(resource);
        Assert.assertEquals(1, resource.closed);
    }

    @Test
    public void singletonProducerOwnerKeepsItsDependents() {
        startContainer(SingletonFactory.class, Resource.class);
        Instance<Product> products = getBeanManager().createInstance().select(Product.class);
        Product product = products.get();
        Assert.assertEquals(0, product.resource.closed);
        products.destroy(product);
        Assert.assertEquals(1, product.disposed);
        Assert.assertEquals(0, product.resource.closed);
        shutDownContainer();
        Assert.assertEquals(1, product.resource.closed);
    }

    @Test
    public void singletonDisposerOwnerKeepsItsDependents() {
        startContainer(StaticProducerFactory.class, Resource.class);
        Instance<Product> products = getBeanManager().createInstance().select(Product.class);
        products.destroy(products.get());
        Assert.assertEquals(0, getInstance(StaticProducerFactory.class).resource.closed);
    }

    @Test
    public void dependentParametersOfNullProducerAreReleased() {
        startContainer(NullFactory.class, NullOwner.class, Resource.class);
        NullFactory.parameter = null;
        Instance<NullOwner> owners = getBeanManager().createInstance().select(NullOwner.class);
        NullOwner owner = owners.get();
        Assert.assertNull(owner.products.get());
        Assert.assertEquals(0, NullFactory.parameter.closed);
        owners.destroy(owner);
        Assert.assertEquals(1, NullFactory.parameter.closed);
    }

    @Test
    public void handleDestroysNormalScopedInstance() {
        startContainer(RequestResource.class);
        RequestResource.closed = 0;
        try (Instance.Handle<RequestResource> handle =
                     getBeanManager().createInstance().select(RequestResource.class).getHandle()) {
            handle.get().ping();
        }
        Assert.assertEquals(1, RequestResource.closed);
    }

    @Test
    public void deserializedInstanceTracksDependents() throws Exception {
        startContainer(Resource.class);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(getBeanManager().createInstance());
        }
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            Instance<Object> instance = (Instance<Object>) in.readObject();
            Resource resource = instance.select(Resource.class).get();
            instance.destroy(resource);
            Assert.assertEquals(1, resource.closed);
        }
    }

    public static class Product {
        private final Resource resource;
        private int disposed;

        Product(Resource resource) {
            this.resource = resource;
        }
    }

    @Singleton
    public static class SharedProductFactory {
        private static final List<Resource> parameters = new ArrayList<>();
        private final Product product = new Product(null);

        @Produces
        Product produce(Resource parameter) {
            parameters.add(parameter);
            return product;
        }

        void dispose(@Disposes Product product) {
            product.disposed++;
        }
    }

    @Singleton
    public static class SingletonFactory {
        @Inject Resource resource;

        @Produces
        Product produce() {
            return new Product(resource);
        }

        void dispose(@Disposes Product product) {
            product.disposed++;
        }
    }

    @Singleton
    public static class StaticProducerFactory {
        @Inject Resource resource;

        @Produces
        static Product produce() {
            return new Product(null);
        }

        void dispose(@Disposes Product product) {
            product.disposed++;
        }
    }

    @Dependent
    public static class NullFactory {
        private static Resource parameter;

        @Produces @Named("null")
        Product produce(Resource resource) {
            parameter = resource;
            return null;
        }
    }

    @Dependent
    public static class NullOwner {
        @Inject @Named("null") Instance<Product> products;
    }

    @RequestScoped
    public static class RequestResource {
        private static int closed;

        void ping() {
        }

        @PreDestroy
        void close() {
            closed++;
        }
    }

    @Test
    public void customBeanReleasingItsContextGetsDestroyedOnce() {
        AtomicInteger destroyed = new AtomicInteger();
        addExtension(new Extension() {
            void register(@Observes AfterBeanDiscovery event) {
                event.<Product>addBean()
                    .beanClass(Product.class)
                    .types(Product.class)
                    .scope(Dependent.class)
                    .createWith(context -> new Product(null))
                    .destroyWith((product, context) -> {
                        destroyed.incrementAndGet();
                        context.release();
                    });
            }
        });
        startContainer(Resource.class);
        Instance<Object> parent = getBeanManager().createInstance();
        parent.destroy(parent.select(Product.class).get());
        Assert.assertEquals(1, destroyed.get());
    }

    @Test
    public void siblingSelectionsKeepSeparateDisposersForTheSameObject() {
        startContainer(Producers.class);
        Instance<Object> parent = getBeanManager().createInstance();
        Instance<Resource> first = parent.select(Resource.class, NamedLiteral.of("first"));
        Instance<Resource> second = parent.select(Resource.class, NamedLiteral.of("second"));
        Resource resource = first.get();
        Assert.assertSame(resource, second.get());
        second.destroy(resource);
        Assert.assertEquals(2, resource.closed);
        parent.destroy(resource);
        Assert.assertEquals(3, resource.closed);
    }

    @Singleton
    public static class Producers {
        private final Resource shared = new Resource();

        @Produces @Named("first")
        Resource first() {
            return shared;
        }

        @Produces @Named("second")
        Resource second() {
            return shared;
        }

        void disposeFirst(@Disposes @Named("first") Resource resource) {
            resource.closed++;
        }

        void disposeSecond(@Disposes @Named("second") Resource resource) {
            resource.closed += 2;
        }
    }

    @Test
    public void singletonOwnsItsDependents() {
        startContainer(Owner.class, Resource.class, Shared.class);
        Instance<Owner> owners = getBeanManager().createInstance().select(Owner.class);
        Owner owner = owners.get();
        Shared shared = owner.direct.get();
        Assert.assertSame(shared, owner.lookup.select(Shared.class).get());
        owners.destroy(owner);
        Assert.assertSame(shared, getInstance(Shared.class));
        Assert.assertEquals(0, shared.resource.closed);
        shutDownContainer();
        Assert.assertEquals(1, shared.resource.closed);
    }

    @Dependent
    public static class Owner {
        @Inject Instance<Object> lookup;
        @Inject Instance<Shared> direct;
        @Inject Instance<Resource> resources;
    }

    @Singleton
    public static class Shared {
        @Inject Resource resource;
    }

    @Dependent
    public static class Resource {
        private int closed;

        @PreDestroy
        void close() {
            closed++;
        }
    }

    @Test
    public void testDependentDestroy() {
        startContainer(SysInfoHolder.class, SysInfoProducer.class, SysInfo.class, System.class);

        SysInfoHolder sysInfoHolder = getInstance(SysInfoHolder.class);

        // only trigger the resolving once!
        List<SysInfo> sysInfos = sysInfoHolder.getSysInfos().stream()
                .collect(Collectors.toList());

        SysInfo transientSysInfo = sysInfos.stream()
                .filter(sysInfo -> "transient".equals(sysInfo.getName()))
                .findFirst().get();

        // transient sysInfo got cleaned up immediately
        Assert.assertTrue(transientSysInfo.amIClean());

        SysInfo storedSysInfo = sysInfos.stream()
                .filter(sysInfo -> "stored".equals(sysInfo.getName()))
                .findFirst().get();

        // transient sysInfo MUST NOT get cleaned up immediately
        Assert.assertFalse(storedSysInfo.amIClean());

        Assert.assertEquals(2, SysInfo.counter.get());

        endContext(RequestScoped.class);

        Assert.assertEquals(0, SysInfo.counter.get());
    }

    @Test
    public void testDependentManualDestroy() {
        startContainer(SysInfoHolder.class, SysInfoProducer.class, SysInfo.class, System.class);

        SysInfoHolder sysInfoHolder = getInstance(SysInfoHolder.class);

        // only trigger the resolving once!
        List<SysInfo> sysInfos = sysInfoHolder.getSysInfos().stream()
                .collect(Collectors.toList());

        SysInfo storedSysInfo = sysInfos.stream()
                .filter(sysInfo -> "stored".equals(sysInfo.getName()))
                .findFirst().get();

        // transient sysInfo MUST NOT get cleaned up immediately
        Assert.assertFalse(storedSysInfo.amIClean());

        Assert.assertEquals(2, SysInfo.counter.get());

        sysInfoHolder.getSysInfos().destroy(storedSysInfo);

        Assert.assertEquals(1, SysInfo.counter.get());

        endContext(RequestScoped.class);

        Assert.assertEquals(0, SysInfo.counter.get());
    }


    @RequestScoped
    public static  class SysInfoHolder {


        private @Inject @Any Instance<SysInfo> sysInfos;

        public Instance<SysInfo> getSysInfos() {
            return sysInfos;
        }
    }

    @ApplicationScoped
    public static class SysInfoProducer {

        @Produces
        @Dependent
        public SysInfo createTransientSysInfo(@TransientReference @System("dummy") SysInfo dummySysInfo) {
            dummySysInfo.setName("transient");

            return dummySysInfo;
        }

        @Produces
        @Dependent
        public SysInfo createStoredSysInfo(@System("dummy") SysInfo dummySysInfo) {
            dummySysInfo.setName("stored");

            return dummySysInfo;
        }
    }


    @Qualifier
    @Target({ElementType.METHOD, ElementType.FIELD, ElementType.TYPE, ElementType.PARAMETER})
    @Retention(RetentionPolicy.RUNTIME)
    public @interface System {
        String value();
    }

    @Dependent
    @System("dummy")
    public static class SysInfo {

        private static AtomicInteger counter = new AtomicInteger(0);

        private boolean imClean = false;
        private String name = "dummy";

        @PostConstruct
        public void countMeIn() {
            counter.incrementAndGet();
        }

        public boolean amIClean() {
            return imClean;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public int getCounter() {
            return counter.get();
        }

        @PreDestroy
        public void cleanMeUp() {
            counter.decrementAndGet();
            imClean = true;
        }

    }
}
