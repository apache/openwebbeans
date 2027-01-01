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
package org.apache.webbeans.config;

import java.io.InvalidObjectException;
import java.io.Serializable;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.GenericDeclaration;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;

/**
 * Takes the place of a {@link TypeVariable} in a stream, because the type variables of the JDK are not Serializable.
 * It stores where the type variable is declared. Deserialization returns the type variable of the JDK.
 */
public class OwbTypeVariableReference implements Type, Serializable
{
    private static final long serialVersionUID = 1L;

    private static final String CONSTRUCTOR_NAME = "<init>";

    /**Class that declares the type variable, or that declares the method or constructor*/
    private final Class<?> declaringClass;

    /**Method name or {@code <init>}, null if the class declares the type variable*/
    private final String memberName;

    /**JVM descriptor of the method or constructor, null if the class declares the type variable*/
    private final String memberDescriptor;

    /**Name of the type variable*/
    private final String variableName;

    public OwbTypeVariableReference(TypeVariable<?> variable)
    {
        GenericDeclaration declaration = variable.getGenericDeclaration();
        variableName = variable.getName();
        if (declaration instanceof Executable)
        {
            Executable executable = (Executable) declaration;
            declaringClass = executable.getDeclaringClass();
            memberName = getName(executable);
            memberDescriptor = getDescriptor(executable);
        }
        else
        {
            declaringClass = (Class<?>) declaration;
            memberName = null;
            memberDescriptor = null;
        }
    }

    private Object readResolve() throws InvalidObjectException
    {
        for (TypeVariable<?> variable : findDeclaration().getTypeParameters())
        {
            if (variable.getName().equals(variableName))
            {
                return variable;
            }
        }
        throw new InvalidObjectException("Cannot find type variable " + variableName + " in " + declaringClass.getName());
    }

    private GenericDeclaration findDeclaration() throws InvalidObjectException
    {
        if (memberName == null)
        {
            return declaringClass;
        }

        Executable[] executables = CONSTRUCTOR_NAME.equals(memberName)
            ? declaringClass.getDeclaredConstructors()
            : declaringClass.getDeclaredMethods();
        for (Executable executable : executables)
        {
            if (getName(executable).equals(memberName) && getDescriptor(executable).equals(memberDescriptor))
            {
                return executable;
            }
        }
        throw new InvalidObjectException("Cannot find " + memberName + memberDescriptor + " in " + declaringClass.getName());
    }

    private static String getName(Executable executable)
    {
        return executable instanceof Constructor ? CONSTRUCTOR_NAME : executable.getName();
    }

    private static String getDescriptor(Executable executable)
    {
        Class<?> returnType = executable instanceof Method ? ((Method) executable).getReturnType() : void.class;
        return MethodType.methodType(returnType, executable.getParameterTypes()).toMethodDescriptorString();
    }
}
