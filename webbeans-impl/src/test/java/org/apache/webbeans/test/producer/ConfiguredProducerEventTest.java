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
package org.apache.webbeans.test.producer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.Member;
import java.util.HashMap;
import java.util.Map;

import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.spi.AnnotatedMember;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.inject.spi.ProcessAnnotatedType;
import jakarta.enterprise.inject.spi.ProcessProducer;
import jakarta.enterprise.inject.spi.ProcessProducerField;
import jakarta.enterprise.inject.spi.ProcessProducerMethod;
import jakarta.enterprise.inject.spi.configurator.AnnotatedTypeConfigurator;
import jakarta.enterprise.util.AnnotationLiteral;

import org.apache.webbeans.test.AbstractUnitTest;
import org.junit.Before;
import org.junit.Test;

public class ConfiguredProducerEventTest extends AbstractUnitTest
{
    private final MarkingExtension extension = new MarkingExtension();

    @Before
    public void start()
    {
        addExtension(extension);
        startContainer(Producers.class);
    }

    @Test
    public void producerFieldHasConfiguredAnnotations() throws Exception
    {
        assertConfigured(Producers.class.getDeclaredField("field"));
    }

    @Test
    public void producerMethodHasConfiguredAnnotations() throws Exception
    {
        assertConfigured(Producers.class.getDeclaredMethod("method"));
    }

    @Test
    public void overloadedProducerMethodHasConfiguredAnnotations() throws Exception
    {
        assertConfigured(Producers.class.getDeclaredMethod("method", BeanManager.class));
    }

    @Test
    public void fieldMadeProducerByExtension() throws Exception
    {
        assertConfigured(Producers.class.getDeclaredField("addedField"));
    }

    @Test
    public void methodMadeProducerByExtension() throws Exception
    {
        assertConfigured(Producers.class.getDeclaredMethod("addedMethod"));
    }

    private void assertConfigured(final Member javaMember)
    {
        final AnnotatedMember<?> member = extension.members.get(javaMember);
        assertTrue(member.isAnnotationPresent(Produces.class));
        assertTrue(member.isAnnotationPresent(Mark.class));
        assertFalse(member.isAnnotationPresent(Removed.class));
        assertTrue(member.getDeclaringType().isAnnotationPresent(Mark.class));

        // all producer events see the same member
        assertSame(extension.processProducerMembers.get(javaMember), member);
        assertEquals(5, extension.members.size());
    }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface Mark
    {
    }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface Removed
    {
    }

    public static class MarkLiteral extends AnnotationLiteral<Mark> implements Mark
    {
    }

    public static class ProducesLiteral extends AnnotationLiteral<Produces> implements Produces
    {
    }

    public static class FieldProduct
    {
    }

    public static class MethodProduct
    {
    }

    public static class OverloadedMethodProduct
    {
    }

    public static class AddedFieldProduct
    {
    }

    public static class AddedMethodProduct
    {
    }

    @Dependent
    public static class Producers
    {
        @Produces
        @Removed
        private final FieldProduct field = new FieldProduct();

        @Removed
        private final AddedFieldProduct addedField = new AddedFieldProduct();

        @Produces
        @Removed
        public MethodProduct method()
        {
            return new MethodProduct();
        }

        @Produces
        @Removed
        public OverloadedMethodProduct method(final BeanManager beanManager)
        {
            return new OverloadedMethodProduct();
        }

        @Removed
        public AddedMethodProduct addedMethod()
        {
            return new AddedMethodProduct();
        }
    }

    public static class MarkingExtension implements Extension
    {
        private final Map<Member, AnnotatedMember<?>> members = new HashMap<>();
        private final Map<Member, AnnotatedMember<?>> processProducerMembers = new HashMap<>();

        public void mark(@Observes final ProcessAnnotatedType<Producers> event)
        {
            final AnnotatedTypeConfigurator<Producers> type = event.configureAnnotatedType();
            type.add(new MarkLiteral());
            type.fields().forEach(f -> f.remove(a -> a.annotationType() == Removed.class).add(new MarkLiteral()));
            type.methods().forEach(m -> m.remove(a -> a.annotationType() == Removed.class).add(new MarkLiteral()));
            type.filterFields(f -> "addedField".equals(f.getJavaMember().getName()))
                .forEach(f -> f.add(new ProducesLiteral()));
            type.filterMethods(m -> "addedMethod".equals(m.getJavaMember().getName()))
                .forEach(m -> m.add(new ProducesLiteral()));
        }

        public void producer(@Observes final ProcessProducer<?, ?> event)
        {
            processProducerMembers.put(event.getAnnotatedMember().getJavaMember(), event.getAnnotatedMember());
        }

        public <T, X> void producerField(@Observes final ProcessProducerField<T, X> event)
        {
            assertSame(event.getAnnotated(), event.getAnnotatedProducerField());
            members.put(event.getAnnotatedProducerField().getJavaMember(), event.getAnnotatedProducerField());
        }

        public <T, X> void producerMethod(@Observes final ProcessProducerMethod<T, X> event)
        {
            assertSame(event.getAnnotated(), event.getAnnotatedProducerMethod());
            members.put(event.getAnnotatedProducerMethod().getJavaMember(), event.getAnnotatedProducerMethod());
        }
    }
}
