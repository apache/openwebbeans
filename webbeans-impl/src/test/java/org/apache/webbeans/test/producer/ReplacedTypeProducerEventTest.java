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

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;

import java.lang.annotation.Annotation;
import java.lang.reflect.Type;
import java.util.Collections;
import java.util.Set;

import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.spi.AnnotatedConstructor;
import jakarta.enterprise.inject.spi.AnnotatedField;
import jakarta.enterprise.inject.spi.AnnotatedMember;
import jakarta.enterprise.inject.spi.AnnotatedMethod;
import jakarta.enterprise.inject.spi.AnnotatedType;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.inject.spi.ProcessAnnotatedType;
import jakarta.enterprise.inject.spi.ProcessProducer;
import jakarta.enterprise.inject.spi.ProcessProducerMethod;

import org.apache.webbeans.test.AbstractUnitTest;
import org.junit.Test;

public class ReplacedTypeProducerEventTest extends AbstractUnitTest
{
    /**
     * The filtered methods are cached by equality of the AnnotatedType, so the producer beans
     * can be created from methods which the final type doesn't have.
     */
    @Test
    public void equalTypeWithoutProducerMethodDeploys()
    {
        final ReplacingExtension extension = new ReplacingExtension();
        addExtension(extension);
        startContainer(Producers.class);

        assertNotNull(getInstance(Producers.class));
        assertSame(extension.processProducerMember, extension.producerMethod);
    }

    public static class Product
    {
    }

    @Dependent
    public static class Producers
    {
        @Produces
        public Product method()
        {
            return new Product();
        }
    }

    public static class ReplacingExtension implements Extension
    {
        private AnnotatedMember<?> processProducerMember;
        private AnnotatedMember<?> producerMethod;

        public void replace(@Observes final ProcessAnnotatedType<Producers> event, final BeanManager beanManager)
        {
            // fills the cache with the methods of the original type
            beanManager.getInjectionTargetFactory(event.getAnnotatedType()).createInjectionTarget(null);
            event.setAnnotatedType(new NoMethodsType<>(event.getAnnotatedType()));
        }

        public void producer(@Observes final ProcessProducer<?, ?> event)
        {
            processProducerMember = event.getAnnotatedMember();
        }

        public void producerMethod(@Observes final ProcessProducerMethod<?, ?> event)
        {
            producerMethod = event.getAnnotatedProducerMethod();
        }
    }

    private static class NoMethodsType<X> implements AnnotatedType<X>
    {
        private final AnnotatedType<X> delegate;

        private NoMethodsType(final AnnotatedType<X> delegate)
        {
            this.delegate = delegate;
        }

        @Override
        public Class<X> getJavaClass()
        {
            return delegate.getJavaClass();
        }

        @Override
        public Set<AnnotatedConstructor<X>> getConstructors()
        {
            return delegate.getConstructors();
        }

        @Override
        public Set<AnnotatedMethod<? super X>> getMethods()
        {
            return Collections.emptySet();
        }

        @Override
        public Set<AnnotatedField<? super X>> getFields()
        {
            return delegate.getFields();
        }

        @Override
        public Type getBaseType()
        {
            return delegate.getBaseType();
        }

        @Override
        public Set<Type> getTypeClosure()
        {
            return delegate.getTypeClosure();
        }

        @Override
        public <A extends Annotation> A getAnnotation(final Class<A> annotationType)
        {
            return delegate.getAnnotation(annotationType);
        }

        @Override
        public <A extends Annotation> Set<A> getAnnotations(final Class<A> annotationType)
        {
            return delegate.getAnnotations(annotationType);
        }

        @Override
        public Set<Annotation> getAnnotations()
        {
            return delegate.getAnnotations();
        }

        @Override
        public boolean isAnnotationPresent(final Class<? extends Annotation> annotationType)
        {
            return delegate.isAnnotationPresent(annotationType);
        }

        @Override
        public int hashCode()
        {
            return getJavaClass().hashCode();
        }

        @Override
        public boolean equals(final Object other)
        {
            return other instanceof AnnotatedType && ((AnnotatedType<?>) other).getJavaClass() == getJavaClass();
        }
    }
}
