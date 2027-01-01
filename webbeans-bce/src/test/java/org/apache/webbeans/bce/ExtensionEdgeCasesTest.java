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
package org.apache.webbeans.bce;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.lang.annotation.Annotation;
import java.lang.annotation.Inherited;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.stream.Stream;

import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.context.SessionScoped;
import jakarta.enterprise.context.spi.AlterableContext;
import jakarta.enterprise.context.spi.Contextual;
import jakarta.enterprise.context.spi.CreationalContext;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.event.Reception;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Stereotype;
import jakarta.enterprise.inject.build.compatible.spi.BeanInfo;
import jakarta.enterprise.inject.build.compatible.spi.BuildCompatibleExtension;
import jakarta.enterprise.inject.build.compatible.spi.ClassConfig;
import jakarta.enterprise.inject.build.compatible.spi.Discovery;
import jakarta.enterprise.inject.build.compatible.spi.Enhancement;
import jakarta.enterprise.inject.build.compatible.spi.InterceptorInfo;
import jakarta.enterprise.inject.build.compatible.spi.InvokerFactory;
import jakarta.enterprise.inject.build.compatible.spi.InvokerInfo;
import jakarta.enterprise.inject.build.compatible.spi.Messages;
import jakarta.enterprise.inject.build.compatible.spi.MetaAnnotations;
import jakarta.enterprise.inject.build.compatible.spi.MethodConfig;
import jakarta.enterprise.inject.build.compatible.spi.ObserverInfo;
import jakarta.enterprise.inject.build.compatible.spi.Parameters;
import jakarta.enterprise.inject.build.compatible.spi.Registration;
import jakarta.enterprise.inject.build.compatible.spi.ScannedClasses;
import jakarta.enterprise.inject.build.compatible.spi.Synthesis;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticBeanBuilder;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticBeanCreator;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticBeanDisposer;
import jakarta.enterprise.inject.build.compatible.spi.SyntheticComponents;
import jakarta.enterprise.inject.build.compatible.spi.Validation;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.enterprise.inject.spi.AfterBeanDiscovery;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.DefinitionException;
import jakarta.enterprise.inject.spi.DeploymentException;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.inject.spi.InjectionPoint;
import jakarta.enterprise.inject.spi.InterceptionType;
import jakarta.enterprise.inject.spi.Interceptor;
import jakarta.enterprise.inject.spi.Prioritized;
import jakarta.enterprise.inject.spi.ProcessAnnotatedType;
import jakarta.enterprise.invoke.Invoker;
import jakarta.enterprise.lang.model.declarations.ClassInfo;
import jakarta.enterprise.util.AnnotationLiteral;
import jakarta.inject.Qualifier;
import jakarta.interceptor.AroundConstruct;
import jakarta.interceptor.InterceptorBinding;
import jakarta.interceptor.InvocationContext;

import org.apache.webbeans.config.WebBeansFinder;
import org.apache.webbeans.context.SessionContext;
import org.apache.webbeans.service.DefaultLoaderService;
import org.apache.webbeans.spi.LoaderService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class ExtensionEdgeCasesTest
{
    private static final List<String> LOG = new ArrayList<>();
    private static final String SYNTHETIC_PACKAGE = "org.apache.webbeans.bce.synthetic.";

    @Before
    public void clearLog()
    {
        LOG.clear();
    }

    @After
    public void clearFailedContainer()
    {
        // Failed startup leaves no container to close.
        WebBeansFinder.clearInstances(WebBeansFinder.getCurrentKey());
    }

    private static SeContainer start(Extension portable, BuildCompatibleExtension extension, Class<?>... beans)
    {
        LoaderService loader = new DefaultLoaderService()
        {
            @Override
            public <T> List<T> load(Class<T> type, ClassLoader classLoader)
            {
                List<T> services = new ArrayList<>(super.load(type, classLoader));
                if (type == Extension.class && portable != null)
                {
                    services.add(type.cast(portable));
                }
                return services;
            }

            @Override
            public <T> Stream<ServiceLoader.Provider<T>> providers(Class<T> type, ClassLoader classLoader)
            {
                return Stream.of(new ServiceLoader.Provider<T>()
                {
                    @Override
                    public Class<? extends T> type()
                    {
                        return extension.getClass().asSubclass(type);
                    }

                    @Override
                    public T get()
                    {
                        return type.cast(extension);
                    }
                });
            }
        };
        return SeContainerInitializer.newInstance().disableDiscovery().addBeanClasses(beans)
                .addProperty(LoaderService.class.getName(), loader).initialize();
    }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface Mark
    {
    }

    @Dependent
    public static class Plain
    {
        public String hello()
        {
            return "hello";
        }
    }

    // Internal beans must not be changed by extensions

    @Test
    public void unchangedSyntheticBean()
    {
        assertCreatedAndDisposed(new CatchAll(null));
    }

    @Test
    public void catchAllScope()
    {
        assertCreatedAndDisposed(new CatchAll(ApplicationScoped.class));
    }

    @Test
    public void catchAllQualifier()
    {
        assertCreatedAndDisposed(new CatchAll(Special.class));
    }

    @Test
    public void lookupIsHiddenFromExtensions()
    {
        try (SeContainer container = start(new TypeRecorder(), new CatchAll(null), Plain.class))
        {
            assertEquals(List.of(), LOG.stream().filter(name -> name.startsWith(SYNTHETIC_PACKAGE)).toList());
            assertEquals(0, container.getBeanManager().getBeans(Object.class, Any.Literal.INSTANCE).stream()
                    .filter(bean -> bean.getBeanClass().getName().startsWith(SYNTHETIC_PACKAGE)).count());
        }
    }

    @Test
    public void scannedLookupIsNoManagedBean() throws Exception
    {
        // The archive of this module can be scanned, too.
        Class<?> lookup = Class.forName(SYNTHETIC_PACKAGE + "Lookup");
        try (SeContainer container = start(null, new CatchAll(null), Plain.class, lookup))
        {
            assertEquals(1, container.getBeanManager().getBeans(lookup).size());
            assertNotNull(container.select(Product.class).get());
        }
    }

    @Test
    public void runsAllPhasesWithoutApplicationBeans()
    {
        start(null, new PhaseExtension()).close();
        assertEquals(List.of("enhancement", "registration"), LOG.stream().distinct().toList());
    }

    public static class PhaseExtension implements BuildCompatibleExtension
    {
        @Enhancement(types = Object.class, withSubtypes = true)
        public void enhance(ClassConfig config)
        {
            LOG.add("enhancement");
        }

        @Registration(types = Object.class)
        public void register(BeanInfo bean)
        {
            LOG.add("registration");
        }
    }

    public static class TypeRecorder implements Extension
    {
        public void record(@Observes ProcessAnnotatedType<?> event)
        {
            LOG.add(event.getAnnotatedType().getJavaClass().getName());
        }
    }

    private void assertCreatedAndDisposed(CatchAll extension)
    {
        try (SeContainer container = start(null, extension, Plain.class))
        {
            Instance<Product> products = container.select(Product.class);
            Product first = products.get();
            Product second = products.get();
            products.destroy(first);
            products.destroy(second);
            assertEquals(List.of("disposed", "disposed"), LOG);
        }
    }

    @Qualifier
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Special
    {
    }

    public static class Product implements Serializable
    {
    }

    public static class Creator implements SyntheticBeanCreator<Product>
    {
        @Override
        public Product create(Instance<Object> lookup, Parameters params)
        {
            return new Product();
        }
    }

    public static class Disposer implements SyntheticBeanDisposer<Product>
    {
        @Override
        public void dispose(Product product, Instance<Object> lookup, Parameters params)
        {
            LOG.add("disposed");
        }
    }

    public static class CatchAll implements BuildCompatibleExtension
    {
        private final Class<? extends Annotation> annotation;

        CatchAll(Class<? extends Annotation> annotation)
        {
            this.annotation = annotation;
        }

        @Enhancement(types = Object.class, withSubtypes = true)
        public void change(ClassConfig config)
        {
            if (annotation != null)
            {
                config.removeAllAnnotations().addAnnotation(annotation);
            }
        }

        @Synthesis
        public void add(SyntheticComponents components)
        {
            components.addBean(Product.class).type(Product.class).createWith(Creator.class).disposeWith(Disposer.class);
        }
    }

    // Passivation with an invoker parameter

    @Test
    public void passivatesWithInvokerAndWithoutDisposer() throws Exception
    {
        passivate(new InvokerExtension(false));
    }

    @Test
    public void passivatesWithInvokerAndDisposer() throws Exception
    {
        passivate(new InvokerExtension(true));
        assertEquals(List.of("hello"), LOG);
    }

    @Test
    public void restoresDisposerInAnotherContainer() throws Exception
    {
        byte[] session;
        try (SeContainer container = start(null, new InvokerExtension(true), Plain.class))
        {
            session = createSession(container);
        }
        LOG.clear();
        try (SeContainer container = start(null, new InvokerExtension(true), Plain.class))
        {
            destroySession(session);
            assertEquals(List.of("hello"), LOG);
        }
    }

    private void passivate(BuildCompatibleExtension extension) throws Exception
    {
        try (SeContainer container = start(null, extension, Plain.class))
        {
            destroySession(createSession(container));
        }
    }

    private static byte[] createSession(SeContainer container) throws Exception
    {
        var manager = container.getBeanManager();
        SessionContext session = new SessionContext();
        session.setActive(true);
        assertNotNull(session.get(manager.resolve(manager.getBeans(Product.class)), manager.createCreationalContext(null)));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes))
        {
            out.writeObject(session);
        }
        return bytes.toByteArray();
    }

    private static void destroySession(byte[] bytes) throws Exception
    {
        SessionContext session = (SessionContext) new ObjectInputStream(new ByteArrayInputStream(bytes)).readObject();
        session.setActive(true);
        session.destroy();
    }

    public static class InvokingDisposer implements SyntheticBeanDisposer<Product>
    {
        @Override
        @SuppressWarnings("unchecked")
        public void dispose(Product product, Instance<Object> lookup, Parameters params)
        {
            try
            {
                LOG.add((String) params.get("invoker", Invoker.class).invoke(new Plain(), null));
            }
            catch (Exception e)
            {
                throw new IllegalStateException(e);
            }
        }
    }

    public static class InvokerExtension implements BuildCompatibleExtension
    {
        private final boolean disposer;
        private InvokerInfo invoker;

        InvokerExtension(boolean disposer)
        {
            this.disposer = disposer;
        }

        @Registration(types = Plain.class)
        public void createInvoker(BeanInfo bean, InvokerFactory factory)
        {
            invoker = factory.createInvoker(bean, bean.declaringClass().methods().stream()
                    .filter(m -> m.name().equals("hello")).findFirst().orElseThrow()).build();
        }

        @Synthesis
        public void add(SyntheticComponents components)
        {
            SyntheticBeanBuilder<Product> builder = components.addBean(Product.class).type(Product.class)
                    .scope(SessionScoped.class).withParam("invoker", invoker).createWith(Creator.class);
            if (disposer)
            {
                builder.disposeWith(InvokingDisposer.class);
            }
        }
    }

    // A repeatable annotation next to its container

    @Test
    public void unchangedRepeatableNextToContainer()
    {
        assertLocations(new LocationExtension(false));
    }

    @Test
    public void changedRepeatableNextToContainer()
    {
        assertLocations(new LocationExtension(true));
    }

    private void assertLocations(LocationExtension extension)
    {
        try (SeContainer container = start(null, extension, ThreeLocations.class))
        {
            for (String location : List.of("north", "south", "west"))
            {
                assertEquals(location, 1, container.getBeanManager()
                        .getBeans(ThreeLocations.class, new LocationLiteral(location)).size());
            }
        }
    }

    @Test
    public void repeatableNextToContainerIsVisible()
    {
        LocationExtension extension = new LocationExtension(false);
        start(null, extension, ThreeLocations.class).close();
        assertEquals(List.of("Location true", "Locations true", "repeated 3"), LOG);
    }

    @Test
    public void filtersByRepeatedAnnotationAfterChange()
    {
        start(null, new FilterExtension(), ThreeLocations.class, TwoLocations.class).close();
        assertEquals(Set.of("ThreeLocations", "TwoLocations"), Set.copyOf(LOG));
    }

    @Dependent
    @Location("north")
    @Location("south")
    public static class TwoLocations
    {
    }

    public static class FilterExtension implements BuildCompatibleExtension
    {
        @Priority(1)
        @Enhancement(types = {ThreeLocations.class, TwoLocations.class})
        public void change(ClassConfig config)
        {
            config.addAnnotation(Mark.class);
        }

        @Priority(2)
        @Enhancement(types = {ThreeLocations.class, TwoLocations.class}, withAnnotations = Location.class)
        public void filtered(ClassInfo info)
        {
            LOG.add(info.simpleName());
        }
    }

    @Qualifier
    @Repeatable(Locations.class)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Location
    {
        String value();
    }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface Locations
    {
        Location[] value();
    }

    public static class LocationLiteral extends AnnotationLiteral<Location> implements Location
    {
        private final String value;

        LocationLiteral(String value)
        {
            this.value = value;
        }

        @Override
        public String value()
        {
            return value;
        }
    }

    @Dependent
    @Location("west")
    @Locations({@Location("north"), @Location("south")})
    public static class ThreeLocations
    {
    }

    public static class LocationExtension implements BuildCompatibleExtension
    {
        private final boolean change;

        LocationExtension(boolean change)
        {
            this.change = change;
        }

        @Enhancement(types = ThreeLocations.class)
        public void change(ClassConfig config)
        {
            LOG.add("Location " + config.info().hasAnnotation(Location.class));
            LOG.add("Locations " + config.info().hasAnnotation(Locations.class));
            LOG.add("repeated " + config.info().repeatableAnnotation(Location.class).size());
            if (change)
            {
                config.addAnnotation(Mark.class);
            }
        }
    }

    // Observers declared by an interface

    @Test
    public void unchangedInterfaceMethodIsNoObserver()
    {
        assertNotObserved(new InterfaceExtension(false));
    }

    @Test
    public void changedInterfaceMethodIsNoObserver()
    {
        assertNotObserved(new InterfaceExtension(true));
    }

    private void assertNotObserved(BuildCompatibleExtension extension)
    {
        try (SeContainer container = start(null, extension, InterfaceObserver.class))
        {
            container.getBeanManager().getEvent().select(Product.class).fire(new Product());
            assertEquals(List.of(), LOG);
        }
    }

    @Test
    public void extensionCanActivateInterfaceMethod()
    {
        try (SeContainer container = start(null, new ActivatingExtension(), PassiveImplementation.class))
        {
            var event = container.getBeanManager().getEvent();
            event.select(Product.class).fire(new Product());
            assertEquals(List.of(), LOG);
            // The qualifier declared by the interface still counts.
            event.select(Product.class, new SpecialLiteral()).fire(new Product());
            assertEquals(List.of("activated"), LOG);
        }
    }

    public static class SpecialLiteral extends AnnotationLiteral<Special> implements Special
    {
    }

    public interface PassiveInterface
    {
        default void observe(@Special Product product)
        {
            LOG.add("activated");
        }
    }

    @Dependent
    public static class PassiveImplementation implements PassiveInterface
    {
    }

    public static class ActivatingExtension implements BuildCompatibleExtension
    {
        @Enhancement(types = PassiveImplementation.class)
        public void activate(MethodConfig config)
        {
            if (config.info().name().equals("observe"))
            {
                config.parameters().get(0).addAnnotation(Observes.class);
            }
        }
    }

    public interface ObserverInterface
    {
        default void observe(@Observes Product product)
        {
            LOG.add("observed");
        }
    }

    @Dependent
    public static class InterfaceObserver implements ObserverInterface
    {
    }

    public static class InterfaceExtension implements BuildCompatibleExtension
    {
        private final boolean change;

        InterfaceExtension(boolean change)
        {
            this.change = change;
        }

        @Enhancement(types = InterfaceObserver.class)
        public void change(MethodConfig config)
        {
            if (change)
            {
                config.addAnnotation(Mark.class);
            }
        }
    }

    // Contexts for built-in scopes

    @Test
    public void rejectsContextForBuiltInScope()
    {
        assertContextRejected(new ContextExtension());
        assertContextRejected(new PseudoContextExtension());
    }

    private void assertContextRejected(BuildCompatibleExtension extension)
    {
        Throwable failure = assertThrows(RuntimeException.class, () -> start(null, extension, Plain.class).close());
        while (failure.getCause() != null)
        {
            failure = failure.getCause();
        }
        assertEquals(IllegalArgumentException.class, failure.getClass());
        clearFailedContainer();
    }

    public static class PseudoContextExtension implements BuildCompatibleExtension
    {
        @Discovery
        public void add(MetaAnnotations annotations)
        {
            annotations.addContext(ApplicationScoped.class, false, CustomContext.class);
        }
    }

    public static class ContextExtension implements BuildCompatibleExtension
    {
        @Discovery
        public void add(MetaAnnotations annotations)
        {
            annotations.addContext(ApplicationScoped.class, CustomContext.class);
        }
    }

    public static class CustomContext implements AlterableContext
    {
        @Override
        public Class<? extends Annotation> getScope()
        {
            return ApplicationScoped.class;
        }

        @Override
        public <T> T get(Contextual<T> contextual, CreationalContext<T> creationalContext)
        {
            return contextual.create(creationalContext);
        }

        @Override
        public <T> T get(Contextual<T> contextual)
        {
            return null;
        }

        @Override
        public boolean isActive()
        {
            return true;
        }

        @Override
        public void destroy(Contextual<?> contextual)
        {
            // nothing is stored
        }
    }

    // Messages

    @Test
    public void definitionErrorIsDeploymentProblem()
    {
        RuntimeException failure = assertThrows(RuntimeException.class, () -> start(null, new FailingExtension(), Plain.class).close());
        assertTrue(failure.toString(), failure instanceof DeploymentException);
    }

    public static class FailingExtension implements BuildCompatibleExtension
    {
        @Validation
        public void fail(Messages messages)
        {
            messages.error(new DefinitionException("invalid"));
        }
    }

    // Synthetic observers

    @Test
    public void receptionOfSyntheticObserver()
    {
        start(new ConditionalObserverExtension(), new ReceptionExtension(), Plain.class).close();
        assertEquals(List.of("ALWAYS"), LOG);
    }

    public static class ConditionalObserverExtension implements Extension
    {
        public void add(@Observes AfterBeanDiscovery event)
        {
            event.<Product>addObserverMethod().observedType(Product.class).reception(Reception.IF_EXISTS).notifyWith(context ->
            {
            });
        }
    }

    public static class ReceptionExtension implements BuildCompatibleExtension
    {
        @Registration(types = Product.class)
        public void observer(ObserverInfo observer)
        {
            LOG.add(observer.reception().name());
        }
    }

    // Inherited annotations

    @Test
    public void inheritedAnnotationsOfLanguageModel()
    {
        start(null, new InheritedExtension(false), Child.class).close();
        assertEquals(List.of("scopes true true", "constructor false"), LOG);
    }

    @Test
    public void changeKeepsInheritedAnnotationsOfBean()
    {
        // The change must not add the overridden scope to the bean, and must not remove the constructor annotation.
        for (boolean change : new boolean[]{false, true})
        {
            try (SeContainer container = start(null, new InheritedExtension(change), Child.class))
            {
                var manager = container.getBeanManager();
                Bean<?> bean = manager.resolve(manager.getBeans(Child.class));
                assertEquals(Dependent.class, bean.getScope());
                LOG.clear();
                container.select(Child.class).get();
                assertEquals(List.of("constructed"), LOG);
            }
        }
    }

    @Inherited
    @InterceptorBinding
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Constructed
    {
    }

    @Constructed
    @jakarta.interceptor.Interceptor
    @Priority(1)
    public static class ConstructionInterceptor
    {
        @AroundConstruct
        public Object construct(InvocationContext context) throws Exception
        {
            LOG.add("constructed");
            return context.proceed();
        }
    }

    @RequestScoped
    public static class Parent
    {
        @Constructed
        public Parent()
        {
        }
    }

    @Dependent
    public static class Child extends Parent
    {
        public Child()
        {
        }
    }

    public static class InheritedExtension implements BuildCompatibleExtension
    {
        private final boolean change;

        InheritedExtension(boolean change)
        {
            this.change = change;
        }

        @Discovery
        public void add(ScannedClasses classes)
        {
            classes.add(ConstructionInterceptor.class.getName());
        }

        @Enhancement(types = Child.class)
        public void change(ClassConfig config)
        {
            ClassInfo info = config.info();
            MethodConfig constructor = config.constructors().iterator().next();
            LOG.add("scopes " + info.hasAnnotation(Dependent.class) + " " + info.hasAnnotation(RequestScoped.class));
            LOG.add("constructor " + constructor.info().hasAnnotation(Constructed.class));
            if (change)
            {
                config.addAnnotation(Mark.class);
                constructor.addAnnotation(Mark.class);
            }
        }
    }

    // Default scopes of stereotypes

    @Test
    public void defaultScopeOfStereotypes()
    {
        assertScope(Dependent.class, null, NoScope.class);
        assertScope(ApplicationScoped.class, null, ApplicationStereotype.class);
        assertScope(ApplicationScoped.class, null, NestedStereotype.class);
        assertScope(ApplicationScoped.class, null, NestedStereotype.class, ApplicationStereotype.class, NoScope.class);
        assertScope(Dependent.class, Dependent.class, NestedStereotype.class, RequestStereotype.class);
    }

    @Test
    public void conflictingDefaultScopes()
    {
        assertThrows(DefinitionException.class, () -> assertScope(null, null, ApplicationStereotype.class, RequestStereotype.class));
        clearFailedContainer();
        assertThrows(DefinitionException.class, () -> assertScope(null, null, NestedStereotype.class, RequestStereotype.class));
    }

    @SafeVarargs
    private void assertScope(Class<? extends Annotation> expected, Class<? extends Annotation> scope, Class<? extends Annotation>... stereotypes)
    {
        try (SeContainer container = start(null, new StereotypeExtension(scope, stereotypes)))
        {
            var manager = container.getBeanManager();
            assertEquals(expected, manager.resolve(manager.getBeans(Product.class)).getScope());
        }
    }

    @Stereotype
    @Retention(RetentionPolicy.RUNTIME)
    public @interface NoScope
    {
    }

    @Stereotype
    @ApplicationScoped
    @Retention(RetentionPolicy.RUNTIME)
    public @interface ApplicationStereotype
    {
    }

    @Stereotype
    @RequestScoped
    @Retention(RetentionPolicy.RUNTIME)
    public @interface RequestStereotype
    {
    }

    @Stereotype
    @ApplicationStereotype
    @Retention(RetentionPolicy.RUNTIME)
    public @interface NestedStereotype
    {
    }

    public static class StereotypeExtension implements BuildCompatibleExtension
    {
        private final Class<? extends Annotation> scope;
        private final List<Class<? extends Annotation>> stereotypes;

        @SafeVarargs
        StereotypeExtension(Class<? extends Annotation> scope, Class<? extends Annotation>... stereotypes)
        {
            this.scope = scope;
            this.stereotypes = List.of(stereotypes);
        }

        @Synthesis
        public void add(SyntheticComponents components)
        {
            SyntheticBeanBuilder<Product> builder = components.addBean(Product.class).type(Product.class).createWith(Creator.class);
            stereotypes.forEach(builder::stereotype);
            if (scope != null)
            {
                builder.scope(scope);
            }
        }
    }

    // Inherited extension methods

    @Test
    public void inheritsMethodsOfPackagePrivateClass()
    {
        start(null, new InheritingExtension(), Plain.class).close();
        // registerBean(InterceptorInfo) is an overload, it does not replace the inherited method.
        assertEquals(List.of("bean Plain", "validated"), LOG);
    }

    @Test
    public void callsOverriddenGenericMethodOnce()
    {
        start(null, new OverridingExtension(), Plain.class).close();
        assertEquals(List.of("overridden Plain"), LOG);
    }

    @Test
    public void ignoresInheritedMethodsWithTypeParameters()
    {
        start(null, new TypeParameterExtension(), Plain.class).close();
        assertEquals(List.of(), LOG);
    }

    abstract static class PackagePrivateExtension implements BuildCompatibleExtension
    {
        @Registration(types = Plain.class)
        public void registerBean(BeanInfo bean)
        {
            LOG.add("bean " + bean.declaringClass().simpleName());
        }

        @Validation
        public void validate(Messages messages)
        {
            LOG.add("validated");
        }
    }

    abstract static class IntermediateExtension extends PackagePrivateExtension
    {
    }

    public static class InheritingExtension extends IntermediateExtension
    {
        @Registration(types = Plain.class)
        public void registerBean(InterceptorInfo interceptor)
        {
            LOG.add("interceptor");
        }
    }

    abstract static class GenericExtension<T extends BeanInfo> implements BuildCompatibleExtension
    {
        @Registration(types = {Plain.class, AddedInterceptor.class})
        public void registerBean(T bean)
        {
            LOG.add("generic");
        }
    }

    public static class OverridingExtension extends GenericExtension<BeanInfo>
    {
        @Override
        @Registration(types = Plain.class)
        public void registerBean(BeanInfo bean)
        {
            LOG.add("overridden " + bean.declaringClass().simpleName());
        }
    }

    @Test
    public void ignoresBridgeOfOverriddenMethod()
    {
        // The bridge accepts any BeanInfo, but the extension only asks for interceptors.
        start(new InterceptorExtension(), new NarrowingExtension(), Plain.class).close();
        assertEquals(List.of("interceptor"), LOG);
    }

    public static class NarrowingExtension extends GenericExtension<InterceptorInfo>
    {
        @Override
        @Registration(types = {Plain.class, AddedInterceptor.class})
        public void registerBean(InterceptorInfo interceptor)
        {
            LOG.add("interceptor");
        }
    }

    abstract static class TypeParameterBase implements BuildCompatibleExtension
    {
        @Validation
        public <T> void validate(Messages messages)
        {
            LOG.add("validated");
        }
    }

    public static class TypeParameterExtension extends TypeParameterBase
    {
    }

    // Members inherited from interfaces

    @Test
    public void filtersByAnnotationOfInterfaceMember()
    {
        start(null, new MemberFilterExtension(), MarkedMethodBean.class, MarkedParameterBean.class, MarkedInterfaceBean.class, Plain.class).close();
        // An annotation of the interface itself is not inherited.
        assertEquals(Set.of("MarkedMethodBean", "MarkedParameterBean"), Set.copyOf(LOG));
    }

    public interface MarkedMethod
    {
        @Mark
        default void method()
        {
        }
    }

    public interface MarkedParameter
    {
        default void method(@Mark String parameter)
        {
        }
    }

    @Mark
    public interface MarkedInterface
    {
    }

    @Dependent
    public static class MarkedMethodBean implements MarkedMethod
    {
    }

    @Dependent
    public static class MarkedParameterBean implements MarkedParameter
    {
    }

    @Dependent
    public static class MarkedInterfaceBean implements MarkedInterface
    {
    }

    public static class MemberFilterExtension implements BuildCompatibleExtension
    {
        @Enhancement(types = {MarkedMethodBean.class, MarkedParameterBean.class, MarkedInterfaceBean.class, Plain.class},
                withAnnotations = Mark.class)
        public void filtered(ClassInfo info)
        {
            LOG.add(info.simpleName());
        }
    }

    // Repeatable annotations added one by one

    @Test
    public void combinesAddedRepeatableAnnotations()
    {
        // No annotation, a single one and a container are declared.
        for (Class<?> type : List.of(Plain.class, NorthLocation.class, TwoLocations.class))
        {
            LOG.clear();
            try (SeContainer container = start(null, new AddingExtension(), type))
            {
                assertEquals(List.of("[north, south, west]", "Location false", "Locations true"), LOG);
                for (String location : List.of("north", "south", "west"))
                {
                    assertEquals(1, container.getBeanManager().getBeans(type, new LocationLiteral(location)).size());
                }
            }
        }
    }

    @Test
    public void combinesRepeatableAnnotationsOfParameter()
    {
        try (SeContainer container = start(null, new AddingExtension(), LocationObserver.class))
        {
            var event = container.getBeanManager().getEvent();
            event.select(Product.class, new LocationLiteral("north")).fire(new Product());
            assertEquals(List.of(), LOG);
            event.select(Product.class, new LocationLiteral("north"), new LocationLiteral("south")).fire(new Product());
            assertEquals(List.of("observed"), LOG);
        }
    }

    @Dependent
    @Location("north")
    public static class NorthLocation
    {
    }

    @Dependent
    public static class LocationObserver
    {
        public void observe(@Observes Product product)
        {
            LOG.add("observed");
        }
    }

    public static class AddingExtension implements BuildCompatibleExtension
    {
        @Enhancement(types = {Plain.class, NorthLocation.class, TwoLocations.class})
        public void add(ClassConfig config)
        {
            // Adding the same annotation again has no effect.
            for (String location : List.of("north", "south", "west", "north"))
            {
                config.addAnnotation(new LocationLiteral(location));
            }
            LOG.add(config.info().repeatableAnnotation(Location.class).stream().map(a -> a.value().asString()).sorted().toList().toString());
            LOG.add("Location " + config.info().hasAnnotation(Location.class));
            LOG.add("Locations " + config.info().hasAnnotation(Locations.class));
        }

        @Enhancement(types = LocationObserver.class)
        public void add(MethodConfig config)
        {
            config.parameters().forEach(p -> p.addAnnotation(new LocationLiteral("north")).addAnnotation(new LocationLiteral("south")));
        }
    }

    // Interceptors added by a portable extension

    @Test
    public void addedInterceptorIsSynthetic()
    {
        start(new InterceptorExtension(), new InterceptorInfoExtension(), Plain.class).close();
        assertEquals(List.of("synthetic=true classBean=false declaringClass=null"), LOG);
    }

    @InterceptorBinding
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Bound
    {
    }

    public static class InterceptorExtension implements Extension
    {
        public void add(@Observes AfterBeanDiscovery event)
        {
            event.addBean(new AddedInterceptor());
        }
    }

    public static class InterceptorInfoExtension implements BuildCompatibleExtension
    {
        @Registration(types = AddedInterceptor.class)
        public void interceptor(InterceptorInfo interceptor)
        {
            LOG.add("synthetic=" + interceptor.isSynthetic() + " classBean=" + interceptor.isClassBean()
                    + " declaringClass=" + interceptor.declaringClass());
        }
    }

    public static class AddedInterceptor implements Interceptor<AddedInterceptor>, Prioritized
    {
        @Override
        public int getPriority()
        {
            return 1;
        }

        @Override
        public Set<Annotation> getInterceptorBindings()
        {
            return Set.of(new AnnotationLiteral<Bound>()
            {
            });
        }

        @Override
        public boolean intercepts(InterceptionType type)
        {
            return type == InterceptionType.AROUND_INVOKE;
        }

        @Override
        public Object intercept(InterceptionType type, AddedInterceptor instance, InvocationContext context) throws Exception
        {
            return context.proceed();
        }

        @Override
        public Set<java.lang.reflect.Type> getTypes()
        {
            return Set.of(AddedInterceptor.class, Object.class);
        }

        @Override
        public Set<Annotation> getQualifiers()
        {
            return Set.of();
        }

        @Override
        public Class<? extends Annotation> getScope()
        {
            return Dependent.class;
        }

        @Override
        public String getName()
        {
            return null;
        }

        @Override
        public Set<Class<? extends Annotation>> getStereotypes()
        {
            return Set.of();
        }

        @Override
        public boolean isAlternative()
        {
            return false;
        }

        @Override
        public Class<?> getBeanClass()
        {
            return AddedInterceptor.class;
        }

        @Override
        public Set<InjectionPoint> getInjectionPoints()
        {
            return Set.of();
        }

        @Override
        public AddedInterceptor create(CreationalContext<AddedInterceptor> context)
        {
            return this;
        }

        @Override
        public void destroy(AddedInterceptor instance, CreationalContext<AddedInterceptor> context)
        {
            context.release();
        }
    }
}
