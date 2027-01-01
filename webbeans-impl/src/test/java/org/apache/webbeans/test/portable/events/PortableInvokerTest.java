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
package org.apache.webbeans.test.portable.events;

import java.io.IOException;
import java.util.List;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Typed;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.DeploymentException;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.inject.spi.ProcessManagedBean;
import jakarta.enterprise.invoke.Invoker;
import jakarta.enterprise.invoke.InvokerBuilder;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.apache.webbeans.exception.WebBeansConfigurationException;
import org.apache.webbeans.test.AbstractUnitTest;
import org.apache.webbeans.test.util.MySuperClass;
import org.apache.webbeans.test.util.differentPackage.MyOtherPackageSubClass;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class PortableInvokerTest extends AbstractUnitTest
{
    @Test
    public void invokeInterfaceMethodWithLookups() throws Exception
    {
        Service.destroyedCount = 0;
        Argument.destroyedCount = 0;
        Invokers extension = new Invokers();
        addExtension(extension);
        startContainer(Service.class, Argument.class);

        Argument result = (Argument) extension.invoker.invoke(null, new Object[]{null, null, "excess"});
        assertTrue(result.destroyed);
        assertEquals(1, Service.destroyedCount);

        IOException failure = new IOException();
        assertSame(failure, assertThrows(IOException.class, () -> extension.invoker.invoke(null, new Object[]{null, failure})));
        assertEquals(2, Argument.destroyedCount);
        assertEquals(2, Service.destroyedCount);
    }

    @Test
    public void singletonKeepsItsDependencyUntilShutdown() throws Exception
    {
        Argument.destroyedCount = 0;
        Invokers extension = new Invokers();
        addExtension(extension);
        startContainer(SingletonService.class, Argument.class);
        Argument dependency = (Argument) extension.invoker.invoke(null, new Object[2]);
        assertFalse(dependency.destroyed);
        assertEquals(1, Argument.destroyedCount); // Only the argument passed to call().
        shutDownContainer();
        assertTrue(dependency.destroyed);
        assertEquals(2, Argument.destroyedCount);
    }

    @Singleton
    public static class SingletonService extends Service
    {
        @Inject
        Argument dependency;

        @Override
        public Argument call(Argument argument, IOException failure)
        {
            return dependency;
        }
    }

    @Test
    public void invokersBuiltAfterStartupDoNotQueueLookupsForValidation() throws Exception
    {
        Invokers extension = new Invokers();
        addExtension(extension);
        startContainer(Service.class, Argument.class);

        Argument result = (Argument) extension.builder.build().invoke(null, new Object[]{null, null});
        assertTrue(result.destroyed);

        var validation = getWebBeansContext().getDeploymentValidationService();
        var field = validation.getClass().getDeclaredField("invokerLookups");
        field.setAccessible(true);
        List<?> pending = (List<?>) field.get(validation);
        assertTrue(pending == null || pending.isEmpty());
    }

    @Test
    public void unsatisfiedArgumentLookupFailsDuringDeployment()
    {
        addExtension(new Invokers());
        WebBeansConfigurationException failure = assertThrows(WebBeansConfigurationException.class, () -> startContainer(Service.class));
        assertTrue(failure.getCause() instanceof DeploymentException);
    }

    @Test
    public void packageMethodIsNotInheritedAcrossPackages()
    {
        class PackageMethodExtension implements Extension
        {
            private boolean checked;

            void register(@Observes ProcessManagedBean<MyOtherPackageSubClass> event, BeanManager manager)
            {
                var method = manager.createAnnotatedType(MySuperClass.class).getMethods().stream()
                        .filter(m -> m.getJavaMember().getName().equals("packageMethod")).findFirst().orElseThrow();
                assertThrows(DeploymentException.class, () -> event.createInvoker(method));
                checked = true;
            }
        }
        PackageMethodExtension extension = new PackageMethodExtension();
        addExtension(extension);
        startContainer(MyOtherPackageSubClass.class);
        assertTrue(extension.checked);
    }

    @Test
    public void instanceLookupForMethodOfGenericAncestor() throws Exception
    {
        PingInvoker extension = new PingInvoker();
        addExtension(extension);
        startContainer(PingService.class);
        assertEquals("pong", extension.invoker.invoke(null, null));
    }

    @Test
    public void instanceLookupForMethodOfAncestorExcludedFromBeanTypes() throws Exception
    {
        PingInvoker extension = new PingInvoker();
        addExtension(extension);
        startContainer(TypedPingService.class);
        assertEquals("pong", extension.invoker.invoke(null, null));
    }

    public static class PingInvoker implements Extension
    {
        private Invoker<? extends Middle, ?> invoker;

        <T extends Middle> void register(@Observes ProcessManagedBean<T> event)
        {
            var ping = event.getAnnotatedBeanClass().getMethods().stream()
                    .filter(m -> m.getJavaMember().getName().equals("ping")).findFirst().orElseThrow();
            invoker = event.createInvoker(ping).withInstanceLookup().build();
        }
    }

    public static class Base<T>
    {
        public String ping()
        {
            return "pong";
        }
    }

    public static class Middle extends Base<String>
    {
    }

    @Dependent
    public static class PingService extends Middle
    {
    }

    @Dependent
    @Typed(TypedPingService.class)
    public static class TypedPingService extends Middle
    {
    }

    public static class Invokers implements Extension
    {
        private InvokerBuilder<Invoker<Service, ?>> builder;
        private Invoker<Service, ?> invoker;

        void register(@Observes ProcessManagedBean<Service> event, BeanManager manager)
        {
            builder = event.createInvoker(manager.createAnnotatedType(Contract.class).getMethods().iterator().next())
                    .withInstanceLookup().withArgumentLookup(0);
            invoker = builder.build();
        }
    }

    public interface Contract
    {
        Argument call(Argument argument, IOException failure) throws IOException;
    }

    @Dependent
    public static class Service implements Contract
    {
        private static int destroyedCount;

        @PreDestroy
        void destroy()
        {
            destroyedCount++;
        }

        @Override
        public Argument call(Argument argument, IOException failure) throws IOException
        {
            if (failure != null)
            {
                throw failure;
            }
            return argument;
        }
    }

    @Dependent
    public static class Argument
    {
        private static int destroyedCount;
        private boolean destroyed;

        @PreDestroy
        void cleanup()
        {
            destroyed = true;
            destroyedCount++;
        }
    }
}
