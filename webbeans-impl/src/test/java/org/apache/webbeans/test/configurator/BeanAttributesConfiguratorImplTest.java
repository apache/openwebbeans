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

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Default;
import jakarta.enterprise.inject.literal.NamedLiteral;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.inject.spi.ProcessBean;
import jakarta.enterprise.inject.spi.ProcessBeanAttributes;
import jakarta.enterprise.util.AnnotationLiteral;
import jakarta.inject.Qualifier;
import java.lang.annotation.Annotation;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.function.Consumer;

import org.apache.webbeans.test.AbstractUnitTest;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class BeanAttributesConfiguratorImplTest extends AbstractUnitTest
{
    private static final Annotation NAMED = NamedLiteral.of("marker");
    private static final Annotation ANY = Any.Literal.INSTANCE;
    private static final Annotation DEFAULT = Default.Literal.INSTANCE;
    private static final Annotation CUSTOM = new CustomLiteral();

    @Test
    public void testAddScope()
    {
        checkBeanAttributes(
            pba ->
                pba.configureBeanAttributes()
                    .scope(ApplicationScoped.class),
            pb ->
                assertEquals(ApplicationScoped.class, pb.getBean().getScope()),
            EmptyBean.class);
    }

    @Test
    public void testNamedQualifierKeepsDefault()
    {
        checkQualifiers(pba -> pba.configureBeanAttributes().qualifiers(NAMED), NAMED, ANY, DEFAULT);
    }

    @Test
    public void testNamedAndAnyQualifiersKeepDefault()
    {
        checkQualifiers(pba -> pba.configureBeanAttributes().qualifiers(NAMED, ANY), NAMED, ANY, DEFAULT);
    }

    @Test
    public void testNoQualifiersKeepDefault()
    {
        checkQualifiers(pba -> pba.configureBeanAttributes().qualifiers(Collections.emptySet()), ANY, DEFAULT);
    }

    @Test
    public void testOtherQualifierReplacesDefault()
    {
        checkQualifiers(pba -> pba.configureBeanAttributes().qualifiers(NAMED, CUSTOM), NAMED, CUSTOM, ANY);
    }

    @Test
    public void testAddQualifiers()
    {
        checkQualifiers(pba -> pba.configureBeanAttributes().addQualifiers(NAMED, CUSTOM), NAMED, CUSTOM, ANY, DEFAULT);
    }

    private void checkQualifiers(Consumer<ProcessBeanAttributes<Marker>> beanAttributeConfigurator, Annotation... expected)
    {
        addExtension(new CheckBeanAttributesExtension(beanAttributeConfigurator, pb -> { }));
        startContainer(EmptyBean.class);
        assertEquals(new HashSet<>(Arrays.asList(expected)),
                getBeanManager().getBeans(Marker.class, ANY).iterator().next().getQualifiers());
    }

    private void checkBeanAttributes(Consumer<ProcessBeanAttributes<Marker>> beanAttributeConfigurator,
                                     Consumer<ProcessBean<Marker>> beanConsumer,
                                     Class<?> classToCheck)
    {
        CheckBeanAttributesExtension extension
            = new CheckBeanAttributesExtension(beanAttributeConfigurator, beanConsumer);
        addExtension(extension);
        startContainer(classToCheck);
        shutdown();
    }

    public static class CheckBeanAttributesExtension implements Extension
    {
        private final Consumer<ProcessBeanAttributes<Marker>> beanAttributeConfigurator;
        private final Consumer<ProcessBean<Marker>> beanConsumer;

        public CheckBeanAttributesExtension(Consumer<ProcessBeanAttributes<Marker>> beanAttributeConfigurator, Consumer<ProcessBean<Marker>> beanConsumer)
        {
            this.beanAttributeConfigurator = beanAttributeConfigurator;
            this.beanConsumer = beanConsumer;
        }

        public void processBeanAttributes(@Observes ProcessBeanAttributes<Marker> processBeanAttributes)
        {
            beanAttributeConfigurator.accept(processBeanAttributes);
        }

        public void processBean(@Observes ProcessBean<Marker> processBean)
        {
            beanConsumer.accept(processBean);
        }
    }

    public interface Marker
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

    public static class EmptyBean implements Marker
    {

    }

}
