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

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

import jakarta.annotation.Priority;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Stereotype;
import jakarta.enterprise.inject.build.compatible.spi.BeanInfo;
import jakarta.enterprise.inject.build.compatible.spi.BuildCompatibleExtension;
import jakarta.enterprise.inject.build.compatible.spi.ClassConfig;
import jakarta.enterprise.inject.build.compatible.spi.Enhancement;
import jakarta.enterprise.inject.build.compatible.spi.MethodConfig;
import jakarta.enterprise.inject.build.compatible.spi.Registration;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.inject.spi.ProcessAnnotatedType;
import jakarta.enterprise.lang.model.declarations.ClassInfo;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Scope;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InterceptorBinding;
import jakarta.interceptor.InvocationContext;

import org.jboss.cdi.lang.model.tck.LangModelVerifier;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class LanguageModelTest
{
    @Test
    public void verify()
    {
        Verifier.invocations = 0;
        try (SeContainer container = SeContainerInitializer.newInstance().disableDiscovery()
                .addBeanClasses(Example.class, Other.class, Advice.class, LangModelVerifier.class).addExtensions(new Portable()).initialize())
        {
            assertTrue(container.select(Extension.class).stream().anyMatch(BceExtension.class::isInstance));
            assertEquals(1, Verifier.invocations);
            assertEquals(1, container.getBeanManager().getBeans("example").size());
            assertEquals("advised hello", container.select(Example.class).get().greet());
            assertEquals("hello", container.select(Other.class).get().greet());
        }
    }

    @Retention(RetentionPolicy.RUNTIME)
    @InterceptorBinding
    public @interface Advised
    {
    }

    @Advised
    @Interceptor
    @Priority(100)
    public static class Advice
    {
        @AroundInvoke
        Object around(InvocationContext context) throws Exception
        {
            return "advised " + context.proceed();
        }
    }

    public interface Greeting
    {
        default String greet()
        {
            return "hello";
        }
    }

    public static class Other implements Greeting
    {
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Stereotype
    @Dependent
    public @interface Stereotyped
    {
    }

    @Stereotyped
    public static class Example implements Greeting
    {
        String field;

        @Inject
        public Example(@Any Instance<Object> lookup)
        {
        }
    }

    public static class Portable implements Extension
    {
        void configure(@Observes @Priority(100) ProcessAnnotatedType<Example> event)
        {
            event.configureAnnotatedType().fields().forEach(field -> field.add(Any.Literal.INSTANCE));
        }
    }

    public static class Verifier implements BuildCompatibleExtension
    {
        private static int invocations;

        @Enhancement(types = Example.class, withAnnotations = Scope.class)
        public void configure(ClassConfig type)
        {
            type.addAnnotation(Named.class);
        }

        @Enhancement(types = Example.class)
        public void configure(MethodConfig method)
        {
            if (method.info().name().equals("greet"))
            {
                method.addAnnotation(Advised.class);
            }
        }

        @Registration(types = Example.class)
        public void verifyChanges(BeanInfo bean)
        {
            ClassInfo type = bean.declaringClass();
            assertTrue(type.hasAnnotation(Named.class));
            assertTrue(type.methods().stream().anyMatch(m -> m.name().equals("greet") && m.hasAnnotation(Advised.class)));
            assertTrue(type.fields().iterator().next().hasAnnotation(Any.class));
            assertTrue(type.constructors().iterator().next().parameters().get(0).hasAnnotation(Any.class));
        }

        @Enhancement(types = LangModelVerifier.class)
        public void verify(ClassInfo type)
        {
            LangModelVerifier.verify(type);
            invocations++;
        }
    }
}
