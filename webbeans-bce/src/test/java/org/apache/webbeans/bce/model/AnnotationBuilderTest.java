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
package org.apache.webbeans.bce.model;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.function.Supplier;

import jakarta.enterprise.inject.build.compatible.spi.AnnotationBuilder;
import jakarta.enterprise.lang.model.AnnotationInfo;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class AnnotationBuilderTest
{
    @Retention(RetentionPolicy.RUNTIME)
    @interface Config
    {
        Class<?> value();

        byte[] bytes();

        ElementType[] targets();

        Retention[] nested();

        boolean enabled() default true;
    }

    @Config(value = String.class, bytes = {1, 2}, targets = {ElementType.FIELD, ElementType.METHOD}, nested = @Retention(RetentionPolicy.RUNTIME))
    record Example(String name)
    {
    }

    @Test
    public void nestedAndArrayMembersRoundTrip() throws Exception
    {
        byte[] bytes = {1, 2};
        AnnotationInfo nested = AnnotationBuilder.of(Retention.class).value(RetentionPolicy.RUNTIME).build();
        AnnotationInfo info = AnnotationBuilder.of(new ClassInfoImpl(Config.class))
                .value(ModelTypes.INSTANCE.of(String.class))
                .member("bytes", bytes)
                .member("targets", ElementType.class, new String[]{"FIELD", "METHOD"})
                .member("nested", new AnnotationInfo[]{nested})
                .member("extra", "metadata")
                .build();
        bytes[0] = 9;
        assertTrue(info.member("enabled").asBoolean());
        assertEquals("metadata", info.member("extra").asString());

        Config actual = (Config) ModelAnnotation.toAnnotation(info);
        Config expected = Example.class.getAnnotation(Config.class);
        ByteArrayOutputStream bytesOut = new ByteArrayOutputStream();
        try (ObjectOutputStream stream = new ObjectOutputStream(bytesOut))
        {
            stream.writeObject(actual);
        }
        try (ObjectInputStream stream = new ObjectInputStream(new ByteArrayInputStream(bytesOut.toByteArray())))
        {
            assertEquals(expected, stream.readObject());
        }
        assertTrue(actual.toString().startsWith("@" + Config.class.getName() + "{bytes=[1, 2], enabled=true, extra=metadata, nested="));
        assertEquals(expected, actual);
        assertEquals(actual, expected);
        assertEquals(expected.hashCode(), actual.hashCode());
        actual.bytes()[1] = 9;
        assertArrayEquals(new byte[]{1, 2}, actual.bytes());
        assertFalse(ModelAnnotation.of(actual).hasMember("extra"));
        assertEquals(ModelAnnotation.of(expected), ModelAnnotation.of(actual));
        assertThrows(IllegalStateException.class, () -> AnnotationBuilder.of(Config.class).build());
    }

    @Test
    public void missingClassOnlyAffectsItsOwnMember()
    {
        Config config = (Config) Proxy.newProxyInstance(Config.class.getClassLoader(), new Class<?>[]{Config.class}, (proxy, method, args) ->
        {
            if (method.getName().equals("value"))
            {
                throw new TypeNotPresentException("missing.Optional", null);
            }
            return method.invoke(Example.class.getAnnotation(Config.class), args);
        });
        var annotations = ModelAnnotation.of(List.of(config, Config.class.getAnnotation(Retention.class)));
        assertEquals("RUNTIME", annotations.get(1).value().asEnumConstant());
        AnnotationInfo info = annotations.get(0);
        assertTrue(info.hasMember("value"));
        assertTrue(info.member("enabled").asBoolean());
        assertThrows(TypeNotPresentException.class, () -> info.value().asType());
        assertThrows(TypeNotPresentException.class, () -> info.members().get("value").asType());
    }

    @Test
    public void canInspectJdkFieldsWithEncapsulatedAnnotations()
    {
        new ClassInfoImpl(Thread.class).fields().forEach(field -> field.annotations());
    }

    @Retention(RetentionPolicy.RUNTIME)
    @interface WithConstant
    {
        // The compiler adds a synthetic method for the lambda.
        Supplier<String> DEFAULT = () -> "default";

        String name();
    }

    @WithConstant(name = "a")
    record ConstantExample()
    {
    }

    @Test
    public void ignoresSyntheticMethods()
    {
        WithConstant expected = ConstantExample.class.getAnnotation(WithConstant.class);
        assertEquals(List.of("name"), List.copyOf(ModelAnnotation.of(expected).members().keySet()));
        WithConstant actual = (WithConstant) ModelAnnotation.toAnnotation(AnnotationBuilder.of(WithConstant.class).member("name", "a").build());
        assertEquals(expected, actual);
        assertEquals(actual, expected);
        assertEquals(expected.hashCode(), actual.hashCode());
    }

    @Test
    public void rejectsParameterizedNonGenericTypes()
    {
        for (Class<?> type : List.of(int.class, void.class, String[].class, String.class))
        {
            assertThrows(IllegalArgumentException.class, () -> ModelTypes.INSTANCE.parameterized(type, String.class));
        }
    }

    @Test
    public void recordComponentIdentity()
    {
        assertEquals(new ClassInfoImpl(Example.class).recordComponents(), new ClassInfoImpl(Example.class).recordComponents());
    }
}
