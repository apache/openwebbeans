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
package org.apache.webbeans.bce;

import java.io.ObjectOutputStream;
import java.io.OutputStream;
import java.io.Serializable;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.Dependent;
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
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.enterprise.inject.spi.DeploymentException;
import jakarta.enterprise.inject.spi.EventContext;
import jakarta.enterprise.inject.spi.InjectionPoint;
import jakarta.enterprise.util.TypeLiteral;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class SyntheticComponentsTest
{
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void extensionArchiveRoots() throws Exception
    {
        String service = "META-INF/services/" + BuildCompatibleExtension.class.getName();
        Path webInf = temporary.newFolder("WEB-INF").toPath();
        Path classes = Files.createDirectory(webInf.resolve("classes"));
        Files.createDirectories(classes.resolve(service).getParent());
        Files.createFile(classes.resolve(service));
        Path jar = temporary.newFile("extension library.jar").toPath();
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar)))
        {
            out.putNextEntry(new JarEntry(service));
        }

        URL directory = classes.toUri().toURL();
        URL library = jar.toUri().toURL();
        try (URLClassLoader loader = new URLClassLoader(new URL[]{directory, library}, null))
        {
            assertEquals(List.of(directory), BceExtension.implicitExtensionArchives(loader, Set.of(directory)));
            URL descriptor = Files.createFile(webInf.resolve("beans.xml")).toUri().toURL();
            assertEquals(List.of(library), BceExtension.implicitExtensionArchives(loader, Set.of(directory, descriptor, library)));
        }
    }

    @Test
    public void rejectsInvalidCallbacksBeforeFirstUse()
    {
        SyntheticComponents components = new SyntheticComponentsImpl(null, null, Extension.class);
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
    public void creatorOwnsSelectionsAndHandles()
    {
        try (SeContainer container = SeContainerInitializer.newInstance().initialize())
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
    public void extensionArchiveAndDependentLookups() throws Exception
    {
        Shared shared;
        try (SeContainer container = SeContainerInitializer.newInstance().initialize())
        {
            // The test archive has a service provider and no beans.xml. Only explicitly added classes are discovered.
            assertTrue(container.select(NotScanned.class).isUnsatisfied());
            assertTrue(container.select(Resource.class).isResolvable());
            assertEquals(1, container.getBeanManager().getBeans(new TypeLiteral<Source<String>>() { }.getType()).size());
            assertTrue(container.getBeanManager().getBeans(new TypeLiteral<Source<Integer>>() { }.getType()).isEmpty());
            Instance<Object> lookup = container.getBeanManager().createInstance();
            try (Lookup owner = new Lookup();
                 ObjectOutputStream stream = new ObjectOutputStream(OutputStream.nullOutputStream()))
            {
                Instance<Object> creator = owner.open(container.getBeanManager().createCreationalContext(null), false);
                creator.select(Connection.class).get();
                stream.writeObject(owner);
            }
            Product product = lookup.select(Product.class).get();
            assertFalse(product.resource.destroyed);
            shared = product.resource.shared;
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
            assertFalse(shared.connection.closed);
        }
        assertTrue(shared.connection.closed);
    }

    @Dependent
    public static class NotScanned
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

        private boolean closed;

        @PreDestroy
        void close()
        {
            closed = true;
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
