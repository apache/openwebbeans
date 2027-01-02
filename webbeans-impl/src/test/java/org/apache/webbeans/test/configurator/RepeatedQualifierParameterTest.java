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

import static org.junit.Assert.assertEquals;

import java.lang.annotation.Annotation;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.inject.spi.ProcessAnnotatedType;
import jakarta.enterprise.util.AnnotationLiteral;
import jakarta.inject.Inject;
import jakarta.inject.Qualifier;

import org.apache.webbeans.configurator.AnnotatedTypeConfiguratorImpl;
import org.apache.webbeans.test.AbstractUnitTest;
import org.junit.Test;

public class RepeatedQualifierParameterTest extends AbstractUnitTest
{
    private static final Set<String> BOTH = new HashSet<>(Arrays.asList("north", "south"));

    @Test
    public void declaredOnInjectedParameter()
    {
        startContainer(DeclaredConstructor.class, Producer.class);
        assertEquals(BOTH, injectedLocations(DeclaredConstructor.class));
    }

    @Test
    public void addedToInjectedParameter()
    {
        addExtension(new AddingExtension());
        startContainer(PlainConstructor.class, Producer.class);
        assertEquals(BOTH, injectedLocations(PlainConstructor.class));
    }

    @Test
    public void declaredOnObserverParameter()
    {
        startContainer(DeclaredObserver.class);
        assertObserver();
    }

    @Test
    public void addedToObserverParameter()
    {
        addExtension(new AddingExtension());
        startContainer(PlainObserver.class);
        assertObserver();
    }

    @Test
    public void addedContainerYieldsSameAnnotationsAsDeclaredOne()
    {
        startContainer();

        final AnnotatedTypeConfiguratorImpl<PlainConstructor> configurator = new AnnotatedTypeConfiguratorImpl<>(
                getWebBeansContext(), getBeanManager().createAnnotatedType(PlainConstructor.class));
        configurator.constructors().forEach(c -> c.params().forEach(p -> p.add(new LocationsLiteral())));

        assertEquals(
                getBeanManager().createAnnotatedType(DeclaredConstructor.class)
                        .getConstructors().iterator().next().getParameters().get(0).getAnnotations(),
                configurator.getNewAnnotatedType()
                        .getConstructors().iterator().next().getParameters().get(0).getAnnotations());
    }

    @Test
    public void addedSingleQualifier()
    {
        startContainer();

        final AnnotatedTypeConfiguratorImpl<PlainConstructor> configurator = new AnnotatedTypeConfiguratorImpl<>(
                getWebBeansContext(), getBeanManager().createAnnotatedType(PlainConstructor.class));
        configurator.constructors().forEach(c -> c.params().forEach(p -> p.add(new LocationLiteral("north"))));

        assertEquals(
                Collections.singleton(new LocationLiteral("north")),
                configurator.getNewAnnotatedType()
                        .getConstructors().iterator().next().getParameters().get(0).getAnnotations());
    }

    private Set<String> injectedLocations(final Class<?> type)
    {
        final Bean<?> bean = getBeanManager().resolve(getBeanManager().getBeans(type));
        return locations(bean.getInjectionPoints().iterator().next().getQualifiers());
    }

    private void assertObserver()
    {
        assertEquals(0, getBeanManager().resolveObserverMethods(new Event(), new LocationLiteral("north")).size());
        assertEquals(1, getBeanManager().resolveObserverMethods(
                new Event(), new LocationLiteral("north"), new LocationLiteral("south")).size());
    }

    private static Set<String> locations(final Set<Annotation> qualifiers)
    {
        return qualifiers.stream().filter(Location.class::isInstance).map(q -> ((Location) q).value()).collect(Collectors.toSet());
    }

    @Qualifier
    @Repeatable(Locations.class)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Location
    {
        String value();
    }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface Locations
    {
        Location[] value();
    }

    public static class LocationLiteral extends AnnotationLiteral<Location> implements Location
    {
        private final String value;

        public LocationLiteral(final String value)
        {
            this.value = value;
        }

        @Override
        public String value()
        {
            return value;
        }
    }

    public static class LocationsLiteral extends AnnotationLiteral<Locations> implements Locations
    {
        @Override
        public Location[] value()
        {
            return new Location[]{new LocationLiteral("north"), new LocationLiteral("south")};
        }
    }

    public static class Event
    {
    }

    public static class Product
    {
    }

    /** Offers a product with and without the qualifiers, so that the container starts in any case. */
    @Dependent
    public static class Producer
    {
        @Produces
        @Location("north")
        @Location("south")
        public Product qualified()
        {
            return new Product();
        }

        @Produces
        public Product unqualified()
        {
            return new Product();
        }
    }

    @Dependent
    public static class DeclaredConstructor
    {
        @Inject
        public DeclaredConstructor(@Location("north") @Location("south") final Product product)
        {
        }
    }

    @Dependent
    public static class PlainConstructor
    {
        @Inject
        public PlainConstructor(final Product product)
        {
        }
    }

    @Dependent
    public static class DeclaredObserver
    {
        public void observe(@Observes @Location("north") @Location("south") final Event event)
        {
        }
    }

    @Dependent
    public static class PlainObserver
    {
        public void observe(@Observes final Event event)
        {
        }
    }

    /** Adds what the compiler generates for {@code @Location("north") @Location("south")}. */
    public static class AddingExtension implements Extension
    {
        public void constructor(@Observes final ProcessAnnotatedType<PlainConstructor> event)
        {
            event.configureAnnotatedType().constructors().forEach(c -> c.params().forEach(p -> p.add(new LocationsLiteral())));
        }

        public void observer(@Observes final ProcessAnnotatedType<PlainObserver> event)
        {
            event.configureAnnotatedType().methods().forEach(m -> m.params().forEach(p -> p.add(new LocationsLiteral())));
        }
    }
}
