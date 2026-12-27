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
package org.apache.webbeans.test.portable.events;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.annotation.Annotation;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Alternative;
import jakarta.enterprise.inject.Stereotype;
import jakarta.enterprise.inject.spi.BeforeBeanDiscovery;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.inject.Named;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InterceptorBinding;
import jakarta.interceptor.InvocationContext;

import org.apache.webbeans.exception.WebBeansConfigurationException;
import org.apache.webbeans.exception.WebBeansDeploymentException;
import org.apache.webbeans.test.AbstractUnitTest;
import org.junit.Test;

/**
 * Interceptor bindings, other stereotypes and priorities in definitions registered via
 * {@link BeforeBeanDiscovery#addStereotype(Class, Annotation...)}.
 */
public class RegisteredStereotypeCompositionTest extends AbstractUnitTest
{
    private final Map<Class<? extends Annotation>, Annotation[]> definitions = new LinkedHashMap<>();

    /** Uses the annotations present on the given class as definition */
    private void register(Class<? extends Annotation> stereotype, Class<?> definition)
    {
        definitions.put(stereotype, definition.getDeclaredAnnotations());
    }

    private void start(Class<?>... classes)
    {
        addExtension(new Extension()
        {
            void addStereotypes(@Observes BeforeBeanDiscovery discovery)
            {
                definitions.forEach(discovery::addStereotype);
                // after the stereotypes using it
                discovery.addScope(LateScoped.class, false, false);
            }
        });
        startContainer(classes);
    }

    @Test
    public void registeredInterceptorBinding()
    {
        register(First.class, LoggedDefinition.class);
        addInterceptor(LoggedInterceptor.class);
        start(FirstBean.class);
        assertEquals("logged first", getInstance(FirstBean.class).call());
    }

    @Test
    public void registeredBindingReplacesDeclaredBindingOfSameType()
    {
        register(DeclaresOther.class, LoggedDefinition.class);
        addInterceptor(LoggedInterceptor.class);
        start(DeclaresOtherBean.class);
        assertEquals("logged other", getInstance(DeclaresOtherBean.class).call());
    }

    @Test
    public void registeredInterceptorBindingOnFinalClassIsRejected()
    {
        register(First.class, LoggedDefinition.class);
        addInterceptor(LoggedInterceptor.class);
        try
        {
            start(FinalBean.class);
        }
        catch (WebBeansConfigurationException e)
        {
            assertTrue(e.getCause() instanceof WebBeansDeploymentException);
            return;
        }
        fail("final class with interceptor binding must be rejected");
    }

    @Test
    public void nestedStereotypeIsApplied()
    {
        register(First.class, NestedDefinition.class);
        addInterceptor(LoggedInterceptor.class);
        start(FirstBean.class);
        assertEquals(ApplicationScoped.class, getBean(FirstBean.class).getScope());
        assertEquals("firstBean", getBean(FirstBean.class).getName());
        assertEquals(Set.of(First.class, Service.class), getBean(FirstBean.class).getStereotypes());
        assertEquals("logged first", getInstance(FirstBean.class).call());
    }

    @Test
    public void nestedRegisteredStereotypeIsApplied()
    {
        // First -> Second -> Service, in the "wrong" order
        register(First.class, SecondBean.class);
        register(Second.class, NestedDefinition.class);
        start(FirstBean.class);
        assertEquals(ApplicationScoped.class, getBean(FirstBean.class).getScope());
        assertEquals(Set.of(First.class, Second.class, Service.class), getBean(FirstBean.class).getStereotypes());
    }

    @Test
    public void scopeRegisteredAfterNestedStereotypeIsApplied()
    {
        register(First.class, LateScopedDefinition.class);
        register(Second.class, NamedFirstDefinition.class);
        start(SecondBean.class);
        assertEquals(LateScoped.class, getBean(SecondBean.class).getScope());
    }

    @Test
    public void nestedStereotypeWithNameAndWithoutTarget()
    {
        register(First.class, NamedNestedDefinition.class);
        start(FirstBean.class);
        assertEquals(ApplicationScoped.class, getBean(FirstBean.class).getScope());
    }

    @Test
    public void nestedAlternativeIsDisabled()
    {
        register(First.class, NestedAlternativeDefinition.class);
        start(FirstBean.class);
        assertTrue(getBeanManager().getBeans(FirstBean.class).isEmpty());
    }

    @Test
    public void cyclicDefinitionsTerminate()
    {
        register(First.class, SecondBean.class);
        register(Second.class, FirstBean.class);
        start(FirstBean.class);
        assertEquals(Dependent.class, getBean(FirstBean.class).getScope());
        assertEquals(Set.of(First.class, Second.class), getBean(FirstBean.class).getStereotypes());
    }

    @Test
    public void registeredPriorityEnablesInterceptor()
    {
        register(First.class, PriorityOne.class);
        start(PriorityInterceptor.class, LoggedBean.class);
        assertEquals("priority bean", getInstance(LoggedBean.class).call());
    }

    @Test(expected = WebBeansConfigurationException.class)
    public void differentRegisteredPrioritiesAreRejected()
    {
        register(First.class, PriorityOne.class);
        register(Second.class, PriorityTwo.class);
        start(BothBean.class);
    }

    @Test
    public void sameRegisteredPrioritiesAreAccepted()
    {
        register(First.class, PriorityOne.class);
        register(Second.class, PriorityOne.class);
        start(BothBean.class);
        getInstance(BothBean.class);
    }

    @Test
    public void priorityOnBeanOverridesRegisteredPriorities()
    {
        register(First.class, PriorityOne.class);
        register(Second.class, PriorityTwo.class);
        start(BothWithPriorityBean.class);
        getInstance(BothWithPriorityBean.class);
    }

    @InterceptorBinding
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Logged
    {
        String value() default "";
    }

    @Logged
    @Interceptor
    public static class LoggedInterceptor
    {
        @AroundInvoke
        Object log(InvocationContext context) throws Exception
        {
            return "logged " + context.proceed();
        }
    }

    @First
    @Logged
    @Interceptor
    public static class PriorityInterceptor
    {
        @AroundInvoke
        Object log(InvocationContext context) throws Exception
        {
            return "priority " + context.proceed();
        }
    }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface First
    {
    }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface Second
    {
    }

    @Stereotype
    @Logged("other")
    @Retention(RetentionPolicy.RUNTIME)
    public @interface DeclaresOther
    {
    }

    @Stereotype
    @ApplicationScoped
    @Named
    @Logged
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Service
    {
    }

    @Stereotype
    @Alternative
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Mock
    {
    }

    /** Only becomes a scope through the extension */
    @Retention(RetentionPolicy.RUNTIME)
    public @interface LateScoped
    {
    }

    @LateScoped
    private static class LateScopedDefinition
    {
    }

    /** Nested stereotypes are only resolved during registration if there is a qualifier */
    @Named
    @First
    private static class NamedFirstDefinition
    {
    }

    @Logged
    private static class LoggedDefinition
    {
    }

    @Service
    private static class NestedDefinition
    {
    }

    @Named
    @Service
    private static class NamedNestedDefinition
    {
    }

    @Mock
    private static class NestedAlternativeDefinition
    {
    }

    @Priority(1)
    private static class PriorityOne
    {
    }

    @Priority(2)
    private static class PriorityTwo
    {
    }

    @First
    public static class FirstBean
    {
        public String call()
        {
            return "first";
        }
    }

    @Second
    public static class SecondBean
    {
    }

    @DeclaresOther
    public static class DeclaresOtherBean
    {
        public String call()
        {
            return "other";
        }
    }

    @Logged
    public static class LoggedBean
    {
        public String call()
        {
            return "bean";
        }
    }

    @First
    public static final class FinalBean
    {
    }

    @First
    @Second
    public static class BothBean
    {
    }

    @First
    @Second
    @Priority(3)
    public static class BothWithPriorityBean
    {
    }
}
