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

import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.CDI;
import jakarta.enterprise.util.AnnotationLiteral;
import jakarta.enterprise.util.TypeLiteral;
import jakarta.inject.Inject;
import jakarta.inject.Qualifier;

import java.io.ObjectStreamClass;
import java.lang.annotation.Retention;
import java.lang.annotation.Target;
import java.lang.reflect.Type;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.webbeans.config.OpenWebBeansConfiguration;
import org.apache.webbeans.container.InjectionResolver;
import org.apache.webbeans.exception.WebBeansConfigurationException;
import org.apache.webbeans.inject.instance.InstanceImpl;
import org.apache.webbeans.test.AbstractUnitTest;
import org.apache.webbeans.test.util.Serializations;
import org.apache.webbeans.util.GenericsUtil;
import org.junit.Assert;
import org.junit.Test;

import static java.lang.annotation.ElementType.METHOD;
import static java.lang.annotation.RetentionPolicy.RUNTIME;

/**
 * OWB-1480: {@link Instance#select(TypeLiteral, java.lang.annotation.Annotation...)} must keep the type parameters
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
        assertSelectResolvesParameterizedType("false");
    }

    @Test
    public void selectResolvesParameterizedTypeWithFastMatching()
    {
        assertSelectResolvesParameterizedType("true");
    }

    private void assertSelectResolvesParameterizedType(String fastMatching)
    {
        addConfiguration(OpenWebBeansConfiguration.FAST_MATCHING, fastMatching);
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
        assertSelectDoesNotResolveOtherTypeParameters("false");
    }

    @Test
    public void selectDoesNotResolveOtherTypeParametersWithFastMatching()
    {
        assertSelectDoesNotResolveOtherTypeParameters("true");
    }

    private void assertSelectDoesNotResolveOtherTypeParameters(String fastMatching)
    {
        addConfiguration(OpenWebBeansConfiguration.FAST_MATCHING, fastMatching);
        startContainer(MapProducer.class);

        Instance<Map<String, String>> attributes = CDI.current().select(new TypeLiteral<Map<String, String>>()
        {
        }, new AnnotationLiteral<Attributes>()
        {
        });

        Assert.assertTrue(attributes.isUnsatisfied());
    }

    @Test
    public void selectGenericArrayTypeIsRejected()
    {
        startContainer(MapProducer.class);

        Instance<Set<String>[]> arrays = CDI.current().select(new TypeLiteral<Set<String>[]>()
        {
        });
        WebBeansConfigurationException failure = Assert.assertThrows(WebBeansConfigurationException.class, arrays::isUnsatisfied);

        Assert.assertEquals("Injection point type must be a Class or a ParameterizedType: java.util.Set<java.lang.String>[]", failure.getMessage());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void selectedInstanceIsSerializable() throws Exception
    {
        addConfiguration(OpenWebBeansConfiguration.FAST_MATCHING, "false");
        startContainer(MapProducer.class);

        Instance<Map<String, String>> headers = CDI.current().select(new TypeLiteral<Map<String, String>>()
        {
        }, new HeadersLiteral());
        Instance<Map<String, String>> copy =
            (Instance<Map<String, String>>) Serializations.deserialize(Serializations.serialize(headers));

        Assert.assertEquals("bar", copy.get().get("foo"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void instanceSelectedFromInjectedInstanceIsSerializable() throws Exception
    {
        addConfiguration(OpenWebBeansConfiguration.FAST_MATCHING, "false");
        startContainer(MapProducer.class, InstanceHolder.class);

        Instance<Map<String, String>> headers = getInstance(InstanceHolder.class).instance.select(new TypeLiteral<Map<String, String>>()
        {
        }, new HeadersLiteral());
        Instance<Map<String, String>> copy =
            (Instance<Map<String, String>>) Serializations.deserialize(Serializations.serialize(headers));

        Assert.assertEquals("bar", copy.get().get("foo"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void instanceWithNestedTypeParametersIsSerializable() throws Exception
    {
        addConfiguration(OpenWebBeansConfiguration.FAST_MATCHING, "false");
        startContainer(MapProducer.class);

        Instance<Map<String, List<? extends Number>>> numbers = CDI.current().select(new TypeLiteral<Map<String, List<? extends Number>>>()
        {
        }, new HeadersLiteral());
        Instance<Map<String, List<? extends Number>>> copy =
            (Instance<Map<String, List<? extends Number>>>) Serializations.deserialize(Serializations.serialize(numbers));

        Assert.assertEquals(Collections.singletonList(1), copy.get().get("foo"));
    }

    @Test
    public void deserializedWildcardTypeHitsResolverCache() throws Exception
    {
        addConfiguration(OpenWebBeansConfiguration.FAST_MATCHING, "false");
        startContainer(MapProducer.class);

        Type type = GenericsUtil.toSerializableType(new TypeLiteral<Map<String, List<? extends Number>>>()
        {
        }.getType());
        Type copy = (Type) Serializations.deserialize(Serializations.serialize(type));
        InjectionResolver resolver = getWebBeansContext().getBeanManagerImpl().getInjectionResolver();

        Set<Bean<?>> beans = resolver.implResolveByType(false, type, new HeadersLiteral());
        Assert.assertEquals(1, beans.size());
        Assert.assertSame(beans, resolver.implResolveByType(false, copy, new HeadersLiteral()));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void instanceWithTypeVariableIsSerializable() throws Exception
    {
        addConfiguration(OpenWebBeansConfiguration.FAST_MATCHING, "false");
        startContainer(GenericBean.class);

        Instance<GenericBean<Object>> instance = CDI.current().select(InstanceSelectTypeLiteralTest.<Object>genericBeanLiteral());
        Assert.assertNotNull(instance.get());

        Instance<GenericBean<Object>> copy = (Instance<GenericBean<Object>>) Serializations.deserialize(Serializations.serialize(instance));
        Assert.assertNotNull(copy.get());
    }

    @Test
    public void deserializedTypeVariableHitsResolverCache() throws Exception
    {
        addConfiguration(OpenWebBeansConfiguration.FAST_MATCHING, "false");
        startContainer(GenericBean.class);

        Type type = genericBeanLiteral().getType();
        Type copy = (Type) Serializations.deserialize(Serializations.serialize(GenericsUtil.toSerializableType(type)));
        InjectionResolver resolver = getWebBeansContext().getBeanManagerImpl().getInjectionResolver();

        Set<Bean<?>> beans = resolver.implResolveByType(false, type);
        Assert.assertEquals(1, beans.size());
        Assert.assertSame(beans, resolver.implResolveByType(false, copy));
    }

    @Test
    public void instanceImplSerialVersionUid()
    {
        Assert.assertEquals(-8401944412490389024L, ObjectStreamClass.lookup(InstanceImpl.class).getSerialVersionUID());
    }

    private static <T> TypeLiteral<GenericBean<T>> genericBeanLiteral()
    {
        return new TypeLiteral<GenericBean<T>>()
        {
        };
    }

    @Dependent
    public static class GenericBean<T>
    {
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
        @Headers
        public Map<String, List<Integer>> createNumbers()
        {
            return Collections.singletonMap("foo", Collections.singletonList(1));
        }

        @Produces
        @Attributes
        public Map<Object, Object> createAttributes()
        {
            return Collections.singletonMap("foo", "bar");
        }
    }

    public static class InstanceHolder
    {
        @Inject
        @Any
        private Instance<Object> instance;
    }

    public static class HeadersLiteral extends AnnotationLiteral<Headers> implements Headers
    {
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
