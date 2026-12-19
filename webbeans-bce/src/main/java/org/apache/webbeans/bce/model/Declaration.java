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
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import jakarta.enterprise.lang.model.AnnotationInfo;
import jakarta.enterprise.lang.model.declarations.DeclarationInfo;

/** Declaration identity is independent of changes made by an extension. */
abstract class Declaration<E extends AnnotatedElement> implements DeclarationInfo, ModelTarget
{
    protected final E element;
    protected final Map<AnnotatedElement, Collection<Annotation>> metadata;

    Declaration(E element, Map<AnnotatedElement, Collection<Annotation>> metadata)
    {
        this.element = element;
        this.metadata = metadata;
    }

    @Override
    public Collection<Annotation> javaAnnotations()
    {
        Collection<Annotation> annotations = metadata.get(element);
        if (annotations == null)
        {
            return List.of(element.getAnnotations());
        }
        // OWB also exposes the contents of repeatable containers. The language model
        // exposes those only through repeatableAnnotation().
        return annotations.stream().filter(a ->
        {
            Repeatable repeatable = a.annotationType().getAnnotation(Repeatable.class);
            return repeatable == null || annotations.stream().noneMatch(c -> c.annotationType() == repeatable.value());
        }).toList();
    }

    @Override
    public <T extends Annotation> Collection<AnnotationInfo> repeatableAnnotation(Class<T> type)
    {
        if (!metadata.containsKey(element))
        {
            return Arrays.stream(element.getAnnotationsByType(type)).map(ModelAnnotation::of).toList();
        }
        return ModelTarget.super.repeatableAnnotation(type);
    }

    private AnnotatedElement key()
    {
        // RecordComponent uses identity equality and reflection returns new objects on every call.
        return element instanceof RecordComponent component ? component.getAccessor() : element;
    }

    @Override
    public final boolean equals(Object other)
    {
        return other instanceof Declaration<?> that && kind() == that.kind() && key().equals(that.key());
    }

    @Override
    public final int hashCode()
    {
        return key().hashCode();
    }

    @Override
    public String toString()
    {
        return element.toString();
    }
}
