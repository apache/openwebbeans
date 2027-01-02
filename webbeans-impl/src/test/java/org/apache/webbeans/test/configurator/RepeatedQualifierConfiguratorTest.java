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

import static java.util.Arrays.asList;
import static org.junit.Assert.assertEquals;

import java.lang.annotation.Annotation;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.Type;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.Specializes;
import jakarta.enterprise.inject.spi.AnnotatedConstructor;
import jakarta.enterprise.inject.spi.AnnotatedField;
import jakarta.enterprise.inject.spi.AnnotatedMethod;
import jakarta.enterprise.inject.spi.AnnotatedType;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.inject.spi.ProcessAnnotatedType;
import jakarta.enterprise.inject.spi.configurator.AnnotatedTypeConfigurator;
import jakarta.enterprise.util.AnnotationLiteral;
import jakarta.enterprise.util.Nonbinding;
import jakarta.inject.Qualifier;

import org.apache.webbeans.test.AbstractUnitTest;
import org.junit.Test;

public class RepeatedQualifierConfiguratorTest extends AbstractUnitTest
{
    @Test
    public void unchangedType()
    {
        startContainer(TwoLocations.class);
        assertLocations(TwoLocations.class, "north", "south");
    }

    @Test
    public void changedField()
    {
        configure(type -> type.fields().forEach(field -> field.add(new MarkLiteral())), TwoLocations.class);
        assertLocations(TwoLocations.class, "north", "south");
    }

    @Test
    public void changedMethod()
    {
        configure(type -> type.methods().forEach(method -> method.add(new MarkLiteral())), TwoLocations.class);
        assertLocations(TwoLocations.class, "north", "south");
    }

    @Test
    public void changedClass()
    {
        configure(type -> type.add(new MarkLiteral()), TwoLocations.class);
        assertLocations(TwoLocations.class, "north", "south");
    }

    @Test
    public void changedProducers()
    {
        configure(type -> type.add(new MarkLiteral()), Producers.class);
        assertLocations(Product.class, "north", "south");
        assertLocations(FieldProduct.class, "north", "south");
    }

    @Test
    public void addedToExistingQualifier()
    {
        configure(type -> type.add(new LocationLiteral("south")), OneLocation.class);
        assertLocations(OneLocation.class, "north", "south");
    }

    @Test
    public void removedQualifierStaysRemoved()
    {
        configure(type -> type.remove(new LocationLiteral("south")::equals), TwoLocations.class);
        assertLocations(TwoLocations.class, "north");
    }

    @Test
    public void customAnnotatedType()
    {
        addExtension(new WrappingExtension());
        startContainer(TwoLocations.class);
        assertLocations(TwoLocations.class, "north", "south");
    }

    @Test
    public void specializingBeanKeepsInheritedAndOwnQualifier()
    {
        startContainer(OneLocation.class, SpecializedLocation.class);
        assertLocations(SpecializedLocation.class, "north", "south");
    }

    @Test
    public void addedQualifierWithOtherNonbindingMember()
    {
        configure(type -> type.add(new LocationLiteral("north", "other")), OneLocation.class);
        assertEquals(1, getBeanManager().getBeans(OneLocation.class, new LocationLiteral("north")).size());
    }

    @Test
    public void specializingBeanWithOtherNonbindingMember()
    {
        startContainer(OneLocation.class, SpecializedComment.class);
        assertEquals(1, getBeanManager().getBeans(OneLocation.class, new LocationLiteral("north")).size());
    }

    @Test
    public void everyRequiredQualifierMustMatch()
    {
        startContainer(TwoComments.class);
        assertEquals(1, getBeanManager().getBeans(TwoComments.class, new LocationLiteral("north")).size());
        assertEquals(0, getBeanManager().getBeans(
            TwoComments.class, new LocationLiteral("north"), new LocationLiteral("west")).size());
    }

    @Test
    public void addedNotRepeatableQualifier()
    {
        configure(type -> type.add(new SingleLiteral("south")), SingleQualifier.class);
        final Bean<?> bean = getBeanManager().resolve(getBeanManager().getBeans(SingleQualifier.class, Any.Literal.INSTANCE));
        assertEquals(1, bean.getQualifiers().stream().filter(Single.class::isInstance).count());
    }

    private void configure(final Consumer<AnnotatedTypeConfigurator<?>> change, final Class<?> beanClass)
    {
        addExtension(new ChangingExtension(change));
        startContainer(beanClass);
    }

    private void assertLocations(final Class<?> type, final String... expected)
    {
        final Bean<?> bean = getBeanManager().resolve(getBeanManager().getBeans(type, new LocationLiteral("north")));
        final Set<String> locations = bean.getQualifiers().stream()
            .filter(Location.class::isInstance)
            .map(qualifier -> ((Location) qualifier).value())
            .collect(Collectors.toSet());
        assertEquals(new HashSet<>(asList(expected)), locations);
        for (final String location : expected)
        {
            assertEquals(1, getBeanManager().getBeans(type, new LocationLiteral(location)).size());
        }
    }

    @Qualifier
    @Repeatable(Locations.class)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Location
    {
        String value();

        @Nonbinding
        String comment() default "";
    }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface Locations
    {
        Location[] value();
    }

    public static class LocationLiteral extends AnnotationLiteral<Location> implements Location
    {
        private final String value;
        private final String comment;

        public LocationLiteral(final String value)
        {
            this(value, "");
        }

        public LocationLiteral(final String value, final String comment)
        {
            this.value = value;
            this.comment = comment;
        }

        @Override
        public String value()
        {
            return value;
        }

        @Override
        public String comment()
        {
            return comment;
        }
    }

    @Qualifier
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Single
    {
        String value();
    }

    public static class SingleLiteral extends AnnotationLiteral<Single> implements Single
    {
        private final String value;

        public SingleLiteral(final String value)
        {
            this.value = value;
        }

        @Override
        public String value()
        {
            return value;
        }
    }

    /** Not a qualifier, so it must not have any effect on the bean. */
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Mark
    {
    }

    public static class MarkLiteral extends AnnotationLiteral<Mark> implements Mark
    {
    }

    @Dependent
    @Location("north")
    @Location("south")
    public static class TwoLocations
    {
        private String field;

        public String method()
        {
            return field;
        }
    }

    @Dependent
    @Location("north")
    public static class OneLocation
    {
    }

    @Dependent
    @Specializes
    @Location("south")
    public static class SpecializedLocation extends OneLocation
    {
    }

    @Dependent
    @Specializes
    @Location(value = "north", comment = "child")
    public static class SpecializedComment extends OneLocation
    {
    }

    @Dependent
    @Location(value = "north", comment = "first")
    @Location(value = "north", comment = "second")
    public static class TwoComments
    {
    }

    @Dependent
    @Single("north")
    public static class SingleQualifier
    {
    }

    public static class Product
    {
    }

    public static class FieldProduct
    {
    }

    @Dependent
    public static class Producers
    {
        @Produces
        @Location("north")
        @Location("south")
        private FieldProduct field = new FieldProduct();

        @Produces
        @Location("north")
        @Location("south")
        public Product method()
        {
            return new Product();
        }
    }

    public static class ChangingExtension implements Extension
    {
        private final Consumer<AnnotatedTypeConfigurator<?>> change;

        public ChangingExtension(final Consumer<AnnotatedTypeConfigurator<?>> change)
        {
            this.change = change;
        }

        public void configure(@Observes final ProcessAnnotatedType<?> event)
        {
            // members are only copied if they got resolved before, otherwise they are read from the class again
            event.getAnnotatedType().getMethods();
            change.accept(event.configureAnnotatedType());
        }
    }

    public static class WrappingExtension implements Extension
    {
        public void wrap(@Observes final ProcessAnnotatedType<TwoLocations> event)
        {
            event.setAnnotatedType(new CustomAnnotatedType<>(event.getAnnotatedType()));
        }
    }

    /** An annotated type which is not an implementation of OpenWebBeans. */
    public static class CustomAnnotatedType<X> implements AnnotatedType<X>
    {
        private final AnnotatedType<X> delegate;

        public CustomAnnotatedType(final AnnotatedType<X> delegate)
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
            return delegate.getMethods();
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
        public <T extends Annotation> T getAnnotation(final Class<T> annotationType)
        {
            return delegate.getAnnotation(annotationType);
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
    }
}
