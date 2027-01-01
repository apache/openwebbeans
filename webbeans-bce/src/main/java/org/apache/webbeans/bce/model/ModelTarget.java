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

import java.lang.annotation.Annotation;
import java.lang.annotation.Repeatable;
import java.util.Collection;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Stream;

import jakarta.enterprise.lang.model.AnnotationInfo;
import jakarta.enterprise.lang.model.AnnotationMember;
import jakarta.enterprise.lang.model.AnnotationTarget;

interface ModelTarget extends AnnotationTarget
{
    Collection<Annotation> javaAnnotations();

    @Override
    default boolean hasAnnotation(Class<? extends Annotation> type)
    {
        return javaAnnotations().stream().anyMatch(a -> a.annotationType() == type);
    }

    @Override
    default boolean hasAnnotation(Predicate<AnnotationInfo> predicate)
    {
        return javaAnnotations().stream().map(ModelAnnotation::of).anyMatch(predicate);
    }

    @Override
    default <T extends Annotation> AnnotationInfo annotation(Class<T> type)
    {
        return javaAnnotations().stream().filter(a -> a.annotationType() == type).map(ModelAnnotation::of).findFirst().orElse(null);
    }

    @Override
    default <T extends Annotation> Collection<AnnotationInfo> repeatableAnnotation(Class<T> type)
    {
        return javaAnnotations().stream().flatMap(a -> Stream.concat(Stream.of(a), contained(a)))
                .filter(a -> a.annotationType() == type).map(ModelAnnotation::of).toList();
    }

    /** The annotations inside a container, or nothing if the annotation is not the container of a repeatable one. */
    static Stream<Annotation> contained(Annotation annotation)
    {
        Class<? extends Annotation> type = annotation.annotationType();
        // Check the declaration first. Reading a member can fail, e.g. if a class literal is missing at runtime.
        boolean container = ModelAnnotation.declaredMembers(type).stream().filter(m -> m.getName().equals(AnnotationMember.VALUE))
                .map(m -> m.getReturnType().getComponentType()).filter(Objects::nonNull)
                .map(c -> c.getAnnotation(Repeatable.class)).anyMatch(r -> r != null && r.value() == type);
        return container ? ModelAnnotation.of(annotation).value().asArray().stream()
                .map(member -> (Annotation) ((ModelAnnotation.Value) member).value()) : Stream.empty();
    }

    @Override
    default Collection<AnnotationInfo> annotations(Predicate<AnnotationInfo> predicate)
    {
        return javaAnnotations().stream().map(ModelAnnotation::of).filter(predicate).toList();
    }

    @Override
    default Collection<AnnotationInfo> annotations()
    {
        return ModelAnnotation.of(javaAnnotations());
    }
}
