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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.util.List;
import java.util.Map;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.context.SessionScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.build.compatible.spi.BeanInfo;
import jakarta.enterprise.inject.build.compatible.spi.BuildCompatibleExtension;
import jakarta.enterprise.inject.build.compatible.spi.Discovery;
import jakarta.enterprise.inject.build.compatible.spi.ObserverInfo;
import jakarta.enterprise.inject.build.compatible.spi.Parameters;
import jakarta.enterprise.inject.build.compatible.spi.Registration;
import jakarta.enterprise.inject.build.compatible.spi.ScannedClasses;
import jakarta.enterprise.inject.build.compatible.spi.SkipIfPortableExtensionPresent;
import jakarta.enterprise.inject.build.compatible.spi.Synthesis;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticBeanCreator;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticBeanDisposer;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticComponents;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticObserver;
import jakarta.enterprise.inject.build.compatible.spi.Types;
import jakarta.enterprise.inject.build.compatible.spi.Validation;
import jakarta.enterprise.inject.literal.NamedLiteral;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.enterprise.inject.spi.DeploymentException;
import jakarta.enterprise.inject.spi.EventContext;
import jakarta.enterprise.inject.spi.InjectionPoint;
import jakarta.enterprise.util.TypeLiteral;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;

import org.apache.webbeans.bce.LanguageModelTest;
import org.apache.webbeans.config.OpenWebBeansConfiguration;
import org.apache.webbeans.config.WebBeansFinder;
import org.apache.webbeans.context.SessionContext;
import org.apache.xbean.finder.filter.Filter;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class SyntheticComponentsTest
{
    @Test
    public void rejectsInvalidCallbacksBeforeFirstUse()
    {
        SyntheticComponents components = new SyntheticComponentsImpl(null, null, Extension.class, null, Map.of());
        assertThrows(DeploymentException.class, () -> components.addBean(Product.class).createWith(Hidden.class));
        assertThrows(DeploymentException.class, () -> components.addBean(Product.class).disposeWith(AbstractDisposer.class));
        assertThrows(DeploymentException.class, () -> components.addObserver(Product.class).observeWith(NoDefaultConstructor.class));
    }

    static class Hidden extends Creator
    {
        public Hidden()
        {
        }
    }

    public abstract static class AbstractDisposer extends Disposer
    {
    }

    public static class NoDefaultConstructor extends Observer
    {
        public NoDefaultConstructor(int argument)
        {
        }
    }

    @Test
    public void scansExtensionArchiveByDefault()
    {
        // Only scan the probe bean. The extension adds the other beans programmatically.
        try (SeContainer container = SeContainerInitializer.newInstance()
                .addProperty(Filter.class.getName(), (Filter) ArchiveBean.class.getName()::equals).initialize())
        {
            assertTrue(container.select(ArchiveBean.class).isResolvable());
        }
    }

    private SeContainer startWithoutExtensionScanning()
    {
        return SeContainerInitializer.newInstance()
                .addProperty(OpenWebBeansConfiguration.SCAN_EXTENSION_JARS, "false").initialize();
    }

    @Test
    public void restoresDistinctSyntheticProxies() throws Exception
    {
        byte[] bytes;
        try (SeContainer container = startWithoutExtensionScanning())
        {
            bytes = serialize(new Service[]{
                    container.select(Service.class, NamedLiteral.of("first")).get(),
                    container.select(Service.class, NamedLiteral.of("second")).get()});
        }
        // An extension may encounter the same beans in a different order on another node.
        Extension.services = List.of("second", "first");
        try (SeContainer container = startWithoutExtensionScanning())
        {
            Service[] services = (Service[]) deserialize(bytes);
            assertEquals("first", services[0].name());
            assertEquals("second", services[1].name());
        }
        finally
        {
            Extension.services = List.of("first", "second");
        }
    }

    @Test
    public void acceptsSerializableDependent()
    {
        try (SeContainer container = SeContainerInitializer.newInstance().disableDiscovery().addBeanClasses(ValidSession.class).initialize())
        {
            assertTrue(container.select(ValidSession.class).isResolvable());
        }
    }

    @Test
    public void rejectsNonSerializableDependent()
    {
        try
        {
            DeploymentException failure = assertThrows(DeploymentException.class, () ->
                    SeContainerInitializer.newInstance().disableDiscovery().addBeanClasses(InvalidSession.class).initialize().close());
            assertTrue(failure.getMessage(), failure.getMessage().contains("passivation capable dependencies"));
        }
        finally
        {
            // Failed startup leaves no container to close.
            WebBeansFinder.clearInstances(WebBeansFinder.getCurrentKey());
        }
    }

    @Test
    public void destroysPassivatedHandleOnce() throws Exception
    {
        try (SeContainer container = startWithoutExtensionScanning(); Lookup owner = new Lookup())
        {
            Instance<Object> creator = owner.open(container.getBeanManager().createCreationalContext(null), false);
            Instance.Handle<Connection> handle = creator.select(Connection.class).getHandle();
            handle.get();
            Object[] restored = (Object[]) deserialize(serialize(new Object[]{owner, handle}));
            Instance.Handle<?> copy = (Instance.Handle<?>) restored[1];
            Connection connection = (Connection) copy.get();
            assertEquals(Connection.class, copy.getBean().getBeanClass());
            assertEquals(0, connection.closes);
            copy.destroy();
            assertEquals(1, connection.closes);
            copy.close();
            ((Lookup) restored[0]).close();
            assertEquals(1, connection.closes);
            assertThrows(IllegalStateException.class, copy::get);
        }
    }

    @Test
    public void disposesPassivatedLookupAndDependents() throws Exception
    {
        try (SeContainer container = startWithoutExtensionScanning())
        {
            var manager = container.getBeanManager();
            var bean = manager.resolve(manager.getBeans(SessionProduct.class, NamedLiteral.of("session")));
            SessionContext session = new SessionContext();
            session.setActive(true);
            session.get(bean, manager.createCreationalContext(null));
            SessionContext restored = (SessionContext) deserialize(serialize(session));
            restored.setActive(true);
            SessionProduct product = (SessionProduct) restored.get(bean);
            assertEquals(0, product.disposals);
            restored.destroy();
            assertEquals(1, product.disposals);
            assertEquals(1, product.first.closes);
            assertEquals(1, product.second.closes);
            assertEquals(1, product.disposerConnection.closes);
        }
    }

    private static byte[] serialize(Object value) throws Exception
    {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes))
        {
            out.writeObject(value);
        }
        return bytes.toByteArray();
    }

    private static Object deserialize(byte[] bytes) throws Exception
    {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes)))
        {
            // The lookup owns the dependents. It must not passivate the Instance selection tree.
            in.setObjectInputFilter(info -> info.serialClass() != null && Instance.class.isAssignableFrom(info.serialClass())
                    ? ObjectInputFilter.Status.REJECTED : ObjectInputFilter.Status.UNDECIDED);
            return in.readObject();
        }
    }

    @Test
    public void creatorOwnsSelectionsAndHandles()
    {
        try (SeContainer container = startWithoutExtensionScanning())
        {
            Product first;
            Product second;
            try (Lookup owner = new Lookup())
            {
                Instance<Object> creator = owner.open(container.getBeanManager().createCreationalContext(null), false);
                Instance<Product> selection = creator.select(Product.class).select();
                first = selection.iterator().next();
                second = selection.handles().iterator().next().get();
                creator.destroy(first);
                assertEquals(1, first.disposals);
                assertEquals(0, second.disposals);
                try (Instance.Handle<Product> handle = selection.getHandle())
                {
                    Product product = handle.get();
                    handle.destroy();
                    assertEquals(1, product.disposals);
                    assertThrows(IllegalStateException.class, handle::get);
                }
            }
            assertEquals(1, first.disposals);
            assertEquals(1, second.disposals);
        }
    }

    @Test
    public void extensionArchiveAndDependentLookups()
    {
        Shared shared;
        try (SeContainer container = startWithoutExtensionScanning())
        {
            // The test archive has a service provider and no beans.xml. Only explicitly added classes are discovered.
            assertTrue(container.select(ArchiveBean.class).isUnsatisfied());
            assertTrue(container.select(Resource.class).isResolvable());
            assertEquals(1, container.getBeanManager().getBeans(new TypeLiteral<Source<String>>() { }.getType()).size());
            assertTrue(container.getBeanManager().getBeans(new TypeLiteral<Source<Integer>>() { }.getType()).isEmpty());
            Instance<Object> lookup = container.getBeanManager().createInstance();
            Product product = lookup.select(Product.class).get();
            assertFalse(product.resource.destroyed);
            shared = product.resource.shared;
            assertSame(shared, lookup.select(new TypeLiteral<Source<String>>() { }).get());
            assertTrue(lookup.select(new TypeLiteral<Source<Integer>>() { }).isUnsatisfied());
            assertNull(shared.injectionPoint);
            container.getBeanManager().getEvent().fire(shared);
            assertEquals(1, shared.observerParameter.disposals);
            container.getBeanManager().getEvent().fire(product);
            assertEquals(42, product.observed);
            lookup.destroy(product);
            assertEquals(1, product.disposals);
            assertTrue(product.resource.destroyed);
            assertTrue(product.disposerResource.destroyed);
            Holder holder = lookup.select(Holder.class).get();
            Product selected = holder.products.get();
            lookup.destroy(holder);
            assertEquals(1, selected.disposals);
            assertEquals(1, holder.product.disposals);
            assertTrue(selected.resource.destroyed);
            assertTrue(holder.product.resource.destroyed);
            assertTrue(holder.product.disposerResource.destroyed);
            assertNull(lookup.select(Empty.class).get());
            assertTrue(shared.unused.destroyed);
            assertEquals(0, shared.connection.closes);
        }
        assertEquals(1, shared.connection.closes);
    }

    @Dependent
    public static class ArchiveBean
    {
    }

    @Dependent
    public static class Intercepted
    {
        @ActivateRequestContext
        public String value()
        {
            return "ok";
        }
    }

    @Dependent
    public static class Resource
    {
        @Inject
        Shared shared;

        private boolean destroyed;

        @PreDestroy
        void destroy()
        {
            destroyed = true;
        }
    }

    @Dependent
    public static class Connection implements Serializable
    {
        private static final long serialVersionUID = 1L;

        private int closes;

        @PreDestroy
        void close()
        {
            closes++;
        }
    }

    @SessionScoped
    public static class InvalidSession implements Serializable
    {
        @Inject
        Product product;
    }

    @SessionScoped
    public static class ValidSession implements Serializable
    {
        @Inject
        @Named("dependent")
        SessionProduct product;
    }

    public static class Service
    {
        private String name;

        public String name()
        {
            return name;
        }
    }

    public static class ServiceCreator implements SyntheticBeanCreator<Service>
    {
        @Override
        public Service create(Instance<Object> lookup, Parameters params)
        {
            Service service = new Service();
            service.name = params.get("name", String.class);
            return service;
        }
    }

    public static class SessionProduct implements Serializable
    {
        private Connection first;
        private Connection second;
        private Connection disposerConnection;
        private int disposals;
    }

    public static class SessionCallbacks implements SyntheticBeanCreator<SessionProduct>, SyntheticBeanDisposer<SessionProduct>
    {
        @Override
        public SessionProduct create(Instance<Object> lookup, Parameters params)
        {
            SessionProduct product = new SessionProduct();
            product.first = lookup.select(Connection.class).get();
            product.second = lookup.select(Connection.class).get();
            return product;
        }

        @Override
        public void dispose(SessionProduct product, Instance<Object> lookup, Parameters params)
        {
            assertEquals(0, product.first.closes);
            assertEquals(0, product.second.closes);
            product.disposals++;
            product.disposerConnection = lookup.select(Connection.class).get();
        }
    }

    public interface Source<T>
    {
    }

    public static class Shared implements Source<String>
    {
        private InjectionPoint injectionPoint;
        private Connection connection;
        private Resource unused;
        private Product observerParameter;
    }

    public static class SharedCreator implements SyntheticBeanCreator<Shared>
    {
        @Override
        public Shared create(Instance<Object> lookup, Parameters params)
        {
            Shared shared = new Shared();
            shared.connection = lookup.select(Connection.class).get();
            shared.injectionPoint = lookup.select(InjectionPoint.class).get();
            return shared;
        }
    }

    @Dependent
    public static class Holder
    {
        @Inject
        Product product;

        @Inject
        Instance<Product> products;

        void observe(@Observes Shared event, Product parameter)
        {
            event.observerParameter = parameter;
        }

        @Produces
        <T extends Number> Comparable<T> generic()
        {
            return null;
        }
    }

    public static class Product
    {
        private Resource resource;
        private Resource disposerResource;
        private int observed;
        private int disposals;
    }

    public static class Empty
    {
    }

    public static class EmptyCreator implements SyntheticBeanCreator<Empty>
    {
        @Override
        public Empty create(Instance<Object> lookup, Parameters params)
        {
            Resource resource = lookup.select(Resource.class).get();
            resource.shared.unused = resource;
            return null;
        }
    }

    @SkipIfPortableExtensionPresent(LanguageModelTest.Portable.class)
    public static class Extension implements BuildCompatibleExtension
    {
        private static List<String> services = List.of("first", "second");
        private boolean synthesized;
        private int registrations;

        @Discovery
        public void discover(ScannedClasses classes)
        {
            classes.add(Holder.class.getName());
            classes.add(Resource.class.getName());
            classes.add(Connection.class.getName());
            classes.add(Intercepted.class.getName());
        }

        @Synthesis
        public void synthesize(SyntheticComponents components, Types types)
        {
            for (String name : services)
            {
                components.addBean(Service.class).type(Service.class).scope(ApplicationScoped.class)
                        .qualifier(NamedLiteral.of(name)).withParam("name", name).createWith(ServiceCreator.class);
            }
            components.addBean(SessionProduct.class).type(SessionProduct.class).qualifier(NamedLiteral.of("dependent"))
                    .createWith(SessionCallbacks.class);
            components.addBean(SessionProduct.class).type(SessionProduct.class).qualifier(NamedLiteral.of("session"))
                    .scope(SessionScoped.class).createWith(SessionCallbacks.class).disposeWith(SessionCallbacks.class);
            components.addBean(Shared.class).type(Shared.class).type(types.parameterized(Source.class, String.class))
                    .scope(Singleton.class).createWith(SharedCreator.class);
            components.addBean(Product.class).type(Product.class).createWith(Creator.class).disposeWith(Disposer.class);
            components.addBean(Empty.class).type(Empty.class).createWith(EmptyCreator.class);
            components.addObserver(Product.class).withParam("answer", 42).observeWith(Observer.class);
            synthesized = true;
        }

        @Registration(types = Comparable.class)
        public void checkBound(BeanInfo bean)
        {
            var producerType = bean.types().stream().filter(t -> t.isParameterizedType()).findFirst().orElseThrow();
            var variable = producerType.asParameterizedType().typeArguments().get(0).asTypeVariable();
            assertEquals(Number.class.getName(), variable.bounds().get(0).asClass().declaration().name());
            registrations++;
        }

        @Registration(types = Product.class)
        public void register(BeanInfo bean)
        {
            assertTrue(synthesized);
            assertTrue(bean.isSynthetic());
            assertNull(bean.declaringClass());
            registrations++;
        }

        @Registration(types = Product.class)
        public void register(ObserverInfo observer)
        {
            assertTrue(synthesized);
            assertTrue(observer.isSynthetic());
            assertNull(observer.observerMethod());
            registrations++;
        }

        @Validation
        public void validate()
        {
            assertEquals(3, registrations);
        }
    }

    public static class Creator implements SyntheticBeanCreator<Product>
    {
        @Override
        public Product create(Instance<Object> lookup, Parameters params)
        {
            assertEquals(Product.class, lookup.select(InjectionPoint.class).get().getType());
            assertEquals("ok", lookup.select(Intercepted.class).get().value());
            Product product = new Product();
            product.resource = lookup.select(Resource.class).get();
            return product;
        }
    }

    public static class Disposer implements SyntheticBeanDisposer<Product>
    {
        @Override
        public void dispose(Product product, Instance<Object> lookup, Parameters params)
        {
            product.disposals++;
            assertFalse(product.resource.destroyed);
            assertNull(lookup.select(InjectionPoint.class).get());
            product.disposerResource = lookup.select(Resource.class).get();
        }
    }

    public static class Observer implements SyntheticObserver<Product>
    {
        @Override
        public void observe(EventContext<Product> event, Parameters params)
        {
            event.getEvent().observed = params.get("answer", int.class);
        }
    }
}
