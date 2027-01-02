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
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;

import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Default;
import jakarta.enterprise.inject.literal.NamedLiteral;
import jakarta.enterprise.inject.spi.AfterBeanDiscovery;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.util.AnnotationLiteral;
import jakarta.inject.Named;
import jakarta.inject.Qualifier;

import org.apache.webbeans.test.AbstractUnitTest;
import org.junit.Test;

public class BeanConfiguratorDefaultQualifierTest extends AbstractUnitTest
{
    private static final Annotation NAMED = NamedLiteral.of("product");
    private static final Annotation ANY = Any.Literal.INSTANCE;
    private static final Annotation DEFAULT = Default.Literal.INSTANCE;
    private static final Annotation CUSTOM = new CustomLiteral();

    @Test
    public void managedBeanWithNamedAndAny()
    {
        startContainer(NamedBean.class);
        assertEquals(1, getBeanManager().getBeans(NamedBean.class, DEFAULT).size());
    }

    @Test
    public void configuredBeanWithNamedAndAny()
    {
        startWithProduct(NAMED, ANY);
        assertEquals(1, getBeanManager().getBeans(Product.class, NAMED).size());
        assertEquals(1, getBeanManager().getBeans(Product.class, DEFAULT).size());
        assertQualifiers(NAMED, ANY, DEFAULT);
    }

    @Test
    public void configuredBeanWithNamed()
    {
        startWithProduct(NAMED);
        assertQualifiers(NAMED, ANY, DEFAULT);
    }

    @Test
    public void configuredBeanWithAny()
    {
        startWithProduct(ANY);
        assertQualifiers(ANY, DEFAULT);
    }

    @Test
    public void configuredBeanWithMultipleNamedAndAny()
    {
        startWithProduct(NAMED, NamedLiteral.of("other"), ANY);
        assertQualifiers(NAMED, NamedLiteral.of("other"), ANY, DEFAULT);
    }

    @Test
    public void configuredBeanWithExplicitDefault()
    {
        startWithProduct(NAMED, DEFAULT);
        assertQualifiers(NAMED, ANY, DEFAULT);
    }

    @Test
    public void configuredBeanWithOtherQualifierIsNotDefault()
    {
        startWithProduct(NAMED, ANY, CUSTOM);
        assertEquals(0, getBeanManager().getBeans(Product.class, DEFAULT).size());
        assertQualifiers(NAMED, ANY, CUSTOM);
    }

    @Test
    public void configuredBeanWithNamedAndOtherQualifierIsNotDefault()
    {
        startWithProduct(NAMED, CUSTOM);
        assertQualifiers(NAMED, ANY, CUSTOM);
    }

    private void startWithProduct(Annotation... qualifiers)
    {
        addExtension(new ProductExtension(qualifiers));
        startContainer(Collections.emptyList());
    }

    private void assertQualifiers(Annotation... expected)
    {
        assertEquals(new HashSet<>(Arrays.asList(expected)),
                getBeanManager().getBeans(Product.class, ANY).iterator().next().getQualifiers());
    }

    @Dependent
    @Any
    @Named("bean")
    public static class NamedBean
    {
    }

    public static class Product
    {
    }

    @Qualifier
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Custom
    {
    }

    public static class CustomLiteral extends AnnotationLiteral<Custom> implements Custom
    {
    }

    public static class ProductExtension implements Extension
    {
        private final Annotation[] qualifiers;

        public ProductExtension(Annotation... qualifiers)
        {
            this.qualifiers = qualifiers;
        }

        public void addBean(@Observes final AfterBeanDiscovery event)
        {
            event.addBean().beanClass(Product.class).addType(Product.class).scope(Dependent.class)
                    .qualifiers(qualifiers).createWith(context -> new Product());
        }
    }
}
