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
import java.util.List;
import java.util.function.Predicate;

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
        Repeatable repeatable = type.getAnnotation(Repeatable.class);
        AnnotationInfo container = repeatable == null ? null : annotation(repeatable.value());
        if (container != null)
        {
            return container.value().asArray().stream().map(AnnotationMember::asNestedAnnotation).toList();
        }
        AnnotationInfo single = annotation(type);
        return single == null ? List.of() : List.of(single);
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
