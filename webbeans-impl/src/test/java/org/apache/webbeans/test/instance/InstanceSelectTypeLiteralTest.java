/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.webbeans.test.instance;

import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.spi.CDI;
import jakarta.enterprise.util.AnnotationLiteral;
import jakarta.enterprise.util.TypeLiteral;
import jakarta.inject.Qualifier;

import java.io.ObjectStreamClass;
import java.lang.annotation.Retention;
import java.lang.annotation.Target;
import java.util.Collections;
import java.util.Map;

import org.apache.webbeans.config.OpenWebBeansConfiguration;
import org.apache.webbeans.inject.instance.InstanceImpl;
import org.apache.webbeans.test.AbstractUnitTest;
import org.junit.Assert;
import org.junit.Test;

import static java.lang.annotation.ElementType.METHOD;
import static java.lang.annotation.RetentionPolicy.RUNTIME;

/**
 * OWB-XXXX: {@link Instance#select(TypeLiteral, java.lang.annotation.Annotation...)} must keep the type parameters
 * of the {@link TypeLiteral} instead of resolving the raw type.
 *
 * @see <a href="https://jakarta.ee/specifications/cdi/4.1/jakarta-cdi-spec-4.1.html#annotationliteral_typeliteral">
 *     CDI 4.1 spec 5.6.3. Using AnnotationLiteral and TypeLiteral</a>
 */
public class InstanceSelectTypeLiteralTest extends AbstractUnitTest
{

    @Test
    public void selectResolvesParameterizedType()
    {
        addConfiguration(OpenWebBeansConfiguration.FAST_MATCHING, "false");
        startContainer(MapProducer.class);

        Map<String, String> headers = CDI.current().select(new TypeLiteral<Map<String, String>>()
        {
        }, new AnnotationLiteral<Headers>()
        {
        }).get();

        Assert.assertEquals("bar", headers.get("foo"));
    }

    @Test
    public void selectDoesNotResolveOtherTypeParameters()
    {
        addConfiguration(OpenWebBeansConfiguration.FAST_MATCHING, "false");
        startContainer(MapProducer.class);

        Instance<Map<String, String>> attributes = CDI.current().select(new TypeLiteral<Map<String, String>>()
        {
        }, new AnnotationLiteral<Attributes>()
        {
        });

        Assert.assertTrue(attributes.isUnsatisfied());
    }

    @Test
    public void instanceImplSerialVersionUid()
    {
        Assert.assertEquals(-8401944412490389024L, ObjectStreamClass.lookup(InstanceImpl.class).getSerialVersionUID());
    }

    public static class MapProducer
    {
        @Produces
        @Headers
        public Map<String, String> createHeaders()
        {
            return Collections.singletonMap("foo", "bar");
        }

        @Produces
        @Attributes
        public Map<Object, Object> createAttributes()
        {
            return Collections.singletonMap("foo", "bar");
        }
    }

    @Target(METHOD)
    @Retention(RUNTIME)
    @Qualifier
    public @interface Headers
    {
    }

    @Target(METHOD)
    @Retention(RUNTIME)
    @Qualifier
    public @interface Attributes
    {
    }

}
